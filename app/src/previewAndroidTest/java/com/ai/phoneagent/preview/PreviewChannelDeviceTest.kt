package com.ai.phoneagent.preview

import android.content.Intent
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ai.phoneagent.PhoneAgentAccessibilityService
import com.ai.phoneagent.ShizukuBridge
import com.ai.phoneagent.VirtualDisplayController
import com.ai.phoneagent.automation.ChannelFixtureActivity
import com.ai.phoneagent.core.automation.AutomationModel
import com.ai.phoneagent.core.automation.ScreenMode
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.core.config.AgentConfiguration
import com.ai.phoneagent.data.model.ChatContent
import com.ai.phoneagent.data.model.ContentPart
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
class PreviewChannelDeviceTest {
    @Test fun accessibility() = exercise(ScreenMode.ACCESSIBILITY)
    @Test fun shizuku() = exercise(ScreenMode.SHIZUKU)
    @Test fun virtual() = exercise(ScreenMode.VIRTUAL)

    private fun exercise(mode: ScreenMode): Unit = runBlocking {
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
            "channel-" + mode.name, if (virtual) "open $fixture" else "Run fixture", AgentConfiguration(
                useShizukuInteraction = mode != ScreenMode.ACCESSIBILITY,
                useBackgroundVirtualDisplay = virtual,
            ), PreviewLevel.BALANCED, "", "", "script", false, false, false,
        )
        val controls = Channel<ControlEvent>(4)
        var confirmed = 0
        var received = false
        var calls = 0
        val model = AutomationModel { messages ->
            val content = messages.last().content
            val text = when (content) {
                is ChatContent.Text -> content.text
                is ChatContent.Multimodal -> content.parts.filterIsInstance<ContentPart.TextPart>().single().text
            }
            assertTrue("Unexpected foreground application", text.contains("当前应用：" + fixture + "，"))
            if (virtual) assertTrue("Missing virtual frame", content is ChatContent.Multimodal)
            if (text.contains("Received 1")) {
                received = true
                "finish(message=done)"
            } else {
                check(++calls <= 3) { "Button did not change after an authorized input" }
                val id = checkNotNull(Regex("""\[(\d+)] Fixture button""").find(text)).groupValues[1]
                "do(action=Tap,id=$id,desc=Fixture)"
            }
        }
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            val device = AndroidTaskDevice(context, service, spec, services.get(), services.get(), services.get(),
                SystemClock.elapsedRealtime()) { false }
            device.use {
                var display = 0
                var ready = false
                var mainWindow: Int? = null
                val fixtureDevice = object : TaskDevice by device {
                    override fun prepare(): Boolean {
                        if (!device.prepare()) return false
                        if (virtual) {
                            display = checkNotNull(VirtualDisplayController.getDisplayId())
                            assertTrue(display > 0)
                            mainWindow = checkNotNull(service.targetRoot(0)).windowId
                            // Let the Rust launch shortcut and the production display driver open the fixture.
                            assertEquals(fixture, device.resolve(fixture))
                            return true
                        }
                        val intent = Intent().setClassName(fixture, ChannelFixtureActivity::class.java.name)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        scenario.onActivity { activity -> activity.startActivity(intent) }
                        return true
                    }

                    override suspend fun observe(image: Boolean): JsonObject {
                        if (!ready) {
                            withTimeout(60_000) {
                                while (service.targetRoot(display)?.packageName?.toString() != fixture) delay(250)
                            }
                            delay(700)
                            ready = true
                        }
                        return device.observe(image)
                    }
                }
                val initial = TaskSnapshot(spec.runId, spec.goal, System.currentTimeMillis(), preview = true)
                val result = withTimeout(180_000) {
                    TaskRunner(context.resources, spec, fixtureDevice, model, controls).run(initial) { frame ->
                        if (frame.status == TaskStatus.WAITING_CONFIRM) {
                            assertTrue(frame.message.contains("Fixture button"))
                            confirmed++
                            controls.send(ControlEvent("accept", token = frame.promptId))
                        } else {
                            assertEquals(frame.message, TaskStatus.RUNNING, frame.status)
                        }
                    }
                }
                assertEquals(result.message, TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
                assertTrue(received)
                assertEquals(if (virtual) 2 else 1, result.steps)
                assertTrue(confirmed > 0)
                if (virtual) assertEquals(mainWindow, service.targetRoot(0)?.windowId)
            }
        }
        if (virtual) assertEquals(null, VirtualDisplayController.getDisplayId())
    }
}
