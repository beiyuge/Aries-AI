package com.ai.phoneagent.core.automation.alarm

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.provider.AlarmClock
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.TextView
import com.ai.phoneagent.automation.HomeCommand
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ai.phoneagent.AutomationOverlay
import com.ai.phoneagent.R
import com.ai.phoneagent.core.automation.ExecutionPlan
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.core.designsystem.theme.AriesMaterialTheme
import com.ai.phoneagent.data.preferences.AutomationResultsRepository
import com.ai.phoneagent.ui.automation.AutomationDialogs
import com.ai.phoneagent.viewmodel.AutomationViewModel
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.koin.core.context.GlobalContext

/**
 * Use MainActivity's real Koin ViewModel and dialog host without the onboarding, chat or update checks.
 * The attached activity only records intents. No alarm is created on the test device.
 */
@RunWith(AndroidJUnit4::class)
class AlarmEntryDeviceTest {
    @Test
    fun fullOnlySkipsReviewWhenAnExplicitTimeIsAvailable() = withAlarmEditor { editor ->
        val host = editor.activity
        val vm = editor.onMain { host.viewModel<AutomationViewModel>().value }
        val runtime = vm.runtime
        val previousTask = runBlocking { withTimeout(30_000) { runtime.restoredTask() } }
        check(!runtime.busy)
        val settings = checkNotNull(runtime.options.value)
        val launches = mutableListOf<Intent>()
        val recorder = editor.onMain {
            object : Activity() {
                init { attachBaseContext(host) }
                override fun startActivity(intent: Intent) { launches.add(intent) }
            }.also { vm.attachHostActivity(it) }
        }
        val results = GlobalContext.get().get<AutomationResultsRepository>()
        val overlay = GlobalContext.get().get<AutomationOverlay>()
        val requirePanel = InstrumentationRegistry.getArguments().getString("requireAlarmOverlay") == "true"
        val previousResult = results.getLastResultBlocking()
        val runs = listOf(
            "BALANCED" to "定个闹钟",
            "BALANCED" to "帮我定个晚上七点半的闹钟",
            "FULL" to "定个闹钟",
            "FULL" to "帮我定个晚上七点半的闹钟",
        ).associateBy { UUID.randomUUID().toString() }
        editor.setContent { AriesMaterialTheme { AutomationDialogs(vm.prompt) } }
        try {
            for ((id, case) in runs) {
                val (level, goal) = case
                runBlocking { assertTrue(runtime.changeOptions(settings.copy(level = level))) }
                assertTrue(ExecutionPlan.resolve(goal) { error("Alarm should not read device permissions") } is ExecutionPlan.Alarm)
                editor.onMain {
                    vm.consumeLaunchArgs(AutomationViewModel.LaunchArgs(
                        automationTask = goal,
                        automationAutoStart = true,
                        runId = id,
                        draft = AutomationViewModel.HomeDraft(1, 5),
                    ))
                }
                editor.await { runtime.task.value?.runId == id }
                val accepted = runBlocking { withTimeout(15_000) { vm.launchEvents.first() } }
                check(accepted is AutomationViewModel.LaunchEvent.DraftAccepted)
                assertEquals(AutomationViewModel.HomeDraft(1, 5), accepted.draft)
                assertEquals(id, accepted.run.value.runId)
                assertEquals(goal, accepted.run.value.goal)
                val waiting = checkNotNull(runtime.task.value)
                assertEquals(goal, waiting.goal)
                assertEquals(level, waiting.level)
                if (level == "FULL" && goal != "定个闹钟") {
                    editor.await { !runtime.busy }
                    editor.onMain {
                        assertNull(vm.prompt)
                        assertNull(overlay.view)
                    }
                    assertEquals(TaskStatus.SUBMITTED, runtime.task.value?.status)
                    val intent = launches.single()
                    assertEquals(AlarmClock.ACTION_SET_ALARM, intent.action)
                    assertEquals(19, intent.getIntExtra(AlarmClock.EXTRA_HOUR, -1))
                    assertEquals(30, intent.getIntExtra(AlarmClock.EXTRA_MINUTES, -1))
                    assertEquals(TaskStatus.SUBMITTED.name, results.getLastResultBlocking().status)
                    assertFalse(results.getLastResultBlocking().success)
                    continue
                }
                assertEquals(TaskStatus.WAITING_INPUT, waiting.status)
                assertTrue(runtime.busy)
                assertFalse(runtime.submit(id, waiting.sequence, com.ai.phoneagent.automation.ControlEvent("resume")))
                editor.await { vm.prompt != null || overlay.view != null }
                val panel = editor.onMain { overlay.view }
                if (requirePanel) {
                    checkNotNull(panel) {
                        "No floating alarm editor, service connected = ${com.ai.phoneagent.PhoneAgentAccessibilityService.instance != null}"
                    }
                }
                if (panel != null) {
                    editor.await { panel.isAttachedToWindow && panel.isLaidOut }
                    editor.onMain {
                        assertTrue(panel.isShown)
                        if (goal != "定个闹钟" && InstrumentationRegistry.getArguments().getString("captureUi") == "true") {
                            val bitmap = Bitmap.createBitmap(panel.width, panel.height, Bitmap.Config.ARGB_8888)
                            panel.draw(Canvas(bitmap))
                            File(host.cacheDir, "alarm-panel.png").outputStream().use {
                                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                            }
                            bitmap.recycle()
                        }
                        assertNull(vm.prompt)
                        val input = panel.findViewById<EditText>(R.id.automation_panel_answer)
                        val submit = panel.findViewById<TextView>(R.id.automation_panel_positive)
                        val cancel = panel.findViewById<View>(R.id.automation_panel_negative)
                        val preview = panel.findViewById<TextView>(R.id.automation_panel_message)
                        assertEquals(host.getString(R.string.alarm_submit), submit.text.toString())
                        if (goal == "定个闹钟") {
                            assertFalse(submit.isEnabled)
                            input.setText("2760")
                            assertFalse(submit.isEnabled)
                            input.setText("0730")
                            assertTrue(submit.isEnabled)
                            assertTrue(preview.text.contains("07:30"))
                        } else {
                            assertEquals("1930", input.text.toString())
                            assertTrue(preview.text.contains("19:30"))
                        }
                        if (level == "FULL") {
                            submit.performClick()
                            submit.performClick()
                        } else if (goal == "定个闹钟") {
                            // Losing the window must reveal the dialog without dispatching a write.
                            checkNotNull(panel.context.getSystemService(WindowManager::class.java)).removeViewImmediate(panel)
                        } else cancel.performClick()
                    }
                    if (level == "BALANCED" && goal == "定个闹钟") {
                        editor.await { vm.prompt != null }
                        editor.onMain { assertEquals("0730", vm.prompt?.review?.input) }
                        assertTrue(launches.isEmpty())
                        assertTrue(editor.submit(editor.painted("0730"), HomeCommand.DISMISS_ALARM))
                    }
                } else {
                    editor.onMain { assertTrue(vm.prompt != null) }
                    val rendered = editor.painted()
                    val alarm = checkNotNull(rendered.alarm)
                    if (goal == "定个闹钟") {
                        assertEquals(host.getString(R.string.alarm_ask_time), alarm.title)
                        assertFalse(alarm.valid)
                    } else {
                        assertTrue(alarm.description.contains("19:30"))
                        assertTrue(alarm.valid)
                    }
                    assertTrue(editor.submit(rendered, HomeCommand.DISMISS_ALARM))
                }
                editor.await { !runtime.busy }
                editor.onMain {
                    assertNull(vm.prompt)
                    assertNull(overlay.view)
                }
                if (panel != null && level == "FULL") {
                    val intent = launches.single()
                    assertEquals(AlarmClock.ACTION_SET_ALARM, intent.action)
                    assertEquals(7, intent.getIntExtra(AlarmClock.EXTRA_HOUR, -1))
                    assertEquals(30, intent.getIntExtra(AlarmClock.EXTRA_MINUTES, -1))
                    assertEquals(TaskStatus.SUBMITTED, runtime.task.value?.status)
                    launches.clear()
                    continue
                }
                assertEquals(TaskStatus.CANCELLED, runtime.task.value?.status)
                val saved = results.getLastResultBlocking()
                assertEquals(id, saved.runId)
                assertEquals(TaskStatus.CANCELLED.name, saved.status)
                assertEquals(0, saved.steps)
                assertFalse(saved.success)
                assertTrue(launches.isEmpty())
            }
        } finally {
            if (runtime.task.value?.runId in runs.keys) {
                editor.onMain {
                    vm.prompt?.dismiss()
                    overlay.view?.findViewById<View>(R.id.automation_panel_negative)?.performClick()
                }
                editor.await { !runtime.busy }
                if (results.getLastResultBlocking().runId in runs.keys) {
                    runBlocking {
                        with(previousResult) {
                            results.saveResult(
                                success, message, steps, time, log, runId, goal, startedAt, status, level,
                            )
                        }
                    }
                }
                if (runtime.task.value?.runId in runs.keys) runtime.mutableTask.value = previousTask
            }
            editor.onMain {
                // Keep a strong reference until the last handoff, then release the host.
                assertFalse(recorder.isFinishing)
                vm.attachHostActivity(null)
            }
            runBlocking { assertTrue(runtime.changeOptions(settings)) }
        }
    }
}
