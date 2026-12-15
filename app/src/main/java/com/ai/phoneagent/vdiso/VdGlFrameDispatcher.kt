package com.ai.phoneagent.vdiso

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * VirtualDisplay 帧分发器（OpenGL）。
 *
 * **用途**
 * - 将 VirtualDisplay 的输出绑定到内部 `SurfaceTexture`（OES 外部纹理），在 GL 线程中进行两路分发：
 * - 预览输出：渲染到可选的 `previewSurface`（悬浮窗 TextureView/SurfaceView）。
 * - 截图输出：从离屏 EGL Pbuffer 同步读取当前纹理。没有悬浮预览也会接收新帧。
 * - 目标：实现"预览与截图互不干扰"，同时减少频繁的 bitmap 拷贝开销。
 *
 * **引用路径（常见）**
 * - `ShizukuVirtualDisplayEngine`：启动时创建并持有本分发器。
 *
 * **使用注意事项**
 * - EGL/GL 资源必须在同一线程创建与释放：本类使用 `HandlerThread` 维护 GL 线程。
 * - 预览 Surface 可能随 UI 生命周期变化：设置/清空预览时需确保线程安全与资源释放。
 */
class VdGlFrameDispatcher {

    private var width: Int = 0
    private var height: Int = 0

    @Volatile private var inputSurfaceTexture: SurfaceTexture? = null

    @Volatile private var inputSurface: Surface? = null

    private var pixels: ByteBuffer? = null

    @Volatile private var previewSurface: Surface? = null

    @Volatile private var glThread: HandlerThread? = null

    @Volatile private var glHandler: Handler? = null

    @Volatile private var eglDisplay: EGLDisplay? = null

    @Volatile private var eglContext: EGLContext? = null

    @Volatile private var eglConfig: EGLConfig? = null

    @Volatile private var eglPreviewSurface: EGLSurface? = null

    @Volatile private var eglPbufferSurface: EGLSurface? = null

    @Volatile private var program: Int = 0

    @Volatile private var aPos: Int = -1

    @Volatile private var aTex: Int = -1

    @Volatile private var uTex: Int = -1

    @Volatile private var uSTMatrix: Int = -1

    @Volatile private var oesTexId: Int = 0

    @Volatile private var lastFrameTimeMs: Long = 0L
    @Volatile private var lastPreviewRenderTimeMs: Long = 0L

    @Volatile private var initError: Throwable? = null

    fun start(targetWidth: Int, targetHeight: Int) {
        check(glThread == null) { "Dispatcher is already running" }
        width = targetWidth
        height = targetHeight
        initError = null

        val ht = HandlerThread("VdIsoGL")
        ht.start()
        glThread = ht
        glHandler = Handler(ht.looper)

        glHandler?.post {
            try {
                initGlOnThread()
            } catch (t: Throwable) {
                initError = t
                Log.e("AriesVdGl", "initGlOnThread failed", t)
            }
        }

        // 等待初始化完成或超时
        val deadline = SystemClock.uptimeMillis() + 2000L
        while (SystemClock.uptimeMillis() < deadline) {
            if (initError != null) {
                Log.e("AriesVdGl", "GL init error: $initError")
                break
            }
            if (inputSurface != null) {
                break
            }
            Thread.sleep(10L)
        }
    }

    fun stop() {
        val handler = glHandler ?: return
        val thread = glThread
        glHandler = null
        // Release on the owner thread, after the last pending GL read has finished.
        // Clearing SurfaceTexture here would leak it before releaseGlOnThread can run.
        handler.post {
            releaseGlOnThread()
            width = 0
            height = 0
            lastFrameTimeMs = 0L
            lastPreviewRenderTimeMs = 0L
            glThread = null
        }
        thread?.quitSafely()
    }

    fun getInputSurface(): Surface? = inputSurface.takeIf { glHandler != null }

    fun getLatestFrameTimeMs(): Long = lastFrameTimeMs

    fun getContentSize(): Pair<Int, Int> = width to height

    fun setPreviewSurface(surface: Surface?) {
        val h = glHandler ?: return
        h.post { setPreviewSurfaceOnThread(surface) }
    }

    fun captureBitmapBlocking(timeoutMs: Long = 1500L): Bitmap? {
        val handler = glHandler ?: return null
        val result = CompletableFuture<Bitmap?>()
        val posted = handler.post {
            if (result.isDone || glHandler !== handler) return@post
            val bitmap = runCatching { captureBitmapOnThread() }
                .onFailure { Log.w("AriesVdGl", "Virtual display readback failed", it) }
                .getOrNull()
            if (!result.complete(bitmap)) bitmap?.recycle()
        }
        if (!posted) return null
        try {
            return result.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (_: TimeoutException) {
            Log.w("AriesVdGl", "Virtual display readback timed out")
        }
        // Whichever side loses the race must release any late bitmap.
        if (!result.complete(null)) result.getNow(null)?.recycle()
        return null
    }

    private fun initGlOnThread() {
        Log.i("AriesVdGl", "initGlOnThread: starting EGL init...")
        val d = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        eglDisplay = d
        if (d == EGL14.EGL_NO_DISPLAY) {
            Log.e("AriesVdGl", "EGL_NO_DISPLAY")
            throw IllegalStateException("EGL_NO_DISPLAY")
        }
        Log.i("AriesVdGl", "EGL display obtained: $d")

        val version = IntArray(2)
        if (!EGL14.eglInitialize(d, version, 0, version, 1)) {
            throw IllegalStateException("eglInitialize failed")
        }

        val attribList =
                intArrayOf(
                        EGL14.EGL_RED_SIZE,
                        8,
                        EGL14.EGL_GREEN_SIZE,
                        8,
                        EGL14.EGL_BLUE_SIZE,
                        8,
                        EGL14.EGL_ALPHA_SIZE,
                        8,
                        EGL14.EGL_RENDERABLE_TYPE,
                        EGL14.EGL_OPENGL_ES2_BIT,
                        EGL14.EGL_SURFACE_TYPE,
                        EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
                        EGL14.EGL_NONE,
                )

        val configs = arrayOfNulls<EGLConfig>(1)
        val num = IntArray(1)
        if (!EGL14.eglChooseConfig(d, attribList, 0, configs, 0, configs.size, num, 0)) {
            throw IllegalStateException("eglChooseConfig failed")
        }
        val cfg = configs[0] ?: throw IllegalStateException("No EGLConfig")
        eglConfig = cfg

        val ctxAttrib = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        val ctx = EGL14.eglCreateContext(d, cfg, EGL14.EGL_NO_CONTEXT, ctxAttrib, 0)
        eglContext = ctx
        if (ctx == null || ctx == EGL14.EGL_NO_CONTEXT)
                throw IllegalStateException("eglCreateContext failed")

        // 任何 GLES* 调用前必须持有 current 的 EGL 上下文。
        // 同尺寸的离屏 Pbuffer 用于读取虚拟屏，避免从异步缓冲队列误取上一帧。
        val pbufferAttrib =
                intArrayOf(
                        EGL14.EGL_WIDTH,
                        width,
                        EGL14.EGL_HEIGHT,
                        height,
                        EGL14.EGL_NONE,
                )
        val pb = EGL14.eglCreatePbufferSurface(d, cfg, pbufferAttrib, 0)
        if (pb == null || pb == EGL14.EGL_NO_SURFACE) {
            throw IllegalStateException("eglCreatePbufferSurface failed")
        }
        eglPbufferSurface = pb
        if (!EGL14.eglMakeCurrent(d, pb, pb, ctx)) {
            throw IllegalStateException("eglMakeCurrent(pbuffer) failed")
        }

        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        oesTexId = tex[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
        GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_MIN_FILTER,
                GLES20.GL_LINEAR
        )
        GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_MAG_FILTER,
                GLES20.GL_LINEAR
        )
        GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_WRAP_S,
                GLES20.GL_CLAMP_TO_EDGE
        )
        GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_WRAP_T,
                GLES20.GL_CLAMP_TO_EDGE
        )

        val st = SurfaceTexture(oesTexId)
        st.setDefaultBufferSize(width, height)
        val callbackHandler = checkNotNull(glHandler)
        st.setOnFrameAvailableListener({ texture ->
            if (glHandler !== callbackHandler) return@setOnFrameAvailableListener
            // The callback, readback and preview share the same GL handler. Never
            // wait for a callback on that handler. Consume buffers even without a
            // preview so the display producer cannot stall on a full buffer queue.
            try {
                texture.updateTexImage()
                val now = SystemClock.uptimeMillis()
                lastFrameTimeMs = now
                val preview = eglPreviewSurface ?: return@setOnFrameAvailableListener
                if (now - lastPreviewRenderTimeMs >= PREVIEW_FRAME_INTERVAL_MS &&
                    renderLatestToSurface(preview, readback = false)
                ) lastPreviewRenderTimeMs = now
            } catch (e: RuntimeException) {
                Log.w("AriesVdGl", "Could not consume virtual display frame", e)
            }
        }, callbackHandler)

        inputSurfaceTexture = st
        program = createProgram(VS, FS)
        aPos = GLES20.glGetAttribLocation(program, "aPos")
        aTex = GLES20.glGetAttribLocation(program, "aTex")
        uTex = GLES20.glGetUniformLocation(program, "uTex")
        uSTMatrix = GLES20.glGetUniformLocation(program, "uSTMatrix")
        inputSurface = Surface(st)
    }

    private fun releaseGlOnThread() {
        runCatching { setPreviewSurfaceOnThread(null) }

        runCatching {
            eglPbufferSurface?.let { s ->
                val d = eglDisplay
                if (d != null) {
                    EGL14.eglDestroySurface(d, s)
                }
            }
        }
        eglPbufferSurface = null

        val st = inputSurfaceTexture
        inputSurfaceTexture = null
        runCatching { st?.release() }

        runCatching { inputSurface?.release() }
        inputSurface = null

        pixels = null

        if (program != 0) {
            runCatching { GLES20.glDeleteProgram(program) }
            program = 0
        }

        if (oesTexId != 0) {
            val arr = intArrayOf(oesTexId)
            runCatching { GLES20.glDeleteTextures(1, arr, 0) }
            oesTexId = 0
        }

        val d = eglDisplay
        val c = eglContext
        eglDisplay = null
        eglContext = null
        eglConfig = null

        if (d != null) {
            runCatching {
                EGL14.eglMakeCurrent(
                        d,
                        EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_CONTEXT
                )
            }
            if (c != null && c != EGL14.EGL_NO_CONTEXT) {
                runCatching { EGL14.eglDestroyContext(d, c) }
            }
            runCatching { EGL14.eglTerminate(d) }
        }
    }

    private fun setPreviewSurfaceOnThread(surface: Surface?) {
        val d = eglDisplay ?: return
        val cfg = eglConfig ?: return

        val old = eglPreviewSurface
        eglPreviewSurface = null
        if (old != null) {
            eglPbufferSurface?.let { EGL14.eglMakeCurrent(d, it, it, eglContext) }
            runCatching { EGL14.eglDestroySurface(d, old) }
        }

        val oldSurface = previewSurface
        previewSurface = surface
        if (oldSurface != null && oldSurface !== surface) {
            runCatching { oldSurface.release() }
        }
        if (surface == null) return

        val attrib = intArrayOf(EGL14.EGL_NONE)
        val es = EGL14.eglCreateWindowSurface(d, cfg, surface, attrib, 0)
        if (es == null || es == EGL14.EGL_NO_SURFACE) {
            return
        }
        eglPreviewSurface = es
        lastPreviewRenderTimeMs = 0L
        if (lastFrameTimeMs != 0L) renderLatestToSurface(es, readback = false)
    }

    private fun captureBitmapOnThread(): Bitmap? {
        val surface = eglPbufferSurface ?: return null
        if (lastFrameTimeMs == 0L || !renderLatestToSurface(surface, readback = true)) return null
        val data = pixels ?: ByteBuffer.allocateDirect(width * height * 4).also { pixels = it }
        data.clear()
        GLES20.glReadPixels(0, 0, width, height, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, data)
        val error = GLES20.glGetError()
        if (error != GLES20.GL_NO_ERROR) {
            Log.w("AriesVdGl", "glReadPixels failed: $error")
            return null
        }
        data.rewind()
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            copyPixelsFromBuffer(data)
        }
    }

    private fun renderLatestToSurface(eglSurface: EGLSurface, readback: Boolean): Boolean {
        val d = eglDisplay ?: return false
        val ctx = eglContext ?: return false
        val st = inputSurfaceTexture ?: return false
        if (eglSurface == EGL14.EGL_NO_SURFACE || ctx == EGL14.EGL_NO_CONTEXT) return false
        if (!EGL14.eglMakeCurrent(d, eglSurface, eglSurface, ctx)) return false

        // 查询 EGL surface 的真实尺寸（TextureView 窗口 surface 未必与虚拟内容
        // 尺寸 1:1 对应）。
        // 始终全表面渲染（不加黑边）：由 UI 侧保证正确的宽高比。
        val surfaceW = queryEglSurfaceInt(d, eglSurface, EGL14.EGL_WIDTH).takeIf { it > 0 } ?: width
        val surfaceH = queryEglSurfaceInt(d, eglSurface, EGL14.EGL_HEIGHT).takeIf { it > 0 } ?: height

        GLES20.glViewport(0, 0, surfaceW, surfaceH)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glUseProgram(program)

        val vertices =
                floatArrayOf(
                        -1f,
                        -1f,
                        1f,
                        -1f,
                        -1f,
                        1f,
                        1f,
                        1f,
                )
        // glReadPixels starts at the bottom left. Invert only readback, keeping the
        // TextureView and Android Bitmap in the same top-left coordinate system.
        val tex = if (readback) {
            floatArrayOf(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f)
        } else {
            floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)
        }

        val vb =
                java.nio.ByteBuffer.allocateDirect(vertices.size * 4)
                        .order(java.nio.ByteOrder.nativeOrder())
                        .asFloatBuffer()
        vb.put(vertices).position(0)

        val tb =
                java.nio.ByteBuffer.allocateDirect(tex.size * 4)
                        .order(java.nio.ByteOrder.nativeOrder())
                        .asFloatBuffer()
        tb.put(tex).position(0)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
        GLES20.glUniform1i(uTex, 0)

        // 通过片元着色器应用 SurfaceTexture 变换矩阵（裁剪留边 / 朝向）。
        val m = FloatArray(16)
        st.getTransformMatrix(m)
        GLES20.glUniformMatrix4fv(uSTMatrix, 1, false, m, 0)

        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, vb)
        GLES20.glEnableVertexAttribArray(aTex)
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 0, tb)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aTex)

        if (readback) return true
        // 多数驱动要求在交换缓冲前先设置呈现时间。
        EGLExt.eglPresentationTimeANDROID(d, eglSurface, System.nanoTime())
        return EGL14.eglSwapBuffers(d, eglSurface)
    }

    private fun queryEglSurfaceInt(display: EGLDisplay, surface: EGLSurface, what: Int): Int {
        val out = IntArray(1)
        return if (EGL14.eglQuerySurface(display, surface, what, out, 0)) out[0] else 0
    }

    private fun createProgram(vsSrc: String, fsSrc: String): Int {
        val vs = loadShader(GLES20.GL_VERTEX_SHADER, vsSrc)
        val fs = loadShader(GLES20.GL_FRAGMENT_SHADER, fsSrc)
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, vs)
        GLES20.glAttachShader(p, fs)
        GLES20.glLinkProgram(p)
        val link = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, link, 0)
        if (link[0] == 0) {
            val log = GLES20.glGetProgramInfoLog(p)
            GLES20.glDeleteProgram(p)
            throw IllegalStateException("link failed: $log")
        }
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        return p
    }

    private fun loadShader(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        val fixed = src.trimIndent().trim()
        GLES20.glShaderSource(s, fixed)
        GLES20.glCompileShader(s)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(s)
            GLES20.glDeleteShader(s)
            val kind = if (type == GLES20.GL_VERTEX_SHADER) "vertex" else "fragment"
            throw IllegalStateException("compile failed ($kind): $log\n---source---\n$fixed")
        }
        return s
    }

    companion object {
        private const val PREVIEW_FRAME_INTERVAL_MS = 120L

        private const val VS =
                """attribute vec4 aPos;
attribute vec2 aTex;
varying vec2 vTex;
void main() {
    gl_Position = aPos;
    vTex = aTex;
}
"""

        private const val FS =
                """#extension GL_OES_EGL_image_external : require
precision mediump float;
varying vec2 vTex;
uniform samplerExternalOES uTex;
uniform mat4 uSTMatrix;
void main() {
    vec4 t = uSTMatrix * vec4(vTex, 0.0, 1.0);
    gl_FragColor = texture2D(uTex, t.xy);
}
"""
    }
}
