package com.ai.phoneagent.automation

import android.content.Context
import com.ai.phoneagent.AutomationOverlay
import com.ai.phoneagent.PhoneAgentAccessibilityService
import com.ai.phoneagent.ShizukuBridge
import com.ai.phoneagent.core.automation.AndroidScreenDriver
import com.ai.phoneagent.core.automation.DeviceAction
import com.ai.phoneagent.core.automation.alarm.PickerInfo
import com.ai.phoneagent.core.automation.alarm.alarmCells
import com.ai.phoneagent.core.automation.ListInfo
import com.ai.phoneagent.core.automation.ListPlan
import com.ai.phoneagent.core.automation.DispatchResult
import com.ai.phoneagent.core.automation.ScreenMode
import com.ai.phoneagent.core.automation.ScreenObservation
import com.ai.phoneagent.core.automation.ScreenPoint
import com.ai.phoneagent.core.automation.SwipePlan
import com.ai.phoneagent.core.cache.ScreenshotManager
import com.ai.phoneagent.core.cache.ScreenshotOverlayGuard
import com.ai.phoneagent.core.tools.AppPackageManager
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal interface TaskDevice : AutoCloseable {
    suspend fun prepare(background: Boolean): Boolean
    fun resolve(target: String, kind: String, pin: String?): String
    suspend fun observe(image: Boolean): JsonObject
    suspend fun dispatch(effect: JsonObject): JsonObject
    fun image(): PhoneAgentAccessibilityService.ScreenshotData?
}

internal class AndroidTaskDevice(
    private val context: Context,
    private val service: PhoneAgentAccessibilityService,
    private val spec: RunSpec,
    private val apps: AppPackageManager,
    private val overlay: AutomationOverlay,
    private val guard: ScreenshotOverlayGuard,
    private val started: Long,
    private val isStopping: () -> Boolean,
) : TaskDevice {
    private lateinit var driver: AndroidScreenDriver
    private var mode = spec.config.screenMode
    private var prepared = false
    private var current: ScreenObservation? = null
    // The reducer can observe again after an approval. Keep the model's original
    // frame until dispatch so a changed visual target cannot inherit that approval.
    private var decision: ScreenObservation? = null

    private fun disconnected() = when {
        PhoneAgentAccessibilityService.instance !== service -> "accessibility_lost"
        mode != ScreenMode.ACCESSIBILITY && !ShizukuBridge.isShizukuAvailable() -> "shizuku_lost"
        else -> null
    }

    private fun connected() = disconnected() == null

    override suspend fun prepare(background: Boolean): Boolean {
        if (::driver.isInitialized) {
            // Resume can revisit preparation, but a task cannot migrate to another display.
            if ((mode == ScreenMode.VIRTUAL) != background) return false
            if (prepared) return connected()
            driver.close()
        }
        mode = if (background) ScreenMode.VIRTUAL else spec.config.screenMode
        if ((mode == ScreenMode.VIRTUAL) != background || !connected()) return false
        driver = AndroidScreenDriver(
            context, service, spec.config.copy(screenMode = mode), ScreenshotManager(guard),
            overlay, spec.runId, started, {},
        )
        prepared = driver.prepare()
        return prepared
    }

    override fun resolve(target: String, kind: String, pin: String?) =
        apps.resolve(context, kind, target, pin)

    override fun image() = current?.image

    override suspend fun observe(image: Boolean): JsonObject {
        disconnected()?.let { return blocked(it) }
        if (!prepared) throw TaskDeviceUnavailable(mode)
        val o = driver.observeTarget(image, current?.target.takeIf { image })
        if (decision?.bindingKey != o.bindingKey) decision = o
        current = o
        val screen = o.snapshot
        val sensitive = screen?.protectedContent == true
        val host = o.target?.packageName == context.packageName
        val noTarget = if (mode == ScreenMode.VIRTUAL && o.target == null) "no-virtual-target" else ""
        return buildJsonObject {
            put("type", "observed")
            put("observation", buildJsonObject {
                put("key", o.bindingKey.ifEmpty { noTarget })
                if (!host && !sensitive && o.windowKey.isNotEmpty()) put("windowKey", o.windowKey)
                // The next observation starts text-only, even after an image-based decision.
                put("contentKey", o.contentKey.ifEmpty { noTarget })
                put("package", o.target?.packageName.orEmpty())
                put("hasImage", o.image != null)
                put("poorTree", screen?.poorTree != false)
                put("protected", sensitive)
                put("host", host)
                if (o.target?.systemWindow == true) put("systemWindow", true)
                put("focused", o.target?.inputFocused == true)
                put("width", o.width)
                put("height", o.height)
                if (!host && !sensitive && o.target != null && screen != null) {
                    if (spec.clockGoal?.let { it.verifyList && it.packageName == o.target.packageName } == true) {
                        put("alarmCells", screen.alarmCells())
                    }
                    screen.alarmPicker?.let { put("picker", Json.encodeToJsonElement(PickerInfo.serializer(), it.info)) }
                    put("lists", buildJsonArray {
                        for (region in screen.scrollRegions) {
                            add(Json.encodeToJsonElement(ListInfo.serializer(), region.info(o.width, o.height)))
                        }
                    })
                }
                if (!host && !sensitive && o.target != null && screen != null) {
                    put("targets", buildJsonObject {
                        screen.elements.forEach { put(it.id.toString(), it.label) }
                    })
                    put("controls", buildJsonObject {
                        for (node in screen.elements) {
                            if (spec.level != AutomationLevel.SMART && node.role == "文本" && !node.selected && !node.longClickable && node.checked == null) continue
                            put(node.id.toString(), buildJsonObject {
                                put("role", node.role)
                                if (!node.enabled) put("disabled", true)
                                if (node.selected) put("selected", true)
                                node.checked?.let { put("checked", it) }
                                if (node.clickable) put("clickable", true)
                                if (node.longClickable) put("longClickable", true)
                                if (node.editable) put("editable", true)
                                if (spec.level == AutomationLevel.SMART || o.target.systemWindow) {
                                    node.caption?.let { put("caption", it) }
                                }
                                if (spec.level == AutomationLevel.SMART) {
                                    if (spec.reviewEnabled && !o.target.systemWindow) {
                                        screen.fixedTaps[node.id]?.let { put("tapKey", it) }
                                    }
                                    if (node.focused) put("focused", true)
                                    if (node.clickable || node.longClickable || node.editable) {
                                        // Only local policy sees these extra clues for generic or icon buttons.
                                        node.viewId?.substringAfterLast('/')?.takeIf { it.length in 1..96 }
                                            ?.let { put("actionHint", it) }
                                        if (node.fullText.isNotBlank() && node.fullText != node.label && !node.editable) {
                                            put("description", node.fullText)
                                        }
                                    }
                                    // A passive child can be tapped by ID inside a consequential parent.
                                    node.bounds?.let { rect ->
                                        put("bounds", buildJsonArray {
                                            add(JsonPrimitive(rect.left))
                                            add(JsonPrimitive(rect.top))
                                            add(JsonPrimitive(rect.right))
                                            add(JsonPrimitive(rect.bottom))
                                        })
                                    }
                                }
                            })
                        }
                    })
                }
            })
        }
    }

    override suspend fun dispatch(effect: JsonObject): JsonObject {
        val a = effect.getValue("action").jsonObject
        val name = a.string("name")
        val fields = a.getValue("fields").jsonObject.mapValues { it.value.jsonPrimitive.content }
        val swipe = effect["swipe"]?.let { Json.decodeFromJsonElement(SwipePlan.serializer(), it) }
        if ((name == "swipe") != (swipe != null)) return dispatchEvent("INVALID_ARGUMENT")
        val point = effect["point"]?.let { Json.decodeFromJsonElement(ScreenPoint.serializer(), it) }
        if (("element" in fields) != (point != null)) return dispatchEvent("INVALID_ARGUMENT")
        val list = a["list"]?.let { Json.decodeFromJsonElement(ListPlan.serializer(), it) }
        if ((name == "scroll") != (list != null) || list != null && (!list.valid() || fields.isNotEmpty())) {
            return dispatchEvent("INVALID_ARGUMENT")
        }
        val reviewed = spec.reviewedAlarm
        val goal = reviewed?.goal ?: spec.clockGoal
        val clockInput = name == "adjust_time" || name == "save_alarm"
        if (clockInput && goal != null && (goal.packageName != current?.target?.packageName || !goal.validNow())) {
            return blocked("review_changed")
        }
        if (reviewed != null && (!clockInput || reviewed.key != fields["key"] || !reviewed.validNow())) {
            return blocked("review_changed")
        }
        if (name == "save_alarm") {
            val picker = current?.snapshot?.alarmPicker?.info ?: return dispatchEvent("STALE")
            if ((reviewed?.matches(picker) ?: goal?.matches(picker)) != true || fields["key"] != picker.key) {
                return blocked("review_changed")
            }
        }
        val tapKey = effect["tapKey"]?.jsonPrimitive?.content
        if (tapKey != null && (!spec.reviewEnabled || name != "tap" || fields.keys != setOf("id"))) {
            return dispatchEvent("INVALID_ARGUMENT")
        }
        val action = DeviceAction(name, fields, swipe, point, list, tapKey)
        disconnected()?.let { return blocked(it) }
        if (!prepared || isStopping()) return dispatchEvent("DENIED")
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
            if (previous.target.packageName == context.packageName) return blocked("protected_surface")
            fields["id"]?.let { value ->
                val id = value.toIntOrNull() ?: return dispatchEvent("INVALID_ARGUMENT")
                if (previous.snapshot?.element(id) == null) return dispatchEvent("TARGET_NOT_FOUND")
            }
            if (!original.matchesAction(previous, action)) return dispatchEvent("STALE")
            val needsImage = !previous.target.systemWindow &&
                (mode == ScreenMode.VIRTUAL || (previous.image != null && !original.canBindScroll(action)))
            val fresh = driver.observeTarget(needsImage, previous.target)
            if (fresh.snapshot?.protectedContent == true) return blocked("protected_surface")
            if (fresh.target == null || !original.matchesAction(fresh, action)) return dispatchEvent("STALE")
            if (mode == ScreenMode.VIRTUAL && !fresh.target.systemWindow && fresh.image == null) return dispatchEvent("STALE")
            if (name == "type" && !fresh.target.inputFocused) return dispatchEvent("FOCUS_REQUIRED")
            fresh
        }
        val job = currentCoroutineContext()
        val dispatched = driver.execute(action, observation) {
            job.ensureActive()
            !isStopping() && connected() && (!clockInput || (reviewed?.validNow() ?: goal?.validNow() ?: true))
        }
        if (dispatched == DispatchResult.REFUSED) disconnected()?.let { return blocked(it) }
        return dispatchEvent(when (dispatched) {
            DispatchResult.UNKNOWN -> "OUTCOME_UNKNOWN"
            DispatchResult.REFUSED -> "DENIED"
            else -> dispatched.name
        })
    }

    override fun close() {
        current = null
        decision = null
        if (::driver.isInitialized) driver.close()
        prepared = false
    }
}
