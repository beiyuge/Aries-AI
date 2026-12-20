package com.ai.phoneagent.core.automation.alarm

import com.ai.phoneagent.R
import com.ai.phoneagent.core.automation.DeviceCapabilities
import com.ai.phoneagent.core.automation.ExecutionPlan
import com.ai.phoneagent.core.automation.ScreenElement
import com.ai.phoneagent.core.automation.ScreenSnapshot
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.serialization.json.jsonObject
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
        assertTrue(ExecutionPlan.offlineAlarm(instruction))
        val plan = ExecutionPlan.resolve(instruction, now = now) { ready } as ExecutionPlan.Screen
        assertFalse(plan.modelRequired)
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
        id, text, "button", text, null, click, false, false, false, checked != null, false,
        null, true, actionAnchor = click, nodePath = path.toList(), checked = checked,
    )
    @Test fun exportsOnlyVisibleNonSecretCellsAndPreservesRowIdentity() {
        val rows = listOf(
            cell("上午 １０：００", 2, 0, 0),
            cell("只响一次", 2, 0, 1),
            cell("闹钟开关", 2, 0, 2, checked = true),
            cell("修改闹钟", 3, click = true).copy(visible = false),
            cell("private", 4).copy(password = true),
            cell("添加闹钟", 1, click = true, id = 7).copy(viewId = "clock:id/add_alarm"),
        )
        val cells = ScreenSnapshot(rows).alarmCells()
        assertEquals(4, cells.size)
        assertEquals("上午 10:00", cells[0].jsonObject.getValue("text").jsonPrimitive.content)
        assertEquals("[2,0,2]", cells[2].jsonObject["path"].toString())
        assertEquals("true", cells[2].jsonObject["checked"].toString())
        assertEquals("7", cells[3].jsonObject["id"].toString())
        assertEquals("add_alarm", cells[3].jsonObject.getValue("resource").jsonPrimitive.content)
        assertEquals("true", cells[3].jsonObject["anchor"].toString())
        assertFalse(cells.toString().contains("verified"))
        assertFalse(cells.toString().contains("private"))
    }
}
