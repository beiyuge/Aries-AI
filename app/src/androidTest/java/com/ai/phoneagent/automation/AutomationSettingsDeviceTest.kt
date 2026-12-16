package com.ai.phoneagent.automation

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ai.phoneagent.R
import com.ai.phoneagent.core.automation.ReasoningEffort
import com.ai.phoneagent.core.designsystem.theme.AriesMaterialTheme
import com.ai.phoneagent.core.designsystem.theme.ThemeColorStyle
import com.ai.phoneagent.core.designsystem.theme.ThemeMode
import com.ai.phoneagent.ui.automation.AutomationReasoningControl
import com.ai.phoneagent.ui.inputbar.InputBar
import com.ai.phoneagent.ui.inputbar.InputState
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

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
}
