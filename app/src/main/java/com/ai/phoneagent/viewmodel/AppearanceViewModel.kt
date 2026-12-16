package com.ai.phoneagent.viewmodel

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ai.phoneagent.automation.SettingsCommand
import com.ai.phoneagent.data.preferences.AppPreferencesRepository
import com.ai.phoneagent.data.preferences.MainUiPreferencesRepository
import com.ai.phoneagent.data.preferences.ThemeColorStyle
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

internal data class AppearanceState(
    val theme: String,
    val palette: ThemeColorStyle,
    val amoled: Boolean,
    val fontFamily: String,
    val fontScale: Float,
    val plainMessages: Boolean = false,
    val expandThinking: Boolean = false,
    val codeWrap: Boolean = true,
    val codeNumbers: Boolean = true,
    val codeCollapse: Boolean = false,
)

internal val availablePalettes = ThemeColorStyle.entries.filter {
    !it.isDynamic || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
}

class AppearanceViewModel(
    application: Application,
    private val prefs: AppPreferencesRepository,
) : AndroidViewModel(application) {
    private val ui = MainUiPreferencesRepository(application)
    private val theme = combine(
        prefs.themeModeFlow, prefs.themeColorStyleFlow, prefs.amoledDarkEnabledFlow,
        prefs.chatFontFamilyFlow, prefs.chatFontScaleFlow,
    ) { mode, style, amoled, font, scale ->
        val palette = ThemeColorStyle.fromStorage(style)
        AppearanceState(
            mode.lowercase(), palette.takeIf { it in availablePalettes } ?: ThemeColorStyle.DEFAULT,
            amoled, font, scale,
        )
    }

    // Publish all switches together. A newly opened page must never accept taps on placeholder defaults.
    internal val state = combine(
        theme,
        combine(
            ui.plainMessagesFlow, ui.thinkingExpandedByDefaultFlow, prefs.codeAutoWrapFlow,
            prefs.codeLineNumbersFlow, prefs.codeAutoCollapseFlow,
        ) { values -> values },
    ) { appearance, flags ->
        appearance.copy(
            plainMessages = flags[0], expandThinking = flags[1], codeWrap = flags[2],
            codeNumbers = flags[3], codeCollapse = flags[4],
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    internal suspend fun update(command: SettingsCommand, value: String): Boolean {
        when (command) {
            SettingsCommand.THEME -> {
                if (value !in setOf("system", "light", "dark")) return false
                prefs.setThemeMode(value)
            }
            SettingsCommand.PALETTE -> {
                if (availablePalettes.none { it.storageKey == value }) return false
                prefs.setThemeColorStyle(value)
            }
            SettingsCommand.FONT_FAMILY -> {
                if (value !in setOf("default", "sans_serif", "serif", "monospace")) return false
                prefs.setChatFontFamily(value)
            }
            SettingsCommand.FONT_SCALE -> {
                val scale = value.toFloatOrNull() ?: return false
                if (scale !in setOf(0.8f, 1f, 1.2f, 1.4f)) return false
                prefs.setChatFontScale(scale)
            }
            else -> {
                val enabled = value.toBooleanStrictOrNull() ?: return false
                when (command) {
                    SettingsCommand.AMOLED -> prefs.setAmoledDarkEnabled(enabled)
                    SettingsCommand.PLAIN_MESSAGES -> ui.setPlainMessages(enabled)
                    SettingsCommand.EXPAND_THINKING -> ui.setThinkingExpandedByDefault(enabled)
                    SettingsCommand.CODE_WRAP -> prefs.setCodeAutoWrap(enabled)
                    SettingsCommand.CODE_NUMBERS -> prefs.setCodeLineNumbers(enabled)
                    SettingsCommand.CODE_COLLAPSE -> prefs.setCodeAutoCollapse(enabled)
                    else -> return false
                }
            }
        }
        return true
    }
}
