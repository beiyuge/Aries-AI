package com.ai.phoneagent.automation

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ai.phoneagent.AutomationOverlay
import com.ai.phoneagent.PhoneAgentAccessibilityService
import com.ai.phoneagent.R
import com.ai.phoneagent.ShizukuBridge
import com.ai.phoneagent.VirtualDisplayController
import com.ai.phoneagent.core.automation.AutomationModel
import com.ai.phoneagent.core.automation.ScreenMode
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.core.config.AgentConfiguration
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

/** Opt-in on an isolated AVD. The scripted model only targets the test APK's own button. */
@RunWith(AndroidJUnit4::class)
class AutomationChannelDeviceTest {
    private enum class Change { CLOCK_ONLY, TARGET_BEFORE_ANSWER, TARGET_BEFORE_DISPATCH }

    @Test fun accessibility() = exercise(ScreenMode.ACCESSIBILITY)
    @Test fun shizuku() = exercise(ScreenMode.SHIZUKU)
    @Test fun virtual() = exercise(ScreenMode.VIRTUAL)
    @Test fun changedButtonInvalidatesApproval() = exercise(ScreenMode.ACCESSIBILITY, Change.TARGET_BEFORE_ANSWER)
    @Test fun changedButtonBlocksDispatch() = exercise(ScreenMode.ACCESSIBILITY, Change.TARGET_BEFORE_DISPATCH)

    private fun exercise(mode: ScreenMode, change: Change = Change.CLOCK_ONLY): Unit = runBlocking {
        val selection = InstrumentationRegistry.getArguments().getString("previewChannels")
        assumeTrue(selection == "all" || selection == mode.name)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val fixture = instrumentation.context.packageName
        val services = GlobalContext.get()
        val service = withTimeout(60_000) {
            while (PhoneAgentAccessibilityService.instance == null ||
                (mode != ScreenMode.ACCESSIBILITY && !ShizukuBridge.isShizukuAvailable())
            ) delay(200)
            checkNotNull(PhoneAgentAccessibilityService.instance)
        }
        val virtual = mode == ScreenMode.VIRTUAL
        val spec = RunSpec(
            "channel-" + mode.name, if (virtual) "open $fixture" else "Run fixture", AgentConfiguration(screenMode = mode), AutomationLevel.BALANCED, "", "", "script", false,
        )
        val controls = Channel<ControlEvent>(4)
        var confirmed = 0
        val expectedLabel = if (change == Change.CLOCK_ONLY) "Received 1" else "Changed target"
        var sawOutcome = false
        var calls = 0
        var routed = false
        var bound = false
        val model = AutomationModel { request ->
            if (!routed) {
                routed = true
                check(request.tools.size == 1)
                return@AutomationModel request.fixtureTool("select_display") {
                    put("background", virtual)
                    if (virtual) put("app", fixture)
                }
            }
            if (!bound) {
                // select_display is retired once the display is fixed. Virtual mode
                // also dispatches a launch before the first screen-model request.
                request.assertCompactFeedback(if (virtual) "dispatched" else "display_bound", ok = true)
                check(request.tools.none { it.jsonObject.getValue("function").jsonObject.string("name") == "select_display" })
                bound = true
                return@AutomationModel request.fixtureTool("read_screen")
            }
            val receipt = request.receipt()
            if (receipt.string("code") != "screen") return@AutomationModel request.fixtureTool("read_screen")
            val data = receipt.getValue("data").jsonObject
            assertEquals(fixture, data.string("package"))
            // The Android tree carries each visible label once, in its element.
            // A substring match on a page dump could mistake "Received 10" for "Received 1".
            val elements = data.getValue("elements").jsonArray.map { it.jsonObject }
            fun JsonObject.label() = string("label").removePrefix("+ ")
            if (elements.any { it.label() == expectedLabel }) {
                assertEquals(1, calls)
                assertEquals(1, elements.count { it.label() == expectedLabel })
                sawOutcome = true
                request.fixtureTool("finish") { put("message", "done") }
            } else {
                check(++calls == 1) { "The original tap must never be requested twice" }
                val item = elements.single { it.label() == "Fixture button" }
                request.fixtureTool("tap") { put("id", item.getValue("id")) }
            }
        }
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            val device = AndroidTaskDevice(context, service, spec, services.get(), services.get(), services.get(),
                SystemClock.elapsedRealtime()) { false }
            device.use {
                var display = 0
                var ready = false
                var mainWindow: Int? = null

                // Only operate the test APK's setup controls, on the same display as the task.
                fun findNode(text: String) = service.targetRoot(display)
                    ?.takeIf { it.packageName?.toString() == fixture }
                    ?.findAccessibilityNodeInfosByText(text)
                    ?.singleOrNull { it.packageName?.toString() == fixture }

                suspend fun awaitNode(text: String, changedFrom: String? = null): AccessibilityNodeInfo = withTimeout(60_000) {
                    var node = findNode(text)
                    while (node == null || node.text.toString() == changedFrom) {
                        delay(150)
                        node = findNode(text)
                    }
                    node
                }

                suspend fun pressControl(label: String) {
                    val node = awaitNode(label)
                    assertEquals(label, node.text.toString())
                    assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                }

                suspend fun replaceTarget() {
                    pressControl("Replace target")
                    awaitNode("Changed target")
                }

                val fixtureDevice = object : TaskDevice by device {
                    override suspend fun prepare(background: Boolean): Boolean {
                        assertEquals(virtual, background)
                        if (!device.prepare(background)) return false
                        if (virtual) {
                            display = checkNotNull(VirtualDisplayController.getDisplayId())
                            assertTrue(display > 0)
                            mainWindow = checkNotNull(service.targetRoot(0)).windowId
                            // Let the Rust launch shortcut and the production display driver open the fixture.
                            assertEquals(fixture, device.resolve(fixture, "package", null))
                            return true
                        }
                        val intent = Intent().setClassName(fixture, ChannelFixtureActivity::class.java.name)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        scenario.onActivity { activity -> activity.startActivity(intent) }
                        return true
                    }

                    override suspend fun observe(image: Boolean): JsonObject {
                        if (!ready) {
                            pressControl("Start clock")
                            awaitNode("Replace target")
                            delay(700)
                            ready = true
                        }
                        return device.observe(image)
                    }

                    override suspend fun dispatch(effect: JsonObject): JsonObject = when (change) {
                        Change.CLOCK_ONLY -> device.dispatch(effect)
                        Change.TARGET_BEFORE_ANSWER -> throw AssertionError("Old approval reached a different target")
                        Change.TARGET_BEFORE_DISPATCH -> {
                            // The reducer has approved a still-current button. Race the host's final check.
                            replaceTarget()
                            device.dispatch(effect).also { assertEquals("STALE", it.string("result")) }
                        }
                    }
                }
                val initial = TaskSnapshot(spec.runId, spec.goal, System.currentTimeMillis(), isolated = virtual)
                val overlay = services.get<AutomationOverlay>()
                val confirmedByWindow = kotlinx.coroutines.CompletableDeferred<Unit>()
                withContext(Dispatchers.Main) {
                    overlay.attach(service, initial, spec.config.maxSteps) { run, seq, event ->
                        val sent = run == spec.runId && seq == event.token && event.type == "accept" &&
                            controls.trySend(event).isSuccess
                        if (sent) confirmedByWindow.complete(Unit)
                        sent
                    }
                }
                val result = try {
                    withTimeout(180_000) {
                        AndroidTaskHost(context.resources, spec, fixtureDevice, model, controls).run(initial) { frame ->
                            withContext(Dispatchers.Main) { overlay.render(frame, "test") }
                            if (frame.status == TaskStatus.WAITING_CONFIRM) {
                                assertTrue(frame.message.contains("Fixture button"))
                                assertEquals("Repeated approval for one tap", 1, ++confirmed)
                                // Wait for a real tree change, not an assumed timer delay on a slow AVD.
                                val before = awaitNode(":").text.toString()
                                assertTrue(Regex("""\d{2}:\d{2}:\d{2}""").matches(before))
                                awaitNode(":", changedFrom = before)
                                if (change == Change.TARGET_BEFORE_ANSWER) replaceTarget()
                                // Send a real gesture to the window, keeping the fixture in the foreground.
                                val (x, y) = withContext(Dispatchers.Main) {
                                    val button = checkNotNull(overlay.view).findViewById<View>(R.id.automation_panel_positive)
                                    withTimeout(8_000) {
                                        while (!button.isShown || !button.isLaidOut || button.isLayoutRequested) delay(50)
                                    }
                                    if (virtual) {
                                        val preview = checkNotNull(overlay.view).findViewById<android.view.TextureView>(R.id.automation_isolated_screen)
                                        withTimeout(10_000) { while (!preview.isAvailable) delay(100) }
                                        assertTrue(preview.isShown)
                                    }
                                    val location = IntArray(2)
                                    button.getLocationOnScreen(location)
                                    (location[0] + button.width / 2f) to (location[1] + button.height / 2f)
                                }
                                assertTrue(service.clickAwait(x, y))
                                withTimeout(10_000) { confirmedByWindow.await() }
                            } else {
                                assertEquals(frame.message, TaskStatus.RUNNING, frame.status)
                            }
                        }
                    }
                } finally {
                    withContext(Dispatchers.Main) { overlay.finish(spec.runId, "test") }
                }
                assertEquals(result.message, TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
                assertTrue("Did not observe $expectedLabel", sawOutcome)
                assertEquals(1, confirmed)
                val expectedSteps = when {
                    change != Change.CLOCK_ONLY -> 0
                    virtual -> 2 // Launch plus one tap.
                    else -> 1
                }
                assertEquals(expectedSteps, result.steps)
                if (virtual) assertEquals(mainWindow, service.targetRoot(0)?.windowId)
            }
        }
        if (virtual) assertEquals(null, VirtualDisplayController.getDisplayId())
    }
}
