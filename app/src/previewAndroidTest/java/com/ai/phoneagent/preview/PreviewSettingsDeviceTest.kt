package com.ai.phoneagent.preview

import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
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
class PreviewSettingsDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun optInAndAllLevelsPreserveTheOriginalExecutionSettings(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val runtime = GlobalContext.get().get<AutomationRuntime>()
        val repository = GlobalContext.get().get<VirtualDisplayConfigRepository>()
        val original = runtime.options.filterNotNull().first()
        suspend fun execution() = listOf(repository.getAutoApproveAutomation(),
            repository.getUseShizukuInteraction(), repository.getUseVirtualDisplay())
        val before = execution()

        fun find(id: Int): androidx.compose.ui.test.SemanticsNodeInteraction {
            val text = context.getString(id)
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text))
            return compose.onNodeWithText(text)
        }
        try {
            runtime.changeOptions(original.copy(enabled = false, level = "BALANCED"))
            compose.setContent {
                AriesMaterialTheme(themeMode = ThemeMode.LIGHT, themeColorStyle = ThemeColorStyle.FOREST) {
                    Surface { AutomationPreferencesScreen(onBack = {}, onOpenControl = {}) }
                }
            }
            compose.onNodeWithText(context.getString(R.string.preview_risk_level)).assertDoesNotExist()
            find(R.string.preview_enabled).assertIsEnabled().performClick()
            withTimeout(15_000) { repository.previewSettings.first { it.enabled } }
            find(R.string.preview_level_balanced).assertIsSelected()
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
                R.string.preview_level_cautious to PreviewLevel.CAUTIOUS,
                R.string.preview_level_convenient to PreviewLevel.CONVENIENT,
                R.string.preview_level_balanced to PreviewLevel.BALANCED,
            )) {
                find(id).performClick()
                withTimeout(15_000) { repository.previewSettings.first { it.enabled && it.level == level.name } }
                find(id).assertIsSelected()
            }
            find(R.string.preview_enabled).performClick()
            withTimeout(15_000) { repository.previewSettings.first { !it.enabled } }
            assertEquals(before, execution())
        } finally {
            runtime.changeOptions(original)
            withTimeout(15_000) { repository.previewSettings.first { it == original } }
        }
    }
}
