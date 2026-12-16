package com.ai.phoneagent.home

import com.ai.phoneagent.automation.TranscriptLine
import com.ai.phoneagent.data.local.ConversationRecord
import java.util.concurrent.atomic.AtomicLong

/** Immutable paging cursor. The live task and token stream never invalidate older messages. */
internal class MessageWindow(private val row: ConversationRecord) {
    val version = serial.incrementAndGet()
    private val firstPrompt = row.messages.indexOfFirst { it.isUser }
    val cardIndexes = row.messages.indices.filter { row.messages[it].card != null }

    fun page(conversation: Long, version: Long, before: Long): List<TranscriptLine>? {
        if (row.id != conversation || version != this.version || before !in 0L..row.messages.size.toLong()) return null
        val lines = ArrayList<TranscriptLine>()
        var remaining = 64 * 1024
        var index = before.toInt()
        while (index > 0 && lines.size < 24) {
            val record = row.messages[--index]
            val size = record.content.length + (record.thinking?.length ?: 0)
            if (lines.isNotEmpty() && size > remaining) break
            remaining -= size
            lines += TranscriptLine(
                index = index.toLong(), author = record.author, body = record.content,
                isUser = record.isUser, files = record.attachments.map { it.fileName },
                retryable = firstPrompt in 0..index && record.card == null,
                thinking = record.thinking, thinkingMs = record.thinkingDurationMs,
            )
        }
        return lines
    }

    private companion object { val serial = AtomicLong() }
}
