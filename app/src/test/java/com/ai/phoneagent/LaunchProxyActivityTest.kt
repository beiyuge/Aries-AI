package com.ai.phoneagent

import android.app.Application
import android.content.Intent
import android.os.Bundle
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [30, 35])
class LaunchProxyActivityTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun launch(target: Intent, isolated: Boolean = false, restored: Boolean = false): Intent? {
        LaunchProxyActivity.launch(app, target)
        val proxy = shadowOf(app).nextStartedActivity
        assertEquals(LaunchProxyActivity::class.java.name, proxy.component?.className)
        if (isolated) proxy.putExtra("display_id", 5)
        val controller = Robolectric.buildActivity(LaunchProxyActivity::class.java, proxy)
            .create(if (restored) Bundle() else null)
        val activity = controller.get()
        assertTrue(activity.isFinishing)
        val forwarded = shadowOf(activity).nextStartedActivity
        controller.destroy()
        return forwarded
    }

    @Test fun aForegroundTargetIsForwardedOnce() {
        val target = Intent(Intent.ACTION_MAIN).setClassName("sample.clock", "sample.clock.Main")
        val forwarded = checkNotNull(launch(target))
        assertEquals(target.component, forwarded.component)
        assertTrue(forwarded.flags and Intent.FLAG_ACTIVITY_NO_ANIMATION != 0)
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun neverFallsBackFromIsolationOrReplaysARecreatedTrampoline() {
        val target = Intent(Intent.ACTION_MAIN).setClassName("sample.clock", "sample.clock.Main")
        assertNull(launch(target, isolated = true))
        assertNull(launch(target, restored = true))
        assertNull(launch(Intent(Intent.ACTION_MAIN)))
    }
}
