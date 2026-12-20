package com.ai.phoneagent.data.preferences

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.ai.phoneagent.core.automation.ReasoningEffort
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

// Keep the same file and persisted key names across upgrades. Old mode switches are never consulted.
internal val Context.virtualDisplayConfigDataStore by preferencesDataStore(name = "virtual_display_config")

class VirtualDisplayConfigRepository(context: Context) {
    private val store = context.applicationContext.virtualDisplayConfigDataStore

    private object Keys {
        val resolutionPreset = stringPreferencesKey("resolution_preset")
        val dpi = intPreferencesKey("virtual_display_dpi")
        val width = intPreferencesKey("virtual_display_width")
        val height = intPreferencesKey("virtual_display_height")
        val webTools = booleanPreferencesKey("chat_web_tools")
        val shizukuTools = booleanPreferencesKey("chat_shizuku_tools")
        // The original key controls startup, never in-task approval.
        val autoStart = booleanPreferencesKey("auto_approve_automation")
        val approvalLevel = stringPreferencesKey("rust_preview_level")
        val reasoningEffort = stringPreferencesKey("automation_reasoning_effort")
    }

    data class AutomationSettings(
        val level: String = "BALANCED",
        val autoStart: Boolean = true,
        val reasoningEffort: String = ReasoningEffort.MEDIUM.wire,
        val webTools: Boolean = true,
        val shizukuTools: Boolean = true,
    )
    data class Display(val width: Int = 1088, val height: Int = 1920, val dpi: Int = 480)

    val automationSettings = store.data.map {
        AutomationSettings(
            level = it[Keys.approvalLevel] ?: "BALANCED",
            autoStart = it[Keys.autoStart] ?: true,
            webTools = it[Keys.webTools] ?: true,
            shizukuTools = it[Keys.shizukuTools] ?: true,
            reasoningEffort = ReasoningEffort.selected(it[Keys.reasoningEffort].orEmpty()).wire,
        )
    }

    suspend fun saveAutomationSettings(settings: AutomationSettings) {
        store.edit {
            it[Keys.approvalLevel] = settings.level
            if ((it[Keys.autoStart] ?: true) != settings.autoStart) it[Keys.autoStart] = settings.autoStart
            if ((it[Keys.webTools] ?: true) != settings.webTools) it[Keys.webTools] = settings.webTools
            if ((it[Keys.shizukuTools] ?: true) != settings.shizukuTools) it[Keys.shizukuTools] = settings.shizukuTools
            val effort = ReasoningEffort.selected(settings.reasoningEffort)
            if (effort == ReasoningEffort.MEDIUM) it.remove(Keys.reasoningEffort)
            else it[Keys.reasoningEffort] = effort.wire
        }
    }

    /** Read the existing display size and density together, once before creating an isolated display. */
    suspend fun display(): Display {
        val prefs = store.data.first()
        val width = prefs[Keys.width] ?: 0
        val height = prefs[Keys.height] ?: 0
        val dpi = prefs[Keys.dpi]?.takeIf { it in 72..640 } ?: 480
        if (width > 0 && height > 0) return Display(width, height, dpi)
        return when (prefs[Keys.resolutionPreset]) {
            "480P" -> Display(480, 848, dpi)
            "720P" -> Display(720, 1280, dpi)
            else -> Display(dpi = dpi)
        }
    }
}
