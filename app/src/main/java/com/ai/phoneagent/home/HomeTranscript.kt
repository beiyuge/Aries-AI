package com.ai.phoneagent.home

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.unit.Dp
import com.ai.phoneagent.R
import com.ai.phoneagent.automation.ControlEvent
import com.ai.phoneagent.automation.canUseCountdown
import com.ai.phoneagent.core.automation.DeviceCapabilities
import com.ai.phoneagent.core.automation.ExecutionPlan
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.core.automation.alarm.AlarmRequest
import com.ai.phoneagent.core.designsystem.R as DesignR
import com.ai.phoneagent.data.local.StoredMessageRecord
import com.ai.phoneagent.navigation.Routes
import com.ai.phoneagent.ui.home.HomeTranscriptPane
import com.ai.phoneagent.ui.messages.CardAction
import com.ai.phoneagent.ui.messages.CodeBlockPrefs
import com.ai.phoneagent.ui.messages.TranscriptAutomationUi
import com.ai.phoneagent.ui.messages.TranscriptMessageUi
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.delay

@Composable
internal fun HomeTranscript(
    router: HomeRouter, visible: Boolean, code: CodeBlockPrefs, top: Dp, bottom: Dp,
) {
    val context = LocalContext.current
    val chat = router.chat
    val row = chat.book?.active ?: return
    val runtime = router.automation.runtime
    val frame by runtime.task.collectAsState()
    val running by runtime.taskActive.collectAsState()
    val options by runtime.options.collectAsState()
    val expanded by chat.expandThinking.collectAsState(initial = false)
    var stopping by remember(frame?.runId) { mutableStateOf(false) }
    var seconds by remember { mutableStateOf<Int?>(null) }
    val candidate = chat.countdownCandidate
    val eligible = visible && !running && !chat.generating && options?.countdown == true
    LaunchedEffect(candidate, eligible, row.id) {
        seconds = null
        val message = candidate ?: return@LaunchedEffect
        val goal = message.card?.instruction ?: return@LaunchedEffect
        if (!eligible || row.messages.lastOrNull() !== message || !canUseCountdown(goal) ||
            AlarmRequest.parse(goal) != null || ExecutionPlan.resolve(goal, message.automationBackground) {
                DeviceCapabilities.read(context)
            } !is ExecutionPlan.Screen) return@LaunchedEffect
        try {
            for (remaining in 10 downTo 1) {
                seconds = remaining
                delay(1_000)
            }
            if (chat.countdownCandidate === message && runtime.options.value?.countdown == true &&
                router.page == 1 && !router.pickerVisible && !router.automation.busy) {
                router.confirm(row.id, row.messages.lastIndex, message)
            }
        } finally {
            seconds = null
        }
    }

    val capabilities = remember(visible, row.messages, running) {
        if (visible && row.messages.any { it.card != null }) DeviceCapabilities.read(context) else null
    }
    val task = frame?.takeIf { current -> row.messages.any { it.runId == current.runId } }
    val items = remember(row, task, seconds, candidate, stopping, capabilities, running, chat.generating) {
        var prompt: String? = null
        row.messages.mapIndexed { index, msg ->
            if (msg.isUser) prompt = msg.content.ifBlank { msg.attachments.firstOrNull()?.fileName.orEmpty() }
            val current = task?.takeIf { it.runId == msg.runId && it.goal == msg.card?.instruction }
            val card = context.taskCard(msg, current, capabilities, running || chat.generating,
                stopping && current != null, seconds.takeIf { candidate === msg })
            TranscriptMessageUi(
                conversationId = row.id, messageIndex = index,
                id = "${row.id}-$index-${System.identityHashCode(msg)}",
                author = msg.author, body = msg.content, thinking = msg.thinking, isUser = msg.isUser,
                attachments = msg.attachments.map { it.fileName }.toImmutableList(),
                isAutomation = card != null, automation = card, copyText = msg.content,
                retryText = prompt?.takeIf { card == null }, runId = current?.runId,
                thinkingDurationMs = msg.thinkingDurationMs,
            )
        }.toImmutableList()
    }

    fun original(item: TranscriptMessageUi): StoredMessageRecord? {
        val latest = chat.book?.active ?: return null
        val message = row.messages.getOrNull(item.messageIndex) ?: return null
        return message.takeIf {
            item.conversationId == latest.id && latest.messages.getOrNull(item.messageIndex) === message &&
                items[item.messageIndex].id == item.id
        }
    }

    fun act(item: TranscriptMessageUi) {
        val message = original(item) ?: return
        val current = runtime.task.value?.takeIf { it.runId == message.runId && it.goal == message.card?.instruction }
        if (item.openTaskDetails) {
            if (current != null) router.navigate("task/${current.runId}")
            return
        }
        val ui = item.automation?.takeIf { it.actionEnabled } ?: return
        when (ui.action) {
            CardAction.AUTHORIZE -> router.automation.authorizeShizukuAndAccessibility(R.string.automation_enable_via_shizuku)
            CardAction.SETUP -> router.navigate(Routes.Automation.route)
            CardAction.CONFIRM, CardAction.RETRY -> router.confirm(row.id, item.messageIndex, message)
            CardAction.CANCEL -> if (current != null && runtime.submit(current.runId, current.sequence, ControlEvent("cancel"))) {
                stopping = true
                router.toast(R.string.automation_terminate_requested)
            }
            null -> Unit
        }
    }
    HomeTranscriptPane(
        transcriptItems = items,
        streamingTranscriptItem = chat.stream?.display?.takeIf { it.conversationId == row.id },
        transcriptResetKey = row.id,
        thinkingExpandedByDefault = expanded,
        codeBlockPrefs = code,
        onCopyMessage = {
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(it.author, it.copyText))
            router.toast(R.string.home_copied)
        },
        onRetryMessage = { if (original(it) != null) chat.generate(it.messageIndex) },
        onEditMessage = { if (original(it)?.isUser == true && it.body.isNotBlank()) chat.generate(it.messageIndex, it.body) },
        onAutomationAction = ::act,
        scrollToBottomSignal = chat.scrollSignal, topOverlayPadding = top, bottomOverlayPadding = bottom,
        spacingMd = dimensionResource(DesignR.dimen.aries_page_padding),
        spacingXxxs = dimensionResource(DesignR.dimen.m3t_spacing_xxxs),
    )
}

internal fun Context.taskCard(
    msg: StoredMessageRecord, current: TaskSnapshot?, device: DeviceCapabilities?,
    busy: Boolean, stopping: Boolean, seconds: Int?,
): TranscriptAutomationUi? {
    val card = msg.card ?: return null
    val result = card.outcome?.let { name -> TaskStatus.entries.find { it.name == name } } ?: current?.status
    val finished = card.outcome != null || result?.isTerminal == true
    val pending = !card.rejected && msg.runId == null && !finished
    val unavailable = if (pending && device != null)
        ExecutionPlan.resolve(card.instruction, msg.automationBackground) { device } as? ExecutionPlan.Unavailable else null
    val action = when {
        card.rejected -> null
        finished -> CardAction.RETRY
        unavailable?.reason == R.string.automation_engine_service_error && device?.shizukuReady == true -> CardAction.AUTHORIZE
        unavailable != null -> CardAction.SETUP
        pending -> CardAction.CONFIRM
        current != null -> CardAction.CANCEL
        else -> null
    }
    val status = getString(when {
        card.rejected -> R.string.automation_scene_rejected
        finished -> when (result) {
            TaskStatus.SUCCEEDED -> R.string.ui_v2_success
            TaskStatus.MODEL_REPORTED_COMPLETE -> R.string.ui_v2_model_reported_completion
            TaskStatus.SUBMITTED -> R.string.alarm_submitted
            TaskStatus.STOP -> R.string.ui_v2_stopped
            TaskStatus.TIMEOUT -> R.string.automation_engine_timeout
            TaskStatus.CANCELLED -> R.string.ui_v2_cancelled
            TaskStatus.FAILED -> if (card.logs.isEmpty() && current == null) R.string.home_task_start_failed else R.string.ui_v2_failed
            else -> R.string.home_task_interrupted
        }
        unavailable != null -> unavailable.reason
        pending -> R.string.automation_scene_need_confirm
        stopping -> R.string.automation_scene_stop_requested
        result == TaskStatus.PAUSED -> R.string.ui_v2_paused
        current == null -> R.string.automation_scene_confirmed
        current.promptId != 0L -> R.string.automation_engine_action_needed
        else -> R.string.automation_scene_running
    })
    return TranscriptAutomationUi(
        command = card.instruction,
        background = msg.automationBackground,
        status = status, logs = (current?.chatLog() ?: card.logs).toImmutableList(),
        action = action, isDestructive = action == CardAction.CANCEL,
        actionEnabled = if (action == CardAction.CANCEL) !stopping else !busy && action != null,
        actionLabel = when (action) {
            CardAction.RETRY -> getString(R.string.automation_retry)
            CardAction.SETUP -> getString(R.string.automation_setup_go_enable)
            CardAction.AUTHORIZE -> getString(R.string.automation_setup_enable_accessibility)
            CardAction.CANCEL -> getString(if (stopping) R.string.automation_terminating else R.string.automation_terminate)
            CardAction.CONFIRM -> seconds?.let { getString(R.string.automation_confirm_countdown, it) }
                ?: getString(R.string.automation_execute_now)
            null -> null
        },
    )
}
