package com.ai.phoneagent.home

import com.ai.phoneagent.automation.ChatHandoff
import com.ai.phoneagent.automation.NativeAgent
import com.ai.phoneagent.data.local.StoredMessageRecord
import com.ai.phoneagent.data.local.StoredTaskCard
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class ChatReply(
    val text: String,
    val thinking: String?,
    val handoff: ChatHandoff?,
    val invalidHandoff: Boolean,
    val legacy: LegacyCard?,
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
