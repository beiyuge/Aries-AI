package com.ai.phoneagent.ui.onboarding

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.text.HtmlCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavController
import com.ai.phoneagent.ui.findActivity
import com.ai.phoneagent.PermissionSetupSupport
import com.ai.phoneagent.R
import com.ai.phoneagent.automation.GuideCommand
import com.ai.phoneagent.automation.GuideFrame
import com.ai.phoneagent.automation.GuidePage
import com.ai.phoneagent.automation.GuidePermissions
import com.ai.phoneagent.data.preferences.AppPreferencesRepository
import com.ai.phoneagent.navigation.Routes
import com.ai.phoneagent.ui.flutter.flutterPalette
import java.io.IOException
import org.koin.compose.koinInject

enum class OnboardingFlowMode(val start: GuidePage) {
    ONBOARDING(GuidePage.WELCOME),
    VIEW_ONLY(GuidePage.AGREEMENT),
    PERMISSION_ONLY(GuidePage.PERMISSIONS),
}

fun parseOnboardingFlowMode(raw: String?): OnboardingFlowMode = when (raw) {
    Routes.Onboarding.FLOW_VIEW_ONLY -> OnboardingFlowMode.VIEW_ONLY
    Routes.Onboarding.FLOW_PERMISSION_ONLY -> OnboardingFlowMode.PERMISSION_ONLY
    else -> OnboardingFlowMode.ONBOARDING
}

@Composable
fun OnboardingRoute(
    navController: NavController,
    flow: String?,
    appPreferencesRepository: AppPreferencesRepository = koinInject(),
) {
    val exit: () -> Unit = { navController.popBackStack() }
    OnboardingScreen(parseOnboardingFlowMode(flow), appPreferencesRepository, exit, exit)
}

/** Android retains the consent boundary. No other entry can accept the policy
 * and viewing the complete text cannot be mistaken for accepting it. */
@Composable
fun OnboardingScreen(
    flowMode: OnboardingFlowMode,
    appPreferencesRepository: AppPreferencesRepository,
    onBack: () -> Unit,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val firstRun = flowMode == OnboardingFlowMode.ONBOARDING
    var page by rememberSaveable(flowMode) { mutableStateOf(flowMode.start) }
    var busy by remember { mutableStateOf(false) }
    var grants by remember { mutableStateOf<GuidePermissions?>(null) }
    fun refresh() { grants = PermissionSetupSupport.read(context) }
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        refresh()
        if (!granted && activity != null) {
            PermissionSetupSupport.handleMicPermissionResult(activity, intArrayOf(PackageManager.PERMISSION_DENIED))
        }
    }
    val current = page
    if (current == GuidePage.PERMISSIONS) {
        DisposableEffect(lifecycle, context) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) refresh()
            }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer) }
        }
    }

    fun back() {
        if (busy) return
        when {
            page == GuidePage.TERMS -> page = GuidePage.AGREEMENT
            !firstRun -> onBack()
            page == GuidePage.PERMISSIONS -> page = GuidePage.AGREEMENT
            page == GuidePage.AGREEMENT -> page = GuidePage.WELCOME
        }
    }
    BackHandler(onBack = ::back)
    val terms = if (current == GuidePage.TERMS) {
        val html = stringResource(R.string.user_agreement_content)
        remember(html) { HtmlCompat.fromHtml(html, HtmlCompat.FROM_HTML_MODE_COMPACT).toString().trim() }
    } else null
    val permissions = if (current == GuidePage.PERMISSIONS) grants ?: remember(context) { PermissionSetupSupport.read(context) } else null
    val frame = GuideFrame(0, current, flutterPalette(), firstRun = firstRun, terms = terms, permissions = permissions)
    GuideSurface(frame, onDisplayed = { shown ->
        if (shown == GuidePage.PERMISSIONS) {
            try {
                appPreferencesRepository.setPermGuideShown(true)
            } catch (_: IOException) {
                // If storage is unavailable, show the guide again on next launch.
            }
        }
    }) { action ->
        if (busy || current != page) return@GuideSurface false
        val command = action.command
        when {
            command == GuideCommand.BACK && current != GuidePage.WELCOME -> back()
            current == GuidePage.WELCOME && command == GuideCommand.NEXT -> page = GuidePage.AGREEMENT
            current == GuidePage.AGREEMENT && command == GuideCommand.TERMS -> page = GuidePage.TERMS
            current == GuidePage.AGREEMENT && !firstRun && command == GuideCommand.FINISH -> onDone()
            current == GuidePage.AGREEMENT && firstRun &&
                command == GuideCommand.ACCEPT && action.flag == true -> {
                busy = true
                try {
                    appPreferencesRepository.setUserAgreementAccepted(true)
                    refresh()
                    page = GuidePage.PERMISSIONS
                } catch (_: IOException) {
                    return@GuideSurface false
                } finally {
                    busy = false
                }
            }
            permissions == null -> return@GuideSurface false
            command == GuideCommand.FINISH -> onDone()
            permissions != PermissionSetupSupport.read(context) -> {
                refresh()
                return@GuideSurface false
            }
            command == GuideCommand.MICROPHONE && !permissions.microphone ->
                microphone.launch(Manifest.permission.RECORD_AUDIO)
            activity == null -> return@GuideSurface false
            command == GuideCommand.SHIZUKU && permissions.shizuku == false ->
                return@GuideSurface PermissionSetupSupport.requestShizuku(activity)
            command == GuideCommand.ACCESSIBILITY && !permissions.accessibility ->
                PermissionSetupSupport.openAccessibilitySettings(activity)
            command == GuideCommand.OVERLAY && !permissions.overlay ->
                PermissionSetupSupport.openOverlaySettings(activity)
            command == GuideCommand.CONFIGURE &&
                !(permissions.accessibility && permissions.overlay && permissions.microphone) -> {
                busy = true
                try {
                    return@GuideSurface PermissionSetupSupport.guideAll(
                        activity,
                        isCurrent = { page == current && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) },
                        requestMicPermission = { microphone.launch(Manifest.permission.RECORD_AUDIO) },
                        onRefresh = { grants = it },
                        onReady = onDone,
                    )
                } finally {
                    busy = false
                }
            }
            else -> return@GuideSurface false
        }
        true
    }
}
