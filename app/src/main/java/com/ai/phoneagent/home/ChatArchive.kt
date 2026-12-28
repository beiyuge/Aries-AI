package com.ai.phoneagent.home

import com.ai.phoneagent.data.local.ConversationRecord
import com.ai.phoneagent.data.local.ConversationStorageRepository
import com.ai.phoneagent.data.preferences.AppPreferencesRepository
import com.ai.phoneagent.data.preferences.MainUiPreferencesRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** Application lifetime. A later selection or deletion cannot be overtaken by an older save. */
internal class ChatArchive(
    private val storage: ConversationStorageRepository,
    private val settings: MainUiPreferencesRepository,
    private val legacy: AppPreferencesRepository,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val changes = Channel<ConversationBook>(Channel.CONFLATED)
    private val failed = MutableStateFlow(false)
    val saveFailed = failed.asStateFlow()
    @Volatile private var latest: ConversationBook? = null
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val disk = Mutex()
    private var persisted: List<ConversationRecord>? = null
    private var selected: Long? = null

    init {
        scope.launch {
            for (book in changes) {
                try {
                    disk.withLock { write(book) }
                    failed.value = false
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failed.value = true
                }
            }
        }
    }

    private suspend fun write(book: ConversationBook) {
        if (persisted !== book.rows) {
            storage.persistConversations(book.rows, persisted)
            persisted = book.rows
        }
        if (selected != book.activeId) {
            settings.setActiveConversationId(book.activeId)
            selected = book.activeId
        }
    }

    fun save(book: ConversationBook) {
        latest = book
        changes.trySend(book)
    }

    suspend fun open(restore: Boolean): ConversationBook = withContext(Dispatchers.IO) {
        latest?.let { return@withContext it.reopen(restore) }
        disk.withLock {
            latest?.let { return@withLock it.reopen(restore) }
            val stored = storage.loadConversations()
            val old = if (stored.isEmpty()) legacy.getLegacyConversationsJson()?.takeIf(String::isNotBlank) else null
            val rows = if (old != null) json.decodeFromString<List<ConversationRecord>>(old) else stored
            persisted = stored
            selected = settings.getActiveConversationId()
            val active = if (old != null) legacy.getLegacyActiveConversationId() else selected
            val restored = rows.transformMessages(ChatProtocol::restore).joinTaskReasoning()
            val book = ConversationBook.open(restored, active, restore, System.currentTimeMillis())
            if (old != null) {
                // Keep the original JSON if decoding, Room or the active-selection write failed.
                write(book)
                legacy.setLegacyConversationsJson(null)
                legacy.setLegacyActiveConversationId(null)
            }
            book
        }
    }

    private fun ConversationBook.reopen(restore: Boolean) =
        ConversationBook.open(rows, activeId, restore, System.currentTimeMillis())
}
