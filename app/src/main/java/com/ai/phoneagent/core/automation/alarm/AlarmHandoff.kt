package com.ai.phoneagent.core.automation.alarm

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import com.ai.phoneagent.R
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The clock app has no completion callback. A successful handoff is all we can report. */
data class AlarmHandoff(val sent: Boolean, val message: String)

internal val alarmDisplayFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("M月d日 HH:mm", Locale.CHINA)

/** Separating launch from preparation lets device tests capture the exact intent without opening a clock. */
internal fun sendAlarm(
    request: AlarmRequest,
    occurrence: LocalDateTime,
    now: LocalDateTime,
    context: Context,
    launch: (Intent) -> Unit,
): AlarmHandoff {
    // The clock only receives HH:mm. Do not send it if a delayed launch would
    // turn an approved alarm into one for a different date.
    val time = occurrence.toLocalTime()
    if (request.nextOccurrence(time, now) != occurrence) {
        return AlarmHandoff(false, context.getString(R.string.alarm_date_unavailable))
    }
    val intent = Intent(AlarmClock.ACTION_SET_ALARM)
        .putExtra(AlarmClock.EXTRA_HOUR, time.hour)
        .putExtra(AlarmClock.EXTRA_MINUTES, time.minute)
        .putExtra(AlarmClock.EXTRA_SKIP_UI, true)

    return try {
        launch(intent)
        AlarmHandoff(true, context.getString(R.string.alarm_handed_off, occurrence.format(alarmDisplayFormat)))
    } catch (_: ActivityNotFoundException) {
        AlarmHandoff(false, context.getString(R.string.alarm_clock_missing))
    } catch (_: SecurityException) {
        AlarmHandoff(false, context.getString(R.string.alarm_clock_denied))
    } catch (_: RuntimeException) {
        // An OEM clock can throw after accepting the intent. Do not retry an uncertain write.
        AlarmHandoff(false, context.getString(R.string.alarm_clock_unknown))
    }
}
