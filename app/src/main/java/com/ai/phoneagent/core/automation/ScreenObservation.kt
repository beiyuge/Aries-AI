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

    val contentKey: String by lazy {
        if (target == null) "" else digest("$target/${width}x$height/${snapshot?.actionIdentity}/${snapshot?.protectedContent}")
    }

    val bindingKey: String by lazy {
        if (image == null || target == null) contentKey else digest(
            "$contentKey/${image.width}x${image.height}/${image.mimeType}",
            if (hasControls) "" else image.base64Png,
        )
    }

    fun matchesTree(fresh: ScreenSnapshot?, action: DeviceAction): Boolean {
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
        if (target == null || snapshot?.protectedContent == true || bindingKey != fresh.bindingKey ||
            !matchesTree(fresh.snapshot, action)
        ) return false
        return (hasActionAnchor(action) && fresh.hasActionAnchor(action)) || image == fresh.image
    }

    fun hasActionAnchor(action: DeviceAction): Boolean {
        // A coordinate has no semantic identity. Never transfer an approval for a raw
        // gesture to a changed image, even if unrelated controls remain on the page.
        if (!hasControls || target == null) return false
        return when (action.name) {
            "tap" -> action.fields["id"]?.toIntOrNull()?.let { id -> snapshot?.element(id)?.actionAnchor } == true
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
