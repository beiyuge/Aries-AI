package com.ai.phoneagent.home

import com.ai.phoneagent.automation.ChatStep
import com.ai.phoneagent.automation.ToolRequest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import com.ai.phoneagent.automation.NativeAgent
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.data.local.StoredMessageRecord
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import com.ai.phoneagent.data.local.StoredTaskCard
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class ChatReply(
    val text: String,
    val thinking: String?,
    val calls: List<ToolRequest> = emptyList(),
    val invalidHandoff: Boolean,
    val legacy: LegacyCard?,
    val reasoningContinuation: String? = null,
    val reads: Map<String, JsonObject> = emptyMap(),
    val previous: JsonArray? = null,
    @kotlinx.serialization.Transient val next: ChatStep? = null,
    @kotlinx.serialization.Transient val autoEligible: Boolean = false,
) {
    val devices get() = calls.mapNotNull { it.handoff }
    val handoff get() = devices.firstOrNull()
}

@Serializable
internal data class LegacyCard(
    val instruction: String,
    val confirmed: Boolean,
    val rejected: Boolean,
    val encodedLogs: List<String>,
)

@Serializable
internal data class ContextPlan(val target: Int, val indexes: List<Int>)

internal object ChatProtocol {
    fun answer(raw: String): ChatReply = read(raw, stored = false)

    /** Role and tool_call_id come from the validated call, never from the task output. */
    fun receipt(reply: ChatReply, tasks: Map<String, TaskSnapshot> = emptyMap()): JsonArray {
        val input = buildJsonObject {
            put("content", reply.text)
            reply.reasoningContinuation?.let { put("reasoning_content", it) }
            put("calls", Json.encodeToJsonElement(reply.calls.map { it.copy(io = null) }))
            put("results", buildJsonArray {
                for (call in reply.calls) add(buildJsonObject {
                    put("id", call.id)
                    val device = call.handoff
                    if (device != null) {
                        val task = tasks.getValue(device.id)
                        require(task.status.isTerminal && task.goal == device.instruction)
                        put("task", buildJsonObject {
                            put("status", task.status.name)
                            put("steps", task.steps)
                            put("summary", task.message.preview(4096))
                        })
                    } else put("read", reply.reads.getValue(call.id))
                })
            })
        }
        val turn = Json.decodeFromString<JsonArray>(checkNotNull(NativeAgent.toolReceipt(input.toString())))
        return reply.previous?.let { JsonArray(it + turn) } ?: turn
    }

    fun preview(raw: String): ChatReply =
        Json.decodeFromString(checkNotNull(NativeAgent.previewChat(raw)))

    private fun read(raw: String, stored: Boolean): ChatReply =
        Json.decodeFromString(checkNotNull(NativeAgent.readChat(raw, stored)))

    fun restore(message: StoredMessageRecord): StoredMessageRecord {
        if (message.structured || message.isUser) return message
        val reply = read(message.content, stored = true)
        val card = reply.legacy?.let { old ->
            val logs = old.encodedLogs.mapNotNull { payload ->
                runCatching { Base64.getDecoder().decode(payload).decodeToString(throwOnInvalidSequence = true).trim() }
                    .getOrNull()?.takeIf(String::isNotBlank)
            }
            StoredTaskCard(old.instruction, old.rejected,
                // A previously confirmed command must never become a fresh pending request.
                outcome = if (old.confirmed && message.runId == null) "INTERRUPTED" else null, logs = logs.takeLast(80))
        }
        return message.copy(content = reply.text, thinking = reply.thinking, card = card, structured = true)
    }

    fun plan(messages: List<StoredMessageRecord>, retryIndex: Int?): ContextPlan? {
        if (retryIndex != null && retryIndex !in messages.indices) return null
        val roles = messages.map {
            when {
                it.isUser -> "user"
                it.card != null -> "local"
                it.notice || it.content.isBlank() -> "notice"
                else -> "assistant"
            }
        }
        val raw = NativeAgent.chatContext(Json.encodeToString(roles), retryIndex ?: -1) ?: return null
        return Json.decodeFromString<ContextPlan>(raw).takeIf { plan ->
            plan.target in messages.indices && messages[plan.target].isUser &&
                plan.indexes.lastOrNull() == plan.target && plan.indexes.size <= 20 &&
                plan.indexes.all { it in 0..plan.target && (roles[it] == "user" || roles[it] == "assistant") }
        }
    }
}
