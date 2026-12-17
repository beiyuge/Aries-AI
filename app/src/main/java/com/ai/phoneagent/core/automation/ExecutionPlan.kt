package com.ai.phoneagent.core.automation

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import androidx.annotation.StringRes
import com.ai.phoneagent.PhoneAgentAccessibilityService
import com.ai.phoneagent.R
import com.ai.phoneagent.ShizukuBridge
import com.ai.phoneagent.core.automation.alarm.AlarmRequest
import com.ai.phoneagent.core.config.AgentConfiguration
import java.time.LocalDateTime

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

/** One entry point for home, chat and retries. Selecting a plan never grants a permission. */
internal sealed interface ExecutionPlan {
    data class Alarm(val request: AlarmRequest) : ExecutionPlan
    data class Screen(val config: AgentConfiguration, val editor: AlarmRequest?) : ExecutionPlan
    data class Unavailable(@StringRes val reason: Int) : ExecutionPlan

    companion object {
        // General tasks without a display decision start at select_display.
        fun resolve(
            goal: String,
            background: Boolean? = null,
            now: LocalDateTime = LocalDateTime.now(),
            inspectApp: String? = null,
            capabilities: () -> DeviceCapabilities,
        ): ExecutionPlan {
            if (inspectApp == null && background != true) AlarmRequest.parse(goal, now.toLocalDate())?.let { return Alarm(it) }
            val editor = if (inspectApp != null) null else AlarmRequest.forEditor(goal, now.toLocalDate())
            if (editor?.initialTime != null && editor.nextOccurrence(editor.initialTime, now) == null) {
                return Unavailable(R.string.alarm_wrong_occurrence)
            }
            val device = capabilities()
            if (background == true && !device.shizukuReady) {
                return Unavailable(R.string.automation_isolation_unavailable)
            }
            if (!device.accessibilityConnected && !device.accessibilityEnabled) {
                return Unavailable(R.string.automation_engine_service_error)
            }
            val foreground = if (device.shizukuReady) ScreenMode.SHIZUKU else ScreenMode.ACCESSIBILITY
            return Screen(AgentConfiguration(screenMode = foreground), editor)
        }
    }
}
