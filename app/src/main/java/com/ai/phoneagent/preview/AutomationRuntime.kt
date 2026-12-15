package com.ai.phoneagent.preview

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.ai.phoneagent.AutomationOverlay
import com.ai.phoneagent.BuildConfig
import com.ai.phoneagent.PhoneAgentAccessibilityService
import com.ai.phoneagent.R
import com.ai.phoneagent.VirtualScreenPreviewOverlay
import com.ai.phoneagent.core.automation.AutomationLogBridge
import com.ai.phoneagent.core.automation.AutomationModel
import com.ai.phoneagent.core.automation.ScreenMode
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.core.cache.ScreenshotOverlayGuard
import com.ai.phoneagent.core.tools.AppPackageManager
import com.ai.phoneagent.data.preferences.AutomationResultsRepository
import com.ai.phoneagent.data.preferences.VirtualDisplayConfigRepository
import com.ai.phoneagent.data.preferences.VirtualDisplayConfigRepository.PreviewSettings
import com.ai.phoneagent.net.AutoGlmClient
import com.ai.phoneagent.net.LocalMnnInferenceEngine
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One device owner per application, including legacy runs. Neither a Flutter engine nor an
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
    private val virtualOverlay: VirtualScreenPreviewOverlay,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    internal val mutableTask = MutableStateFlow<TaskSnapshot?>(null)
    val task = mutableTask.asStateFlow()
    private val preferences = MutableStateFlow<PreviewSettings?>(if (BuildConfig.ARIES_PREVIEW) null else PreviewSettings())
    val options = preferences.asStateFlow()
    private val changes = Channel<PreviewSettings>(Channel.CONFLATED)
    private val recovery = scope.async {
        if (BuildConfig.ARIES_PREVIEW) {
            preferences.value = try {
                settings.previewSettings.first()
            } catch (_: IOException) {
                PreviewSettings()
            }
        }
        val saved = try {
            results.recoverInterruptedPreview()
        } catch (_: IOException) {
            return@async
        }
        if (saved.preview && preferences.value?.enabled == true && saved.runId.isNotBlank()) {
            mutableTask.compareAndSet(null, TaskSnapshot(
                saved.runId, saved.goal, saved.startedAt,
                TaskStatus.entries.firstOrNull { it.name == saved.status && it.isTerminal } ?: TaskStatus.INTERRUPTED,
                saved.steps, saved.log, saved.message, preview = true, mode = saved.mode, level = saved.level,
            ))
        }
    }

    private var owner: String? = null
    private var commands: Channel<ControlEvent>? = null
    private var lastCommand = -1L
    private var stopping = false
    init {
        if (BuildConfig.ARIES_PREVIEW) scope.launch {
            var persisted = options.first { it != null } ?: return@launch
            for (next in changes) {
                try {
                    settings.savePreviewSettings(next)
                    persisted = next
                } catch (_: IOException) {
                    preferences.compareAndSet(next, persisted)
                }
            }
        }
    }

    internal suspend fun restoredTask(): TaskSnapshot? {
        recovery.await()
        return task.value
    }

    val previewRunning: Boolean @Synchronized get() = commands != null

    @Synchronized
    fun changeOptions(options: PreviewSettings) {
        if (owner != null || preferences.value == null || !BuildConfig.ARIES_PREVIEW) return
        if (PreviewLevel.entries.none { it.name == options.level }) return
        preferences.value = options
        changes.trySend(options)
    }

    @Synchronized
    internal fun reserve(initial: TaskSnapshot): Boolean {
        if (owner != null || initial.runId.isBlank()) return false
        owner = initial.runId
        lastCommand = -1L
        stopping = false
        if (initial.preview) commands = Channel(4)
        mutableTask.value = initial
        return true
    }

    @Synchronized
    internal fun release(id: String) {
        if (owner != id) return
        commands?.close()
        commands = null
        owner = null
    }

    @Synchronized
    internal fun submit(id: String, sequence: Long, event: ControlEvent): Boolean {
        val queue = commands ?: return false
        val frame = task.value ?: return false
        if (owner != id || frame.runId != id || !frame.preview || frame.status.isTerminal || stopping) return false
        // Cancel is safe even if the screen has advanced since the button was rendered.
        if (event.type != "cancel" && (frame.sequence != sequence || lastCommand == sequence)) return false
        when (event.type) {
            "cancel" -> Unit
            "pause" -> if (frame.status != TaskStatus.RUNNING) return false
            "resume" -> if (frame.status != TaskStatus.PAUSED) return false
            "accept", "reject" -> {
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

    internal fun control(cancel: Boolean) {
        val frame = task.value ?: return
        val type = when {
            cancel -> "cancel"
            frame.status == TaskStatus.PAUSED -> "resume"
            else -> "pause"
        }
        submit(frame.runId, frame.sequence, ControlEvent(type))
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                VirtualScreenPreviewOverlay.ACTION_STOP_AUTOMATION -> control(cancel = true)
                VirtualScreenPreviewOverlay.ACTION_PAUSE_TOGGLE -> control(cancel = false)
            }
        }
    }

    internal fun start(spec: RunSpec) {
        val initial = checkNotNull(task.value)
        check(initial.runId == spec.runId && initial.preview)
        val queue = checkNotNull(commands)
        scope.launch {
            try {
                val terminal = try {
                    recovery.await()
                    // Write before the first side effect. Never store a pending action or approval.
                    persist(initial)
                    ContextCompat.registerReceiver(context, receiver, IntentFilter().apply {
                        addAction(VirtualScreenPreviewOverlay.ACTION_STOP_AUTOMATION)
                        addAction(VirtualScreenPreviewOverlay.ACTION_PAUSE_TOGGLE)
                    }, ContextCompat.RECEIVER_NOT_EXPORTED)
                    execute(spec, initial, queue)
                } catch (_: TaskDeviceUnavailable) {
                    failure(initial, when (spec.mode) {
                        ScreenMode.VIRTUAL -> R.string.preview_virtual_error
                        ScreenMode.SHIZUKU -> R.string.preview_shizuku_error
                        ScreenMode.ACCESSIBILITY -> R.string.preview_service_error
                    })
                } catch (_: LinkageError) {
                    failure(initial, R.string.preview_library_error)
                } catch (_: Exception) {
                    failure(initial, R.string.preview_task_error)
                } finally {
                    runCatching { context.unregisterReceiver(receiver) }
                    if (spec.mode == ScreenMode.VIRTUAL) virtualOverlay.hide()
                }
                val final = try {
                    persist(terminal)
                    terminal
                } catch (_: IOException) {
                    terminal.copy(message = terminal.message + context.getString(R.string.preview_store_error))
                }
                val title = context.getString(when (final.status) {
                    TaskStatus.MODEL_REPORTED_COMPLETE -> R.string.ui_v2_model_reported_completion
                    TaskStatus.SUCCEEDED -> R.string.ui_v2_success
                    TaskStatus.CANCELLED -> R.string.ui_v2_cancelled
                    TaskStatus.STOP -> R.string.ui_v2_stopped
                    else -> R.string.ui_v2_failed
                })
                mutableTask.value = final
                overlay.complete(title, final.status == TaskStatus.SUCCEEDED, title)
                if (spec.mirrorToChat) {
                    val line = when (final.status) {
                        TaskStatus.CANCELLED -> context.getString(R.string.preview_log_cancel)
                        TaskStatus.FAILED, TaskStatus.STOP -> context.getString(R.string.preview_log_error, title)
                        else -> context.getString(R.string.preview_log_finish, title)
                    }
                    AutomationLogBridge.publish(context, line)
                }
            } finally {
                release(spec.runId)
            }
        }
    }

    private suspend fun execute(spec: RunSpec, initial: TaskSnapshot, queue: Channel<ControlEvent>): TaskSnapshot {
        val service = withTimeoutOrNull(6500L) {
            while (PhoneAgentAccessibilityService.instance == null && !isStopping()) delay(100)
            PhoneAgentAccessibilityService.instance
        }
        if (isStopping()) return initial.copy(status = TaskStatus.CANCELLED, message = context.getString(R.string.ui_v2_cancelled))
        if (service == null) return failure(initial, R.string.preview_service_error)
        val model = AutomationModel { messages ->
            if (spec.local) {
                val coroutine = currentCoroutineContext()
                local.sendChatResult(context, messages) { !coroutine.isActive }.getOrThrow()
            } else {
                AutoGlmClient.requestAutomationAction(spec.apiKey, spec.baseUrl, spec.model, messages, spec.config)
            }
        }
        var savedStep = 0
        AndroidTaskDevice(context, service, spec, apps, overlay, guard, SystemClock.elapsedRealtime(), ::isStopping).use { device ->
            return TaskRunner(context.resources, spec, device, model, queue).run(initial) { frame ->
                mutableTask.value = frame
                if (frame.steps != savedStep) {
                    // A checkpoint contains progress, never a replayable prompt or the user's response.
                    persist(frame.copy(status = TaskStatus.RUNNING, message = "", promptId = 0))
                    savedStep = frame.steps
                }
                val progress = frame.log.substringAfterLast('\n')
                if (spec.mode == ScreenMode.VIRTUAL) {
                    if (frame.sequence == 1L) virtualOverlay.show(service)
                    virtualOverlay.setPausedState(frame.status == TaskStatus.PAUSED)
                }
                val hint = if (frame.promptId != 0L) context.getString(R.string.preview_action_needed) else progress
                overlay.updateProgress(frame.steps, 0.5f, spec.config.maxSteps, hint)
                overlay.updateFromLogLine(hint)
                if (spec.mirrorToChat) AutomationLogBridge.publish(context, progress)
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
            message = frame.message, steps = frame.steps, time = System.currentTimeMillis(),
            log = frame.log, runId = frame.runId, goal = frame.goal,
            startedAt = frame.startedAt, status = frame.status.name, preview = true, mode = frame.mode, level = frame.level,
        )
    }
}
