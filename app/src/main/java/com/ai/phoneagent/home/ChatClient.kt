package com.ai.phoneagent.home

import android.content.Context
import com.ai.phoneagent.R
import com.ai.phoneagent.core.automation.ReasoningEffort
import com.ai.phoneagent.automation.ChatStep
import com.ai.phoneagent.automation.NativeAgent
import com.ai.phoneagent.automation.StreamEnd
import kotlinx.serialization.json.JsonArray
import com.ai.phoneagent.data.local.StoredMessageRecord
import com.ai.phoneagent.data.model.ChatContent
import com.ai.phoneagent.data.preferences.AppPreferencesRepository
import com.ai.phoneagent.data.preferences.ChatProfile
import com.ai.phoneagent.net.remoteEndpoint
import com.ai.phoneagent.net.AutoGlmClient
import com.ai.phoneagent.net.resolvedModel
import com.ai.phoneagent.net.ChatRequestMessage
import com.ai.phoneagent.net.ConversationTools
import com.ai.phoneagent.automation.ToolRequest
import com.ai.phoneagent.net.LocalMnnInferenceEngine
import com.ai.phoneagent.net.ModelScopeModelDownloader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun ChatProfile.displayModel(images: Boolean = false) =
    resolvedModel(images)

internal class SetupRequired(val messageId: Int) : Exception()

/** Keys live only in this single-use connection, never in UI state or a JNI request. */
internal class ChatConnection(
    private val context: Context,
    private val local: LocalMnnInferenceEngine?,
    private val key: String,
    private val endpoint: String,
    private val model: String,
    val insecure: Boolean = false,
    private val effort: ReasoningEffort = ReasoningEffort.DEFAULT,
) {
    @Volatile private var active: Call? = null

    val tools = ConversationTools(endpoint, key)

    fun stop() { active?.cancel() }

    suspend fun read(call: ToolRequest, stopped: () -> Boolean) = try {
        tools.read(call) {
            active = it
            if (stopped()) it.cancel()
        }
    } finally {
        active = null
    }

    suspend fun stream(
        history: List<ChatRequestMessage>,
        retry: Boolean,
        reasoning: (String) -> Unit,
        content: (String) -> Unit,
        receipt: JsonArray?,
        step: ChatStep,
        stopped: () -> Boolean,
    ) = if (local != null) {
        check(receipt == null)
        local.sendChatStreamResult(context, history, reasoning, content, stopped).map { StreamEnd(true) }
    } else {
        AutoGlmClient.sendChatStreamResult(
            apiKey = key, baseUrl = endpoint, model = model, messages = history,
            temperature = if (retry) 0.7f else null, onReasoningDelta = reasoning,
            onContentDelta = content, shouldStop = stopped, effort = effort, receipt = receipt,
            step = step, web = step.allowTools && tools.webEnabled(), shizuku = step.allowTools && tools.systemReady(),
            onActiveCall = { call ->
                active = call
                // Stop may race the registration of an in-flight call.
                if (stopped()) call?.cancel()
            },
        )
    }

    suspend fun punctuate(text: String): String {
        val messages = listOf(
            ChatRequestMessage(role = "system", content = "只添加中文标点，保留所有原文字词、数字和顺序。仅输出最终文本。"),
            ChatRequestMessage(role = "user", content = text),
        )
        val response = local?.sendChatResult(context, messages)
            ?: AutoGlmClient.sendChatResult(apiKey = key, baseUrl = endpoint, model = model,
                messages = messages, temperature = 0.0f)
        return response.getOrNull()?.trim()?.takeIf { punctuationOnly(text, it) } ?: text
    }
}

internal fun punctuationOnly(original: String, result: String): Boolean {
    fun characters(text: String) = text.filterNot { it in "，。！？；：,.!?;:、" || it.isWhitespace() }
    return result.isNotEmpty() && characters(result) == characters(original)
}

internal class ChatClient(
    private val context: Context,
    private val preferences: AppPreferencesRepository,
    private val local: LocalMnnInferenceEngine,
    private val downloader: ModelScopeModelDownloader,
) {
    private val encoder = AttachmentEncoder(context)

    suspend fun connect(
        profile: ChatProfile,
        images: Boolean,
        effort: ReasoningEffort = ReasoningEffort.DEFAULT,
    ): ChatConnection = withContext(Dispatchers.IO) {
        val model = profile.displayModel(images)
        if (profile.local) {
            if (!downloader.isQwen35ModelReady(context)) throw SetupRequired(R.string.m3t_sidebar_local_model_not_ready)
            return@withContext ChatConnection(context, local, "", "", model)
        }
        if (model.isBlank()) throw SetupRequired(R.string.settings_select_model_required)
        val key = try {
            preferences.providers.credential(profile) ?: throw SetupRequired(R.string.home_profile_changed)
        } catch (_: java.io.IOException) {
            throw SetupRequired(R.string.settings_vault_locked)
        }
        if (key.isBlank()) throw SetupRequired(
            if (profile.aries) R.string.settings_model_api_aries_login_required else R.string.settings_api_key_missing_entry,
        )
        val endpoint = profile.remoteEndpoint()
        val url = endpoint.toHttpUrlOrNull() ?: throw SetupRequired(R.string.home_invalid_endpoint)
        val insecure = !url.isHttps && url.host !in setOf("localhost", "127.0.0.1", "0.0.0.0", "::1")
        ChatConnection(context, null, key, endpoint, model, insecure, effort)
    }

    suspend fun history(messages: List<StoredMessageRecord>, plan: ContextPlan, retry: Boolean) =
        withContext(Dispatchers.IO) {
            buildList {
                add(ChatRequestMessage(role = "system", content = NativeAgent.chatPrompt()))
                if (retry) add(ChatRequestMessage(role = "system", content = "保留原问题语义，尝试以另一种方式回答。"))
                for (index in plan.indexes) {
                    val message = messages[index]
                    val content = if (message.isUser && message.attachments.isNotEmpty()) {
                        encoder.buildMessageWithAttachments(message.content, message.attachments, current = index == plan.target)
                    } else ChatContent.Text(message.content)
                    add(ChatRequestMessage(role = if (message.isUser) "user" else "assistant", content = content))
                }
            }
        }
}
