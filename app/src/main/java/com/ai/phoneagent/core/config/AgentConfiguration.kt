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
package com.ai.phoneagent.core.config

import com.ai.phoneagent.core.automation.ScreenMode

/** Frozen for one run. Only the resolver selects the input driver. */
internal data class AgentConfiguration(
    val screenMode: ScreenMode = ScreenMode.ACCESSIBILITY,
    val maxSteps: Int = 100,
    val idleTimeoutMs: Long = 180_000L,
    val maxModelRetries: Int = 3,
    val modelRetryBaseDelayMs: Long = 700L,
    val maxParseRepairs: Int = 2,
    val maxActionRepairs: Int = 1,
    val temperature: Float? = 0.0f,
    val topP: Float? = 0.85f,
    val frequencyPenalty: Float? = 0.2f,
    val maxTokens: Int? = 4096,
    val maxContextTokens: Int = 20000,
    val maxHistoryTurns: Int = 6,
    val imageTokenEstimate: Int = 1500,
    val scrollDurationMs: Long = 400L,
    val clickDurationMs: Long = 60L,
    val longPressDurationMs: Long = 520L,
    val doubleTapIntervalMs: Long = 90L,
    val screenshotOverlayHideDelayMs: Long = 80L,
    val sensitiveKeywords: List<String> = credentials + listOf("银行卡", "信用卡", "确认支付", "确认付款", "确认转账"),
) {
    val isolated: Boolean get() = screenMode == ScreenMode.VIRTUAL

    /** The driver waits once per action. Retry and recovery budgets belong to Rust. */
    fun getAwaitWindowTimeoutMs(actionName: String): Long = when (actionName) {
        "launch" -> 2200L
        "back", "tap", "longpress", "doubletap" -> 1400L
        "home" -> 1800L
        "swipe" -> 1600L
        "type" -> 1200L
        else -> 1500L
    }

    companion object {
        // Checked on the complete tree before text truncation or image capture, even in Full.
        val credentials = listOf(
            "支付密码", "卡号", "cvv", "安全码", "验证码", "otp", "一次性密码", "动态口令", "输入密码",
            "passcode", "one-time code", "security code",
        )
        val DEFAULT = AgentConfiguration()
    }
}
