package com.ai.phoneagent.automation

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.fragment.compose.AndroidFragment
import com.ai.phoneagent.R
import com.ai.phoneagent.data.preferences.AppPreferencesRepository
import com.ai.phoneagent.data.preferences.VirtualDisplayConfigRepository.AutomationSettings
import com.ai.phoneagent.viewmodel.AutomationViewModel
import com.ai.phoneagent.ui.flutter.VersionedFlutterFragment
import com.ai.phoneagent.ui.flutter.flutterPalette
import io.flutter.plugin.common.BinaryMessenger
import org.koin.compose.koinInject

/** Keep navigation and Android permission intents in the host. Flutter owns both layouts. */
@Composable
internal fun AutomationPanel(
    vm: AutomationViewModel,
    page: PanelPage,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
) = key(page) {
    val context = LocalContext.current
    val palette = flutterPalette()
    val console = page == PanelPage.CONSOLE
    val task = if (console) vm.taskSnapshot.collectAsState().value else null
    val settings = if (console) null else vm.runtime.options.collectAsState().value
    val local = if (console) null else koinInject<AppPreferencesRepository>()
        .apiUseLocalModelFlow.collectAsState(initial = null).value
    val running by vm.runtime.taskActive.collectAsState()
    val permission = vm.shizukuActionLabel.takeIf { console }
    val frame = PanelFrame(
        0, page, palette, vm.statusSummary, vm.statusBadge,
        editable = settings != null && !running,
        level = settings?.level, reasoning = settings?.reasoningEffort,
        countdown = settings?.countdown, local = local,
        accessibility = vm.accessibilityStatusText.takeIf { console },
        shizuku = vm.shizukuStatusText.takeIf { console },
        permissionAction = permission?.let { stringResource(it) },
        runId = task?.runId, log = task?.log,
    )
    LaunchedEffect(vm, page) { vm.onRefreshStatus() }
    var hosted by remember { mutableStateOf<PanelFlutterFragment?>(null) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (hosted?.rendered == null) Text(stringResource(R.string.automation_engine_loading))
        AndroidFragment<PanelFlutterFragment>(modifier = Modifier.fillMaxSize()) { hosted = it }
    }
    SideEffect {
        hosted?.bind(frame) { (command, value) ->
            when {
                command == PanelCommand.BACK -> onBack()
                !console && command == PanelCommand.SHOW_CONSOLE -> onOpen("")
                !console -> {
                    val old = settings ?: return@bind false
                    val next = frame.edit(old, command, value) ?: return@bind false
                    return@bind vm.runtime.changeOptions(next, old)
                }
                command == PanelCommand.REFRESH -> vm.onRefreshStatus()
                command == PanelCommand.ACCESSIBILITY ->
                    context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                command == PanelCommand.SHIZUKU && permission != null ->
                    vm.authorizeShizukuAndAccessibility(permission)
                task == null || task.runId != vm.taskSnapshot.value?.runId -> return@bind false
                command == PanelCommand.OPEN_TASK -> onOpen(task.runId)
                command == PanelCommand.COPY_LOG && task.log.isNotBlank() -> vm.copyLog()
                else -> return@bind false
            }
            true
        }
    }
}

/** Accept only a single preference change from the exact frame the user saw. */
internal fun PanelFrame.edit(old: AutomationSettings, command: PanelCommand, value: String): AutomationSettings? {
    if (page != PanelPage.PREFERENCES || !editable ||
        level != old.level || reasoning != old.reasoningEffort || countdown != old.countdown
    ) return null
    return when (command) {
        PanelCommand.LEVEL -> old.copy(level = value).takeUnless { value == AutomationLevel.FULL.name }
        PanelCommand.CONFIRM_FULL -> old.copy(level = AutomationLevel.FULL.name).takeIf { value.isEmpty() }
        PanelCommand.REASONING -> old.copy(reasoningEffort = value).takeIf { local == false }
        PanelCommand.COUNTDOWN -> value.toBooleanStrictOrNull()?.let { old.copy(countdown = it) }
        else -> null
    }
}

internal class PanelFlutterFragment : VersionedFlutterFragment<PanelFrame, Pair<PanelCommand, String>>(
    "automationPanelMain", { frame, revision -> frame.copy(revision = revision) },
), PanelHost {
    private var listener: PanelListener? = null

    override fun connect(messenger: BinaryMessenger, enabled: Boolean) {
        PanelHost.setUp(messenger, if (enabled) this else null)
        listener = if (enabled) PanelListener(messenger) else null
    }

    override fun publish(frame: PanelFrame) {
        listener?.changed(frame) {}
    }

    override fun submit(revision: Long, command: PanelCommand, value: String, callback: (Result<Boolean>) -> Unit) =
        dispatch(revision, command to value, callback, allowStale = command == PanelCommand.BACK)
}
