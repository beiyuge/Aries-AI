package com.ai.phoneagent.preview

import androidx.annotation.Keep
import com.ai.phoneagent.core.automation.ScreenMode
import com.ai.phoneagent.core.config.AgentConfiguration
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

@Keep
internal object NativeAgent {
    init { System.loadLibrary("aries_android") }
    external fun canUseCountdown(instruction: String): Boolean
    external fun open(config: String): Long
    external fun step(handle: Long, event: String): String?
    external fun close(handle: Long)
}

internal fun canUseCountdown(instruction: String): Boolean = try {
    NativeAgent.canUseCountdown(instruction)
} catch (_: LinkageError) {
    false
}

enum class PreviewLevel { CAUTIOUS, BALANCED, CONVENIENT }

internal class RunSpec(
    val runId: String,
    val goal: String,
    val config: AgentConfiguration,
    val level: PreviewLevel,
    val apiKey: String,
    val baseUrl: String,
    val model: String,
    val local: Boolean,
    val enforceDescription: Boolean,
    val mirrorToChat: Boolean,
) {
    val mode = when {
        config.useBackgroundVirtualDisplay -> ScreenMode.VIRTUAL
        config.useShizukuInteraction -> ScreenMode.SHIZUKU
        else -> ScreenMode.ACCESSIBILITY
    }

    fun configJson(launch: String) = buildJsonObject {
        put("runId", runId)
        put("goal", goal)
        put("launch", launch)
        put("mode", mode.name)
        put("level", level.name)
        put("cloud", !local)
        put("requireDescription", enforceDescription)
        put("maxSteps", config.maxSteps)
        put("maxActionRepairs", config.maxActionRepairs)
        put("maxParseRepairs", config.maxParseRepairs)
        put("maxModelRetries", config.maxModelRetries)
        put("retryDelayMs", config.modelRetryBaseDelayMs)
        put("maxHistoryTurns", config.maxHistoryTurns)
        put("maxContextTokens", config.maxContextTokens)
    }
}

internal fun signal(type: String) = buildJsonObject { put("type", type) }
internal fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content

/** One handle belongs to one serial event consumer. There is no cross-run JNI callback. */
internal class RustSession(private val spec: RunSpec, launch: String) : AutoCloseable {
    private val handle = NativeAgent.open(spec.configJson(launch).toString()).also { check(it != 0L) }
    var steps = 0
        private set
    var sequence = 0L
        private set

    fun next(event: JsonObject): JsonObject {
        val request = buildJsonObject {
            put("runId", spec.runId)
            put("sequence", ++sequence)
            put("event", event)
        }
        val raw = checkNotNull(NativeAgent.step(handle, request.toString()))
        val response = Json.parseToJsonElement(raw).jsonObject
        check(response.string("runId") == spec.runId && response.getValue("sequence").jsonPrimitive.long == sequence)
        steps = response.getValue("steps").jsonPrimitive.int
        return response.getValue("effect").jsonObject
    }

    override fun close() = NativeAgent.close(handle)
}
