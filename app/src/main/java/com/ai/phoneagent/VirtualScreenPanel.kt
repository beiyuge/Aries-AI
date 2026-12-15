package com.ai.phoneagent

import android.graphics.SurfaceTexture
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.core.designsystem.R as DesignR
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Optional content inside the task card. No separate window, task owner or stop action. */
internal class VirtualScreenPanel(root: View) : TextureView.SurfaceTextureListener {
    private val panel = root.findViewById<View>(R.id.automation_isolated_panel)
    private val controls = root.findViewById<View>(R.id.automation_isolated_controls)
    private val screen = root.findViewById<TextureView>(R.id.automation_isolated_screen)
    private val gestures = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val slop = ViewConfiguration.get(root.context).scaledTouchSlop
    private var display = -1
    private var generation = -1L
    private var bound = false
    @Volatile private var manual = false
    @Volatile private var epoch = 0L

    init {
        screen.surfaceTextureListener = this
        panel.findViewById<View>(R.id.automation_isolated_back).setOnClickListener {
            inject { VirtualDisplayController.injectBackBestEffort(it) }
        }
        panel.findViewById<View>(R.id.automation_isolated_home).setOnClickListener {
            inject { VirtualDisplayController.injectHomeBestEffort(it) }
        }
        bindGestures(screen)
    }

    private fun bindGestures(target: View) {
        var startX = 0f
        var startY = 0f
        var downEpoch = -1L
        target.setOnTouchListener { view, event ->
            if (!manual || !bound || view.width <= 0 || view.height <= 0) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.x
                    startY = event.y
                    downEpoch = epoch
                }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> downEpoch = -1L
                MotionEvent.ACTION_UP -> if (downEpoch == epoch) {
                    val (width, height) = VirtualDisplayController.getContentSizeBestEffort()
                    fun x(value: Float) = (value * width / view.width).toInt().coerceIn(0, width - 1)
                    fun y(value: Float) = (value * height / view.height).toInt().coerceIn(0, height - 1)
                    val fromX = x(startX)
                    val fromY = y(startY)
                    val toX = x(event.x)
                    val toY = y(event.y)
                    val duration = (event.eventTime - event.downTime).coerceIn(1L, 5000L)
                    val moved = hypot(event.x - startX, event.y - startY) > slop
                    if (!moved && duration < ViewConfiguration.getLongPressTimeout()) {
                        view.performClick()
                        inject { VirtualDisplayController.injectTapBestEffort(it, toX, toY) }
                    } else {
                        inject { VirtualDisplayController.injectSwipeBestEffort(it, fromX, fromY, toX, toY, duration) }
                    }
                    downEpoch = -1L
                }
            }
            true
        }
    }

    /** Only the user can interact while the reducer is suspended for manual work. */
    fun update(open: Boolean, status: TaskStatus?, panelWidth: Int) {
        val id = VirtualDisplayController.getDisplayId()
        val visible = open && status != TaskStatus.WAITING_INPUT && id != null && id > 0
        manual = visible && (status == TaskStatus.PAUSED || status == TaskStatus.TAKE_OVER || status == TaskStatus.VERIFY)
        if (!manual) epoch++
        controls.isVisible = manual
        panel.isVisible = visible
        if (!visible) {
            unbind()
            return
        }
        if (display < 0) {
            display = checkNotNull(id)
            generation = VirtualDisplayController.generation()
        }
        val (width, height) = VirtualDisplayController.getContentSizeBestEffort()
        val padding = panel.resources.getDimensionPixelSize(DesignR.dimen.m3t_spacing_md)
        val availableWidth = (panelWidth - 2 * padding).coerceAtLeast(1)
        val availableHeight = panel.resources.displayMetrics.heightPixels * if (manual) 0.42f else 0.3f
        val scale = minOf(availableWidth.toFloat() / width, availableHeight / height)
        screen.updateLayoutParams {
            this.width = (width * scale).roundToInt().coerceAtLeast(1)
            this.height = (height * scale).roundToInt().coerceAtLeast(1)
        }
        if (screen.isAvailable) screen.surfaceTexture?.let(::bind)
    }

    private fun inject(action: (Int) -> Unit) {
        val token = epoch
        if (!manual || !bound) return
        gestures.launch {
            if (manual && epoch == token && display > 0 && display == VirtualDisplayController.getDisplayId() &&
                generation == VirtualDisplayController.generation()
            ) action(display)
        }
    }

    private fun bind(texture: SurfaceTexture) {
        if (!panel.isShown || bound || display <= 0) return
        val (width, height) = VirtualDisplayController.getContentSizeBestEffort()
        texture.setDefaultBufferSize(width, height)
        val surface = Surface(texture)
        // The GL dispatcher owns successful bindings and releases them on replacement.
        bound = VirtualDisplayController.bindPreview(display, generation, surface)
        if (!bound) surface.release()
    }

    private fun unbind() {
        if (bound) VirtualDisplayController.bindPreview(display, generation, null)
        bound = false
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) = bind(texture)
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        unbind()
        return true
    }
    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    fun close() {
        manual = false
        epoch++
        gestures.cancel()
        unbind()
        screen.surfaceTextureListener = null
    }
}
