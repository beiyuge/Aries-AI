package com.ai.phoneagent.core.cache

import com.ai.phoneagent.AutomationOverlay

/** Screenshots and gestures share the same window and nesting counter. */
class ScreenshotOverlayGuard(private val overlay: AutomationOverlay) {
    suspend fun <T> withOverlaysHidden(
        hideDelayMs: Long = 80L,
        block: suspend () -> T,
    ): T = overlay.withHidden(hideDelayMs, block)
}
