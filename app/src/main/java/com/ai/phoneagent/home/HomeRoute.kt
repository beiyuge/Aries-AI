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
import com.ai.phoneagent.ui.settings.SettingsRoute
import com.ai.phoneagent.viewmodel.SettingsViewModel
import kotlinx.coroutines.CompletableDeferred
import org.koin.androidx.compose.koinViewModel

@Composable
internal fun HomeRoute(
    nav: NavHostController, router: HomeRouter, voice: HomeVoice, alarm: AlarmPrompt?, style: MessageStyle,
) {
    var settingsAtRoot by remember { mutableStateOf(true) }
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
    val reading = visible && !router.pickerVisible && alarm == null
    LaunchedEffect(alarm) {
        if (alarm != null) {
            router.pickerVisible = false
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
            HomeScreen(
                gesturesEnabled = !voice.active && !router.pickerVisible && alarm == null,
                composerModal = alarm != null,
                selectedPage = router.page,
                onPageSelected = {
                    router.page = it
                    if (it != 1) {
                        router.pickerVisible = false
                        chat.homeVisible(false)
                        voice.keyboard()
                    }
                },
                historyContent = { HistoryTab(router, book, resumed && router.page == 0) },
                conversationContent = {
                    val transcript = rememberTranscript(router, reading, style)
                    Conversation(router, voice, book, visible, alarm, transcript)
                },
                settingsAtRoot = settingsAtRoot,
                settingsContent = { active ->
                    val settings: SettingsViewModel = koinViewModel()
                    val root = settings.currentPage == SettingsViewModel.SettingsPage.Home
                    SideEffect { settingsAtRoot = root }
                    LaunchedEffect(router.showModels) {
                        if (router.showModels) {
                            settings.openModelApiPage()
                            router.showModels = false
                        }
                    }
                    SettingsRoute(navController = nav, viewModel = settings, isActive = active,
                        embedded = true)
                },
            )
        }
        if (failed) StorageError(R.string.home_storage_write_error, chat::retrySave)
    }
    BackHandler(visible && router.pickerVisible) { router.pickerVisible = false }
}

@Composable
private fun StorageError(message: Int, retry: () -> Unit) {
    Snackbar(action = { TextButton(onClick = retry) { Text(stringResource(R.string.retry)) } }) {
        Text(stringResource(message))
    }
}

@Composable
private fun HistoryTab(router: HomeRouter, book: ConversationBook, visible: Boolean) {
    val rows = remember(book.rows) {
        book.rows.filter { it.messages.isNotEmpty() }.sortedByDescending { it.updatedAt }.map { row ->
            val last = row.messages.last()
            fun summary(text: String) = text.substringBefore("<attachment ").trim().preview(96)
            HistoryPreview(row.id, summary(row.title), summary(last.content), row.updatedAt)
        }
    }
    val frame = HomeFrame(0, flutterPalette(), book.activeId, visible, history = rows)
    HomeSurface(frame) { command, id, _ ->
        if (router.page != 0 || book !== router.chat.book) return@HomeSurface false
        when (command) {
            HomeCommand.SELECT, HomeCommand.DELETE -> {
                if (rows.none { it.id == id }) return@HomeSurface false
                if (command == HomeCommand.SELECT) {
                    router.chat.select(id)
                    router.page = 1
                } else router.chat.delete(id)
            }
            HomeCommand.NEW_CHAT -> { router.chat.newChat(); router.page = 1 }
            else -> return@HomeSurface false
        }
        true
    }
}

@Composable
private fun Conversation(
    router: HomeRouter, voice: HomeVoice, book: ConversationBook, visible: Boolean, alarm: AlarmPrompt?,
    transcript: HomeTranscript?,
) {
    val chat = router.chat
    val files by chat.attachments.attachments.collectAsState()
    val profile by chat.profile.collectAsState()
    val options by router.automation.runtime.options.collectAsState()
    val running by router.automation.runtime.taskActive.collectAsState()
    // Native replacements increment version. Echoing each keystroke back to the IME
    // would reset selection and interrupt composition, especially on Chinese keyboards.
    val draft = remember(chat.draftVersion) { chat.draft }
    val input = ComposerFrame(
        empty = book.active.messages.isEmpty(), draft = draft, version = chat.draftVersion,
        model = profile?.displayModel(files.any { it.imageMime != null }).orEmpty(),
        agent = chat.agent, files = remember(files) { files.map { it.displayFile() } },
        picking = router.pickerVisible, importing = chat.importing, generating = chat.generating,
        voice = voice.phase, amplitude = voice.amplitude, local = profile?.local == true,
        editable = profile != null && options != null && !running && !chat.generating && !chat.importing && !voice.active,
        reasoning = options?.reasoningEffort,
    )
    val frame = HomeFrame(0, flutterPalette(), book.activeId, visible,
        composer = input, transcript = transcript?.state)
    ConversationSurface(alarm, frame, transcript?.window, current = {
        router.page == 1 && chat.book?.activeId == frame.activeId && alarm === router.automation.prompt
    }) { command, token, value ->
        when (command) {
            HomeCommand.EDIT_MESSAGE, HomeCommand.RETRY_MESSAGE, HomeCommand.TASK_ACTION,
            HomeCommand.TASK_DETAILS, HomeCommand.OPEN_LINK -> transcript?.act?.invoke(command, token, value) == true
            else -> router.composeAction(voice, input, options, command, token, value)
        }
    }
}

private suspend fun HomeRouter.composeAction(
    voice: HomeVoice, frame: ComposerFrame, options: AutomationSettings?,
    command: HomeCommand, token: Long, value: String,
): Boolean {
    if (command == HomeCommand.RELEASE || command == HomeCommand.CANCEL) {
        return voice.end(token, command == HomeCommand.CANCEL)
    }
    if (voice.active || frame.version != chat.draftVersion) return false
    if (frame.picking != pickerVisible && command != HomeCommand.INPUT) return false
    if (command == HomeCommand.INSERT_ATTACHMENT || command == HomeCommand.REMOVE_ATTACHMENT) {
        if (voice.phase != VoicePhase.KEYBOARD || frame.files.none { it.token == token }) return false
        return chat.editAttachment(token, command == HomeCommand.REMOVE_ATTACHMENT)
    }
    if (command != HomeCommand.ATTACH) pickerVisible = false
    when (command) {
        HomeCommand.STOP -> if (chat.generating) chat.stop() else return false
        HomeCommand.INPUT -> return voice.phase == VoicePhase.KEYBOARD && chat.editDraft(value, token)
        HomeCommand.NEW_CHAT -> chat.newChat()
        HomeCommand.ATTACH -> {
            if (chat.generating || chat.importing || voice.phase != VoicePhase.KEYBOARD) return false
            chat.disarm()
            pickerVisible = !pickerVisible
        }
        HomeCommand.CAMERA, HomeCommand.GALLERY, HomeCommand.DOCUMENT -> {
            if (!frame.picking || chat.generating || voice.phase != VoicePhase.KEYBOARD) return false
            return picker.open(command)
        }
        HomeCommand.MODEL -> models()
        HomeCommand.REASONING -> {
            if (!frame.editable || frame.local || options == null || chat.profile.value?.local != false) return false
            val saved = automation.runtime.changeOptions(options.copy(reasoningEffort = value), options)
            if (!saved) toast(R.string.automation_options_not_saved)
            return saved
        }
        HomeCommand.AGENT -> { chat.disarm(); chat.agent = value.toBooleanStrictOrNull() ?: return false }
        HomeCommand.MICROPHONE -> { chat.disarm(); voice.microphone() }
        HomeCommand.KEYBOARD -> voice.keyboard()
        HomeCommand.RECORD -> return voice.record(token)
        HomeCommand.SEND -> {
            if (chat.agent != frame.agent || voice.phase != VoicePhase.KEYBOARD ||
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
    HomeSurface(base.copy(alarm = editor), receipt, window) { command, token, value ->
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
private fun HomeSurface(
    frame: HomeFrame,
    closing: CompletableDeferred<Boolean>? = null,
    window: MessageWindow? = null,
    action: suspend (HomeCommand, Long, String) -> Boolean,
) {
    var host by remember { mutableStateOf<HomeFlutterFragment?>(null) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (host?.rendered == null) CircularProgressIndicator()
        AndroidFragment<HomeFlutterFragment>(modifier = Modifier.fillMaxSize()) { host = it }
    }
    SideEffect { host?.project(frame, window, action) }
    // Only Flutter's post-frame acknowledgement proves the editor is gone.
    // A Compose traversal alone can finish while Dart still draws the old frame.
    val painted = host?.rendered
    if (closing != null && !closing.isCompleted && painted != null && painted.alarm == null) {
        LaunchedEffect(closing, painted.revision) {
            closing.complete(painted.activeId == frame.activeId && painted.visible && frame.visible)
        }
    }
}
