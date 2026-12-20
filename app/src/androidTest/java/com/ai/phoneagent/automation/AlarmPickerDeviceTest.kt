package com.ai.phoneagent.automation

import android.content.Intent
import android.os.Bundle
import android.os.ResultReceiver
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ai.phoneagent.AutomationOverlay
import com.ai.phoneagent.PhoneAgentAccessibilityService
import com.ai.phoneagent.core.automation.AutomationModel
import com.ai.phoneagent.core.automation.ScreenSnapshot
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.core.automation.alarm.AlarmContinuation
import com.ai.phoneagent.core.automation.alarm.ClockGoal
import com.ai.phoneagent.core.automation.automationDisplaySize
import com.ai.phoneagent.core.automation.buildScreenSnapshot
import com.ai.phoneagent.core.config.AgentConfiguration
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.put
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

/** Separate process, real number pickers, JNI and accessibility service. Never opens the user's clock. */
@RunWith(AndroidJUnit4::class)
class AlarmPickerDeviceTest {
    @Test fun confirmedHandoffAdjustsThreeColumnsAndSavesOnce() = exercise(reviewed = true)
    @Test fun explicitClockGoalUsesTheFullLevelForOneVerifiedSave() = exercise(reviewed = false, clockGoal = true)
    @Test fun oneModelActionAdjustsTimeWithoutSaving() = exercise(reviewed = false)

    @Test fun touchOnlyMinuteWheelUsesOneMeasuredRowAndLeavesOtherColumnsAlone() =
        exercise(reviewed = false, touchOnly = true)

    @Test fun fullAlarmTaskEntersListAdjusts0848To1000AndChecksOneSavedSwitch() =
        exercise(reviewed = false, verifyList = true)

    @Test fun smartApprovesEachDecisionOnceAndVerifiesOneAlarm() =
        exercise(reviewed = false, approval = Approval.APPROVE)

    @Test fun smartManualRejectionOfSaveLeavesTheEditorUnsubmitted() =
        exercise(reviewed = false, approval = Approval.ASK_BEFORE_SAVE)

    private enum class Approval { APPROVE, ASK_BEFORE_SAVE }

    private fun exercise(
        reviewed: Boolean, touchOnly: Boolean = false, approval: Approval? = null,
        verifyList: Boolean = approval != null, clockGoal: Boolean = verifyList,
    ): Unit = runBlocking {
        val selection = InstrumentationRegistry.getArguments().getString("previewChannels")
        assumeTrue(selection == "all" || selection == "ACCESSIBILITY")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val fixture = instrumentation.context.packageName
        val services = GlobalContext.get()
        val service = withTimeout(90_000) {
            while (PhoneAgentAccessibilityService.instance == null) delay(100)
            checkNotNull(PhoneAgentAccessibilityService.instance)
        }

        fun snapshot() = service.targetRoot(0)?.takeIf { it.packageName?.toString() == fixture }?.let { root ->
            val (w, h) = service.automationDisplaySize()
            buildScreenSnapshot(root, w, h, emptyList(), bindActions = true)
        }
        val touches = CopyOnWriteArrayList<Int>()
        val observer = object : ResultReceiver(null) {
            override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                touches.add(resultCode)
            }
        }
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity {
                it.startActivity(Intent().setClassName(fixture, ChannelFixtureActivity::class.java.name)
                    .putExtra("alarmFixture", true).putExtra("touchOnly", touchOnly)
                    .putExtra("alarmListFixture", verifyList)
                    .apply { if (touchOnly) putExtra("minuteChanges", observer) }
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            }
            val ready = if (verifyList) "添加闹钟" else "只响一次"
            withTimeout(60_000) { while (snapshot()?.fixtureLabels?.contains(ready) != true) delay(150) }
            delay(500)
            val page = checkNotNull(snapshot())
            val picker = page.alarmPicker?.info
            if (!verifyList) {
                checkNotNull(picker) { "Missing picker: ${page.fixtureLabels}" }
                assertTrue(picker.toString(), picker.adding && picker.canSaveOnce)
                assertEquals(8, picker.hour.value)
                assertEquals(48, picker.minute.value)
                assertEquals(0, picker.period?.value)
            }
            val target = when {
                verifyList -> LocalTime.of(10, 0)
                touchOnly -> LocalTime.of(8, 49)
                else -> LocalTime.of(19, 50)
            }
            val now = LocalDateTime.now()
            val occurrence = now.with(target).let { if (it.isAfter(now)) it else it.plusDays(1) }
            val alarm = if (reviewed) {
                val continuation = AlarmContinuation(service, context.packageName, -1, fixture, occurrence) { true }
                checkNotNull(continuation.awaitEditor()).also { assertEquals(checkNotNull(picker).key, it.key) }
            } else null
            val save = reviewed || clockGoal
            val goal = when {
                verifyList -> "打开手机的时钟应用，进入闹钟页面，新建一个闹钟，时间设置为明天上午10点，重复方式设为仅一次（不重复），保存后返回闹钟列表并确认该闹钟已创建"
                save -> "设置晚上七点五十的闹钟"
                else -> "把闹钟调到$target，不要保存"
            }
            if (verifyList) {
                // Anchor the screenshot's 11:37 local date so the fixture's 10:00 is the next occurrence.
                val at = occurrence.minusDays(1).withHour(11).withMinute(37)
                val parsed = checkNotNull(com.ai.phoneagent.core.automation.alarm.AlarmRequest.forEditor(goal, at.toLocalDate()))
                assertTrue(parsed.verifyList)
                assertEquals(occurrence, parsed.nextOccurrence(checkNotNull(parsed.initialTime), at))
            }
            val level = if (approval == null) AutomationLevel.FULL else AutomationLevel.SMART
            val spec = RunSpec("alarm-fixture", goal, AgentConfiguration.DEFAULT, level,
                "", "", "script", local = true, background = false, reviewedAlarm = alarm,
                clockGoal = if (clockGoal) ClockGoal(fixture, occurrence, verifyList) else null,
                userRequest = goal.takeIf { approval != null })
            val controls = Channel<ControlEvent>(4)
            val decisions = mutableListOf<String>()
            val ids = mutableSetOf<String>()
            var prompts = 0
            val rejectSave = approval == Approval.ASK_BEFORE_SAVE
            // This clock procedure has no planner. The only model calls must be
            // single-use reviews for the three decisions, never for individual ticks.
            val reviewer = if (approval == null) null else ApprovalAgent { request ->
                assertTrue(spec.reviewEnabled && !spec.modelRequired)
                assertEquals(2, request.messages.size)
                assertEquals(1, request.tools.size)
                val facts = Json.parseToJsonElement(request.messages.last().jsonObject.string("content")).jsonObject
                val id = facts.string("request_id")
                assertTrue(id.isNotBlank() && ids.add(id))
                assertEquals(goal, facts.string("user_request"))
                val proposal = facts.getValue("proposal").jsonObject
                assertEquals(fixture, proposal.string("package"))
                val operation = proposal.string("operation")
                val targetData = proposal.getValue("target").jsonObject
                if (operation == "tap") {
                    assertEquals("添加闹钟", targetData.string("label"))
                } else {
                    assertEquals("10:00", targetData.string("time"))
                    assertEquals("true", targetData["once"].toString())
                }
                decisions += operation
                request.fixtureTool("review_action") {
                    put("request_id", id)
                    put("decision", if (rejectSave && operation == "save_alarm") "ask" else "approve")
                }
            }
            var calls = 0
            val model = AutomationModel { request ->
                check(!save)
                when (++calls) {
                    1 -> request.fixtureTool("read_clock")
                    2 -> {
                        val values = request.receipt().getValue("data").jsonObject
                        check(values["hour"].toString() == "8" && values["minute"].toString() == "48")
                        request.fixtureTool("set_time") {
                            put("hour", target.hour)
                            put("minute", target.minute)
                        }
                    }
                    3 -> {
                        check(request.receipt().string("code") == "time_matched")
                        request.fixtureTool("read_clock")
                    }
                    else -> {
                        val values = request.receipt().getValue("data").jsonObject
                        check(calls == 4 && values["hour"].toString() == target.hour.toString())
                        check(values["minute"].toString() == target.minute.toString())
                        request.fixtureTool("finish") { put("message", "已调整") }
                    }
                }
            }
            val initial = TaskSnapshot(spec.runId, goal, System.currentTimeMillis(),
                sequence = if (reviewed) 2 else 0, level = level.name)
            val overlay = services.get<AutomationOverlay>()
            val device = AndroidTaskDevice(context, service, spec, services.get(), overlay, services.get(),
                SystemClock.elapsedRealtime()) { false }
            val actions = mutableListOf<String>()
            val readings = mutableListOf<String>()
            val monitored = object : TaskDevice by device {
                override suspend fun observe(image: Boolean) = device.observe(image).also { event ->
                    val picker = event.getValue("observation").jsonObject["picker"]?.jsonObject
                    readings += listOf("hour", "minute", "period").joinToString("/") {
                        picker?.get(it)?.jsonObject?.get("value").toString()
                    }
                }

                override suspend fun dispatch(effect: JsonObject): JsonObject {
                    val a = effect.getValue("action").jsonObject
                    val part = a.getValue("fields").jsonObject["part"]
                    val receipt = device.dispatch(effect)
                    actions += "${part ?: a["name"]}=${receipt.string("result")}"
                    return receipt
                }
            }
            device.use {
                withContext(Dispatchers.Main) { overlay.attach(service, initial) { _, _, _ -> false } }
                val result = try {
                    withTimeout(180_000) {
                        AndroidTaskHost(context.resources, spec, monitored, model, controls, reviewer = reviewer).run(initial) { frame ->
                            withContext(Dispatchers.Main) { overlay.render(frame, frame.message) }
                            if (rejectSave && frame.status == TaskStatus.WAITING_CONFIRM) {
                                assertEquals("save_alarm", decisions.lastOrNull())
                                assertTrue(frame.promptId != 0L)
                                assertEquals(1, ++prompts)
                                controls.send(ControlEvent("reject", token = frame.promptId))
                            } else {
                                assertEquals(frame.message, TaskStatus.RUNNING, frame.status)
                            }
                        }
                    }
                } finally {
                    withContext(Dispatchers.Main) { overlay.finish(spec.runId, "test") }
                }
                val after = checkNotNull(snapshot())
                val detail = "${result.message}, actions=$actions, readings=$readings, touches=$touches, ${after.fixtureLabels}"
                if (touchOnly) assertEquals(detail, listOf(target.minute), touches.toList())
                if (verifyList) {
                    assertEquals(0, calls)
                    assertTrue(detail, "8/48/0" in readings && "10/0/0" in readings)
                    assertTrue(detail, actions.none { "scroll" in it || "swipe" in it })
                    if (approval != null) {
                        assertEquals(detail, listOf("tap", "set_time", "save_alarm"), decisions)
                        assertEquals(if (rejectSave) 1 else 0, prompts)
                    }
                    val saves = actions.count { "save_alarm" in it }
                    if (rejectSave) {
                        assertEquals(detail, TaskStatus.CANCELLED, result.status)
                        assertEquals(detail, 0, saves)
                        assertTrue(detail, after.alarmPicker?.info?.adding == true && "Saved x" !in after.fixtureLabels)
                    } else {
                        assertEquals(detail, TaskStatus.SUCCEEDED, result.status)
                        assertEquals(detail, 1, saves)
                        assertTrue(detail, "10:00 只响一次" in after.fixtureLabels && "Saved x1" in after.fixtureLabels)
                    }
                    return@runBlocking
                }
                val wanted = if (save) TaskStatus.SUBMITTED else TaskStatus.MODEL_REPORTED_COMPLETE
                assertEquals(detail, wanted, result.status)
                assertEquals(if (save) 0 else 4, calls)
                assertEquals(detail, if (touchOnly) 1 else if (save) 5 else 4, actions.size)
                val updated = checkNotNull(after.alarmPicker).info
                assertEquals(detail, target.hour % 12, updated.hour.value)
                assertEquals(detail, target.minute, updated.minute.value)
                assertEquals(detail, target.hour / 12, updated.period?.value)
                assertTrue(detail, after.fixtureLabels.contains(if (save) "Saved 19:50 x1" else "确定"))
            }
        }
    }
}

private val ScreenSnapshot.fixtureLabels: String
    get() = elements.joinToString("\n") { it.fullText.ifEmpty { it.label } }
