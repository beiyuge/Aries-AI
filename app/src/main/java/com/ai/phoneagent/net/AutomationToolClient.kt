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
    private val config: AgentConfiguration,
    private val effort: ReasoningEffort,
    private val onTransfer: (Boolean?, Long) -> Unit = { _, _ -> },
) {
    private val endpoint = runCatching {
        (AutoGlmClient.normalizeBaseUrl(baseUrl) + "chat/completions").toHttpUrl()
    }.getOrNull()
    private val model = AutoGlmClient.resolveModel(model)
    private val host = endpoint?.host.orEmpty()
    private val phoneModel = this.model.equals(AutoGlmClient.PHONE_MODEL, ignoreCase = true)
    private val openAiReasoner = this.model.lowercase().let {
        it.startsWith("gpt-5") || it.startsWith("o1") || it.startsWith("o3") || it.startsWith("o4")
    }
    private val glm = host == "open.bigmodel.cn" || host == "api.z.ai"
    private val deepSeek = host == "api.deepseek.com"
    private val reasoningKey = when {
        deepSeek || glm -> "thinking"
        host.endsWith(".aliyuncs.com") && "dashscope" in host -> "enable_thinking"
        else -> "reasoning_effort"
    }
    private val disabled = mutableSetOf<String>()
    val usingTextFallback get() = phoneModel || "tools" in disabled
    val reasoningUnsupported get() = effort != ReasoningEffort.DEFAULT && (phoneModel || reasoningKey in disabled)
    val reasoningToggleOnly get() = !reasoningUnsupported && reasoningKey != "reasoning_effort" &&
        effort != ReasoningEffort.DEFAULT && effort != ReasoningEffort.NONE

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
            // The transport only returns 400/422 here. Each retry permanently removes a
            // previously sent, explicitly rejected option. No model output is replayed.
            val rejected = rejectedOptions(response.body).filter { it in body }
            if (!disabled.addAll(rejected)) {
                throw AutomationRequestFailure(false, message = "HTTP ${response.code}")
            }
        }
    }

    internal fun payload(request: AutomationRequest): JsonObject = buildJsonObject {
        put("model", model)
        put("stream", false)
        if (usingTextFallback) {
            continuations.clear()
            put("messages", Json.encodeToJsonElement(request.asTextMessages()))
        } else {
            put("messages", withContinuations(request.messages))
            put("tools", request.tools)
            // GLM accepts auto selection. Other providers can reject forced selection
            // without losing their native tool schemas and results.
            if (!glm && "tool_choice" !in disabled) put("tool_choice", "required")
            if (!glm && "parallel_tool_calls" !in disabled) put("parallel_tool_calls", false)
        }
        if (effort != ReasoningEffort.DEFAULT && !reasoningUnsupported) {
            val enabled = effort != ReasoningEffort.NONE
            when (reasoningKey) {
                "thinking" -> put(reasoningKey, buildJsonObject { put("type", if (enabled) "enabled" else "disabled") })
                "enable_thinking" -> put(reasoningKey, enabled)
                else -> put(reasoningKey, effort.wire)
            }
        }
        config.maxTokens?.let { put(if (openAiReasoner) "max_completion_tokens" else "max_tokens", it) }
        if (!openAiReasoner && !glm && (effort == ReasoningEffort.DEFAULT || reasoningUnsupported)) {
            config.temperature?.let { put("temperature", it) }
            config.topP?.let { put("top_p", it) }
            config.frequencyPenalty?.let { put("frequency_penalty", it) }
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
                if (deepSeek && id != null) {
                    message.string("reasoning_content")?.let { continuations[id] = it }
                }
                put("tool_calls", message["tool_calls"] as? JsonArray ?: JsonArray(emptyList()))
            }
        }
    }

    private fun JsonObject.callId() =
        ((get("tool_calls") as? JsonArray)?.singleOrNull() as? JsonObject)?.string("id")

    private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun rejectedOptions(body: String): Set<String> {
        val options = setOf("tool_choice", "parallel_tool_calls", "tools", reasoningKey)
        val root = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
        // A truncated error may contain an echoed request. Never infer capability from it.
        if (root == null && body.trimStart().firstOrNull() in listOf('{', '[')) return emptySet()
        val error = root?.get("error") as? JsonObject ?: root
        val details = error?.get("detail") as? JsonArray
        if (details != null) {
            return details.mapNotNullTo(mutableSetOf()) { raw ->
                val item = raw as? JsonObject ?: return@mapNotNullTo null
                val path = item["loc"] as? JsonArray ?: return@mapNotNullTo null
                if (path.size != 1 && !(path.size == 2 && path.first() == JsonPrimitive("body"))) {
                    return@mapNotNullTo null
                }
                val key = (path.last() as? JsonPrimitive)?.content ?: return@mapNotNullTo null
                val reason = item.string("type")
                val forbidden = reason == "extra_forbidden" || reason == "value_error.extra"
                key.takeIf { it in options && (forbidden || (it != "tools" && reason == "literal_error")) }
            }
        }
        val message = if (error == null) body else
            error.string("message") ?: error.string("detail") ?: error.string("error").orEmpty()
        val code = error?.string("code").orEmpty()
        val param = error?.string("param")?.takeIf { it.isNotBlank() }
        if (param != null && param !in options) return emptySet()
        if (param == "tools" && code in setOf("unsupported_parameter", "unknown_parameter")) return setOf("tools")
        if (param != null && param != "tools" && code == "invalid_value") return setOf(param)
        if (!unsupported.containsMatchIn("$code $message")) return emptySet()
        if (param != null && param != "tools") return setOf(param)
        // "tool_choice is unsupported when tools are supplied" rejects only tool_choice.
        // A nested schema error is never permission to remove the entire tools array.
        val optional = options.filterTo(mutableSetOf()) {
            it != "tools" && Regex("(?<![a-z0-9_])$it(?![a-z0-9_])", RegexOption.IGNORE_CASE).containsMatchIn(message)
        }
        if (optional.isNotEmpty()) return optional
        return if (toolsRejected.containsMatchIn(message)) setOf("tools") else emptySet()
    }

    private companion object {
        val unsupported = Regex(
            "unsupported|not supported|does not support|doesn't support|not allowed|not permitted|unknown[_ ](field|argument|parameter)|" +
                "unrecognized|unexpected keyword argument|extra_forbidden|only supports?|must be set to|supported values|不支持|未知参数|不允许|仅支持|只支持",
            RegexOption.IGNORE_CASE,
        )
        val toolsRejected = Regex(
            """(?:unsupported|does not support|doesn't support|unknown|unrecognized|unexpected keyword|不支持|未知参数)[\s:'"]*(?:(?:parameter|field|argument|参数)[\s:'"]*)?tools(?![\w\[]|\.\w)""" +
                """|(?<![\w.])tools['"\s]*(?:is |are |参数)?(?:not supported|unsupported|not allowed|not permitted|不支持)""",
            RegexOption.IGNORE_CASE,
        )
    }
}
