package com.ai.phoneagent.automation

import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ai.phoneagent.R
import com.ai.phoneagent.core.designsystem.theme.AriesMaterialTheme
import com.ai.phoneagent.core.designsystem.theme.ThemeColorStyle
import com.ai.phoneagent.core.designsystem.theme.ThemeMode
import com.ai.phoneagent.data.preferences.VirtualDisplayConfigRepository
import com.ai.phoneagent.data.preferences.virtualDisplayConfigDataStore
import com.ai.phoneagent.ui.automation.AutomationControlScreen
import com.ai.phoneagent.ui.automation.AutomationStatusTone
import com.ai.phoneagent.ui.settings.AutomationPreferencesScreen
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class AutomationSettingsDeviceTest {
    @get:Rule val compose = createComposeRule()

    private fun find(id: Int): androidx.compose.ui.test.SemanticsNodeInteraction {
        val text = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text))
        return compose.onNodeWithText(text)
    }

    @Test fun controlOffersExplicitPermissionActionsWithoutModeSelectors() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val action = mutableStateOf<Int?>(R.string.automation_grant_shizuku)
        var grants = 0
        compose.setContent {
            AriesMaterialTheme(themeMode = ThemeMode.LIGHT, themeColorStyle = ThemeColorStyle.FOREST) {
                Surface {
                    AutomationControlScreen(
                        statusSummary = "测试状态",
                        accessibilityStatusText = context.getString(R.string.automation_status_accessibility_disabled),
                        shizukuStatusText = context.getString(R.string.automation_status_shizuku_waiting_permission),
                        statusTone = AutomationStatusTone.Partial,
                        logText = "",
                        shizukuActionLabel = action.value,
                        onBack = {},
                        onOpenAccessibility = {},
                        onAuthorizeShizuku = { grants++ },
                        onRefreshStatus = {},
                        onCopyLog = {},
                    )
                }
            }
        }
        find(R.string.automation_automatic_title).assertExists()
        find(R.string.automation_open_accessibility).assertIsEnabled()
        compose.onNodeWithText("执行模式").assertDoesNotExist()
        compose.onNodeWithText("Shizuku 模式").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, grants) }
        find(R.string.automation_grant_shizuku).performClick()
        compose.runOnIdle {
            assertEquals(1, grants)
            action.value = R.string.automation_enable_via_shizuku
        }
        find(R.string.automation_enable_via_shizuku).performClick()
        compose.runOnIdle {
            assertEquals(2, grants)
            action.value = null
        }
        find(R.string.automation_open_accessibility).assertIsEnabled()
        compose.onNodeWithText(context.getString(R.string.automation_enable_via_shizuku)).assertDoesNotExist()
    }

    @Test fun automaticExecutionKeepsSafetyChoicesAndLegacyPreferencesIndependent(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val runtime = GlobalContext.get().get<AutomationRuntime>()
        val repository = GlobalContext.get().get<VirtualDisplayConfigRepository>()
        val original = runtime.options.filterNotNull().first()
        suspend fun execution() = context.virtualDisplayConfigDataStore.data.first().asMap()
            .filterKeys { it.name != "rust_preview_level" }
        val before = execution()

        try {
            runtime.changeOptions(original.copy(level = "BALANCED"))
            compose.setContent {
                AriesMaterialTheme(themeMode = ThemeMode.LIGHT, themeColorStyle = ThemeColorStyle.FOREST) {
                    Surface { AutomationPreferencesScreen(onBack = {}, onOpenControl = {}) }
                }
            }
            find(R.string.automation_automatic_title).assertExists()
            find(R.string.automation_automatic_note).assertExists()
            compose.onNodeWithText("后台虚拟屏执行").assertDoesNotExist()
            compose.onNodeWithText("优先使用 Shizuku").assertDoesNotExist()
            find(R.string.ui_v2_auto_confirmation).assertIsEnabled()
            compose.onNodeWithText("试用 Flutter 任务页与 Rust 引擎").assertDoesNotExist()
            find(R.string.automation_engine_risk_level).assertExists()
            find(R.string.automation_engine_level_balanced).assertIsSelected()
            if (InstrumentationRegistry.getArguments().getString("captureUi") == "true") {
                compose.waitForIdle()
                delay(1200)
                val image = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
                File(context.cacheDir, "task-settings.png").outputStream().use {
                    image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
                image.recycle()
            }
            for ((id, level) in listOf(
                R.string.automation_engine_level_cautious to AutomationLevel.CAUTIOUS,
                R.string.automation_engine_level_convenient to AutomationLevel.CONVENIENT,
                R.string.automation_engine_level_balanced to AutomationLevel.BALANCED,
            )) {
                find(id).performClick()
                withTimeout(15_000) { repository.automationSettings.first { it.level == level.name } }
                find(id).assertIsSelected()
            }
            find(R.string.automation_level_full).performClick()
            compose.onNodeWithText(context.getString(R.string.automation_full_warning_title)).assertExists()
            compose.onNodeWithText(context.getString(android.R.string.cancel)).performClick()
            find(R.string.automation_engine_level_balanced).assertIsSelected()
            find(R.string.automation_level_full).performClick()
            compose.onNodeWithText(context.getString(R.string.automation_full_enable)).performClick()
            withTimeout(15_000) { repository.automationSettings.first { it.level == "FULL" } }
            find(R.string.automation_level_full).assertIsSelected()
            assertEquals(before, execution())
            find(R.string.ui_v2_auto_confirmation).performClick()
            withTimeout(15_000) { repository.automationSettings.first { it.countdown != original.countdown } }
            assertEquals("FULL", repository.automationSettings.first().level)
        } finally {
            runtime.changeOptions(original)
            withTimeout(15_000) { repository.automationSettings.first { it == original } }
        }
    }
}
