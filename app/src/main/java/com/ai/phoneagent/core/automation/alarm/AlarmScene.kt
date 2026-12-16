package com.ai.phoneagent.core.automation.alarm

import com.ai.phoneagent.core.automation.ScreenElement
import com.ai.phoneagent.core.automation.ScreenSnapshot
import java.text.Normalizer
import java.time.LocalTime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private val alarmTabs = setOf("闹钟", "闹铃", "alarm", "alarms")
private val addLabels = setOf("添加闹钟", "新增闹钟", "新建闹钟", "创建闹钟", "add alarm", "new alarm")
private val addIds = setOf("addalarm", "alarmadd", "btnaddalarm", "addalarmbutton", "alarmaddbutton")
private val editorLabels = addLabels + setOf("编辑闹钟", "修改闹钟", "edit alarm")
private val alarmTime = Regex("""(?<![\d:])(?:(上午|下午|早上|晚上|am|pm)\s*)?([01]?\d|2[0-3]):([0-5]\d)(?![\d:])(?:\s*(am|pm))?""")
private val once = Regex("""只响一次|仅响一次|仅一次|不重复|(?:^|\W)(?:once|never repeat)(?:$|\W)""")
private val repeats = Regex("""每天|工作日|周末|每周|周[一二三四五六日天]|星期[一二三四五六日天]|daily|weekdays?|weekends?|weekly""")

private fun normalize(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC).trim().lowercase()

private fun times(text: String): Set<LocalTime> = alarmTime.findAll(text).mapNotNull { match ->
    val (before, hour, minute, after) = match.destructured
    val n = hour.toInt()
    val h = when (before.ifBlank { after }) {
        "上午", "早上", "am" -> if (n in 1..12) n % 12 else return@mapNotNull null
        "下午", "晚上", "pm" -> if (n in 1..12) n % 12 + 12 else return@mapNotNull null
        else -> n
    }
    LocalTime.of(h, minute.toInt())
}.toSet()

private data class AlarmRowCell(val element: ScreenElement, val text: String) {
    val path get() = element.nodePath
    val activatable get() = element.clickable && element.actionAnchor && !element.checkable
    val resource get() = element.viewId?.substringAfterLast('/')?.lowercase()?.replace("_", "")
    val time = times(text)
    fun inside(parent: List<Int>) = path.size >= parent.size && path.take(parent.size) == parent
}

/** Require time, one-off indication and enabled state in the same accessibility
 * row. Never borrow a switch from a neighbouring alarm or match a status clock. */
private fun confirmed(target: LocalTime, cell: AlarmRowCell, visible: List<AlarmRowCell>): Boolean {
    if (cell.time != setOf(target)) return false
    // Only the cell itself and its immediate parent. A grandparent can span multiple alarms.
    for (depth in cell.path.size downTo maxOf(1, cell.path.size - 1)) {
        val parent = cell.path.take(depth)
        val row = visible.filter { it.inside(parent) }
        if (row.any { it.time.isNotEmpty() && it.time != cell.time }) return false
        val switches = row.filter { it.element.checkable }
        val label = row.joinToString(" ") { it.text }
        if (switches.size > 1 || repeats.containsMatchIn(label) || "已关闭" in label || "已停用" in label) return false
        val enabled = when {
            switches.isNotEmpty() -> switches.single().element.checked == true
            else -> "已开启" in cell.text || "已启用" in cell.text || " enabled" in cell.text
        }
        if (enabled && once.containsMatchIn(label)) return true
    }
    return false
}

/** Caller has already matched the foreground package against the resolved
 * system alarm handler. IDs below must still pass normal dispatch checks. */
internal fun ScreenSnapshot.alarmScene(goal: ClockGoal): JsonObject = buildJsonObject {
    val visible = elements.filter { it.visible && !it.password }.map { AlarmRowCell(it, normalize(it.fullText)) }
    val editor = alarmPicker != null || visible.any { it.text in editorLabels && !it.activatable }
    put("editor", editor)
    if (editor) return@buildJsonObject
    val tabs = visible.filter { it.text in alarmTabs }
    val selected = tabs.any { it.element.selected || !it.element.clickable }
    val add = visible.singleOrNull {
        it.activatable && (it.text in addLabels || it.resource in addIds ||
            (selected && it.text in setOf("添加", "+", "add")))
    }
    val target = goal.occurrence.toLocalTime()
    val matches = visible.filter { target in it.time && "后响铃" !in it.text && "倒计时" !in it.text }
    val list = add != null || selected
    put("list", list)
    if (!list) tabs.singleOrNull { it.activatable }?.let { put("tabId", it.element.id) }
    add?.let { put("addId", it.element.id) }
    put("targetVisible", list && matches.isNotEmpty())
    put("verified", list && matches.any { confirmed(target, it, visible) })
}
