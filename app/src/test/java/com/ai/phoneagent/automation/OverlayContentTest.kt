package com.ai.phoneagent.automation

import android.app.Application
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import com.ai.phoneagent.R
import com.ai.phoneagent.core.designsystem.R as DesignR
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.automation.TaskStatus
import com.google.android.material.button.MaterialButtonGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class OverlayContentTest {
    private val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), DesignR.style.Theme_PhoneAgent)
    private val view = LayoutInflater.from(context).inflate(R.layout.automation_overlay, FrameLayout(context), false)
    private val accept = view.findViewById<View>(R.id.automation_panel_positive)
    private val reject = view.findViewById<View>(R.id.automation_panel_negative)
    private val question = TaskSnapshot("task", "目标", 1, TaskStatus.WAITING_INPUT, sequence = 1, promptId = 9, maxSteps = 25)
    private val events = mutableListOf<Pair<Long, ControlEvent>>()
    private var accepted = true
    private var collapsed = 0
    private val content = OverlayContent(view, null, { _, sequence, event ->
        events += sequence to event
        accepted
    }) { collapsed++ }

    @Test fun sameQuestionPreservesTextAndCannotBeAnsweredTwice() {
        assertTrue(accept.parent is MaterialButtonGroup)
        assertTrue(accept.filterTouchesWhenObscured && reject.filterTouchesWhenObscured)
        assertTrue(content.bind(question))
        assertEquals(context.getString(R.string.automation_overlay_progress, 0, 25),
            view.findViewById<android.widget.TextView>(R.id.automation_panel_title).text.toString())
        content.answer.setText("07:30")
        content.answer.setSelection(2)
        assertTrue(content.bind(question.copy(sequence = 2, message = "时间")))
        assertEquals("07:30", content.answer.text.toString())
        assertEquals(2, content.answer.selectionStart)
        accept.performClick()
        assertTrue(content.pending)
        assertTrue(content.answer.text.isEmpty())
        content.bind(question.copy(sequence = 3))
        reject.performClick()
        accept.performClick()
        assertEquals(listOf(2L to ControlEvent("accept", "07:30", 9)), events)
        assertEquals(1, collapsed)
    }

    @Test fun staleFramesAreIgnoredAndAnotherQuestionStartsEmpty() {
        content.bind(question)
        content.answer.setText("草稿")
        assertFalse(content.bind(question.copy(promptId = 10)))
        assertFalse(content.bind(question.copy(sequence = 2, runId = "stale")))
        assertEquals("草稿", content.answer.text.toString())
        assertTrue(content.bind(question.copy(promptId = 10, sequence = 3)))
        assertTrue(content.answer.text.isEmpty())
        assertFalse(accept.isEnabled)
        accept.performClick()
        assertTrue(events.isEmpty())
    }

    @Test fun rejectedSubmissionKeepsTheDraftAndNeverRetriesItself() {
        accepted = false
        content.bind(question)
        content.answer.setText("上午")
        accept.performClick()
        content.bind(question.copy(sequence = 2))
        assertEquals("上午", content.answer.text.toString())
        assertEquals(1, events.size)
        assertEquals(0, collapsed)
        assertFalse(content.pending)
        content.clear()
        accept.performClick()
        assertTrue(content.answer.text.isEmpty())
        assertEquals(1, events.size)
    }
}
