package com.ai.phoneagent.ui.settings

import androidx.compose.runtime.Composable
import androidx.navigation.NavController
import com.ai.phoneagent.automation.GuideCommand
import com.ai.phoneagent.automation.GuideFrame
import com.ai.phoneagent.automation.GuidePage
import com.ai.phoneagent.ui.flutter.flutterPalette
import com.ai.phoneagent.ui.onboarding.GuideSurface

@Composable
fun LicensesScreen(navController: NavController) {
    GuideSurface(GuideFrame(0, GuidePage.LICENSES, flutterPalette())) { action ->
        action.command == GuideCommand.BACK && navController.popBackStack()
    }
}
