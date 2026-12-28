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

import android.app.Application
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.ai.phoneagent.PhoneAgentAccessibilityService
import com.ai.phoneagent.core.config.AgentConfiguration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import com.ai.phoneagent.automation.NativeRuntimeRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * [buildScreenSnapshot] 回归测试：元素 ID 稳定、fingerprint 抗对错靶、`+` 标记新元素。
 *
 * 注意：真实 [AccessibilityNodeInfo.addChild] 只接受 View；Robolectric 的 shadow
 * 提供 `addChild(AccessibilityNodeInfo)`，这里用它构造测试树。
 */
@RunWith(NativeRuntimeRunner::class)
@Config(sdk = [35], application = Application::class)
class ScreenModelBuilderTest {

    private fun node(
        text: String? = null,
        bounds: Rect?,
        clickable: Boolean = false,
        password: Boolean = false,
        editable: Boolean = false,
    ): AccessibilityNodeInfo =
        AccessibilityNodeInfo().apply {
            this.text = text
            isVisibleToUser = true
            if (bounds != null) setBoundsInScreen(bounds)
            this.isClickable = clickable
            this.isPassword = password
            this.isEditable = editable
            className = "android.widget.TextView"
        }

    /** 把 [children] 逐个挂到 [root] 上（通过 shadow，真实 API 只接受 View）。 */
    private fun tree(root: AccessibilityNodeInfo, children: List<AccessibilityNodeInfo>): AccessibilityNodeInfo {
        children.forEach { shadowOf(root).addChild(it) }
        return root
    }

    private val tapButton = DeviceAction("tap", mapOf("id" to "2"))
    private val tapPoint = DeviceAction("tap", mapOf("element" to "[500,650]"))

    @Test fun aTapCaptionMustBeTheOnlyVisiblePassiveLabelInsideThatControl() {
        fun caption(vararg children: AccessibilityNodeInfo, name: String? = null): ScreenElement {
            val wrapper = tree(node(name, Rect(0, 0, 80, 50), clickable = true).apply { isEnabled = true },
                children.toList())
            val root = tree(node(bounds = Rect(0, 0, 100, 100)), listOf(
                wrapper, node("别的按钮", Rect(0, 52, 80, 80), clickable = true)))
            return buildScreenSnapshot(root, 100, 100, emptyList(), bindActions = true).elements.first()
        }
        fun label(clickable: Boolean = false) = node("图片", Rect(5, 8, 35, 26), clickable = clickable)
        val result = caption(tree(node(bounds = Rect(0, 0, 60, 40)), listOf(label())))
        assertEquals("图片", result.caption)
        assertEquals("", result.label)
        assertEquals(1, result.id)
        assertNull(caption().caption)
        assertNull(caption(label(), name = "保存").caption)
        assertNull(caption(label(clickable = true)).caption)
        assertNull(caption(label(), node("删除", Rect(5, 27, 45, 47))).caption)
        assertNull(caption(node("图片", Rect(70, 15, 98, 26))).caption)
        assertNull(caption(label().apply { contentDescription = "删除" }).caption)
        fun icon() = node(bounds = Rect(40, 8, 50, 26)).apply { isFocusable = true }
        assertEquals("图片", caption(icon(), label()).caption)
        assertNull(caption(icon().apply { isClickable = true }, label()).caption)
        assertNull(caption(icon(), label(), label()).caption)
    }

    @Test fun observationAndRecheckUseTheSameNodeTextWithMissingOrEmptyDescriptions() {
        for ((label, description, expected) in listOf(
            Triple(null, null, ""),
            Triple("打开", null, "打开"),
            Triple(null, "阅读器", "阅读器"),
            Triple("", "发送", " 发送"),
            Triple("打开", "", "打开 "),
            Triple("确定", "确认付款", "确定 确认付款"),
        )) {
            val item = node(label, Rect(0, 2, 50, 30), clickable = true).apply {
                contentDescription = description
                isEnabled = true
            }
            val root = tree(node(bounds = Rect(0, 0, 100, 100)), listOf(item))
            val button = buildScreenSnapshot(root, 100, 100, emptyList(), bindActions = true).elements.single()
            assertEquals(expected, item.automationText())
            assertEquals(expected, button.fullText)
            assertEquals(label?.takeIf { it.isNotEmpty() } ?: description.orEmpty(), button.label)
        }
    }

    @Test fun onlySystemResolverRowsBindAnAppAndItsActivityLabelTogether() {
        fun choice(
            pkg: String = "android",
            subtitle: String = "text2",
            interactive: Boolean = false,
            extra: Boolean = false,
        ): ScreenElement {
            val children = mutableListOf(
                node("example.reader", Rect(5, 20, 74, 30)).apply { viewIdResourceName = "android:id/text1" },
                node("Reader", Rect(5, 30, 74, 40), clickable = interactive)
                    .apply { viewIdResourceName = "android:id/$subtitle" },
            )
            if (extra) children += node("Other", Rect(5, 40, 74, 48))
            val row = tree(node(bounds = Rect(0, 0, 80, 50), clickable = true).apply {
                isEnabled = true
                isLongClickable = true
            }, children)
            val list = tree(node(bounds = Rect(0, 0, 100, 100)).apply {
                packageName = pkg
                viewIdResourceName = "android:id/resolver_list"
            }, listOf(row))
            return buildScreenSnapshot(list, 100, 100, emptyList(), bindActions = true)
                .elements.first { it.clickable }
        }
        assertEquals("example.reader\nReader", choice().caption)
        assertNull(choice(pkg = "example.app").caption)
        assertNull(choice(subtitle = "other").caption)
        assertNull(choice(interactive = true).caption)
        assertNull(choice(extra = true).caption)
    }

    private fun clockPage(
        time: String = "07:30:00",
        title: String = "添加闹钟",
        pixelData: String = "YQ==",
        activeRow: Boolean = false,
        enabled: Boolean = true,
        clockClass: String = "android.widget.TextView",
    ): ScreenObservation {
        val clock = node(time, Rect(0, 10, 100, 40)).apply { className = clockClass }
        val row = tree(node(bounds = Rect(0, 10, 100, 40), clickable = activeRow), listOf(clock))
        val button = node(title, Rect(0, 50, 100, 80), clickable = true).apply {
            isVisibleToUser = true
            isEnabled = enabled
        }
        val root = tree(node(bounds = Rect(0, 0, 100, 100)), listOf(row, button))
        val page = buildScreenSnapshot(root, 100, 100, listOf("确认支付"), bindActions = true)
        return ScreenObservation(1, page, PhoneAgentAccessibilityService.ScreenshotData(100, 100, pixelData),
            100, 100, ScreenTarget(3, "clock.app", false, 17))
    }

    @Test
    fun smartTapMayIgnoreAnUnrelatedBannerOnlyWhenTheSameButtonIsBound() {
        val before = clockPage("今日推荐 1", "图片")
        val after = clockPage("今日推荐 2", "图片", pixelData = "Yg==")
        val key = checkNotNull(before.snapshot?.fixedTaps?.get(2))
        val approved = tapButton.copy(tapKey = key)
        assertNotEquals(before.bindingKey, after.bindingKey)
        assertFalse(before.matchesAction(after, tapButton))
        assertTrue(before.matchesTree(after.snapshot, approved))
        assertTrue(before.matchesAction(after, approved))
        for (action in listOf(
            tapPoint.copy(tapKey = key), approved.copy(name = "longpress"),
            approved.copy(tapKey = "other"), approved.copy(fields = mapOf("id" to "1")),
            approved.copy(fields = mapOf("id" to "2", "element" to "[500,650]")),
        )) assertFalse(before.matchesAction(after, action))
        for (changed in listOf(
            clockPage(title = "删除"), clockPage(title = "确认支付"),
            clockPage(title = "图片", enabled = false),
            after.copy(target = checkNotNull(after.target).copy(window = 8)),
            after.copy(width = 99), after.copy(image = null), after.copy(snapshot = null),
        )) assertFalse(before.matchesAction(changed, approved))
    }

    @Test
    fun fixedButtonKeysExcludeRowsDuplicateLabelsOverlapsAndMovedControls() {
        fun button(label: String = "图片", y: Int = 10) =
            node(label, Rect(5, y, 65, y + 30), clickable = true).apply { isEnabled = true }
        fun keys(vararg items: AccessibilityNodeInfo): Map<Int, String> {
            val root = tree(node(bounds = Rect(0, 0, 100, 100)), items.toList())
            return buildScreenSnapshot(root, 100, 100, emptyList(), bindActions = true).fixedTaps
        }
        val first = checkNotNull(keys(button())[1])
        assertEquals(first, keys(button(), button("视频", 60))[1])
        assertNotEquals(first, keys(button(y = 11))[1])
        assertNotEquals(first, keys(button().apply { isSelected = true })[1])
        assertNotEquals(first, keys(button().apply { viewIdResourceName = "test:id/other" })[1])
        assertNotEquals(first, keys(node(bounds = null), button())[1])
        assertTrue(keys(button(), button(y = 60)).isEmpty())
        assertTrue(keys(button(), button("发送")).isEmpty())
        assertTrue(keys(button().apply { isCheckable = true }).isEmpty())
        assertTrue(keys(button().apply { contentDescription = "删除" }).isEmpty())
        val scroll = node(bounds = Rect(0, 0, 100, 100)).apply { isScrollable = true }
        assertTrue(keys(tree(scroll, listOf(button()))).isEmpty())
        val row = node(bounds = Rect(0, 0, 100, 100), clickable = true)
        assertTrue(keys(tree(row, listOf(button()))).isEmpty())
    }

    @Test
    fun rotatingContentKeepsAWindowButCannotAuthorizeTheNewButtonOrPixels() {
        val before = clockPage(time = "今日推荐 1", title = "城南面包店").copy(image = null)
        val updated = clockPage(time = "今日推荐 2", title = "城南面包店")
        val target = checkNotNull(before.target)
        assertTrue(before.windowKey.isNotBlank())
        assertEquals(before.windowKey, updated.windowKey)
        assertNotEquals(before.contentKey, updated.contentKey)
        assertFalse(before.matchesAction(updated, tapButton))
        assertFalse(before.matchesAction(updated, tapPoint))
        for (other in listOf(
            target.copy(window = 7), target.copy(taskId = 99), target.copy(packageName = "other.app"),
            target.copy(inputFocused = true, focusKey = "input"),
        )) {
            assertNotEquals(before.windowKey, before.copy(target = other).windowKey)
        }
        assertNotEquals(before.windowKey, before.copy(width = 101).windowKey)
        assertEquals("", before.copy(target = target.copy(window = -1)).windowKey)
        assertEquals("", before.copy(snapshot = null).windowKey)
        assertEquals("", clockPage(title = "确认支付").windowKey)
    }

    @Test
    fun aVirtualSemanticControlCanAcquireFreshPixelsButCoordinatesAndChangesCannot() {
        val fresh = clockPage()
        val before = fresh.copy(image = null)
        assertTrue(before.matchesAction(fresh, tapButton))
        assertFalse(before.matchesAction(fresh, tapPoint))
        assertFalse(before.matchesAction(clockPage(title = "新目标"), tapButton))
        assertFalse(before.matchesAction(clockPage(title = "确认支付"), tapButton))
        val primary = fresh.copy(target = checkNotNull(fresh.target).copy(taskId = null))
        assertFalse(primary.copy(image = null).matchesAction(primary, tapButton))
    }

    @Test
    fun `被动秒钟和无关帧变化保留按钮授权且不伪造操作进展`() {
        val before = clockPage()
        val tick = clockPage(time = "07:30:01", pixelData = "Yg==").copy(revision = 99)
        assertNotEquals(before.snapshot?.treeIdentity, tick.snapshot?.treeIdentity)
        assertNotEquals(before.snapshot?.elements, tick.snapshot?.elements)
        assertEquals(before.contentKey, tick.copy(image = null).contentKey)
        assertEquals(before.bindingKey, tick.bindingKey)
        assertTrue(before.matchesAction(tick, tapButton))
        assertTrue(before.copy(image = null).matchesAction(tick.copy(image = null), tapButton))
        assertFalse(before.matchesAction(tick, DeviceAction("tap", mapOf("id" to "1"))))
        assertFalse(before.matchesAction(tick.copy(image = null), tapButton))
    }

    @Test
    fun `真实闹钟值和可操作行的时间变化仍撤销授权`() {
        assertNotEquals(clockPage("07:30").bindingKey, clockPage("07:31").bindingKey)
        assertNotEquals(clockPage(activeRow = true).bindingKey, clockPage("07:30:01", activeRow = true).bindingKey)
        assertNotEquals(clockPage("余额 10").bindingKey, clockPage("余额 20").bindingKey)
        assertEquals(clockPage("07:30", clockClass = "android.widget.TextClock").bindingKey,
            clockPage("07:31", clockClass = "android.widget.TextClock").bindingKey)
        assertFalse(clockPage().matchesAction(clockPage(title = "删除闹钟"), tapButton))
        assertFalse(clockPage().matchesAction(clockPage(enabled = false), tapButton))
        val protected = clockPage(title = "确认支付")
        assertFalse(protected.matchesAction(protected, tapButton))
    }

    @Test
    fun `无控件锚点和坐标手势不能沿用旧截图`() {
        val before = clockPage()
        val animation = clockPage(pixelData = "Yg==")
        assertTrue(before.matchesAction(animation, tapButton))
        assertTrue(before.matchesAction(before, tapPoint))
        assertFalse(before.matchesAction(animation, tapPoint))
        assertFalse(before.matchesAction(animation, DeviceAction("swipe", emptyMap())))
        val unavailable = clockPage(enabled = false)
        assertNotEquals(unavailable.bindingKey, clockPage(enabled = false, pixelData = "Yg==").bindingKey)
        assertNotEquals(before.copy(snapshot = null).bindingKey, animation.copy(snapshot = null).bindingKey)
    }

    private val browse = DeviceAction("swipe", swipe = SwipePlan(50, 80, 50, 25, 400, ScrollDirection.DOWN))

    @Test fun browsingIgnoresOnlyIncidentalChangesOnTheSameSurface() {
        val before = clockPage()
        val tick = clockPage(time = "07:30:01", pixelData = "Yg==")
        assertTrue(before.matchesAction(tick, browse))
        assertTrue(before.matchesAction(tick.copy(image = null), browse))
        assertTrue(before.matchesTree(tick.snapshot, browse))
        val drag = browse.copy(swipe = browse.swipe!!.copy(scroll = null, durationMs = 2000))
        assertFalse(before.matchesAction(tick, drag))
        assertFalse(before.matchesAction(tick, tapPoint))
        assertFalse(before.matchesAction(tick.copy(width = 200), browse))
        assertFalse(before.matchesAction(tick.copy(target = tick.target!!.copy(window = 88)), browse))
        assertFalse(before.matchesAction(clockPage(title = "删除闹钟"), browse))
        assertFalse(before.matchesAction(clockPage(title = "确认支付"), browse))
        assertFalse(before.copy(snapshot = null).matchesAction(tick.copy(snapshot = null), browse))
    }

    @Test fun browsingBindsTheInnermostSupportedListAndRejectsReplacement() {
        val list = node(bounds = Rect(0, 0, 100, 100)).apply {
            className = "androidx.recyclerview.widget.RecyclerView"
            isEnabled = true
            isVisibleToUser = true
            isScrollable = true
            addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN)
        }
        val root = tree(node(bounds = Rect(0, 0, 100, 100)), listOf(list))
        val screen = buildScreenSnapshot(root, 100, 100, emptyList(), bindActions = true)
        val region = screen.scrollRegions.single()
        assertEquals(listOf(0), region.path)
        val plan = checkNotNull(browse.swipe)
        assertEquals(region, screen.scrollRegion(plan))
        assertEquals(null, screen.scrollRegion(plan.copy(scroll = ScrollDirection.UP)))
        val nested = region.copy(path = listOf(0,1), bounds = Rect(5,10,95,90))
        val both = screen.copy(scrollRegions = listOf(region, nested))
        assertEquals(nested, both.scrollRegion(plan))
        val original = clockPage().copy(snapshot = both)
        assertTrue(original.matchesAction(original.copy(snapshot = both.copy(actionIdentity = "new-rows"), image = null), browse))
        assertFalse(original.matchesAction(original.copy(snapshot = screen), browse))
        assertFalse(original.matchesAction(original.copy(snapshot = both.copy(protectedContent = true)), browse))
        list.className = "android.widget.NumberPicker"
        assertEquals(null, ScrollRegion.read(list, region.bounds, region.path))
    }

    @Test fun semanticScrollRechecksTheTargetAndSendsOnlyOneOperation() {
        val bounds = Rect(0, 0, 100, 100)
        val list = node(bounds = bounds).apply {
            className = "android.widget.ListView"
            packageName = "clock.app"
            isEnabled = true
            isVisibleToUser = true
            isScrollable = true
            addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
            addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN)
        }
        val root = tree(node(bounds = bounds).apply { packageName = "clock.app" }, listOf(list))
        val region = checkNotNull(ScrollRegion.read(list, bounds, listOf(0)))
        val target = ScreenTarget(root.windowId, "clock.app", false)
        val sent = mutableListOf<Int>()
        shadowOf(list).setOnPerformActionListener { id, _ -> sent.add(id) }
        assertEquals(DispatchResult.STALE, region.perform(null, target, ScrollDirection.DOWN) { true })
        assertEquals(DispatchResult.STALE, region.perform(root, target, ScrollDirection.DOWN) { false })
        assertEquals(DispatchResult.STALE, region.perform(root, target.copy(window = 99), ScrollDirection.DOWN) { true })
        assertEquals(DispatchResult.STALE, region.perform(root, target.copy(packageName = "other.app"), ScrollDirection.DOWN) { true })
        assertEquals(DispatchResult.UNSUPPORTED, region.perform(root, target, ScrollDirection.UP) { true })
        assertEquals(DispatchResult.DISPATCHED, region.perform(root, target, ScrollDirection.DOWN) { true })
        val replacement = node(bounds = bounds).apply { packageName = "clock.app" }
        val other = tree(node(bounds = bounds).apply { packageName = "clock.app" }, listOf(replacement))
        assertEquals(DispatchResult.STALE, region.perform(other, target, ScrollDirection.DOWN) { true })
        assertEquals(listOf(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id), sent)
    }

    @Suppress("DEPRECATION")
    @Test fun positionBindsTheSelectedGridAndConvertsIndicesOnlyAtTheAndroidBoundary() {
        val bounds = Rect(0, 0, 100, 100)
        val action = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_TO_POSITION
        val grid = node(bounds = bounds).apply {
            className = "android.widget.GridView"
            packageName = "example.grid"
            isEnabled = true
            isVisibleToUser = true
            collectionInfo = AccessibilityNodeInfo.CollectionInfo.obtain(60, 3, false)
            addAction(action)
        }
        fun row(top: Int, index: Int, label: String) = tree(node(bounds = Rect(0, top, 100, top + 10)).apply {
            isVisibleToUser = true
            collectionItemInfo = AccessibilityNodeInfo.CollectionItemInfo.obtain(index, 1, 1, 1, false)
        }, listOf(node(label, Rect(0, top, 100, top + 10)).apply { isVisibleToUser = true }))
        tree(grid, listOf(row(5, 3, "Visible"), row(120, 36, "Offscreen")))
        val root = tree(node(bounds = bounds).apply { packageName = "example.grid" }, listOf(grid))
        val screen = buildScreenSnapshot(root, 100, 100, emptyList(), bindActions = true)
        val region = screen.scrollRegions.single()
        val info = region.info(100, 100)
        assertTrue(info.canPosition)
        assertEquals(listOf(0, 0, 1000, 1000), info.bounds)
        assertEquals(60, info.rows)
        assertEquals(3, info.columns)
        assertTrue(info.visible.contains(VisibleListItem(4, 2, "Visible", 5)))
        assertFalse(info.visible.any { it.row == 37 || it.label == "Offscreen" })
        val plan = ListPlan(1, info.key, position = 37, column = 2)
        val target = ScreenTarget(root.windowId, "example.grid", false)
        val sent = mutableListOf<Triple<Int, Int, Int>>()
        shadowOf(grid).setOnPerformActionListener { id, args ->
            sent.add(Triple(id, args.getInt(AccessibilityNodeInfo.ACTION_ARGUMENT_ROW_INT, -1),
                args.getInt(AccessibilityNodeInfo.ACTION_ARGUMENT_COLUMN_INT, -1)))
        }
        assertEquals(region, screen.scrollRegion(plan))
        assertEquals(null, screen.scrollRegion(plan.copy(id = 2)))
        assertEquals(null, screen.scrollRegion(plan.copy(key = "changed")))
        for (invalid in listOf(plan.copy(position = 0), plan.copy(column = 4),
                plan.copy(position = 61), plan.copy(direction = ScrollDirection.DOWN))) {
            assertEquals(DispatchResult.INVALID_ARGUMENT, region.perform(root, target, invalid) { true })
        }
        assertEquals(DispatchResult.STALE, region.perform(root, target, plan) { false })
        assertEquals(DispatchResult.DISPATCHED, region.perform(root, target, plan) { true })
        assertEquals(listOf(Triple(action.id, 36, 1)), sent)
    }

    @Test fun aScrollEventMustBelongToThisWindowAndDirectionAfterTheGesture() {
        val target = ScreenTarget(12, "example.reader",false)
        val event = ScrollEvent(12, "example.reader", 51, 180)
        assertTrue(event.confirms(target,50,ScrollDirection.DOWN))
        assertFalse(event.confirms(target,51,ScrollDirection.DOWN))
        assertFalse(event.confirms(target.copy(window = 15),50,ScrollDirection.DOWN))
        assertFalse(event.confirms(target.copy(packageName = "overlay"),50,ScrollDirection.DOWN))
        assertFalse(event.confirms(target,50,ScrollDirection.UP))
        assertFalse(event.copy(deltaY = 0).confirms(target,50,ScrollDirection.DOWN))
        val receipt = ScrollReceipt(target, 50, ScrollDirection.DOWN, source = 123)
        receipt.record(event) { 456 }
        receipt.record(event) { null }
        assertFalse(receipt.confirmed)
        receipt.record(event) { 123 }
        assertTrue(receipt.confirmed)
    }

    @Test
    fun `窗口任务编辑框和屏幕尺寸都绑定到原观察`() {
        val before = clockPage()
        val target = requireNotNull(before.target)
        for (fresh in listOf(
            before.copy(target = null),
            before.copy(target = target.copy(packageName = "other.app")),
            before.copy(target = target.copy(window = 4)),
            before.copy(target = target.copy(taskId = 18)),
            before.copy(target = target.copy(inputFocused = true, focusKey = "editor")),
            before.copy(width = 120),
            before.copy(height = 120),
        )) assertFalse(before.matchesAction(fresh, tapButton))
        val editor = before.copy(target = target.copy(inputFocused = true, focusKey = "one"))
        val type = DeviceAction("type", mapOf("text" to "07:30"))
        assertFalse(editor.matchesAction(editor.copy(target = editor.target?.copy(focusKey = "two")), type))
    }

    @Test
    fun `确认绑定完整页面而非截断后的文本`() {
        fun page(checked: Boolean, suffix: String = ""): ScreenSnapshot {
            val toggle = node(bounds = Rect(0, 5, 10, 15), text = "提醒", clickable = true).apply {
                isCheckable = true
                @Suppress("DEPRECATION") // Test SDK 35 uses binary checkbox state.
                isChecked = checked
            }
            val long = node(bounds = Rect(0, 16, 10, 25), text = "a".repeat(SCREEN_TEXT_LIMIT) + suffix)
            val root = tree(node(bounds = Rect(0, 0, 100, 100)), listOf(toggle, long))
            return buildScreenSnapshot(root, 100, 100, listOf("确认支付"), bindActions = true)
        }
        val before = page(false)
        assertNotNull(before.treeIdentity)
        assertEquals(before.treeIdentity, page(false).treeIdentity)
        assertNotEquals(before.treeIdentity, page(true).treeIdentity)
        val hidden = page(false, "确认支付")
        assertEquals(before.elements.map { it.label }, hidden.elements.map { it.label })
        assertNotEquals(before.treeIdentity, hidden.treeIdentity)
        assertTrue(!before.protectedContent)
        assertTrue(hidden.protectedContent)
    }

    @Test
    fun ordinaryWordsContainingOtpAreNotProtectedCodePrompts() {
        val bounds = Rect(0, 0, 100, 100)
        fun isProtected(root: AccessibilityNodeInfo) =
            buildScreenSnapshot(root, 100, 100, AgentConfiguration.credentials, bindActions = true).protectedContent

        for (word in listOf("Hotpot", "HOTPOT RESTAURANT", "footprint", "Hot picks")) {
            assertFalse(word, isProtected(node(word, bounds)))
        }
        for (code in listOf("OTP", "输入otp", "Your OTP is 123456", "OTP123456", "TOTP", "otpCode", "sendOTPCode")) {
            assertTrue(code, isProtected(node(code, bounds)))
            assertTrue(code, isProtected(node(bounds = null).apply { hintText = code }))
            assertTrue(code, isProtected(node("Hotpot", bounds).apply { stateDescription = code }))
        }
        assertTrue(isProtected(node("Hotpot", bounds, password = true)))
    }

    @Test
    fun `根节点和输入提示也参与隐私检查`() {
        for (root in listOf(
            node("请输入验证码", null),
            node(bounds = null).apply { hintText = "验证码" },
            node(bounds = null).apply { stateDescription = "验证码已发送" },
        )) {
            val page = buildScreenSnapshot(root, 100, 100, listOf("验证码"), bindActions = true)
            assertTrue(page.protectedContent)
            assertTrue(page.elements.none { it.label.contains("验证码") })
        }
    }

    @Test
    fun `折叠布局节点保留交互与文本节点并编号`() {
        val root = tree(
            node(bounds = Rect(0, 0, 1080, 1920)),
            listOf(
                node(bounds = Rect(0, 200, 1080, 300), clickable = true),
                node(bounds = Rect(0, 400, 1080, 500), text = "你好世界"),
            ),
        )
        val snap = buildScreenSnapshot(root, 1080, 1920, emptyList())
        assertEquals(2, snap.elements.size)
        assertEquals("按钮", snap.elements[0].role)
        assertEquals("你好世界", snap.elements[1].label.take(4))
        assertEquals(listOf(1,2), snap.elements.map { it.id })
        assertEquals(snap.elements[1], snap.element(2))
    }

    @Test
    fun `相同坐标与内容的元素保持同一指纹与原始文字`() {
        fun makeRoot(label: String): AccessibilityNodeInfo = tree(
            node(bounds = Rect(0, 0, 1080, 1920)),
            listOf(node(bounds = Rect(0, 100, 800, 140), clickable = true, text = label)),
        )
        val first = buildScreenSnapshot(makeRoot("开始"), 1080, 1920, emptyList())
        assertEquals(1, first.elements.size)
        assertEquals("开始", first.element(1)?.label)
        val second = buildScreenSnapshot(makeRoot("开始"), 1080, 1920, emptyList())
        assertEquals(first.elements.single().fingerprint, second.elements.single().fingerprint)
        assertEquals("开始", second.element(1)?.label)
    }

    @Test
    fun `新增元素保留原文且不会混入渲染标记`() {
        val rootA = tree(node(bounds = Rect(0, 0, 1080, 1920)), emptyList())
        val snapA = buildScreenSnapshot(rootA, 1080, 1920, emptyList())
        val rootB = tree(
            node(bounds = Rect(0, 0, 1080, 1920)),
            listOf(node(bounds = Rect(0, 100, 500, 140), clickable = true, text = "新元素")),
        )
        val snapB = buildScreenSnapshot(rootB, 1080, 1920, emptyList())
        assertTrue(snapA.elements.isEmpty())
        assertEquals("新元素", snapB.element(1)?.label)
    }

    @Test
    fun `坐标变化fingerprint不同`() {
        fun root(top: Int): AccessibilityNodeInfo = tree(
            node(bounds = Rect(0, 0, 1080, 1920)),
            listOf(node(bounds = Rect(10, top, 200, top + 40), clickable = true, text = "开始")),
        )
        val snapA = buildScreenSnapshot(root(100), 1080, 1920, emptyList())
        val snapB = buildScreenSnapshot(root(101), 1080, 1920, emptyList())
        assertNotEquals(snapA.elements.single().fingerprint, snapB.elements.single().fingerprint)
    }

    @Test
    fun invisibleOrOffscreenNodesAreNotTargetsButStillProtectThePage() {
        val root = tree(node(bounds = Rect(0, 0, 120, 300)), listOf(
            node("验证码", Rect(0, 0, 20, 10)).apply { isVisibleToUser = false },
            node("屏幕之外", Rect(0, 500, 100, 514)),
            node("屏幕之内", Rect(0, 60, 100, 100)),
        ))
        val result = buildScreenSnapshot(root, 120, 300, listOf("验证码"), bindActions = true)
        assertTrue(result.protectedContent)
        assertEquals(listOf("屏幕之内"), result.elements.map { it.label })
    }

    @Test
    fun anEmptyTreeHasNoAddressableElements() {
        val snapshot = buildScreenSnapshot(null, 100, 100, emptyList())
        assertTrue(snapshot.elements.isEmpty())
        assertTrue(snapshot.poorTree)
        assertNull(snapshot.element(1))
    }

    @Test
    fun lateVisibleElementsRemainSearchableBeyondTheOldThreeThousandCharacterLimit() {
        val root = node(bounds = Rect(0, 0, 1080, 1920))
        for (i in 0 until 400) {
            shadowOf(root).addChild(node(bounds = Rect(0, i * 4, 1080, i * 4 + 3),
                clickable = true, text = "元素编号#$i 内容填充"))
        }
        val snap = buildScreenSnapshot(root, 1080, 1920, emptyList())
        assertEquals(400, snap.elements.size)
        assertEquals("元素编号#399 内容填充", snap.element(400)?.label)
        assertNull(snap.element(401))
    }
}
