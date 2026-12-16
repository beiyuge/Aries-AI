package com.ai.phoneagent.net

import com.ai.phoneagent.automation.NativeAgent
import com.ai.phoneagent.core.automation.AutomationRequest
import com.ai.phoneagent.core.automation.AutomationRequestFailure
import com.ai.phoneagent.core.automation.ReasoningEffort
import com.ai.phoneagent.core.config.AgentConfiguration
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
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
    @Serializable
    private data class Plan(
        val fields: JsonObject,
        val disabled: Set<String>,
        val text: Boolean,
        val reasoning: String,
        val preserveReasoning: Boolean,
    )

    // Host name only. The URL, authentication headers and conversation stay in the transport.
    private val profile = buildJsonObject {
        put("host", endpoint?.host.orEmpty())
        put("model", AutoGlmClient.resolveModel(model))
        put("effort", effort.wire)
        config.maxTokens?.let { put("maxTokens", it) }
        config.temperature?.let { put("temperature", it) }
        config.topP?.let { put("topP", it) }
        config.frequencyPenalty?.let { put("frequencyPenalty", it) }
    }
    private var plan = checkNotNull(negotiate(profile))
    val usingTextFallback get() = plan.text
    val reasoningUnsupported get() = plan.reasoning == "unsupported"
    val reasoningToggleOnly get() = plan.reasoning == "toggle"

    private fun negotiate(input: JsonObject): Plan? =
        NativeAgent.providerPlan(input.toString())?.let { Json.decodeFromString<Plan>(it) }

    // DeepSeek requires its original reasoning_content with the assistant tool turn.
    // This never crosses the JNI boundary and is scoped to this provider and call ID.
    private val continuations = mutableMapOf<String, String>()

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
            // Rust permits renegotiation only after a specific 400/422 rejection.
            plan = negotiate(buildJsonObject {
                profile.forEach { (name, field) -> put(name, field) }
                put("disabled", Json.encodeToJsonElement(plan.disabled))
                put("rejection", buildJsonObject {
                    put("status", response.code)
                    put("body", response.body)
                })
            }) ?: throw AutomationRequestFailure(false, message = "HTTP ${response.code}")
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
        val active = mutableSetOf<String>()
        val result = messages.map { raw ->
            val message = raw as? JsonObject ?: return@map raw
            val id = message.callId()?.takeIf { message.string("role") == "assistant" } ?: return@map raw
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
                val text = message.string("content")?.trim()?.takeIf { it.isNotBlank() }
                    ?: throw IOException("Missing JSON response")
                put("content", text)
            } else {
                // Always distinguish native replies from text compatibility mode.
                // Rust diagnoses zero, multiple, malformed or unauthorized calls.
                val id = message.callId()?.takeIf(String::isNotBlank)
                if (plan.preserveReasoning && id != null) {
                    message.string("reasoning_content")?.let { continuations[id] = it }
                }
                put("tool_calls", message["tool_calls"] as? JsonArray ?: JsonArray(emptyList()))
            }
        }
    }

    private fun JsonObject.callId() =
        ((get("tool_calls") as? JsonArray)?.singleOrNull() as? JsonObject)?.string("id")

    private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
}
