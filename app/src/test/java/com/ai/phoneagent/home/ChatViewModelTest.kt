package com.ai.phoneagent.home

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.ai.phoneagent.R
import com.ai.phoneagent.automation.AutomationRuntime
import com.ai.phoneagent.automation.HomeCommand
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.data.AttachmentInfo
import com.ai.phoneagent.data.local.ConversationRecord
import com.ai.phoneagent.data.local.StoredMessageRecord
import com.ai.phoneagent.data.local.StoredTaskCard
import com.ai.phoneagent.data.preferences.AppPreferencesRepository
import com.ai.phoneagent.data.preferences.ChatProfile
import com.ai.phoneagent.data.preferences.MainUiPreferencesRepository
import com.ai.phoneagent.viewmodel.ChatViewModel
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelTest {
    private val archive = mockk<ChatArchive>(relaxUnitFun = true)
    private val client = mockk<ChatClient>()
    private val runtime = mockk<AutomationRuntime>()
    private val task = MutableStateFlow<TaskSnapshot?>(null)
    private val prompt = StoredMessageRecord("我", "打开时钟", true)
    private val card = StoredMessageRecord("AI", "打开时钟", false, structured = true, card = StoredTaskCard("打开时钟"))
    private val photo = AttachmentInfo("/tmp/preview", "图片.JPG", "application/octet-stream", 3)
    private val profile = ChatProfile(false, false, false, "", "", "")
    private val original = ConversationBook(listOf(
        ConversationRecord(1, "时钟", listOf(prompt, card), 2),
        ConversationRecord(2, "另一个会话", listOf(prompt), 1),
    ), 1)
    private lateinit var vm: ChatViewModel

    @Before fun setup() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val preferences = mockk<AppPreferencesRepository>()
        val ui = mockk<MainUiPreferencesRepository>()
        val app = mockk<Application>()
        every { app.getString(any<Int>()) } returns "我"
        every { archive.saveFailed } returns MutableStateFlow(false)
        every { preferences.chatProfileFlow } returns flowOf(profile)
        every { ui.thinkingExpandedByDefaultFlow } returns flowOf(false)
        every { ui.plainMessagesFlow } returns flowOf(false)
        every { runtime.task } returns task
        every { runtime.options } returns MutableStateFlow(null)
        coEvery { runtime.restoredTask() } returns null
        coEvery { archive.open(true) } returns original
        vm = ChatViewModel(app, archive, preferences, ui, runtime, client)
    }

    @After fun teardown() {
        if (::vm.isInitialized) vm.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test fun readFailureAndRetryDoNotPersistAnEmptyReplacement() {
        coEvery { archive.open(true) } throws IOException("read failure")
        vm.load(true)
        assertNull(vm.book)
        assertTrue(vm.readFailed)
        vm.retrySave()
        verify(exactly = 0) { archive.save(any()) }
        coEvery { archive.open(true) } returns original
        vm.load(true)
        vm.load(true)
        assertFalse(vm.readFailed)
        assertEquals(original, vm.book)
        coVerify(exactly = 2) { archive.open(true) }
    }

    @Test fun draftAndAttachmentsBelongToOneConversationAndIgnoreLateEdits() {
        vm.load(true)
        val old = vm.draftVersion
        assertTrue(vm.editDraft("草稿", old))
        vm.attachments.addAttachment(photo)
        vm.select(2)
        assertTrue(vm.draft.isBlank())
        assertFalse(vm.editDraft("过期的修改", old))
        assertTrue(vm.attachments.attachments.value.isEmpty())
        vm.replaceDraft("第二个草稿")
        vm.select(1)
        assertEquals("草稿", vm.draft)
        assertEquals(listOf(photo), vm.attachments.attachments.value)
        vm.delete(1)
        assertTrue(vm.draft.isBlank())
        assertTrue(vm.attachments.attachments.value.isEmpty())
        vm.select(2)
        assertEquals("第二个草稿", vm.draft)
    }

    @Test fun fileTokensDisambiguateEqualNamesAndCannotChangeAnotherConversation() {
        vm.load(true)
        val other = photo.copy(filePath = "/tmp/other")
        vm.attachments.addAttachment(photo)
        vm.attachments.addAttachment(other)
        vm.attachments.addAttachment(photo)
        assertEquals(2, vm.attachments.attachments.value.size)
        assertNotEquals(photo.previewToken, other.previewToken)
        val version = vm.draftVersion
        assertTrue(vm.editAttachment(other.previewToken, remove = false))
        assertEquals("【图片.JPG】", vm.draft)
        assertFalse(vm.editDraft("late", version))
        vm.select(2)
        assertFalse(vm.editAttachment(photo.previewToken, remove = true))
        vm.select(1)
        assertTrue(vm.editAttachment(photo.previewToken, remove = true))
        assertFalse(vm.editAttachment(photo.previewToken, remove = true))
        assertEquals(listOf(other), vm.attachments.attachments.value)
    }

    @Test fun pendingImportsPreventPartialSendsAndIgnoreUnrelatedCallbacks() {
        vm.load(true)
        vm.replaceDraft("分析文件")
        assertFalse(vm.intake.begin(HomeCommand.SEND, vm.attachments))
        assertTrue(vm.intake.begin(HomeCommand.DOCUMENT, vm.attachments))
        assertFalse(vm.intake.begin(HomeCommand.CAMERA, vm.attachments))
        vm.intake.complete(HomeCommand.GALLERY)
        assertTrue(vm.importing)
        assertFalse(vm.generate())
        vm.intake.complete(HomeCommand.DOCUMENT)
        assertFalse(vm.importing)
        assertEquals("分析文件", vm.draft)
        coVerify(exactly = 0) { client.connect(any(), any(), any()) }
    }

    @Test fun directTaskCreatesOneLocalCardInTheSendingConversationAndRecoversAnEarlyFinish() {
        vm.load(true)
        vm.select(2L)
        val run = TaskSnapshot("alarm-1", "定个闹钟", 20)
        val done = run.copy(status = TaskStatus.SUBMITTED, message = "已交给时钟")
        task.value = done
        vm.recordTask(1L, run)
        vm.recordTask(1L, run)
        val saved = checkNotNull(vm.book)
        assertEquals(2L, saved.activeId)
        assertEquals(original.active.messages.size + 1, saved.rows.first().messages.size)
        assertTrue(saved.rows.first().messages[1].card!!.rejected)
        assertEquals(original.rows.last(), saved.active)
        val local = saved.rows.first().messages.last()
        assertFalse(local.isUser)
        assertTrue(local.structured)
        assertEquals(run.runId, local.runId)
        assertEquals(run.goal, local.card!!.instruction)
        assertEquals("SUBMITTED", local.card!!.outcome)
        assertEquals(listOf("已交给时钟"), local.card!!.logs)
        assertNull(vm.countdownCandidate)
        vm.delete(1L)
        vm.recordTask(1L, run)
        assertTrue(vm.book!!.rows.none { it.id == 1L })
        coVerify(exactly = 0) { client.connect(any(), any(), any()) }
    }

    @Test fun activeDirectTaskCreatesATitledChatAndReceivesOnlyItsOwnResult() {
        vm.load(true)
        vm.newChat()
        val row = vm.book!!.activeId
        val run = TaskSnapshot("run-1", "打开时钟", 40)
        task.value = run
        vm.recordTask(row, run)
        val live = vm.book!!.active
        assertEquals("打开时钟", live.title)
        assertNull(live.messages.single().card!!.outcome)
        task.value = run.copy(runId = "run-2", status = TaskStatus.SUCCEEDED)
        assertNull(vm.book!!.active.messages.single().card!!.outcome)
        task.value = run.copy(status = TaskStatus.STOP)
        assertEquals("STOP", vm.book!!.active.messages.single().card!!.outcome)
    }

    @Test fun retryCannotDiscardAnActiveTaskAndOnlyItsOwnResultCanFinishTheCard() = runBlocking {
        vm.load(true)
        assertFalse(vm.bindRun(2, 1, card, "other"))
        assertFalse(vm.bindRun(1, 1, card.copy(), "stale"))
        assertTrue(vm.bindRun(1, 1, card, "clock"))
        assertFalse(vm.bindRun(1, 1, card, "duplicate"))
        assertFalse(vm.generate(0, "别的任务"))
        assertEquals(R.string.home_retry_active_task, withTimeout(1000) { vm.notices.first() }.messageId)
        vm.select(2)
        task.value = TaskSnapshot("another", "打开时钟", 1, TaskStatus.SUCCEEDED)
        assertNull(vm.book!!.rows.first().messages.last().card!!.outcome)
        task.value = TaskSnapshot("clock", "打开时钟", 1, TaskStatus.SUBMITTED)
        assertEquals("SUBMITTED", vm.book!!.rows.first().messages.last().card!!.outcome)
        assertEquals(2L, vm.book!!.activeId)
        coVerify(exactly = 0) { client.connect(any(), any(), any()) }
    }

    @Test fun editsDuringPreparationAndCancelledSendsRetainTheDraftAndReleaseOwnership() {
        vm.load(true)
        vm.replaceDraft("发送前")
        vm.attachments.addAttachment(photo)
        val prepared = CompletableDeferred<Unit>()
        coEvery { client.connect(profile, true) } returns mockk(relaxed = true)
        coEvery { client.history(any(), any(), false) } coAnswers { prepared.await(); emptyList() }
        assertTrue(vm.generate())
        assertFalse(vm.generate())
        assertTrue(vm.editDraft("发送后修改", vm.draftVersion))
        prepared.complete(Unit)
        assertEquals("发送后修改", vm.draft)
        assertEquals(original, vm.book)
        assertFalse(vm.generating)
        coEvery { client.history(any(), any(), false) } coAnswers { CompletableDeferred<Unit>().await(); emptyList() }
        assertTrue(vm.generate())
        vm.stop()
        assertFalse(vm.generating)
        assertEquals(listOf(photo), vm.attachments.attachments.value)
        assertTrue(vm.generate())
        vm.delete(1)
        assertFalse(vm.generating)
        assertTrue(vm.book!!.rows.none { it.id == 1L })
    }
}
