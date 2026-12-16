package com.ai.phoneagent.core.automation.alarm

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import com.ai.phoneagent.core.automation.DispatchResult
import com.ai.phoneagent.core.automation.ScreenTarget
import com.ai.phoneagent.core.automation.SwipePlan
import com.ai.phoneagent.automation.NativeAgent
import java.text.Normalizer
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.util.Base64
import kotlinx.serialization.Serializable

@Serializable
internal data class WheelInfo(val value: Int, val forward: Boolean, val backward: Boolean)

@Serializable
internal data class PickerInfo(
    val key: String,
    val hour: WheelInfo,
    val minute: WheelInfo,
    val period: WheelInfo?,
    val adding: Boolean,
    val canSaveOnce: Boolean,
)

/** Only primitive node identity and bounds survive a snapshot. No retained AccessibilityNodeInfo. */
internal data class PickerNode(
    val path: List<Int>, val source: Int, val window: Int, val bounds: Rect, val name: String, val id: String?,
) {
    fun resolve(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var node = root
        for (index in path) node = node.getChild(index) ?: return null
        if (node.windowId != window || node.hashCode() != source || node.isPassword ||
            !node.isVisibleToUser || !node.isEnabled || node.packageName != root.packageName ||
            node.className?.toString().orEmpty() != name || node.viewIdResourceName != id ||
            Rect().also(node::getBoundsInScreen) != bounds) return null
        return node
    }
}

internal data class PickerInput(
    val node: PickerNode,
    val action: Int? = null,
    val drag: SwipePlan? = null,
) {
    suspend fun perform(
        root: AccessibilityNodeInfo?,
        target: ScreenTarget,
        guard: () -> Boolean,
        swipe: suspend (SwipePlan) -> Boolean,
    ): DispatchResult {
        if (root == null || root.windowId != target.window || root.packageName?.toString() != target.packageName) {
            return DispatchResult.STALE
        }
        val live = node.resolve(root) ?: return DispatchResult.STALE
        val sent = when {
            action != null && live.actionList.any { it.id == action } && guard() -> live.performAction(action)
            drag != null && guard() -> swipe(drag)
            else -> return DispatchResult.STALE
        }
        return if (sent) DispatchResult.DISPATCHED else DispatchResult.UNKNOWN
    }
}

internal data class PickerColumn(
    val node: PickerNode, val value: Int, val forward: PickerInput?, val backward: PickerInput?,
) {
    fun info() = WheelInfo(value, forward != null, backward != null)
}

/** Identifies one clock editor. Compare identity independently of changing, recycled wheel values. */
class AlarmPicker internal constructor(
    internal val adding: Boolean,
    internal val hour: PickerColumn,
    internal val minute: PickerColumn,
    internal val period: PickerColumn?,
    internal val saveOnce: PickerInput?,
) {
    internal val info: PickerInfo by lazy {
        val identity = "$adding/${hour.node}/${minute.node}/${period?.node}/$saveOnce"
        val key = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()))
        PickerInfo(key, hour.info(), minute.info(), period?.info(), adding, saveOnce != null)
    }

    // Android may cache virtual row text after a gesture, even when the visible value
    // has changed. Re-read just these controls, including rows affected by clock carry.
    private val columns = listOfNotNull(hour.node, minute.node, period?.node)
    internal fun sameColumns(other: AlarmPicker?) = columns == other?.columns
    internal fun needsRefresh(window: Int, path: List<Int>) = columns.any { column ->
        column.window == window && path.size >= column.path.size &&
            column.path.indices.all { i -> path[i] == column.path[i] }
    }

    internal fun input(part: String?, direction: String?): PickerInput? {
        val wheel = when (part) {
            "hour" -> hour
            "minute" -> minute
            "period" -> period
            else -> null
        } ?: return null
        return when (direction) {
            "forward" -> wheel.forward
            "backward" -> wheel.backward
            else -> null
        }
    }
}

@Serializable
private data class Cell(
    val path: List<Int>, val bounds: List<Int>, val labels: List<String>, val resource: String,
    val native: Boolean, val list: Boolean, val button: Boolean, val scrollable: Boolean,
    val editor: Boolean, val selected: Boolean, val children: Int,
    val click: Int?, val forward: Int?, val backward: Int?,
)

@Serializable private data class Snapshot(val display: List<Int>, val cells: List<Cell>)
@Serializable private data class Input(val index: Int, val action: Int?, val drag: List<Int>?)
@Serializable private data class Column(val index: Int, val value: Int, val forward: Input?, val backward: Input?)
@Serializable private data class Layout(
    val adding: Boolean, val hour: Column, val minute: Column, val period: Column?, val save: Input?,
)

private fun Rect.coordinates() = listOf(left, top, right, bottom)

/** Capture Android capabilities, not clock semantics. Rust only receives short labels
 * and indexes into this snapshot. Window IDs and concrete node bindings stay here. */
internal class AlarmPickerReader(private val display: Rect) {
    private val refs = mutableListOf<PickerNode>()
    private val cells = mutableListOf<Cell>()
    private var overflow = false
    private var containers = 0

    fun inspect(node: AccessibilityNodeInfo, bounds: Rect, path: List<Int>) {
        if (overflow || node.isPassword || !node.isVisibleToUser || !node.isEnabled ||
            bounds.isEmpty || !Rect.intersects(display, bounds)) return
        val name = node.className?.toString().orEmpty()
        val native = name.endsWith("NumberPicker", true) || name.endsWith("WheelView", true) ||
            name.endsWith("WheelPicker", true)
        val id = node.viewIdResourceName?.substringAfterLast('/')?.lowercase()?.replace("_", "").orEmpty()
        val container = native || node.isScrollable || id.isNotEmpty() && node.childCount > 0
        val labels = listOfNotNull(node.text, node.contentDescription, node.stateDescription)
            .filter { it.isNotBlank() }
            .map { if (it.length > 32) "…" else Normalizer.normalize(it, Normalizer.Form.NFKC).trim().lowercase() }
            .distinct()
        if (!container && labels.isEmpty() && id.isEmpty()) return
        if (cells.size >= 256) {
            overflow = true
            return
        }
        if (container) containers++
        val actions = node.actionList
        fun capability(vararg candidates: AccessibilityAction) =
            candidates.firstOrNull { candidate -> actions.any { it.id == candidate.id } }?.id
        val ref = PickerNode(path.toList(), node.hashCode(), node.windowId, Rect(bounds), name, node.viewIdResourceName)
        refs += ref
        cells += Cell(
            ref.path, bounds.coordinates(), labels, id, native, name.endsWith("ListView") || name.endsWith("RecyclerView"),
            name.endsWith("Button"), node.isScrollable, node.isEditable || name.endsWith("EditText"),
            node.isSelected, node.childCount, capability(AccessibilityAction.ACTION_CLICK),
            capability(AccessibilityAction.ACTION_SCROLL_FORWARD, AccessibilityAction.ACTION_SCROLL_DOWN),
            capability(AccessibilityAction.ACTION_SCROLL_BACKWARD, AccessibilityAction.ACTION_SCROLL_UP),
        )
    }

    fun read(): AlarmPicker? {
        if (overflow || containers < 2) return null
        val snapshot = Snapshot(display.coordinates(), cells)
        val result = NativeAgent.pickerLayout(Json.encodeToString(Snapshot.serializer(), snapshot)) ?: return null
        val layout = Json.decodeFromString<Layout>(result)
        return AlarmPicker(layout.adding, bind(layout.hour), bind(layout.minute), layout.period?.let(::bind), bind(layout.save))
    }

    private fun bind(column: Column) =
        PickerColumn(refs[column.index], column.value, bind(column.forward), bind(column.backward))

    private fun bind(input: Input?): PickerInput? {
        val ref = refs.getOrNull(input?.index ?: return null) ?: return null
        val cell = cells[input.index]
        input.action?.let { action ->
            if (input.drag != null || action != cell.click && action != cell.forward && action != cell.backward) return null
            return PickerInput(ref, action = action)
        }
        val (x, from, to) = input.drag?.takeIf { it.size == 3 } ?: return null
        if (!display.contains(x, from) || !display.contains(x, to) ||
            !ref.bounds.contains(x, from) || !ref.bounds.contains(x, to) || from == to) return null
        return PickerInput(ref, drag = SwipePlan(x, from, x, to, durationMs = 360))
    }
}
