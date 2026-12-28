package com.ai.phoneagent.ui.updates

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavController
import com.ai.phoneagent.automation.GuideCommand
import com.ai.phoneagent.automation.GuideFrame
import com.ai.phoneagent.automation.GuideHistory
import com.ai.phoneagent.automation.GuidePage
import com.ai.phoneagent.ui.flutter.flutterPalette
import com.ai.phoneagent.ui.onboarding.GuideSurface
import com.ai.phoneagent.viewmodel.UpdateHistoryViewModel
import org.koin.androidx.compose.koinViewModel

@Composable
fun UpdateHistoryScreen(
    navController: NavController,
    viewModel: UpdateHistoryViewModel = koinViewModel(),
) {
    val context = LocalContext.current
    val state = viewModel.uiState.collectAsState().value
    val visible = remember(state) { state.visible }
    var selection by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = visible.find { it.versionTag == selection }
    val palette = flutterPalette()
    val frame = remember(state, selected, palette) {
        if (selected != null) {
            GuideFrame(0, GuidePage.RELEASE, palette, release = selected.project(withNotes = true))
        } else {
            val list = GuideHistory(
                visible.map { it.project(withNotes = false) },
                state.loading, state.includePrerelease, state.hasMore, state.error,
            )
            GuideFrame(0, GuidePage.HISTORY, palette, history = list)
        }
    }
    BackHandler(enabled = selected != null) { selection = null }
    GuideSurface(frame) { action ->
        when {
            action.command == GuideCommand.BACK ->
                if (selected != null) selection = null else navController.popBackStack()
            viewModel.uiState.value !== state -> return@GuideSurface false
            selected != null -> return@GuideSurface context.handleRelease(selected, action)
            action.command == GuideCommand.PRERELEASE ->
                viewModel.setIncludePrerelease(action.flag ?: return@GuideSurface false)
            action.command == GuideCommand.RETRY && state.error != null -> viewModel.loadMore()
            action.command == GuideCommand.MORE && !state.loading && state.hasMore && state.error == null ->
                viewModel.loadMore()
            else -> {
                val entry = visible.item(action.item) ?: return@GuideSurface false
                if (action.command == GuideCommand.NOTES) selection = entry.versionTag
                else return@GuideSurface context.handleRelease(entry, action)
            }
        }
        true
    }
}
