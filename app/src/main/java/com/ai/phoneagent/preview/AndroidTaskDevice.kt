package com.ai.phoneagent.preview

import android.content.Context
import com.ai.phoneagent.AutomationOverlay
import com.ai.phoneagent.PhoneAgentAccessibilityService
import com.ai.phoneagent.ShizukuBridge
import com.ai.phoneagent.core.agent.ParsedAgentAction
import com.ai.phoneagent.core.automation.AndroidScreenDriver
import com.ai.phoneagent.core.automation.DispatchResult
import com.ai.phoneagent.core.automation.ScreenMode
import com.ai.phoneagent.core.automation.ScreenObservation
import com.ai.phoneagent.core.cache.ScreenshotManager
import com.ai.phoneagent.core.cache.ScreenshotOverlayGuard
import com.ai.phoneagent.core.executor.ActionExecutor
import com.ai.phoneagent.core.tools.AppPackageManager
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import android.os.SystemClock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal interface TaskDevice : AutoCloseable {
    fun prepare(): Boolean
    fun resolve(target: String): String
    suspend fun observe(image: Boolean): JsonObject
    suspend fun dispatch(effect: JsonObject): JsonObject
    fun image(): PhoneAgentAccessibilityService.ScreenshotData?
}

internal class AndroidTaskDevice(
    private val context: Context,
    private val service: PhoneAgentAccessibilityService,
    private val spec: RunSpec,
    private val apps: AppPackageManager,
    overlay: AutomationOverlay,
    guard: ScreenshotOverlayGuard,
    started: Long,
    private val isStopping: () -> Boolean,
) : TaskDevice {
    private val driver = AndroidScreenDriver(
        context, service, spec.mode, spec.config,
        ScreenshotManager(spec.config.copy(enableScreenshotCache = false, screenshotThrottleMinIntervalMs = 0), guard),
        ActionExecutor(context, spec.config, overlay, apps), spec.runId, started, {}, preview = true,
    )
    private var current: ScreenObservation? = null
    private var lastFrameAt = 0L

    private suspend fun read(image: Boolean, expected: ScreenObservation? = current): ScreenObservation {
        // AccessibilityService.takeScreenshot is rate limited, including confirmation rechecks.
        if (image && spec.mode == ScreenMode.ACCESSIBILITY) {
            delay((350L - (SystemClock.elapsedRealtime() - lastFrameAt)).coerceAtLeast(0))
            lastFrameAt = SystemClock.elapsedRealtime()
        }
        return driver.observeTarget(image, expected?.target.takeIf { image })
    }

    private fun connected() = PhoneAgentAccessibilityService.instance === service &&
        (spec.mode == ScreenMode.ACCESSIBILITY || ShizukuBridge.isShizukuAvailable())

    override fun prepare(): Boolean {
        if (!connected()) return false
        apps.initializeCache(context)
        return driver.prepare()
    }

    override fun resolve(target: String): String {
        val name = target.trim()
        val pkg = if (name.matches(PACKAGE)) name else apps.resolveExactPackage(name)
        return pkg?.takeIf { it != context.packageName && context.packageManager.getLaunchIntentForPackage(it)?.component?.packageName == it }.orEmpty()
    }

    override fun image() = current?.image

    private fun key(o: ScreenObservation): String {
        if (o.target == null) return if (spec.mode == ScreenMode.VIRTUAL) "no-virtual-target" else ""
        val md = MessageDigest.getInstance("SHA-256")
        md.update("${o.target}/${o.width}x${o.height}".toByteArray())
        o.snapshot?.treeIdentity?.let { md.update(it.toByteArray()) }
        o.image?.let { md.update(it.base64Png.toByteArray()) }
        return android.util.Base64.encodeToString(md.digest(), android.util.Base64.NO_WRAP)
    }

    override suspend fun observe(image: Boolean): JsonObject {
        if (!connected()) throw TaskDeviceUnavailable()
        val o = read(image)
        current = o
        val screen = o.snapshot
        val sensitive = screen?.protectedContent == true
        val host = o.target?.packageName == context.packageName
        val signature = key(o)
        return buildJsonObject {
            put("type", "observed")
            put("observation", buildJsonObject {
                put("key", signature)
                // The next observation starts text-only, even after an image-based decision.
                put("contentKey", if (o.image == null) signature else key(o.copy(image = null)))
                put("package", o.target?.packageName.orEmpty())
                put("text", if (host || sensitive || o.target == null || screen?.elements.isNullOrEmpty()) "" else screen.text)
                put("hasImage", o.image != null)
                put("poorTree", screen?.poorTree != false)
                put("protected", sensitive)
                put("host", host)
                put("focused", o.target?.inputFocused == true)
                put("width", o.width)
                put("height", o.height)
                put("targets", buildJsonObject {
                    if (!host && !sensitive) screen?.elements?.forEach {
                        put(it.id.toString(), it.label)
                    }
                })
            })
        }
    }

    override suspend fun dispatch(effect: JsonObject): JsonObject {
        val a = effect.getValue("action").jsonObject
        val name = a.string("name")
        val fields = a.getValue("fields").jsonObject.mapValues { it.value.jsonPrimitive.content }
        val action = ParsedAgentAction("do", name, fields)
        if (!connected() || isStopping()) return dispatchEvent("DENIED")
        val expected = effect.string("key")
        val previous = current
        current = null
        val observation = if (name == "launch") {
            if (fields["package"].isNullOrBlank()) return dispatchEvent("INVALID_ARGUMENT")
            null
        } else {
            if (previous?.target == null || expected.isBlank() || key(previous) != expected) return dispatchEvent("STALE")
            // Re-read even without a window notification. Never apply a previous approval to a new page.
            if (previous.target.packageName == context.packageName) return dispatchEvent("DENIED")
            val fresh = read(previous.image != null, previous)
            if (fresh.target == null || key(fresh) != expected) return dispatchEvent("STALE")
            if (spec.mode == ScreenMode.VIRTUAL && fresh.image == null) return dispatchEvent("STALE")
            if (fresh.snapshot?.protectedContent == true) return dispatchEvent("DENIED")
            if (name == "type" && !fresh.target.inputFocused) return dispatchEvent("FOCUS_REQUIRED")
            val id = fields["id"]?.toIntOrNull()
            if (id != null && fresh.snapshot?.element(id) == null) return dispatchEvent("TARGET_NOT_FOUND")
            fresh
        }
        val job = currentCoroutineContext()
        val dispatched = driver.execute(action, observation) { job.ensureActive(); !isStopping() && connected() }
        return dispatchEvent(when (dispatched) {
            DispatchResult.UNKNOWN -> "OUTCOME_UNKNOWN"
            DispatchResult.REFUSED -> "DENIED"
            else -> dispatched.name
        })
    }

    override fun close() {
        current = null
        driver.close()
    }

    private companion object {
        val PACKAGE = Regex("[a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z0-9_]+)+")
    }
}
