/*
 * Aries AI - Android UI Automation Framework
 * Copyright (C) 2025-2026 ZG0704666
 *
 * Licensed under AGPL-3.0. See LICENSE for details.
 */
package com.ai.phoneagent

import com.ai.phoneagent.data.preferences.VirtualDisplayConfigRepository.Display
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import android.view.KeyEvent
import android.view.Surface
import com.ai.phoneagent.input.VirtualAsyncInputInjector
import com.ai.phoneagent.vdiso.ShizukuVirtualDisplayEngine
import java.io.ByteArrayOutputStream

/** One isolated display per run. Never redirect input to the default display. */
object VirtualDisplayController {

    private const val TAG = "AriesVirtualDisplay"

    @Volatile private var displayGeneration = 0L
    @Volatile private var activeDisplayId: Int? = null
    @Volatile private var requested = Display()
    @Volatile private var virtualDisplayEngine: ShizukuVirtualDisplayEngine? = null

    @Synchronized
    fun initialize(engine: ShizukuVirtualDisplayEngine) {
        val current = virtualDisplayEngine
        check(current == null || current === engine) {
            "VirtualDisplayController already initialized with a different engine"
        }
        virtualDisplayEngine = engine
    }

    private fun engine(): ShizukuVirtualDisplayEngine =
        checkNotNull(virtualDisplayEngine) {
            "VirtualDisplayController must be initialized after Koin startup"
        }

    /** 检查虚拟屏是否已启动并可用 */
    fun isVirtualDisplayStarted(): Boolean = (activeDisplayId ?: 0) > 0

    /** 获取当前活动的 displayId */
    fun getDisplayId(): Int? = activeDisplayId

    internal fun generation(): Long = displayGeneration

    internal fun latestFrameTime(): Long = engine().getLatestFrameTimeMs()

    @Synchronized
    internal fun bindPreview(displayId: Int, generation: Long, surface: Surface?): Boolean {
        if (activeDisplayId != displayId || displayGeneration != generation) return false
        return if (surface == null) engine().restoreOutputSurfaceToImageReader().isSuccess
        else engine().setOutputSurface(surface).isSuccess
    }

    @Synchronized
    internal fun cleanupSession(displayId: Int, generation: Long) {
        if (activeDisplayId != displayId || displayGeneration != generation) return
        activeDisplayId = null
        runCatching { engine().stop() }
        restoreFocusToDefaultDisplayNow()
    }

    /** The GL frame dimensions can arrive asynchronously. Never block the panel on storage. */
    fun getContentSizeBestEffort(): Pair<Int, Int> {
        val latest = runCatching { engine().getLatestContentSize() }.getOrNull()
        val lw = latest?.first ?: 0
        val lh = latest?.second ?: 0
        if (lw > 0 && lh > 0) return lw to lh

        return requested.let { it.width to it.height }
    }

    @Synchronized
    internal fun prepareForTask(display: Display): Int? {
        fun unavailable(): Int? {
            if (activeDisplayId != null) engine().stop()
            activeDisplayId = null
            return null
        }

        Log.i(
                TAG,
                "prepareForTask: start, pingBinder=${ShizukuBridge.pingBinder()}, hasPermission=${ShizukuBridge.hasPermission()}"
        )

        // 检查 Shizuku 权限
        if (!ShizukuBridge.pingBinder()) {
            Log.e(TAG, "Shizuku binder not ready - please start Shizuku app first")
            return unavailable()
        }
        if (!ShizukuBridge.hasPermission()) {
            Log.e(TAG, "Shizuku permission not granted - please grant permission in Shizuku app")
            return unavailable()
        }

        Log.i(TAG, "Shizuku permission OK, checking existing display...")

        // 检查是否已存在可用的虚拟屏
        val existing = activeDisplayId
        if (existing != null && engine().isStarted()) {
            return existing
        }

        val (vdW, vdH, vdDpi) = display
        // 使用 Shizuku VirtualDisplay 引擎创建虚拟屏
        Log.i(TAG, "Creating VirtualDisplay: size=${vdW}x${vdH}, dpi=$vdDpi")
        val r =
                engine().ensureStarted(
                        ShizukuVirtualDisplayEngine.Args(
                                name = "Aries-Virtual",
                                width = vdW,
                                height = vdH,
                                dpi = vdDpi,
                                refreshRate = 0f,
                                rotatesWithContent = false,
                                ownerPackage = "com.android.shell",
                        )
                )

        if (r.isSuccess) {
            val did = r.getOrNull()?.takeIf { it > 0 } ?: return unavailable()
            Log.i(TAG, "VirtualDisplay created successfully: displayId=$did")
            displayGeneration++
            requested = display
            activeDisplayId = did

            return did
        }

        Log.w(TAG, "ShizukuVirtualDisplayEngine.ensureStarted failed", r.exceptionOrNull())
        return unavailable()
    }

    /** 截图并返回非黑帧的 Base64 PNG 字符串 */
    @JvmStatic
    fun screenshotPngBase64NonBlack(
            maxWaitMs: Long = 1500L,
            pollIntervalMs: Long = 80L,
    ): String {
        val did = activeDisplayId ?: return ""
        if (!engine().isStarted()) return ""
        // 严格隔离模式：截图不抢焦点，避免主屏物理按键被路由到虚拟屏

        val deadline = SystemClock.uptimeMillis() + maxWaitMs
        var lastBmp: Bitmap? = null
        while (SystemClock.uptimeMillis() <= deadline) {
            val bmp = engine().captureLatestBitmap().getOrNull()
            if (bmp != null) {
                lastBmp?.recycle()
                lastBmp = bmp
                if (!isLikelyBlackBitmap(bmp)) {
                    return try {
                        val baos = ByteArrayOutputStream()
                        bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
                        val bytes = baos.toByteArray()
                        if (bytes.isEmpty()) "" else Base64.encodeToString(bytes, Base64.NO_WRAP)
                    } catch (_: Exception) {
                        ""
                    } finally {
                        runCatching { bmp.recycle() }
                    }
                }
            }
            try {
                Thread.sleep(pollIntervalMs)
            } catch (_: InterruptedException) {
                break
            }
        }
        runCatching { lastBmp?.recycle() }
        return ""
    }

    /** 立即恢复焦点到主屏（display 0）。 用于 Activity 启动后、任务结束、虚拟屏清理等场景。 */
    @JvmStatic
    fun restoreFocusToDefaultDisplayNow() {
        runCatching { engine().restoreFocusToDefaultDisplay() }
    }

    private val asyncInputInjector by lazy { VirtualAsyncInputInjector() }

    /** 注入点击事件（best-effort）。@return 是否已发起注入（不代表事件已生效；异步注入无法回报）。 */
    @JvmStatic
    fun injectTapBestEffort(displayId: Int, x: Int, y: Int): Boolean {
        if (displayId <= 0) return false
        if (!ShizukuBridge.pingBinder() || !ShizukuBridge.hasPermission()) return false

        val downTime = SystemClock.uptimeMillis()
        return runCatching {
            asyncInputInjector.injectSingleTouchAsync(
                    displayId,
                    downTime,
                    x.toFloat(),
                    y.toFloat(),
                    android.view.MotionEvent.ACTION_DOWN
            )
            asyncInputInjector.injectSingleTouchAsync(
                    displayId,
                    downTime,
                    x.toFloat(),
                    y.toFloat(),
                    android.view.MotionEvent.ACTION_UP
            )
            true
        }.getOrDefault(false)
    }

    /** 注入滑动事件（best-effort） */
    @JvmStatic
    fun injectSwipeBestEffort(
            displayId: Int,
            startX: Int,
            startY: Int,
            endX: Int,
            endY: Int,
            durationMs: Long
    ): Boolean {
        if (displayId <= 0) return false
        if (!ShizukuBridge.pingBinder() || !ShizukuBridge.hasPermission()) return false

        val downTime = SystemClock.uptimeMillis()
        val dur = durationMs.coerceAtLeast(1)
        return runCatching {
            asyncInputInjector.injectSingleTouchAsync(
                    displayId,
                    downTime,
                    startX.toFloat(),
                    startY.toFloat(),
                    android.view.MotionEvent.ACTION_DOWN
            )
            val startTime = SystemClock.uptimeMillis()
            val endTime = startTime + dur
            while (SystemClock.uptimeMillis() < endTime) {
                val elapsed = SystemClock.uptimeMillis() - startTime
                val frac = (elapsed.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                val ix = (startX + (endX - startX) * frac).toInt()
                val iy = (startY + (endY - startY) * frac).toInt()
                asyncInputInjector.injectSingleTouchAsync(
                        displayId,
                        downTime,
                        ix.toFloat(),
                        iy.toFloat(),
                        android.view.MotionEvent.ACTION_MOVE
                )
                try {
                    Thread.sleep(16L)
                } catch (_: Exception) {}
            }
            asyncInputInjector.injectSingleTouchAsync(
                    displayId,
                    downTime,
                    endX.toFloat(),
                    endY.toFloat(),
                    android.view.MotionEvent.ACTION_UP
            )
            true
        }.getOrDefault(false)
    }

    /** 注入长按事件（best-effort） */
    @JvmStatic
    fun injectLongPressBestEffort(displayId: Int, x: Int, y: Int, durationMs: Long): Boolean {
        if (displayId <= 0) return false
        if (!ShizukuBridge.pingBinder() || !ShizukuBridge.hasPermission()) return false

        val downTime = SystemClock.uptimeMillis()
        val holdMs = durationMs.coerceAtLeast(1L)
        return runCatching {
            asyncInputInjector.injectSingleTouchAsync(
                    displayId,
                    downTime,
                    x.toFloat(),
                    y.toFloat(),
                    android.view.MotionEvent.ACTION_DOWN
            )
            try {
                Thread.sleep(holdMs)
            } catch (_: InterruptedException) {}
            asyncInputInjector.injectSingleTouchAsync(
                    displayId,
                    downTime,
                    x.toFloat(),
                    y.toFloat(),
                    android.view.MotionEvent.ACTION_UP
            )
            true
        }.getOrDefault(false)
    }

    /** 注入返回事件（best-effort） */
    @JvmStatic
    fun injectBackBestEffort(displayId: Int): Boolean {
        if (displayId <= 0) return false
        if (!ShizukuBridge.pingBinder() || !ShizukuBridge.hasPermission()) return false
        return runCatching {
            asyncInputInjector.injectKeyEventAsync(
                    displayId,
                    KeyEvent.KEYCODE_BACK,
                    KeyEvent.ACTION_DOWN
            )
            asyncInputInjector.injectKeyEventAsync(
                    displayId,
                    KeyEvent.KEYCODE_BACK,
                    KeyEvent.ACTION_UP
            )
            true
        }.getOrDefault(false)
    }

    /** 注入 Home 事件（best-effort） */
    @JvmStatic
    fun injectHomeBestEffort(displayId: Int): Boolean {
        if (displayId <= 0) return false
        if (!ShizukuBridge.pingBinder() || !ShizukuBridge.hasPermission()) return false
        return runCatching {
            asyncInputInjector.injectKeyEventAsync(
                    displayId,
                    KeyEvent.KEYCODE_HOME,
                    KeyEvent.ACTION_DOWN
            )
            asyncInputInjector.injectKeyEventAsync(
                    displayId,
                    KeyEvent.KEYCODE_HOME,
                    KeyEvent.ACTION_UP
            )
            true
        }.getOrDefault(false)
    }

    private fun isLikelyBlackBitmap(bmp: Bitmap): Boolean {
        return runCatching {
            val w = bmp.width
            val h = bmp.height
            if (w <= 0 || h <= 0) return@runCatching true

            val sampleX = 32
            val sampleY = 32
            val stepX = maxOf(1, w / sampleX)
            val stepY = maxOf(1, h / sampleY)
            var nonBlack = 0
            var total = 0

            var y = 0
            while (y < h) {
                var x = 0
                while (x < w) {
                    val c = bmp.getPixel(x, y)
                    val r = (c shr 16) and 0xFF
                    val g = (c shr 8) and 0xFF
                    val b = c and 0xFF
                    if (r > 10 || g > 10 || b > 10) {
                        nonBlack++
                        if (nonBlack >= 20) {
                            return@runCatching false
                        }
                    }
                    total++
                    x += stepX
                }
                y += stepY
            }
            total > 0 && nonBlack < 20
        }
                .getOrElse { true }
    }
}
