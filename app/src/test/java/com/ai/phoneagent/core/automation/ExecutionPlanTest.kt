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

    @Test fun automaticStartIsBoundToTheCurrentLevelAndAValidRoute() {
        fun resolve(goal: String, level: AutomationLevel, device: DeviceCapabilities = ready) =
            ExecutionPlan.resolve(goal, level = level) { device }
        assertEquals(ExecutionPlan.Start.COUNTDOWN, resolve("打开设置", AutomationLevel.BALANCED).start)
        assertEquals(ExecutionPlan.Start.MANUAL, resolve("打开应用并转账", AutomationLevel.BALANCED).start)
        assertEquals(ExecutionPlan.Start.MANUAL, resolve("打开设置", AutomationLevel.FULL, none).start)
        assertEquals(ExecutionPlan.Start.REVIEW, resolve("打开设置", AutomationLevel.SMART).start)
        assertEquals(ExecutionPlan.Start.MANUAL, resolve("打开设置", AutomationLevel.SMART, none).start)
        assertEquals(ExecutionPlan.Start.IMMEDIATE, resolve("打开设置", AutomationLevel.FULL).start)
        assertEquals(ExecutionPlan.Start.MANUAL, resolve("定个闹钟", AutomationLevel.BALANCED).start)
        assertEquals(ExecutionPlan.Start.IMMEDIATE, resolve("定个闹钟", AutomationLevel.FULL).start)
        assertTrue(ExecutionPlan.offlineAlarm("定个闹钟"))
        assertFalse(ExecutionPlan.offlineAlarm("定个闹钟再给小明发消息"))
        assertFalse(ExecutionPlan.offlineAlarm("打开时钟看看闹钟"))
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

    @Test fun onlyAnExplicitParameterCanSelectTheBackground() {
        val denied = ready.copy(shizukuPermissionGranted = false)
        for (goal in listOf("后台执行任务", "在后台打开地图", "打开后台管理", "打开天气")) {
            assertEquals(ExecutionPlan.Unavailable(R.string.automation_isolation_unavailable),
                ExecutionPlan.resolve(goal, true) { denied })
            for (flag in listOf(null, false)) {
                val route = ExecutionPlan.resolve(goal, flag) { denied } as ExecutionPlan.Screen
                assertEquals(ScreenMode.ACCESSIBILITY, route.config.screenMode)
            }
        }
        assertTrue(ExecutionPlan.resolve("定个闹钟", true) { denied } is ExecutionPlan.Unavailable)
    }

    @Test fun lookupPreservesItsTypedScopeAndCannotReachTheAlarmEditor() {
        for (background in listOf(true, false)) {
            val route = ExecutionPlan.resolve("定个闹钟", background, inspectApp = "闹钟") { ready } as ExecutionPlan.Screen
            assertNull(route.editor)
            assertTrue(route.modelRequired)
            val spec = RunSpec("id", "打开美团查看推荐", route.config, AutomationLevel.BALANCED,
                "", "", "", true, background, inspectApp = "美团")
            assertEquals("\"美团\"", spec.configJson()["inspectApp"].toString())
            assertEquals(background.toString(), spec.configJson()["background"].toString())
        }
        assertTrue(ExecutionPlan.resolve("打开美团", true, inspectApp = "美团") { none } is ExecutionPlan.Unavailable)
    }

    @Test fun missingBackgroundIsDistinctFromExplicitForeground() {
        val route = plan("在后台打开时钟", ready) as ExecutionPlan.Screen
        for (flag in listOf(null, false, true)) {
            val spec = RunSpec("id", "测试", route.config, AutomationLevel.BALANCED, "private", "", "", true, flag)
            val json = spec.configJson()
            assertFalse(json.containsKey("mode") || json.containsKey("isolated") || json.toString().contains("private"))
            assertEquals(flag?.toString(), json["background"]?.toString())
            assertEquals("true", json["backgroundAvailable"].toString())
        }
    }
}
