package com.ai.phoneagent.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavController
import com.ai.phoneagent.automation.FeedbackPart
import com.ai.phoneagent.automation.FeedbackPreview
import com.ai.phoneagent.automation.GuideAbout
import com.ai.phoneagent.automation.GuideCommand
import com.ai.phoneagent.automation.GuideFrame
import com.ai.phoneagent.automation.GuidePage
import com.ai.phoneagent.R
import com.ai.phoneagent.helper.FeedbackLogExporter
import com.ai.phoneagent.navigation.Routes
import com.ai.phoneagent.ui.flutter.flutterPalette
import com.ai.phoneagent.ui.onboarding.GuideSurface
import com.ai.phoneagent.ui.updates.handleRelease
import com.ai.phoneagent.ui.updates.openPublishedUrl
import com.ai.phoneagent.ui.updates.project
import com.ai.phoneagent.viewmodel.AboutViewModel
import kotlinx.coroutines.CancellationException
import org.koin.androidx.compose.koinViewModel

@Composable
fun AboutRoute(
    navController: NavController,
    viewModel: AboutViewModel = koinViewModel(),
    onBack: () -> Unit = { navController.popBackStack() },
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state = viewModel.uiState.collectAsState().value
    var feedback by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var part by remember(feedback) { mutableStateOf<FeedbackPart?>(null) }
    var snapshot by remember(feedback) { mutableStateOf<FeedbackLogExporter.Snapshot?>(null) }
    var failed by remember(feedback, part) { mutableStateOf(false) }
    val selected = part
    LaunchedEffect(feedback, selected, failed) {
        if (!feedback || selected == null || failed || snapshot != null) return@LaunchedEffect
        try {
            snapshot = FeedbackLogExporter.capture(context.applicationContext)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    fun closeFeedback() {
        if (selected != null) part = null else feedback = false
    }
    val palette = flutterPalette()
    val repository = stringResource(R.string.about_source_code_url)
    val website = stringResource(R.string.about_website_url)
    val frame = remember(state, feedback, palette, selected, snapshot, failed) {
        if (feedback && selected != null) GuideFrame(0, GuidePage.FEEDBACK_DETAIL, palette,
            feedback = FeedbackPreview(selected, failed, snapshot?.preview(selected)))
        else if (feedback) GuideFrame(0, GuidePage.FEEDBACK, palette)
        else GuideFrame(0, GuidePage.ABOUT, palette, about = GuideAbout(
            state.version, state.promptVersion, state.checking, state.current, state.error,
            state.available?.project(withNotes = true),
        ))
    }
    BackHandler(enabled = feedback) { if (!exporting) closeFeedback() }
    GuideSurface(frame) { action ->
        if (exporting || feedback != (frame.page != GuidePage.ABOUT) || selected != part) return@GuideSurface false
        if (feedback) {
            when {
                action.command == GuideCommand.BACK -> closeFeedback()
                selected != null -> {
                    if (action.command != GuideCommand.RETRY || !failed) return@GuideSurface false
                    failed = false
                }
                action.command == GuideCommand.PREVIEW_FEEDBACK -> part = action.part ?: return@GuideSurface false
                action.command == GuideCommand.EXPORT_FEEDBACK && action.flag == true -> {
                    exporting = true
                    try {
                        if (context.shareFeedback(lifecycle, snapshot)) feedback = false
                    } finally {
                        exporting = false
                    }
                }
                else -> return@GuideSurface false
            }
            return@GuideSurface true
        }
        when (action.command) {
            GuideCommand.BACK -> onBack()
            GuideCommand.DEVELOPER -> viewModel.handleDeveloperTap()
            GuideCommand.ALIAS -> viewModel.handleAliasTap()
            GuideCommand.HISTORY -> navController.navigate(Routes.UpdateHistory.route)
            GuideCommand.AGREEMENT -> navController.navigate(Routes.UserAgreement.route)
            GuideCommand.LICENSES -> navController.navigate(Routes.Licenses.route)
            GuideCommand.FEEDBACK -> feedback = true
            GuideCommand.REPOSITORY -> context.openPublishedUrl(repository)
            GuideCommand.WEBSITE -> context.openPublishedUrl(website)
            GuideCommand.CONTACT -> context.copyContact()
            GuideCommand.CHECK_UPDATES -> {
                if (state.checking || viewModel.uiState.value.checking) return@GuideSurface false
                viewModel.checkForUpdates()
            }
            GuideCommand.DOWNLOAD, GuideCommand.PUBLICATION -> {
                if (viewModel.uiState.value !== state) return@GuideSurface false
                return@GuideSurface context.handleRelease(state.available, action)
            }
            else -> return@GuideSurface false
        }
        true
    }
}

private fun Context.copyContact() {
    val clipboard = getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("text", getString(R.string.about_contact_subtitle)))
    Toast.makeText(this, R.string.about_contact_copied, Toast.LENGTH_SHORT).show()
}

/** Do not launch the system chooser over a different destination after an export. */
private suspend fun Context.shareFeedback(lifecycle: Lifecycle, snapshot: FeedbackLogExporter.Snapshot?): Boolean {
    val result = FeedbackLogExporter.exportSanitizedBundle(this, snapshot)
    if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return false
    val shared = result.fold(
        onSuccess = { file -> FeedbackLogExporter.shareBundle(
            this, file, getString(R.string.about_feedback_share_chooser), getString(R.string.about_feedback_share_subject),
        ) },
        onFailure = { Result.failure(it) },
    )
    shared.exceptionOrNull()?.let { failure ->
        Toast.makeText(this, getString(R.string.about_feedback_export_failed, failure.javaClass.simpleName), Toast.LENGTH_LONG).show()
    }
    return shared.isSuccess
}
