package com.ai.phoneagent.automation

import android.content.Context
import android.os.SystemClock
import com.ai.phoneagent.AutomationOverlay
import com.ai.phoneagent.PhoneAgentAccessibilityService
import com.ai.phoneagent.R
import com.ai.phoneagent.core.automation.AutomationModel
import com.ai.phoneagent.core.automation.AutomationRequest
import com.ai.phoneagent.core.automation.ScreenMode
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.core.automation.alarm.AlarmPrompt
import com.ai.phoneagent.core.cache.ScreenshotOverlayGuard
import com.ai.phoneagent.core.tools.AppPackageManager
import com.ai.phoneagent.data.preferences.AutomationResultsRepository
import com.ai.phoneagent.data.preferences.VirtualDisplayConfigRepository
import com.ai.phoneagent.data.preferences.VirtualDisplayConfigRepository.AutomationSettings
import com.ai.phoneagent.net.AutomationToolClient
import com.ai.phoneagent.core.automation.ReasoningEffort
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import com.ai.phoneagent.net.LocalMnnInferenceEngine
import java.io.IOException
import java.time.LocalDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One device owner per application. Neither a Flutter engine nor an
 * Activity owns the job. Only a terminal snapshot survives a process restart.
 */
class AutomationRuntime(
    private val context: Context,
    private val results: AutomationResultsRepository,
    private val settings: VirtualDisplayConfigRepository,
    private val apps: AppPackageManager,
    private val overlay: AutomationOverlay,
    private val guard: ScreenshotOverlayGuard,
    private val local: LocalMnnInferenceEngine,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    internal val mutableTask = MutableStateFlow<TaskSnapshot?>(null)
    val task = mutableTask.asStateFlow()
    // Frames conflate for rendering. Terminal results are ordered and may
    // suspend the producer instead of dropping a receipt behind a busy UI.
    private val finished = MutableSharedFlow<TaskSnapshot>(extraBufferCapacity = 4)
    internal val completions: Flow<TaskSnapshot> = finished.asSharedFlow().onSubscription {
        // Cover the gap between archive recovery and subscription. Card binding
        // is idempotent and prevents a restored result from resuming a tool.
        task.value?.takeIf { it.status.isTerminal }?.let { emit(it) }
    }
    private val preferences = MutableStateFlow<AutomationSettings?>(null)
    val options = preferences.asStateFlow()
    private val running = MutableStateFlow(false)
    internal val taskActive = running.asStateFlow()
    private var saving = false
    private val recovery = scope.async {
        preferences.value = try {
            val saved = settings.automationSettings.first()
            if (AutomationLevel.entries.any { it.name == saved.level }) saved else saved.copy(level = AutomationLevel.BALANCED.name)
        } catch (_: IOException) {
            AutomationSettings()
        }
        val saved = try {
            results.recoverInterrupted()
        } catch (_: IOException) {
            return@async
        }
        if (saved.runId.isNotBlank()) {
            mutableTask.compareAndSet(null, TaskSnapshot(
                saved.runId, saved.goal, saved.startedAt,
                TaskStatus.restoredOutcome(saved.status),
                saved.steps, saved.log, saved.message, level = saved.level,
            ))
        }
    }

    // A queued launch notification keeps the result of its own run even if
    // the device has been reserved again before the home page reads it.
    private var owner: MutableStateFlow<TaskSnapshot>? = null
    private val ownerId get() = owner?.value?.runId
    private var commands: Channel<ControlEvent>? = null
    private var lastCommand = -1L
    private var stopping = false
    internal suspend fun restoredTask(): TaskSnapshot? {
        recovery.await()
        return task.value
    }

    val busy: Boolean @Synchronized get() = owner != null || saving

    // A displayed selection must reflect a committed DataStore edit. A task
    // cannot claim a half-written policy or a policy replaced during startup.
    internal suspend fun changeOptions(next: AutomationSettings, expected: AutomationSettings? = options.value): Boolean {
        synchronized(this) {
            if (busy || expected == null || preferences.value != expected) return false
            if (AutomationLevel.entries.none { it.name == next.level }) return false
            if (ReasoningEffort.selected(next.reasoningEffort).wire != next.reasoningEffort) return false
            if (expected == next) return true
            saving = true
        }
        return try {
            withContext(NonCancellable) {
                settings.saveAutomationSettings(next)
                preferences.value = next
                true
            }
        } catch (_: IOException) {
            false
        } finally {
            synchronized(this) { saving = false }
        }
    }

    @Synchronized
    internal fun reserve(
        initial: TaskSnapshot,
        controls: Channel<ControlEvent>? = Channel(4),
        expected: AutomationSettings? = options.value,
    ): StateFlow<TaskSnapshot>? {
        if (busy || initial.runId.isBlank() || initial.status.isTerminal || expected != options.value) return null
        val run = MutableStateFlow(initial)
        owner = run
        running.value = true
        lastCommand = -1L
        stopping = false
        commands = controls
        mutableTask.value = initial
        return run.asStateFlow()
    }

    @Synchronized
    internal fun release(id: String) {
        if (ownerId != id) return
        commands?.close()
        commands = null
        owner = null
        running.value = false
    }

    @Synchronized
    internal fun submit(id: String, sequence: Long, event: ControlEvent): Boolean {
        val queue = commands ?: return false
        val frame = task.value ?: return false
        if (ownerId != id || frame.runId != id || frame.status.isTerminal || stopping) return false
        // Cancel is safe even if the screen has advanced since the button was rendered.
        if (event.type != "cancel" && (frame.sequence != sequence || lastCommand == sequence)) return false
        when (event.type) {
            "cancel" -> Unit
            "pause" -> if (frame.status != TaskStatus.RUNNING) return false
            "resume" -> if (frame.status != TaskStatus.PAUSED) return false
            "accept", "reject" -> {
                if (frame.status != TaskStatus.WAITING_CONFIRM && frame.status != TaskStatus.WAITING_INPUT &&
                    frame.status != TaskStatus.TAKE_OVER && frame.status != TaskStatus.VERIFY) return false
                if (frame.promptId == 0L || frame.promptId != event.token) return false
                if (event.type == "accept" && frame.status == TaskStatus.WAITING_INPUT && event.text.isBlank()) return false
                if (event.text.length > 1024 || (event.text.isNotEmpty() && frame.status != TaskStatus.WAITING_INPUT)) return false
            }
            else -> return false
        }
        if (!queue.trySend(event).isSuccess) return false
        stopping = event.type == "cancel"
        lastCommand = sequence
        return true
    }

    internal suspend fun awaitAlarm(frame: TaskSnapshot, prompt: AlarmPrompt, fallback: () -> Unit): LocalDateTime? =
        withContext(Dispatchers.Main.immediate) {
            check(task.value?.runId == frame.runId)
            try {
                overlay.showAlarm(context, frame, prompt, fallback)
                prompt.await()
            } finally {
                overlay.finish(frame.runId, "")
            }
        }

    internal suspend fun finishSystemAction(frame: TaskSnapshot) = withContext(NonCancellable) {
        val current = task.value
        if (current?.runId != frame.runId || current.status.isTerminal ||
            synchronized(this@AutomationRuntime) { ownerId != frame.runId }) return@withContext
        recovery.await()
        publishTerminal(frame)
        Unit
    }

    private suspend fun publishTerminal(frame: TaskSnapshot): TaskSnapshot {
        require(frame.status.isTerminal)
        val result = try {
            persist(frame)
            frame
        } catch (_: IOException) {
            frame.copy(message = frame.message + context.getString(R.string.automation_engine_store_error))
        }
        synchronized(this) {
            check(ownerId == result.runId)
            checkNotNull(owner).value = result
            mutableTask.value = result
        }
        finished.emit(result)
        return result
    }

    @Synchronized
    internal fun start(spec: RunSpec) {
        if (spec.reviewedAlarm != null) {
            val review = checkNotNull(task.value)
            check(ownerId == spec.runId && review.runId == spec.runId && commands == null)
            commands = Channel(4)
            mutableTask.value = review.copy(status = TaskStatus.RUNNING, sequence = review.sequence + 1, promptId = 0)
        }
        val initial = checkNotNull(task.value)
        check(initial.runId == spec.runId)
        val queue = checkNotNull(commands)
        scope.launch {
            var title = context.getString(R.string.ui_v2_failed)
            try {
                val terminal = try {
                    recovery.await()
                    // Write before the first side effect. Never store a pending action or approval.
                    persist(initial)
                    execute(spec, initial, queue)
                } catch (unavailable: TaskDeviceUnavailable) {
                    failure(task.value ?: initial, when (unavailable.mode) {
                        ScreenMode.VIRTUAL -> R.string.automation_engine_virtual_error
                        ScreenMode.SHIZUKU -> R.string.automation_engine_shizuku_error
                        ScreenMode.ACCESSIBILITY -> R.string.automation_engine_service_error
                    })
                } catch (_: LinkageError) {
                    failure(initial, R.string.automation_engine_library_error)
                } catch (_: Exception) {
                    failure(task.value ?: initial, R.string.automation_engine_task_error)
                }
                val final = publishTerminal(terminal)
                title = context.getString(when (final.status) {
                    TaskStatus.SUBMITTED -> R.string.alarm_submitted
                    TaskStatus.OBSERVED -> R.string.automation_observed
                    TaskStatus.MODEL_REPORTED_COMPLETE -> R.string.ui_v2_model_reported_completion
                    TaskStatus.SUCCEEDED -> R.string.ui_v2_success
                    TaskStatus.CANCELLED -> R.string.ui_v2_cancelled
                    TaskStatus.STOP -> R.string.ui_v2_stopped
                    TaskStatus.TIMEOUT -> R.string.automation_engine_timeout
                    else -> R.string.ui_v2_failed
                })
            } finally {
                try {
                    withContext(NonCancellable + Dispatchers.Main.immediate) {
                        overlay.finish(spec.runId, title)
                    }
                } finally {
                    release(spec.runId)
                }
            }
        }
    }

    private suspend fun localRequest(request: AutomationRequest) = with(request) {
        val coroutine = currentCoroutineContext()
        val text = local.sendChatResult(context, asTextMessages()) { !coroutine.isActive }.getOrThrow()
        buildJsonObject {
            put("role", "assistant")
            put("content", text)
        }
    }

    internal fun reviewer(key: String, url: String, model: String, onDevice: Boolean): ApprovalAgent {
        // Share only negotiated provider capabilities within this run. The
        // reviewer never receives the planner's history, effort or reasoning.
        val client = if (onDevice) null else AutomationToolClient(
            key, url, model, ReasoningEffort.DEFAULT, review = true,
        )
        return ApprovalAgent { request -> client?.request(request) ?: localRequest(request) }
    }

    private suspend fun execute(spec: RunSpec, initial: TaskSnapshot, queue: Channel<ControlEvent>): TaskSnapshot {
        val service = withTimeoutOrNull(6500L) {
            while (PhoneAgentAccessibilityService.instance == null && !isStopping()) delay(100)
            PhoneAgentAccessibilityService.instance
        }
        if (isStopping()) return initial.copy(status = TaskStatus.CANCELLED, message = context.getString(R.string.ui_v2_cancelled))
        if (service == null) return failure(initial, R.string.automation_engine_service_error)
        withContext(Dispatchers.Main.immediate) {
            overlay.attach(service, initial, ::submit)
        }
        val client = if (spec.local || !spec.modelRequired) null else AutomationToolClient(
            spec.apiKey, spec.baseUrl, spec.model, spec.reasoningEffort,
        )
        val model = AutomationModel { request ->
            check(spec.modelRequired)
            client?.request(request) ?: localRequest(request)
        }
        val reviewer = if (spec.reviewEnabled)
            reviewer(spec.apiKey, spec.baseUrl, spec.model, spec.local) else null
        fun modelNotices() = buildList {
            if (client?.reasoningUnsupported == true) add(R.string.automation_reasoning_unsupported)
            if (client?.reasoningToggleOnly == true) add(R.string.automation_reasoning_toggle_only)
            if (client?.usingTextFallback == true) add(R.string.automation_engine_log_text_tools)
        }
        var savedStep = 0
        AndroidTaskDevice(context, service, spec, apps, overlay, guard, SystemClock.elapsedRealtime(), ::isStopping).use { device ->
            return AndroidTaskHost(context.resources, spec, device, model, queue, ::modelNotices, reviewer).run(initial) { frame ->
                mutableTask.value = frame
                if (frame.steps != savedStep) {
                    // A checkpoint contains progress, never a replayable prompt or the user's response.
                    try {
                        persist(frame.copy(status = TaskStatus.RUNNING, message = "", promptId = 0))
                        savedStep = frame.steps
                    } catch (_: IOException) {
                        // The initial checkpoint already prevents replay. Retry on the next frame.
                    }
                }
                val progress = frame.log.substringAfterLast('\n')
                val hint = if (frame.promptId != 0L) context.getString(R.string.automation_engine_action_needed) else progress
                withContext(Dispatchers.Main.immediate) { overlay.render(frame, hint) }
            }
        }
    }

    @Synchronized private fun isStopping(): Boolean = stopping

    private fun failure(initial: TaskSnapshot, message: Int): TaskSnapshot {
        val last = task.value ?: initial
        return last.copy(status = TaskStatus.FAILED, message = context.getString(message),
            sequence = last.sequence + 1, promptId = 0)
    }

    private suspend fun persist(frame: TaskSnapshot) {
        results.saveResult(
            success = frame.status == TaskStatus.SUCCEEDED,
            message = if (frame.status == TaskStatus.OBSERVED) context.getString(R.string.automation_observed) else frame.message,
            steps = frame.steps, time = System.currentTimeMillis(),
            log = frame.log, runId = frame.runId, goal = frame.goal,
            startedAt = frame.startedAt, status = frame.status.name, level = frame.level,
        )
    }
}
