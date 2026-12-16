/*
 * Aries AI - Android UI Automation Framework
 * Copyright (C) 2025-2026 ZG0704666
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */
package com.ai.phoneagent.core.automation

import android.graphics.Rect
import com.ai.phoneagent.core.automation.alarm.AlarmPicker
import com.ai.phoneagent.core.automation.alarm.AlarmPickerReader
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import java.security.MessageDigest
import java.util.Base64

/**
 * 结构化屏幕模型 — 模型可对元素进行 ID 寻址，而不是依赖原始无障碍树。
 *
 * 设计参考参考实现 [a11y.ScreenFormat]：稳定 ID、fingerprint 防对错靶、
 * 预算截断、`+` 标记新元素。
 */

/** 模型读到的一个元素：[id] 即操作入口，[fingerprint] 操作前再次校验。 */
data class ScreenElement(
    val id: Int,
    val label: String,
    val role: String,
    val fullText: String,
    val fingerprint: String,
    val bounds: Rect?,
    val clickable: Boolean,
    val longClickable: Boolean,
    val editable: Boolean,
    val password: Boolean,
    val checkable: Boolean,
    val scrollable: Boolean,
    val viewId: String?,
    val sensitiveWord: String?,
    /** A visible, enabled control can bind an action independently of unrelated pixels. */
    val actionAnchor: Boolean = false,
    /** Local evidence only. These tree paths and switch states never leave the device. */
    val nodePath: List<Int> = emptyList(),
    val checked: Boolean? = null,
    val visible: Boolean = true,
    val selected: Boolean = false,
)

/** 一次结构化屏幕读取：紧凑文本（直接给模型）+ 可操作的元素列表。 */
data class ScreenSnapshot(
    val screenId: String,
    val appLabel: String?,
    val text: String,
    val elements: List<ScreenElement>,
    /** 本快照全部观察键，交给下一轮用于 `+` 标记。 */
    val keys: Set<String>,
    val poorTree: Boolean,
    val hidden: Int,
    /** Includes nodes outside the rendered text budget. Never infer privacy from the truncated list. */
    val protectedContent: Boolean = elements.any { it.password },
    /** Host-only identity of the unclipped tree. Never sent as text or stored as task history. */
    val treeIdentity: String? = null,
    /** Includes every control, state and text except ticks of passive clock labels. */
    val actionIdentity: String? = treeIdentity,
    val scrollRegions: List<ScrollRegion> = emptyList(),
    val alarmPicker: AlarmPicker? = null,
) {
    fun element(id: Int): ScreenElement? =
            elements.getOrNull(id - 1)?.takeIf { it.id == id } ?: elements.firstOrNull { it.id == id }
}

/** 屏幕文本截断配置。 */
object ScreenTextCaps {
    const val LABEL_CAP = 60
    const val FULL_CAP = 300
    const val CHAR_BUDGET = 3000
}

/** 屏幕号：主屏 sN，后台虚拟屏 bN。 */
fun screenId(background: Boolean, index: Int): String = if (background) "b$index" else "s$index"

/** 将无障碍树折叠为结构化屏幕快照（参考 [ScreenFormat.format] 的设计）。 */
fun buildScreenSnapshot(
    root: AccessibilityNodeInfo?,
    screenId: String,
    appLabel: String?,
    packageName: String?,
    screenWidth: Int,
    screenHeight: Int,
    keyboardShown: Boolean?,
    previousKeys: Set<String>?,
    sensitiveWords: List<String>,
    charBudget: Int = ScreenTextCaps.CHAR_BUDGET,
    bindActions: Boolean = false,
    refreshPicker: AlarmPicker? = null,
): ScreenSnapshot {
    val walker = TreeWalker(sensitiveWords, bindActions, Rect(0, 0, screenWidth, screenHeight), refreshPicker)
    walker.collect(root)
    val items = walker.items.sortedWith(compareBy({ it.bounds?.top ?: 0 }, { it.bounds?.left ?: 0 }, { -(it.bounds?.height() ?: 0) }))
    val protected = walker.protectedContent
    val (identity, actions) = walker.identities()
    if (items.isEmpty()) {
        return ScreenSnapshot(screenId, appLabel, "(没有可读的元素)", emptyList(), emptySet(), poorTree = true,
            hidden = 0, protectedContent = protected, treeIdentity = identity, actionIdentity = actions,
            scrollRegions = walker.scrollRegions)
    }
    val keys = items.mapTo(mutableSetOf()) { it.observationKey() }
    val all = items.mapIndexed { i, item -> item.toElement(i + 1, previousKeys) }
    val (text, hidden, visible) = render(all, appLabel, packageName ?: "", screenWidth, screenHeight, keyboardShown, charBudget)
    val poorTree = items.size <= 4 || items.any { it.password }
    return ScreenSnapshot(screenId, appLabel, text, visible, keys, poorTree, hidden,
        protectedContent = protected, treeIdentity = identity, actionIdentity = actions,
        scrollRegions = walker.scrollRegions, alarmPicker = if (protected) null else walker.picker?.read())
}

private val clockWithSeconds = Regex("""(?:[01]?\d|2[0-3])[:：][0-5]\d[:：][0-5]\d""")
private val clockDisplay = Regex(
    """(?:(?:上午|下午|凌晨|早上|中午|晚上)\s*)?(?:[01]?\d|2[0-3])[:：][0-5]\d(?:[:：][0-5]\d)?(?:\s*[AP]M)?""",
    RegexOption.IGNORE_CASE,
)
private val elapsedClock = Regex("""(?:\d+:)?[0-5]?\d:[0-5]\d""")

@Suppress("DEPRECATION")
private fun AccessibilityNodeInfo.checkState(): Int =
    if (Build.VERSION.SDK_INT >= 36) getChecked() else if (isChecked) 1 else 0

private fun AccessibilityNodeInfo.interactive() =
    isClickable || isLongClickable || isEditable || isCheckable || isSelected || isFocused || isPassword

// A selected alarm time, a time in a clickable row and arbitrary changing text stay significant.
private fun AccessibilityNodeInfo.passiveClock(insideControl: Boolean): Boolean {
    if (insideControl || isFocusable || isScrollable || childCount != 0) return false
    val format = when (className?.toString()) {
        "android.widget.TextClock" -> clockDisplay
        "android.widget.Chronometer" -> elapsedClock
        "android.widget.TextView", "android.view.View" -> clockWithSeconds
        else -> return false
    }
    val label = text?.toString()?.trim().orEmpty()
    val description = contentDescription?.toString()?.trim().orEmpty()
    return format.matches(label) && (description.isEmpty() || description == label)
}

/** 走一遍无障碍树，折叠布局节点，保留文本/交互节点。 */
private class TreeWalker(
    sensitiveWords: List<String>, bindActions: Boolean, private val display: Rect,
    private val refreshPicker: AlarmPicker?,
) {
    val items = mutableListOf<Item>()
    val scrollRegions = mutableListOf<ScrollRegion>()
    var picker = if (bindActions) AlarmPickerReader(display) else null
        private set
    private val path = mutableListOf<Int>()
    private val sensitive = sensitiveWords.filter(String::isNotBlank)
    private val digest = if (bindActions) MessageDigest.getInstance("SHA-256") else null
    private val clockValues = mutableListOf<String>()
    var protectedContent = false
        private set

    fun collect(root: AccessibilityNodeInfo?) {
        if (root == null) return
        val interactive = root.interactive()
        val bounds = Rect().also(root::getBoundsInScreen)
        inspect(root, bounds, nodeText(root), interactive)
        walk(root, depth = 0, insideControl = interactive, parent = listContext(root, bounds, null))
    }

    fun identities(): Pair<String?, String?> {
        val hash = digest ?: return null to null
        val actions = hash.digest()
        val stable = Base64.getEncoder().encodeToString(actions)
        if (clockValues.isEmpty()) return stable to stable
        // Bind the exact clock values separately without hashing the whole tree twice.
        hash.update(actions)
        for (value in clockValues) hash.update("${value.length}:$value".toByteArray())
        return Base64.getEncoder().encodeToString(hash.digest()) to stable
    }

    // Inspect before clipping, sorting, or dropping nodes from the model's text budget.
    // State changes on a switch need to invalidate a pending approval even if its label is stable.
    private fun inspect(node: AccessibilityNodeInfo, bounds: Rect, text: String, insideControl: Boolean) {
        val state = node.stateDescription?.toString().orEmpty()
        val hint = node.hintText?.toString().orEmpty()
        if (node.isPassword || (!protectedContent && sensitive.any { word ->
                text.contains(word, true) || state.contains(word, true) || hint.contains(word, true)
            })
        ) protectedContent = true
        val hash = digest ?: return
        if (!protectedContent) picker?.inspect(node, bounds, path)
        fun add(value: String) {
            hash.update(value.length.toString().toByteArray())
            hash.update(':'.code.toByte())
            hash.update(value.toByteArray())
        }
        add(node.viewIdResourceName.orEmpty())
        add(node.className?.toString().orEmpty())
        add(bounds.flattenToString())
        add(node.childCount.toString())
        // Recycled rows can have identical text and geometry at different indices.
        node.collectionInfo?.let { add("collection/${it.rowCount}/${it.columnCount}") }
        node.collectionItemInfo?.let { add("cell/${it.rowIndex}/${it.columnIndex}") }
        hash.update(node.checkState().toByte())
        for (flag in booleanArrayOf(node.isEnabled, node.isVisibleToUser, node.isClickable, node.isLongClickable,
                node.isCheckable, node.isSelected, node.isEditable, node.isPassword, node.isFocused, node.isScrollable)) {
            hash.update(if (flag) 1.toByte() else 0.toByte())
        }
        if (!node.isPassword) {
            val clock = node.passiveClock(insideControl)
            hash.update(if (clock) 1.toByte() else 0.toByte())
            if (clock) {
                clockValues += node.text.toString()
                clockValues += node.contentDescription?.toString().orEmpty()
            } else {
                add(node.text?.toString().orEmpty())
                add(node.contentDescription?.toString().orEmpty())
            }
            add(state)
            add(hint)
        }
    }

    private data class ListContext(val region: ScrollRegion, val row: Int = 0, val column: Int = 0)

    // CollectionItemInfo is often on the row layout while its child carries the text.
    // Child ordinals are viewport-local and must never be used as global row numbers.
    private fun listContext(node: AccessibilityNodeInfo, bounds: Rect, parent: ListContext?): ListContext? {
        if (digest == null || node.isPassword) return null
        val shown = node.isVisibleToUser && Rect.intersects(display, bounds)
        val region = if (shown) ScrollRegion.read(node, bounds, path) else null
        if (region != null) {
            if (scrollRegions.size >= 12) return null
            scrollRegions.add(region)
            return ListContext(region)
        }
        if (parent == null || !shown || !Rect.intersects(parent.region.bounds, bounds)) return parent
        val item = node.collectionItemInfo
        fun index(value: Int) = if (value in 0 until Int.MAX_VALUE) value + 1 else 0
        val current = if (item == null) parent else
            ListContext(parent.region, index(item.rowIndex), index(item.columnIndex))
        val visible = current.region.visible
        val labels = listOfNotNull(node.text, node.contentDescription).map { it.toString().trim() }
            .filter { it.isNotEmpty() && it.length <= 80 }.distinct()
        for (label in labels.ifEmpty { if (item != null) listOf("") else emptyList() }) {
            if (visible.size >= 96) break
            visible += VisibleListItem(current.row, current.column, label, bounds.top)
        }
        return current
    }

    private fun walk(node: AccessibilityNodeInfo, depth: Int, insideControl: Boolean, parent: ListContext?) {
        if (depth > 24) return
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            path.add(i)
            if (picker != null && refreshPicker?.needsRefresh(child.windowId, path) == true && !child.refresh()) {
                // A removed virtual child cannot be used to authorize or verify an alarm.
                picker = null
            }
            val bounds = Rect()
            child.getBoundsInScreen(bounds)
            val text = nodeText(child)
            val interactive = insideControl || child.interactive()
            inspect(child, bounds, text, interactive)
            if (child.isPassword || child.isClickable || child.isFocusable || child.isEditable || child.isLongClickable || text.isNotBlank()) {
                items += Item(
                    bounds = bounds,
                    role = roleOf(child),
                    label = clip(labelText(child), ScreenTextCaps.FULL_CAP),
                    fullText = clip(text, ScreenTextCaps.FULL_CAP),
                    clickable = child.isClickable,
                    longClickable = child.isLongClickable,
                    editable = child.isEditable,
                    password = child.isPassword,
                    checkable = child.isCheckable,
                    nodePath = if (digest == null) emptyList() else path.toList(),
                    checked = if (child.isCheckable) child.checkState() == 1 else null,
                    visible = child.isVisibleToUser && !bounds.isEmpty && Rect.intersects(display, bounds),
                    selected = child.isSelected,
                    scrollable = child.isScrollable,
                    viewId = child.viewIdResourceName,
                    actionAnchor = child.isEnabled && child.isVisibleToUser && !child.isPassword &&
                        !bounds.isEmpty && (child.isClickable || child.isLongClickable || child.isCheckable || child.isEditable),
                )
            }
            walk(child, depth + 1, interactive, listContext(child, bounds, parent))
            path.removeAt(path.lastIndex)
        }
    }

    private fun nodeText(node: AccessibilityNodeInfo): String =
        listOfNotNull(node.text, node.contentDescription).joinToString(" ")

    private fun labelText(node: AccessibilityNodeInfo): String =
        listOfNotNull(node.text?.toString(), node.contentDescription?.toString()).firstOrNull { it.isNotBlank() } ?: ""

    private fun roleOf(node: AccessibilityNodeInfo): String = when {
        node.isPassword || node.isEditable -> "输入框"
        node.isCheckable || node.isSelected -> "标签"
        node.isScrollable -> "列表"
        node.isClickable -> "按钮"
        node.text != null || node.contentDescription != null -> "文本"
        else -> ""
    }

    private fun clip(text: String, cap: Int): String = text.take(cap)
}

/** 模型看到的一条元素（含脱敏）。 */
private class Item(
    val bounds: Rect?,
    val role: String,
    val label: String,
    val fullText: String,
    val clickable: Boolean,
    val longClickable: Boolean,
    val editable: Boolean,
    val password: Boolean,
    val checkable: Boolean,
    val scrollable: Boolean,
    val viewId: String?,
    val actionAnchor: Boolean,
    val nodePath: List<Int>,
    val checked: Boolean?,
    val visible: Boolean,
    val selected: Boolean,
) {
    fun observationKey(): String = buildString {
        append("w|")
        append(bounds?.let { "l=${it.left},t=${it.top},r=${it.right},b=${it.bottom}" } ?: "")
        append("|").append(role)
        append("|").append(label)
        viewId?.let { append("|").append(it.take(40)) }
    }

    fun toElement(id: Int, previousKeys: Set<String>?): ScreenElement {
        val shown = if (password) "****" else label
        // `+` 标记“本轮新增”的元素：有上一轮参照、且该元素不在上一轮观察键里。
        val mark = if (previousKeys != null && !previousKeys.contains(observationKey())) "+ " else ""
        return ScreenElement(
            id = id,
            label = buildString {
                append(mark)
                append(shown.take(40))
            }.trim(),
            role = role,
            fullText = fullText,
            fingerprint = observationKey(),
            bounds = bounds,
            clickable = clickable,
            longClickable = longClickable,
            editable = editable,
            password = password,
            checkable = checkable,
            scrollable = scrollable,
            viewId = viewId,
            sensitiveWord = null,
            actionAnchor = actionAnchor,
            nodePath = nodePath, checked = checked, visible = visible, selected = selected,
        )
    }
}

/** 紧凑渲染：带预算的文本输出 + 未显示数量。 */
private fun render(
    elements: List<ScreenElement>,
    appLabel: String?,
    packageName: String,
    screenWidth: Int,
    screenHeight: Int,
    keyboardShown: Boolean?,
    charBudget: Int,
): Triple<String, Int, List<ScreenElement>> {
    val orientation = if (screenWidth > screenHeight) "横屏" else "竖屏"
    val kb = when (keyboardShown) {
        true -> "键盘弹出"
        false -> "键盘收起"
        else -> "键盘状态未知"
    }
    // 预算起算：头部计入预算（参考 ScreenFormat 的 charBudget 用法）。
    val appName = appLabel?.takeIf { it.isNotBlank() } ?: packageName.ifBlank { null } ?: "未知应用"
    val header = "屏幕 · $appName · $orientation · $kb · 共"
    val available = charBudget - header.length - 4
    val sb = StringBuilder()
    val visible = mutableListOf<ScreenElement>()
    for (e in elements) {
        val line = "  [${e.id}] ${e.label}\n"
        if (sb.length + line.length > available) break
        visible += e
        sb.append(line)
    }
    val hidden = elements.size - visible.size
    if (hidden > 0) sb.append("更多(隐去").append(hidden).append("项)\n")
    val text = (header + "${visible.size}项\n").trimEnd() + "\n" + sb.toString().trimEnd()
    return Triple(text, hidden, visible)
}
