package com.ai.phoneagent.home

import com.ai.phoneagent.automation.TranscriptLine
import com.ai.phoneagent.data.local.ConversationRecord
import java.util.concurrent.atomic.AtomicLong

/** Immutable paging cursor. The live task and token stream never invalidate older messages. */
internal class MessageWindow(private val row: ConversationRecord, previous: MessageWindow? = null) {
    // A cursor is valid for the entire immutable prefix. Card state is sent
    // separately. Only an edit, truncation or conversation switch invalidates it.
    val version: Long = previous?.takeIf { it.prefixOf(row) }?.version ?: serial.incrementAndGet()

    private fun prefixOf(next: ConversationRecord): Boolean {
        if (next.id != row.id || next.messages.size < row.messages.size) return false
        return row.messages.indices.all { i ->
            val old = row.messages[i]
            val new = next.messages[i]
            old === new || old.card != null && new.card != null &&
                old.card.instruction == new.card.instruction && old.card.inspectApp == new.card.inspectApp &&
                old.automationBackground == new.automationBackground &&
                old.author == new.author && old.content == new.content &&
                old.isUser == new.isUser && old.thinking == new.thinking &&
                old.thinkingDurationMs == new.thinkingDurationMs && old.attachments == new.attachments
        }
    }

    private val firstPrompt = row.messages.indexOfFirst { it.isUser }
    val cardIndexes = row.messages.indices.filter { row.messages[it].card != null }

    fun page(conversation: Long, version: Long, before: Long): List<TranscriptLine>? {
        if (row.id != conversation || version != this.version || before !in 0L..row.messages.size.toLong()) return null
        val lines = ArrayList<TranscriptLine>()
        var remaining = 64 * 1024
        var index = before.toInt()
        while (index > 0 && lines.size < 24) {
            val record = row.messages[--index]
            val task = record.card
            val instruction = task?.instruction?.takeUnless { it == record.content }
            val size = record.content.length + (record.thinking?.length ?: 0) +
                (instruction?.length ?: 0) + (task?.inspectApp?.length ?: 0)
            if (lines.isNotEmpty() && size > remaining) break
            remaining -= size
            lines += TranscriptLine(
                index = index.toLong(), author = record.author, body = record.content,
                isUser = record.isUser, files = record.attachments.map { it.fileName },
                retryable = firstPrompt in 0..index && task == null,
                instruction = instruction, background = record.automationBackground, inspectApp = task?.inspectApp,
                thinking = record.thinking, thinkingMs = record.thinkingDurationMs,
            )
        }
        return lines
    }

    private companion object { val serial = AtomicLong() }
}

internal class MessageWindows {
    private var last: MessageWindow? = null

    fun next(row: ConversationRecord) = MessageWindow(row, last).also { last = it }
}
