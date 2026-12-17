package com.ai.phoneagent.automation

import androidx.annotation.Keep
import com.ai.phoneagent.core.config.AgentConfiguration
import com.ai.phoneagent.core.automation.ScreenMode
import com.ai.phoneagent.core.automation.ReasoningEffort
import com.ai.phoneagent.core.automation.alarm.ClockGoal
import com.ai.phoneagent.core.automation.alarm.ReviewedAlarm
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

@Keep
internal object NativeAgent {
    init { System.loadLibrary("aries_android") }
    external fun pickerLayout(snapshot: String): String?
    external fun parseAlarm(goal: String, editor: Boolean): String?
    external fun changeProviders(request: String): String?
    external fun discoverModels(listing: String): String?
    external fun providerPlan(profile: String): String?
    external fun readStream(port: ChatPort, catalog: String, progress: String): String?
    external fun webData(raw: String, search: Boolean, html: Boolean): String?
    external fun toolReceipt(input: String): String?
    external fun localDelta(state: String, chunk: String, elapsed: Long, finish: Boolean): String?
    external fun textMessages(input: String): String?
    external fun chatPrompt(): String
    external fun probeOk(raw: String): Boolean
    external fun readChat(raw: String, stored: Boolean): String?
    external fun previewChat(raw: String): String?
    external fun chatContext(roles: String, retry: Int): String?
    external fun canUseCountdown(instruction: String): Boolean
    external fun run(config: String, port: NativePort): String?
}

/** Synchronous on a single I/O worker. JNI never holds a JVM reference after run returns. */
@Keep
internal fun interface NativePort {
    @Keep fun exchange(turn: String): String
}

@Keep
internal interface ChatPort {
    @Keep fun line(): String?
    @Keep fun delta(reasoning: String, content: String)
}

@Serializable
internal data class ChatHandoff(
    val id: String, val instruction: String, val background: Boolean, val inspectApp: String? = null,
)

@Serializable
internal data class ToolRequest(
    val id: String, val name: String, val arguments: JsonObject,
    val io: JsonObject? = null,
) {
    val handoff get() = if (name != "run_automation") null else ChatHandoff(
        id, arguments.getValue("instruction").jsonPrimitive.content,
        arguments.getValue("background").jsonPrimitive.boolean,
        arguments["inspect_app"]?.jsonPrimitive?.content,
    )
}

/** Opaque continuation returned by Rust. Kept for one request only. */
@Serializable
internal data class ChatStep(
    val allowTools: Boolean,
    val progress: JsonObject = JsonObject(emptyMap()),
    val hint: String? = null,
)

@Serializable
internal data class StreamEnd(
    val received: Boolean,
    val calls: List<ToolRequest> = emptyList(),
    val invalidHandoff: Boolean = false,
    val next: ChatStep? = null,
    val autoEligible: Boolean = false,
    val preserveReasoning: Boolean = false,
)

internal fun canUseCountdown(instruction: String): Boolean = try {
    NativeAgent.canUseCountdown(instruction)
} catch (_: LinkageError) {
    false
}

enum class AutomationLevel { CAUTIOUS, BALANCED, CONVENIENT, FULL }

internal class RunSpec(
    val runId: String,
    val goal: String,
    config: AgentConfiguration,
    val level: AutomationLevel,
    val apiKey: String,
    val baseUrl: String,
    val model: String,
    val local: Boolean,
    val background: Boolean? = null,
    val reviewedAlarm: ReviewedAlarm? = null,
    val clockGoal: ClockGoal? = null,
    val reasoningEffort: ReasoningEffort = ReasoningEffort.DEFAULT,
    val inspectApp: String? = null,
) {
    val modelRequired: Boolean get() = reviewedAlarm == null && clockGoal?.verifyList != true
    val config = if (level == AutomationLevel.FULL) {
        config.copy(sensitiveKeywords = AgentConfiguration.credentials)
    } else config

    fun configJson() = buildJsonObject {
        put("runId", runId)
        put("goal", goal)
        inspectApp?.let { put("inspectApp", it) }
        (reviewedAlarm?.goal ?: clockGoal)?.let { alarm ->
            put(if (reviewedAlarm != null) "reviewedAlarm" else "clockGoal", buildJsonObject {
                put("package", alarm.packageName)
                reviewedAlarm?.let { put("key", it.key) }
                put("time", buildJsonObject {
                    put("hour", alarm.occurrence.hour)
                    put("minute", alarm.occurrence.minute)
                })
            })
        }
        background?.let { put("background", it) }
        put("backgroundAvailable", config.screenMode != ScreenMode.ACCESSIBILITY)
        put("idleTimeoutMs", config.idleTimeoutMs)
        put("level", level.name)
        put("cloud", modelRequired && !local)
        put("verifyAlarmList", clockGoal?.verifyList == true)
        put("reasoningEffort", reasoningEffort.wire)
        put("maxSteps", config.maxSteps)
        put("maxModelRetries", config.maxModelRetries)
        put("retryDelayMs", config.modelRetryBaseDelayMs)
        put("maxHistoryTurns", config.maxHistoryTurns)
        put("maxContextTokens", config.maxContextTokens)
    }
}

internal fun signal(type: String) = buildJsonObject { put("type", type) }
internal fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content
