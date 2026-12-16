package com.ai.phoneagent.home

import com.ai.phoneagent.data.local.ConversationRecord
import com.ai.phoneagent.data.local.ConversationStorageRepository
import com.ai.phoneagent.data.local.StoredMessageRecord
import com.ai.phoneagent.data.preferences.AppPreferencesRepository
import com.ai.phoneagent.data.preferences.MainUiPreferencesRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatArchiveTest {
    private val storage = mockk<ConversationStorageRepository>(relaxUnitFun = true)
    private val settings = mockk<MainUiPreferencesRepository>(relaxUnitFun = true)
    private val legacy = mockk<AppPreferencesRepository>(relaxUnitFun = true)
    private val user = StoredMessageRecord("我", "消息", true)
    private val answer = StoredMessageRecord("Aries", "回答", false, structured = true)
    private val rows = listOf(
        ConversationRecord(1, "一", listOf(user, answer), 10),
        ConversationRecord(2, "二", listOf(user), 20),
    )

    @Test fun coldOpenAndSelectionLeaveStructuredRowsUntouched() = runTest {
        coEvery { storage.loadConversations() } returns rows
        coEvery { settings.getActiveConversationId() } returns 2L
        val archive = ChatArchive(storage, settings, legacy, backgroundScope)
        val open = archive.open(true).reconcile(null)
        assertSame(rows, open.rows)
        assertEquals(2L, open.activeId)
        archive.save(open)
        runCurrent()
        coVerify(exactly = 0) { settings.setActiveConversationId(any()) }
        archive.save(open.select(1))
        runCurrent()
        coVerify(exactly = 1) { settings.setActiveConversationId(1) }
        coVerify(exactly = 0) { storage.persistConversations(any(), any()) }
        assertEquals(1L, archive.open(true).activeId)
        assertTrue(archive.open(false).active.messages.isEmpty())
        coVerify(exactly = 1) { storage.loadConversations() }
    }

    @Test fun legacyMigrationClearsSourceOnlyAfterBothWritesAndPreservesFailures() = runTest {
        val old = rows[0].copy(messages = listOf(user, answer.copy(content = "<think>旧</think>新", structured = false)))
        coEvery { storage.loadConversations() } returns emptyList()
        coEvery { legacy.getLegacyConversationsJson() } returns Json.encodeToString(listOf(old))
        coEvery { legacy.getLegacyActiveConversationId() } returns 1L
        coEvery { settings.getActiveConversationId() } returns null
        coEvery { settings.setActiveConversationId(1) } throws IOException("disk")
        val archive = ChatArchive(storage, settings, legacy, backgroundScope)
        assertTrue(runCatching { archive.open(true) }.exceptionOrNull() is IOException)
        coVerify(exactly = 0) { legacy.setLegacyConversationsJson(null) }
        coVerify(exactly = 0) { legacy.setLegacyActiveConversationId(null) }
        coEvery { settings.setActiveConversationId(1) } returns Unit
        val migrated = archive.open(true)
        val reply = migrated.active.messages.last()
        assertTrue(reply.structured)
        assertEquals("新", reply.content)
        assertEquals("旧", reply.thinking)
        coVerifyOrder {
            storage.persistConversations(migrated.rows, emptyList())
            settings.setActiveConversationId(1)
            legacy.setLegacyConversationsJson(null)
            legacy.setLegacyActiveConversationId(null)
        }
    }

    @Test fun corruptLegacyInputIsNeverReplacedWithAnEmptyBook() = runTest {
        coEvery { storage.loadConversations() } returns emptyList()
        coEvery { legacy.getLegacyConversationsJson() } returns "["
        val archive = ChatArchive(storage, settings, legacy, backgroundScope)
        assertTrue(runCatching { archive.open(true) }.isFailure)
        coVerify(exactly = 0) { storage.persistConversations(any(), any()) }
        coVerify(exactly = 0) { legacy.setLegacyConversationsJson(null) }
    }

    @Test fun slowSaveCannotResurrectAnOlderSelectionOrDeletedRow() = runTest {
        val pending = CompletableDeferred<Unit>()
        val writes = mutableListOf<List<ConversationRecord>>()
        coEvery { storage.persistConversations(capture(writes), any()) } coAnswers { pending.await() }
        val archive = ChatArchive(storage, settings, legacy, backgroundScope)
        val first = ConversationBook(rows, 1)
        archive.save(first)
        runCurrent()
        archive.save(first.newChat(3))
        val last = first.select(2).delete(1, 4)
        archive.save(last)
        assertEquals(last, archive.open(true))
        pending.complete(Unit)
        runCurrent()
        assertEquals(listOf(rows, last.rows), writes)
        coVerifyOrder {
            settings.setActiveConversationId(1)
            storage.persistConversations(last.rows, rows)
            settings.setActiveConversationId(2)
        }
        coVerify(exactly = 0) { settings.setActiveConversationId(3) }
    }

    @Test fun retryAfterSelectionWriteFailureDoesNotRepeatRoomTransaction() = runTest {
        var attempts = 0
        coEvery { settings.setActiveConversationId(1) } answers {
            if (++attempts == 1) throw IOException("disk")
        }
        val archive = ChatArchive(storage, settings, legacy, backgroundScope)
        val first = ConversationBook(rows, 1)
        archive.save(first)
        runCurrent()
        assertTrue(archive.saveFailed.value)
        archive.save(first)
        runCurrent()
        assertFalse(archive.saveFailed.value)
        coVerify(exactly = 1) { storage.persistConversations(rows, null) }
        assertEquals(2, attempts)
    }
}
