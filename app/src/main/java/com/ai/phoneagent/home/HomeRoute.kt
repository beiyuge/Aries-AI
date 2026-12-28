package com.ai.phoneagent.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.fragment.compose.AndroidFragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.navigation.NavHostController
import com.ai.phoneagent.R
import com.ai.phoneagent.automation.AlarmFrame
import com.ai.phoneagent.automation.ComposerFrame
import com.ai.phoneagent.automation.HistoryPreview
import com.ai.phoneagent.automation.HomeCommand
import com.ai.phoneagent.automation.HomeFrame
import com.ai.phoneagent.automation.VoicePhase
import com.ai.phoneagent.core.automation.alarm.AlarmPrompt
import com.ai.phoneagent.core.automation.alarm.title
import com.ai.phoneagent.ui.flutter.flutterPalette
import com.ai.phoneagent.data.preferences.VirtualDisplayConfigRepository.AutomationSettings
import com.ai.phoneagent.ui.home.HomeScreen
import com.ai.phoneagent.ui.settings.projectSettings
import com.ai.phoneagent.ui.settings.SettingsProjection
import com.ai.phoneagent.viewmodel.SettingsViewModel
import kotlinx.coroutines.CompletableDeferred
import org.koin.androidx.compose.koinViewModel

@Composable
internal fun HomeRoute(
    nav: NavHostController, router: HomeRouter, voice: HomeVoice, alarm: AlarmPrompt?, style: MessageStyle,
) {
    val chat = router.chat
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var resumed by remember { mutableStateOf(false) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (!resumed) chat.homeVisible(false)
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            chat.homeVisible(false)
            voice.keyboard()
        }
    }
    val book = chat.book
    val failed by chat.saveFailed.collectAsState()
    val visible = resumed && router.page == 1
    val reading = visible && !router.menuVisible && alarm == null
    LaunchedEffect(alarm) {
        if (alarm != null) {
            router.dismissMenu()
            voice.keyboard()
        }
    }
    SideEffect { chat.homeVisible(reading && book != null) }
    if (book == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (chat.readFailed) StorageError(R.string.home_storage_read_error) { chat.load(restore = true) }
            else CircularProgressIndicator()
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f)) {
            val provider = if (router.page == 2 || router.choosingModel) koinViewModel<SettingsViewModel>() else null
            val settings = provider.takeIf { router.page == 2 }
            val atRoot = settings == null || settings.currentPage == SettingsViewModel.SettingsPage.Home
            HomeScreen(
                selectedPage = router.page, settingsAtRoot = atRoot, composerModal = alarm != null,
                onPageSelected = { page ->
                    if (!voice.active && alarm == null) {
                        if (page != 1) {
                            router.dismissMenu()
                            chat.homeVisible(false)
                            voice.keyboard()
                        }
                        router.page = page
                        true
                    } else false
                },
            ) { top ->
                val projection = settings?.let {
                    LaunchedEffect(router.showModels) {
                        if (router.showModels) {
                            it.openModelApiPage()
                            router.showModels = false
                        }
                    }
                    projectSettings(nav, it, embedded = true)
                }
                HomeBody(router, voice, book, resumed, alarm, style, reading, top, projection, provider)
            }
        }
        if (failed) StorageError(R.string.home_storage_write_error, chat::retrySave)
    }
    BackHandler(visible && router.menuVisible) { router.dismissMenu() }
}

@Composable
private fun StorageError(message: Int, retry: () -> Unit) {
    Snackbar(action = { TextButton(onClick = retry) { Text(stringResource(R.string.retry)) } }) {
        Text(stringResource(message))
    }
}

private fun ConversationBook.historyRows() =
    rows.asSequence().filter { it.messages.isNotEmpty() }.sortedByDescending { it.updatedAt }.map { row ->
        fun summary(text: String) = text.substringBefore("<attachment ").trim().preview(96)
        HistoryPreview(row.id, summary(row.title), summary(row.messages.last().content), row.updatedAt)
    }.toList()

@Composable
private fun HomeBody(
    router: HomeRouter, voice: HomeVoice, book: ConversationBook, resumed: Boolean, alarm: AlarmPrompt?,
    style: MessageStyle, reading: Boolean, top: Double, settings: SettingsProjection?, provider: SettingsViewModel?,
) {
    val page = router.page
    val history = if (page == 0) remember(book.rows) { book.historyRows() } else null
    val windows = remember(book.activeId) { MessageWindows() }
    val window = remember(book.active) { windows.next(book.active) }
    val transcript = if (page == 1) rememberTranscript(router, reading, style, window) else null
    val chat = router.chat
    val options = if (page == 1) router.automation.runtime.options.collectAsState().value else null
    val input = if (page == 1) {
        val files by chat.attachments.attachments.collectAsState()
        val profile by chat.profile.collectAsState()
        val running by router.automation.runtime.taskActive.collectAsState()
        // Native replacements increment version. Echoing each keystroke back to the IME
        // would reset selection and interrupt composition, especially on Chinese keyboards.
        val draft = remember(chat.draftVersion) { chat.draft }
        val editable = profile != null && options != null && !running && !chat.generating && !chat.importing && !voice.active
        if (router.choosingEffort && (!editable || profile?.local != false)) {
            SideEffect { if (router.choosingEffort) router.dismissMenu() }
        }
        ComposerFrame(
            empty = book.active.messages.isEmpty(), draft = draft, version = chat.draftVersion,
            model = profile?.displayModel(files.any { it.imageMime != null }).orEmpty(),
            files = remember(files) { files.map { it.displayFile() } },
            picking = router.pickerVisible, importing = chat.importing, generating = chat.generating,
            voice = voice.phase, amplitude = 0.0, local = profile?.local == true,
            editable = editable,
            reasoning = options?.reasoningEffort, choosingEffort = router.choosingEffort,
            modelMenu = if (router.choosingModel) provider?.composerModels() else null,
        )
    } else null
    val frame = HomeFrame(0, flutterPalette(), book.activeId, resumed, history = history,
        composer = input, transcript = transcript?.state, settings = settings?.frame, topInset = top)
    ConversationSurface(alarm, frame, transcript?.window, settings,
        live = if (page == 1) chat.stream?.display else null, voice = voice.takeIf { it.active }, current = {
        page == router.page && chat.book?.activeId == frame.activeId && (page != 1 || alarm === router.automation.prompt)
    }) { command, token, value ->
        if (history != null && book === chat.book) {
            return@ConversationSurface when {
                command == HomeCommand.NEW_CHAT -> { chat.newChat(); router.page = 1; true }
                history.none { it.id == token } -> false
                command == HomeCommand.SELECT -> { chat.select(token); router.page = 1; true }
                command == HomeCommand.DELETE -> { chat.delete(token); true }
                else -> false
            }
        }
        if (input == null) return@ConversationSurface false
        when (command) {
            HomeCommand.EDIT_MESSAGE, HomeCommand.RETRY_MESSAGE, HomeCommand.TASK_ACTION,
            HomeCommand.TASK_DETAILS, HomeCommand.OPEN_LINK -> transcript?.act?.invoke(command, token, value) == true
            else -> router.composeAction(voice, input, options, command, token, value, provider)
        }
    }
}

private suspend fun HomeRouter.composeAction(
    voice: HomeVoice, frame: ComposerFrame, options: AutomationSettings?,
    command: HomeCommand, token: Long, value: String, provider: SettingsViewModel?,
): Boolean {
    if (command == HomeCommand.RELEASE || command == HomeCommand.CANCEL) {
        return voice.end(token, command == HomeCommand.CANCEL)
    }
    if (voice.active || frame.version != chat.draftVersion) return false
    if (command != HomeCommand.INPUT && (frame.picking != pickerVisible ||
        (frame.modelMenu != null) != choosingModel || (frame.choosingEffort == true) != choosingEffort)) return false
    if (choosingEffort && command !in setOf(HomeCommand.INPUT, HomeCommand.REASONING, HomeCommand.REASONING_MENU)) return false
    if (choosingModel && command != HomeCommand.INPUT) {
        val menu = frame.modelMenu ?: return false
        when (command) {
            HomeCommand.MODEL -> dismissMenu()
            HomeCommand.MANAGE_MODELS -> models()
            HomeCommand.CHOOSE_MODEL -> {
                if (!frame.editable || chat.generating || chat.importing || automation.busy ||
                    menu.revision != chat.profile.value?.revision || provider == null ||
                    !provider.activateModel(menu.revision, token, value)) return false
                dismissMenu()
            }
            else -> return false
        }
        return true
    }
    if (command == HomeCommand.INSERT_ATTACHMENT || command == HomeCommand.REMOVE_ATTACHMENT) {
        if (voice.phase != VoicePhase.KEYBOARD || frame.files.none { it.token == token }) return false
        return chat.editAttachment(token, command == HomeCommand.REMOVE_ATTACHMENT)
    }
    if (command != HomeCommand.ATTACH && pickerVisible) dismissMenu()
    when (command) {
        HomeCommand.STOP -> if (chat.generating) chat.stop() else return false
        HomeCommand.INPUT -> return voice.phase == VoicePhase.KEYBOARD && chat.editDraft(value, token)
        HomeCommand.NEW_CHAT -> chat.newChat()
        HomeCommand.ATTACH -> {
            if (chat.generating || chat.importing || voice.phase != VoicePhase.KEYBOARD) return false
            chat.disarm()
            menu = if (pickerVisible) null else HomeRouter.Menu.ATTACHMENTS
        }
        HomeCommand.CAMERA, HomeCommand.GALLERY, HomeCommand.DOCUMENT -> {
            if (!frame.picking || chat.generating || voice.phase != VoicePhase.KEYBOARD) return false
            return picker.open(command)
        }
        HomeCommand.MODEL -> {
            if (!frame.editable || chat.generating || chat.importing || automation.busy) return false
            chat.disarm()
            menu = HomeRouter.Menu.MODELS
        }
        HomeCommand.REASONING_MENU -> {
            if (choosingEffort) dismissMenu()
            else {
                if (!frame.editable || frame.local || options == null || chat.profile.value?.local != false ||
                    chat.generating || chat.importing || automation.busy) return false
                chat.disarm()
                menu = HomeRouter.Menu.EFFORT
            }
        }
        HomeCommand.REASONING -> {
            if (!choosingEffort || !frame.editable || frame.local || options == null || chat.profile.value?.local != false ||
                chat.generating || chat.importing || automation.busy) return false
            val saved = automation.runtime.changeOptions(options.copy(reasoningEffort = value), options)
            if (!saved) toast(R.string.automation_options_not_saved)
            else if (choosingEffort) dismissMenu()
            return saved
        }
        HomeCommand.MICROPHONE -> { chat.disarm(); voice.microphone() }
        HomeCommand.KEYBOARD -> voice.keyboard()
        HomeCommand.RECORD -> return voice.record(token)
        HomeCommand.SEND -> {
            if (voice.phase != VoicePhase.KEYBOARD ||
                chat.generating || !chat.editDraft(value, token)) return false
            return submit()
        }
        else -> return false
    }
    return true
}

/** A standalone prompt (external launch or another tab) uses the same Dart
 * editor and the same post-frame dismissal receipt as the open conversation. */
@Composable
internal fun ConversationSurface(
    alarm: AlarmPrompt?,
    frame: HomeFrame? = null,
    window: MessageWindow? = null,
    settings: SettingsProjection? = null,
    live: LiveTurn? = null,
    voice: HomeVoice? = null,
    current: () -> Boolean = { true },
    action: suspend (HomeCommand, Long, String) -> Boolean = { _, _, _ -> false },
) {
    var closing by remember(frame?.activeId) { mutableStateOf<CompletableDeferred<Boolean>?>(null) }
    val receipt = closing
    DisposableEffect(frame?.activeId) { onDispose { closing?.complete(false) } }
    if (frame == null && alarm == null && receipt == null) return
    if (receipt != null) LaunchedEffect(receipt) {
        kotlinx.coroutines.withTimeoutOrNull(20_000) { receipt.await() }
        if (closing === receipt) closing = null
    }
    val review = alarm?.review
    val editor = if (alarm != null && review != null) AlarmFrame(
        alarm.id, stringResource(alarm.request.title), review.input,
        review.description(LocalContext.current), review.invalid, review.valid,
    ) else null
    val base = frame ?: HomeFrame(0, flutterPalette(), 0L, true)
    HomeSurface(base.copy(alarm = editor), receipt, window, settings, live, voice) { command, token, value ->
        if (!current()) return@HomeSurface false
        if (alarm == null || review == null) return@HomeSurface action(command, token, value)
        if (token != alarm.id) return@HomeSurface false
        when (command) {
            HomeCommand.ALARM_TIME -> alarm.edit(value)
            HomeCommand.CONFIRM_ALARM -> {
                val dismissed = CompletableDeferred<Boolean>()
                alarm.confirm(review, value, dismissed = dismissed).also { if (it) closing = dismissed }
            }
            HomeCommand.DISMISS_ALARM -> alarm.dismiss()
            else -> false
        }
    }
}

@Composable
internal fun HomeSurface(
    frame: HomeFrame,
    closing: CompletableDeferred<Boolean>? = null,
    window: MessageWindow? = null,
    settings: SettingsProjection? = null,
    live: LiveTurn? = null,
    voice: HomeVoice? = null,
    action: suspend (HomeCommand, Long, String) -> Boolean = { _, _, _ -> false },
) {
    var host by remember { mutableStateOf<HomeFlutterFragment?>(null) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (host?.ready != true) CircularProgressIndicator()
        AndroidFragment<HomeFlutterFragment>(modifier = Modifier.fillMaxSize()) { host = it }
    }
    SideEffect { host?.project(frame, window, settings, action) }
    host?.let { Signals(it, live, voice) }
    // Only Flutter's post-frame acknowledgement proves the editor is gone.
    // A Compose traversal alone can finish while Dart still draws the old frame.
    val painted = if (closing == null) null else host?.rendered
    if (closing != null && !closing.isCompleted && painted != null && painted.alarm == null) {
        LaunchedEffect(closing, painted.revision) {
            closing.complete(painted.activeId == frame.activeId && painted.visible && frame.visible)
        }
    }
}

/** High-frequency data has no commands. Start only once Flutter has mounted the row. */
@Composable
private fun Signals(host: HomeFlutterFragment, live: LiveTurn?, voice: HomeVoice?) {
    val painted = host.rendered ?: return
    if (!painted.visible) return
    if (live != null && painted.transcript?.live?.id == live.id) {
        LaunchedEffect(host, live) { snapshotFlow { live.reply }.collect { host.stream(live) } }
    }
    if (voice != null && painted.composer?.voice == voice.phase) {
        LaunchedEffect(host, voice, voice.phase) { snapshotFlow { voice.amplitude }.collect(host::level) }
    }
}
