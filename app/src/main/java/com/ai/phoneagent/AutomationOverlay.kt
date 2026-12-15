package com.ai.phoneagent

import android.content.Context
import android.graphics.PixelFormat
import android.provider.Settings
import android.text.InputType
import android.text.method.ScrollingMovementMethod
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.annotation.MainThread
import androidx.core.view.doOnAttach
import androidx.core.view.doOnDetach
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.ai.phoneagent.automation.ControlEvent
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.core.automation.alarm.AlarmPrompt
import com.ai.phoneagent.core.automation.alarm.AlarmRequest
import com.ai.phoneagent.core.automation.alarm.AlarmReview
import com.ai.phoneagent.core.automation.alarm.initialText
import com.ai.phoneagent.core.automation.alarm.parseAlarmInput
import com.ai.phoneagent.core.automation.alarm.title
import com.ai.phoneagent.core.designsystem.R as DesignR
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * A window belongs to one run, never to the Activity or the Flutter engine.
 * Both clients submit the immutable frame they displayed to the same arbiter.
 */
class AutomationOverlay(private val notification: AutomationLiveNotification) {
    @Volatile private var panel: Panel? = null
    private var owner: String? = null
    private var maxSteps = 1
    internal val view: View? get() = panel?.root

    @MainThread
    internal fun attach(
        service: PhoneAgentAccessibilityService,
        initial: TaskSnapshot,
        maxSteps: Int,
        send: (String, Long, ControlEvent) -> Boolean,
    ) {
        openPanel(service, initial, maxSteps, null, send)
        runCatching { notification.show(allowStandard = panel == null) }
        panel?.let { watchRemoval(it) { runCatching { notification.show(allowStandard = true) } } }
    }

    /** This shortcut needs no service. Fall back to the host dialog without asking for a permission. */
    @MainThread
    internal fun showAlarm(
        context: Context,
        initial: TaskSnapshot,
        prompt: AlarmPrompt,
        fallback: () -> Unit,
    ) {
        openPanel(PhoneAgentAccessibilityService.instance ?: context, initial, 1, prompt.request) { id, seq, event ->
            if (id != owner || seq != initial.sequence || event.token != initial.promptId) false
            else when (event.type) {
                "accept" -> parseAlarmInput(event.text)?.let(prompt::answer) == true
                "reject" -> prompt.dismiss()
                else -> false
            }
        }
        watchRemoval(panel ?: return fallback(), fallback)
    }

    private fun watchRemoval(window: Panel, fallback: () -> Unit) {
        // addView returns before the first traversal. doOnDetach alone fires immediately in that gap.
        window.root.doOnAttach { root ->
            root.doOnDetach {
                if (window === panel) {
                    panel = null
                    window.close(removeWindow = false)
                    fallback()
                }
            }
        }
    }

    private fun openPanel(
        host: Context,
        initial: TaskSnapshot,
        maxSteps: Int,
        alarm: AlarmRequest?,
        send: (String, Long, ControlEvent) -> Boolean,
    ) {
        closePanel()
        owner = initial.runId
        this.maxSteps = maxSteps
        fun open(context: Context, type: Int): Panel? {
            var window: Panel? = null
            return try {
                window = Panel(context, type, alarm, send)
                window.show(initial, maxSteps)
                window
            } catch (error: RuntimeException) {
                // A failed add can occur after the texture listener has been registered.
                window?.close()
                Log.w("AutomationOverlay", "Cannot attach window $type: ${error.javaClass.simpleName}")
                null
            }
        }
        panel = (host as? PhoneAgentAccessibilityService)?.let { open(it, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) }
            ?: if (Settings.canDrawOverlays(host)) {
                open(host.applicationContext, LayoutParams.TYPE_APPLICATION_OVERLAY)
            } else null
    }

    @MainThread
    internal fun render(frame: TaskSnapshot, hint: String) {
        if (frame.runId != owner || frame.status.isTerminal) return
        try {
            panel?.bind(frame, maxSteps)
        } catch (error: RuntimeException) {
            // Keep a pending decision available on the task page if a window token is revoked.
            Log.w("AutomationOverlay", "Window unavailable: ${error.javaClass.simpleName}")
            closePanel()
            runCatching { notification.show(allowStandard = true) }
        }
        // A lock-screen notification never receives the question or the response.
        runCatching { notification.update(hint) }
    }

    @MainThread
    internal fun finish(id: String, title: String) {
        if (id != owner) return
        closePanel()
        owner = null
        if (title.isNotEmpty()) runCatching { notification.complete(title) }
    }

    private fun closePanel() {
        val closing = panel
        panel = null
        closing?.close()
    }

    /** Android assigns the touch stream at DOWN. A swipe starting outside the
     * panel needs no visibility change, even if it later crosses the panel. */
    internal suspend fun <T> withSwipeStart(x: Int, y: Int, block: suspend () -> T): T {
        val overlap = withContext(Dispatchers.Main.immediate) {
            val view = panel?.root ?: return@withContext false
            val location = IntArray(2)
            view.getLocationOnScreen(location)
            view.isShown && x in location[0] until location[0] + view.width &&
                y in location[1] until location[1] + view.height
        }
        return if (overlap) withHidden(32L, block) else block()
    }

    /** Nested gestures and screenshots share a hide lease. Never restore a subsequent run's window. */
    internal suspend fun <T> withHidden(settleMs: Long, block: suspend () -> T): T {
        var hidden: Panel? = null
        try {
            withContext(Dispatchers.Main.immediate) {
                hidden = panel?.also { it.hide() }
            }
            if (hidden != null && settleMs > 0) delay(settleMs)
            return block()
        } finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                hidden?.takeIf { it === panel }?.restore()
            }
        }
    }

    private class Panel(
        context: Context,
        type: Int,
        private val alarm: AlarmRequest?,
        private val send: (String, Long, ControlEvent) -> Boolean,
    ) {
        private val theme = ContextThemeWrapper(context, R.style.Theme_PhoneAgent)
        private val windows = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        private val margin = theme.resources.getDimensionPixelSize(DesignR.dimen.m3t_spacing_md)
        private val width = theme.resources.getDimensionPixelSize(R.dimen.m3t_automation_panel_width)
        private val flags = LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_SECURE or
            LayoutParams.FLAG_HARDWARE_ACCELERATED
        private val params = LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, type,
            flags or LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = margin
            y = theme.resources.getDimensionPixelSize(DesignR.dimen.m3t_toolbar_height)
            softInputMode = LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        val root: View = LayoutInflater.from(theme).inflate(R.layout.automation_overlay, FrameLayout(theme), false)
        private val header = root.findViewById<View>(R.id.automation_panel_header)
        private val title = root.findViewById<TextView>(R.id.automation_panel_title)
        private val status = root.findViewById<TextView>(R.id.automation_panel_status)
        private val chevron = root.findViewById<View>(R.id.automation_panel_chevron)
        private val body = root.findViewById<View>(R.id.automation_panel_body)
        private val message = root.findViewById<TextView>(R.id.automation_panel_message)
        private val answer = root.findViewById<EditText>(R.id.automation_panel_answer)
        private val positive = root.findViewById<TextView>(R.id.automation_panel_positive)
        private val negative = root.findViewById<TextView>(R.id.automation_panel_negative)
        private var frame: TaskSnapshot? = null
        private var isolated: VirtualScreenPanel? = null
        private var review: AlarmReview? = null
        private var pending = false
        private var hidden = 0

        fun show(initial: TaskSnapshot, maxSteps: Int) {
            message.movementMethod = ScrollingMovementMethod.getInstance()
            if (alarm != null) {
                answer.inputType = InputType.TYPE_CLASS_NUMBER
                answer.setSingleLine(true)
                answer.setHint(R.string.alarm_time_label)
            }
            answer.doAfterTextChanged { updateReview() }
            header.setOnClickListener { expand(!body.isVisible) }
            enableDrag()
            bind(initial, maxSteps)
            windows.addView(root, params)
        }

        fun bind(next: TaskSnapshot, maxSteps: Int) {
            val previous = frame
            if (previous != null && next.sequence <= previous.sequence) return
            frame = next
            if (next.isolated && isolated == null) isolated = VirtualScreenPanel(root)
            pending = false
            val asking = next.promptId != 0L
            val input = next.status == TaskStatus.WAITING_INPUT
            val paused = next.status == TaskStatus.PAUSED
            title.text = if (alarm != null) theme.getString(alarm.title)
                else theme.getString(R.string.automation_overlay_progress, next.steps, maxSteps)
            updateStatus()
            message.text = next.message.ifBlank { next.log.substringAfterLast('\n') }
            message.scrollTo(0, 0)
            answer.setText(alarm?.initialText.orEmpty())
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
                if (alarm != null && review?.confirmedTime() == null) {
                    updateReview()
                    return@setOnClickListener
                }
                submit(next, action, if (input) answer.text.toString().trim() else "")
            }
            updateButtons()
            if (asking || previous?.status != next.status) expand(asking || paused)
            else if (body.isVisible) isolated?.update(true, next.status, params.width)
        }

        private fun updateStatus() {
            status.setText(when {
                pending -> R.string.automation_overlay_sent
                review?.valid == true -> R.string.automation_waiting_confirm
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
                val current = AlarmReview(alarm, answer.text.toString())
                review = current
                message.text = current.description(theme)
                updateStatus()
            }
            updateButtons()
        }

        private fun updateButtons() {
            positive.isEnabled = !pending && when {
                alarm != null -> review?.valid == true
                frame?.status == TaskStatus.WAITING_INPUT -> answer.text.isNotBlank()
                else -> true
            }
            positive.alpha = if (positive.isEnabled) 1f else 0.45f
            negative.isEnabled = !pending
        }

        private fun submit(displayed: TaskSnapshot, type: String, text: String = "") {
            if (pending || frame !== displayed) return
            if (!send(displayed.runId, displayed.sequence, ControlEvent(type, text, displayed.promptId))) return
            if (frame !== displayed) return
            pending = true
            answer.text.clear()
            updateButtons()
            updateStatus()
            expand(false)
        }

        private fun expand(open: Boolean) {
            val editing = open && answer.isVisible && !pending
            if (!editing) dismissKeyboard()
            params.flags = if (editing) flags else flags or LayoutParams.FLAG_NOT_FOCUSABLE
            body.isVisible = open
            chevron.rotation = if (open) -90f else 90f
            header.stateDescription = theme.getString(
                if (open) R.string.automation_scene_collapse else R.string.automation_scene_expand,
            )
            params.width = if (open) minOf(width, theme.resources.displayMetrics.widthPixels - 2 * margin)
                else LayoutParams.WRAP_CONTENT
            isolated?.update(open && !pending, frame?.status, params.width)
            position(params.x, params.y)
        }

        private fun dismissKeyboard() {
            if (answer.hasFocus()) {
                theme.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(answer.windowToken, 0)
                answer.clearFocus()
            }
        }

        private fun enableDrag() {
            val slop = ViewConfiguration.get(theme).scaledTouchSlop
            var startX = 0f
            var startY = 0f
            var originX = 0
            var originY = 0
            var dragging = false
            header.setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = event.rawX
                        startY = event.rawY
                        originX = params.x
                        originY = params.y
                        dragging = false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - startX).roundToInt()
                        val dy = (event.rawY - startY).roundToInt()
                        if (abs(dx) > slop || abs(dy) > slop) dragging = true
                        if (dragging) position(originX + dx, originY + dy)
                    }
                    MotionEvent.ACTION_UP -> if (!dragging) view.performClick()
                }
                true
            }
        }

        private fun position(x: Int, y: Int) {
            val metrics = theme.resources.displayMetrics
            val panelWidth = params.width.takeIf { it > 0 } ?: root.width
            params.x = x.coerceIn(0, (metrics.widthPixels - panelWidth).coerceAtLeast(0))
            params.y = y.coerceIn(0, (metrics.heightPixels - root.height).coerceAtLeast(0))
            if (root.isAttachedToWindow) runCatching { windows.updateViewLayout(root, params) }
        }

        fun hide() {
            if (hidden++ == 0) root.visibility = View.GONE
        }

        fun restore() {
            if (--hidden == 0) root.visibility = View.VISIBLE
        }

        fun close(removeWindow: Boolean = true) {
            frame = null
            runCatching { dismissKeyboard() }
            answer.text.clear()
            runCatching { isolated?.close() }
            if (removeWindow) runCatching { windows.removeViewImmediate(root) }
        }
    }
}
