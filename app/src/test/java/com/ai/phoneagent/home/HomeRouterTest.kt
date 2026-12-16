package com.ai.phoneagent.home

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.ai.phoneagent.automation.NativeRuntimeRunner
import com.ai.phoneagent.core.automation.AutomationDispatchAuthenticator
import com.ai.phoneagent.data.AttachmentInfo
import com.ai.phoneagent.helper.AttachmentManager
import com.ai.phoneagent.viewmodel.AutomationViewModel
import com.ai.phoneagent.viewmodel.AutomationViewModel.LaunchArgs
import com.ai.phoneagent.viewmodel.ChatViewModel
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(NativeRuntimeRunner::class)
@Config(sdk = [35], application = Application::class)
class HomeRouterTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val auth = AutomationDispatchAuthenticator()
    private val chat = mockk<ChatViewModel>(relaxUnitFun = true)
    private val automation = mockk<AutomationViewModel>(relaxUnitFun = true)
    private val files = AttachmentManager(app)
    private val router = HomeRouter(app, auth, chat, automation, 1, mockk())

    @Before fun setup() {
        every { automation.busy } returns false
        every { chat.book } returns ConversationBook.open(emptyList(), null, false, 1)
        every { chat.generating } returns false
        every { chat.importing } returns false
        every { chat.agent } returns false
        every { chat.attachments } returns files
        every { chat.draft } returns "定个闹钟"
        every { chat.generate(null, null) } returns true
    }

    @Test fun aBareAlarmOpensTheClockFlowOnceAndDoesNotAskTheChatModelToScroll() {
        assertTrue(router.submit())
        val request = slot<LaunchArgs>()
        verify(exactly = 1) { automation.consumeLaunchArgs(capture(request)) }
        assertTrue(request.captured.automationAutoStart)
        assertEquals("定个闹钟", request.captured.automationTask)
        verify(exactly = 1) { chat.replaceDraft("") }
        verify(exactly = 0) { chat.generate(any(), any()) }
        verify(exactly = 0) { automation.enqueueLaunch(any()) }
    }

    @Test fun ordinaryChatAndAttachedPromptsStayInChatWhileBusyTasksKeepTheirDraft() {
        every { chat.draft } returns "今天适合跑步吗"
        assertTrue(router.submit())
        every { chat.draft } returns "定个闹钟"
        files.addAttachment(AttachmentInfo("/x", "说明.txt", "text/plain", 2, "试试"))
        assertTrue(router.submit())
        verify(exactly = 2) { chat.generate(null, null) }
        every { chat.agent } returns true
        assertFalse(router.submit())
        files.clearAttachments()
        every { automation.busy } returns true
        assertFalse(router.submit())
        verify(exactly = 0) { chat.replaceDraft(any()) }
        verify(exactly = 0) { automation.consumeLaunchArgs(any()) }
        verify(exactly = 0) { automation.enqueueLaunch(any()) }
    }

    @Test fun invalidDispatchIsStrippedAndAnAuthorizedBackgroundInstructionIsConsumedOnce() {
        fun launch() = Intent().apply {
            putExtra(AutomationViewModel.EXTRA_AUTOMATION_TASK, "定个闹钟")
            putExtra(AutomationViewModel.EXTRA_AUTOMATION_AUTO_START, true)
            putExtra(AutomationViewModel.EXTRA_AUTOMATION_BACKGROUND, true)
        }
        val rejected = launch()
        router.accept(rejected)
        assertFalse(auth.hasAutomationControlExtras(rejected))
        verify(exactly = 0) { automation.enqueueLaunch(any()) }
        val authorized = launch().putExtra(AutomationViewModel.EXTRA_AUTOMATION_DISPATCH_TOKEN, auth.token())
        val request = slot<LaunchArgs>()
        every { automation.enqueueLaunch(capture(request)) } returns true
        router.accept(authorized)
        assertFalse(auth.hasAutomationControlExtras(authorized))
        assertFalse(authorized.hasExtra(AutomationViewModel.EXTRA_AUTOMATION_DISPATCH_TOKEN))
        router.accept(authorized)
        verify(exactly = 1) { automation.enqueueLaunch(any()) }
        assertEquals(true, request.captured.background)
        assertEquals("定个闹钟", request.captured.automationTask)
        verify(exactly = 0) { automation.consumeLaunchArgs(any()) }
    }
}
