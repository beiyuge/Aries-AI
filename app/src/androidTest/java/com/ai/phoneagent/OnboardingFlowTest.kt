package com.ai.phoneagent

import androidx.activity.compose.setContent
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ai.phoneagent.automation.GuideAction
import com.ai.phoneagent.automation.GuideCommand
import com.ai.phoneagent.automation.GuideFrame
import com.ai.phoneagent.automation.GuidePage
import com.ai.phoneagent.automation.awaitHostFocus
import com.ai.phoneagent.core.designsystem.theme.AriesMaterialTheme
import com.ai.phoneagent.data.preferences.AppPreferencesRepository
import com.ai.phoneagent.ui.onboarding.GuideFlutterFragment
import com.ai.phoneagent.ui.onboarding.OnboardingFlowMode
import com.ai.phoneagent.ui.onboarding.OnboardingScreen
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class OnboardingFlowTest {
    @Test fun welcomeContinuesToAgreementWithoutChangingUserData(): Unit = runBlocking {
        val preferences = GlobalContext.get().get<AppPreferencesRepository>()
        suspend fun data() = preferences.userAgreementAcceptedFlow.first() to preferences.permGuideShownFlow.first()
        val original = data()
        ActivityScenario.launch(FragmentActivity::class.java).use { scenario ->
            scenario.awaitHostFocus()
            scenario.onActivity { activity ->
                activity.setContent {
                    AriesMaterialTheme {
                        OnboardingScreen(OnboardingFlowMode.ONBOARDING, preferences, {}, {})
                    }
                }
            }
            suspend fun displayed(page: GuidePage) = withTimeout(360_000) {
                val ready = CompletableDeferred<GuideFrame>()
                while (!ready.isCompleted) {
                    delay(300)
                    scenario.onActivity { activity ->
                        val fragment = activity.supportFragmentManager.fragments
                            .filterIsInstance<GuideFlutterFragment>().singleOrNull()
                        if (fragment?.flutterEngine?.renderer?.isDisplayingFlutterUi == true) {
                            fragment.rendered?.takeIf { it.page == page }?.let { ready.complete(it) }
                        }
                    }
                }
                ready.await()
            }
            suspend fun submit(frame: GuideFrame, command: GuideCommand, flag: Boolean? = null): Boolean {
                val result = CompletableDeferred<Boolean>()
                scenario.onActivity { activity ->
                    val host = activity.supportFragmentManager.fragments.filterIsInstance<GuideFlutterFragment>().single()
                    host.submit(frame.revision, GuideAction(command, flag)) {
                        result.complete(it.getOrThrow())
                    }
                }
                return withTimeout(30_000) { result.await() }
            }

            val welcome = displayed(GuidePage.WELCOME)
            capture("welcome")
            assertFalse(submit(welcome, GuideCommand.BACK))
            assertFalse(submit(welcome, GuideCommand.ACCEPT, true))
            assertTrue(submit(welcome, GuideCommand.NEXT))
            val agreement = displayed(GuidePage.AGREEMENT)
            capture("agreement")
            assertFalse(submit(agreement, GuideCommand.ACCEPT))
            assertFalse(submit(agreement, GuideCommand.ACCEPT, false))
            assertFalse(submit(agreement, GuideCommand.FINISH))
            assertFalse(submit(agreement, GuideCommand.MICROPHONE))
            assertFalse(submit(welcome, GuideCommand.ACCEPT, true))
            assertTrue(submit(agreement, GuideCommand.TERMS))
            val terms = displayed(GuidePage.TERMS)
            assertTrue(!terms.terms.isNullOrBlank())
            capture("terms")
            assertFalse(submit(terms, GuideCommand.ACCEPT, true))
            assertTrue(submit(terms, GuideCommand.BACK))
            val returned = displayed(GuidePage.AGREEMENT)
            assertFalse(submit(agreement, GuideCommand.ACCEPT, true))
            assertTrue(submit(returned, GuideCommand.BACK))
            displayed(GuidePage.WELCOME)
        }
        assertEquals(original, data())
    }

    private suspend fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureUi") != "true") return
        delay(3500)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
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
