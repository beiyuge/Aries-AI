package com.ai.phoneagent.core.automation

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import androidx.annotation.StringRes
import com.ai.phoneagent.PhoneAgentAccessibilityService
import com.ai.phoneagent.R
import com.ai.phoneagent.ShizukuBridge
import com.ai.phoneagent.automation.AutomationLevel
import com.ai.phoneagent.automation.NativeAgent
import com.ai.phoneagent.core.automation.alarm.AlarmRequest
import com.ai.phoneagent.core.config.AgentConfiguration
import java.text.Normalizer
import java.time.LocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Permissions are sampled before a run. A pending accessibility connection may finish binding. */
internal data class DeviceCapabilities(
    val accessibilityEnabled: Boolean,
    val accessibilityConnected: Boolean,
    val shizukuBinderConnected: Boolean,
    val shizukuPermissionGranted: Boolean,
) {
    val shizukuReady get() = shizukuBinderConnected && shizukuPermissionGranted

    @get:StringRes
    val shizukuAction: Int?
        get() = when {
            !shizukuBinderConnected -> null
            !shizukuPermissionGranted -> R.string.automation_grant_shizuku
            !accessibilityConnected && !accessibilityEnabled -> R.string.automation_enable_via_shizuku
            else -> null
        }

    companion object {
        fun read(context: Context): DeviceCapabilities {
            val service = ComponentName(context, PhoneAgentAccessibilityService::class.java)
            val enabled = runCatching {
                val resolver = context.contentResolver
                Settings.Secure.getInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1 &&
                    Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                        .orEmpty().split(':').any { ComponentName.unflattenFromString(it) == service }
            }.getOrDefault(false)
            val connected = ShizukuBridge.pingBinder()
            return DeviceCapabilities(
                enabled, PhoneAgentAccessibilityService.instance != null,
                connected, connected && ShizukuBridge.hasPermission(),
            )
        }
    }
}

@Serializable
private data class Route(val path: Path, val alarm: AlarmRequest.Parsed?, val start: ExecutionPlan.Start) {
    enum class Path { SYSTEM_ALARM, SCREEN, VERIFY_ALARM, WRONG_OCCURRENCE }
}

/** Rust selects the task, Android binds dates and checks actual driver availability.
 * Preparing a local handoff or rejecting an impossible date never probes permissions. */
internal sealed interface ExecutionPlan {
    enum class Start { MANUAL, COUNTDOWN, REVIEW, IMMEDIATE }
    val start: Start get() = Start.MANUAL
    data class Alarm(val request: AlarmRequest, override val start: Start) : ExecutionPlan
    data class Screen(
        val config: AgentConfiguration, val editor: AlarmRequest?, val modelRequired: Boolean,
        override val start: Start,
    ) : ExecutionPlan
    data class Unavailable(@StringRes val reason: Int) : ExecutionPlan

    companion object {
        private fun route(
            goal: String, now: LocalDateTime, background: Boolean? = null,
            inspectApp: String? = null, level: AutomationLevel = AutomationLevel.BALANCED,
        ): Route? {
            val input = buildJsonObject {
                put("goal", Normalizer.normalize(goal, Normalizer.Form.NFKC))
                put("minute", now.hour * 60 + now.minute)
                put("inspection", inspectApp != null)
                background?.let { put("background", it) }
                put("level", level.name)
            }
            return try {
                NativeAgent.launchPlan(input.toString())?.let { Json.decodeFromString<Route>(it) }
            } catch (_: LinkageError) {
                null
            }
        }

        fun offlineAlarm(goal: String): Boolean {
            if ('闹' !in goal) return false
            val plan = route(goal, LocalDateTime.now()) ?: return false
            return plan.path == Route.Path.SYSTEM_ALARM || plan.alarm?.verifyList == true
        }

        fun resolve(
            goal: String,
            background: Boolean? = null,
            now: LocalDateTime = LocalDateTime.now(),
            inspectApp: String? = null,
            level: AutomationLevel = AutomationLevel.BALANCED,
            capabilities: () -> DeviceCapabilities,
        ): ExecutionPlan {
            val plan = route(goal, now, background, inspectApp, level)
                ?: return Unavailable(R.string.automation_engine_library_error)
            val alarm = plan.alarm?.bind(now.toLocalDate())
            when (plan.path) {
                Route.Path.SYSTEM_ALARM -> return Alarm(checkNotNull(alarm), plan.start)
                Route.Path.WRONG_OCCURRENCE -> return Unavailable(R.string.alarm_wrong_occurrence)
                Route.Path.SCREEN, Route.Path.VERIFY_ALARM -> Unit
            }
            val device = capabilities()
            if (background == true && !device.shizukuReady) {
                return Unavailable(R.string.automation_isolation_unavailable)
            }
            if (!device.accessibilityConnected && !device.accessibilityEnabled) {
                return Unavailable(R.string.automation_engine_service_error)
            }
            val mode = if (device.shizukuReady) ScreenMode.SHIZUKU else ScreenMode.ACCESSIBILITY
            return Screen(AgentConfiguration(screenMode = mode), alarm, plan.path == Route.Path.SCREEN, plan.start)
        }
    }
}
