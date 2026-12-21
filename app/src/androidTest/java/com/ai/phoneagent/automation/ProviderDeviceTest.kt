package com.ai.phoneagent.automation

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ai.phoneagent.core.designsystem.theme.AriesMaterialTheme
import com.ai.phoneagent.data.preferences.AppPreferencesRepository
import com.ai.phoneagent.data.security.AndroidKeyStoreSecretStore
import com.ai.phoneagent.net.resolvedModel
import com.ai.phoneagent.home.HomeFlutterFragment
import com.ai.phoneagent.ui.settings.SettingsRoute
import com.ai.phoneagent.viewmodel.SettingsViewModel
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

/** An isolated vault, a loopback directory, and a local connection probe.
 * Never reads a real credential or contacts a public service. */
@RunWith(AndroidJUnit4::class)
class ProviderDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun twoKeysDiscoverDifferentModelsAndStaleActionsAreRejected(): Unit = runBlocking {
        val context = instrumentation.targetContext
        val dir = File(context.cacheDir, "provider-fixture-${UUID.randomUUID()}").apply { mkdirs() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        fun data(name: String) = PreferenceDataStoreFactory.create(scope = scope) { File(dir, "$name.preferences_pb") }
        val prefs = AppPreferencesRepository(context, AndroidKeyStoreSecretStore(), data("style"), data("keys"), data("old"))
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val calls = CopyOnWriteArrayList<String>()
        val tests = CopyOnWriteArrayList<String>()
        scope.launch {
            while (isActive) {
                val socket = try { server.accept() } catch (_: java.io.IOException) { break }
                socket.use {
                    it.soTimeout = 8000
                    val input = it.getInputStream().bufferedReader()
                    val line = input.readLine()
                    val headers = generateSequence { input.readLine()?.takeIf(String::isNotBlank) }.toList()
                    val probe = line == "POST /v1/chat/completions HTTP/1.1"
                    val name = when {
                        !probe && line != "GET /v1/models HTTP/1.1" -> "invalid-method"
                        headers.any { value -> value.endsWith("Bearer example-first") } -> "chat-a"
                        headers.any { value -> value.endsWith("Bearer example-second") } -> "chat-b"
                        else -> "invalid-key"
                    }
                    val body = if (probe) {
                        val size = headers.first { h -> h.startsWith("Content-Length:", true) }
                            .substringAfter(':').trim().toInt()
                        val request = CharArray(size)
                        var offset = 0
                        while (offset < size) {
                            val read = input.read(request, offset, size - offset)
                            require(read > 0)
                            offset += read
                        }
                        val model = org.json.JSONObject(String(request)).getString("model")
                        tests.add("$name/$model")
                        """{"choices":[{"message":{"role":"assistant","content":"OK"}}]}"""
                    } else {
                        calls.add(name)
                        """{"data":[{"id":"$name"},{"id":"common"},{"id":"common"}]}"""
                    }
                    val response = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                    it.getOutputStream().apply { write(response.toByteArray()); flush() }
                }
            }
        }
        try {
            ActivityScenario.launch(FragmentActivity::class.java).use { scene ->
                scene.awaitHostFocus()
                scene.onActivity { activity ->
                    val koin = GlobalContext.get()
                    activity.setContent {
                        val settings = viewModel<SettingsViewModel> {
                            SettingsViewModel(activity.application, prefs, koin.get(), koin.get())
                        }
                        AriesMaterialTheme { SettingsRoute(rememberNavController(), settings, embedded = true) }
                    }
                }
                fun FragmentActivity.host() = supportFragmentManager.fragments.filterIsInstance<HomeFlutterFragment>().singleOrNull()
                suspend fun painted(predicate: (SettingsFrame) -> Boolean): SettingsFrame = withTimeout(240_000) {
                    val frame = CompletableDeferred<SettingsFrame>()
                    while (!frame.isCompleted) {
                        delay(150)
                        scene.onActivity { it.host()?.rendered?.settings?.takeIf { it.loading == null }?.takeIf(predicate)?.let(frame::complete) }
                    }
                    frame.await()
                }
                suspend fun send(action: HomeFlutterFragment.((Result<Boolean>) -> Unit) -> Unit): Boolean {
                    val done = CompletableDeferred<Boolean>()
                    scene.onActivity { checkNotNull(it.host()).action { answer -> done.complete(answer.getOrThrow()) } }
                    return withTimeout(45_000) { done.await() }
                }
                suspend fun command(frame: SettingsFrame, cmd: SettingsCommand, value: String = "") =
                    send { submit(frame.revision, cmd, value, it) }

                val home = painted { it.page == SettingsDestination.HOME }
                capture("settings-home")
                assertTrue(command(home, SettingsCommand.OPEN_MODEL))
                val first = painted { it.page == SettingsDestination.MODEL }
                val url = "http://127.0.0.1:${server.localPort}/v1"
                assertTrue(send { saveProvider(first.revision, null, "本机测试服务", url, "", "个人", "example-first", it) })
                val one = painted { it.connection?.modelCount == 2L }
                assertFalse(one.toString().contains("example-first"))
                assertFalse(send { saveKey(first.revision, null, "过期页面", "example-second", it) })
                // Storing a credential opens the searchable picker automatically.
                assertEquals(listOf("chat-a", "common"), one.connection!!.models)
                assertEquals(emptyList<String>(), one.connection!!.enabledModels)
                assertFalse(send { saveEnabledModels(one.revision, listOf("chat-b"), it) })
                assertTrue(send { saveEnabledModels(one.revision, listOf("common","chat-a"), it) })
                val selected = painted { it.model == "common" && it.connection?.models == null }
                assertTrue(command(selected, SettingsCommand.VERIFY_CONNECTION))
                val test = painted { it.connection?.testing == true && it.connection.models != null }
                assertEquals(listOf("common", "chat-a"), test.connection!!.models)
                assertTrue(tests.isEmpty())
                assertFalse(command(test, SettingsCommand.SELECT_MODEL, "chat-a"))
                assertFalse(command(test, SettingsCommand.VERIFY_CONNECTION, "chat-b"))
                capture("test-model")
                assertTrue(command(test, SettingsCommand.VERIFY_CONNECTION, "chat-a"))
                val tested = painted { it.connection?.testModel == "chat-a" && it.connection.testPassed == true }
                assertEquals("common", tested.model)
                assertFalse(tested.positive)
                assertEquals("common", prefs.chatProfileFlow.first().resolvedModel())
                assertEquals(listOf("chat-a/chat-a"), tests.toList())
                assertTrue(send { saveKey(tested.revision, null, "工作", "example-second", it) })
                val two = painted { it.connection?.keys?.size == 2 && it.connection.modelCount == 2L }
                assertNull(two.connection!!.testModel)
                capture("provider-keys")
                assertEquals("chat-b", two.connection!!.models?.firstOrNull())
                assertEquals(emptyList<String>(), two.connection!!.enabledModels)
                capture("provider-models")
                assertFalse(send { saveEnabledModels(one.revision, listOf("common"), it) })
                assertTrue(send { saveEnabledModels(two.revision, listOf("chat-b"), it) })
                val second = painted { it.model == "chat-b" && it.connection?.models == null }
                val chat = prefs.chatProfileFlow.first()
                assertEquals("chat-b", chat.resolvedModel())
                assertEquals("chat-b", chat.resolvedModel(automation = true))
                assertEquals("example-second", prefs.providers.credential(chat))
                val oldKey = one.connection!!.activeKey
                assertTrue(command(second, SettingsCommand.SELECT_KEY, oldKey))
                val restored = painted { it.connection?.activeKey == oldKey && it.connection.modelCount == 2L }
                assertEquals(listOf("chat-a","chat-b","chat-a"), calls.toList())
                assertEquals("common", restored.model)
                assertEquals(listOf("common","chat-a"), restored.connection!!.enabledModels)
                assertTrue(command(restored, SettingsCommand.REMOVE_PROVIDER, restored.connection!!.activeProvider))
                val remaining = painted { it.provider == SettingsProvider.OFFICIAL }
                assertTrue(remaining.connection!!.activeKey.isEmpty())
                assertTrue(remaining.connection.keys.isEmpty())
                assertTrue(dir.walkTopDown().filter { it.isFile }.none { it.readBytes().decodeToString().contains("example-") })
                assertTrue(command(remaining, SettingsCommand.BACK))
                val back = painted { it.page == SettingsDestination.HOME }
                assertTrue(command(back, SettingsCommand.OPEN_APPEARANCE))
                painted { it.appearance != null }
                capture("appearance")
            }
        } finally {
            server.close()
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    private suspend fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureUi") != "true") return
        delay(2500)
        val image = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            File(instrumentation.targetContext.cacheDir, "$name.png").outputStream().use {
                check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            image.recycle()
        }
    }
}
