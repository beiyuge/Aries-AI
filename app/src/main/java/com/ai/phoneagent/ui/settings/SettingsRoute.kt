package com.ai.phoneagent.ui.settings

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.ai.phoneagent.ui.findActivity
import com.ai.phoneagent.automation.HomeFrame
import com.ai.phoneagent.home.HomeSurface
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
import com.ai.phoneagent.automation.SettingsLoading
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

internal sealed interface SettingsAction {
    class Command(val type: SettingsCommand, val value: String) : SettingsAction

    // Deliberately not data classes. A secret must never appear in toString().
    class Service(
        val id: String?, val name: String, val endpoint: String, val model: String,
        val label: String?, val credential: String?,
    ) : SettingsAction
    class EnabledModels(val models: List<String>) : SettingsAction
    class Key(val id: String?, val label: String, val credential: String?) : SettingsAction
}

internal class SettingsProjection(val frame: SettingsFrame, val perform: suspend (SettingsAction) -> Boolean)

@Composable
fun SettingsRoute(
    navController: NavController,
    viewModel: SettingsViewModel = koinViewModel(),
    embedded: Boolean = false,
) {
    val projection = projectSettings(navController, viewModel, embedded)
    val frame = HomeFrame(0, flutterPalette(), 0, true, settings = projection.frame)
    HomeSurface(frame, settings = projection)
}

@Composable
internal fun projectSettings(
    navController: NavController,
    viewModel: SettingsViewModel,
    embedded: Boolean,
): SettingsProjection {
    val activity = LocalContext.current.findActivity() as ComponentActivity
    val runtime = koinInject<AutomationRuntime>()
    var accessibility by remember(activity) { mutableStateOf<Int?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, embedded, viewModel, activity) {
        // addObserver also delivers ON_RESUME when switching back to an already resumed tab.
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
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
    val options = if (page == SettingsPage.Home || page == SettingsPage.Automation) {
        runtime.options.collectAsState().value
    } else null
    val editable = page == SettingsPage.Automation && !runtime.taskActive.collectAsState().value
    // The Android back dispatcher and the Flutter sheet share one lifetime.
    // A different page, task, provider or settings snapshot closes the old picker.
    var choosingEffort by remember(page, editable, options, viewModel.provider, viewModel.loaded) {
        mutableStateOf(false)
    }
    fun back() {
        when {
            choosingEffort -> choosingEffort = false
            viewModel.showingModels -> viewModel.dismissModels()
            viewModel.currentPage != SettingsPage.Home -> viewModel.openHomePage()
            !embedded -> navController.popBackStack()
        }
    }
    BackHandler(enabled = page != SettingsPage.Home) { back() }
    val destination = when (page) {
        SettingsPage.Automation -> SettingsDestination.AUTOMATION
        SettingsPage.Home -> SettingsDestination.HOME
        SettingsPage.ModelApi -> SettingsDestination.MODEL
        SettingsPage.Membership -> SettingsDestination.MEMBERSHIP
        SettingsPage.Appearance -> SettingsDestination.APPEARANCE
    }
    val appearance: AppearanceViewModel = koinViewModel()
    val style = if (page == SettingsPage.Appearance) appearance.state.collectAsState().value else null
    // The summary and the editor must describe the same start policy. The
    // settings overview never accepts edits or subscribes to task progress.
    val controls = if (options != null) {
        SettingsAutomation(options.level, options.reasoningEffort, options.autoStart,
            editable = editable, choosingEffort = choosingEffort,
            webTools = options.webTools, shizukuTools = options.shizukuTools)
    } else null
    val loading = when {
        viewModel.loaded -> null
        viewModel.loadFailed -> SettingsLoading.FAILED
        else -> SettingsLoading.PENDING
    }
    val frame = SettingsFrame(
        revision = 0, page = destination, palette = flutterPalette(), embedded = embedded,
        provider = viewModel.provider, providerName = viewModel.providerName,
        account = viewModel.account.takeIf { viewModel.unlocked }.orEmpty(),
        model = viewModel.model, status = viewModel.status, positive = viewModel.positive,
        checking = viewModel.checking,
        accessibility = accessibility?.takeIf { page == SettingsPage.Home }?.let { stringResource(it) },
        automation = controls,
        connection = if (page == SettingsPage.ModelApi && loading == null) viewModel.connection() else null,
        loading = loading,
        appearance = style?.project(),
    )
    return SettingsProjection(frame) bind@ { action ->
        if (viewModel.currentPage != page || viewModel.provider != frame.provider) {
            return@bind false
        }
        if ((controls?.choosingEffort == true) != choosingEffort) return@bind false
        if (action is SettingsAction.Command && action.type == SettingsCommand.BACK) {
            back()
            return@bind true
        }
        if (loading != null || !viewModel.loaded) {
            if (loading != SettingsLoading.FAILED || !viewModel.loadFailed ||
                action !is SettingsAction.Command || action.type != SettingsCommand.RETRY_LOAD) return@bind false
            viewModel.restoreSettings()
            return@bind true
        }
        if (page == SettingsPage.ModelApi) return@bind viewModel.modelAction(activity, action)
        if (action !is SettingsAction.Command) return@bind false
        if (page == SettingsPage.Automation) {
            if (options == null || controls?.editable != true) return@bind false
            if (action.type == SettingsCommand.REASONING_MENU) {
                if (frame.provider == SettingsProvider.LOCAL || action.value.isNotEmpty() ||
                    runtime.taskActive.value || runtime.options.value != options) return@bind false
                choosingEffort = !choosingEffort
                return@bind true
            }
            if ((action.type == SettingsCommand.REASONING) != choosingEffort) return@bind false
            val next = options.edit(action, frame.provider) ?: return@bind false
            val applied = runtime.changeOptions(next, expected = options)
            if (applied) choosingEffort = false
            return@bind applied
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
            SettingsCommand.OPEN_ABOUT -> navController.navigate(Routes.About.route)
            else -> return@bind false
        }
        true
    }
}

/** Automatic approvals require a dedicated confirmation from the current settings frame. */
internal fun AutomationSettings.edit(action: SettingsAction.Command, provider: SettingsProvider): AutomationSettings? =
    when (action.type) {
        SettingsCommand.LEVEL -> copy(level = action.value).takeUnless {
            it.level == AutomationLevel.FULL.name || it.level == AutomationLevel.SMART.name
        }
        SettingsCommand.CONFIRM_SMART -> copy(level = AutomationLevel.SMART.name).takeIf { action.value.isEmpty() }
        SettingsCommand.CONFIRM_FULL -> copy(level = AutomationLevel.FULL.name).takeIf { action.value.isEmpty() }
        SettingsCommand.REASONING -> copy(reasoningEffort = action.value).takeUnless { provider == SettingsProvider.LOCAL }
        SettingsCommand.WEB_TOOLS -> action.value.toBooleanStrictOrNull()?.let { copy(webTools = it) }
            ?.takeUnless { provider == SettingsProvider.LOCAL }
        SettingsCommand.SHIZUKU_TOOLS -> action.value.toBooleanStrictOrNull()?.let { copy(shizukuTools = it) }
            ?.takeIf { level == AutomationLevel.FULL.name && provider != SettingsProvider.LOCAL }
        SettingsCommand.AUTO_START -> action.value.toBooleanStrictOrNull()?.let { copy(autoStart = it) }
        else -> null
    }

private suspend fun SettingsViewModel.modelAction(activity: Activity, action: SettingsAction): Boolean {
    if (action is SettingsAction.EnabledModels) return enableModels(action.models)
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
            SettingsCommand.VERIFY_CONNECTION -> verify(action.value)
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
        SettingsCommand.VERIFY_CONNECTION -> verify(action.value)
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
