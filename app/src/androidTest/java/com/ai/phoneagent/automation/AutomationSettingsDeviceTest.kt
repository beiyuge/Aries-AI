package com.ai.phoneagent.automation

import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ai.phoneagent.R
import com.ai.phoneagent.core.automation.ReasoningEffort
import com.ai.phoneagent.core.designsystem.theme.AriesMaterialTheme
import com.ai.phoneagent.core.designsystem.theme.ThemeColorStyle
import com.ai.phoneagent.core.designsystem.theme.ThemeMode
import com.ai.phoneagent.data.preferences.VirtualDisplayConfigRepository
import com.ai.phoneagent.data.preferences.virtualDisplayConfigDataStore
import com.ai.phoneagent.ui.automation.AutomationControlScreen
import com.ai.phoneagent.ui.automation.AutomationReasoningControl
import com.ai.phoneagent.ui.automation.AutomationStatusTone
import com.ai.phoneagent.ui.inputbar.InputBar
import com.ai.phoneagent.ui.inputbar.InputState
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

    private suspend fun captureUi(name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureUi") != "true") return
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        compose.waitForIdle()
        delay(1200)
        val image = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            File(instrumentation.targetContext.cacheDir, "$name.png").outputStream().use {
                check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            image.recycle()
        }
    }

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

    @Test fun inputBarKeepsReasoningVisibleWithLongModelNamesAndDismissesWhenTaskStarts(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val effort = mutableStateOf(ReasoningEffort.DEFAULT)
        val idle = mutableStateOf(true)
        val local = mutableStateOf(false)
        compose.setContent {
            AriesMaterialTheme(themeMode = ThemeMode.LIGHT, themeColorStyle = ThemeColorStyle.FOREST) {
                InputBar(
                    state = InputState.Idle,
                    text = "",
                    onTextChange = {},
                    onSend = {},
                    onVoiceStart = {},
                    onVoiceEnd = {},
                    onVoiceCancel = {},
                    onAttachmentClick = {},
                    agentModeEnabled = true,
                    modelName = "long-model-name-".repeat(10),
                    onAgentToggle = {},
                    onModelSelect = {},
                    onModeChange = {},
                    reasoningControl = {
                        AutomationReasoningControl(
                            effort = effort.value,
                            localModel = local.value,
                            enabled = idle.value,
                            compact = true,
                        ) { effort.value = it }
                    },
                )
            }
        }
        fun button(label: Int) = compose.onNodeWithContentDescription(
            context.getString(R.string.automation_reasoning_description, context.getString(label)),
        )
        button(R.string.automation_reasoning_default).assertIsDisplayed().performClick()
        compose.onNodeWithText(context.getString(R.string.automation_reasoning_default)).assertIsSelected()
        compose.onNodeWithText(context.getString(R.string.automation_reasoning_high)).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(ReasoningEffort.HIGH, effort.value) }
        button(R.string.automation_reasoning_high).assertIsDisplayed()
        captureUi("reasoning-button")
        button(R.string.automation_reasoning_high).performClick()
        compose.onNodeWithText(context.getString(R.string.automation_reasoning_high)).assertIsSelected()
        captureUi("reasoning-options")
        compose.onNodeWithText(context.getString(R.string.action_cancel)).performClick()
        compose.runOnIdle { assertEquals(ReasoningEffort.HIGH, effort.value) }
        button(R.string.automation_reasoning_high).performClick()
        compose.runOnIdle { idle.value = false }
        compose.onNodeWithText(context.getString(R.string.automation_reasoning_title)).assertDoesNotExist()
        button(R.string.automation_reasoning_high).assertIsNotEnabled()
        compose.runOnIdle {
            idle.value = true
            local.value = true
        }
        compose.onNodeWithContentDescription(context.getString(R.string.automation_reasoning_local)).assertIsNotEnabled()
        compose.runOnIdle { local.value = false }
        button(R.string.automation_reasoning_high).assertIsEnabled()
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
            find(R.string.automation_reasoning_title).assertExists()
            compose.onNodeWithText("后台虚拟屏执行").assertDoesNotExist()
            compose.onNodeWithText("优先使用 Shizuku").assertDoesNotExist()
            find(R.string.ui_v2_auto_confirmation).assertIsEnabled()
            compose.onNodeWithText("试用 Flutter 任务页与 Rust 引擎").assertDoesNotExist()
            find(R.string.automation_engine_risk_level).assertExists()
            find(R.string.automation_engine_level_balanced).assertIsSelected()
            captureUi("task-settings")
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
