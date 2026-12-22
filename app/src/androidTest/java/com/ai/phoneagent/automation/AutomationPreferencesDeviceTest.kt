package com.ai.phoneagent.automation

import androidx.activity.compose.setContent
import androidx.navigation.compose.rememberNavController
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
import com.ai.phoneagent.home.HomeFlutterFragment
import com.ai.phoneagent.ui.settings.SettingsRoute
import com.ai.phoneagent.viewmodel.AutomationViewModel
import com.ai.phoneagent.viewmodel.SettingsViewModel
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.androidx.compose.koinViewModel
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class AutomationPreferencesDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun notificationRestoresCurrentDetailsWithoutRelaunchingTheTask(): Unit = runBlocking {
        val runtime = GlobalContext.get().get<AutomationRuntime>()
        val before = runtime.restoredTask()
        val id = UUID.randomUUID().toString()
        val current = TaskSnapshot(id, "保留当前任务", System.currentTimeMillis())
        assertNotNull(runtime.reserve(current))
        try {
            ActivityScenario.launch(FragmentActivity::class.java).use { scenario ->
                lateinit var vm: AutomationViewModel
                scenario.onActivity { activity ->
                    vm = activity.viewModel<AutomationViewModel>().value
                    vm.consumeLaunchArgs(AutomationViewModel.LaunchArgs(automationTask = "未要求执行"))
                    vm.consumeLaunchArgs(AutomationViewModel.LaunchArgs(forceTopOnEntry = true))
                }
                assertEquals(AutomationViewModel.LaunchEvent.Task(id), withTimeout(30_000) { vm.launchEvents.first() })
                assertEquals(current, runtime.task.value)
                assertTrue(runtime.busy)
            }
        } finally {
            runtime.release(id)
            if (runtime.task.value?.runId == id) runtime.mutableTask.value = before
        }
    }

    @Test fun preferencesUseRenderedRevisionsAndLockDuringRuns(): Unit = runBlocking {
        val runtime = GlobalContext.get().get<AutomationRuntime>()
        val repo = GlobalContext.get().get<VirtualDisplayConfigRepository>()
        val original = runtime.options.filterNotNull().first()
        val before = runtime.restoredTask()
        val testRun = UUID.randomUUID().toString()
        suspend fun unrelated() = instrumentation.targetContext.virtualDisplayConfigDataStore.data.first()
            .asMap().filterKeys { it.name !in setOf("rust_preview_level", "auto_approve_automation", "automation_reasoning_effort") }
        val legacy = unrelated()
        try {
            val baseline = original.copy(level = "BALANCED", reasoningEffort = "medium")
            assertTrue(runtime.changeOptions(baseline))
            ActivityScenario.launch(FragmentActivity::class.java).use { scenario ->
                scenario.awaitHostFocus()
                scenario.onActivity { activity ->
                    activity.setContent {
                        val vm = koinViewModel<SettingsViewModel>()
                        AriesMaterialTheme(themeMode = ThemeMode.LIGHT, themeColorStyle = ThemeColorStyle.FOREST) {
                            SettingsRoute(rememberNavController(), vm, embedded = true)
                        }
                    }
                }
                suspend fun displayed(match: (SettingsFrame) -> Boolean): SettingsFrame = withTimeout(360_000) {
                    val found = CompletableDeferred<SettingsFrame>()
                    while (!found.isCompleted) {
                        delay(300)
                        scenario.onActivity { activity ->
                            val host = activity.supportFragmentManager.fragments
                                .filterIsInstance<HomeFlutterFragment>().singleOrNull()
                            if (host?.flutterEngine?.renderer?.isDisplayingFlutterUi == true) {
                                host.rendered?.settings?.takeIf { it.loading == null }?.takeIf(match)?.let { found.complete(it) }
                            }
                        }
                    }
                    found.await()
                }
                suspend fun send(frame: SettingsFrame, command: SettingsCommand, value: String = ""): Boolean {
                    val ack = CompletableDeferred<Boolean>()
                    scenario.onActivity { activity ->
                        activity.supportFragmentManager.fragments.filterIsInstance<HomeFlutterFragment>().single()
                            .submit(frame.revision, command, value) { ack.complete(it.getOrThrow()) }
                    }
                    return withTimeout(30_000) { ack.await() }
                }
                val home = displayed { it.page == SettingsDestination.HOME && it.automation != null }
                assertEquals("BALANCED", home.automation?.level)
                assertEquals(false, home.automation?.editable)
                assertFalse(send(home, SettingsCommand.CONFIRM_SMART))
                assertTrue(send(home, SettingsCommand.OPEN_AUTOMATION))
                var frame = displayed { it.page == SettingsDestination.AUTOMATION && it.automation?.editable == true }
                assertEquals("BALANCED", frame.automation?.level)
                assertEquals(null, frame.connection)
                capture("task-settings")
                assertFalse(send(frame, SettingsCommand.LEVEL, "FULL"))
                assertFalse(send(frame, SettingsCommand.LEVEL, "SMART"))
                assertFalse(send(frame, SettingsCommand.CONFIRM_SMART, "FULL"))
                assertFalse(send(frame, SettingsCommand.LEVEL, "UNKNOWN"))
                assertFalse(send(frame, SettingsCommand.AUTO_START, "bad"))
                assertFalse(send(frame, SettingsCommand.OPEN_MODEL))
                for (name in listOf("CAUTIOUS", "CONVENIENT", "BALANCED")) {
                    assertTrue(send(frame, SettingsCommand.LEVEL, name))
                    assertEquals(name, repo.automationSettings.first().level)
                    val stale = frame
                    frame = displayed { it.automation?.level == name }
                    assertFalse(send(stale, SettingsCommand.CONFIRM_FULL))
                }
                if (frame.provider != SettingsProvider.LOCAL) {
                    assertFalse(send(frame, SettingsCommand.REASONING, "high"))
                    assertTrue(send(frame, SettingsCommand.REASONING_MENU))
                    val first = displayed { it.automation?.choosingEffort == true }
                    assertFalse(send(first, SettingsCommand.CONFIRM_FULL))
                    assertFalse(send(first, SettingsCommand.REASONING, "unknown"))
                    capture("task-settings-effort")
                    scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                    val closed = displayed { it.page == SettingsDestination.AUTOMATION && it.automation?.choosingEffort == false }
                    assertEquals("medium", closed.automation?.reasoning)
                    assertFalse(send(first, SettingsCommand.REASONING, "low"))
                    assertTrue(send(closed, SettingsCommand.REASONING_MENU))
                    val second = displayed { it.automation?.choosingEffort == true }
                    assertTrue(send(second, SettingsCommand.REASONING, "high"))
                    frame = displayed { it.automation?.reasoning == "high" && it.automation.choosingEffort == false }
                    assertEquals("high", repo.automationSettings.first().reasoningEffort)
                } else assertFalse(send(frame, SettingsCommand.REASONING_MENU))
                val preReview = frame
                assertTrue(send(frame, SettingsCommand.CONFIRM_SMART))
                frame = displayed { it.automation?.level == "SMART" }
                assertEquals("SMART", repo.automationSettings.first().level)
                assertFalse(send(preReview, SettingsCommand.CONFIRM_SMART))
                assertFalse(send(frame, SettingsCommand.SHIZUKU_TOOLS, "true"))
                capture("smart-settings")
                assertTrue(send(frame, SettingsCommand.BACK))
                val summary = displayed { it.page == SettingsDestination.HOME && it.automation?.level == "SMART" }
                assertEquals(original.autoStart, summary.automation?.autoStart)
                assertEquals(false, summary.automation?.editable)
                assertFalse(send(summary, SettingsCommand.AUTO_START, (!original.autoStart).toString()))
                capture("smart-summary")
                assertTrue(send(summary, SettingsCommand.OPEN_AUTOMATION))
                frame = displayed { it.page == SettingsDestination.AUTOMATION && it.automation?.level == "SMART" }
                assertTrue(send(frame, SettingsCommand.CONFIRM_FULL))
                frame = displayed { it.automation?.level == "FULL" }
                assertTrue(send(frame, SettingsCommand.AUTO_START, (!original.autoStart).toString()))
                frame = displayed { it.automation?.autoStart == !original.autoStart }
                assertEquals("FULL", repo.automationSettings.first().level)
                assertEquals(legacy, unrelated())

                val initial = TaskSnapshot(testRun, "测试任务", System.currentTimeMillis())
                assertNull(runtime.reserve(initial, expected = baseline))
                assertNotNull(runtime.reserve(initial))
                assertFalse(send(frame, SettingsCommand.LEVEL, "CAUTIOUS"))
                frame = displayed { it.automation?.editable == false }
                assertFalse(send(frame, SettingsCommand.CONFIRM_FULL))
                assertFalse(send(frame, SettingsCommand.CONFIRM_SMART))
                assertFalse(runtime.changeOptions(baseline))
                assertTrue(send(frame, SettingsCommand.BACK))
                val returned = displayed { it.page == SettingsDestination.HOME && it.automation?.autoStart == !original.autoStart }
                assertEquals("FULL", returned.automation?.level)
                assertEquals(false, returned.automation?.editable)
                assertFalse(send(returned, SettingsCommand.CONFIRM_FULL))
                assertFalse(send(returned, SettingsCommand.AUTO_START, "true"))
                capture("settings-root")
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
