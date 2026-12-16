package com.ai.phoneagent

import android.content.Context
import android.graphics.PixelFormat
import android.provider.Settings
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
import android.widget.FrameLayout
import androidx.annotation.MainThread
import androidx.core.view.doOnAttach
import androidx.core.view.doOnDetach
import androidx.core.view.isVisible
import com.ai.phoneagent.automation.ControlEvent
import com.ai.phoneagent.automation.OverlayContent
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.core.automation.alarm.AlarmPrompt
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
        openPanel(PhoneAgentAccessibilityService.instance ?: context, initial, 1, prompt) { id, seq, event ->
            if (id != owner || seq != initial.sequence || event.token != initial.promptId) false
            else when (event.type) {
                "accept" -> prompt.confirm(prompt.review, event.text)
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
        alarm: AlarmPrompt?,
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
        alarm: AlarmPrompt?,
        send: (String, Long, ControlEvent) -> Boolean,
    ) {
        private val theme = ContextThemeWrapper(context, DesignR.style.Theme_PhoneAgent)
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
        private val chevron = root.findViewById<View>(R.id.automation_panel_chevron)
        private val body = root.findViewById<View>(R.id.automation_panel_body)
        private val content = OverlayContent(root, alarm, send) { expand(false) }
        private val answer get() = content.answer
        private var isolated: VirtualScreenPanel? = null
        private var hidden = 0

        fun show(initial: TaskSnapshot, maxSteps: Int) {
            header.setOnClickListener { expand(!body.isVisible) }
            enableDrag()
            bind(initial, maxSteps)
            windows.addView(root, params)
        }

        fun bind(next: TaskSnapshot, maxSteps: Int) {
            val previous = content.frame
            if (!content.bind(next, maxSteps)) return
            if (next.isolated && isolated == null) isolated = VirtualScreenPanel(root)
            if (previous?.status != next.status || previous.promptId != next.promptId) {
                expand(next.promptId != 0L || next.status == TaskStatus.PAUSED)
            } else if (body.isVisible) {
                isolated?.update(true, next.status, params.width)
            }
        }

        private fun expand(open: Boolean) {
            val editing = open && answer.isVisible && !content.pending
            if (!editing) dismissKeyboard()
            params.flags = if (editing) flags else flags or LayoutParams.FLAG_NOT_FOCUSABLE
            body.isVisible = open
            chevron.rotation = if (open) -90f else 90f
            header.stateDescription = theme.getString(
                if (open) R.string.automation_scene_collapse else R.string.automation_scene_expand,
            )
            params.width = if (open) minOf(width, theme.resources.displayMetrics.widthPixels - 2 * margin)
                else LayoutParams.WRAP_CONTENT
            isolated?.update(open && !content.pending, content.frame?.status, params.width)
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
            runCatching { dismissKeyboard() }
            content.clear()
            runCatching { isolated?.close() }
            if (removeWindow) runCatching { windows.removeViewImmediate(root) }
        }
    }
}
