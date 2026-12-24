package com.ai.phoneagent.core.automation

import android.content.Context
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.ai.phoneagent.PhoneAgentAccessibilityService
import com.ai.phoneagent.VirtualDisplayController
import com.ai.phoneagent.AutomationOverlay
import com.ai.phoneagent.core.automation.alarm.AlarmPicker
import com.ai.phoneagent.core.cache.ScreenshotManager
import com.ai.phoneagent.core.config.AgentConfiguration
import com.ai.phoneagent.core.executor.ActionExecutor
import com.ai.phoneagent.data.preferences.VirtualDisplayConfigRepository
import com.ai.phoneagent.vdiso.ShizukuServiceHub
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

internal enum class ScreenMode { ACCESSIBILITY, SHIZUKU, VIRTUAL }
internal enum class DispatchResult {
    DISPATCHED, SCROLLED, STALE, UNKNOWN, REFUSED, TARGET_NOT_FOUND, INVALID_ARGUMENT, FOCUS_REQUIRED, UNSUPPORTED,
}

internal interface ScreenDriver {
    suspend fun prepare(): Boolean
    suspend fun observe(forceImage: Boolean = false): ScreenObservation
    suspend fun execute(action: DeviceAction, observation: ScreenObservation?, allowed: () -> Boolean): DispatchResult
    fun close()
}

/**
 * getBoundsInScreen, dispatchGesture and full-display screenshots share this
 * rotated pixel grid, including the status bar, cutout and navigation bar.
 * A service has no Activity window. The app's resource metrics can be shorter
 * than the display, even when the accessibility target occupies the whole screen.
 */
@Suppress("DEPRECATION")
internal fun Context.automationDisplaySize(): Pair<Int, Int> {
    val size = Point()
    getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.getRealSize(size)
    if (size.x > 0 && size.y > 0) return size.x to size.y
    return resources.displayMetrics.let { it.widthPixels.coerceAtLeast(1) to it.heightPixels.coerceAtLeast(1) }
}

// One instance belongs to one agent run. A virtual display is never replaced by the main screen.
internal class AndroidScreenDriver(
    private val context: Context,
    private val service: PhoneAgentAccessibilityService,
    private val config: AgentConfiguration,
    private val screenshots: ScreenshotManager,
    private val overlay: AutomationOverlay,
    private val runId: String,
    private val startedAt: Long,
    private val log: (String) -> Unit,
) : ScreenDriver {
    private var displayId = 0
    private var generation = 0L
    private var cached: ScreenObservation? = null
    private val mode = config.screenMode
    private val executor = ActionExecutor(context, service, config)
    private var firstDispatch = true
    private var lastFrameAt = 0L
    private var refreshPicker: AlarmPicker? = null

    private fun size(): Pair<Int, Int> = if (mode == ScreenMode.VIRTUAL) {
        VirtualDisplayController.getContentSizeBestEffort()
    } else context.automationDisplaySize()

    override suspend fun prepare(): Boolean {
        if (mode != ScreenMode.VIRTUAL) return current()
        val display = VirtualDisplayConfigRepository(context).display()
        displayId = VirtualDisplayController.prepareForTask(display) ?: return false
        generation = VirtualDisplayController.generation()
        return displayId > 0
    }

    private fun current(): Boolean = when {
        service !== PhoneAgentAccessibilityService.instance -> false
        mode == ScreenMode.VIRTUAL -> VirtualDisplayController.getDisplayId() == displayId &&
            VirtualDisplayController.generation() == generation
        else -> true
    }

    private fun revision(): Long = if (mode == ScreenMode.VIRTUAL) {
        VirtualDisplayController.latestFrameTime()
    } else service.lastWindowEventTime()

    private data class SelectedWindow(val root: AccessibilityNodeInfo?, val target: ScreenTarget)

    private fun readWindow(): SelectedWindow? {
        val window = service.targetWindow(displayId)
        val root = window?.root
        val pkg = root?.packageName?.toString()?.takeIf(String::isNotBlank)
        // Some ROMs expose a resolver as an activity. The Rust policy must
        // additionally recognise a benign handoff before disclosing any data.
        val system = window?.type == AccessibilityWindowInfo.TYPE_SYSTEM || when (pkg) {
            "android", "com.android.intentresolver", "com.google.android.intentresolver",
            "com.android.systemui", "com.miui.securitycenter", "com.miui.securitycore",
            "com.miui.systemui", "com.huawei.systemmanager", "com.oplus.safecenter",
            "com.coloros.safecenter", "com.vivo.permissionmanager", "com.iqoo.secure" -> true
            else -> false
        }
        if (system && (root == null || pkg == null)) return null
        val editor = root?.let { service.automationFocusKey(it) }
        val target = if (mode == ScreenMode.VIRTUAL) {
            val task = ShizukuServiceHub.foregroundTaskOnDisplay(displayId) ?: return null
            if (root != null && !system && pkg != task.packageName) return null
            ScreenTarget(root?.windowId ?: -1, pkg ?: task.packageName,
                editor != null, task.taskId, editor, system)
        } else {
            ScreenTarget(root?.windowId ?: return null, pkg ?: return null,
                editor != null, focusKey = editor, systemWindow = system)
        }
        return SelectedWindow(root, target)
    }

    private fun readSnapshot(
        root: AccessibilityNodeInfo?,
        width: Int,
        height: Int,
    ): ScreenSnapshot? = root?.let {
        buildScreenSnapshot(it, width, height, config.sensitiveKeywords, bindActions = true,
            refreshPicker = refreshPicker).also { snapshot -> refreshPicker = snapshot.alarmPicker }
    }

    override suspend fun observe(forceImage: Boolean): ScreenObservation = observeTarget(forceImage, null)

    internal suspend fun observeTarget(forceImage: Boolean, expected: ScreenTarget?): ScreenObservation {
        cached = null // Each observation may authorize at most one dispatch.
        // Rate-limited by AccessibilityService. Wait before reading the window so a
        // target transition during this interval is checked before capture.
        if (forceImage && mode != ScreenMode.VIRTUAL && lastFrameAt != 0L) {
            delay((350L - (SystemClock.elapsedRealtime() - lastFrameAt)).coerceAtLeast(0L))
        }
        val startedAt = SystemClock.elapsedRealtime()
        val (width, height) = size()
        val revision = revision()
        fun unavailable(): ScreenObservation {
            cached = null
            return ScreenObservation(revision, null, null, width, height, null)
        }
        if (!current()) return unavailable()
        val (root, target) = readWindow() ?: return unavailable()
        if (expected != null && target != expected) return unavailable()
        val snapshot = readSnapshot(root, width, height)
        // The reducer first checks the target and text, then requests an image separately.
        val screenshot = if (forceImage && !target.systemWindow && snapshot?.protectedContent != true && target.packageName != context.packageName) {
            lastFrameAt = SystemClock.elapsedRealtime()
            screenshots.capture(service, config, target.window, width, height)
        } else null
        val (latestRoot, latestTarget) = readWindow() ?: return unavailable()
        if (!current() || target != latestTarget || size() != (width to height)) return unavailable()
        // Hiding the overlay and ticking clocks also produce window events. If a frame
        // was captured, check the actual content again before releasing it to the model.
        val latest = if (screenshot != null) readSnapshot(latestRoot, width, height) else snapshot
        // A rotating offer can change during capture. Drop the mismatched
        // pixels, but keep the fresh tree for policy and read-only tools.
        val verifiedImage = screenshot?.takeIf {
            snapshot?.actionIdentity == latest?.actionIdentity && latest?.protectedContent != true
        }
        return ScreenObservation(revision, latest, verifiedImage, width, height, target).also {
            cached = it
            log("[耗时] 屏幕采集 ${SystemClock.elapsedRealtime() - startedAt}ms，图片编码 ${it.image?.base64Png?.length ?: 0} 字符")
        }
    }

    override suspend fun execute(
        action: DeviceAction,
        observation: ScreenObservation?,
        allowed: () -> Boolean,
    ): DispatchResult {
        val coroutine = currentCoroutineContext()
        val name = action.name
        val requiresTarget = name != "launch"
        val expected = observation?.target
        if (!current() || !allowed()) return DispatchResult.REFUSED
        if (requiresTarget && expected == null) return DispatchResult.REFUSED
        if (requiresTarget && cached !== observation) return DispatchResult.STALE
        if (requiresTarget) action.fields["id"]?.let { value ->
            val id = value.toIntOrNull() ?: return DispatchResult.INVALID_ARGUMENT
            if (observation?.snapshot?.element(id) == null) return DispatchResult.TARGET_NOT_FOUND
        }
        if (mode == ScreenMode.VIRTUAL && requiresTarget && expected?.systemWindow != true && observation?.image == null) {
            return DispatchResult.STALE
        }
        // AndroidTaskDevice already checked the decision's original pixels against this frame.
        val bound = observation
        var baseline = revision()
        var verifiedRevision: Long? = null
        fun canDispatch(): Boolean {
            coroutine.ensureActive()
            if (!allowed() || !current()) return false
            if (requiresTarget) {
                if (bound == null || cached !== bound || expected == null) return false
                val event = revision()
                val (root, target) = readWindow() ?: return false
                if (target != expected) return false
                val (width, height) = size()
                if (bound.width != width || bound.height != height) return false
                // Revalidate on first use even without an event. On subsequent guard calls,
                // an event only requires a fresh check, not automatic rejection.
                if (verifiedRevision != event) {
                    val fresh = readSnapshot(root, width, height)
                    if (fresh?.protectedContent == true || !bound.matchesTree(fresh, action)) return false
                    if (!current() || !allowed()) return false
                    verifiedRevision = event
                }
            }
            baseline = revision()
            return true
        }
        if (!canDispatch()) return DispatchResult.STALE
        val startedAt = SystemClock.elapsedRealtime()
        val plan = if (name == "adjust_time") {
            bound?.snapshot?.alarmPicker?.input(action.fields["part"], action.fields["direction"])?.drag
        } else action.swipe
        var receipt: ScrollReceipt? = null
        suspend fun send(): DispatchResult = executor.execute(action, bound, displayId) guard@{
            if (!canDispatch()) return@guard false
            // Each subsequent guard replaces any evidence from before the final
            // target check. A later event from another window cannot erase a match.
            if (expected != null && plan?.scroll != null) {
                val source = bound.snapshot?.scrollContainer(plan)?.source
                receipt = ScrollReceipt(expected, SystemClock.uptimeMillis(), plan.scroll, source)
                service.scrollReceipt = receipt
            }
            true
        }
        try {
            val result = when {
                mode == ScreenMode.VIRTUAL -> send()
                plan != null -> overlay.withSwipeStart(plan.startX, plan.startY) { send() }
                name in setOf("tap", "longpress", "doubletap") -> overlay.withHidden(32L) { send() }
                else -> send()
            }
            if (result != DispatchResult.DISPATCHED) return result
            if (firstDispatch) {
                firstDispatch = false
                log("[耗时] 任务 $runId 首次输入派发 ${SystemClock.elapsedRealtime() - startedAt}ms")
            }
            val settled = awaitScreenChange(baseline, config.getAwaitWindowTimeoutMs(name),
                if (mode == ScreenMode.VIRTUAL) 0 else 90, ::revision, { current() && allowed() })
            log("[耗时] 动作与稳定等待 ${SystemClock.elapsedRealtime() - startedAt}ms，界面变化=$settled")
            return if (receipt?.confirmed == true) DispatchResult.SCROLLED else result
        } finally {
            if (receipt != null && service.scrollReceipt === receipt) service.scrollReceipt = null
            cached = null // No observation can be used for two input attempts, even on a transport exception.
        }
    }

    override fun close() {
        if (mode == ScreenMode.VIRTUAL && displayId > 0) {
            VirtualDisplayController.cleanupSession(displayId, generation)
        }
    }
}
