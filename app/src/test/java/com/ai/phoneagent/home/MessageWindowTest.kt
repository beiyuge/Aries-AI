package com.ai.phoneagent.home

import com.ai.phoneagent.data.local.ConversationRecord
import com.ai.phoneagent.data.local.StoredMessageRecord
import com.ai.phoneagent.data.local.StoredTaskCard
import org.junit.Assert.*
import org.junit.Test

class MessageWindowTest {
    private fun row(messages: List<StoredMessageRecord>) = ConversationRecord(9L, "test", messages, 123L)
    private fun line(body: String, user: Boolean = true) = StoredMessageRecord("作者", body, user)

    @Test fun cursorsAreBoundToOneConversationAndOneVersion() {
        val messages = row(List(31) { line("重复问题") })
        val window = MessageWindow(messages)
        val version = window.version
        assertNull(window.page(8L, version, 31L))
        assertNull(window.page(9L, MessageWindow(messages).version, 31L))
        assertNull(window.page(9L, version, 32L))
        assertNull(window.page(9L, version, -1L))
        assertTrue(window.page(9L, version, 0L)!!.isEmpty())
        val page = window.page(9L, version, 31L)!!
        assertEquals((30L downTo 7L).toList(), page.map { it.index })
        assertEquals((6L downTo 0L).toList(), window.page(9L, version, page.last().index)!!.map { it.index })
    }

    @Test fun stableCursorSurvivesAppendButNotEditOrTruncation() {
        val windows = MessageWindows()
        val prompt = line("问题")
        val original = windows.next(row(listOf(prompt)))
        val appended = windows.next(row(listOf(prompt, line("回答", false))))
        assertEquals(original.version, appended.version)
        assertEquals("回答", appended.page(9L, original.version, 2L)!!.first().body)
        val shortened = windows.next(row(listOf(prompt)))
        assertNotEquals(original.version, shortened.version)
        assertNotEquals(shortened.version, windows.next(row(listOf(line("不同问题")))).version)
    }

    @Test fun cardProgressDoesNotResendGoalsButChangedScopeInvalidatesThePage() {
        val task = StoredTaskCard("打开时钟", inspectApp = "时钟")
        val original = line("打开时钟", false).copy(card = task, automationBackground = true)
        val windows = MessageWindows()
        fun next(message: StoredMessageRecord) = windows.next(row(listOf(message)))
        val pending = next(original)
        val item = pending.page(9, pending.version, 1)!!.single()
        assertNull(item.instruction)
        assertEquals("打开时钟", item.body)
        assertEquals(true, item.background)
        assertEquals("时钟", item.inspectApp)
        val complete = original.copy(runId = "one", card = task.copy(outcome = "OBSERVED"))
        assertEquals(pending.version, next(complete).version)
        assertNotEquals(pending.version, next(complete.copy(automationBackground = false)).version)
        val legacy = MessageWindow(row(listOf(original.copy(content = "此前的提议"))))
        assertEquals("打开时钟", legacy.page(9, legacy.version, 1)!!.single().instruction)
        val before = next(original)
        assertNotEquals(before.version, next(original.copy(card = task.copy(inspectApp = null))).version)
    }

    @Test fun largeMessagesStillMakeProgressAndNeverTruncateCopyText() {
        val long = "文".repeat(80_000)
        val window = MessageWindow(row(listOf(line("欢迎", false), line(long), line("新消息", false))))
        assertEquals(2L, window.page(9L, window.version, 3L)!!.single().index)
        val prompt = window.page(9L, window.version, 2L)!!.single()
        assertEquals(long, prompt.body)
        assertTrue(prompt.retryable)
        assertFalse(window.page(9L, window.version, 1L)!!.single().retryable)
    }
}
