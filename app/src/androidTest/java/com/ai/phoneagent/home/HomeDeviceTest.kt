package com.ai.phoneagent.home

import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import android.view.ViewGroup
import androidx.core.view.descendants
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ai.phoneagent.MainActivity
import com.ai.phoneagent.R
import com.ai.phoneagent.automation.AutomationRuntime
import com.ai.phoneagent.automation.HomeCommand
import com.ai.phoneagent.automation.HomeFrame
import com.ai.phoneagent.data.local.ConversationRecord
import com.ai.phoneagent.data.local.ConversationStorageRepository
import com.ai.phoneagent.data.local.StoredMessageRecord
import com.ai.phoneagent.data.preferences.AppPreferencesRepository
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
        val local = prefs.apiUseLocalModelFlow.first()
        val original = archive.open(restore = true)
        val id = generateSequence(720010L) { it + 1 }.first { key -> original.rows.none { it.id == key } }
        val seeded = ConversationRecord(id, "明天的闹钟", listOf(
            StoredMessageRecord("我", "明天上午十点提醒我出门", true),
            ChatProtocol.restore(StoredMessageRecord("Aries", "<think>核对时间</think>**明天上午 10 点**，仅响一次。", false)),
        ), System.currentTimeMillis())
        try {
            prefs.setUserAgreementAccepted(true)
            prefs.setPermGuideShown(true)
            prefs.setApiUseLocalModel(false)
            assertTrue(runtime.changeOptions(settings.copy(reasoningEffort = "default")))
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
                                    (frame.composer == null || host.composerHeight > 0) && matches(frame)) {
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
                    val first = painted { it.composer?.let { model -> model.editable && model.empty } == true }
                    capture("home-flutter")
                    assertNull(first.history)
                    assertFalse(send(first, HomeCommand.DELETE, token = id))
                    assertFalse(send(first, HomeCommand.REASONING, "invalid"))
                    assertTrue(send(first, HomeCommand.REASONING, "high"))
                    val changed = painted { it.composer?.reasoning == "high" }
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
                    assertTrue(send(active, HomeCommand.NEW_CHAT))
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
            prefs.setApiUseLocalModel(local)
            prefs.setPermGuideShown(shown)
            prefs.setUserAgreementAccepted(accepted)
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
