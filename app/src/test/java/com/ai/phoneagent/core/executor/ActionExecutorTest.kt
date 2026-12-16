package com.ai.phoneagent.core.executor

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import com.ai.phoneagent.PhoneAgentAccessibilityService
import com.ai.phoneagent.automationInputValue
import com.ai.phoneagent.core.automation.DeviceAction
import com.ai.phoneagent.core.automation.DispatchResult
import com.ai.phoneagent.core.automation.ListPlan
import com.ai.phoneagent.core.automation.ScreenMode
import com.ai.phoneagent.core.automation.ScreenObservation
import com.ai.phoneagent.core.automation.ScreenPoint
import com.ai.phoneagent.core.automation.ScreenSnapshot
import com.ai.phoneagent.core.automation.ScreenTarget
import com.ai.phoneagent.core.automation.SwipePlan
import com.ai.phoneagent.core.config.AgentConfiguration
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ActionExecutorTest {
    private val context = mockk<Context>(relaxed = true)
    private val service = mockk<PhoneAgentAccessibilityService>()
    private val config = AgentConfiguration.DEFAULT.copy(doubleTapIntervalMs = 1)
    private val executor = ActionExecutor(context, service, config)
    private val screen = ScreenObservation(
        1, null, null, 360, 800, ScreenTarget(1, "test.clock", inputFocused = true),
    )
    private val tap = DeviceAction("tap", mapOf("element" to "500,250"), point = ScreenPoint(180, 200))

    @Test fun singleKeyInputUsesOnlyTextSuppliedByTheBoundEditor() {
        assertEquals("5", automationInputValue(null, "5"))
        assertEquals("5", automationInputValue("", "5"))
        assertEquals("75", automationInputValue("7", "5"))
        assertEquals("07:50", automationInputValue("7", "07:50"))
    }

    @Test fun staleApprovalAndWrongDisplayNeverReachAndroid() = runBlocking {
        assertEquals(DispatchResult.STALE, executor.execute(tap, screen, 0) { false })
        assertEquals(DispatchResult.REFUSED, executor.execute(tap, screen, 1) { true })
        val isolated = ActionExecutor(context, service, config.copy(screenMode = ScreenMode.VIRTUAL))
        assertEquals(DispatchResult.REFUSED, isolated.execute(tap, screen, 0) { true })
        val protected = ScreenSnapshot("s", null, "", emptyList(), emptySet(), false, 0, protectedContent = true)
        assertEquals(DispatchResult.REFUSED, executor.execute(tap, screen.copy(snapshot = protected), 0) { true })
        coVerify(exactly = 0) { service.clickAwait(any(), any(), any()) }
    }

    @Test fun invalidTargetsAreRecoverableWithoutGuessing() = runBlocking {
        suspend fun dispatch(fields: Map<String, String>) = executor.execute(DeviceAction("tap", fields), screen, 0) { true }
        assertEquals(DispatchResult.TARGET_NOT_FOUND, dispatch(mapOf("id" to "1")))
        assertEquals(DispatchResult.INVALID_ARGUMENT, dispatch(mapOf("id" to "0")))
        assertEquals(DispatchResult.INVALID_ARGUMENT, dispatch(mapOf("id" to "1", "element" to "50,50")))
        for (value in listOf("bad", "0,1,2", "nan,2", "-1,500", "1001,200", "1% , 0")) {
            assertEquals(value, DispatchResult.INVALID_ARGUMENT, dispatch(mapOf("element" to value)))
        }
        assertEquals(DispatchResult.INVALID_ARGUMENT, dispatch(mapOf("element" to "500,250")))
        val outOfRange = tap.copy(point = ScreenPoint(360, 799))
        assertEquals(DispatchResult.INVALID_ARGUMENT, executor.execute(outOfRange, screen, 0) { true })
        assertEquals(DispatchResult.UNSUPPORTED, executor.execute(DeviceAction("unknown"), screen, 0) { true })
    }

    @Test fun failedTapHasAnUnknownOutcomeAndNoSecondAttempt() = runBlocking {
        coEvery { service.clickAwait(180f, 200f, config.clickDurationMs) } returns false
        assertEquals(DispatchResult.UNKNOWN, executor.execute(tap, screen, 0) { true })
        coVerify(exactly = 1) { service.clickAwait(any(), any(), any()) }
    }

    @Test fun doubleTapStopsIfFirstTapChangedTheWindow() = runBlocking {
        var changed = false
        coEvery { service.clickAwait(180f, 200f, any()) } answers { changed = true; true }
        assertEquals(DispatchResult.UNKNOWN, executor.execute(tap.copy(name = "doubletap"), screen, 0) { !changed })
        coVerify(exactly = 1) { service.clickAwait(any(), any(), any()) }
    }

    @Test fun longPressAndSwipeClampTheLastPixelAndRespectDuration() = runBlocking {
        val press = DeviceAction("longpress", mapOf("element" to "1000,1000"), point = ScreenPoint(359, 799))
        coEvery { service.clickAwait(359f, 799f, config.longPressDurationMs) } returns true
        assertEquals(DispatchResult.DISPATCHED, executor.execute(press, screen, 0) { true })
        val plan = SwipePlan(359, 799, 0, 0, 2000)
        val swipe = DeviceAction("swipe", swipe = plan)
        coEvery { service.swipeAwait(359f, 799f, 0f, 0f, 2000L) } returns true
        assertEquals(DispatchResult.DISPATCHED, executor.execute(swipe, screen, 0) { true })
        val excessive = swipe.copy(swipe = plan.copy(durationMs = 5001))
        assertEquals(DispatchResult.INVALID_ARGUMENT, executor.execute(excessive, screen, 0) { true })
        for (invalid in listOf(null, plan.copy(startX = 360), plan.copy(endY = -1))) {
            assertEquals(DispatchResult.INVALID_ARGUMENT, executor.execute(swipe.copy(swipe = invalid), screen, 0) { true })
        }
        coVerify(exactly = 1) { service.swipeAwait(any(), any(), any(), any(), any()) }
    }

    @Test fun listActionsNeverBecomeUnboundCoordinateGestures() = runBlocking {
        val scroll = DeviceAction("scroll", list = ListPlan(2, "right", position = 37))
        assertEquals(DispatchResult.STALE, executor.execute(scroll, screen, 0) { true })
        assertEquals(DispatchResult.INVALID_ARGUMENT, executor.execute(scroll.copy(list = null), screen, 0) { true })
        coVerify(exactly = 0) { service.swipeAwait(any(), any(), any(), any(), any()) }
    }

    @Test fun typingMustStayOnTheFocusedEditor() = runBlocking {
        val action = DeviceAction("type", mapOf("text" to "07:30", "id" to "2"))
        val blurred = screen.copy(target = screen.target!!.copy(inputFocused = false))
        assertEquals(DispatchResult.FOCUS_REQUIRED, executor.execute(action, blurred, 0) { true })
        every { service.setVerifiedAutomationText(0, "07:30", action, 360, 800, "test.clock", any()) } returns null
        assertEquals(DispatchResult.FOCUS_REQUIRED, executor.execute(action, screen, 0) { true })
        verify(exactly = 1) { service.setVerifiedAutomationText(any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test fun homeAndBackUseOnlyTheSelectedDriver() = runBlocking {
        every { service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) } returns true
        every { service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME) } returns false
        assertEquals(DispatchResult.DISPATCHED, executor.execute(DeviceAction("back"), screen, 0) { true })
        assertEquals(DispatchResult.UNKNOWN, executor.execute(DeviceAction("home"), screen, 0) { true })
    }

    @Test fun packageLookupCannotChangeAnApprovedLaunchTarget() = runBlocking {
        val launch = DeviceAction("launch", mapOf("package" to "test.clock"))
        every { context.packageName } returns "test.host"
        every { context.packageManager.getLaunchIntentForPackage("test.clock") } returns null
        assertEquals(DispatchResult.TARGET_NOT_FOUND, executor.execute(launch, null, 0) { true })
        val redirected = mockk<Intent>()
        every { redirected.component?.packageName } returns "test.other"
        every { context.packageManager.getLaunchIntentForPackage("test.clock") } returns redirected
        assertEquals(DispatchResult.REFUSED, executor.execute(launch, null, 0) { true })
        verify(exactly = 0) { context.startActivity(any()) }
    }
}
