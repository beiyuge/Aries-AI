package com.ai.phoneagent

import android.graphics.Color
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.ai.phoneagent.core.designsystem.R as DesignR
import com.ai.phoneagent.data.preferences.AppPreferencesRepository
import com.ai.phoneagent.ui.onboarding.OnboardingFlowMode
import com.ai.phoneagent.ui.onboarding.OnboardingScreen

/** Only owns visibility and the activity bars. OnboardingScreen owns the step,
 * permission results, guide persistence and Back for every entry point. */
internal class MainOnboardingOverlay(
    private val activity: AppCompatActivity,
    private val appPrefs: AppPreferencesRepository,
) {
    private var mode by mutableStateOf<OnboardingFlowMode?>(null)

    private var resolved by mutableStateOf(false)
    private var lookup: Job? = null

    fun isShowing() = !resolved || mode != null

    fun refresh() {
        if (mode != null || lookup?.isActive == true) return
        lookup = activity.lifecycleScope.launch {
            val flow = when {
                !appPrefs.userAgreementAcceptedFlow.first() -> OnboardingFlowMode.ONBOARDING
                !appPrefs.permGuideShownFlow.first() -> OnboardingFlowMode.PERMISSION_ONLY
                else -> null
            }
            show(flow)
            resolved = true
        }
    }

    @Composable
    fun Render() {
        val flow = mode ?: return
        Surface(color = MaterialTheme.colorScheme.background) {
            OnboardingScreen(
                flowMode = flow,
                appPreferencesRepository = appPrefs,
                onBack = { if (flow == OnboardingFlowMode.PERMISSION_ONLY) show(null) },
                onDone = { show(null) },
            )
        }
    }

    private fun show(flow: OnboardingFlowMode?) {
        if (mode == flow) return
        mode = flow
        val color = if (flow == null) Color.TRANSPARENT
            else ContextCompat.getColor(activity, DesignR.color.m3t_drawer_background)
        val window = activity.window
        window.statusBarColor = color
        window.navigationBarColor = color
        val light = activity.resources.getBoolean(DesignR.bool.m3t_light_system_bars)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
    }
}
