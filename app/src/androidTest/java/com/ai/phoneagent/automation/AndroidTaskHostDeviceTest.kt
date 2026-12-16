package com.ai.phoneagent.automation

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ai.phoneagent.R
import com.ai.phoneagent.PhoneAgentAccessibilityService
import com.ai.phoneagent.core.automation.AutomationModel
import com.ai.phoneagent.core.automation.ListPlan
import com.ai.phoneagent.core.automation.ScreenMode
import com.ai.phoneagent.core.automation.ScrollDirection
import com.ai.phoneagent.core.automation.SwipePlan
import kotlinx.serialization.json.Json
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.core.config.AgentConfiguration
import com.ai.phoneagent.data.model.ChatContent
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidTaskHostDeviceTest {
    private val strings = InstrumentationRegistry.getInstrumentation().targetContext.resources

    private class Device : TaskDevice {
        var reads = 0
        var captures = 0
        var sent = 0
        var closed = false
        var result = "DISPATCHED"
        var dispatchFailure: Exception? = null
        var surface: Boolean? = null
        override suspend fun prepare(background: Boolean): Boolean {
            check(surface == null || surface == background)
            surface = background
            return true
        }
        override fun resolve(target: String) = ""
        override suspend fun observe(image: Boolean) = buildJsonObject {
            reads++
            if (image) captures++
            put("type", "observed")
            put("observation", buildJsonObject {
                put("package", "example.fixture")
                put("text", "private-page-text")
                put("key", "frame-$sent")
                put("width", 1080)
                put("height", 2400)
                put("hasImage", image)
                put("targets", buildJsonObject {
                    put("1", "详情")
                    put("2", "提交")
                })
            })
        }
        override suspend fun dispatch(effect: JsonObject): JsonObject {
            assertEquals("frame-$sent", effect.string("key"))
            assertEquals("tap", effect.getValue("action").jsonObject.string("name"))
            sent++
            dispatchFailure?.let { throw it }
            return buildJsonObject { put("type", "executed"); put("result", result) }
        }
        override fun image() = PhoneAgentAccessibilityService.ScreenshotData(10, 10, "Zml4dHVyZQ==")
        override fun close() { closed = true }
    }

    private fun spec(mode: ScreenMode, idle: Long = 180_000L, level: AutomationLevel = AutomationLevel.BALANCED) = RunSpec(
        "jni-fixture", "测试任务", AgentConfiguration(
            screenMode = mode, idleTimeoutMs = idle,
        ), level, "", "", "offline-script", false, false, false, background = mode == ScreenMode.VIRTUAL,
    )
    private val initial = TaskSnapshot("jni-fixture", "测试任务", 1L)

    @Test fun fullRunsTheSameSubmitButtonWithoutAConsentEvent(): Unit = runBlocking {
        val device = Device()
        var decisions = 0
        val spec = spec(ScreenMode.ACCESSIBILITY, level = AutomationLevel.FULL)
        val model = AutomationModel {
            if (++decisions == 1) "do(action=Tap,id=2)" else "finish(message=提交完成)"
        }
        val result = withTimeout(30_000) {
            AndroidTaskHost(strings, spec, device, model, Channel(4)).run(initial.copy(level = "FULL")) {
                assertEquals(it.message, 0L, it.promptId)
                assertEquals(TaskStatus.RUNNING, it.status)
            }
        }
        assertEquals(1, device.sent)
        assertEquals(2, decisions)
        assertEquals(TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
    }

    @Test fun allDriversUseTheRealRustSessionAndKeepTheSameRunAcrossPrompts(): Unit = runBlocking {
        for (mode in ScreenMode.entries) {
            val controls = Channel<ControlEvent>(4)
            val device = Device()
            var calls = 0
            val model = AutomationModel { messages ->
                val content = messages.last().content
                when (++calls) {
                    1 -> "do(action=note,text=private-note)"
                    2 -> "do(action=interact,message=日期)"
                    3 -> {
                        assertTrue(content.toString().contains("private-answer"))
                        "do(action=call_api,name=unregistered)"
                    }
                    4 -> {
                        assertTrue(content.toString().contains("未注册"))
                        "do(action=observe_image)"
                    }
                    5 -> {
                        assertTrue(content is ChatContent.Multimodal)
                        "do(action=Tap,id=2)"
                    }
                    6 -> "finish(message=测试完成)"
                    else -> error("unexpected model request")
                }
            }
            val frames = mutableListOf<TaskSnapshot>()
            val terminal = withTimeout(30_000) {
                device.use {
                    AndroidTaskHost(strings, spec(mode), it, model, controls).run(initial) { frame ->
                        frames += frame
                        assertFalse(device.closed)
                        when (frame.status) {
                            TaskStatus.WAITING_INPUT -> {
                                controls.trySend(ControlEvent("accept", "old", frame.promptId - 1))
                                controls.trySend(ControlEvent("accept", "private-answer", frame.promptId))
                            }
                            TaskStatus.WAITING_CONFIRM -> controls.trySend(ControlEvent("accept", token = frame.promptId))
                            else -> Unit
                        }
                    }
                }
            }
            assertTrue(device.closed)
            assertEquals(TaskStatus.MODEL_REPORTED_COMPLETE, terminal.status)
            assertEquals(1, terminal.steps)
            assertEquals(1, device.sent)
            assertEquals(6, calls)
            assertTrue(frames.all { it.runId == initial.runId })
            assertTrue(frames.zipWithNext().all { (a, b) -> b.sequence > a.sequence })
            assertFalse(terminal.log.contains("private-"))
            assertFalse(terminal.log.contains("Zml4dHVyZQ"))
        }
    }

    @Test fun approvedQueryOnlyReturnsMetadataFromTheRecheckedVirtualPage(): Unit = runBlocking {
        val device = Device()
        val controls = Channel<ControlEvent>(4)
        var calls = 0
        val task = withTimeout(15_000) {
            AndroidTaskHost(strings, spec(ScreenMode.VIRTUAL), device, AutomationModel { messages ->
                if (++calls == 1) "do(action=call_api,name=get_page_info)" else {
                    assertTrue(messages.last().content.toString().contains("get_page_info 返回：example.fixture"))
                    "finish(message=done)"
                }
            }, controls).run(initial) { frame ->
                if (frame.status == TaskStatus.WAITING_CONFIRM) {
                    assertTrue(frame.message.contains("example.fixture"))
                    controls.send(ControlEvent("accept", token = frame.promptId))
                }
            }
        }
        assertEquals(TaskStatus.MODEL_REPORTED_COMPLETE, task.status)
        assertEquals(2, device.captures)
        assertEquals(2, calls)
        assertEquals(0, device.sent)
        assertEquals(0, task.steps)
    }

    @Test fun unknownOutcomeReadsBeforeVerificationAndNeverResubmits(): Unit = runBlocking {
        val device = Device().also { it.result = "OUTCOME_UNKNOWN" }
        val controls = Channel<ControlEvent>(4)
        val task = withTimeout(10_000) {
            AndroidTaskHost(strings, spec(ScreenMode.ACCESSIBILITY), device, AutomationModel { "do(action=Tap,id=1)" }, controls)
                .run(initial) {
                    if (it.status == TaskStatus.VERIFY) {
                        assertEquals(2, device.reads)
                        controls.trySend(ControlEvent("reject", token = it.promptId))
                    }
                }
        }
        assertEquals(TaskStatus.CANCELLED, task.status)
        assertEquals(1, device.sent)
    }

    @Test fun recoverableRefusalReplansWithoutSpendingAnInputStep(): Unit = runBlocking {
        val device = Device().also { it.result = "FOCUS_REQUIRED" }
        var calls = 0
        val model = AutomationModel { messages ->
            if (++calls == 1) "do(action=Tap,id=1)" else {
                assertTrue(messages.last().content.toString().contains("输入框未正确聚焦"))
                "finish(message=已检查)"
            }
        }
        val task = withTimeout(10_000) {
            AndroidTaskHost(strings, spec(ScreenMode.ACCESSIBILITY), device, model, Channel(4)).run(initial) {}
        }
        assertEquals(2, calls)
        assertEquals(2, device.reads)
        assertEquals(0, task.steps)
        assertTrue(task.log.contains(strings.getString(R.string.automation_engine_log_repair)))
        assertFalse(task.log.contains("private-page-text"))
    }

    @Test fun exceptionAfterDispatchRequiresVerificationButPermissionDenialStops(): Unit = runBlocking {
        for (failure in listOf(java.io.IOException("private-transport-detail"), SecurityException("private-permission"))) {
            val device = Device().also { it.dispatchFailure = failure }
            val controls = Channel<ControlEvent>(4)
            var verified = false
            val result = withTimeout(10_000) {
                AndroidTaskHost(strings, spec(ScreenMode.ACCESSIBILITY), device, AutomationModel { "do(action=Tap,id=1)" }, controls)
                    .run(initial) { frame ->
                        if (frame.status == TaskStatus.VERIFY) {
                            verified = true
                            controls.send(ControlEvent("reject", token = frame.promptId))
                        }
                    }
            }
            assertEquals(failure is java.io.IOException, verified)
            assertEquals(if (verified) TaskStatus.CANCELLED else TaskStatus.FAILED, result.status)
            assertEquals(1, device.sent)
            assertFalse((result.log + result.message).contains("private-"))
        }
    }

    @Test fun pauseCancelsAnInFlightModelAndResumeUsesANewObservation(): Unit = runBlocking {
        val controls = Channel<ControlEvent>(4)
        val device = Device()
        var cancelled = false
        var calls = 0
        val model = AutomationModel {
            if (++calls == 1) {
                try {
                    controls.send(ControlEvent("pause"))
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            }
            "finish(message=done)"
        }
        val task = withTimeout(10_000) {
            AndroidTaskHost(strings, spec(ScreenMode.ACCESSIBILITY), device, model, controls).run(initial) {
                if (it.status == TaskStatus.PAUSED) {
                    assertTrue(cancelled)
                    controls.trySend(ControlEvent("resume"))
                }
            }
        }
        assertEquals(2, device.reads)
        assertEquals(TaskStatus.MODEL_REPORTED_COMPLETE, task.status)
    }

    @Test fun waitRespectsIdleDeadline(): Unit = runBlocking {
        val task = withTimeout(5000) {
            AndroidTaskHost(strings, spec(ScreenMode.ACCESSIBILITY, 400), Device(),
                AutomationModel { "do(action=wait,duration=60s)" }, Channel(4)).run(initial) {}
        }
        assertEquals(TaskStatus.STOP, task.status)
    }

    @Test fun rustPlansAPixelSwipeAndAcceptsAConfirmedScrollWithAnUnchangedTree(): Unit = runBlocking {
        val base = Device()
        var count = 0
        val device = object : TaskDevice by base {
            override suspend fun dispatch(effect: JsonObject): JsonObject {
                val swipe = Json.decodeFromJsonElement(SwipePlan.serializer(), effect.getValue("swipe"))
                assertEquals(SwipePlan(540,1824,540,624,400,ScrollDirection.DOWN), swipe)
                count++
                return dispatchEvent("SCROLLED")
            }
        }
        var calls = 0
        val model = AutomationModel {
            if (++calls <= 2) "do(action=Scroll,direction=down)" else "finish(message=done)"
        }
        val result = withTimeout(10_000) {
            AndroidTaskHost(strings,spec(ScreenMode.ACCESSIBILITY),device,model,Channel(4)).run(initial) {
                assertEquals(TaskStatus.RUNNING, it.status)
            }
        }
        assertEquals(TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
        assertEquals(2, count)
        assertEquals(2, result.steps)
        assertEquals(3, base.reads)
    }

    @Test fun nativeListAnimationConsumesNoExtraActionOrModelTurn(): Unit = runBlocking {
        val base = Device()
        var count = 0
        val device = object : TaskDevice by base {
            override suspend fun observe(image: Boolean): JsonObject {
                val row = listOf(1, 7, 19, 37)[base.reads++]
                return Json.parseToJsonElement("""
                    {"type":"observed","observation":{
                        "package":"example.fixture","key":"frame-$row","width":1080,"height":2400,
                        "lists":[
                            {"key":"left","visible":[{"row":37}]},
                            {"key":"right","canPosition":true,"rows":60,"columns":1,"down":true,
                             "visible":[{"row":$row,"column":1}]}
                        ]
                    }}
                """).jsonObject
            }
            override suspend fun dispatch(effect: JsonObject): JsonObject {
                assertEquals(1, ++count)
                val action = effect.getValue("action").jsonObject
                assertEquals("scroll", action.string("name"))
                assertEquals(ListPlan(2, "right", position = 37),
                    Json.decodeFromJsonElement(ListPlan.serializer(), action.getValue("list")))
                assertFalse(effect.containsKey("swipe"))
                return dispatchEvent("DISPATCHED")
            }
        }
        var calls = 0
        val model = AutomationModel {
            when (++calls) {
                1 -> "do(action=ScrollTo,list=2,position=37)"
                2 -> {
                    assertEquals(4, base.reads)
                    "finish(message=done)"
                }
                else -> error("unexpected model request")
            }
        }
        val result = withTimeout(15_000) {
            AndroidTaskHost(strings, spec(ScreenMode.ACCESSIBILITY), device, model, Channel(4)).run(initial) {
                assertEquals(TaskStatus.RUNNING, it.status)
            }
        }
        assertEquals(TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
        assertEquals(1, count)
        assertEquals(1, result.steps)
        assertEquals(2, calls)
    }

    @Test fun aBadSwipeIsCorrectedBeforeDispatchOnTheOriginalDisplay(): Unit = runBlocking {
        for (background in listOf(false, true)) {
            val base = Device()
            val spec = RunSpec(
                "jni-fixture", "向上滑动", AgentConfiguration(screenMode = ScreenMode.SHIZUKU),
                AutomationLevel.BALANCED, "", "", "fixture", local = false,
                enforceDescription = true, mirrorToChat = false, background = background,
            )
            val device = object : TaskDevice by base {
                override suspend fun dispatch(effect: JsonObject): JsonObject {
                    assertEquals(background, base.surface)
                    assertEquals(1, ++base.sent)
                    assertEquals(SwipePlan(540, 1824, 540, 624, 400, ScrollDirection.DOWN),
                        Json.decodeFromJsonElement(SwipePlan.serializer(), effect.getValue("swipe")))
                    return dispatchEvent("SCROLLED")
                }
            }
            var calls = 0
            val model = AutomationModel {
                when (++calls) {
                    1 -> "do(action=Swipe,start=[500,760],end=[500,260],direction=up)"
                    2 -> "do(action=Swipe,start_x=500,start_y=760,end_x=500,end_y=260)"
                    else -> "finish(message=done)"
                }
            }
            val result = withTimeout(15_000) {
                AndroidTaskHost(strings, spec, device, model, Channel(4)).run(initial) {
                    assertEquals(TaskStatus.RUNNING, it.status)
                }
            }
            assertEquals(TaskStatus.SUCCEEDED, result.status)
            assertEquals(2, calls)
            assertEquals(1, base.sent)
            assertEquals(1, result.steps)
            assertTrue(result.log.contains(strings.getString(R.string.automation_engine_log_format)))
        }
    }

    @Test fun chatAndDirectEntryAgreeOnTheBackgroundFlag(): Unit = runBlocking {
        val handoff = checkNotNull(chatHandoff("""好的。
[[AUTO_EXECUTE:{"instruction":"打开地图","background":true}]]"""))
        assertEquals("打开地图", handoff.instruction)
        assertEquals(true, handoff.background)
        assertEquals(null, chatHandoff("""[[AUTO_EXECUTE:{"instruction":"打开地图","background":"false"}]]"""))
        val device = Device()
        val spec = RunSpec("jni-fixture", "查看天气", AgentConfiguration(screenMode = ScreenMode.SHIZUKU),
            AutomationLevel.BALANCED, "", "", "fixture", false, false, false)
        var calls = 0
        val model = AutomationModel { messages ->
            if (++calls == 1) {
                assertEquals(0, device.reads)
                assertEquals(null, device.surface)
                assertTrue(messages.last().content is ChatContent.Text)
                "do(action=Start,background=true)"
            } else {
                assertEquals(true, device.surface)
                assertTrue(messages.last().content is ChatContent.Multimodal)
                "finish(message=done)"
            }
        }
        val result = withTimeout(10_000) {
            AndroidTaskHost(strings,spec,device,model,Channel(4)).run(initial) {}
        }
        assertEquals(TaskStatus.MODEL_REPORTED_COMPLETE, result.status)
        assertTrue(result.isolated)
        assertEquals(2,calls)
    }

    @Test fun nativeCountdownNeverAnswersSensitiveOperations() {
        assertTrue(canUseCountdown("打开设置"))
        assertFalse(canUseCountdown("打开应用并转账"))
    }
}
