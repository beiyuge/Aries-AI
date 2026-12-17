package com.ai.phoneagent.net

import com.ai.phoneagent.core.automation.AutomationRequest
import com.ai.phoneagent.core.automation.AutomationRequestFailure
import com.ai.phoneagent.core.automation.ReasoningEffort
import com.ai.phoneagent.core.config.AgentConfiguration
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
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
    config: AgentConfiguration,
    effort: ReasoningEffort,
    private val onTransfer: (Boolean?, Long) -> Unit = { _, _ -> },
) {
    private val endpoint = runCatching {
        (AutoGlmClient.normalizeBaseUrl(baseUrl) + "chat/completions").toHttpUrl()
    }.getOrNull()
    private val provider = CompletionProfile(
        endpoint?.host.orEmpty(), model, effort, stream = false,
        config.maxTokens, config.temperature, config.topP, config.frequencyPenalty,
    )
    private val plan get() = provider.plan
    val usingTextFallback get() = plan.text
    val reasoningUnsupported get() = plan.reasoning == "unsupported"
    val reasoningToggleOnly get() = plan.reasoning == "toggle"

    // DeepSeek requires its original reasoning_content with the assistant tool turn.
    // This never crosses the JNI boundary and is scoped to this provider and call ID.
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

    /** Validate the wire envelope only. Tool schemas and action authorization belong to Rust. */
    internal fun readMessage(body: String): JsonObject {
        val response = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
        val choice = (response?.get("choices") as? JsonArray)?.singleOrNull() as? JsonObject
            ?: throw IOException("Invalid model choices")
        val message = choice["message"] as? JsonObject ?: throw IOException("Missing assistant message")
        if ((message["role"] != null && message.string("role") != "assistant") ||
            (response["error"] ?: JsonNull) != JsonNull ||
            choice.string("finish_reason")?.let { it != "tool_calls" && it != "stop" } == true ||
            !message.string("refusal").isNullOrBlank()) {
            throw IOException("Incomplete model response")
        }
        return buildJsonObject {
            put("role", "assistant")
            if (usingTextFallback) {
                val calls = message["tool_calls"]
                if (calls != null && calls != JsonNull && (calls !is JsonArray || calls.isNotEmpty())) {
                    throw IOException("Unexpected native calls in JSON mode")
                }
                put("content", message.string("content")?.trim().orEmpty())
            } else {
                // Always distinguish native replies from text compatibility mode.
                // Rust validates the entire turn and replans empty or conflicting calls.
                val id = message.callIds()
                if (plan.preserveReasoning && id != null) {
                    message.string("reasoning_content")?.let { continuations.putIfAbsent(id, it) }
                }
                put("tool_calls", message["tool_calls"] as? JsonArray ?: JsonArray(emptyList()))
            }
        }
    }

    private fun JsonObject.callIds(): List<String>? {
        val calls = get("tool_calls") as? JsonArray ?: return null
        val ids = calls.map { (it as? JsonObject)?.string("id")?.takeIf(String::isNotBlank) ?: return null }
        return ids.takeIf { it.isNotEmpty() && it.distinct().size == it.size }
    }

    private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
}
