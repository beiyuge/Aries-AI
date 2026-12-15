package com.ai.phoneagent.core.automation

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal enum class ScrollDirection {
    @SerialName("down") DOWN,
    @SerialName("up") UP,
}

/** A trusted Rust dispatch payload in display pixels, never decoded from the model reply. */
@Serializable
internal data class SwipePlan(
    val startX: Int, val startY: Int, val endX: Int, val endY: Int,
    val durationMs: Long, val scroll: ScrollDirection? = null,
) {
    fun fits(width: Int, height: Int) =
        startX in 0 until width && endX in 0 until width &&
            startY in 0 until height && endY in 0 until height && durationMs in 1..5000
}

/** A path and a capability snapshot, never a retained AccessibilityNodeInfo. */
data class ScrollRegion(
    val path: List<Int>,
    val bounds: Rect,
    val className: String,
    val viewId: String?,
    val down: Int?,
    val up: Int?,
) {
    internal fun operation(direction: ScrollDirection) = if (direction == ScrollDirection.DOWN) down else up

    internal companion object {
        private val nonBrowsing = listOf(
            "SeekBar", "Slider", "NumberPicker", "DatePicker", "TimePicker", "Spinner",
            "Wheel", "HorizontalScroll", "RatingBar",
        )

        fun read(node: AccessibilityNodeInfo, bounds: Rect, path: List<Int>): ScrollRegion? {
            if (!node.isScrollable || !node.isEnabled || !node.isVisibleToUser || bounds.isEmpty ||
                node.isEditable || node.isPassword || node.rangeInfo != null) return null
            val name = node.className?.toString().orEmpty()
            if (nonBrowsing.any { name.contains(it, ignoreCase = true) }) return null
            val actions = node.actionList.map { it.id }
            val down = AccessibilityAction.ACTION_SCROLL_DOWN.id.takeIf { it in actions }
            val up = AccessibilityAction.ACTION_SCROLL_UP.id.takeIf { it in actions }
            val horizontal = AccessibilityAction.ACTION_SCROLL_LEFT.id in actions ||
                AccessibilityAction.ACTION_SCROLL_RIGHT.id in actions
            if (horizontal && down == null && up == null) return null
            fun fallback(id: Int) = id.takeIf { !horizontal && it in actions }
            val forward = down ?: fallback(AccessibilityAction.ACTION_SCROLL_FORWARD.id)
            val backward = up ?: fallback(AccessibilityAction.ACTION_SCROLL_BACKWARD.id)
            if (forward == null && backward == null) return null
            return ScrollRegion(path.toList(), Rect(bounds), name, node.viewIdResourceName, forward, backward)
        }
    }
}

internal fun ScreenSnapshot.scrollRegion(plan: SwipePlan): ScrollRegion? {
    val direction = plan.scroll ?: return null
    return scrollRegions.asSequence()
        .filter { it.bounds.contains(plan.startX, plan.startY) }
        .maxByOrNull { it.path.size }
        ?.takeIf { it.operation(direction) != null }
}

/** Re-resolve the exact container. A missing or replaced node cannot authorize a coordinate retry. */
internal fun ScrollRegion.perform(
    root: AccessibilityNodeInfo?,
    target: ScreenTarget,
    direction: ScrollDirection,
    guard: () -> Boolean,
): DispatchResult {
    val operation = operation(direction) ?: return DispatchResult.UNSUPPORTED
    var node = root ?: return DispatchResult.STALE
    if (node.windowId != target.window || node.packageName?.toString() != target.packageName) {
        return DispatchResult.STALE
    }
    for (index in path) node = node.getChild(index) ?: return DispatchResult.STALE
    if (node.windowId != target.window || node.packageName?.toString() != target.packageName ||
        ScrollRegion.read(node, Rect().also(node::getBoundsInScreen), path) != this || !guard()) {
        return DispatchResult.STALE
    }
    return if (node.performAction(operation)) DispatchResult.DISPATCHED else DispatchResult.UNKNOWN
}

internal data class ScrollEvent(
    val window: Int, val packageName: String, val time: Long, val deltaY: Int,
) {
    fun confirms(target: ScreenTarget, after: Long, direction: ScrollDirection): Boolean =
        window == target.window && packageName == target.packageName && time > after &&
            if (direction == ScrollDirection.DOWN) deltaY > 0 else deltaY < 0
}

/** Held only between a scroll's final input guard and the end of its observation window. */
internal class ScrollReceipt(
    private val target: ScreenTarget,
    private val inputAt: Long,
    private val direction: ScrollDirection,
) {
    @Volatile var confirmed = false
        private set

    fun record(event: ScrollEvent) {
        if (event.confirms(target, inputAt, direction)) confirmed = true
    }
}
