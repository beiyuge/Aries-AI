package com.ai.phoneagent.automation

import android.app.Application
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.view.Display
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.ai.phoneagent.AutomationLiveNotification
import com.ai.phoneagent.AutomationOverlay
import com.ai.phoneagent.PhoneAgentAccessibilityService
import com.ai.phoneagent.core.automation.automationDisplaySize
import com.ai.phoneagent.core.cache.ScreenshotOverlayGuard
import com.ai.phoneagent.core.config.AgentConfiguration
import com.ai.phoneagent.core.tools.AppPackageManager
import com.ai.phoneagent.core.tools.extended.ExtendedAppMapping
import java.time.Duration
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers

/** Exercise the real adapter, driver, list resolver and Android event listener together. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AndroidScrollDriverTest {
    @Test fun displayCoordinatesIncludeTheBottomRowsBelowTheAppHeightAndFollowRotation() {
        val context = RuntimeEnvironment.getApplication()
        val manager = checkNotNull(context.getSystemService(DisplayManager::class.java))
        val display = shadowOf(checkNotNull(manager.getDisplay(Display.DEFAULT_DISPLAY)))
        display.setWidth(540)
        display.setHeight(968)
        display.setRealWidth(540)
        display.setRealHeight(1170)
        assertEquals(540 to 1170, context.automationDisplaySize())
        display.setRealWidth(1170)
        display.setRealHeight(540)
        assertEquals(1170 to 540, context.automationDisplaySize())
    }

    @Test fun refreshingRowsScrollOnceAndTheSameFrameCannotBeUsedTwice() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val metrics = context.resources.displayMetrics
        val service = PhoneAgentAccessibilityService()
        val overlay = AutomationOverlay(AutomationLiveNotification(context))
        val spec = RunSpec(
            "scroll", "浏览下方内容", AgentConfiguration.DEFAULT, AutomationLevel.BALANCED,
            "", "", "fixture", false, false, false, background = false,
        )
        val device = AndroidTaskDevice(
            context, service, spec, AppPackageManager(ExtendedAppMapping()), overlay,
            ScreenshotOverlayGuard(overlay), SystemClock.elapsedRealtime(),
        ) { false }
        val pkg = "com.example.reader"
        val event = AccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SCROLLED).apply {
            packageName = pkg
            scrollDeltaY = 120
        }
        val window = AccessibilityWindowInfo()
        shadowOf(window).apply {
            setType(AccessibilityWindowInfo.TYPE_APPLICATION)
            setId(event.windowId)
            setActive(true)
        }
        val operation = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN
        fun list(title: String) = AccessibilityNodeInfo().apply {
            packageName = pkg
            className = "android.widget.ListView"
            text = title
            setBoundsInScreen(Rect(0, 0, metrics.widthPixels, metrics.heightPixels))
            isEnabled = true
            isVisibleToUser = true
            isScrollable = true
            addAction(operation)
            shadowOf(this).setAccessibilityWindowInfo(window)
            // Binder seals a node before delivering it to an accessibility
            // service. The Robolectric window builder otherwise leaves it mutable.
            ReflectionHelpers.callInstanceMethod<Void>(
                this, "setSealed", ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true),
            )
        }
        val calls = mutableListOf<Int>()
        val refreshed = list("刷新后的列表")
        shadowOf(refreshed).setOnPerformActionListener { id, _ ->
            calls.add(id)
            ShadowSystemClock.advanceBy(Duration.ofMillis(10))
            event.eventTime = SystemClock.uptimeMillis()
            service.onAccessibilityEvent(event)
            event.packageName = "example.other"
            event.scrollDeltaY = -40
            service.onAccessibilityEvent(event)
            true
        }
        shadowOf(window).setRoot(list("原列表"))
        shadowOf(service).setWindowsOnDisplay(0, listOf(window))
        val previous = PhoneAgentAccessibilityService.instance
        PhoneAgentAccessibilityService.instance = service
        // Keep the Android uptime clock and the coroutine test scheduler in sync.
        backgroundScope.launch {
            while (isActive) {
                delay(25)
                ShadowSystemClock.advanceBy(Duration.ofMillis(25))
            }
        }
        try {
            assertTrue(device.prepare(false))
            val observation = device.observe(false).getValue("observation").jsonObject
            assertEquals(pkg, observation.string("package"))
            val key = observation.string("key")
            val list = observation.getValue("lists").jsonArray.single().jsonObject
            val listKey = list.string("key")
            val effect = Json.parseToJsonElement("""
                {"type":"dispatch","key":"$key","action":{"name":"scroll","fields":{},
                 "list":{"id":1,"key":"$listKey","direction":"down"}}}
            """).jsonObject
            shadowOf(window).setRoot(refreshed)
            // Even a real window scroll event cannot confirm which row was reached.
            assertEquals("DISPATCHED", device.dispatch(effect).string("result"))
            assertEquals(null, service.scrollReceipt)
            assertEquals("STALE", device.dispatch(effect).string("result"))
            assertEquals(listOf(operation.id), calls)
            assertTrue(shadowOf(service).gesturesDispatched.isEmpty())
        } finally {
            device.close()
            PhoneAgentAccessibilityService.instance = previous
        }
    }
}
