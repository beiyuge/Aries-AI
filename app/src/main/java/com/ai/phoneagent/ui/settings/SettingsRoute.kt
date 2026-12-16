package com.ai.phoneagent.ui.settings

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.ai.phoneagent.ui.findActivity
import androidx.fragment.compose.AndroidFragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavController
import com.ai.phoneagent.R
import com.ai.phoneagent.automation.AutomationLevel
import com.ai.phoneagent.automation.AutomationRuntime
import com.ai.phoneagent.automation.SettingsAutomation
import com.ai.phoneagent.core.automation.DeviceCapabilities
import com.ai.phoneagent.data.preferences.VirtualDisplayConfigRepository.AutomationSettings
import com.ai.phoneagent.automation.SettingsAppearance
import com.ai.phoneagent.automation.SettingsCommand
import com.ai.phoneagent.automation.SettingsDestination
import com.ai.phoneagent.automation.SettingsFrame
import com.ai.phoneagent.automation.SettingsProvider
import com.ai.phoneagent.automation.SettingsSwatch
import com.ai.phoneagent.core.designsystem.theme.previewColors
import com.ai.phoneagent.navigation.Routes
import com.ai.phoneagent.ui.flutter.flutterPalette
import com.ai.phoneagent.viewmodel.AppearanceState
import com.ai.phoneagent.viewmodel.AppearanceViewModel
import com.ai.phoneagent.viewmodel.SettingsViewModel
import com.ai.phoneagent.viewmodel.SettingsViewModel.SettingsPage
import com.ai.phoneagent.viewmodel.availablePalettes
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject

@Composable
fun SettingsRoute(
    navController: NavController,
    viewModel: SettingsViewModel = koinViewModel(),
    isActive: Boolean = true,
    embedded: Boolean = false,
) {
    val activity = LocalContext.current.findActivity() as ComponentActivity
    val runtime = koinInject<AutomationRuntime>()
    var accessibility by remember(activity) { mutableStateOf<Int?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, isActive, embedded, viewModel, activity) {
        // addObserver also delivers ON_RESUME when switching back to an already resumed tab.
        val observer = LifecycleEventObserver { _, event ->
            if (isActive && event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshLocalModelState()
                val device = DeviceCapabilities.read(activity)
                accessibility = when {
                    device.accessibilityConnected -> R.string.automation_status_accessibility_connected
                    device.accessibilityEnabled -> R.string.automation_status_accessibility_enabled_waiting
                    else -> R.string.automation_status_accessibility_disabled
                }
                if (!embedded) viewModel.restoreSettings()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    val page = viewModel.currentPage
    fun back() {
        when {
            viewModel.showingModels -> viewModel.dismissModels()
            viewModel.currentPage != SettingsPage.Home -> viewModel.openHomePage()
            !embedded -> navController.popBackStack()
        }
    }
    BackHandler(enabled = isActive && page != SettingsPage.Home) { back() }
    val destination = when (page) {
        SettingsPage.Automation -> SettingsDestination.AUTOMATION
        SettingsPage.About -> {
            AboutRoute(navController, onBack = viewModel::openHomePage)
            return
        }
        SettingsPage.Home -> SettingsDestination.HOME
        SettingsPage.ModelApi -> SettingsDestination.MODEL
        SettingsPage.Membership -> SettingsDestination.MEMBERSHIP
        SettingsPage.Appearance -> SettingsDestination.APPEARANCE
    }
    val appearance: AppearanceViewModel = koinViewModel()
    val style = if (page == SettingsPage.Appearance) appearance.state.collectAsState().value else null
    val options = if (page == SettingsPage.Home || page == SettingsPage.Automation) {
        runtime.options.collectAsState().value
    } else null
    val controls = if (page == SettingsPage.Automation && options != null) {
        SettingsAutomation(options.level, options.reasoningEffort, options.countdown,
            editable = !runtime.taskActive.collectAsState().value)
    } else null
    val frame = SettingsFrame(
        revision = 0, page = destination, palette = flutterPalette(), embedded = embedded,
        provider = viewModel.provider, providerName = viewModel.providerName,
        account = viewModel.account.takeIf { viewModel.unlocked }.orEmpty(),
        model = viewModel.model, status = viewModel.status, positive = viewModel.positive,
        checking = viewModel.checking, countdown = options?.countdown?.takeIf { page == SettingsPage.Home },
        accessibility = accessibility?.takeIf { page == SettingsPage.Home }?.let { stringResource(it) },
        automation = controls,
        connection = if (page == SettingsPage.ModelApi) viewModel.connection() else null,
        appearance = style?.project(),
    )
    var hosted by remember { mutableStateOf<SettingsFlutterFragment?>(null) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (viewModel.loadFailed) {
            TextButton(onClick = viewModel::restoreSettings) { Text(stringResource(R.string.retry)) }
        } else {
            if (hosted?.rendered == null) CircularProgressIndicator()
            AndroidFragment<SettingsFlutterFragment>(modifier = Modifier.fillMaxSize()) { hosted = it }
        }
    }
    if (!viewModel.loaded) return
    SideEffect {
        hosted?.bind(frame) { action ->
            if (!isActive || viewModel.currentPage != page || viewModel.provider != frame.provider) {
                return@bind false
            }
            if (action is SettingsAction.Command && action.type == SettingsCommand.BACK) {
                back()
                return@bind true
            }
            if (page == SettingsPage.ModelApi) return@bind viewModel.modelAction(activity, action)
            if (action !is SettingsAction.Command) return@bind false
            if (page == SettingsPage.Automation) {
                if (options == null || controls?.editable != true) return@bind false
                val next = options.edit(action, frame.provider) ?: return@bind false
                return@bind runtime.changeOptions(next, expected = options)
            }
            if (page == SettingsPage.Appearance) {
                return@bind style != null && appearance.update(action.type, action.value)
            }
            if (page != SettingsPage.Home) return@bind false
            when (action.type) {
                SettingsCommand.OPEN_MODEL -> viewModel.openModelApiPage()
                SettingsCommand.OPEN_APPEARANCE -> viewModel.navigateTo(SettingsPage.Appearance)
                SettingsCommand.OPEN_AUTOMATION -> viewModel.navigateTo(SettingsPage.Automation)
                SettingsCommand.OPEN_PERMISSIONS -> navController.navigate(Routes.PermissionGuide.route)
                SettingsCommand.OPEN_ABOUT -> viewModel.navigateTo(SettingsPage.About)
                else -> return@bind false
            }
            true
        }
    }
}

/** Full automation requires its own confirmed action from the current settings frame. */
internal fun AutomationSettings.edit(action: SettingsAction.Command, provider: SettingsProvider): AutomationSettings? =
    when (action.type) {
        SettingsCommand.LEVEL -> copy(level = action.value).takeUnless { it.level == AutomationLevel.FULL.name }
        SettingsCommand.CONFIRM_FULL -> copy(level = AutomationLevel.FULL.name).takeIf { action.value.isEmpty() }
        SettingsCommand.REASONING -> copy(reasoningEffort = action.value).takeUnless { provider == SettingsProvider.LOCAL }
        SettingsCommand.COUNTDOWN -> action.value.toBooleanStrictOrNull()?.let { copy(countdown = it) }
        else -> null
    }

private suspend fun SettingsViewModel.modelAction(activity: Activity, action: SettingsAction): Boolean {
    if (action is SettingsAction.Service) {
        return !showingModels && saveProvider(action.id, action.name, action.endpoint, action.model, action.label, action.credential)
    }
    if (action is SettingsAction.Key) {
        return !showingModels && saveKey(action.id, action.label, action.credential)
    }
    if (action !is SettingsAction.Command) return false
    if (showingModels) {
        return when (action.type) {
            SettingsCommand.DISMISS_MODELS -> {
                dismissModels()
                true
            }
            SettingsCommand.SELECT_MODEL -> selectModel(action.value)
            SettingsCommand.REFRESH_MODELS -> discover(automatic = false)
            else -> false
        }
    }
    return when (action.type) {
        SettingsCommand.PROVIDER -> changeProvider(action.value)
        SettingsCommand.REMOVE_PROVIDER -> removeProvider(action.value)
        SettingsCommand.SELECT_KEY -> selectKey(action.value)
        SettingsCommand.REMOVE_KEY -> removeKey(action.value)
        SettingsCommand.REFRESH_MODELS -> discover(automatic = false)
        SettingsCommand.MANUAL_MODEL -> manualModel(action.value)
        SettingsCommand.VERIFY_CONNECTION -> verify()
        SettingsCommand.KEY_PORTAL -> {
            if (provider != SettingsProvider.OFFICIAL) return false
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://open.bigmodel.cn/usercenter/proj-mgmt/apikeys")))
            true
        }
        SettingsCommand.DOWNLOAD -> download()
        SettingsCommand.LOGIN -> signIn(activity)
        SettingsCommand.LOGOUT -> signOut()
        SettingsCommand.SHOW_MODELS -> showModels()
        SettingsCommand.OPEN_MEMBERSHIP -> {
            if (!unlocked) return false
            navigateTo(SettingsPage.Membership)
            true
        }
        else -> false
    }
}

@Composable
private fun AppearanceState.project(): SettingsAppearance {
    val dark = theme == "dark" || (theme == "system" && isSystemInDarkTheme())
    val swatches = availablePalettes.map { style ->
        val colors = style.previewColors(dark)?.let { preview ->
            listOf(preview.primary, preview.secondary, preview.tertiary).map {
                it.toArgb().toLong() and 0xffffffffL
            }
        }.orEmpty()
        SettingsSwatch(style.storageKey, colors)
    }
    return SettingsAppearance(
        theme, palette.storageKey, swatches, dark, amoled, fontFamily, fontScale.toDouble(),
        plainMessages, expandThinking, codeWrap, codeNumbers, codeCollapse,
    )
}
