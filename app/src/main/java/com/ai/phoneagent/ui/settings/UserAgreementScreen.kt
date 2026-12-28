package com.ai.phoneagent.ui.settings

import androidx.compose.runtime.Composable
import androidx.navigation.NavController
import com.ai.phoneagent.navigation.Routes
import com.ai.phoneagent.ui.onboarding.OnboardingRoute

@Composable
fun UserAgreementScreen(navController: NavController) =
    OnboardingRoute(navController, Routes.Onboarding.FLOW_VIEW_ONLY)
