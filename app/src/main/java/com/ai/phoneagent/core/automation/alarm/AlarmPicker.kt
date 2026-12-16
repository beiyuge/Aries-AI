package com.ai.phoneagent.core.automation.alarm

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import com.ai.phoneagent.core.automation.DispatchResult
import com.ai.phoneagent.core.automation.ScreenTarget
import com.ai.phoneagent.core.automation.SwipePlan
import kotlin.math.abs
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

private val addingTitles = setOf("添加闹钟", "新增闹钟", "新建闹钟", "add alarm", "new alarm")
private val editingTitles = setOf("编辑闹钟", "修改闹钟", "设置闹钟", "edit alarm", "set alarm")
private val saveLabels = setOf("确定", "保存", "完成", "确认", "保存闹钟", "save", "done", "ok")
private val saveIds = setOf("save", "savealarm", "actionsave", "buttonsave", "btnsave", "actiondone", "btnconfirm")
private val onceLabels = setOf("只响一次", "仅响一次", "仅一次", "不重复", "once", "ring once", "never repeat")
private val periods = mapOf("上午" to 0, "下午" to 1, "am" to 0, "pm" to 1, "a.m." to 0, "p.m." to 1)
private val number = Regex("""(?:(?:小时|时|分钟|分)\s*)?([0-9０-９]{1,2})(?:\s*(?:小时|时|分钟|分))?""")
private val hourLabels = setOf("时", "小时", "hour", "hours")
private val minuteLabels = setOf("分", "分钟", "minute", "minutes")
private val wheelId = Regex("""(?:picker|numberpicker|time)?(hour|minute|ampm|period)s?(?:picker|wheel|spinner)?""")

private enum class Part { HOUR, MINUTE, PERIOD }
private data class Cell(
    val ref: PickerNode, val labels: List<String>, val actions: Set<Int>, val part: Part?,
    val wheel: Boolean, val rows: Boolean, val selected: Boolean, val editor: Boolean, val save: Boolean,
) {
    val box get() = ref.bounds
    val click get() = action(AccessibilityAction.ACTION_CLICK)
    fun action(vararg choices: AccessibilityAction): PickerInput? =
        choices.firstOrNull { it.id in actions }?.let { PickerInput(ref, it.id) }

    fun value(period: Boolean): Int? = labels.mapNotNull { label ->
        if (period) periods[label] else number.matchEntire(label)?.groupValues?.get(1)?.toIntOrNull()
    }.distinct().singleOrNull()

    fun inside(parent: Cell) = ref.path.size > parent.ref.path.size &&
        ref.path.take(parent.ref.path.size) == parent.ref.path && Rect.intersects(box, parent.box)
}

/** Collect only short candidate labels during the existing, untruncated tree walk. */
internal class AlarmPickerReader(private val display: Rect) {
    private val cells = mutableListOf<Cell>()
    private var overflow = false

    fun inspect(node: AccessibilityNodeInfo, bounds: Rect, path: List<Int>) {
        if (overflow || node.isPassword || !node.isVisibleToUser || !node.isEnabled ||
            bounds.isEmpty || !Rect.intersects(display, bounds)) return
        val name = node.className?.toString().orEmpty()
        val id = node.viewIdResourceName?.substringAfterLast('/')?.lowercase()?.replace("_", "").orEmpty()
        val kind = wheelId.matchEntire(id)?.groupValues?.get(1)
        val labels = listOfNotNull(node.text, node.contentDescription, node.stateDescription)
            .filter { it.length in 1..32 }.map { it.toString().trim().lowercase() }.distinct()
        val save = if (labels.isEmpty()) id in saveIds else labels.all { it in saveLabels }
        val part = when {
            kind == "hour" || labels.any { it in hourLabels || '时' in it && number.matches(it) } -> Part.HOUR
            kind == "minute" || labels.any { it in minuteLabels || '分' in it && number.matches(it) } -> Part.MINUTE
            kind == "ampm" || kind == "period" || labels.any { it in periods } -> Part.PERIOD
            else -> null
        }
        val wheel = name.endsWith("NumberPicker", true) || name.endsWith("WheelView", true) ||
            name.endsWith("WheelPicker", true) || (!node.isEditable &&
            (kind != null && node.childCount > 0 || node.isScrollable && (part != null || labels.any(number::matches))))
        val rows = node.isScrollable && node.childCount >= 2 &&
            (!wheel || name.endsWith("ListView") || name.endsWith("RecyclerView"))
        if (!wheel && !rows && !save && part == null && labels.none {
                it in addingTitles || it in editingTitles || it in onceLabels || number.matches(it)
            }) return
        if (cells.size >= 96) {
            overflow = true
            return
        }
        val ref = PickerNode(path.toList(), node.hashCode(), node.windowId, Rect(bounds), name, node.viewIdResourceName)
        cells += Cell(ref, labels, node.actionList.mapTo(mutableSetOf()) { it.id }, part, wheel, rows, node.isSelected,
            node.isEditable || name.endsWith("EditText"), save)
    }

    fun read(): AlarmPicker? {
        if (overflow) return null
        val title = cells.singleOrNull { c -> c.labels.any { it in addingTitles || it in editingTitles } } ?: return null
        val adding = title.labels.any { it in addingTitles }
        // Some clocks expose independent scrollable lists with no picker class or ID.
        // Ignore the page that contains them, and require readable rows in each list.
        val wheels = cells.filter { parent ->
            parent.wheel || parent.rows && cells.filter { it.inside(parent) }.let { children ->
                children.none { it.wheel || it.rows } &&
                    (children.count { it.value(false) != null } in 3..7 ||
                        children.mapNotNull { it.value(true) }.sorted() == listOf(0, 1))
            }
        }
        if (wheels.size !in 2..3 || wheels.any { it.box.centerY() <= title.box.centerY() }) return null
        val columns = mutableMapOf<Part, PickerColumn>()
        for (wheel in wheels) {
            val children = cells.filter { it.inside(wheel) }
            val part = wheel.part ?: if (children.any { it.part == Part.PERIOD }) Part.PERIOD else {
                // A heading must belong to the same horizontal column. Never use child order.
                cells.filter { it.part != null && it.part != Part.PERIOD &&
                    it.box.centerX() in wheel.box.left until wheel.box.right &&
                    it.box.centerY() in title.box.centerY() until wheel.box.centerY()
                }.mapNotNull { it.part }.distinct().singleOrNull() ?: return null
            }
            val column = readColumn(wheel, children, part) ?: return null
            if (columns.put(part, column) != null) return null
        }
        val hour = columns[Part.HOUR] ?: return null
        val minute = columns[Part.MINUTE] ?: return null
        // Some Android spinners expose the current AM/PM as a single toggle button.
        if (Part.PERIOD !in columns && cells.any { it.part == Part.PERIOD }) {
            val button = cells.singleOrNull { it.part == Part.PERIOD } ?: return null
            val value = button.value(period = true) ?: return null
            if (!button.ref.name.endsWith("Button") || button.click == null) return null
            columns[Part.PERIOD] = PickerColumn(button.ref, value,
                button.click.takeIf { value == 0 }, button.click.takeIf { value == 1 })
        }
        val period = columns[Part.PERIOD]
        if (minute.value !in 0..59 || hour.value !in (if (period == null) 0..23 else 1..12)) return null
        val boxes = columns.values.map { it.node.bounds }
        if (boxes.any { box -> hour.node.bounds.centerY() !in box.top until box.bottom ||
                boxes.any { other -> other !== box && Rect.intersects(box, other) } }) return null
        val save = if (adding && cells.any { c -> c.labels.any { it in onceLabels } }) {
            cells.filter { it.save }.mapNotNull { it.click }.singleOrNull()
        } else null
        return AlarmPicker(adding, hour, minute, period, save)
    }

    private fun readColumn(wheel: Cell, children: List<Cell>, part: Part): PickerColumn? {
        val period = part == Part.PERIOD
        val values = children.filter { it.value(period) != null }
        val explicit = values.filter { it.selected || it.editor }.map { it.value(period) }.toMutableSet()
        wheel.value(period)?.let { explicit += it }
        // Some OEM wheels expose all visible rows. Only the row straddling the center can win.
        val value = if (explicit.isEmpty()) {
            values.singleOrNull { wheel.box.centerY() in it.box.top until it.box.bottom }?.value(period)
        } else explicit.singleOrNull()
        value ?: return null
        fun adjacent(step: Int): PickerInput? {
            val center = wheel.box.centerY()
            val candidates = values.filter { if (step > 0) it.box.top > center else it.box.bottom <= center }
            val closest = candidates.minByOrNull { abs(it.box.centerY() - center) } ?: return null
            val next = closest.value(period) ?: return null
            val wraps = when (part) {
                Part.HOUR -> (value == 12 && next == 1 && step > 0) || (value == 1 && next == 12 && step < 0) ||
                    (value == 23 && next == 0 && step > 0) || (value == 0 && next == 23 && step < 0)
                Part.MINUTE -> (value == 59 && next == 0 && step > 0) || (value == 0 && next == 59 && step < 0)
                Part.PERIOD -> step == next - value
            }
            if (next != value + step && !wraps) return null
            closest.click?.let { return it }
            // Touch-only OEM wheels: move a measured, adjacent row to the center, never
            // use a screen-wide swipe or a second transport after a sent action.
            val middle = values.singleOrNull { center in it.box.top until it.box.bottom } ?: return null
            if (middle.value(period) != value) return null
            val x = wheel.box.centerX()
            val from = closest.box.centerY()
            val to = middle.box.centerY()
            if (x !in closest.box.left until closest.box.right || x !in middle.box.left until middle.box.right ||
                !wheel.box.contains(x, from) || !wheel.box.contains(x, to) ||
                !display.contains(x, from) || !display.contains(x, to)) return null
            if (!period) {
                val opposite = values.filter { if (step < 0) it.box.top > center else it.box.bottom <= center }
                    .minByOrNull { abs(it.box.centerY() - center) } ?: return null
                val pitch = abs(from - to)
                if (abs(abs(opposite.box.centerY() - to) - pitch) > pitch / 4) return null
            }
            return PickerInput(wheel.ref, drag = SwipePlan(x, from, x, to, durationMs = 360))
        }
        // A list's SCROLL_FORWARD may page past several values. Only accept a single
        // measured row or its own click, even when the list advertises page actions.
        if (wheel.rows) {
            val middle = values.singleOrNull { wheel.box.centerY() in it.box.top until it.box.bottom }
            if (middle?.value(period) != value) return null
            val next = adjacent(1)
            val previous = adjacent(-1)
            if (next == null && previous == null) return null
            return PickerColumn(wheel.ref, value, next, previous)
        }
        val forward = wheel.action(AccessibilityAction.ACTION_SCROLL_FORWARD, AccessibilityAction.ACTION_SCROLL_DOWN)
            ?: adjacent(1)
        val backward = wheel.action(AccessibilityAction.ACTION_SCROLL_BACKWARD, AccessibilityAction.ACTION_SCROLL_UP)
            ?: adjacent(-1)
        return PickerColumn(wheel.ref, value, forward, backward)
    }
}
