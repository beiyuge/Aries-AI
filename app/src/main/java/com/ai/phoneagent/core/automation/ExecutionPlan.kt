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
    data class Screen(val config: AgentConfiguration) : ExecutionPlan
    data class Unavailable(@StringRes val reason: Int) : ExecutionPlan

    companion object {
        // The user may require isolation, but never has to select an injection driver.
        private val isolatedRequest = Regex(
            """(?:在|通过|用|切到|切换到)(?:后台|虚拟屏(?:幕)?)(?!管理|设置|服务|权限)|(?:后台|虚拟屏)(?:运行|执行|操作|打开|启动|帮我|搜索|查找)|(?:不要|别|不)(?:打扰|占用|影响)(?:我|前台|主屏)|\bin (?:the )?background\b""",
            RegexOption.IGNORE_CASE,
        )

        fun resolve(goal: String, capabilities: () -> DeviceCapabilities): ExecutionPlan {
            AlarmRequest.parse(goal)?.let { return Alarm(it) }
            val device = capabilities()
            val isolated = isolatedRequest.containsMatchIn(goal)
            if (isolated && !device.shizukuReady) return Unavailable(R.string.automation_isolation_unavailable)
            if (!device.accessibilityConnected && !device.accessibilityEnabled) {
                return Unavailable(R.string.automation_engine_service_error)
            }
            val driver = when {
                isolated -> ScreenMode.VIRTUAL
                device.shizukuReady -> ScreenMode.SHIZUKU
                else -> ScreenMode.ACCESSIBILITY
            }
            return Screen(AgentConfiguration(screenMode = driver))
        }
    }
}
