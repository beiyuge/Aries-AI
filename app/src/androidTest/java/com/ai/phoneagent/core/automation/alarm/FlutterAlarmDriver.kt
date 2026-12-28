package com.ai.phoneagent.core.automation.alarm

import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.ai.phoneagent.automation.HomeCommand
import com.ai.phoneagent.automation.HomeFrame
import com.ai.phoneagent.automation.awaitHostFocus
import com.ai.phoneagent.home.HomeFlutterFragment
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Let the activity receive its first focus event before starting the Flutter engine.
 * Compose idleness cannot tell us whether the Dart editor has been rendered. */
internal fun withAlarmEditor(test: (FlutterAlarmDriver) -> Unit) {
    ActivityScenario.launch(FragmentActivity::class.java).use { scene ->
        runBlocking { scene.awaitHostFocus() }
        lateinit var host: FragmentActivity
        scene.onActivity { host = it }
        test(FlutterAlarmDriver(host))
    }
}

internal class FlutterAlarmDriver(val activity: FragmentActivity) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private fun host() = activity.supportFragmentManager.fragments.filterIsInstance<HomeFlutterFragment>()
        .firstOrNull { it.isResumed && it.rendered?.alarm != null }

    fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    fun setContent(content: @Composable () -> Unit) = onMain { activity.setContent(content = content) }

    private fun <T : Any> awaitValue(timeout: Long, read: () -> T?): T = runBlocking {
        withTimeout(timeout) {
            var value = onMain(read)
            while (value == null) {
                delay(100)
                value = onMain(read)
            }
            value
        }
    }

    fun await(condition: () -> Boolean) {
        awaitValue(30_000) { Unit.takeIf { condition() } }
    }

    /** Only a post-frame receipt for this exact input permits the next command. */
    fun painted(input: String? = null): HomeFrame = awaitValue(240_000) {
        host()?.rendered?.takeIf { it.visible && (input == null || it.alarm?.input == input) }
    }

    fun submit(frame: HomeFrame, command: HomeCommand, value: String = frame.alarm!!.input): Boolean = runBlocking {
        val accepted = CompletableDeferred<Boolean>()
        onMain {
            val fragment = host()
            if (fragment == null) accepted.complete(false)
            else fragment.submit(frame.revision, command, frame.alarm!!.token, value) {
                accepted.complete(it.getOrThrow())
            }
        }
        withTimeout(30_000) { accepted.await() }
    }
}
