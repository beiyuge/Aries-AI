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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

/** Real JNI, overlay, accessibility service and a separate app. Only the model is scripted. */
@RunWith(AndroidJUnit4::class)
class SwipeChannelDeviceTest {
    @Test fun scrollMovesTheListWithoutTouch() = exercise("do(action=Scroll,list=1,direction=down)", "Moved by list")
    @Test fun explicitSwipeStillUsesTouchOnAScrollableList() =
        exercise("do(action=Swipe,start_x=500,start_y=760,end_x=500,end_y=260)", "Moved by gesture")
    @Test fun selectSecondListAndPositionWithoutModelRepairs() = exercise(null, "Right 37", pair = true)
    @Test fun pageToTheNamedSideAndRowWhenPositionIsUnavailable() =
        exercise(null, "Right 37", pair = true, pageOnly = true)
    @Test fun pageInTheSecondListWhenPositionIsUnavailable() =
        exercise("ScrollTo(list=2,text=\"Right 37\",direction=down)", "Right 37", pair = true, pageOnly = true)

    private fun exercise(command: String?, expected: String, pair: Boolean = false, pageOnly: Boolean = false): Unit = runBlocking {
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
            ?.findAccessibilityNodeInfosByText(label)?.any { it.isVisibleToUser && it.text.toString() == label } == true

        val ready = if (pair) "Right 1" else "Scroll at top"
        val goal = when {
            pageOnly && command == null -> "请把右侧列表滚到第37项"
            pageOnly -> "在右侧列表中找到指定条目后报告结果"
            pair -> "将第2个列表滑到第37项"
            else -> "向上滑动一下"
        }
        val spec = RunSpec(
            "scroll-fixture", goal, AgentConfiguration.DEFAULT, AutomationLevel.BALANCED,
            "", "", "script", local = false, enforceDescription = true, mirrorToChat = false,
            background = false,
        )
        var calls = 0
        val model = AutomationModel { messages ->
            val text = when (val content = messages.last().content) {
                is ChatContent.Text -> content.text
                is ChatContent.Multimodal -> content.parts.filterIsInstance<ContentPart.TextPart>().single().text
            }
            check(text.contains("当前应用：" + fixture + "，"))
            if (++calls == 1) {
                check(visible(ready))
                check(text.contains(if (pair) "列表 2" else "列表 1"))
                checkNotNull(command)
            } else {
                check(pageOnly && calls == 2 && visible(expected))
                check(text.contains("目标文字已可见"))
                "finish(message=found)"
            }
        }
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            val intent = Intent().setClassName(fixture, ChannelFixtureActivity::class.java.name)
                .putExtra("swipeFixture", !pair)
                .putExtra("positionFixture", pair)
                .putExtra("pageOnly", pageOnly)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            var expectedSize = ""
            scenario.onActivity {
                val display = it.windowManager.maximumWindowMetrics.bounds
                expectedSize = "${display.width()}x${display.height()}"
                it.startActivity(intent)
            }
            withTimeout(60_000) { while (!visible(ready)) delay(100) }
            val initial = TaskSnapshot(spec.runId, spec.goal, System.currentTimeMillis())
            val overlay = services.get<AutomationOverlay>()
            val device = AndroidTaskDevice(context, service, spec, services.get(), overlay, services.get(),
                SystemClock.elapsedRealtime()) { false }
            // Keep only fixture indices in failure diagnostics. An animation may
            // present several valid intermediate ranges before reaching its row.
            val ranges = mutableListOf<String>()
            val actions = mutableListOf<String>()
            val monitored = object : TaskDevice by device {
                override suspend fun observe(image: Boolean): JsonObject = device.observe(image).also { event ->
                    val screen = event.getValue("observation").jsonObject
                    assertEquals("gesture and list observations must include system insets",
                        expectedSize, "${screen.getValue("width")}x${screen.getValue("height")}")
                    val lists = screen["lists"]?.jsonArray
                    val right = lists?.getOrNull(1)?.jsonObject ?: return@also
                    val rows = right.getValue("visible").jsonArray.map { it.jsonObject["row"].toString().toInt() }
                    ranges.add("${rows.minOrNull()}..${rows.maxOrNull()}")
                }
                override suspend fun dispatch(effect: JsonObject): JsonObject {
                    val action = effect.getValue("action").jsonObject
                    val plan = action["list"]?.jsonObject
                    actions += (plan?.get("position") ?: plan?.get("direction") ?: action["name"]).toString()
                    return device.dispatch(effect)
                }
            }
            device.use {
                withContext(Dispatchers.Main) {
                    overlay.attach(service, initial, spec.config.maxSteps) { _, _, _ -> false }
                }
                val result = try {
                    withTimeout(90_000) {
                        AndroidTaskHost(context.resources, spec, monitored, model, Channel(4)).run(initial) { frame ->
                            withContext(Dispatchers.Main) { overlay.render(frame, "test") }
                            assertEquals(frame.message, TaskStatus.RUNNING, frame.status)
                        }
                    }
                } finally {
                    withContext(Dispatchers.Main) { overlay.finish(spec.runId, "test") }
                }
                val detail = "${result.message}, ranges=$ranges, actions=$actions"
                if (pageOnly) {
                    val byRow = command == null
                    assertEquals(detail, if (byRow) TaskStatus.SUCCEEDED else TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
                    assertEquals(if (byRow) 0 else 2, calls)
                    assertTrue(detail, result.steps in 1..12 && actions.all { it == "\"down\"" })
                } else {
                    assertEquals(detail, TaskStatus.SUCCEEDED, result.status)
                    if (pair) assertEquals(detail, listOf("37"), actions)
                    assertEquals(1, result.steps)
                    assertEquals(if (pair) 0 else 1, calls)
                }
                if (pair) {
                    assertTrue("left list moved", visible("Left 1"))
                    if (!pageOnly) assertTrue("wrong position argument", visible("Right position 36"))
                }
                assertTrue(expected, visible(expected))
            }
        }
    }
}
