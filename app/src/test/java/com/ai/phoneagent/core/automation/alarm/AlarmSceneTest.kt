package com.ai.phoneagent.core.automation.alarm

import com.ai.phoneagent.R
import com.ai.phoneagent.core.automation.DeviceCapabilities
import com.ai.phoneagent.core.automation.ExecutionPlan
import com.ai.phoneagent.core.automation.ScreenElement
import com.ai.phoneagent.core.automation.ScreenSnapshot
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class AlarmSceneTest {
    private val instruction = "打开手机的时钟应用，进入闹钟页面，新建一个闹钟，时间设置为明天上午10点，重复方式设为仅一次（不重复），保存后返回闹钟列表并确认该闹钟已创建"
    private val now = LocalDateTime.of(2026, 12, 31, 11, 37)
    private val goal = ClockGoal("system.clock", now.plusDays(1).withHour(10).withMinute(0), verifyList = true)
    private val ready = DeviceCapabilities(true, true, false, false)

    @Test fun exactInstructionAt1137IsBoundToTomorrowNotAnUnrelatedAlarmHandoff() {
        assertNull(AlarmRequest.parse(instruction, now.toLocalDate()))
        val plan = ExecutionPlan.resolve(instruction, now = now) { ready } as ExecutionPlan.Screen
        val alarm = checkNotNull(plan.editor)
        assertTrue(alarm.verifyList)
        assertEquals(LocalTime.of(10, 0), alarm.initialTime)
        assertEquals(goal.occurrence, alarm.nextOccurrence(checkNotNull(alarm.initialTime), now))
        assertEquals(
            ExecutionPlan.Unavailable(R.string.alarm_wrong_occurrence),
            ExecutionPlan.resolve(instruction, now = now.withHour(8)) { error("must not touch device") },
        )
    }

    @Test fun datesEditsRecurringAlarmsAndExtraOperationsAreNotOneTimeCreations() {
        for (other in listOf(
            "不要$instruction",
            instruction.replace("新建", "编辑"),
            instruction.replace("明天", "后天"),
            instruction.replace("仅一次（不重复）", "每天"),
            instruction.replace("10点", "25点"),
            instruction.replace("保存后", "不要保存后"),
            "$instruction，再删除原有闹钟",
        )) assertNull(other, AlarmRequest.forEditor(other, now.toLocalDate()))
    }

    private fun cell(
        text: String, vararg path: Int, checked: Boolean? = null, click: Boolean = false, id: Int = 4,
    ) = ScreenElement(
        id, text, "button", text, "fixture", null, click, false, false, false, checked != null, false,
        null, null, actionAnchor = click, nodePath = path.toList(), checked = checked,
    )
    private val title = cell("闹钟", 0)
    private val add = cell("添加闹钟", 1, click = true, id = 7)
    private fun scene(vararg rows: ScreenElement) = ScreenSnapshot(
        "frame", null, "", rows.toList(), emptySet(), false, 0,
    ).alarmScene(goal)

    @Test fun editorAndAddButtonHaveDifferentRolesAndAmbiguityNeverChoosesAnId() {
        assertEquals("7", scene(title, add)["addId"].toString())
        assertTrue(scene(cell("添加闹钟", 0), cell("保存", 1, click = true)).getValue("editor").jsonPrimitive.boolean)
        assertNull(scene(title, add, add.copy(id = 8))["addId"])
        assertNull(scene(title, add.copy(visible = false))["addId"])
        assertEquals("5", scene(cell("闹钟", 2, click = true, id = 5))["tabId"].toString())
    }

    @Test fun onlyTheMatchingEnabledNonRecurringRowCanVerifyASave() {
        val time = cell("上午 10:00", 2, 0, 0)
        val repeat = cell("只响一次", 2, 0, 1)
        val toggle = cell("闹钟开关", 2, 0, 2, checked = true)
        fun verified(vararg rows: ScreenElement) = scene(title, add, *rows).getValue("verified").jsonPrimitive.boolean
        assertTrue(verified(time, repeat, toggle))
        assertTrue(verified(cell("10:00 AM 不重复", 2, checked = true)))
        assertFalse(verified(cell("10:00 PM 不重复", 2, checked = true)))
        assertFalse(verified(time, repeat, toggle.copy(checked = false)))
        assertFalse(verified(time, repeat, cell("开关", 2, 1, 0, checked = true)))
        assertFalse(verified(time, toggle, cell("每周五", 2, 0, 4)))
        assertFalse(verified(time, repeat, toggle, cell("每天", 2, 0, 4)))
        assertFalse(verified(cell("10:00:59", 2, checked = true)))
        assertFalse(verified(cell("110:00 不重复", 2, checked = true)))
        assertFalse(verified(cell("10:00 后响铃 不重复", 2, checked = true)))
        assertFalse(verified(cell("10:00 只响一次", 2)))
    }
}
