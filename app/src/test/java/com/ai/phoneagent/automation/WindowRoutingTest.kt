package com.ai.phoneagent.automation

import android.app.Application
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.ai.phoneagent.PhoneAgentAccessibilityService
import com.ai.phoneagent.core.automation.DeviceAction
import com.ai.phoneagent.core.automation.ScreenObservation
import com.ai.phoneagent.core.automation.ScreenPoint
import com.ai.phoneagent.core.automation.ScreenTarget
import com.ai.phoneagent.core.automation.buildScreenSnapshot
import com.ai.phoneagent.core.config.AgentConfiguration
import com.ai.phoneagent.taskWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WindowRoutingTest {
    private fun window(type: Int, focused: Boolean = false, active: Boolean = false) =
        AccessibilityWindowInfo().also {
            shadowOf(it).apply {
                setType(type)
                setFocused(focused)
                setActive(active)
            }
        }

    @Test fun rootlessFocusedSystemWindowNeverFallsThroughToTheUnderlyingApp() {
        val app = window(AccessibilityWindowInfo.TYPE_APPLICATION, focused = true, active = true)
        shadowOf(app).setRoot(AccessibilityNodeInfo().apply { packageName = "example.background" })
        val modal = window(AccessibilityWindowInfo.TYPE_SYSTEM, focused = true)
        val service = PhoneAgentAccessibilityService()
        shadowOf(service).setWindowsOnDisplay(0, listOf(app, modal))
        assertSame(modal, taskWindow(listOf(app, modal)))
        assertNull(service.targetRoot(0))
        assertNull(service.targetRoot(5))
        shadowOf(modal).setRoot(AccessibilityNodeInfo().apply { packageName = "android" })
        assertEquals("android", service.targetRoot(0)?.packageName)
    }

    @Test fun choosesFocusedApplicationOverActiveOneAndIgnoresKeyboardAndOverlays() {
        val prior = window(AccessibilityWindowInfo.TYPE_APPLICATION, active = true)
        val next = window(AccessibilityWindowInfo.TYPE_APPLICATION, focused = true)
        val chrome = listOf(
            window(AccessibilityWindowInfo.TYPE_SYSTEM),
            window(AccessibilityWindowInfo.TYPE_INPUT_METHOD, focused = true),
            window(AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY, active = true),
        )
        assertNull(taskWindow(chrome))
        assertSame(next, taskWindow(chrome + prior + next))
        assertSame(prior, taskWindow(chrome + prior))
    }

    private fun frame(): ScreenObservation {
        val button = AccessibilityNodeInfo().apply {
            className = "android.widget.Button"
            text = "打开"
            isClickable = true
            isEnabled = true
            isVisibleToUser = true
            setBoundsInScreen(Rect(0, 0, 100, 70))
        }
        val root = AccessibilityNodeInfo().apply {
            isVisibleToUser = true
            setBoundsInScreen(Rect(0, 0, 100, 100))
        }
        shadowOf(root).addChild(button)
        val screen = buildScreenSnapshot(root, 100, 100, emptyList(), bindActions = true)
        return ScreenObservation(7, screen, null, 100, 100, ScreenTarget(17, "android", false, systemWindow = true))
    }

    @Test fun modalRequiresAnUnchangedTreeAndANamedNodeTap() {
        val page = frame()
        val tap = DeviceAction("tap", mapOf("id" to "1"))
        assertTrue(page.matchesAction(page, tap))
        val target = checkNotNull(page.target)
        assertFalse(page.matchesAction(page.copy(target = target.copy(window = 18)), tap))
        assertFalse(page.matchesAction(page.copy(target = target.copy(systemWindow = false)), tap))
        val next = checkNotNull(page.snapshot).copy(treeIdentity = "different")
        assertFalse(page.matchesAction(page.copy(snapshot = next), tap))
        assertFalse(page.matchesAction(page, tap.copy(name = "longpress")))
        assertFalse(page.matchesAction(page, tap.copy(point = ScreenPoint(10, 10))))
        assertFalse(page.matchesAction(page, tap.copy(tapKey = "untrusted")))
    }

    @Test fun smartAllowsInspectingAnOrderPageWhileKeepingCredentialProtection() {
        fun keywords(level: AutomationLevel) =
            RunSpec("test", "查看订单", AgentConfiguration.DEFAULT, level, "", "", "test", false).config.sensitiveKeywords
        val smart = keywords(AutomationLevel.SMART)
        assertTrue(AgentConfiguration.credentials.all { it in smart })
        assertTrue("确认支付" !in smart && "确认付款" !in smart)
        assertTrue("确认支付" in keywords(AutomationLevel.BALANCED))
    }
}
