package com.ai.phoneagent.data.local

import android.content.Context
import androidx.room.withTransaction
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * 会话记录的本地持久化仓库（基于 Room）。
 *
 * 通过 DAO 读写会话实体，消息列表以 JSON 序列化后存入 `messagesJson` 字段。
 */
class ConversationStorageRepository(
    context: Context,
    private val json: Json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            coerceInputValues = true
        },
) {
    private val database = AriesDatabase.getInstance(context)
    private val dao = database.conversationDao()

    /** 读取全部会话并反序列化消息列表。 */
    suspend fun loadConversations(): List<ConversationRecord> {
        return dao.getAll().map { entity ->
            ConversationRecord(
                id = entity.id,
                title = entity.title,
                updatedAt = entity.updatedAt,
                messages =
                    json.decodeFromString(
                        ListSerializer(StoredMessageRecord.serializer()),
                        entity.messagesJson,
                    ),
            )
        }
    }

    /** 仅写入变更的不可变会话快照，删除与更新在同一事务中完成。 */
    suspend fun persistConversations(records: List<ConversationRecord>, previous: List<ConversationRecord>? = null) {
        val existing = previous.orEmpty().associateBy { it.id }
        val ids = records.mapTo(mutableSetOf()) { it.id }
        val changed = records.filter { existing[it.id] !== it }.map { record ->
            ConversationEntity(
                id = record.id,
                title = record.title,
                updatedAt = record.updatedAt,
                messagesJson = json.encodeToString(ListSerializer(StoredMessageRecord.serializer()), record.messages),
            )
        }
        database.withTransaction {
            if (records.isEmpty()) {
                dao.clearAll()
            } else {
                val removed = (if (previous == null) dao.ids() else existing.keys).filterNot(ids::contains)
                if (changed.isNotEmpty()) dao.upsertAll(changed)
                // Stay below older Android SQLite bind limits, even for very large archives.
                removed.chunked(900).forEach { dao.deleteById(it) }
            }
        }
    }
}
