package com.ai.phoneagent.home

import android.content.Intent
import androidx.core.net.toUri
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.ai.phoneagent.R
import com.ai.phoneagent.automation.ControlEvent
import com.ai.phoneagent.automation.AutomationLevel
import com.ai.phoneagent.core.automation.DeviceCapabilities
import com.ai.phoneagent.core.automation.ExecutionPlan
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.data.local.StoredMessageRecord
import com.ai.phoneagent.navigation.Routes
import com.ai.phoneagent.automation.CardAction
import com.ai.phoneagent.automation.HomeCommand
import com.ai.phoneagent.automation.TranscriptCard
import com.ai.phoneagent.automation.TranscriptFrame
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

private const val COUNTDOWN_MS = 10_000L

internal data class MessageStyle(val wrap: Boolean, val numbers: Boolean, val collapse: Boolean)

internal class HomeTranscript(
    val window: MessageWindow,
    val state: TranscriptFrame,
    val act: (HomeCommand, Long, String) -> Boolean,
)

@Composable
internal fun rememberTranscript(
    router: HomeRouter, visible: Boolean, style: MessageStyle, window: MessageWindow,
): HomeTranscript? {
    val context = LocalContext.current
    val chat = router.chat
    val row = chat.book?.active?.takeIf { it.messages.isNotEmpty() } ?: return null
    val plain by chat.plainMessages.collectAsState(initial = false)
    val runtime = router.automation.runtime
    val frame by runtime.task.collectAsState()
    val running by runtime.taskActive.collectAsState()
    val options by runtime.options.collectAsState()
    val expanded by chat.expandThinking.collectAsState(initial = false)
    var stopping by remember(frame?.runId) { mutableStateOf(false) }
    val candidate = chat.autoStartCandidate
    // A progress frame or a countdown tick must not re-parse goals or re-probe
    // Android permissions. Confirm and start both revalidate before dispatch.
    val device = remember(visible, window, running) { lazy { DeviceCapabilities.read(context) } }
    val plans = remember(visible, window, device, options?.level) {
        val level = AutomationLevel.entries.find { it.name == options?.level } ?: AutomationLevel.BALANCED
        if (!visible) emptyMap() else window.cardIndexes.mapNotNull { index ->
            val msg = row.messages[index]
            val card = msg.card ?: return@mapNotNull null
            if (msg.runId != null || card.rejected || card.outcome != null) return@mapNotNull null
            index to ExecutionPlan.resolve(card.instruction, msg.automationBackground,
                inspectApp = card.inspectApp, level = level) { device.value }
        }.toMap()
    }
    val eligible = visible && !running && !chat.generating && options?.autoStart == true
    val start = plans[row.messages.lastIndex]?.start ?: ExecutionPlan.Start.MANUAL
    val reviewing = eligible && start == ExecutionPlan.Start.REVIEW && candidate != null &&
        row.messages.lastOrNull() === candidate
    val countdownEnd = remember(candidate, eligible, row.id, options, start) {
        if (candidate != null && eligible && start == ExecutionPlan.Start.COUNTDOWN)
            System.currentTimeMillis() + COUNTDOWN_MS else null
    }
    LaunchedEffect(candidate, eligible, row.id, options, start) {
        val message = candidate ?: return@LaunchedEffect
        if (!eligible || start == ExecutionPlan.Start.MANUAL || row.messages.lastOrNull() !== message) return@LaunchedEffect
        // Only the display deadline crosses Pigeon. Elapsed time, not the
        // device's adjustable wall clock or a Flutter callback, releases a run.
        if (start == ExecutionPlan.Start.COUNTDOWN) delay(COUNTDOWN_MS)
        try {
            val reviewed = if (start == ExecutionPlan.Start.REVIEW) {
                val source = chat.reviewOrigin(row.id, message) ?: return@LaunchedEffect
                val plan = message.card ?: return@LaunchedEffect
                val mode = message.automationBackground ?: return@LaunchedEffect
                val policy = options ?: return@LaunchedEffect
                if (!router.automation.reviewStart(source, plan.instruction, mode, plan.inspectApp, policy))
                    return@LaunchedEffect
                ensureActive()
                policy
            } else null
            if (chat.autoStartCandidate === message && runtime.options.value == options &&
                router.page == 1 && !router.pickerVisible && !router.automation.busy) {
                router.confirm(row.id, row.messages.lastIndex, message, reviewed)
            }
        } finally {
            // Never retry a review or reinterpret a refused review as a countdown.
            if (start == ExecutionPlan.Start.REVIEW && chat.autoStartCandidate === message) chat.disarm()
        }
    }

    val cards = remember(window, frame, countdownEnd, candidate, reviewing, stopping, plans, device, running, chat.generating) {
        window.cardIndexes.mapNotNull { index ->
            val msg = row.messages[index]
            val current = frame?.takeIf { it.runId == msg.runId && it.goal == msg.card?.instruction }
            val unavailable = plans[index] as? ExecutionPlan.Unavailable
            context.taskCard(index, msg, current, unavailable,
                unavailable?.reason == R.string.automation_engine_service_error && device.value.shizukuReady,
                running || chat.generating,
                stopping && current != null, countdownEnd.takeIf { candidate === msg }, reviewing && candidate === msg)
        }
    }
    val live = chat.stream?.display?.takeIf { it.conversationId == row.id }
    val state = TranscriptFrame(
        version = window.version, length = row.messages.size.toLong(), scroll = chat.scrollSignal,
        plain = plain, expandThinking = expanded, wrapCode = style.wrap, lineNumbers = style.numbers,
        collapseCode = style.collapse, cards = cards,
        live = remember(live) { live?.reply },
    )
    return HomeTranscript(window, state) { command, token, value ->
        if (!visible || chat.book?.active !== row || token !in 0L until row.messages.size.toLong()) {
            return@HomeTranscript false
        }
        val index = token.toInt()
        val msg = row.messages[index]
        when (command) {
            HomeCommand.OPEN_LINK -> {
                val uri = value.toUri()
                if (uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank() || uri.userInfo != null) {
                    return@HomeTranscript false
                }
                context.startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
                return@HomeTranscript true
            }
            HomeCommand.EDIT_MESSAGE -> return@HomeTranscript msg.isUser && value.isNotBlank() &&
                chat.generate(index, value)
            HomeCommand.RETRY_MESSAGE -> return@HomeTranscript msg.card == null && chat.generate(index)
            HomeCommand.TASK_ACTION, HomeCommand.TASK_DETAILS -> Unit
            else -> return@HomeTranscript false
        }
        val card = cards.firstOrNull { it.index == token } ?: return@HomeTranscript false
        val current = runtime.task.value?.takeIf { it.runId == msg.runId && it.goal == msg.card?.instruction }
        if (command == HomeCommand.TASK_DETAILS) {
            if (!card.details || current == null) return@HomeTranscript false
            router.showTask(current.runId)
            return@HomeTranscript true
        }
        if (!card.enabled) return@HomeTranscript false
        when (card.action) {
            CardAction.AUTHORIZE -> router.automation.enableAccessibility()
            CardAction.SETUP -> router.navigate(Routes.PermissionGuide.route)
            CardAction.CONFIRM, CardAction.RETRY -> router.confirm(row.id, index, msg)
            CardAction.STOP_REVIEW -> {
                if (chat.autoStartCandidate !== msg) return@HomeTranscript false
                chat.disarm()
            }
            CardAction.CANCEL -> {
                if (current == null || !runtime.submit(current.runId, current.sequence, ControlEvent("cancel"))) {
                    return@HomeTranscript false
                }
                stopping = true
                router.toast(R.string.automation_terminate_requested)
            }
            null -> return@HomeTranscript false
        }
        true
    }
}

private fun Context.taskCard(
    index: Int, msg: StoredMessageRecord, current: TaskSnapshot?, unavailable: ExecutionPlan.Unavailable?,
    canAuthorize: Boolean,
    busy: Boolean, stopping: Boolean, countdownEnd: Long?, reviewing: Boolean,
): TranscriptCard? {
    val card = msg.card ?: return null
    val result = card.outcome?.let(TaskStatus::restoredOutcome) ?: current?.status
    val finished = card.outcome != null || result?.isTerminal == true
    val pending = !card.rejected && msg.runId == null && !finished
    val action = when {
        card.rejected -> null
        finished -> CardAction.RETRY
        canAuthorize -> CardAction.AUTHORIZE
        unavailable?.reason == R.string.automation_engine_service_error ||
            unavailable?.reason == R.string.automation_isolation_unavailable -> CardAction.SETUP
        pending && reviewing -> CardAction.STOP_REVIEW
        pending && unavailable == null -> CardAction.CONFIRM
        current != null -> CardAction.CANCEL
        else -> null
    }
    return TranscriptCard(
        index = index.toLong(), status = result?.name, rejected = card.rejected, details = current != null,
        blocker = unavailable?.let { getString(it.reason) },
        summary = if (result == TaskStatus.FAILED && card.logs.isEmpty() && current == null)
            getString(R.string.home_task_start_failed) else current?.message,
        action = action, enabled = if (action == CardAction.CANCEL) !stopping else !busy && action != null,
        countdownEndsAtMs = countdownEnd,
    )
}
