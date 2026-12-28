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
package com.ai.phoneagent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.ai.phoneagent.core.automation.DeviceAction
import com.ai.phoneagent.core.automation.ScrollEvent
import com.ai.phoneagent.core.automation.ScrollReceipt
import com.ai.phoneagent.core.automation.buildScreenSnapshot
import com.ai.phoneagent.core.cache.ScreenshotOverlayGuard
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import org.koin.android.ext.android.inject

// The active app may still be the one behind an OS dialog. Pick the
// focused window first, without falling through when its root is missing.
internal fun taskWindow(windows: List<AccessibilityWindowInfo>): AccessibilityWindowInfo? {
    val applications = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
    return windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_SYSTEM && it.isFocused }
        ?: applications.firstOrNull { it.isFocused }
        ?: applications.firstOrNull { it.isActive }
        ?: applications.firstOrNull()
}

class PhoneAgentAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile var instance: PhoneAgentAccessibilityService? = null

        // 截图压缩配置
        private const val SCREENSHOT_QUALITY = 85 // JPEG质量 (0-100)
        private const val SCREENSHOT_SCALE_PERCENT = 75 // 缩放百分比 (50-100)
        private const val USE_JPEG_COMPRESSION = true // 是否使用JPEG压缩
    }

    private val screenshotOverlayGuard by inject<ScreenshotOverlayGuard>()

    @Volatile private var lastWindowEventTimeMs: Long = 0L
    @Volatile internal var scrollReceipt: ScrollReceipt? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                lastWindowEventTimeMs = event.eventTime
                if (event.scrollDeltaY != 0) {
                    scrollReceipt?.record(
                        ScrollEvent(event.windowId, event.packageName?.toString().orEmpty(), event.eventTime, event.scrollDeltaY)
                    ) { event.source?.hashCode() }
                }
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                lastWindowEventTimeMs = event.eventTime
            }
            else -> Unit
        }
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    /**
     * 系统按键事件处理（完全隔离模式）。
     *
     * 焦点隔离策略下，焦点始终保持在主屏（display 0）：
     * - 用户的物理按键/手势自然只作用于主屏
     * - 虚拟屏的返回/Home 由程序通过 displayId 定向注入
     *
     * 此处仅作为最后防线：如果系统因某种原因将焦点切到了虚拟屏， 拦截返回键并立即恢复焦点到主屏，防止意外操作虚拟屏。
     */
    override fun onKeyEvent(event: android.view.KeyEvent?): Boolean {
        if (event == null) return false
        if (!VirtualDisplayController.isVirtualDisplayStarted()) return false

        val keyCode = event.keyCode
        if (keyCode != android.view.KeyEvent.KEYCODE_BACK &&
                        keyCode != android.view.KeyEvent.KEYCODE_HOME &&
                        keyCode != 187
        ) {
            return false
        }

        // 检测到焦点可能在虚拟屏上（因为我们收到了应该只在主屏处理的按键）
        // 立即恢复焦点到主屏
        if (event.action == android.view.KeyEvent.ACTION_DOWN) {
            runCatching { VirtualDisplayController.restoreFocusToDefaultDisplayNow() }
        }

        // 放行按键，让主屏正常处理（焦点已恢复到主屏）
        return false
    }

    data class ScreenshotData(
            val width: Int,
            val height: Int,
            val base64Png: String,
            val mimeType: String = "image/jpeg",
    )

    suspend fun tryCaptureScreenshotBase64(): ScreenshotData? =
        screenshotOverlayGuard.withOverlaysHidden(hideDelayMs = 80L) { captureScreenshot(null) }

    /** Android 14 can capture a target window without ever hiding the task panel. */
    internal suspend fun captureWindow(windowId: Int): ScreenshotData? =
        if (Build.VERSION.SDK_INT >= 34 && windowId >= 0) captureScreenshot(windowId) else null

    private suspend fun captureScreenshot(windowId: Int?): ScreenshotData? =
        suspendCancellableCoroutine { cont ->
            val executor = Executors.newSingleThreadExecutor()
            try {
                val callback = object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(
                            screenshot: AccessibilityService.ScreenshotResult
                    ) {
                        try {
                            val hw =
                                    Bitmap.wrapHardwareBuffer(
                                            screenshot.hardwareBuffer,
                                            screenshot.colorSpace
                                    )
                            if (hw == null) {
                                if (cont.isActive) cont.resume(null)
                                return
                            }

                            val originalBmp = hw.copy(Bitmap.Config.ARGB_8888, false)
                            hw.recycle()

                            val originalWidth = originalBmp.width
                            val originalHeight = originalBmp.height

                            // 按比例缩放截图以减少大小
                            val scaleFactor = SCREENSHOT_SCALE_PERCENT / 100.0
                            val bmpForCompress =
                                    if (scaleFactor < 1.0) {
                                        val newWidth =
                                                (originalWidth * scaleFactor)
                                                        .toInt()
                                                        .coerceAtLeast(1)
                                        val newHeight =
                                                (originalHeight * scaleFactor)
                                                        .toInt()
                                                        .coerceAtLeast(1)
                                        val scaled =
                                                Bitmap.createScaledBitmap(
                                                        originalBmp,
                                                        newWidth,
                                                        newHeight,
                                                        true
                                                )
                                        originalBmp.recycle()
                                        scaled
                                    } else {
                                        originalBmp
                                    }

                            val out = ByteArrayOutputStream()
                            // 使用JPEG压缩以大幅减少文件大小
                            if (USE_JPEG_COMPRESSION) {
                                bmpForCompress.compress(
                                        Bitmap.CompressFormat.JPEG,
                                        SCREENSHOT_QUALITY,
                                        out
                                )
                            } else {
                                bmpForCompress.compress(
                                        Bitmap.CompressFormat.PNG,
                                        100,
                                        out
                                )
                            }
                            val bytes = out.toByteArray()
                            val base64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                            // 返回原始尺寸供坐标计算使用
                            val result =
                                    ScreenshotData(
                                            width = originalWidth,
                                            height = originalHeight,
                                            base64Png = base64,
                                            mimeType =
                                                    if (USE_JPEG_COMPRESSION) {
                                                        "image/jpeg"
                                                    } else {
                                                        "image/png"
                                                    },
                                    )
                            bmpForCompress.recycle()
                            if (cont.isActive) cont.resume(result)
                        } catch (_: Exception) {
                            if (cont.isActive) cont.resume(null)
                        } finally {
                            runCatching { screenshot.hardwareBuffer.close() }
                            runCatching { executor.shutdown() }
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        runCatching { executor.shutdown() }
                        if (cont.isActive) cont.resume(null)
                    }
                }
                if (Build.VERSION.SDK_INT >= 34 && windowId != null) {
                    takeScreenshotOfWindow(windowId, executor, callback)
                } else {
                    takeScreenshot(0, executor, callback)
                }
            } catch (_: Exception) {
                runCatching { executor.shutdown() }
                if (cont.isActive) cont.resume(null)
            } finally {
                cont.invokeOnCancellation { runCatching { executor.shutdownNow() } }
            }
        }

    internal fun targetWindow(displayId: Int): AccessibilityWindowInfo? =
        taskWindow(getWindowsOnAllDisplays()[displayId].orEmpty())

    internal fun targetRoot(displayId: Int): AccessibilityNodeInfo? = targetWindow(displayId)?.root

    /** Bind Type to the same window root used to read the rest of the observation. */
    internal fun automationFocusKey(root: AccessibilityNodeInfo): String? {
        val node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return null
        if (node.windowId != root.windowId || node.isPassword || !node.isFocused || !node.isVisibleToUser ||
            !isTextInputCapable(node) || !belongsToRootPackage(node, root)
        ) return null
        val bounds = Rect().also(node::getBoundsInScreen)
        return listOf(node.windowId, node.viewIdResourceName, node.className, bounds).joinToString("|")
    }

    /** Null means nothing was sent. A false acknowledgement must never trigger a second write. */
    internal fun setVerifiedAutomationText(
        displayId: Int,
        text: String,
        action: DeviceAction,
        width: Int,
        height: Int,
        packageName: String?,
        guard: () -> Boolean,
    ): Boolean? {
        val root = targetRoot(displayId) ?: return null
        val node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return null
        if (node.windowId != root.windowId || root.packageName?.toString() != packageName ||
            !belongsToRootPackage(node, root) || !node.isEnabled ||
            node.isPassword || !isTextInputCapable(node) || !node.isFocused || !node.isVisibleToUser
        ) return null
        val bounds = Rect().also(node::getBoundsInScreen)
        for ((selector, expected) in action.fields) {
            val actual = when (selector) {
                "resourceid", "resource_id" -> node.viewIdResourceName
                "contentdesc", "content_desc" -> node.contentDescription?.toString()
                "classname", "class_name" -> node.className?.toString()
                "elementtext", "element_text", "targettext", "target_text" -> node.text?.toString()
                "element" -> {
                    val point = action.point ?: return null
                    if (!point.fits(width, height) || !bounds.contains(point.x, point.y)) return null
                    continue
                }
                "id" -> {
                    val id = expected.toIntOrNull() ?: return null
                    val snapshot = buildScreenSnapshot(
                        root, width, height, emptyList(),
                    )
                    val target = snapshot.element(id) ?: return null
                    if (target.bounds != bounds || target.viewId != node.viewIdResourceName ||
                        !target.editable || target.password
                    ) return null
                    continue
                }
                "text", "desc", "description" -> continue
                else -> return null
            }
            if (actual != expected) return null
        }
        // Keep single-key entry within this exact field. The active window
        // can be on a different display, even in the same application.
        val value = automationInputValue(node.text, text)
        if (!guard()) return null
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        })
    }

    private fun belongsToRootPackage(node: AccessibilityNodeInfo, root: AccessibilityNodeInfo): Boolean {
        val rootPkg = root.packageName?.toString().orEmpty()
        if (rootPkg.isBlank()) return true
        val nodePkg = node.packageName?.toString().orEmpty()
        return nodePkg.isBlank() || nodePkg == rootPkg
    }

    private fun isTextInputCapable(node: AccessibilityNodeInfo): Boolean {
        val className = node.className?.toString().orEmpty()
        return node.isEditable ||
                className.contains("EditText", ignoreCase = true) ||
                supportsTextInputActions(node)
    }

    private fun supportsTextInputActions(node: AccessibilityNodeInfo): Boolean =
        node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }

    suspend fun clickAwait(x: Float, y: Float, durationMs: Long = 60L): Boolean =
        swipeAwait(x, y, x, y, durationMs)

    suspend fun swipeAwait(
            startX: Float,
            startY: Float,
            endX: Float,
            endY: Float,
            durationMs: Long = 300L,
    ): Boolean {
        val p =
                Path().apply {
                    moveTo(startX, startY)
                    lineTo(endX, endY)
                }
        val stroke = GestureDescription.StrokeDescription(p, 0, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureAwait(gesture)
    }

    fun lastWindowEventTime(): Long = lastWindowEventTimeMs

    private suspend fun dispatchGestureAwait(gesture: GestureDescription): Boolean {
        return suspendCancellableCoroutine { cont ->
            val accepted =
                    dispatchGesture(
                            gesture,
                            object : GestureResultCallback() {
                                override fun onCompleted(gestureDescription: GestureDescription?) {
                                    if (cont.isActive) cont.resume(true)
                                }

                                override fun onCancelled(gestureDescription: GestureDescription?) {
                                    if (cont.isActive) cont.resume(false)
                                }
                            },
                            null
                    )
            if (!accepted) {
                if (cont.isActive) cont.resume(false)
            }
        }
    }
}

internal fun automationInputValue(current: CharSequence?, requested: String): String =
    if (requested.length == 1 && !current.isNullOrBlank() && current.length < 4096) current.toString() + requested
    else requested
