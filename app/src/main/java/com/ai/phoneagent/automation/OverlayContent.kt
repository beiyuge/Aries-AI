package com.ai.phoneagent.automation

import android.text.InputType
import android.text.method.ScrollingMovementMethod
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.ai.phoneagent.R
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.core.automation.alarm.AlarmPrompt
import com.ai.phoneagent.core.automation.alarm.initialText
import com.ai.phoneagent.core.automation.alarm.title
import com.ai.phoneagent.core.designsystem.R as DesignR

/** The prompt owns its text and submission receipt. Window placement and lifetime stay with the host. */
internal class OverlayContent(
    root: View,
    private val alarm: AlarmPrompt?,
    private val send: (String, Long, ControlEvent) -> Boolean,
    private val onSubmitted: () -> Unit,
) {
    private val theme = root.context
    private val title = root.findViewById<TextView>(R.id.automation_panel_title)
    private val status = root.findViewById<TextView>(R.id.automation_panel_status)
    private val message = root.findViewById<TextView>(R.id.automation_panel_message)
    val answer = root.findViewById<EditText>(R.id.automation_panel_answer)
    private val positive = root.findViewById<TextView>(R.id.automation_panel_positive)
    private val negative = root.findViewById<TextView>(R.id.automation_panel_negative)
    var frame: TaskSnapshot? = null
        private set
    var pending = false
        private set

    init {
        message.movementMethod = ScrollingMovementMethod.getInstance()
        if (alarm != null) {
            answer.inputType = InputType.TYPE_CLASS_NUMBER
            answer.setSingleLine(true)
            answer.gravity = Gravity.CENTER
            answer.setTextAppearance(DesignR.style.TextAppearance_M3t_Title_Large)
            answer.setHint(R.string.alarm_time_label)
        }
        answer.doAfterTextChanged { updateReview() }
    }

    fun bind(next: TaskSnapshot): Boolean {
        val previous = frame
        if (previous != null && (previous.runId != next.runId || next.sequence <= previous.sequence)) return false
        frame = next
        val samePrompt = previous != null && next.promptId != 0L &&
            previous.promptId == next.promptId && previous.status == next.status
        // A log update must neither discard an in-progress reply nor re-arm an accepted one.
        if (!samePrompt) pending = false
        val asking = next.promptId != 0L
        val input = next.status == TaskStatus.WAITING_INPUT
        val paused = next.status == TaskStatus.PAUSED
        title.text = when {
            alarm != null -> theme.getString(alarm.request.title)
            next.maxSteps != null -> theme.getString(R.string.automation_overlay_progress, next.steps, next.maxSteps)
            else -> theme.getString(R.string.app_name)
        }
        updateStatus()
        val detail = alarm?.review?.description(theme) ?: next.message.ifBlank { next.log.substringAfterLast('\n') }
        if (message.text.toString() != detail) {
            message.text = detail
            message.scrollTo(0, 0)
        }
        if (!samePrompt) {
            answer.setText(if (input) alarm?.request?.initialText.orEmpty() else "")
            answer.setSelection(answer.length())
        }
        answer.isVisible = input
        positive.setText(when (next.status) {
            TaskStatus.WAITING_CONFIRM -> R.string.automation_overlay_allow
            TaskStatus.WAITING_INPUT -> if (alarm != null) R.string.alarm_submit else R.string.automation_overlay_submit
            TaskStatus.TAKE_OVER -> R.string.automation_overlay_continue
            TaskStatus.VERIFY -> R.string.automation_overlay_verified
            TaskStatus.PAUSED -> R.string.automation_resume
            else -> R.string.automation_pause
        })
        negative.setText(when {
            alarm != null -> R.string.action_cancel
            asking -> R.string.automation_overlay_reject
            else -> R.string.automation_stop
        })
        negative.setOnClickListener { submit(next, if (asking) "reject" else "cancel") }
        positive.setOnClickListener {
            val action = when {
                asking -> "accept"
                paused -> "resume"
                else -> "pause"
            }
            submit(next, action, if (input) answer.text.toString().trim() else "")
        }
        updateButtons()
        return true
    }

    private fun updateStatus() {
        status.setText(when {
            pending -> R.string.automation_overlay_sent
            alarm?.review?.valid == true -> R.string.automation_waiting_confirm
            else -> when (frame?.status) {
                TaskStatus.WAITING_CONFIRM -> R.string.automation_waiting_confirm
                TaskStatus.WAITING_INPUT -> R.string.automation_waiting_input
                TaskStatus.TAKE_OVER -> R.string.automation_overlay_takeover
                TaskStatus.VERIFY -> R.string.automation_overlay_verify
                TaskStatus.PAUSED -> R.string.ui_v2_paused
                else -> if (frame?.isolated == true) R.string.automation_isolated_running else R.string.automation_scene_running
            }
        })
        status.setTextColor(theme.getColor(
            if (frame?.promptId != 0L && !pending) DesignR.color.m3t_warning else DesignR.color.m3t_on_surface_variant,
        ))
    }

    private fun updateReview() {
        if (alarm != null && !pending && frame != null) {
            alarm.edit(answer.text.toString())
            message.text = alarm.review.description(theme)
            updateStatus()
        }
        updateButtons()
    }

    private fun updateButtons() {
        positive.isEnabled = !pending && when {
            alarm != null -> alarm.review.valid
            frame?.status == TaskStatus.WAITING_INPUT -> answer.text.isNotBlank()
            else -> true
        }
        positive.alpha = if (positive.isEnabled) 1f else 0.45f
        negative.isEnabled = !pending
        negative.alpha = if (pending) 0.45f else 1f
    }

    private fun submit(displayed: TaskSnapshot, type: String, text: String = "") {
        if (pending || frame !== displayed || type == "accept" && !positive.isEnabled) return
        if (!send(displayed.runId, displayed.sequence, ControlEvent(type, text, displayed.promptId))) {
            if (alarm != null) updateReview()
            return
        }
        if (frame !== displayed) return
        pending = true
        answer.text.clear()
        updateButtons()
        updateStatus()
        onSubmitted()
    }

    fun clear() {
        frame = null
        answer.text.clear()
    }
}
