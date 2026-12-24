package com.ai.phoneagent.core.automation

import com.ai.phoneagent.PhoneAgentAccessibilityService
import java.security.MessageDigest
import java.util.Base64

internal data class ScreenTarget(
    val window: Int,
    val packageName: String,
    val inputFocused: Boolean,
    val taskId: Int? = null,
    val focusKey: String? = null,
    val systemWindow: Boolean = false,
)

/**
 * A window event is a hint to refresh, never a page identity. Progress uses the same
 * semantic key on text and image passes. Dispatch also binds the image requirement
 * and falls back to exact pixels if the device cannot identify a real control.
 */
internal data class ScreenObservation(
    val revision: Long,
    val snapshot: ScreenSnapshot?,
    val image: PhoneAgentAccessibilityService.ScreenshotData?,
    val width: Int,
    val height: Int,
    val target: ScreenTarget?,
) {
    private val hasControls = snapshot?.actionIdentity != null && snapshot.elements.any { it.actionAnchor }

    // A real accessibility window can supply text without a matching video
    // frame. The driver instance is pinned to one display and generation.
    val windowKey: String by lazy {
        if (target == null || target.window < 0 || snapshot?.actionIdentity.isNullOrBlank() ||
            snapshot.protectedContent) "" else digest("$target/${width}x$height")
    }

    val contentKey: String by lazy {
        if (target == null) "" else digest("$target/${width}x$height/${snapshot?.actionIdentity}/${snapshot?.protectedContent}")
    }

    val bindingKey: String by lazy {
        if (image == null || target == null) contentKey else digest(
            "$contentKey/${image.width}x${image.height}/${image.mimeType}",
            if (hasControls) "" else image.base64Png,
        )
    }

    // A vertical browse is bound to a particular list or to the semantic
    // tree. Drags, taps and gestures on an opaque surface keep the exact frame.
    fun canBindScroll(action: DeviceAction): Boolean {
        action.list?.let { plan ->
            return action.name == "scroll" && snapshot?.actionIdentity != null &&
                !snapshot.protectedContent && snapshot.scrollRegion(plan) != null
        }
        val plan = action.swipe ?: return false
        return action.name == "swipe" && plan.scroll != null && plan.fits(width, height) &&
            snapshot?.actionIdentity != null && !snapshot.protectedContent &&
            (snapshot.scrollRegion(plan) != null || hasControls)
    }

    fun matchesTree(fresh: ScreenSnapshot?, action: DeviceAction): Boolean {
        if (target?.systemWindow == true) {
            if (action.name != "tap" || action.fields.keys != setOf("id") || action.point != null ||
                action.tapKey != null || action.swipe != null || action.list != null ||
                snapshot?.treeIdentity == null || snapshot.treeIdentity != fresh?.treeIdentity) return false
        }
        action.tapKey?.let { key ->
            if (key.isEmpty() || action.name != "tap" || action.fields.keys != setOf("id") ||
                action.point != null || action.list != null || action.swipe != null) return false
            val id = action.fields["id"]?.toIntOrNull() ?: return false
            return snapshot?.fixedTaps?.get(id) == key && fresh?.fixedTaps?.get(id) == key
        }
        if (action.name == "adjust_time" || action.name == "save_alarm") {
            val original = snapshot?.alarmPicker ?: return false
            val candidate = fresh?.alarmPicker ?: return false
            if (fresh.protectedContent || snapshot.protectedContent || original.info != candidate.info ||
                action.fields["key"] != original.info.key) return false
            return if (action.name == "save_alarm") {
                original.saveOnce != null && original.saveOnce == candidate.saveOnce
            } else {
                val part = action.fields["part"]
                val direction = action.fields["direction"]
                val input = original.input(part, direction) ?: return false
                input == candidate.input(part, direction)
            }
        }
        action.list?.let { plan ->
            if (!canBindScroll(action) || fresh == null || fresh.protectedContent) return false
            val bound = snapshot?.scrollRegion(plan) ?: return false
            val candidate = fresh.scrollRegion(plan) ?: return false
            return bound == candidate && bound.visible == candidate.visible
        }
        if (canBindScroll(action)) {
            if (fresh == null || fresh.protectedContent) return false
            val plan = checkNotNull(action.swipe)
            val container = snapshot?.scrollRegion(plan)
            val candidate = fresh.scrollRegion(plan)
            return if (container != null || candidate != null) container == candidate
                else snapshot?.actionIdentity == fresh.actionIdentity
        }
        if (snapshot?.actionIdentity != fresh?.actionIdentity || snapshot?.protectedContent != fresh?.protectedContent) {
            return false
        }
        if (!hasActionAnchor(action) && snapshot?.treeIdentity != fresh?.treeIdentity) return false
        val id = action.fields["id"]?.toIntOrNull() ?: return true
        val original = snapshot?.element(id) ?: return false
        return original.fingerprint == fresh?.element(id)?.fingerprint
    }

    /** Called for both the confirmation re-read and the last observation before injection. */
    fun matchesAction(fresh: ScreenObservation, action: DeviceAction): Boolean {
        if (target == null || target != fresh.target || width != fresh.width || height != fresh.height ||
            snapshot?.protectedContent == true || !matchesTree(fresh.snapshot, action)
        ) return false
        if (action.name == "adjust_time" || action.name == "save_alarm") return true
        if (canBindScroll(action)) return fresh.canBindScroll(action)
        if (action.tapKey != null) {
            return windowKey.isNotEmpty() && windowKey == fresh.windowKey &&
                ((image == null) == (fresh.image == null) || (image == null && target.taskId != null))
        }
        // Virtual input must have a fresh image at injection. A strictly
        // semantic control can acquire that image lazily, after the read.
        if (image == null && fresh.image != null) {
            return target.taskId != null && windowKey.isNotEmpty() && windowKey == fresh.windowKey &&
                contentKey == fresh.contentKey && hasActionAnchor(action) && fresh.hasActionAnchor(action)
        }
        if (bindingKey != fresh.bindingKey) return false
        return (hasActionAnchor(action) && fresh.hasActionAnchor(action)) || image == fresh.image
    }

    fun hasActionAnchor(action: DeviceAction): Boolean {
        // Coordinate taps and precise drags cannot inherit approval across changed images.
        if (!hasControls || target == null) return false
        return when (action.name) {
            "tap", "longpress" -> action.fields["id"]?.toIntOrNull()?.let { id -> snapshot?.element(id)?.actionAnchor } == true
            "type" -> target.inputFocused && target.focusKey != null
            "back", "home" -> true
            else -> false
        }
    }

    private fun digest(value: String, imageBytes: String = ""): String {
        val hash = MessageDigest.getInstance("SHA-256")
        hash.update(value.toByteArray())
        if (imageBytes.isNotEmpty()) hash.update(imageBytes.toByteArray())
        return Base64.getEncoder().encodeToString(hash.digest())
    }
}
