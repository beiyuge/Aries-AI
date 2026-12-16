package com.ai.phoneagent.core.automation.alarm

import android.app.Application
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import com.ai.phoneagent.core.automation.buildScreenSnapshot
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import com.ai.phoneagent.automation.NativeRuntimeRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(NativeRuntimeRunner::class)
@Config(sdk = [35], application = Application::class)
class AlarmPickerTest {
    private fun node(text: String, x: Int, y: Int, height: Int = 44, width: Int = 90) =
        AccessibilityNodeInfo().apply {
            this.text = text
            className = "android.widget.TextView"
            packageName = "com.android.deskclock"
            isEnabled = true
            isVisibleToUser = true
            setBoundsInScreen(Rect(x - width / 2, y - height / 2, x + width / 2, y + height / 2))
        }
    private fun AccessibilityNodeInfo.add(child: AccessibilityNodeInfo) = shadowOf(this).addChild(child)
    private fun column(x: Int, center: Int, selected: Int?, values: List<String>): AccessibilityNodeInfo =
        node("", x, center, 320, 136).apply {
            className = "miuix.pickerwidget.widget.NumberPicker"
            isScrollable = true
            addAction(AccessibilityAction.ACTION_SCROLL_FORWARD)
            addAction(AccessibilityAction.ACTION_SCROLL_BACKWARD)
            for ((index, value) in values.withIndex()) {
                add(node(value, x, center + (index - (selected ?: 2)) * 67).apply {
                    isSelected = index == selected
                })
            }
        }

    private fun screen(
        hour: AccessibilityNodeInfo = column(312, 432, null, listOf("06", "07", "08", "09", "10")),
        minute: AccessibilityNodeInfo = column(477, 432, null, listOf("46", "47", "48", "49", "50")),
        period: AccessibilityNodeInfo? = column(130, 432, 0, listOf("上午", "下午")),
        label: String = "添加闹钟",
        repeat: String = "只响一次",
        extra: AccessibilityNodeInfo? = null,
        save: AccessibilityNodeInfo = button(),
    ) = buildScreenSnapshot(node("", 294, 640, 1280, 588).apply {
        add(node("08:49", 70, 30))
        add(node(label, 294, 120))
        add(node("23小时58分钟后响铃", 294, 151))
        add(node("时", 312, 243))
        add(node("分", 477, 243))
        // Deliberately reverse traversal and visual order.
        add(minute)
        period?.let { add(it) }
        add(hour)
        add(node(repeat, 480, 830))
        add(save)
        extra?.let { add(it) }
    }, 588, 1280, emptyList(), bindActions = true)

    private fun button() = node("确定", 534, 133).apply {
        isClickable = true
        addAction(AccessibilityAction.ACTION_CLICK)
    }

    @Test fun centerRowAndPeriodAreReadIndependentlyOfTheStatusClockAndCountdown() {
        val page = screen()
        assertTrue(page.scrollRegions.isEmpty())
        val picker = checkNotNull(page.alarmPicker)
        assertEquals(8, picker.info.hour.value)
        assertEquals(48, picker.info.minute.value)
        assertEquals(0, picker.info.period?.value)
        assertTrue(picker.info.canSaveOnce)
        assertEquals(477, picker.input("minute", "forward")?.node?.bounds?.centerX())
        assertEquals(312, picker.input("hour", "backward")?.node?.bounds?.centerX())
        assertEquals(130, picker.input("period", "forward")?.node?.bounds?.centerX())
        assertNull(picker.input("ringtone", "forward"))
        assertNull(picker.input("minute", "left"))
    }

    @Test fun evenAFirstReadRejectsACachedWheelOrRowThatCannotBeRefreshed() {
        val stale = column(477, 432, null, listOf("46", "47", "48", "49", "50"))
        shadowOf(stale).setRefreshReturnValue(false)
        assertNull(screen(minute = stale).alarmPicker)
        val center = node("48", 477, 432)
        shadowOf(center).setRefreshReturnValue(false)
        val minute = column(477, 432, null, emptyList()).apply {
            for (i in -2..2) add(if (i == 0) center else node((48 + i).toString(), 477, 432 + i * 67))
        }
        assertNull(screen(minute = minute).alarmPicker)
        val unrelated = node("备注", 200, 900)
        shadowOf(unrelated).setRefreshReturnValue(false)
        assertEquals(48, screen(extra = unrelated).alarmPicker?.minute?.value)
    }

    @Test fun cacheRefreshIsBoundToTheOriginalWheelSubtreesAndWindow() {
        val picker = checkNotNull(screen().alarmPicker)
        for (column in listOf(picker.hour, picker.minute, checkNotNull(picker.period))) {
            val node = column.node
            assertTrue(picker.needsRefresh(node.window, node.path))
            assertTrue(picker.needsRefresh(node.window, node.path + listOf(2, 0)))
            assertFalse(picker.needsRefresh(node.window + 1, node.path))
            assertFalse(picker.needsRefresh(node.window, node.path.dropLast(1)))
        }
        val save = checkNotNull(picker.saveOnce).node
        assertFalse(picker.needsRefresh(save.window, save.path))
    }

    @Test fun twoColumn24HourFormatAndAnExplicitNumberPickerInputAreSupported() {
        val hour = column(312,432,null,emptyList()).apply {
            viewIdResourceName = "android:id/hour"
            add(node("20时",312,432).apply { isEditable = true })
        }
        val picker = checkNotNull(screen(hour = hour, period = null).alarmPicker)
        assertNull(picker.info.period)
        assertEquals(20, picker.info.hour.value)
        val occurrence = LocalDateTime.of(2026,12,16,20,48)
        val review = ReviewedAlarm("clock", picker.info.key, occurrence) { true }
        assertTrue(review.validNow(occurrence.minusSeconds(1)))
        assertFalse(review.validNow(occurrence))
        assertTrue(review.matches(picker.info))
        assertFalse(review.matches(picker.info.copy(key = "other")))
        assertFalse(ReviewedAlarm("clock", picker.info.key, occurrence) { false }.validNow(occurrence.minusMinutes(1)))
    }

    @Test fun timePeriodToggleAndAnUnlabelledSaveIconNeedUnambiguousActions() {
        val toggle = node("PM", 130,432).apply {
            className = "android.widget.Button"
            isClickable = true
            addAction(AccessibilityAction.ACTION_CLICK)
        }
        val icon = button().apply {
            text = ""
            viewIdResourceName = "com.android.deskclock:id/action_save"
        }
        val picker = checkNotNull(screen(period = toggle, save = icon).alarmPicker)
        assertTrue(picker.info.canSaveOnce)
        assertEquals(1, picker.info.period?.value)
        assertEquals(AccessibilityAction.ACTION_CLICK.id, picker.input("period","backward")?.action)
        assertNull(picker.input("period","forward"))
        icon.text = "取消"
        assertNull(checkNotNull(screen(save = icon).alarmPicker).saveOnce)
    }

    @Test fun anonymousListsUseTheHeadingAndOneMeasuredRowInsteadOfAPageAction() {
        val minute = column(477, 432, null, listOf("46", "47", "48", "49", "50")).apply {
            className = "android.widget.ListView"
        }
        val picker = checkNotNull(screen(minute = minute).alarmPicker)
        assertEquals(48, picker.info.minute.value)
        val input = checkNotNull(picker.input("minute", "forward"))
        assertNull(input.action)
        val plan = checkNotNull(input.drag)
        assertEquals(477, plan.startX)
        assertEquals(499, plan.startY)
        assertEquals(432, plan.endY)
        val wrong = column(477, 432, null, listOf("38", "43", "48", "53", "58")).apply {
            className = "android.view.View"
        }
        assertNull(screen(minute = wrong).alarmPicker)
    }

    @Test fun aMissingOrAmbiguousSelectionIsNeverSaved() {
        assertNull(screen(label = "倒计时").alarmPicker)
        assertNull(screen(extra = node("password",120,800).apply { isPassword = true }).alarmPicker)
        assertNull(screen(period = column(130,432, null,listOf("上午", "下午"))).alarmPicker)
        assertNull(screen(period = column(130,432,0,listOf("上午","下午")).apply { text = "下午" }).alarmPicker)
        assertNull(screen(hour = column(312,432,0,listOf("19"))).alarmPicker)
        assertNull(screen(minute = column(477,432,0,listOf("60"))).alarmPicker)
        assertNull(screen(extra = column(45,432,0,listOf("01"))).alarmPicker)
        assertNull(checkNotNull(screen(label = "编辑闹钟").alarmPicker).saveOnce)
        assertNull(checkNotNull(screen(repeat = "每天").alarmPicker).saveOnce)
        assertNull(checkNotNull(screen(extra = button()).alarmPicker).saveOnce)
    }
}
