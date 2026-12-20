package com.ai.phoneagent.automation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.WindowManager.LayoutParams
import android.widget.EditText
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ai.phoneagent.AutomationOverlay
import com.ai.phoneagent.PhoneAgentAccessibilityService
import com.ai.phoneagent.R
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.automation.TaskStatus
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

/** Run on the isolated AVD with its accessibility service enabled, without a host Activity. */
@RunWith(AndroidJUnit4::class)
class AutomationOverlayDeviceTest {
    @Test fun onePromptOneResponseAcrossWindowAndTaskPage(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("previewChannels") in setOf("all", "ACCESSIBILITY"))
        val service = withTimeout(60_000) {
            while (PhoneAgentAccessibilityService.instance == null) delay(100)
            checkNotNull(PhoneAgentAccessibilityService.instance)
        }
        val runtime = GlobalContext.get().get<AutomationRuntime>()
        val overlay = GlobalContext.get().get<AutomationOverlay>()
        val old = runtime.restoredTask()
        val initial = TaskSnapshot("overlay-test", "闹钟测试", 1, steps = 2, sequence = 1, maxSteps = 30)
        val events = Channel<ControlEvent>(4)
        fun consume() = events.tryReceive().getOrThrow()
        fun assertNoCommand() = assertTrue(events.tryReceive().isFailure)
        assertNotNull(runtime.reserve(initial, events))
        try {
            withContext(Dispatchers.Main) {
                overlay.attach(service, initial, runtime::submit)
                val panel = checkNotNull(overlay.view) { "WindowManager refused the accessibility overlay" }
                val body = panel.findViewById<View>(R.id.automation_panel_body)
                val header = panel.findViewById<View>(R.id.automation_panel_header)
                val positive = panel.findViewById<TextView>(R.id.automation_panel_positive)
                val negative = panel.findViewById<TextView>(R.id.automation_panel_negative)
                val answer = panel.findViewById<EditText>(R.id.automation_panel_answer)
                fun frame(status: TaskStatus, seq: Long, text: String = ""): TaskSnapshot {
                    val next = initial.copy(status = status, sequence = seq, promptId = if (text.isEmpty()) 0 else seq, message = text)
                    runtime.mutableTask.value = next
                    overlay.render(next, "test")
                    return next
                }
                suspend fun capture(name: String) {
                    if (args.getString("captureUi") != "true") return
                    delay(600)
                    // Only render the test panel with its hard-coded, synthetic question.
                    val bitmap = Bitmap.createBitmap(panel.width, panel.height, Bitmap.Config.ARGB_8888)
                    panel.draw(Canvas(bitmap))
                    File(service.cacheDir, "panel-$name.png").outputStream().use {
                        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                    bitmap.recycle()
                }

                withTimeout(8_000) { while (!panel.isAttachedToWindow || !panel.isLaidOut) delay(50) }
                assertEquals(LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, (panel.layoutParams as LayoutParams).type)
                assertEquals(View.GONE, body.visibility)
                header.performClick()
                assertEquals(View.VISIBLE, body.visibility)
                positive.performClick()
                assertEquals("pause", consume().type)
                frame(TaskStatus.PAUSED, 2)
                positive.performClick()
                assertEquals("resume", consume().type)

                val prompt = frame(TaskStatus.WAITING_CONFIRM, 3, "时钟 · 新建闹钟\n允许点击「保存」并设定 07:30 的闹钟吗？")
                assertEquals(View.VISIBLE, body.visibility)
                assertTrue(positive.filterTouchesWhenObscured)
                assertTrue((panel.layoutParams as LayoutParams).flags and LayoutParams.FLAG_NOT_FOCUSABLE != 0)
                assertFalse(runtime.submit(initial.runId, 3, ControlEvent("accept", token = 2)))
                awaitPanelLayout(panel)
                capture("confirm")
                positive.performClick()
                positive.performClick()
                assertEquals(ControlEvent("accept", token = 3), consume())
                assertNoCommand()
                assertFalse(runtime.submit(initial.runId, prompt.sequence, ControlEvent("accept", token = prompt.promptId)))
                assertEquals(View.GONE, body.visibility)
                frame(TaskStatus.WAITING_INPUT, 4, "你想把闹钟设在几点？")
                assertTrue((panel.layoutParams as LayoutParams).flags and LayoutParams.FLAG_NOT_FOCUSABLE == 0)
                assertFalse(positive.isEnabled)
                answer.setText("   ")
                assertFalse(positive.isEnabled)
                answer.setText("07:30")
                assertTrue(positive.isEnabled)
                capture("input")
                positive.performClick()
                assertEquals(ControlEvent("accept", "07:30", 4), consume())
                assertTrue(answer.text.isEmpty())
                assertTrue((panel.layoutParams as LayoutParams).flags and LayoutParams.FLAG_NOT_FOCUSABLE != 0)
                frame(TaskStatus.TAKE_OVER, 5, "请接管")
                header.performClick()
                assertEquals(View.GONE, body.visibility)
                header.performClick()
                positive.performClick()
                assertEquals(ControlEvent("accept", token = 5), consume())
                frame(TaskStatus.VERIFY, 6, "请核实上一步结果")
                assertEquals(service.getString(R.string.automation_overlay_verified), positive.text.toString())
                assertTrue(runtime.submit(initial.runId, 6, ControlEvent("accept", token = 6)))
                negative.performClick()
                assertEquals(ControlEvent("accept", token = 6), consume())
                assertNoCommand()
                frame(TaskStatus.WAITING_CONFIRM, 7, "仅用于测试拒绝")
                negative.performClick()
                assertEquals(ControlEvent("reject", token = 7), consume())

                assertNoCommand()
                overlay.withHidden(0) {
                    overlay.withHidden(0) { assertEquals(View.GONE, panel.visibility) }
                    assertEquals(View.GONE, panel.visibility)
                }
                assertEquals(View.VISIBLE, panel.visibility)
                overlay.finish("obsolete-run", "test")
                assertTrue(panel.isAttachedToWindow)
                overlay.finish(initial.runId, "test")
                assertNull(overlay.view)
                assertFalse(panel.isAttachedToWindow)
            }
        } finally {
            withContext(Dispatchers.Main) { overlay.finish(initial.runId, "test") }
            runtime.mutableTask.value = old
            runtime.release(initial.runId)
        }
    }

    private suspend fun awaitPanelLayout(panel: View) {
        withTimeout(5_000) { while (panel.isLayoutRequested) delay(50) }
    }
}
