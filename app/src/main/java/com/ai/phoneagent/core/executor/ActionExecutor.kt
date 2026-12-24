/*
 * Aries AI - Android UI Automation Framework
 * Copyright (C) 2025-2026 ZG0704666
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */
package com.ai.phoneagent.core.executor

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.ai.phoneagent.LaunchProxyActivity
import com.ai.phoneagent.PhoneAgentAccessibilityService
import com.ai.phoneagent.ShizukuBridge
import com.ai.phoneagent.VirtualDisplayController
import com.ai.phoneagent.core.automation.DeviceAction
import com.ai.phoneagent.core.automation.DispatchResult
import com.ai.phoneagent.core.automation.SCREEN_TEXT_LIMIT
import com.ai.phoneagent.core.automation.ScreenElement
import com.ai.phoneagent.core.automation.ScreenMode
import com.ai.phoneagent.core.automation.ScreenObservation
import com.ai.phoneagent.core.automation.ScreenPoint
import com.ai.phoneagent.core.automation.automationText
import com.ai.phoneagent.core.automation.scrollRegion
import com.ai.phoneagent.core.automation.perform
import com.ai.phoneagent.core.config.AgentConfiguration
import kotlinx.coroutines.delay

/**
 * The Rust reducer has already selected and authorized a canonical device action.
 * Only a driver holding the current observation can submit it. Never try a second
 * transport when Android can't tell us whether the first input took effect.
 */
internal class ActionExecutor(
    private val context: Context,
    private val service: PhoneAgentAccessibilityService,
    private val config: AgentConfiguration,
) {
    private val mode = config.screenMode

    suspend fun execute(
        action: DeviceAction,
        screen: ScreenObservation?,
        displayId: Int,
        guard: () -> Boolean,
    ): DispatchResult {
        if (displayId < 0 || (mode == ScreenMode.VIRTUAL) != (displayId > 0)) return DispatchResult.REFUSED
        if (!guard()) return DispatchResult.STALE
        val fields = action.fields
        if (action.name == "launch") return launch(fields["package"], displayId, guard)
        val target = screen?.target ?: return DispatchResult.TARGET_NOT_FOUND
        if (screen.snapshot?.protectedContent == true) return DispatchResult.REFUSED
        if (target.systemWindow) {
            if (action.name != "tap" || fields.keys != setOf("id") || action.point != null ||
                action.list != null || action.tapKey != null || action.swipe != null) return DispatchResult.REFUSED
            val id = fields["id"]?.toIntOrNull() ?: return DispatchResult.INVALID_ARGUMENT
            val element = screen.snapshot?.element(id) ?: return DispatchResult.TARGET_NOT_FOUND
            return nodeClick(element, displayId, target.window, target.packageName, false, guard)
        }
        if (screen.width <= 0 || screen.height <= 0) return DispatchResult.INVALID_ARGUMENT
        if (action.point != null && !action.point.fits(screen.width, screen.height)) return DispatchResult.INVALID_ARGUMENT
        return when (action.name) {
            "back", "home" -> navigation(displayId, action.name == "back").outcome()
            "type" -> {
                val text = fields["text"]?.takeIf(String::isNotEmpty) ?: return DispatchResult.INVALID_ARGUMENT
                if (!target.inputFocused) return DispatchResult.FOCUS_REQUIRED
                // The service checks selectors and the focused editor again immediately before ACTION_SET_TEXT.
                val handled = service.setVerifiedAutomationText(displayId, text, action, screen.width, screen.height,
                    target.packageName, guard)
                handled?.outcome() ?: if (guard()) DispatchResult.FOCUS_REQUIRED else DispatchResult.STALE
            }
            "tap", "longpress", "doubletap" -> {
                val point = if ("id" in fields) {
                    if ("element" in fields || action.point != null || action.name == "doubletap") return DispatchResult.INVALID_ARGUMENT
                    val id = fields["id"]?.toIntOrNull()?.takeIf { it > 0 } ?: return DispatchResult.INVALID_ARGUMENT
                    val element = screen.snapshot?.element(id) ?: return DispatchResult.TARGET_NOT_FOUND
                    if (action.name == "longpress") return nodeClick(element, displayId, target.window, target.packageName, true, guard)
                    val bounds = element.bounds ?: return DispatchResult.TARGET_NOT_FOUND
                    val x = bounds.centerX()
                    val y = bounds.centerY()
                    if (x !in 0 until screen.width || y !in 0 until screen.height) return DispatchResult.TARGET_NOT_FOUND
                    ScreenPoint(x, y)
                } else action.point ?: return DispatchResult.INVALID_ARGUMENT

                if (!guard()) return DispatchResult.STALE
                if (action.name == "longpress") return swipe(displayId, point, point, config.longPressDurationMs).outcome()
                val first = tap(displayId, point)
                if (!first || action.name != "doubletap") return first.outcome()
                delay(config.doubleTapIntervalMs)
                // A partial double tap must never be reported as safe to retry.
                if (!guard()) return DispatchResult.UNKNOWN
                tap(displayId, point).outcome()
            }
            "adjust_time", "save_alarm" -> {
                val picker = screen.snapshot?.alarmPicker ?: return DispatchResult.STALE
                if (fields["key"] != picker.info.key) return DispatchResult.STALE
                val input = if (action.name == "save_alarm") picker.saveOnce else
                    picker.input(fields["part"], fields["direction"])
                input?.perform(service.targetRoot(displayId), target, guard) { move ->
                    move.fits(screen.width, screen.height) && swipe(displayId, ScreenPoint(move.startX, move.startY),
                        ScreenPoint(move.endX, move.endY), move.durationMs)
                } ?: DispatchResult.UNSUPPORTED
            }
            "scroll" -> {
                val plan = action.list?.takeIf { it.valid() } ?: return DispatchResult.INVALID_ARGUMENT
                val region = screen.snapshot?.scrollRegion(plan) ?: return DispatchResult.STALE
                region.perform(service.targetRoot(displayId), target, plan, guard)
            }
            "swipe" -> {
                val plan = action.swipe?.takeIf { it.fits(screen.width, screen.height) }
                    ?: return DispatchResult.INVALID_ARGUMENT
                if (!guard()) return DispatchResult.STALE
                val from = ScreenPoint(plan.startX, plan.startY)
                val to = ScreenPoint(plan.endX, plan.endY)
                swipe(displayId, from, to, plan.durationMs).outcome()
            }
            else -> DispatchResult.UNSUPPORTED
        }
    }

    // An OS dialog can disappear between validation and input. Never fall
    // back to a gesture that could hit the app behind it.
    private fun nodeClick(
        element: ScreenElement, displayId: Int, window: Int, pkg: String, long: Boolean, guard: () -> Boolean,
    ): DispatchResult {
        val supported = if (long) element.longClickable else element.clickable && !element.checkable && !element.editable
        if (!supported || !element.enabled || element.password || !element.visible) return DispatchResult.UNSUPPORTED
        var node = service.targetRoot(displayId) ?: return DispatchResult.STALE
        if (node.windowId != window || node.packageName?.toString() != pkg) return DispatchResult.STALE
        for (index in element.nodePath) node = node.getChild(index) ?: return DispatchResult.STALE
        val canClick = if (long) node.isLongClickable else node.isClickable && !node.isCheckable && !node.isEditable
        if (node.windowId != window || node.packageName?.toString() != pkg ||
            node.viewIdResourceName != element.viewId || !canClick || !node.isVisibleToUser ||
            !node.isEnabled || node.isPassword || Rect().also(node::getBoundsInScreen) != element.bounds ||
            node.automationText().take(SCREEN_TEXT_LIMIT) != element.fullText ||
            !guard()) return DispatchResult.STALE
        val action = if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
        return node.performAction(action).outcome()
    }

    private fun Boolean.outcome() = if (this) DispatchResult.DISPATCHED else DispatchResult.UNKNOWN

    private fun launch(pkg: String?, displayId: Int, guard: () -> Boolean): DispatchResult {
        if (pkg.isNullOrBlank() || pkg == context.packageName) return DispatchResult.INVALID_ARGUMENT
        // Resolve only the exact package approved by the reducer. No second fuzzy search.
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return DispatchResult.TARGET_NOT_FOUND
        val component = intent.component ?: return DispatchResult.TARGET_NOT_FOUND
        if (component.packageName != pkg) return DispatchResult.REFUSED
        if (!guard()) return DispatchResult.STALE
        if (mode == ScreenMode.VIRTUAL) {
            val args = listOf(
                "cmd", "activity", "start-activity", "--user", "0", "--display", displayId.toString(),
                "--windowingMode", "1", "-a", Intent.ACTION_MAIN, "-c", Intent.CATEGORY_LAUNCHER,
                "-n", component.flattenToString(),
            )
            return (ShizukuBridge.execResultArgs(args).exitCode == 0).outcome()
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or
            Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        LaunchProxyActivity.launch(context, intent)
        return DispatchResult.DISPATCHED
    }

    private fun navigation(display: Int, back: Boolean): Boolean = when (mode) {
        ScreenMode.VIRTUAL -> if (back) VirtualDisplayController.injectBackBestEffort(display)
            else VirtualDisplayController.injectHomeBestEffort(display)
        ScreenMode.SHIZUKU -> ShizukuBridge.execResult(
            if (back) "input keyevent KEYCODE_BACK" else "input keyevent KEYCODE_HOME",
        ).exitCode == 0
        ScreenMode.ACCESSIBILITY -> service.performGlobalAction(
            if (back) AccessibilityService.GLOBAL_ACTION_BACK else AccessibilityService.GLOBAL_ACTION_HOME,
        )
    }

    private suspend fun tap(display: Int, p: ScreenPoint): Boolean = when (mode) {
        ScreenMode.VIRTUAL -> VirtualDisplayController.injectTapBestEffort(display, p.x, p.y)
        ScreenMode.SHIZUKU -> ShizukuBridge.execResult("input tap ${p.x} ${p.y}").exitCode == 0
        ScreenMode.ACCESSIBILITY -> service.clickAwait(p.x.toFloat(), p.y.toFloat(), config.clickDurationMs)
    }

    private suspend fun swipe(display: Int, from: ScreenPoint, to: ScreenPoint, duration: Long): Boolean = when (mode) {
        ScreenMode.VIRTUAL -> if (from == to) {
            VirtualDisplayController.injectLongPressBestEffort(display, from.x, from.y, duration)
        } else VirtualDisplayController.injectSwipeBestEffort(display, from.x, from.y, to.x, to.y, duration)
        ScreenMode.SHIZUKU -> ShizukuBridge.execResult(
            "input swipe ${from.x} ${from.y} ${to.x} ${to.y} $duration",
        ).exitCode == 0
        ScreenMode.ACCESSIBILITY -> if (from == to) service.clickAwait(from.x.toFloat(), from.y.toFloat(), duration)
            else service.swipeAwait(from.x.toFloat(), from.y.toFloat(), to.x.toFloat(), to.y.toFloat(), duration)
    }
}
