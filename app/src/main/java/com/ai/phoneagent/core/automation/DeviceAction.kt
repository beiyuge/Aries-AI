package com.ai.phoneagent.core.automation

/** Only canonical Rust dispatch effects cross this boundary. */
internal data class DeviceAction(val name: String, val fields: Map<String, String> = emptyMap())

/** Model coordinates span 0..1000. Gestures and editor checks must agree on the same device pixel. */
internal data class ScreenPoint(val x: Float, val y: Float) {
    val px: Int get() = x.toInt()
    val py: Int get() = y.toInt()

    companion object {
        fun parse(raw: String?, width: Int, height: Int): ScreenPoint? {
            if (width <= 0 || height <= 0) return null
            val pair = raw?.trim()?.removeSurrounding("[", "]")?.split(',') ?: return null
            if (pair.size != 2) return null
            fun coordinate(value: String, size: Int) = value.trim().toFloatOrNull()
                ?.takeIf { it in 0f..1000f }?.let { (it * size / 1000f).coerceAtMost(size - 1f) }
            return ScreenPoint(
                coordinate(pair[0], width) ?: return null,
                coordinate(pair[1], height) ?: return null,
            )
        }
    }
}
