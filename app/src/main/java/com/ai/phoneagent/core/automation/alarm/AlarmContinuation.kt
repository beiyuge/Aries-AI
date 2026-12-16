package com.ai.phoneagent.core.automation.alarm

import android.app.Activity
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.provider.AlarmClock
import com.ai.phoneagent.PhoneAgentAccessibilityService
import com.ai.phoneagent.core.automation.automationDisplaySize
import com.ai.phoneagent.core.automation.buildScreenSnapshot
import com.ai.phoneagent.core.config.AgentConfiguration
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal fun Context.systemClockPackage(): String? = try {
    val intent = Intent(AlarmClock.ACTION_SET_ALARM)
    val handler = intent.resolveActivityInfo(packageManager, PackageManager.MATCH_DEFAULT_ONLY)
    handler?.takeIf { it.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0 &&
        it.packageName != "android" && it.packageName != packageName }?.packageName
} catch (_: RuntimeException) {
    null
}

/** A parsed goal is a hint for the clock editor, never authorization to press Save. */
internal data class ClockGoal(
    val packageName: String,
    val occurrence: LocalDateTime,
    val verifyList: Boolean = false,
) {
    companion object {
        fun from(context: Context, request: AlarmRequest?, now: LocalDateTime = LocalDateTime.now()): ClockGoal? {
            if (request == null) return null
            val occurrence = request.nextOccurrence(request.initialTime ?: return null, now) ?: return null
            return ClockGoal(context.systemClockPackage() ?: return null, occurrence, request.verifyList)
        }
    }

    fun matches(picker: PickerInfo): Boolean {
        val hour = picker.period?.let { picker.hour.value % 12 + 12 * it.value } ?: picker.hour.value
        return picker.adding && picker.canSaveOnce && hour == occurrence.hour && picker.minute.value == occurrence.minute
    }

    fun validNow(now: LocalDateTime = LocalDateTime.now()): Boolean {
        val today = now.toLocalDate()
        val next = if (occurrence.toLocalTime().isAfter(now.toLocalTime())) today else today.plusDays(1)
        return occurrence.toLocalDate() == next
    }
}

/** The clock may ignore EXTRA_SKIP_UI. Never launch a second intent or enter another editor. */
internal class ReviewedAlarm(
    val packageName: String,
    val key: String,
    val occurrence: LocalDateTime,
    private val stillPending: () -> Boolean,
) {
    val goal = ClockGoal(packageName, occurrence)

    fun validNow(now: LocalDateTime = LocalDateTime.now()) = goal.validNow(now) && stillPending()

    fun matches(picker: PickerInfo) = picker.key == key && goal.matches(picker)
}

/** Observe only a newly opened, resolved system clock after an explicit one-off alarm request. */
internal class AlarmContinuation(
    private val service: PhoneAgentAccessibilityService,
    private val origin: String,
    private val oldWindow: Int,
    private val clock: String,
    private val occurrence: LocalDateTime,
    private val pending: () -> Boolean,
) {
    var editorSeen = false
        private set

    companion object {
        suspend fun prepare(activity: Activity, occurrence: LocalDateTime): AlarmContinuation? {
            val service = PhoneAgentAccessibilityService.instance ?: return null
            return withContext(Dispatchers.IO) {
                try {
                    val root = service.targetRoot(0) ?: return@withContext null
                    // Do not take over a pre-existing editor or a clock selected later via a chooser.
                    if (root.packageName?.toString() != activity.packageName) return@withContext null
                    val clock = activity.systemClockPackage() ?: return@withContext null
                    val alarms = service.getSystemService(AlarmManager::class.java) ?: return@withContext null
                    val trigger = occurrence.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                    val original = alarms.nextAlarmClock?.triggerTime
                    if (original == trigger) return@withContext null
                    AlarmContinuation(service, activity.packageName, root.windowId, clock, occurrence) {
                        service === PhoneAgentAccessibilityService.instance && alarms.nextAlarmClock?.triggerTime == original
                    }
                } catch (_: RuntimeException) {
                    null // This optional check must never prevent the normal system handoff.
                }
            }
        }
    }

    suspend fun awaitEditor(): ReviewedAlarm? = withContext(Dispatchers.IO) {
        withTimeoutOrNull(3000L) {
            var opened = false
            var candidate: AlarmPicker? = null
            while (true) {
                delay(140L)
                try {
                    if (!pending()) return@withTimeoutOrNull null
                    val root = service.targetRoot(0) ?: continue
                    val pkg = root.packageName?.toString()
                    if (pkg == origin && !opened) continue
                    if (pkg != clock || root.windowId == oldWindow) return@withTimeoutOrNull null
                    opened = true
                    val (width, height) = service.automationDisplaySize()
                    val snapshot = buildScreenSnapshot(root, "alarm", null, clock, width, height,
                        null, null, AgentConfiguration.DEFAULT.sensitiveKeywords, bindActions = true, refreshPicker = candidate)
                    if (snapshot.protectedContent) return@withTimeoutOrNull null
                    val picker = snapshot.alarmPicker
                    if (picker == null) {
                        if (snapshot.elements.any { it.fullText == "添加闹钟" && !it.clickable } &&
                            snapshot.elements.any { it.fullText == "只响一次" }) editorSeen = true
                        if (candidate != null) return@withTimeoutOrNull null
                        continue
                    }
                    editorSeen = true
                    if (!picker.adding || !picker.info.canSaveOnce) return@withTimeoutOrNull null
                    if (candidate != null && candidate.info.key != picker.info.key) return@withTimeoutOrNull null
                    if (picker.info == candidate?.info) {
                        return@withTimeoutOrNull ReviewedAlarm(clock, picker.info.key, occurrence, pending)
                    }
                    candidate = picker
                } catch (_: RuntimeException) {
                    return@withTimeoutOrNull null
                }
            }
            @Suppress("UNREACHABLE_CODE")
            null
        }
    }
}
