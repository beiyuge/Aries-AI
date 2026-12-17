package com.ai.phoneagent.home

import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.data.local.ConversationRecord
import com.ai.phoneagent.data.local.StoredMessageRecord
import com.ai.phoneagent.data.local.StoredTaskCard
import com.ai.phoneagent.navigation.initialConversationId

/** Immutable snapshots are shared with Room. Changing selection never retargets an in-flight turn. */
internal data class ConversationBook(val rows: List<ConversationRecord>, val activeId: Long) {
    val active: ConversationRecord get() = rows.first { it.id == activeId }

    companion object {
        fun open(rows: List<ConversationRecord>, saved: Long?, restore: Boolean, now: Long): ConversationBook {
            require(rows.map { it.id }.distinct().size == rows.size)
            val id = initialConversationId(rows, saved ?: -1, restore)
            return ConversationBook(rows, id ?: -1).let { if (id != null) it else it.newChat(now) }
        }
    }

    fun newChat(now: Long, avoid: Long? = null): ConversationBook {
        val empty = rows.firstOrNull { it.messages.isEmpty() }
        if (empty != null) return copy(activeId = empty.id)
        var id = now
        while (id == avoid || rows.any { it.id == id }) id++
        return ConversationBook(listOf(ConversationRecord(id, "", emptyList(), now)) + rows, id)
    }

    fun select(id: Long): ConversationBook = if (rows.any { it.id == id }) copy(activeId = id) else this

    fun delete(id: Long, now: Long): ConversationBook {
        val rest = copy(rows = rows.filterNot { it.id == id })
        return if (id == activeId) rest.newChat(now, avoid = id) else rest
    }

    fun update(id: Long, edit: (ConversationRecord) -> ConversationRecord): ConversationBook {
        val index = rows.indexOfFirst { it.id == id }
        if (index < 0) return this
        val row = edit(rows[index])
        if (row == rows[index]) return this
        require(row.id == id)
        return copy(rows = rows.toMutableList().apply { set(index, row) })
    }

    /** Only the card bound to this run is eligible, even after switching chats. */
    fun receipt(task: TaskSnapshot): ConversationBook {
        if (!task.status.isTerminal || task.runId.isBlank()) return this
        val owner = rows.singleOrNull { row -> row.messages.any { it.runId == task.runId && it.card != null } }
            ?: return this
        return update(owner.id) { row ->
            val i = row.messages.indices.singleOrNull { row.messages[it].runId == task.runId && row.messages[it].card != null }
                ?: return@update row
            val old = row.messages[i]
            val card = checkNotNull(old.card)
            if (card.rejected || card.instruction != task.goal || card.outcome != null) return@update row
            row.replace(i, old.copy(card = card.copy(outcome = task.status.name, logs = task.chatLog())))
        }
    }

    /** A process restart may leave a card whose run has been superseded. Never replay it. */
    fun reconcile(task: TaskSnapshot?): ConversationBook {
        val saved = if (task != null) receipt(task) else this
        val restored = saved.rows.transformMessages { message ->
            val card = message.card
            if (message.runId != null && card != null && card.outcome == null &&
                (message.runId != task?.runId || card.instruction != task.goal || task.status.isTerminal)) {
                message.copy(card = card.copy(outcome = TaskStatus.INTERRUPTED.name))
            } else message
        }
        return if (restored === saved.rows) saved else saved.copy(rows = restored)
    }
}

/** The archive uses snapshot identity to skip unchanged Room rows, even on cold start. */
internal fun List<ConversationRecord>.transformMessages(
    transform: (StoredMessageRecord) -> StoredMessageRecord,
): List<ConversationRecord> = mapChanges { row ->
    val messages = row.messages.mapChanges(transform)
    if (messages === row.messages) row else row.copy(messages = messages)
}

private inline fun <T : Any> List<T>.mapChanges(transform: (T) -> T): List<T> {
    var result: MutableList<T>? = null
    forEachIndexed { index, old ->
        val value = transform(old)
        if (value !== old) {
            val output = result ?: toMutableList().also { result = it }
            output[index] = value
        }
    }
    return result ?: this
}

internal fun String.preview(limit: Int): String =
    if (length <= limit) this else take(if (this[limit - 1].isHighSurrogate()) limit - 1 else limit)

internal fun TaskSnapshot.chatLog(): List<String> =
    // Selected page excerpts go to the live parent only, never the stored execution log.
    (if (status == TaskStatus.OBSERVED) log.lines() else log.lines() + message).map(String::trim).filter(String::isNotEmpty).takeLast(80).map { it.preview(1024) }

internal fun ConversationRecord.replace(index: Int, message: StoredMessageRecord): ConversationRecord =
    copy(messages = messages.toMutableList().apply { set(index, message) })

internal fun ConversationRecord.turn(messages: List<StoredMessageRecord>, now: Long): ConversationRecord {
    val last = messages.last()
    require(last.isUser || (last.card != null && last.runId != null))
    val label = last.content.ifBlank { last.attachments.firstOrNull()?.fileName.orEmpty() }
    return copy(
        title = if (messages.size == 1 || title.isBlank()) label.preview(18) else title,
        updatedAt = now,
        messages = messages.map { msg ->
            val task = msg.card
            if (task != null && !task.rejected && task.outcome == null && msg.runId == null) {
                msg.copy(card = task.copy(rejected = true))
            } else msg
        },
    )
}

internal fun ChatReply.messages(author: String, duration: Long, fallback: String): List<StoredMessageRecord> = buildList {
    val body = if (invalidHandoff) listOf(text, fallback).filter(String::isNotBlank).joinToString("\n\n") else text
    if (body.isNotBlank() || !thinking.isNullOrBlank()) {
        add(StoredMessageRecord(author, body, false, thinkingDurationMs = duration, thinking = thinking, structured = true))
    }
    handoff?.let { request ->
        add(StoredMessageRecord(author, request.instruction, false, automationBackground = request.background,
            card = StoredTaskCard(request.instruction, inspectApp = request.inspectApp), structured = true))
    }
}
