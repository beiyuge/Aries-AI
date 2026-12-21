package com.ai.phoneagent.automation

import android.graphics.Rect
import android.os.SystemClock
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ai.phoneagent.AutomationLiveNotification
import com.ai.phoneagent.AutomationOverlay
import com.ai.phoneagent.PhoneAgentAccessibilityService
import com.ai.phoneagent.ShizukuBridge
import com.ai.phoneagent.VirtualDisplayController
import com.ai.phoneagent.core.automation.AndroidScreenDriver
import com.ai.phoneagent.core.automation.DeviceAction
import com.ai.phoneagent.core.automation.DispatchResult
import com.ai.phoneagent.core.automation.ScreenMode
import com.ai.phoneagent.core.automation.ScreenPoint
import com.ai.phoneagent.core.cache.ScreenshotManager
import com.ai.phoneagent.core.cache.ScreenshotOverlayGuard
import com.ai.phoneagent.core.config.AgentConfiguration
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScreenDriverFixtureTest {
    @Test fun oneInputUpdatesFixtureAndAnOldObservationCannotDispatchAgain(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val clicks = AtomicInteger()
        val longClicks = AtomicInteger()
        val shizukuMain = InstrumentationRegistry.getArguments().getString("shizukuMain") == "true"
        if (shizukuMain) {
            assertTrue("Shizuku binder or permission unavailable", withTimeoutOrNull(8_000) {
                while (!ShizukuBridge.pingBinder() || !ShizukuBridge.hasPermission()) delay(100)
                true
            } == true)
        }
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                repeat(6) { index ->
                    content.addView(Button(activity).apply {
                        isAllCaps = false
                        text = "Fixture target $index"
                        if (index == 0) setOnLongClickListener {
                            longClicks.incrementAndGet()
                            text = "Menu opened"
                            true
                        }
                        setOnClickListener {
                            clicks.incrementAndGet()
                            text = if (text.toString().contains("completed")) "Fixture target $index" else "Fixture completed $index"
                        }
                    }, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                }
                activity.setContentView(content)
            }
            val service = requireNotNull(withTimeoutOrNull(8_000) {
                var connected = PhoneAgentAccessibilityService.instance
                while (connected == null) {
                    delay(50)
                    connected = PhoneAgentAccessibilityService.instance
                }
                connected
            }) { "Aries accessibility service did not connect" }
            val config = AgentConfiguration(
                screenMode = if (shizukuMain) ScreenMode.SHIZUKU else ScreenMode.ACCESSIBILITY,
            )
            val overlay = AutomationOverlay(AutomationLiveNotification(context))

            val driver = AndroidScreenDriver(
                context, service, config,
                ScreenshotManager(ScreenshotOverlayGuard(overlay)),
                overlay,
                "fixture", SystemClock.elapsedRealtime(), { android.util.Log.i("AriesScreenFixture", it) },
            )
            assertTrue(driver.prepare())
            try {
                val initial = requireNotNull(withTimeoutOrNull(8_000) {
                    var observation = driver.observe()
                    while (observation.snapshot?.elements?.none { it.label.contains("Fixture target 1", ignoreCase = true) } != false) {
                        delay(100)
                        observation = driver.observe()
                    }
                    observation
                }) { "Fixture controls were not visible in the screen driver" }
                val element = requireNotNull(initial.snapshot).elements.first { it.label.contains("Fixture target 1", ignoreCase = true) }
                val action = DeviceAction("tap", mapOf("id" to element.id.toString()))
                assertEquals(DispatchResult.DISPATCHED, driver.execute(action, initial) { true })
                assertEquals(1, clicks.get())
                assertEquals(DispatchResult.STALE, driver.execute(action, initial) { true })
                assertEquals(1, clicks.get())
                val final = driver.observe()
                assertTrue(requireNotNull(final.snapshot).elements.any { it.label.contains("Fixture completed 1", ignoreCase = true) })

                assertEquals(DispatchResult.DISPATCHED, driver.execute(action, final) { true })
                for (index in 1..5) {
                    val before = driver.observe()
                    val id = requireNotNull(before.snapshot).elements.first { it.label.contains("Fixture target $index", ignoreCase = true) }.id
                    val tap = DeviceAction("tap", mapOf("id" to id.toString()))
                    assertEquals(DispatchResult.DISPATCHED, driver.execute(tap, before) { true })
                    val done = driver.observe()
                    assertTrue(requireNotNull(done.snapshot).elements.any { it.label.contains("Fixture completed $index", ignoreCase = true) })
                    assertEquals(DispatchResult.DISPATCHED, driver.execute(tap, done) { true })
                    assertTrue(requireNotNull(driver.observe().snapshot).elements.any { it.label.contains("Fixture target $index", ignoreCase = true) })
                }
                assertEquals(12, clicks.get())
                val beforeLongClick = driver.observe()
                val image = requireNotNull(beforeLongClick.snapshot).elements.single { it.label == "Fixture target 0" }
                assertTrue(image.longClickable)
                val press = DeviceAction("longpress", mapOf("id" to image.id.toString()))
                assertEquals(DispatchResult.DISPATCHED, driver.execute(press, beforeLongClick) { true })
                assertEquals(DispatchResult.STALE, driver.execute(press, beforeLongClick) { true })
                assertEquals(1, longClicks.get())
                assertEquals(12, clicks.get())
                assertTrue(requireNotNull(driver.observe().snapshot).elements.any { it.label == "Menu opened" })

                lateinit var field: EditText
                scenario.onActivity { activity ->
                    field = EditText(activity).apply {
                        hint = "Fixture input"
                        showSoftInputOnFocus = false
                    }
                    activity.setContentView(field)
                    field.requestFocus()
                }
                val editObservation = requireNotNull(withTimeoutOrNull(5_000) {
                    var observed = driver.observe()
                    while (observed.target?.inputFocused != true) {
                        delay(100)
                        observed = driver.observe()
                    }
                    observed
                }) { "Fixture input did not acquire focus" }
                val type = DeviceAction("type", mapOf("text" to "Aries 测试"))
                assertEquals(DispatchResult.DISPATCHED, driver.execute(type, editObservation) { true })
                scenario.onActivity { assertEquals("Aries 测试", field.text.toString()) }
            } finally {
                driver.close()
            }
        }
    }

    @Test fun virtualInputStaysOnItsDisplay(): Unit = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("virtual") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val receivedBinder = withTimeoutOrNull(8_000) {
            while (!ShizukuBridge.pingBinder()) delay(100)
            true
        }
        assertTrue("Shizuku binder unavailable", receivedBinder == true)
        if (!ShizukuBridge.hasPermission()) ShizukuBridge.requestPermission(314)
        val authorized = withTimeoutOrNull(30_000) {
            while (!ShizukuBridge.hasPermission()) delay(100)
            true
        }
        assertTrue("Shizuku permission not granted", authorized == true)
        val service = requireNotNull(withTimeoutOrNull(5_000) {
            var connected = PhoneAgentAccessibilityService.instance
            while (connected == null) {
                delay(50)
                connected = PhoneAgentAccessibilityService.instance
            }
            connected
        })
        val config = AgentConfiguration(screenMode = ScreenMode.VIRTUAL)
        val overlay = AutomationOverlay(AutomationLiveNotification(context))
        val driver = AndroidScreenDriver(context, service, config,
            ScreenshotManager(ScreenshotOverlayGuard(overlay)),
            overlay,
            "virtual-fixture", SystemClock.elapsedRealtime(), { android.util.Log.i("AriesScreenFixture", it) })
        val fixture = InstrumentationRegistry.getInstrumentation().context.packageName
        // Use a separate test application and the production Shizuku launch path.
        // API 30 can reject a normal application's ActivityOptions on an untrusted display.
        ActivityScenario.launch(ComponentActivity::class.java).use {
            val mainWindow = requireNotNull(service.targetRoot(0)).windowId
            try {
                assertTrue("Could not start virtual display", driver.prepare())
                val displayId = requireNotNull(VirtualDisplayController.getDisplayId())
                assertTrue(displayId > 0)
                val launch = DeviceAction("launch", mapOf("package" to fixture))
                assertEquals(DispatchResult.DISPATCHED, driver.execute(launch, null) { true })
                val observation = requireNotNull(withTimeoutOrNull(45_000) {
                    var observed = driver.observe(forceImage = true)
                    while (observed.target?.packageName != fixture || observed.image == null ||
                        service.targetRoot(displayId)?.findAccessibilityNodeInfosByText("Fixture button").isNullOrEmpty()
                    ) {
                        delay(200)
                        observed = driver.observe(forceImage = true)
                    }
                    observed
                }) { "The virtual display did not expose the fixture window and image" }
                val root = requireNotNull(service.targetRoot(displayId))
                assertEquals(fixture, root.packageName.toString())
                val button = root.findAccessibilityNodeInfosByText("Fixture button").single()
                val bounds = Rect().also(button::getBoundsInScreen)
                val action = DeviceAction("tap", point = ScreenPoint(bounds.centerX(), bounds.centerY()))
                assertEquals(DispatchResult.DISPATCHED, driver.execute(action, observation) { true })
                val result = withTimeoutOrNull(10_000) {
                    var label: CharSequence? = null
                    while (label == null) {
                        delay(100)
                        label = service.targetRoot(displayId)?.findAccessibilityNodeInfosByText("Received")?.singleOrNull()?.text
                    }
                    label.toString()
                }
                assertEquals("Received 1", result)
                assertEquals(mainWindow, service.targetRoot(0)?.windowId)
            } finally {
                driver.close()
            }
            assertEquals(null, VirtualDisplayController.getDisplayId())
        }
    }

}
