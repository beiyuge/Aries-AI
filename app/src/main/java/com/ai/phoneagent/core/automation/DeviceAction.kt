package com.ai.phoneagent.core.automation

import kotlinx.serialization.Serializable

/** Only canonical Rust dispatch effects cross this boundary. */
internal data class DeviceAction(
    val name: String,
    val fields: Map<String, String> = emptyMap(),
    val swipe: SwipePlan? = null,
    val point: ScreenPoint? = null,
    val list: ListPlan? = null,
    val tapKey: String? = null,
)

/** Pixels projected by Rust or resolved from the center of a verified Android node. */
@Serializable
internal data class ScreenPoint(val x: Int, val y: Int) {
    fun fits(width: Int, height: Int): Boolean = x in 0 until width && y in 0 until height
}
