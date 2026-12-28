package com.ai.phoneagent.automation

import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ActivityScenario
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

/** Let Android deliver the initial window focus event before attaching the tested
 * renderer. Starting the first Flutter isolate during that event can exceed
 * Android's input dispatch timeout on software-emulated CPUs. */
internal suspend fun ActivityScenario<FragmentActivity>.awaitHostFocus() = withTimeout(60_000) {
    var focused = false
    while (!focused) {
        onActivity { focused = it.hasWindowFocus() }
        if (!focused) delay(100)
    }
}
