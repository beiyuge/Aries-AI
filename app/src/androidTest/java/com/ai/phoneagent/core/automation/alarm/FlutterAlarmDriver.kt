package com.ai.phoneagent.core.automation.alarm

import androidx.fragment.app.FragmentActivity
import androidx.test.platform.app.InstrumentationRegistry
import com.ai.phoneagent.automation.HomeCommand
import com.ai.phoneagent.automation.HomeFrame
import com.ai.phoneagent.home.HomeFlutterFragment
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Wait for Dart's post-frame receipt before issuing any edit or confirmation. */
internal class FlutterAlarmDriver(private val activity: FragmentActivity) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private fun host() = activity.supportFragmentManager.fragments.filterIsInstance<HomeFlutterFragment>()
        .firstOrNull { it.isResumed && it.rendered?.alarm != null }

    fun painted(input: String? = null): HomeFrame = runBlocking {
        withTimeout(120_000) {
            var found: HomeFrame? = null
            while (found == null) {
                instrumentation.runOnMainSync {
                    found = host()?.rendered?.takeIf { it.visible && (input == null || it.alarm?.input == input) }
                }
                if (found == null) delay(100)
            }
            checkNotNull(found)
        }
    }

    fun submit(frame: HomeFrame, command: HomeCommand, value: String = frame.alarm!!.input): Boolean = runBlocking {
        val accepted = CompletableDeferred<Boolean>()
        instrumentation.runOnMainSync {
            val fragment = host()
            if (fragment == null) accepted.complete(false)
            else fragment.submit(frame.revision, command, frame.alarm!!.token, value) {
                accepted.complete(it.getOrThrow())
            }
        }
        withTimeout(30_000) { accepted.await() }
    }
}
