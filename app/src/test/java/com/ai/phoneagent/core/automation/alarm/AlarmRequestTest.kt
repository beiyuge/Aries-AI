package com.ai.phoneagent.core.automation.alarm

import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AlarmRequestTest {
    private val today = LocalDate.of(2026, 12, 31)

    @Test
    fun anOpenReviewCannotMoveTheAlarmAcrossMidnightWithoutAnotherConfirmation() {
        val request = requireNotNull(AlarmRequest.parse("定个闹钟", today))
        val before = today.atTime(23, 57)
        val review = AlarmReview(request, "2358", before)
        assertEquals(before.plusMinutes(1), review.confirmedOccurrence(before))
        val atAlarm = before.plusMinutes(1)
        assertNull(review.confirmedOccurrence(atAlarm))
        assertEquals(atAlarm.plusDays(1), AlarmReview(request, "23:58", atAlarm).confirmedOccurrence(atAlarm))
        assertNull(AlarmReview(request, "2400", before).confirmedOccurrence(before))
        val dated = requireNotNull(AlarmRequest.parse("今天定个闹钟", today))
        assertNull(AlarmReview(dated, "2358", atAlarm).confirmedOccurrence(atAlarm))
    }

    @Test
    fun missingTimeNeedsUserInputRatherThanGuessing() {
        for (command in listOf("定个闹钟", "给我设个闹钟吧", "请帮我订一个闹铃！", "设置闹钟", "添加闹钟")) {
            val request = AlarmRequest.parse(command, today)
            assertNotNull(command, request)
            assertNull(request!!.initialTime)
            assertNull(request.date)
        }
        val dated = checkNotNull(AlarmRequest.parse("明天定个闹钟", today))
        assertNull(dated.initialTime)
        assertEquals(today.plusDays(1), dated.date)
    }

    @Test
    fun extractsDayAndTimeAcrossNaturalChineseOrders() {
        for (command in listOf(
            "帮我定个明天早上七点半的闹钟",
            "明天早上定个七点半的闹钟",
            "明早七点三十分设个闹钟",
            "设置闹钟，明天 ７：３０",
            "给我定一个明天 07:30 的闹钟。",
            "帮我设置一个闹钟，时间是明早7点半",
            "在时钟里定一下明天早上七点三十的闹钟",
            "帮我用系统时钟设个闹钟，时间：明早07:30",
        )) {
            val request = checkNotNull(AlarmRequest.parse(command, today)) { command }
            assertEquals(command, LocalTime.of(7, 30), request.initialTime)
            assertEquals(command, today.plusDays(1), request.date)
        }
        // Existing home-screen suggestion.
        val suggested = checkNotNull(AlarmRequest.parse("帮我设置明天 8 点闹钟", today))
        assertEquals(LocalTime.of(8, 0), suggested.initialTime)
        assertEquals(today.plusDays(1), suggested.date)
    }

    @Test
    fun screenTasksBindOnlyAnExplicitNewAlarmAfterOpeningTheClock() {
        for (goal in listOf("帮我打开时钟，然后定个晚上7点50分的闹钟", "进入系统时钟并设置闹钟19:50",
                "打开闹钟，帮我设个晚上七点五十的闹钟")) {
            assertNull(goal, AlarmRequest.parse(goal, today))
            assertEquals(goal, LocalTime.of(19, 50), AlarmRequest.forEditor(goal, today)?.initialTime)
        }
        for (goal in listOf("打开时钟", "打开时钟查看7点的闹钟", "打开时钟取消七点的闹钟",
                "打开时钟，定一个闹钟", "打开时钟设置闹钟07:00但不要保存", "打开时钟并设置每天早晨7点的闹钟")) {
            assertNull(goal, AlarmRequest.forEditor(goal, today))
        }
    }

    @Test
    fun convertsPeriodsAndChineseNumeralsWithoutDroppingMinutes() {
        val cases = mapOf(
            "定闹钟 00:00" to "00:00",
            "设个零点零五分的闹钟" to "00:05",
            "定一个上午十点一刻的闹钟" to "10:15",
            "定闹钟，中午十二点" to "12:00",
            "设定中午一点钟的闹钟" to "13:00",
            "设置闹钟下午两点三刻" to "14:45",
            "今天晚上八点十分设个闹钟" to "20:10",
            "定个今晚七点的闹钟" to "19:00",
            "帮我定个二十三点五十九分的闹钟" to "23:59",
        )
        for ((command, time) in cases) {
            assertEquals(command, LocalTime.parse(time), AlarmRequest.parse(command, today)?.initialTime)
        }
    }

    @Test
    fun neverConvertsAnotherTaskOrInvalidTimeToANewAlarm() {
        val unsupported = listOf(
            "设置下一个闹钟", "在时钟里不要设闹钟", "用时钟设每天早上七点的闹钟", "帮我定个闹钟，时间是七点和八点",
            "取消定闹钟", "删除七点闹钟", "关闭明天的闹钟", "把闹钟改为七点",
            "不要定个闹钟", "如何定个闹钟", "帮我定个闹钟？", "查询闹钟", "打开闹钟",
            "每天定个闹钟", "定个每周二七点的闹钟", "定个工作日闹钟", "定个明天的提醒",
            "定个闹钟再发消息", "定个闹钟，提醒我开会", "定个七点和八点的闹钟",
            "定个闹钟七点，然后关闭闹钟", "定个七点的闹钟八点", "明天定个今天的闹钟",
            "定个十分钟后的闹钟", "设置闹钟25:00", "定个零点六十分的闹钟", "定个早上19点的闹钟",
            "设定闹钟07:65", "定个闹钟07:3", "定个闹钟-1:00", "闹钟", "",
        )
        for (command in unsupported) assertNull(command, AlarmRequest.parse(command, today))
    }

    @Test
    fun validatesNumericAndPastedTimesWithoutRoundingOrTruncating() {
        for (input in listOf("730", "0730", "7:30", "07：30")) {
            assertEquals(LocalTime.of(7, 30), parseAlarmInput(input))
        }
        for (invalid in listOf("", "7", "73", "7:3", "07300", "0075", "2400", "123:00", "-2:55")) {
            assertNull(invalid, parseAlarmInput(invalid))
        }
    }

    @Test
    fun nextOccurrenceCannotOverrideTheDayOrMoveAPastAlarmToAnotherDay() {
        val morning = today.atTime(6, 0)
        val evening = today.atTime(20, 0)
        val seven = LocalTime.of(7, 0)
        val nextDay = today.plusDays(1).atTime(seven)
        val tomorrow = checkNotNull(AlarmRequest.parse("明早七点设个闹钟", today))
        assertNull(tomorrow.nextOccurrence(seven, morning))
        assertEquals(nextDay, tomorrow.nextOccurrence(seven, evening))
        assertNull(tomorrow.nextOccurrence(seven, nextDay.plusMinutes(1)))
        val sameDay = checkNotNull(AlarmRequest.parse("今天定个闹钟", today))
        assertEquals(today.atTime(seven), sameDay.nextOccurrence(seven, morning))
        assertNull(sameDay.nextOccurrence(seven, evening))
        assertNull(sameDay.nextOccurrence(seven.plusSeconds(1), morning))
        val unspecified = checkNotNull(AlarmRequest.parse("定个闹钟", today))
        assertEquals(nextDay, unspecified.nextOccurrence(seven, today.atTime(seven)))
    }
}
