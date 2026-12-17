package com.ai.phoneagent.net

import com.ai.phoneagent.automation.NativeAgent
import com.ai.phoneagent.core.automation.ReasoningEffort
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

/** One Rust provider negotiation per task or chat request. Messages, keys and URLs stay in the transport. */
internal class CompletionProfile(
    host: String,
    model: String,
    effort: ReasoningEffort,
    stream: Boolean,
    maxTokens: Int?,
    temperature: Float?,
    topP: Float?,
    frequencyPenalty: Float?,
    delegate: Boolean = false,
    web: Boolean = false,
    shizuku: Boolean = false,
) {
    @Serializable
    data class Plan(
        val fields: JsonObject,
        val disabled: Set<String>,
        val text: Boolean,
        val reasoning: String,
        val preserveReasoning: Boolean,
        val mainTools: JsonObject? = null,
    )

    private val profile = buildJsonObject {
        put("host", host)
        put("model", AutoGlmClient.resolveModel(model))
        put("effort", effort.wire)
        put("stream", stream)
        put("delegate", delegate)
        put("web", web)
        put("shizuku", shizuku)
        maxTokens?.let { put("maxTokens", it) }
        temperature?.let { put("temperature", it) }
        topP?.let { put("topP", it) }
        frequencyPenalty?.let { put("frequencyPenalty", it) }
    }
    var plan = checkNotNull(negotiate(profile))
        private set

    private fun negotiate(input: JsonObject) =
        NativeAgent.providerPlan(input.toString())?.let { Json.decodeFromString<Plan>(it) }

    /** Rust only accepts a rejection of a field actually sent. Disabled fields never return. */
    fun rejected(status: Int, body: String?): Boolean {
        if ((status != 400 && status != 422) || body.isNullOrBlank() || body.length > 65536) return false
        plan = negotiate(buildJsonObject {
            profile.forEach { (name, field) -> put(name, field) }
            put("disabled", Json.encodeToJsonElement(plan.disabled))
            put("rejection", buildJsonObject {
                put("status", status)
                put("body", body)
            })
        }) ?: return false
        return true
    }
}
