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
import androidx.lifecycle.lifecycleScope
import com.ai.phoneagent.R
import com.ai.phoneagent.data.preferences.AppPreferencesRepository
import com.ai.phoneagent.data.preferences.VirtualDisplayConfigRepository.AutomationSettings
import com.ai.phoneagent.viewmodel.AutomationViewModel
import com.ai.phoneagent.ui.flutter.AriesFlutterFragment
import com.ai.phoneagent.ui.flutter.flutterPalette
import io.flutter.embedding.engine.FlutterEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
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
        hosted?.bind(frame) { command, value ->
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

class PanelFlutterFragment : AriesFlutterFragment(), PanelHost {
    private var listener: PanelListener? = null
    private var pending: ((Result<PanelFrame>) -> Unit)? = null
    private var subscribed = false
    private var sending = false
    private var frame: PanelFrame? = null
    private var action: (suspend (PanelCommand, String) -> Boolean)? = null
    internal var rendered by mutableStateOf<PanelFrame?>(null)
        private set

    override fun getDartEntrypointFunctionName() = "automationPanelMain"

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        val messenger = flutterEngine.dartExecutor.binaryMessenger
        PanelHost.setUp(messenger, this)
        listener = PanelListener(messenger)
    }

    override fun cleanUpFlutterEngine(flutterEngine: FlutterEngine) {
        PanelHost.setUp(flutterEngine.dartExecutor.binaryMessenger, null)
        pending = null
        listener = null
        frame = null
        rendered = null
        action = null
        subscribed = false
        super.cleanUpFlutterEngine(flutterEngine)
    }

    internal fun bind(state: PanelFrame, handler: suspend (PanelCommand, String) -> Boolean) {
        action = handler
        if (frame?.copy(revision = 0) == state) return
        val next = state.copy(revision = (frame?.revision ?: 0) + 1)
        frame = next
        val attach = pending
        pending = null
        if (attach != null) attach(Result.success(next))
        else if (subscribed) listener?.changed(next) {}
    }

    override fun attach(callback: (Result<PanelFrame>) -> Unit) {
        subscribed = true
        val current = frame
        if (current == null) pending = callback else callback(Result.success(current))
    }

    override fun displayed(revision: Long) {
        frame?.takeIf { subscribed && it.revision == revision }?.let { rendered = it }
    }

    override fun submit(revision: Long, command: PanelCommand, value: String, callback: (Result<Boolean>) -> Unit) {
        val perform = action
        if (perform == null || sending || !isResumed ||
            (command != PanelCommand.BACK && (frame?.revision != revision || rendered?.revision != revision))
        ) return callback(Result.success(false))
        sending = true
        lifecycleScope.launch {
            val result = try {
                perform(command, value)
            } catch (e: CancellationException) {
                throw e
            } catch (_: RuntimeException) {
                false
            } finally {
                sending = false
            }
            if (listener != null) callback(Result.success(result))
        }
    }
}
