package com.ai.phoneagent.core.automation

import com.ai.phoneagent.R
import com.ai.phoneagent.automation.AutomationLevel
import com.ai.phoneagent.automation.RunSpec
import org.junit.Assert.*
import org.junit.Test

class ExecutionPlanTest {
    private val none = DeviceCapabilities(false, false, false, false)
    private val ready = DeviceCapabilities(true, true, true, true)
    private fun plan(goal: String, device: DeviceCapabilities) = ExecutionPlan.resolve(goal) { device }

    @Test fun localAlarmDoesNotProbeAccessibilityOrShizuku() {
        val plan = ExecutionPlan.resolve("定个闹钟") { error("No permission probe expected") }
        assertNull((plan as ExecutionPlan.Alarm).request.initialTime)
        assertTrue(plan("取消闹钟", none) is ExecutionPlan.Unavailable)
        assertTrue(plan("设个闹钟再给小明发消息", none) is ExecutionPlan.Unavailable)
    }

    @Test fun generalTasksUseAvailableCapabilitiesWithoutRequestingMore() {
        for (binder in listOf(false, true)) for (granted in listOf(false, true)) {
            val device = DeviceCapabilities(true, true, binder, granted)
            val route = plan("打开时钟", device) as ExecutionPlan.Screen
            assertEquals(if (binder && granted) ScreenMode.SHIZUKU else ScreenMode.ACCESSIBILITY, route.config.screenMode)
            assertFalse(route.config.isolated)
            assertEquals(if (binder && !granted) R.string.automation_grant_shizuku else null, device.shizukuAction)
        }
        assertTrue(plan("打开后台管理", ready) is ExecutionPlan.Screen)
        assertFalse((plan("打开后台管理", ready) as ExecutionPlan.Screen).config.isolated)
    }

    @Test fun permissionPromptsStaySeparateAndBindingIsNotAPermissionError() {
        val authorized = none.copy(shizukuBinderConnected = true, shizukuPermissionGranted = true)
        assertEquals(ExecutionPlan.Unavailable(R.string.automation_engine_service_error), plan("查看闹钟", authorized))
        assertEquals(R.string.automation_enable_via_shizuku, authorized.shizukuAction)
        assertEquals(R.string.automation_grant_shizuku, authorized.copy(shizukuPermissionGranted = false).shizukuAction)
        assertNull(none.shizukuAction)
        val connecting = authorized.copy(accessibilityEnabled = true)
        assertNull(connecting.shizukuAction)
        assertTrue(plan("查看闹钟", connecting) is ExecutionPlan.Screen)
    }

    @Test fun explicitIsolationNeverFallsBackToMainDisplay() {
        for (goal in listOf("请在后台打开时钟", "后台执行任务", "使用虚拟屏幕打开地图", "不要占用主屏，查看天气")) {
            val denied = ready.copy(shizukuPermissionGranted = false)
            assertEquals(ExecutionPlan.Unavailable(R.string.automation_isolation_unavailable), plan(goal, denied))
            assertEquals(ScreenMode.VIRTUAL, (plan(goal, ready) as ExecutionPlan.Screen).config.screenMode)
        }
    }

    @Test fun enginesShareTheSameGoalAndRustOnlyReceivesTheIsolationConstraint() {
        for (goal in listOf("打开时钟", "在后台打开时钟")) {
            val route = plan(goal, ready) as ExecutionPlan.Screen
            val spec = RunSpec("id", goal, route.config, AutomationLevel.BALANCED, "", "", "", true, false, false)
            val json = spec.configJson("")
            assertFalse(json.containsKey("mode"))
            assertEquals(route.config.isolated.toString(), json["isolated"].toString())
        }
    }
}
