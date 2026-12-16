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
import com.ai.phoneagent.core.automation.alarm.AlarmContinuation
import com.ai.phoneagent.core.automation.alarm.ClockGoal
import com.ai.phoneagent.core.automation.automationDisplaySize
import com.ai.phoneagent.core.automation.buildScreenSnapshot
import com.ai.phoneagent.core.config.AgentConfiguration
import com.ai.phoneagent.data.model.ChatContent
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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

    private fun exercise(reviewed: Boolean, touchOnly: Boolean = false, clockGoal: Boolean = false): Unit = runBlocking {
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
            buildScreenSnapshot(root, "fixture", null, fixture, w, h, null, null, emptyList(), bindActions = true)
        }
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity {
                it.startActivity(Intent().setClassName(fixture, ChannelFixtureActivity::class.java.name)
                    .putExtra("alarmFixture", true).putExtra("touchOnly", touchOnly)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            }
            withTimeout(60_000) { while (snapshot()?.text?.contains("只响一次") != true) delay(150) }
            delay(500)
            val page = checkNotNull(snapshot())
            val picker = checkNotNull(page.alarmPicker) { "Missing picker: ${page.text}" }.info
            assertTrue(picker.toString(), picker.adding && picker.canSaveOnce)
            assertEquals(8, picker.hour.value)
            assertEquals(48, picker.minute.value)
            assertEquals(0, picker.period?.value)
            val target = if (touchOnly) LocalTime.of(8, 49) else LocalTime.of(19, 50)
            val now = LocalDateTime.now()
            val occurrence = now.with(target).let { if (it.isAfter(now)) it else it.plusDays(1) }
            val alarm = if (reviewed) {
                val continuation = AlarmContinuation(service, context.packageName, -1, fixture, occurrence) { true }
                checkNotNull(continuation.awaitEditor()).also { assertEquals(picker.key, it.key) }
            } else null
            val save = reviewed || clockGoal
            val goal = if (save) "设置晚上七点五十的闹钟" else "把闹钟调到$target，不要保存"
            val spec = RunSpec("alarm-fixture", goal, AgentConfiguration.DEFAULT, AutomationLevel.FULL,
                "", "", "script", local = true, enforceDescription = true, mirrorToChat = false,
                background = false, reviewedAlarm = alarm, clockGoal = if (clockGoal) ClockGoal(fixture, occurrence) else null)
            var calls = 0
            val model = AutomationModel { messages ->
                check(!save)
                val text = (messages.last().content as ChatContent.Text).text
                if (++calls == 1) {
                    check("滚轮当前选中 08:48" in text)
                    "do(action=SetTime,hour=${target.hour},minute=${target.minute})"
                } else {
                    check(calls == 2 && "已核对滚轮时间为 $target" in text)
                    "finish(message=已调整)"
                }
            }
            val initial = TaskSnapshot(spec.runId, goal, System.currentTimeMillis(), sequence = if (reviewed) 2 else 0)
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
                withContext(Dispatchers.Main) { overlay.attach(service, initial, spec.config.maxSteps) { _, _, _ -> false } }
                val result = try {
                    withTimeout(90_000) {
                        AndroidTaskHost(context.resources, spec, monitored, model, Channel(4)).run(initial) { frame ->
                            withContext(Dispatchers.Main) { overlay.render(frame, frame.message) }
                            assertEquals(frame.message, TaskStatus.RUNNING, frame.status)
                        }
                    }
                } finally {
                    withContext(Dispatchers.Main) { overlay.finish(spec.runId, "test") }
                }
                val after = checkNotNull(snapshot())
                val detail = "${result.message}, actions=$actions, readings=$readings, ${after.text}"
                val wanted = if (save) TaskStatus.SUBMITTED else TaskStatus.MODEL_REPORTED_COMPLETE
                assertEquals(detail, wanted, result.status)
                assertEquals(if (save) 0 else 2, calls)
                assertEquals(detail, if (touchOnly) 1 else if (save) 5 else 4, actions.size)
                val updated = checkNotNull(after.alarmPicker).info
                assertEquals(target.hour % 12, updated.hour.value)
                assertEquals(target.minute, updated.minute.value)
                assertEquals(target.hour / 12, updated.period?.value)
                assertTrue(detail, after.text.contains(if (save) "Saved 19:50 x1" else "确定"))
            }
        }
    }
}
