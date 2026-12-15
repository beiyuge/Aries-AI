package com.ai.phoneagent.automation

import android.content.Intent
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ai.phoneagent.AutomationOverlay
import com.ai.phoneagent.PhoneAgentAccessibilityService
import com.ai.phoneagent.core.automation.AutomationModel
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.core.config.AgentConfiguration
import com.ai.phoneagent.data.model.ChatContent
import com.ai.phoneagent.data.model.ContentPart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

/** Real JNI, overlay, accessibility service and a separate app. Only the model is scripted. */
@RunWith(AndroidJUnit4::class)
class SwipeChannelDeviceTest {
    @Test fun scrollMovesTheListWithoutTouch() = exercise(false)
    @Test fun legacySwipeMovesTheListByTouch() = exercise(true)

    private fun exercise(gestureOnly: Boolean): Unit = runBlocking {
        val selection = InstrumentationRegistry.getArguments().getString("previewChannels")
        assumeTrue(selection == "all" || selection == "ACCESSIBILITY")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val fixture = instrumentation.context.packageName
        val services = GlobalContext.get()
        val service = withTimeout(60_000) {
            while (PhoneAgentAccessibilityService.instance == null) delay(100)
            checkNotNull(PhoneAgentAccessibilityService.instance)
        }
        fun visible(label: String) = service.targetRoot(0)
            ?.takeIf { it.packageName?.toString() == fixture }
            ?.findAccessibilityNodeInfosByText(label)?.any { it.text.toString() == label } == true

        val spec = RunSpec(
            "scroll-fixture", "向上滑动一下", AgentConfiguration.DEFAULT, AutomationLevel.BALANCED,
            "", "", "script", local = false, enforceDescription = true, mirrorToChat = false,
            background = false,
        )
        val expected = if (gestureOnly) "Moved by gesture" else "Moved by list"
        var calls = 0
        val model = AutomationModel { messages ->
            val text = when (val content = messages.last().content) {
                is ChatContent.Text -> content.text
                is ChatContent.Multimodal -> content.parts.filterIsInstance<ContentPart.TextPart>().single().text
            }
            check(text.contains("当前应用：" + fixture + "，"))
            if (++calls == 1) {
                check(visible("Scroll at top"))
                if (gestureOnly) "do(action=Swipe,start_x=500,start_y=760,end_x=500,end_y=260)"
                else "do(action=Scroll,direction=down)"
            } else {
                // Never send a second action to make an ineffective first attempt look successful.
                check(calls == 2)
                withTimeout(15_000) { while (!visible(expected)) delay(100) }
                "finish(message=done)"
            }
        }
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            val intent = Intent().setClassName(fixture, ChannelFixtureActivity::class.java.name)
                .putExtra("swipeFixture", true).putExtra("gestureOnly", gestureOnly)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            scenario.onActivity { it.startActivity(intent) }
            withTimeout(60_000) { while (!visible("Scroll at top")) delay(100) }
            val initial = TaskSnapshot(spec.runId, spec.goal, System.currentTimeMillis())
            val overlay = services.get<AutomationOverlay>()
            val device = AndroidTaskDevice(context, service, spec, services.get(), overlay, services.get(),
                SystemClock.elapsedRealtime()) { false }
            device.use {
                withContext(Dispatchers.Main) {
                    overlay.attach(service, initial, spec.config.maxSteps) { _, _, _ -> false }
                }
                val result = try {
                    withTimeout(90_000) {
                        AndroidTaskHost(context.resources, spec, device, model, Channel(4)).run(initial) { frame ->
                            withContext(Dispatchers.Main) { overlay.render(frame, "test") }
                            assertEquals(frame.message, TaskStatus.RUNNING, frame.status)
                        }
                    }
                } finally {
                    withContext(Dispatchers.Main) { overlay.finish(spec.runId, "test") }
                }
                assertEquals(result.message, TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
                assertEquals(1, result.steps)
                assertEquals(2, calls)
                assertTrue(visible(expected))
            }
        }
    }
}
