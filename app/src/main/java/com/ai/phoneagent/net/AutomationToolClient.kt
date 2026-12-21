package com.ai.phoneagent.net

import com.ai.phoneagent.core.automation.AutomationRequest
import com.ai.phoneagent.core.automation.AutomationRequestFailure
import com.ai.phoneagent.core.automation.ReasoningEffort
import com.ai.phoneagent.automation.NativeAgent
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * One client per run. Native chat/completions requests carry the Rust-selected tool set,
 * assistant calls and matching tool receipts. Only the HTTP connection pool is shared.
 */
internal class AutomationToolClient(
    private val apiKey: String,
    baseUrl: String,
    model: String,
    effort: ReasoningEffort,
    private val review: Boolean = false,
    private val onTransfer: (Boolean?, Long) -> Unit = { _, _ -> },
) {
    private val endpoint = runCatching {
        (AutoGlmClient.normalizeBaseUrl(baseUrl) + "chat/completions").toHttpUrl()
    }.getOrNull()
    private val provider = CompletionProfile(endpoint?.host.orEmpty(), model, effort, stream = false, review = review)
    private val plan get() = provider.plan
    val usingTextFallback get() = plan.text
    val reasoningUnsupported get() = plan.reasoning == "unsupported"
    val reasoningToggleOnly get() = plan.reasoning == "toggle"

    // DeepSeek requires its original reasoning_content with the assistant tool turn.
    // Never put this provider-only value in a device event, the task log or a saved chat.
    private val continuations = mutableMapOf<List<String>, String>()

    suspend fun request(request: AutomationRequest): JsonObject {
        val url = endpoint ?: throw IOException("Invalid model endpoint")
        while (true) {
            currentCoroutineContext().ensureActive()
            val body = try {
                payload(request)
            } catch (_: RuntimeException) {
                throw IOException("Invalid automation transcript")
            }
            val response = try {
                AutoGlmClient.postAutomationChat(apiKey, url, body, onTransfer)
            } catch (_: IllegalArgumentException) {
                throw IOException("Invalid model request")
            }
            if (response.code in 200..299) return readMessage(response.body)
            if (!provider.rejected(response.code, response.body)) {
                throw AutomationRequestFailure(false, message = "HTTP ${response.code}")
            }
        }
    }

    internal fun payload(request: AutomationRequest): JsonObject = buildJsonObject {
        plan.fields.forEach { (name, field) -> put(name, field) }
        if (plan.text) {
            continuations.clear()
            put("messages", Json.encodeToJsonElement(request.asTextMessages()))
        } else {
            put("messages", withContinuations(request.messages))
            put("tools", request.tools)
        }
    }

    private fun withContinuations(messages: JsonArray): JsonArray {
        if (continuations.isEmpty()) return messages
        val active = mutableSetOf<List<String>>()
        val result = messages.map { raw ->
            val message = raw as? JsonObject ?: return@map raw
            val id = message.callIds()?.takeIf { message.string("role") == "assistant" } ?: return@map raw
            val saved = continuations[id] ?: return@map raw
            active += id
            JsonObject(message + ("reasoning_content" to JsonPrimitive(saved)))
        }
        continuations.keys.retainAll(active)
        return JsonArray(result)
    }

    @Serializable
    private class Reply(val message: JsonObject, val continuation: String?)

    internal fun readMessage(body: String): JsonObject {
        val data = NativeAgent.readCompletion(body, plan.text, plan.preserveReasoning, review)
            ?: throw IOException("Invalid model completion")
        val reply = Json.decodeFromString<Reply>(data)
        reply.continuation?.let { value ->
            reply.message.callIds()?.let { continuations.putIfAbsent(it, value) }
        }
        return reply.message
    }

    private fun JsonObject.callIds(): List<String>? {
        val calls = get("tool_calls") as? JsonArray ?: return null
        val ids = calls.map { (it as? JsonObject)?.string("id")?.takeIf(String::isNotBlank) ?: return null }
        return ids.takeIf { it.isNotEmpty() && it.distinct().size == it.size }
    }

    private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
}
