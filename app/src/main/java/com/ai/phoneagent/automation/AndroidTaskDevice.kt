package com.ai.phoneagent.automation

import android.content.Context
import com.ai.phoneagent.AutomationOverlay
import com.ai.phoneagent.PhoneAgentAccessibilityService
import com.ai.phoneagent.ShizukuBridge
import com.ai.phoneagent.core.automation.AndroidScreenDriver
import com.ai.phoneagent.core.automation.DispatchResult
import com.ai.phoneagent.core.automation.ScreenMode
import com.ai.phoneagent.core.automation.ScreenObservation
import com.ai.phoneagent.core.cache.ScreenshotManager
import com.ai.phoneagent.core.cache.ScreenshotOverlayGuard
import com.ai.phoneagent.core.automation.DeviceAction
import com.ai.phoneagent.core.tools.AppPackageManager
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal interface TaskDevice : AutoCloseable {
    suspend fun prepare(): Boolean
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
        context, service, spec.config,
        ScreenshotManager(guard),
        overlay, spec.runId, started, {},
    )
    private var current: ScreenObservation? = null
    // The reducer can observe again after an approval. Keep the model's original
    // frame until dispatch so a changed visual target cannot inherit that approval.
    private var decision: ScreenObservation? = null

    private fun connected() = PhoneAgentAccessibilityService.instance === service &&
        (spec.mode == ScreenMode.ACCESSIBILITY || ShizukuBridge.isShizukuAvailable())

    override suspend fun prepare(): Boolean {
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

    override suspend fun observe(image: Boolean): JsonObject {
        if (!connected()) throw TaskDeviceUnavailable()
        val o = driver.observeTarget(image, current?.target.takeIf { image })
        if (decision?.bindingKey != o.bindingKey) decision = o
        current = o
        val screen = o.snapshot
        val sensitive = screen?.protectedContent == true
        val host = o.target?.packageName == context.packageName
        val noTarget = if (spec.mode == ScreenMode.VIRTUAL && o.target == null) "no-virtual-target" else ""
        return buildJsonObject {
            put("type", "observed")
            put("observation", buildJsonObject {
                put("key", o.bindingKey.ifEmpty { noTarget })
                // The next observation starts text-only, even after an image-based decision.
                put("contentKey", o.contentKey.ifEmpty { noTarget })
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
        val action = DeviceAction(name, fields)
        if (!connected() || isStopping()) return dispatchEvent("DENIED")
        val expected = effect.string("key")
        val original = decision
        val previous = current
        decision = null
        current = null
        val observation = if (name == "launch") {
            if (fields["package"].isNullOrBlank()) return dispatchEvent("INVALID_ARGUMENT")
            null
        } else {
            if (previous?.target == null || original == null || expected.isBlank() || previous.bindingKey != expected) {
                return dispatchEvent("STALE")
            }
            // Re-read even without a window notification. Never apply a previous approval to a new page.
            if (previous.target.packageName == context.packageName) return dispatchEvent("DENIED")
            fields["id"]?.let { value ->
                val id = value.toIntOrNull() ?: return dispatchEvent("INVALID_ARGUMENT")
                if (previous.snapshot?.element(id) == null) return dispatchEvent("TARGET_NOT_FOUND")
            }
            if (!original.matchesAction(previous, action)) return dispatchEvent("STALE")
            val fresh = driver.observeTarget(previous.image != null, previous.target)
            if (fresh.snapshot?.protectedContent == true) return dispatchEvent("DENIED")
            if (fresh.target == null || !original.matchesAction(fresh, action)) return dispatchEvent("STALE")
            if (spec.mode == ScreenMode.VIRTUAL && fresh.image == null) return dispatchEvent("STALE")
            if (name == "type" && !fresh.target.inputFocused) return dispatchEvent("FOCUS_REQUIRED")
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
        decision = null
        driver.close()
    }

    private companion object {
        val PACKAGE = Regex("[a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z0-9_]+)+")
    }
}
