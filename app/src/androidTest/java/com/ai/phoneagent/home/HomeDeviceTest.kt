package com.ai.phoneagent.home

import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import android.app.Activity
import android.content.Intent
import android.provider.AlarmClock
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.core.view.descendants
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ai.phoneagent.AutomationOverlay
import com.ai.phoneagent.MainActivity
import com.ai.phoneagent.R
import com.ai.phoneagent.automation.AutomationRuntime
import com.ai.phoneagent.automation.HomeCommand
import com.ai.phoneagent.automation.HomeFrame
import com.ai.phoneagent.data.local.ConversationRecord
import com.ai.phoneagent.data.local.ConversationStorageRepository
import com.ai.phoneagent.data.local.StoredMessageRecord
import com.ai.phoneagent.data.preferences.AppPreferencesRepository
import com.ai.phoneagent.data.preferences.AutomationResultsRepository
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.viewmodel.AutomationViewModel
import org.koin.androidx.viewmodel.ext.android.viewModel
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

/** Real launcher, Room, JNI, Pigeon and Flutter texture. No API key or device action required. */
@RunWith(AndroidJUnit4::class)
class HomeDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun launcherRestoresDraftAndBindsHistoryAndReasoningToPaintedFrames(): Unit = runBlocking {
        val graph = GlobalContext.get()
        val prefs = graph.get<AppPreferencesRepository>()
        val archive = graph.get<ChatArchive>()
        val storage = graph.get<ConversationStorageRepository>()
        val runtime = graph.get<AutomationRuntime>()
        val settings = runtime.options.filterNotNull().first()
        val accepted = prefs.userAgreementAcceptedFlow.first()
        val shown = prefs.permGuideShownFlow.first()
        val originalProfile = prefs.providers.snapshots.first()
        val original = archive.open(restore = true)
        val id = generateSequence(720010L) { it + 1 }.first { key -> original.rows.none { it.id == key } }
        val seeded = ConversationRecord(id, "明天的闹钟", listOf(
            StoredMessageRecord("我", "明天上午十点提醒我出门", true),
            ChatProtocol.restore(StoredMessageRecord("Aries", "<think>核对时间</think>**明天上午 10 点**，仅响一次。", false)),
        ), System.currentTimeMillis())
        try {
            prefs.setUserAgreementAccepted(true)
            prefs.setPermGuideShown(true)
            if (originalProfile.chat.local) {
                prefs.providers.change(originalProfile.book, "select") { put("id", "official") }
            }
            assertTrue(runtime.changeOptions(settings.copy(reasoningEffort = "medium")))
            archive.save(original.copy(rows = listOf(seeded) + original.rows))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                suspend fun painted(matches: (HomeFrame) -> Boolean): HomeFrame = withTimeout(300_000) {
                    val observed = CompletableDeferred<HomeFrame>()
                    while (!observed.isCompleted) {
                        delay(300)
                        scenario.onActivity { activity ->
                            activity.supportFragmentManager.fragments.filterIsInstance<HomeFlutterFragment>().forEach { host ->
                                val frame = host.rendered
                                if (frame != null && frame.visible && host.flutterEngine?.renderer?.isDisplayingFlutterUi == true &&
                                    matches(frame)) {
                                    observed.complete(frame)
                                }
                            }
                        }
                    }
                    observed.await()
                }
                suspend fun send(origin: HomeFrame, command: HomeCommand, value: String = "", token: Long = 0L): Boolean {
                    val reply = CompletableDeferred<Boolean>()
                    scenario.onActivity { activity ->
                        val host = activity.supportFragmentManager.fragments.filterIsInstance<HomeFlutterFragment>()
                            .single { (it.rendered?.composer != null) == (origin.composer != null) && it.rendered != null }
                        host.submit(origin.revision, command, token, value) { reply.complete(it.getOrThrow()) }
                    }
                    return withTimeout(30_000) { reply.await() }
                }
                try {
                    val initial = painted { it.composer?.let { model -> model.editable && model.empty } == true }
                    capture("home-flutter")
                    assertTrue(send(initial, HomeCommand.MODEL))
                    val choosing = painted { it.composer?.modelMenu?.loading == false }
                    assertNull(choosing.settings)
                    capture("home-model-menu")
                    assertFalse(send(choosing, HomeCommand.CHOOSE_MODEL, "not-enabled", Long.MAX_VALUE))
                    assertTrue(send(choosing, HomeCommand.MODEL))
                    val first = painted { it.composer?.modelMenu == null && it.composer?.editable == true }
                    assertEquals(initial.activeId, first.activeId)
                    assertNull(first.history)
                    assertFalse(send(first, HomeCommand.DELETE, token = id))
                    assertTrue(send(first, HomeCommand.REASONING_MENU))
                    val efforts = painted { it.composer?.choosingEffort == true }
                    assertNull(efforts.composer!!.modelMenu)
                    capture("home-effort-menu")
                    assertFalse(send(efforts, HomeCommand.MODEL))
                    assertFalse(send(efforts, HomeCommand.REASONING, "invalid"))
                    assertTrue(send(efforts, HomeCommand.REASONING, "high"))
                    val changed = painted { it.composer?.let { frame ->
                        frame.reasoning == "high" && frame.choosingEffort != true
                    } == true }
                    assertFalse(changed.composer!!.choosingEffort == true)
                    assertFalse(send(efforts, HomeCommand.REASONING, "low"))
                    assertFalse(send(first, HomeCommand.REASONING, "low"))
                    assertEquals("high", runtime.options.value?.reasoningEffort)
                    assertFalse(send(changed, HomeCommand.CAMERA))
                    assertTrue(send(changed, HomeCommand.ATTACH))
                    val picking = painted { it.composer?.picking == true }
                    capture("home-attachments")
                    assertFalse(send(picking, HomeCommand.REMOVE_ATTACHMENT, token = Long.MAX_VALUE))
                    assertTrue(send(picking, HomeCommand.ATTACH))
                    val after = painted { it.composer?.picking == false }
                    assertFalse(send(picking, HomeCommand.DOCUMENT))
                    assertTrue(send(after, HomeCommand.INPUT, "保留这份草稿", after.composer!!.version))
                    scenario.recreate()
                    val restored = painted { it.composer?.draft == "保留这份草稿" }
                    assertEquals(first.activeId, restored.activeId)
                    capture("home-restored")
                    openHistory(scenario)
                    val history = painted { it.history?.any { row -> row.id == id } == true }
                    assertNull(history.composer)
                    assertFalse(history.history!!.first { it.id == id }.preview.contains("核对时间"))
                    capture("home-history")
                    assertFalse(send(history, HomeCommand.DELETE, token = Long.MAX_VALUE))
                    assertTrue(send(history, HomeCommand.SELECT, token = id))
                    val active = painted { it.composer?.empty == false && it.activeId == id }
                    assertTrue(active.composer!!.draft.isBlank())
                    assertFalse(send(active, HomeCommand.INPUT, "迟到的输入", restored.composer!!.version))
                    capture("home-transcript")
                    checkAlarm(scenario, active, ::send, ::painted)
                    val afterAlarm = painted { it.activeId == id && it.alarm == null && it.composer?.editable == true }
                    val feed = checkNotNull(afterAlarm.transcript)
                    scenario.onActivity { activity ->
                        val fragment = activity.supportFragmentManager.fragments.filterIsInstance<HomeFlutterFragment>()
                            .single { it.rendered?.composer != null }
                        assertTrue(fragment.readMessages(id, feed.version, feed.length)?.isNotEmpty() == true)
                        assertTrue(fragment.readMessages(id, feed.version - 1, feed.length) == null)
                        assertTrue(fragment.readMessages(id + 1, feed.version, feed.length) == null)
                    }
                    assertTrue(send(afterAlarm, HomeCommand.NEW_CHAT))
                    painted { it.activeId == restored.activeId && it.composer?.draft == "保留这份草稿" }
                    openHistory(scenario)
                    val current = painted { it.history != null }
                    assertTrue(send(current, HomeCommand.DELETE, token = id))
                    painted { it.history?.none { row -> row.id == id } == true }
                    withTimeout(30_000) {
                        while (storage.loadConversations().any { it.id == id }) delay(100)
                    }
                } finally {
                    // Finish the real launcher before closing the scenario. Avoid moving it
                    // through the test runner's temporary empty activity on API 30.
                    if (scenario.state != Lifecycle.State.DESTROYED) {
                        scenario.onActivity { it.finish() }
                        withTimeout(90_000) {
                            while (scenario.state != Lifecycle.State.DESTROYED) delay(250)
                        }
                    }
                }
            }
        } finally {
            archive.save(original)
            runtime.changeOptions(settings)
            if (originalProfile.chat.local) {
                val current = prefs.providers.snapshots.first()
                prefs.providers.change(current.book, "select") { put("id", originalProfile.book.selected) }
            }
            prefs.setPermGuideShown(shown)
            prefs.setUserAgreementAccepted(accepted)
        }
    }

    /** Exercise the real home path including a non-empty transcript. Intercept
     * the final intent, so this test cannot schedule an alarm on the host. */
    private suspend fun checkAlarm(
        scenario: ActivityScenario<MainActivity>,
        active: HomeFrame,
        send: suspend (HomeFrame, HomeCommand, String, Long) -> Boolean,
        painted: suspend ((HomeFrame) -> Boolean) -> HomeFrame,
    ) {
        val graph = GlobalContext.get()
        val runtime = graph.get<AutomationRuntime>()
        val results = graph.get<AutomationResultsRepository>()
        val overlay = graph.get<AutomationOverlay>()
        val before = runtime.restoredTask()
        val saved = results.resultFlow.first()
        val launches = mutableListOf<Intent>()
        lateinit var vm: AutomationViewModel
        lateinit var recorder: Activity
        var dismissalDrawn = false
        var launchedAfterDraw = false
        val draw = ViewTreeObserver.OnDrawListener { if (vm.prompt == null) dismissalDrawn = true }
        scenario.onActivity { activity ->
            vm = activity.viewModel<AutomationViewModel>().value
            recorder = object : Activity() {
                init { attachBaseContext(activity) }
                override fun startActivity(intent: Intent) {
                    val painted = activity.supportFragmentManager.fragments.filterIsInstance<HomeFlutterFragment>()
                        .mapNotNull { it.rendered }.any { it.composer != null && it.visible && it.alarm == null }
                    launchedAfterDraw = dismissalDrawn && painted
                    launches.add(intent)
                }
            }
            vm.attachHostActivity(recorder)
        }
        var run: String? = null
        try {
            val question = "定个闹钟"
            assertTrue(send(active, HomeCommand.SEND, question, active.composer!!.version))
            run = withTimeout(30_000) { runtime.task.filterNotNull().first {
                it.status == TaskStatus.WAITING_INPUT && it.goal == question
            }.runId }
            // If the test device has granted the overlay permission, exercise
            // the same fallback as revoking it while an answer is outstanding.
            withTimeout(30_000) {
                var ready = false
                while (!ready) {
                    scenario.onActivity {
                        overlay.view?.takeIf { panel -> panel.isAttachedToWindow }?.let { panel ->
                            panel.context.getSystemService(WindowManager::class.java).removeViewImmediate(panel)
                        }
                        ready = vm.prompt != null
                    }
                    if (!ready) delay(100)
                }
            }
            val initial = painted { it.alarm != null }
            val token = initial.alarm!!.token
            assertFalse(initial.alarm.valid)
            assertFalse(send(initial, HomeCommand.SEND, question, active.composer.version))
            assertFalse(send(initial, HomeCommand.ALARM_TIME, "1000", token + 1))
            assertTrue(send(initial, HomeCommand.ALARM_TIME, "2661", token))
            val invalid = painted { it.alarm?.invalid == true }
            assertFalse(send(invalid, HomeCommand.CONFIRM_ALARM, "2661", token))
            assertTrue(send(invalid, HomeCommand.ALARM_TIME, "1000", token))
            val valid = painted { it.alarm?.valid == true }
            assertTrue(valid.alarm!!.description.contains("10:00"))
            assertFalse(send(invalid, HomeCommand.CONFIRM_ALARM, "1000", token))
            assertFalse(send(valid, HomeCommand.CONFIRM_ALARM, "0700", token))
            assertTrue(launches.isEmpty())
            scenario.onActivity { it.window.decorView.viewTreeObserver.addOnDrawListener(draw) }
            assertTrue(send(valid, HomeCommand.CONFIRM_ALARM, "1000", token))
            assertFalse(send(valid, HomeCommand.CONFIRM_ALARM, "1000", token))
            withTimeout(30_000) { runtime.taskActive.first { !it } }
            assertEquals(TaskStatus.SUBMITTED, runtime.task.value?.status)
            val result = painted { frame ->
                frame.alarm == null && frame.transcript?.cards?.singleOrNull()?.let { card ->
                    card.details && card.status == TaskStatus.SUBMITTED.name
                } == true
            }
            val feed = checkNotNull(result.transcript)
            assertEquals(3L, feed.length)
            scenario.onActivity { activity ->
                val host = activity.supportFragmentManager.fragments.filterIsInstance<HomeFlutterFragment>()
                    .single { it.rendered?.composer != null }
                val line = checkNotNull(host.readMessages(result.activeId, feed.version, feed.length)).first()
                assertEquals(feed.cards.single().index, line.index)
                assertEquals(question, line.instruction ?: line.body)
            }
            assertTrue(result.composer!!.draft.isEmpty())
            capture("home-task-card")
            val intent = launches.single()
            assertTrue("Clock must launch after drawing the dismissed editor", launchedAfterDraw)
            assertEquals(AlarmClock.ACTION_SET_ALARM, intent.action)
            assertEquals(10, intent.getIntExtra(AlarmClock.EXTRA_HOUR, -1))
            assertEquals(0, intent.getIntExtra(AlarmClock.EXTRA_MINUTES, -1))
        } finally {
            scenario.onActivity {
                it.window.decorView.viewTreeObserver.removeOnDrawListener(draw)
                if (runtime.task.value?.runId == run) vm.prompt?.dismiss()
                vm.attachHostActivity(it)
                assertFalse(recorder.isFinishing)
            }
            if (run != null && runtime.task.value?.runId == run) {
                withTimeout(30_000) { runtime.taskActive.first { !it } }
                if (results.resultFlow.first().runId == run) with(saved) {
                    results.saveResult(success, message, steps, time, log, runId, goal, startedAt, status, level)
                }
                if (runtime.task.value?.runId == run) runtime.mutableTask.value = before
            }
        }
    }

    private fun openHistory(scenario: ActivityScenario<MainActivity>) {
        // Keep both renderers on their real frame clocks. A Compose test rule
        // would pause the host while the instrumentation thread waits for Dart.
        val tab = hasText(context.getString(R.string.ui_v2_history)) and hasClickAction()
        scenario.onActivity { activity ->
            val history = (activity.window.decorView as ViewGroup).descendants
                .filterIsInstance<ViewRootForTest>()
                .flatMap { it.semanticsOwner.getAllSemanticsNodes(true).asSequence() }
                .single(tab::matches)
            assertTrue(history.config[SemanticsActions.OnClick].action?.invoke() == true)
        }
    }

    private suspend fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureUi") != "true") return
        android.util.Log.i("HomeDeviceTest", "Capturing $name")
        delay(3500)
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            File(context.cacheDir, "$name.png").outputStream().use {
                check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            bitmap.recycle()
        }
    }
}
