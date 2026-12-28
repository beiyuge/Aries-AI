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

/** Device-only element. IDs are assigned in reading order, independently of a
 * model's page size or token limit. Node paths and fingerprints never go to the model. */
data class ScreenElement(
    val id: Int,
    val label: String,
    val role: String,
    val fullText: String,
    val bounds: Rect?,
    val clickable: Boolean,
    val longClickable: Boolean,
    val editable: Boolean,
    val password: Boolean,
    val checkable: Boolean,
    val scrollable: Boolean,
    val viewId: String?,
    val enabled: Boolean,
    /** A visible, enabled control can bind an action independently of unrelated pixels. */
    val actionAnchor: Boolean = false,
    /** Local path for the Rust device procedure. */
    val nodePath: List<Int> = emptyList(),
    val checked: Boolean? = null,
    val visible: Boolean = true,
    val selected: Boolean = false,
    val focused: Boolean = false,
    /** A passive label, or an OS resolver row's title and subtitle.
     * Kept separate so read_screen IDs and driver fingerprints do not change. */
    val caption: String? = null,
    /** Class of a fixed, individually named button. Never set on list items. */
    internal val fixedClass: String? = null,
) {
    val fingerprint get() = listOf(bounds, role, label, viewId, enabled, checked, selected)
}

data class ScreenSnapshot(
    val elements: List<ScreenElement>,
    val poorTree: Boolean = elements.size <= 4 || elements.any { it.password },
    /** The whole tree participates, including off-screen and unlabeled nodes. */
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

    // Computed only for smart reviews and their final recheck. An unrelated
    // ticker may update, but the actual control, path and geometry must not.
    // The host sends opaque identities to Rust, never view IDs or node paths.
    internal val fixedTaps: Map<Int, String> by lazy {
        if (protectedContent || actionIdentity == null) return@lazy emptyMap()
        val candidates = elements.filter { it.fixedClass != null }
        // Bound overlap checks on very large trees. The normal whole-tree
        // comparison still applies when a page has too many candidates.
        if (candidates.isEmpty() || candidates.size > 128) return@lazy emptyMap()
        val names = elements.groupingBy { it.label.ifBlank { it.caption.orEmpty() }.trim() }.eachCount()
        val hash = MessageDigest.getInstance("SHA-256")
        buildMap {
            for (node in candidates) {
                val box = node.bounds ?: continue
                val name = node.label.trim()
                if (names[name] != 1 || !node.actionAnchor || !node.clickable || !node.enabled ||
                    node.editable || node.checkable || node.password || node.scrollable || !node.visible ||
                    node.nodePath.isEmpty() || name.isBlank()) continue
                if (elements.any { other ->
                        other.id != node.id && (other.clickable || other.editable || other.longClickable || other.checkable) &&
                            other.bounds?.contains(box.centerX(), box.centerY()) == true
                    }) continue
                for (part in listOf(node.nodePath.toString(), node.viewId.orEmpty(), node.fixedClass.orEmpty(),
                        box.flattenToString(), node.role, node.label, node.fullText, node.longClickable.toString(),
                        node.selected.toString())) {
                    hash.update("${part.length}:$part".toByteArray())
                }
                put(node.id, Base64.getEncoder().encodeToString(hash.digest()))
            }
        }
    }
}

internal const val SCREEN_TEXT_LIMIT = 300

// OTP can be adjacent to digits, CJK text or a field suffix. It also
// occurs inside unrelated words such as "hotpot" and "footprint".
private val otpMarker = Regex("(?i)(?<![a-z])otp|otp(?![a-z])|otp(?:code|input|token|password|verification)")

private fun String.hasSensitiveWord(word: String): Boolean =
    contains(word, ignoreCase = true) && (!word.equals("otp", ignoreCase = true) || otpMarker.containsMatchIn(this))

/** Use the exact same text during collection and click revalidation.
 * This is called for every node, including those with no text or description. */
internal fun AccessibilityNodeInfo.automationText(): String {
    val label = text
    val description = contentDescription
    return when {
        label == null -> description?.toString().orEmpty()
        description == null -> label.toString()
        else -> "$label $description"
    }
}

/** Android collects only facts. Rust paginates and searches this same ordered
 * set, so read_screen, find_element, confirmed IDs and the driver stay aligned. */
internal fun buildScreenSnapshot(
    root: AccessibilityNodeInfo?,
    screenWidth: Int,
    screenHeight: Int,
    sensitiveWords: List<String>,
    bindActions: Boolean = false,
    refreshPicker: AlarmPicker? = null,
): ScreenSnapshot {
    val display = Rect(0, 0, screenWidth, screenHeight)
    fun read(known: AlarmPicker?) = TreeWalker(sensitiveWords, bindActions, display, known).apply { collect(root) }
    var walker = read(refreshPicker)
    var picker = walker.readPicker()
    // A new reader can inherit stale children from Android's accessibility cache, even
    // after another reader refreshed them. Discover the wheel paths, then refresh them
    // once before exposing the values. Reuse that pass for labels and action identity.
    if (picker != null && !picker.sameColumns(refreshPicker)) {
        val discovered = picker
        walker = read(discovered)
        picker = walker.readPicker()?.takeIf { it.sameColumns(discovered) }
    }
    val (identity, actions) = walker.identities()
    val elements = walker.items.sortedWith(compareBy({ it.bounds?.top ?: 0 }, { it.bounds?.left ?: 0 },
        { -(it.bounds?.height() ?: 0) })).mapIndexed { index, element -> element.copy(id = index + 1) }
    return ScreenSnapshot(elements, protectedContent = walker.protectedContent, treeIdentity = identity,
        actionIdentity = actions, scrollRegions = walker.scrollRegions,
        alarmPicker = picker)
}

private val imageClasses = setOf("ImageView", "PhotoView", "ThumbnailView")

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
    val items = mutableListOf<ScreenElement>()
    val scrollRegions = mutableListOf<ScrollRegion>()
    private var picker = if (bindActions) AlarmPickerReader(display) else null
    fun readPicker(): AlarmPicker? = if (protectedContent) null else picker?.read()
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
        val text = root.automationText()
        inspect(root, bounds, text, interactive)
        if (root.childCount == 0) collectItem(root, bounds, text)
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

    // Inspect before clipping, sorting, or dropping off-screen nodes.
    // State changes on a switch need to invalidate a pending approval even if its label is stable.
    private fun inspect(node: AccessibilityNodeInfo, bounds: Rect, text: String, insideControl: Boolean) {
        val state = node.stateDescription?.toString().orEmpty()
        val hint = node.hintText?.toString().orEmpty()
        if (node.isPassword || (!protectedContent && sensitive.any { word ->
                text.hasSensitiveWord(word) || state.hasSensitiveWord(word) || hint.hasSensitiveWord(word)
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

    private fun walk(
        node: AccessibilityNodeInfo, depth: Int, insideControl: Boolean, parent: ListContext?,
        fixedArea: Boolean = true, insideResolver: Boolean = false,
    ) {
        if (depth > 48) {
            if (node.childCount > 0) protectedContent = true
            return
        }
        // A scrolling ancestor can exist even when there is no usable
        // ScrollRegion (a custom list, off-screen view or truncated tree).
        val fixed = digest != null && fixedArea && !insideControl && parent == null &&
            !node.isScrollable && node.collectionInfo == null && node.collectionItemInfo == null
        val resolver = insideResolver || (node.viewIdResourceName?.endsWith(":id/resolver_list") == true &&
            when (node.packageName?.toString()) {
                "android", "com.android.intentresolver", "com.google.android.intentresolver" -> true
                else -> false
            })
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            path.add(i)
            if (picker != null && refreshPicker?.needsRefresh(child.windowId, path) == true && !child.refresh()) {
                // A removed virtual child cannot be used to authorize or verify an alarm.
                picker = null
            }
            val bounds = Rect()
            child.getBoundsInScreen(bounds)
            val text = child.automationText()
            val interactive = insideControl || child.interactive()
            inspect(child, bounds, text, interactive)
            val index = items.size
            collectItem(child, bounds, text, fixed)
            val visible = items.size > index
            walk(child, depth + 1, interactive, listContext(child, bounds, parent), fixed, resolver)
            if (digest != null && visible && items.size > index + 1) {
                bindCaption(index, resolver)
            }
            path.removeAt(path.lastIndex)
        }
    }

    // The subtree was just traversed in order. Never infer a label by
    // proximity or copy another button's name. Android's app chooser
    // disambiguates two activities of one package with text1 + text2.
    private fun bindCaption(index: Int, resolver: Boolean) {
        val parent = items[index]
        if (parent.label.isNotBlank() || !parent.actionAnchor || parent.editable || parent.checkable ||
            parent.scrollable || parent.fullText.isNotBlank()) return
        var caption: String? = null
        var acceptsSubtitle = false
        for (i in index + 1 until items.size) {
            val child = items[i]
            if (child.clickable || child.longClickable || child.editable || child.password || child.checkable ||
                child.scrollable || child.selected || child.bounds == null ||
                parent.bounds?.contains(child.bounds) != true) return
            // Some apps also expose a blank, focusable decoration in the row.
            if (child.label.isBlank() && child.fullText.isBlank() && child.role.isBlank()) continue
            if (child.role != "文本" || child.label.isBlank() ||
                child.fullText.trim() != child.label.trim() || child.label.length >= SCREEN_TEXT_LIMIT) return
            if (caption == null) {
                caption = child.label
                acceptsSubtitle = resolver && parent.clickable && child.viewId?.endsWith(":id/text1") == true
            } else {
                if (!acceptsSubtitle || child.viewId?.endsWith(":id/text2") != true) return
                caption = "$caption\n${child.label}"
                if (caption.length >= SCREEN_TEXT_LIMIT) return
                acceptsSubtitle = false
            }
        }
        if (caption != null) items[index] = parent.copy(caption = caption)
    }

    private fun collectItem(child: AccessibilityNodeInfo, bounds: Rect, text: String, fixed: Boolean = false) {
        if (!child.isVisibleToUser || bounds.isEmpty || !Rect.intersects(display, bounds)) return
        if (!child.isPassword && !child.isFocusable && !child.interactive() && text.isBlank()) return
        val label = if (child.isPassword) "****" else labelText(child).take(SCREEN_TEXT_LIMIT)
        val fixedClass = if (fixed && digest != null && child.isClickable && child.isEnabled &&
            child.childCount == 0 && child.collectionItemInfo == null && child.collectionInfo == null &&
            !child.isPassword && !child.isEditable && !child.isCheckable && !child.isScrollable &&
            !child.isFocused && child.stateDescription.isNullOrBlank() && child.hintText.isNullOrBlank() &&
            label.isNotBlank() && display.contains(bounds) &&
            (label == text || (child.text?.toString() == label && child.contentDescription?.toString() == label))
        ) child.className?.toString() else null
        items += ScreenElement(
            fixedClass = fixedClass,
            id = 0, role = roleOf(child), label = label,
            fullText = if (child.isPassword) "" else text.take(SCREEN_TEXT_LIMIT),
            bounds = bounds, clickable = child.isClickable, longClickable = child.isLongClickable,
            editable = child.isEditable, password = child.isPassword, checkable = child.isCheckable,
            nodePath = if (digest == null) emptyList() else path.toList(),
            checked = if (child.isCheckable) child.checkState() == 1 else null,
            selected = child.isSelected, scrollable = child.isScrollable,
            focused = child.isEditable && child.isFocused,
            viewId = child.viewIdResourceName, enabled = child.isEnabled,
            actionAnchor = child.isEnabled && !child.isPassword &&
                (child.isClickable || child.isLongClickable || child.isCheckable || child.isEditable),
        )
    }

    private fun labelText(node: AccessibilityNodeInfo): String =
        node.text?.toString()?.takeIf(String::isNotBlank)
            ?: node.contentDescription?.toString()?.takeIf(String::isNotBlank)
            ?: if (node.isEditable) node.hintText?.toString()?.takeIf(String::isNotBlank).orEmpty() else ""

    private fun roleOf(node: AccessibilityNodeInfo): String = when {
        node.isPassword || node.isEditable -> "输入框"
        node.isCheckable || node.isSelected -> "标签"
        node.isScrollable -> "列表"
        node.isClickable && node.className?.toString()?.substringAfterLast('.') in imageClasses -> "图片"
        node.isClickable -> "按钮"
        node.text != null || node.contentDescription != null -> "文本"
        else -> ""
    }
}
