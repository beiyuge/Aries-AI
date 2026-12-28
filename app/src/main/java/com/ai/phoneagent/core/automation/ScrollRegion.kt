package com.ai.phoneagent.core.automation

import android.graphics.Rect
import android.os.Bundle
import java.security.MessageDigest
import java.util.Base64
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

/** One-based, like the model protocol. Zero in observed items means unknown. */
@Serializable
internal data class ListPlan(
    val id: Int, val key: String, val direction: ScrollDirection? = null,
    val position: Int? = null, val column: Int? = null,
) {
    fun valid() = id > 0 && key.isNotBlank() && when {
        direction != null -> position == null && column == null
        else -> position != null && position > 0 && (column == null || column > 0)
    }
}

@Serializable
internal data class VisibleListItem(val row: Int, val column: Int, val label: String, val top: Int)

@Serializable
internal data class ListInfo(
    val key: String, val bounds: List<Int>, val rows: Int, val columns: Int,
    val canPosition: Boolean, val up: Boolean, val down: Boolean, val visible: List<VisibleListItem>,
)

/** A path and a capability snapshot, never a retained AccessibilityNodeInfo. */
data class ScrollRegion(
    val path: List<Int>,
    val bounds: Rect,
    val className: String,
    val viewId: String?,
    val down: Int?,
    val up: Int?,
    val canPosition: Boolean = false,
    val rows: Int = 0,
    val columns: Int = 0,
    val window: Int = -1,
    val source: Int = 0,
) {
    // Item labels and scroll limits change as we move. Never derive identity from them.
    internal val visible = mutableListOf<VisibleListItem>()
    internal val key by lazy {
        val identity = "$window/$source/$path/$className/$viewId/${bounds.flattenToString()}"
        Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()))
    }

    internal fun info(width: Int, height: Int): ListInfo {
        fun scale(p: Int, size: Int) = (p.toLong() * 1000 / size.coerceAtLeast(1)).coerceIn(0, 1000).toInt()
        val box = listOf(scale(bounds.left, width), scale(bounds.top, height),
            scale(bounds.right, width), scale(bounds.bottom, height))
        return ListInfo(key, box, rows, columns, canPosition, up != null, down != null, visible)
    }

    internal fun operation(direction: ScrollDirection) = if (direction == ScrollDirection.DOWN) down else up

    internal companion object {
        private val nonBrowsing = listOf(
            "SeekBar", "Slider", "NumberPicker", "DatePicker", "TimePicker", "Spinner",
            "Wheel", "HorizontalScroll", "RatingBar",
        )

        fun read(node: AccessibilityNodeInfo, bounds: Rect, path: List<Int>): ScrollRegion? {
            if (!node.isEnabled || !node.isVisibleToUser || bounds.isEmpty ||
                node.isEditable || node.isPassword || node.rangeInfo != null) return null
            val name = node.className?.toString().orEmpty()
            if (nonBrowsing.any { name.contains(it, ignoreCase = true) }) return null
            val collection = node.collectionInfo
            val actions = node.actionList.map { it.id }
            val position = AccessibilityAction.ACTION_SCROLL_TO_POSITION.id in actions
            if (!node.isScrollable && !position && collection == null) return null
            val down = AccessibilityAction.ACTION_SCROLL_DOWN.id.takeIf { it in actions }
            val up = AccessibilityAction.ACTION_SCROLL_UP.id.takeIf { it in actions }
            val horizontal = AccessibilityAction.ACTION_SCROLL_LEFT.id in actions ||
                AccessibilityAction.ACTION_SCROLL_RIGHT.id in actions
            if (horizontal && down == null && up == null && !position) return null
            fun fallback(id: Int) = id.takeIf { !horizontal && it in actions }
            val forward = down ?: fallback(AccessibilityAction.ACTION_SCROLL_FORWARD.id)
            val backward = up ?: fallback(AccessibilityAction.ACTION_SCROLL_BACKWARD.id)
            if (forward == null && backward == null && !position &&
                (collection == null || !node.isScrollable)) return null
            return ScrollRegion(path.toList(), Rect(bounds), name, node.viewIdResourceName, forward, backward,
                position, collection?.rowCount?.coerceAtLeast(0) ?: 0, collection?.columnCount?.coerceAtLeast(0) ?: 0,
                node.windowId, node.hashCode())
        }
    }
}

internal fun ScreenSnapshot.scrollContainer(plan: SwipePlan): ScrollRegion? =
    scrollRegions.asSequence()
        .filter { it.bounds.contains(plan.startX, plan.startY) }
        .maxByOrNull { it.path.size }

internal fun ScreenSnapshot.scrollRegion(plan: SwipePlan): ScrollRegion? {
    val direction = plan.scroll ?: return null
    return scrollContainer(plan)?.takeIf { it.operation(direction) != null }
}

internal fun ScreenSnapshot.scrollRegion(plan: ListPlan): ScrollRegion? =
    scrollRegions.getOrNull(plan.id - 1)?.takeIf { plan.valid() && it.key == plan.key }

internal fun ScrollRegion.perform(
    root: AccessibilityNodeInfo?,
    target: ScreenTarget,
    plan: ListPlan,
    guard: () -> Boolean,
): DispatchResult {
    if (!plan.valid() || plan.key != key) return DispatchResult.INVALID_ARGUMENT
    plan.direction?.let { return perform(root, target, it, guard) }
    val row = plan.position ?: return DispatchResult.INVALID_ARGUMENT
    val column = plan.column ?: 1
    if (!canPosition) return DispatchResult.UNSUPPORTED
    if ((rows > 0 && row > rows) || (columns > 0 && column > columns)) return DispatchResult.INVALID_ARGUMENT
    val args = Bundle().apply {
        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_ROW_INT, row - 1)
        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_COLUMN_INT, column - 1)
    }
    return performChecked(root, target, guard) { it.performAction(AccessibilityAction.ACTION_SCROLL_TO_POSITION.id, args) }
}


internal fun ScrollRegion.perform(
    root: AccessibilityNodeInfo?,
    target: ScreenTarget,
    direction: ScrollDirection,
    guard: () -> Boolean,
): DispatchResult {
    val operation = operation(direction) ?: return DispatchResult.UNSUPPORTED
    return performChecked(root, target, guard) { it.performAction(operation) }
}

/** Re-resolve the exact container. A missing or replaced node cannot authorize a coordinate retry. */
private inline fun ScrollRegion.performChecked(
    root: AccessibilityNodeInfo?,
    target: ScreenTarget,
    guard: () -> Boolean,
    send: (AccessibilityNodeInfo) -> Boolean,
): DispatchResult {
    var node = root ?: return DispatchResult.STALE
    if (node.windowId != target.window || node.packageName?.toString() != target.packageName) {
        return DispatchResult.STALE
    }
    for (index in path) node = node.getChild(index) ?: return DispatchResult.STALE
    if (node.windowId != target.window || node.packageName?.toString() != target.packageName ||
        ScrollRegion.read(node, Rect().also(node::getBoundsInScreen), path) != this || !guard()) {
        return DispatchResult.STALE
    }
    return if (send(node)) DispatchResult.DISPATCHED else DispatchResult.UNKNOWN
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
    private val source: Int? = null,
) {
    @Volatile var confirmed = false
        private set

    fun record(event: ScrollEvent, nodeSource: () -> Int? = { null }) {
        if (confirmed || !event.confirms(target, inputAt, direction)) return
        // An adjacent list can animate inside the same window. A missing source
        // leaves verification to the next accessible viewport in Rust.
        if (source == null || nodeSource() == source) confirmed = true
    }
}
