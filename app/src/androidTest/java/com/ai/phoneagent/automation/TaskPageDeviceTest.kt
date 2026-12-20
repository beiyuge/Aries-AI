package com.ai.phoneagent.automation

import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.fragment.app.FragmentActivity
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.core.designsystem.theme.AriesMaterialTheme
import com.ai.phoneagent.core.designsystem.theme.ThemeColorStyle
import com.ai.phoneagent.core.designsystem.theme.ThemeMode
import com.ai.phoneagent.data.preferences.VirtualDisplayConfigRepository
import java.io.File
import java.util.UUID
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
import org.koin.core.context.GlobalContext

/** Runs on a test AVD. Never submits a goal to a real model or forwards a gesture to another app. */
@RunWith(AndroidJUnit4::class)
class TaskPageDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun flutterTaskRendersAndStaleOrDuplicatedAnswersAreRejected(): Unit = runBlocking {
        val runtime = GlobalContext.get().get<AutomationRuntime>()
        val repo = GlobalContext.get().get<VirtualDisplayConfigRepository>()
        val original = runtime.options.filterNotNull().first()
        val dark = mutableStateOf(false)
        val before = runtime.task.value
        val run = UUID.randomUUID().toString()
        val initial = TaskSnapshot(run, "查找周末前往杭州的车次", System.currentTimeMillis(),
            TaskStatus.WAITING_INPUT, 2, "第 1 步  正在定位应用\n第 2 步  等待用户处理",
            "你希望从哪个城市出发？", 5, 5, isolated = true, level = "BALANCED")
        try {
            assertNotNull(runtime.reserve(initial))
            assertNull(runtime.reserve(initial.copy(runId = "parallel")))
            ActivityScenario.launch(FragmentActivity::class.java).use { scenario ->
                scenario.awaitHostFocus()
                scenario.onActivity { activity ->
                    activity.setContent {
                        AriesMaterialTheme(
                            themeMode = if (dark.value) ThemeMode.DARK else ThemeMode.LIGHT,
                            themeColorStyle = if (dark.value) ThemeColorStyle.FOREST else ThemeColorStyle.DEFAULT,
                            amoledDark = dark.value,
                        ) {
                            TaskDestination(rememberNavController(), run) {}
                        }
                    }
                }
                awaitFrame(scenario, initial.sequence, "你希望从哪个城市出发？")
                captureIfRequested("task-input")
                scenario.onActivity { activity ->
                    val fragment = activity.supportFragmentManager.fragments.filterIsInstance<TaskFlutterFragment>().single()
                    assertFalse(fragment.submit("other", 5, 5, TaskCommand.ANSWER, "上海"))
                    assertFalse(fragment.submit(run, 4, 5, TaskCommand.ANSWER, "上海"))
                    assertFalse(fragment.submit(run, 5, 4, TaskCommand.ANSWER, "上海"))
                    assertFalse(fragment.submit(run, 5, 5, TaskCommand.ANSWER, " "))
                    assertTrue(fragment.submit(run, 5, 5, TaskCommand.ANSWER, "上海"))
                    assertFalse(fragment.submit(run, 5, 5, TaskCommand.ANSWER, "上海"))
                }
                val question = "允许在 com.example.travel 中点击「保存行程」？仅本次有效。"
                scenario.onActivity { dark.value = true }
                runtime.mutableTask.value = initial.copy(
                    status = TaskStatus.WAITING_CONFIRM, steps = 3, sequence = 7, promptId = 7, message = question,
                )
                awaitFrame(scenario, 7, question)
                captureIfRequested("task-confirm")
                scenario.onActivity { activity ->
                    val fragment = activity.supportFragmentManager.fragments.filterIsInstance<TaskFlutterFragment>().single()
                    assertFalse(fragment.submit(run, 5, 5, TaskCommand.ANSWER, "上海"))
                    assertFalse(fragment.submit(run, 7, 7, TaskCommand.ANSWER, "不属于此确认的答案"))
                    assertTrue(fragment.submit(run, 7, 7, TaskCommand.ANSWER, ""))
                    dark.value = false
                }
                runtime.mutableTask.value = initial.copy(
                    status = TaskStatus.MODEL_REPORTED_COMPLETE, steps = 4, sequence = 9, promptId = 0,
                    message = "已列出上海出发的周末车次。", log = initial.log + "\n第 4 步  任务已结束",
                )
                awaitFrame(scenario, 9, "已列出上海出发的周末车次。")
                captureIfRequested("task-result")
                assertFalse(runtime.submit(run, 9, ControlEvent("cancel")))
                assertEquals(run, runtime.task.value?.runId)
            }
        } finally {
            runtime.release(run)
            runtime.mutableTask.value = before
            runtime.changeOptions(original)
            withTimeout(15_000) { repo.automationSettings.first { it == original } }
        }
    }

    private suspend fun awaitFrame(scenario: ActivityScenario<FragmentActivity>, sequence: Long, expected: String) {
        // Cold JIT startup on a software-emulated CPU can take several minutes.
        // Require a Dart post-frame acknowledgment, not just a snapshot in Android memory.
        withTimeout(360_000) {
            var visible = false
            while (!visible) {
                delay(500)
                scenario.onActivity { activity ->
                    val fragment = activity.supportFragmentManager.fragments.filterIsInstance<TaskFlutterFragment>().singleOrNull()
                    val rendered = fragment?.displayedFrame
                    if (rendered != null && rendered.sequence == sequence &&
                        fragment.flutterEngine?.renderer?.isDisplayingFlutterUi == true
                    ) {
                        assertEquals(expected, rendered.message)
                        visible = true
                    }
                }
            }
        }
    }

    private suspend fun captureIfRequested(name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureUi") != "true") return
        delay(3500)
        val image = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        val file = File(instrumentation.targetContext.cacheDir, "$name.png")
        file.outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }
}
