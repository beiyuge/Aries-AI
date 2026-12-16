package com.ai.phoneagent.automation

import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.fragment.app.FragmentActivity
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.designsystem.theme.AriesMaterialTheme
import com.ai.phoneagent.core.designsystem.theme.ThemeColorStyle
import com.ai.phoneagent.core.designsystem.theme.ThemeMode
import com.ai.phoneagent.data.preferences.VirtualDisplayConfigRepository
import com.ai.phoneagent.data.preferences.virtualDisplayConfigDataStore
import com.ai.phoneagent.viewmodel.AutomationViewModel
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.androidx.compose.koinViewModel
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class PanelDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun committedOptionsAndPermissionPanelUseRenderedRevisions(): Unit = runBlocking {
        val runtime = GlobalContext.get().get<AutomationRuntime>()
        val repo = GlobalContext.get().get<VirtualDisplayConfigRepository>()
        val original = runtime.options.filterNotNull().first()
        val before = runtime.restoredTask()
        val testRun = UUID.randomUUID().toString()
        val page = mutableStateOf(PanelPage.PREFERENCES)
        suspend fun unrelated() = instrumentation.targetContext.virtualDisplayConfigDataStore.data.first()
            .asMap().filterKeys { it.name !in setOf("rust_preview_level", "auto_approve_automation", "automation_reasoning_effort") }
        val legacy = unrelated()
        try {
            val baseline = original.copy(level = "BALANCED", reasoningEffort = "default")
            assertTrue(runtime.changeOptions(baseline))
            ActivityScenario.launch(FragmentActivity::class.java).use { scenario ->
                scenario.awaitHostFocus()
                scenario.onActivity { activity ->
                    activity.setContent {
                        val vm = koinViewModel<AutomationViewModel>()
                        AriesMaterialTheme(themeMode = ThemeMode.LIGHT, themeColorStyle = ThemeColorStyle.FOREST) {
                            AutomationPanel(vm, page.value, onBack = {}, onOpen = { page.value = PanelPage.CONSOLE })
                        }
                    }
                }
                suspend fun displayed(match: (PanelFrame) -> Boolean): PanelFrame = withTimeout(360_000) {
                    val found = CompletableDeferred<PanelFrame>()
                    while (!found.isCompleted) {
                        delay(300)
                        scenario.onActivity { activity ->
                            val host = activity.supportFragmentManager.fragments
                                .filterIsInstance<PanelFlutterFragment>().singleOrNull()
                            if (host?.flutterEngine?.renderer?.isDisplayingFlutterUi == true) {
                                host.rendered?.takeIf(match)?.let { found.complete(it) }
                            }
                        }
                    }
                    found.await()
                }
                suspend fun send(frame: PanelFrame, command: PanelCommand, value: String = ""): Boolean {
                    val ack = CompletableDeferred<Boolean>()
                    scenario.onActivity { activity ->
                        activity.supportFragmentManager.fragments.filterIsInstance<PanelFlutterFragment>().single()
                            .submit(frame.revision, command, value) { ack.complete(it.getOrThrow()) }
                    }
                    return withTimeout(30_000) { ack.await() }
                }
                var frame = displayed { it.editable && it.local != null && it.summary.isNotBlank() }
                assertEquals("BALANCED", frame.level)
                assertEquals(null, frame.log)
                capture("task-settings")
                assertFalse(send(frame, PanelCommand.LEVEL, "FULL"))
                assertFalse(send(frame, PanelCommand.LEVEL, "UNKNOWN"))
                assertFalse(send(frame, PanelCommand.COUNTDOWN, "bad"))
                assertFalse(send(frame, PanelCommand.ACCESSIBILITY))
                for (name in listOf("CAUTIOUS", "CONVENIENT", "BALANCED")) {
                    assertTrue(send(frame, PanelCommand.LEVEL, name))
                    assertEquals(name, repo.automationSettings.first().level)
                    val stale = frame
                    frame = displayed { it.level == name }
                    assertFalse(send(stale, PanelCommand.CONFIRM_FULL))
                }
                if (frame.local == false) {
                    assertTrue(send(frame, PanelCommand.REASONING, "high"))
                    frame = displayed { it.reasoning == "high" }
                    assertEquals("high", repo.automationSettings.first().reasoningEffort)
                }
                assertTrue(send(frame, PanelCommand.CONFIRM_FULL))
                frame = displayed { it.level == "FULL" }
                assertTrue(send(frame, PanelCommand.COUNTDOWN, (!original.countdown).toString()))
                frame = displayed { it.countdown != original.countdown }
                assertEquals("FULL", repo.automationSettings.first().level)
                assertEquals(legacy, unrelated())

                val initial = TaskSnapshot(testRun, "测试任务", System.currentTimeMillis())
                assertFalse(runtime.reserve(initial, expected = baseline))
                assertTrue(runtime.reserve(initial))
                assertFalse(send(frame, PanelCommand.LEVEL, "CAUTIOUS"))
                frame = displayed { !it.editable }
                assertFalse(send(frame, PanelCommand.CONFIRM_FULL))
                assertFalse(runtime.changeOptions(baseline))
                assertTrue(send(frame, PanelCommand.SHOW_CONSOLE))
                frame = displayed { it.page == PanelPage.CONSOLE && it.accessibility != null }
                assertEquals(null, frame.level)
                assertEquals(testRun, frame.runId)
                assertFalse(send(frame, PanelCommand.COUNTDOWN, "true"))
                assertTrue(send(frame, PanelCommand.REFRESH))
                capture("task-console")
            }
        } finally {
            runtime.release(testRun)
            if (runtime.task.value?.runId == testRun) runtime.mutableTask.value = before
            assertTrue(runtime.changeOptions(original))
            assertEquals(original, repo.automationSettings.first())
        }
    }

    private suspend fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureUi") != "true") return
        delay(3500)
        val image = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            File(instrumentation.targetContext.cacheDir, "$name.png").outputStream().use {
                check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            image.recycle()
        }
    }
}
