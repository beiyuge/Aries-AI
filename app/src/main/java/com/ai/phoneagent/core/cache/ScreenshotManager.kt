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
package com.ai.phoneagent.core.cache

import android.graphics.BitmapFactory
import android.util.Base64
import com.ai.phoneagent.PhoneAgentAccessibilityService
import com.ai.phoneagent.PhoneAgentAccessibilityService.ScreenshotData
import com.ai.phoneagent.ShizukuBridge
import com.ai.phoneagent.VirtualDisplayController
import com.ai.phoneagent.core.automation.ScreenMode
import com.ai.phoneagent.core.config.AgentConfiguration
import kotlinx.coroutines.CancellationException

/** An approval always needs a new frame. A window event or a cache key cannot attest to its contents. */
internal class ScreenshotManager(private val guard: ScreenshotOverlayGuard) {
    suspend fun capture(
        service: PhoneAgentAccessibilityService, config: AgentConfiguration,
        windowId: Int, width: Int, height: Int,
    ): ScreenshotData? {
        if (config.screenMode == ScreenMode.VIRTUAL) return captureVirtual()
        // A cropped dialog or split window cannot provide full-display coordinates.
        if (android.os.Build.VERSION.SDK_INT >= 34 && windowId >= 0) {
            val image = service.captureWindow(windowId)
            if (image != null && image.width == width && image.height == height) return image
            // Even a failed window capture may consume the service's rate limit.
            if (config.screenMode == ScreenMode.ACCESSIBILITY) kotlinx.coroutines.delay(350)
        }
        return if (config.screenMode == ScreenMode.SHIZUKU) captureShizuku(config.screenshotOverlayHideDelayMs)
            else service.tryCaptureScreenshotBase64()
    }

    private suspend fun captureVirtual(): ScreenshotData? {
        // The task card is on the main display and cannot be present in an isolated frame.
        return try {
            val image = VirtualDisplayController.screenshotPngBase64NonBlack()
            if (image.isEmpty()) return null
            val (width, height) = VirtualDisplayController.getContentSizeBestEffort()
            ScreenshotData(width, height, image, "image/png")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun captureShizuku(hideDelay: Long): ScreenshotData? =
        guard.withOverlaysHidden(hideDelay) {
            if (!ShizukuBridge.isShizukuAvailable()) return@withOverlaysHidden null
            val bytes = ShizukuBridge.execBytes("screencap -p")
            if (bytes.isEmpty()) return@withOverlaysHidden null
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            if (options.outWidth <= 0 || options.outHeight <= 0) return@withOverlaysHidden null
            ScreenshotData(options.outWidth, options.outHeight, Base64.encodeToString(bytes, Base64.NO_WRAP), "image/png")
        }
}
