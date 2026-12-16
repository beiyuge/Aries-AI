package com.ai.phoneagent.core.automation.alarm

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.AlarmClock
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.runtime.mutableStateOf
import androidx.fragment.app.FragmentActivity
import com.ai.phoneagent.automation.HomeCommand
import com.ai.phoneagent.ui.automation.AutomationDialogs
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ai.phoneagent.R
import com.ai.phoneagent.core.designsystem.theme.AriesMaterialTheme
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** All clock launches are intercepted in-process. Never create an actual alarm on the test device. */
@RunWith(AndroidJUnit4::class)
class AlarmDialogDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<FragmentActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun bareCommandRequiresATimeAndOneConfirmationThenSendsOnlyClockExtras() {
        assertEquals(
            PackageManager.PERMISSION_GRANTED,
            context.checkSelfPermission("com.android.alarm.permission.SET_ALARM"),
        )
        val request = checkNotNull(AlarmRequest.parse("定个闹钟"))
        val prompt = AlarmPrompt(request)
        val captured = mutableListOf<Intent>()
        var result: AlarmHandoff? = null
        val shown = mutableStateOf<AlarmPrompt?>(prompt)
        compose.setContent {
            AriesMaterialTheme {
                AutomationDialogs(shown.value)
                LaunchedEffect(prompt) {
                    val occurrence = checkNotNull(prompt.await())
                    shown.value = null
                    check(prompt.awaitDismissal())
                    result = sendAlarm(request, occurrence, LocalDateTime.now(), context) { captured += it }
                }
            }
        }
        val editor = FlutterAlarmDriver(compose.activity)
        val initial = editor.painted("")
        assertEquals(context.getString(R.string.alarm_ask_time), initial.alarm!!.title)
        assertFalse(initial.alarm.valid)
        assertTrue(editor.submit(initial, HomeCommand.ALARM_TIME, "2561"))
        val invalid = editor.painted("2561")
        assertFalse(invalid.alarm!!.valid)
        assertFalse(editor.submit(invalid, HomeCommand.CONFIRM_ALARM))
        assertTrue(editor.submit(invalid, HomeCommand.ALARM_TIME, "0730"))
        val valid = editor.painted("0730")
        assertTrue(valid.alarm!!.valid && valid.alarm.description.contains("07:30"))
        compose.runOnIdle { assertTrue(captured.isEmpty()) }
        assertTrue(editor.submit(valid, HomeCommand.CONFIRM_ALARM))
        assertFalse(editor.submit(valid, HomeCommand.CONFIRM_ALARM))
        compose.waitUntil(30_000) { result != null }
        compose.runOnIdle {
            val intent = captured.single()
            assertEquals(AlarmClock.ACTION_SET_ALARM, intent.action)
            assertEquals(
                setOf(AlarmClock.EXTRA_HOUR, AlarmClock.EXTRA_MINUTES, AlarmClock.EXTRA_SKIP_UI),
                intent.extras?.keySet(),
            )
            assertEquals(7, intent.getIntExtra(AlarmClock.EXTRA_HOUR, -1))
            assertEquals(30, intent.getIntExtra(AlarmClock.EXTRA_MINUTES, -1))
            assertTrue(intent.getBooleanExtra(AlarmClock.EXTRA_SKIP_UI, false))
            assertTrue(checkNotNull(result).sent)
            assertTrue(checkNotNull(result).message.contains("07:30"))
        }
    }

    @Test
    fun cancellingAPrefilledAlarmDoesNotDispatch() {
        val request = checkNotNull(AlarmRequest.parse("帮我定个晚上七点半的闹钟"))
        val prompt = AlarmPrompt(request)
        var dismissed = false
        compose.setContent {
            AriesMaterialTheme {
                AutomationDialogs(prompt)
                LaunchedEffect(prompt) { dismissed = prompt.await() == null }
            }
        }
        val editor = FlutterAlarmDriver(compose.activity)
        val frame = editor.painted()
        assertTrue(frame.alarm!!.description.contains("19:30"))
        assertTrue(editor.submit(frame, HomeCommand.DISMISS_ALARM))
        compose.runOnIdle { assertTrue(dismissed) }
    }

    @Test
    fun dismissalCrossingTheApprovedMinuteCannotScheduleTomorrowInstead() {
        val approved = LocalDateTime.of(2026, 12, 31, 23, 59)
        val request = checkNotNull(AlarmRequest.parse("定个闹钟", approved.toLocalDate()))
        val result = sendAlarm(request, approved, approved.plusSeconds(1), context) {
            error("The clock would save an unapproved alarm for next year")
        }
        assertFalse(result.sent)
        assertEquals(context.getString(R.string.alarm_date_unavailable), result.message)
    }

    @Test
    fun unsupportedDatesAndClockFailuresNeverRetryOrClaimSuccess() {
        val now = LocalDateTime.of(2026, 12, 15, 6, 0)
        val seven = now.withHour(7)
        val tomorrow = checkNotNull(AlarmRequest.parse("明早七点定个闹钟", now.toLocalDate()))
        val incompatible = sendAlarm(tomorrow, seven, now, context) { error("Would ring today") }
        assertFalse(incompatible.sent)
        assertEquals(context.getString(R.string.alarm_date_unavailable), incompatible.message)
        val request = checkNotNull(AlarmRequest.parse("定个闹钟"))
        for ((failure, message) in listOf(
            ActivityNotFoundException() to R.string.alarm_clock_missing,
            SecurityException() to R.string.alarm_clock_denied,
            IllegalStateException() to R.string.alarm_clock_unknown,
        )) {
            var attempts = 0
            val result = sendAlarm(request, seven, now, context) {
                attempts++
                throw failure
            }
            assertEquals(1, attempts)
            assertFalse(result.sent)
            assertEquals(context.getString(message), result.message)
        }
    }
}
