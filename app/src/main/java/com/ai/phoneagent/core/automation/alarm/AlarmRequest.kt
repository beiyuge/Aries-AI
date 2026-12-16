package com.ai.phoneagent.core.automation.alarm

import android.app.Activity
import com.ai.phoneagent.automation.NativeAgent
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.text.Normalizer
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * An explicit, one-off alarm. Missing times stay unset until the person chooses one.
 * A supplied day is fixed when parsing, even if the confirmation crosses midnight.
 */
class AlarmRequest private constructor(
    val initialTime: LocalTime?,
    val date: LocalDate?,
    internal val verifyList: Boolean = false,
) {
    @Serializable private data class Clock(val hour: Int, val minute: Int)
    @Serializable private data class Parsed(val day: Int?, val time: Clock?, val verifyList: Boolean)

    companion object {
        internal fun forEditor(goal: String, today: LocalDate = LocalDate.now()) =
            fromGoal(goal, today, editor = true)

        fun parse(instruction: String, today: LocalDate = LocalDate.now()) =
            fromGoal(instruction, today, editor = false)

        // Keep calendar arithmetic local to the device. The Rust grammar accepts
        // a complete creation request or returns no match; it never picks a date.
        private fun fromGoal(goal: String, today: LocalDate, editor: Boolean): AlarmRequest? {
            if (goal.length > (if (editor) 128 else 96) || '闹' !in goal) return null
            val normalized = Normalizer.normalize(goal, Normalizer.Form.NFKC)
            val wire = NativeAgent.parseAlarm(normalized, editor) ?: return null
            val parsed = Json.decodeFromString<Parsed>(wire)
            val date = parsed.day?.let { today.plusDays(it.toLong()) }
            return AlarmRequest(parsed.time?.let { LocalTime.of(it.hour, it.minute) }, date, parsed.verifyList)
        }
    }

    /** ACTION_SET_ALARM can represent the next occurrence only, unless it repeats on weekdays. */
    internal fun nextOccurrence(time: LocalTime, now: LocalDateTime): LocalDateTime? {
        if (time.second != 0 || time.nano != 0) return null
        val today = now.toLocalDate()
        val next = if (time.isAfter(now.toLocalTime())) today else today.plusDays(1)
        if (date != null && next != date) return null
        return next.atTime(time)
    }

    internal fun handoff(activity: Activity, occurrence: LocalDateTime): AlarmHandoff =
        sendAlarm(this, occurrence, LocalDateTime.now(), activity, activity::startActivity)
}

private val numericInput = Regex("([0-9]{1,2}):?([0-9]{2})")

/** Accept the numeric keypad's 730/0730 as well as a pasted 07:30. Never truncate invalid input. */
internal fun parseAlarmInput(input: String): LocalTime? {
    val (hour, minute) = numericInput.matchEntire(input.trim().replace('：', ':'))?.destructured ?: return null
    if (hour.toInt() > 23 || minute.toInt() > 59) return null
    return LocalTime.of(hour.toInt(), minute.toInt())
}
