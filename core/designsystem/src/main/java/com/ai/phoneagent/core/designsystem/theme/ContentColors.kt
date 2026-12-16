package com.ai.phoneagent.core.designsystem.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

private fun Color.readableOn(background: Color, contrast: Float = 4.5f): Color {
    val base = background.luminance() + .05f
    val end = if (base / .05f > 1.05f / base) Color.Black else Color.White
    for (step in 0..20) {
        val candidate = if (step == 0) this else lerp(this, end, step / 20f)
        val ink = candidate.luminance() + .05f
        if (maxOf(ink, base) / minOf(ink, base) >= contrast) return candidate
    }
    return end
}

/** Adjust the palette passed to Flutter without recoloring the native tabs. */
fun ColorScheme.contentColors(): ColorScheme {
    val dark = surface.luminance() < onSurface.luminance()
    // Use the least contrasting neutral surface so the same label works
    // on settings rows, dialogs, outlined fields and their surrounding page.
    val neutral = listOf(surface, surfaceContainer, surfaceContainerHigh, surfaceContainerHighest)
    val backdrop = if (dark) neutral.maxBy { it.luminance() } else neutral.minBy { it.luminance() }
    val action = primary.readableOn(backdrop)
    val alternate = secondary.readableOn(backdrop)
    val alert = error.readableOn(backdrop)
    val tint = if (dark) primaryContainer else primary.copy(alpha = .34f).compositeOver(surface)
    val tonal = if (dark) secondaryContainer else secondary.copy(alpha = .38f).compositeOver(surface)
    return copy(
        primary = action,
        onPrimary = onPrimary.readableOn(action),
        primaryContainer = tint,
        onPrimaryContainer = if (dark) onPrimaryContainer.readableOn(tint) else primaryContainer.readableOn(tint),
        secondary = alternate,
        onSecondary = onSecondary.readableOn(alternate),
        secondaryContainer = tonal,
        onSecondaryContainer = if (dark) onSecondaryContainer.readableOn(tonal) else secondaryContainer.readableOn(tonal),
        onSurfaceVariant = onSurfaceVariant.readableOn(backdrop),
        outline = outline.readableOn(backdrop, contrast = 3f),
        error = alert,
        onError = onError.readableOn(alert),
        onErrorContainer = onErrorContainer.readableOn(errorContainer),
    )
}
