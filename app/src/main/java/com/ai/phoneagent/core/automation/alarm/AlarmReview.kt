package com.ai.phoneagent.core.automation.alarm

import android.content.Context
import com.ai.phoneagent.R
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private val digits = DateTimeFormatter.ofPattern("HHmm", Locale.ROOT)
internal val AlarmRequest.initialText: String get() = initialTime?.format(digits).orEmpty()
internal val AlarmRequest.title: Int get() =
    if (initialTime == null) R.string.alarm_ask_time else R.string.alarm_confirm_time

/** One preview for the in-app dialog and the floating card. Revalidate its date on submission. */
internal class AlarmReview(
    private val request: AlarmRequest,
    val input: String,
    now: LocalDateTime = LocalDateTime.now(),
) {
    private val time = parseAlarmInput(input)
    private val occurrence = time?.let { request.nextOccurrence(it, now) }
    val valid = occurrence != null
    val invalid = !valid && input.length >= 3

    fun description(context: Context): String = when {
        time == null -> context.getString(if (invalid) R.string.alarm_invalid_time else R.string.alarm_time_hint)
        occurrence == null -> context.getString(R.string.alarm_date_unavailable)
        else -> context.getString(R.string.alarm_preview, occurrence.format(alarmDisplayFormat))
    }

    fun confirmedOccurrence(now: LocalDateTime = LocalDateTime.now()) =
        occurrence?.takeIf { request.nextOccurrence(it.toLocalTime(), now) == it }
}
