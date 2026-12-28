package com.ai.phoneagent.home

import android.app.Application
import android.content.Intent
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.test.core.app.ApplicationProvider
import com.ai.phoneagent.automation.AutomationRuntime
import com.ai.phoneagent.automation.NativeRuntimeRunner
import com.ai.phoneagent.core.automation.AutomationDispatchAuthenticator
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.data.AttachmentInfo
import com.ai.phoneagent.data.preferences.ChatProfile
import com.ai.phoneagent.navigation.Routes
import com.ai.phoneagent.viewmodel.AutomationViewModel.HomeDraft
import com.ai.phoneagent.viewmodel.AutomationViewModel.LaunchEvent
import kotlinx.coroutines.flow.MutableStateFlow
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
        every { chat.profile } returns MutableStateFlow(ChatProfile(false, false, false, "", "", ""))
        every { chat.attachments } returns files
        every { chat.draft } returns "定个闹钟"
        every { chat.draftVersion } returns 5L
        every { chat.generate(null, null) } returns true
    }

    @Test fun aBareAlarmOpensTheClockFlowOnceAndDoesNotAskTheChatModelToScroll() {
        assertTrue(router.submit())
        val request = slot<LaunchArgs>()
        verify(exactly = 1) { automation.consumeLaunchArgs(capture(request)) }
        assertTrue(request.captured.automationAutoStart)
        assertEquals("定个闹钟", request.captured.automationTask)
        verify(exactly = 0) { chat.replaceDraft(any()) }
        assertEquals(HomeDraft(1L, 5L), request.captured.draft)
        router.handle(LaunchEvent.DraftAccepted(HomeDraft(1L, 5L), MutableStateFlow(TaskSnapshot("task", "定个闹钟", 1))))
        verify(exactly = 1) { chat.replaceDraft("") }
        verify(exactly = 1) { chat.recordTask(1L, TaskSnapshot("task", "定个闹钟", 1)) }
        verify(exactly = 0) { chat.generate(any(), any()) }
    }

    @Test fun lateLaunchUsesItsOwnReceiptEvenIfTheDeviceIsBusyAgain() {
        val run = MutableStateFlow(TaskSnapshot("clock", "定个闹钟", 1))
        val event = LaunchEvent.DraftAccepted(HomeDraft(1L, 5L), run)
        run.value = run.value.copy(status = com.ai.phoneagent.core.automation.TaskStatus.SUBMITTED)
        every { automation.busy } returns true
        router.handle(event)
        verify(exactly = 1) { chat.recordTask(1L, run.value) }
    }

    @Test fun ordinaryChatAndAttachedPromptsStayInChatWhileBusyTasksKeepTheirDraft() {
        every { chat.draft } returns "今天适合跑步吗"
        assertTrue(router.submit())
        every { chat.draft } returns "定个闹钟"
        files.addAttachment(AttachmentInfo("/x", "说明.txt", "text/plain", 2, "试试"))
        assertTrue(router.submit())
        verify(exactly = 2) { chat.generate(null, null) }
        files.clearAttachments()
        every { automation.busy } returns true
        assertFalse(router.submit())
        verify(exactly = 0) { chat.replaceDraft(any()) }
        verify(exactly = 0) { automation.consumeLaunchArgs(any()) }
    }

    @Test fun configuredModelsCanDelegateAnAlarmInTheSameConversation() {
        every { chat.profile } returns MutableStateFlow(ChatProfile(false, false, false, "", "model", "", keyId = "saved"))
        assertTrue(router.submit())
        verify(exactly = 1) { chat.generate(null, null) }
        verify(exactly = 0) { automation.consumeLaunchArgs(any()) }
    }

    private fun navigation() = NavHostController(app).apply {
        navigatorProvider.addNavigator(ComposeNavigator())
        graph = createGraph(startDestination = Routes.Home.route) {
            composable(Routes.Home.route) {}
            composable(Routes.PermissionGuide.route) {}
            composable("task/{runId}") {}
            composable("task/{runId}/result") {}
        }
    }

    @Test fun onlyTheLatestRunOpensAndItsNotificationDoesNotStackOrReplaceTheResult() {
        val runtime = mockk<AutomationRuntime>()
        val current = MutableStateFlow<TaskSnapshot?>(TaskSnapshot("old", "old goal", 1))
        every { runtime.task } returns current
        every { automation.runtime } returns runtime
        val notification = Intent().putExtra(AutomationViewModel.EXTRA_FORCE_TOP_ON_ENTRY, true)
        router.accept(notification)
        router.accept(notification)
        verify(exactly = 1) { automation.consumeLaunchArgs(LaunchArgs(forceTopOnEntry = true)) }
        router.handle(LaunchEvent.Task("old"))
        current.value = TaskSnapshot("latest", "new goal", 2)
        val nav = navigation()
        router.attach(nav)
        assertEquals(Routes.Home.route, nav.currentDestination?.route)
        router.handle(LaunchEvent.Task("old"))
        assertEquals(Routes.Home.route, nav.currentDestination?.route)
        router.handle(LaunchEvent.Task("latest"))
        assertEquals("latest", nav.currentBackStackEntry?.arguments?.getString("runId"))
        val detail = nav.currentBackStackEntry
        router.handle(LaunchEvent.Task("latest"))
        assertSame(detail, nav.currentBackStackEntry)
        nav.navigate("task/latest/result")
        router.handle(LaunchEvent.Task("latest"))
        assertEquals("task/{runId}/result", nav.currentDestination?.route)
    }

    @Test fun missingSetupAndFailedLaunchKeepTheDraftAndNeverOpenAnEmptyTask() {
        val nav = navigation()
        router.attach(nav)
        assertTrue(router.submit())
        router.handle(LaunchEvent.Permissions)
        assertEquals(Routes.PermissionGuide.route, nav.currentDestination?.route)
        router.handle(LaunchEvent.Models)
        assertTrue(router.showModels)
        assertEquals(2, router.page)
        assertEquals(Routes.Home.route, nav.currentDestination?.route)
        router.handle(LaunchEvent.Rejected("denied"))
        verify(exactly = 1) { chat.launchFailed("denied") }
        verify(exactly = 0) { chat.replaceDraft(any()) }
    }

    @Test fun acceptingTheEarlierDraftCannotEraseANewEditOrAnIdenticalDraftInAnotherChat() {
        assertTrue(router.submit())
        every { chat.draft } returns "改成八点"
        router.handle(LaunchEvent.DraftAccepted(HomeDraft(1L, 5L), MutableStateFlow(TaskSnapshot("task", "定个闹钟", 1))))
        every { chat.draftVersion } returns 6L
        every { chat.draft } returns "定个闹钟"
        router.handle(LaunchEvent.DraftAccepted(HomeDraft(1L, 5L), MutableStateFlow(TaskSnapshot("task", "定个闹钟", 1))))
        verify(exactly = 0) { chat.replaceDraft(any()) }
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
        val authorized = launch().putExtra(AutomationViewModel.EXTRA_AUTOMATION_DISPATCH_TOKEN, auth.token())
        val request = slot<LaunchArgs>()
        verify(exactly = 0) { automation.consumeLaunchArgs(any()) }
        router.accept(authorized)
        assertFalse(auth.hasAutomationControlExtras(authorized))
        assertFalse(authorized.hasExtra(AutomationViewModel.EXTRA_AUTOMATION_DISPATCH_TOKEN))
        router.accept(authorized)
        verify(exactly = 1) { automation.consumeLaunchArgs(capture(request)) }
        assertEquals(true, request.captured.background)
        assertEquals("定个闹钟", request.captured.automationTask)
    }
}
