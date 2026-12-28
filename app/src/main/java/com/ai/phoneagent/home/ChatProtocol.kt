package com.ai.phoneagent.home

import com.ai.phoneagent.automation.ChatHandoff
import com.ai.phoneagent.automation.ChatStep
import com.ai.phoneagent.automation.NativeAgent
import com.ai.phoneagent.automation.ToolRequest
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.data.local.StoredMessageRecord
import com.ai.phoneagent.data.local.StoredTaskCard
import java.util.Base64
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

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
    @Transient val next: ChatStep? = null,
    @Transient val autoEligible: Boolean = false,
) {
    val handoff by lazy {
        if (calls.isEmpty() || invalidHandoff) null else ChatProtocol.nextDevice(calls)
    }
}

/** Only bounded results from runs bound to the live parent. No logs or credentials. */
@Serializable
internal data class ChildResult(
    val id: String, val goal: String, val status: String, val steps: Int, val summary: String,
) {
    constructor(id: String, task: TaskSnapshot) : this(
        id, task.goal, task.status.name, task.steps, task.message.preview(4096),
    )
}

@Serializable
private data class Batch(val calls: List<ToolRequest>, val completed: List<ChildResult>)

@Serializable
private data class Decision(val task: ChatHandoff?)

@Serializable
private data class Receipt(
    val batch: Batch, val reads: Map<String, JsonObject>, val skipped: String, val content: String,
    @SerialName("reasoning_content") val reasoning: String?,
)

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

    private fun batch(calls: List<ToolRequest>, completed: List<ChildResult>) =
        Batch(calls.map { it.copy(io = null) }, completed)

    fun nextDevice(calls: List<ToolRequest>, completed: List<ChildResult> = emptyList()): ChatHandoff? {
        val input = Json.encodeToString(batch(calls, completed))
        return Json.decodeFromString<Decision>(checkNotNull(NativeAgent.nextDevice(input))).task
    }

    /** Rust closes every original ID in wire order, including any unexecuted suffix. */
    fun receipt(reply: ChatReply, completed: List<ChildResult> = emptyList(), skipped: String = ""): JsonArray {
        val input = Receipt(batch(reply.calls, completed), reply.reads, skipped, reply.text, reply.reasoningContinuation)
        val raw = checkNotNull(NativeAgent.toolReceipt(Json.encodeToString(input)))
        val turn = Json.decodeFromString<JsonArray>(raw)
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
