package com.ai.phoneagent.viewmodel

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ai.phoneagent.PermissionSetupSupport
import com.ai.phoneagent.R
import com.ai.phoneagent.automation.AutomationLevel
import com.ai.phoneagent.automation.AutomationRuntime
import com.ai.phoneagent.automation.RunSpec
import com.ai.phoneagent.automation.ReviewOrigin
import com.ai.phoneagent.core.automation.DeviceCapabilities
import com.ai.phoneagent.core.automation.ExecutionPlan
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.core.automation.alarm.AlarmContinuation
import com.ai.phoneagent.core.automation.alarm.AlarmHandoff
import com.ai.phoneagent.core.automation.alarm.AlarmPrompt
import com.ai.phoneagent.core.automation.alarm.ClockGoal
import com.ai.phoneagent.core.config.AgentConfiguration
import com.ai.phoneagent.core.automation.ReasoningEffort
import com.ai.phoneagent.data.preferences.AppPreferencesRepository
import com.ai.phoneagent.net.remoteEndpoint
import com.ai.phoneagent.net.resolvedModel
import com.ai.phoneagent.net.ModelScopeModelDownloader
import com.ai.phoneagent.data.preferences.VirtualDisplayConfigRepository.AutomationSettings
import java.lang.ref.WeakReference
import java.time.LocalDateTime
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.android.awaitFrame
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AutomationViewModel(
    application: Application,
    private val appPrefsRepository: AppPreferencesRepository,
    val runtime: AutomationRuntime,
    private val modelScopeModelDownloader: ModelScopeModelDownloader,
) : AndroidViewModel(application) {

    companion object {
        const val EXTRA_FORCE_TOP_ON_ENTRY = "force_top_on_entry"
        const val EXTRA_AUTOMATION_TASK = "automation_task"
        const val EXTRA_AUTOMATION_BACKGROUND = "automation_background"
        const val EXTRA_AUTOMATION_SOURCE = "automation_source"
        const val EXTRA_AUTOMATION_AUTO_START = "automation_auto_start"
        const val EXTRA_KEEP_MAIN_ON_TOP = "keep_main_on_top"
        const val EXTRA_AUTOMATION_DISPATCH_TOKEN = "automation_dispatch_token"

        internal fun extractLaunchArgsFromIntent(intent: Intent?): LaunchArgs? {
            intent ?: return null
            val task = intent.getStringExtra(EXTRA_AUTOMATION_TASK)
            val forceTop = intent.getBooleanExtra(EXTRA_FORCE_TOP_ON_ENTRY, false)
            if (task.isNullOrBlank() && !forceTop) return null
            return LaunchArgs(
                forceTopOnEntry = forceTop,
                automationTask = task,
                background = if (intent.hasExtra(EXTRA_AUTOMATION_BACKGROUND)) {
                    intent.getBooleanExtra(EXTRA_AUTOMATION_BACKGROUND, false)
                } else null,
                automationAutoStart = intent.getBooleanExtra(EXTRA_AUTOMATION_AUTO_START, false),
            )
        }
    }

    data class HomeDraft(val conversationId: Long, val version: Long)

    internal data class LaunchArgs(
        val forceTopOnEntry: Boolean = false,
        val automationTask: String? = null,
        val automationAutoStart: Boolean = false,
        val runId: String? = null,
        val background: Boolean? = null,
        val draft: HomeDraft? = null,
        val inspectApp: String? = null,
        val expectedProfile: com.ai.phoneagent.data.preferences.ChatProfile? = null,
        val origin: ReviewOrigin? = null,
        val reviewedUnder: AutomationSettings? = null,
    )

    private val appContext: Context = application.applicationContext
    private var hostActivityRef: WeakReference<Activity>? = null
    /** A notification can arrive before composition. Only an actual run may open details. */
    internal sealed interface LaunchEvent {
        data class DraftAccepted(val draft: HomeDraft, val run: StateFlow<TaskSnapshot>) : LaunchEvent
        data class Task(val runId: String) : LaunchEvent
        data class Rejected(val runId: String) : LaunchEvent
        data object Permissions : LaunchEvent
        data object Models : LaunchEvent
    }

    private val events = Channel<LaunchEvent>(Channel.BUFFERED)
    internal val launchEvents = events.receiveAsFlow()
    internal val busy get() = runtime.busy || starting?.isActive == true
    private var starting: Job? = null
    internal var prompt by mutableStateOf<AlarmPrompt?>(null)
        private set

    fun attachHostActivity(activity: Activity?) {
        hostActivityRef = activity?.let { WeakReference(it) }
    }

    internal suspend fun reviewStart(origin: ReviewOrigin, instruction: String, background: Boolean,
        inspectApp: String?, settings: AutomationSettings): Boolean {
        if (!settings.autoStart || settings.level != AutomationLevel.SMART.name || busy ||
            runtime.options.value != settings) return false
        return try {
            withContext(Dispatchers.IO) {
                val profile = origin.profile
                val key = appPrefsRepository.providers.credential(profile) ?: return@withContext false
                val reviewer = runtime.reviewer(key, profile.remoteEndpoint(), profile.resolvedModel(automation = true),
                    profile.local, ReasoningEffort.from(settings.reasoningEffort))
                reviewer.approvesStart(origin.user, instruction, background, inspectApp) &&
                    appPrefsRepository.chatProfileFlow.first() == profile
            }
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            false
        } catch (_: LinkageError) {
            false
        }
    }

    internal fun consumeLaunchArgs(args: LaunchArgs) {
        if (args.forceTopOnEntry && args.automationTask.isNullOrBlank()) {
            viewModelScope.launch {
                runtime.restoredTask()?.let { events.send(LaunchEvent.Task(it.runId)) }
            }
            return
        }
        if (!args.automationAutoStart) return
        val goal = args.automationTask?.trim()?.takeIf(String::isNotEmpty) ?: return
        if (busy) {
            args.runId?.let { events.trySend(LaunchEvent.Rejected(it)) }
            return toast(R.string.automation_engine_busy)
        }
        val runId = args.runId ?: UUID.randomUUID().toString()
        starting = viewModelScope.launch {
            try {
                startTask(runId, goal, args)
            } catch (_: java.io.IOException) {
                toast(R.string.settings_vault_locked)
            } finally {
                // Setup and reservation can fail before the runtime publishes its first frame.
                if (args.runId != null && runtime.task.value?.runId != runId) events.trySend(LaunchEvent.Rejected(runId))
            }
        }
    }

    private suspend fun startTask(runId: String, goal: String, args: LaunchArgs) {
        val settings = runtime.options.filterNotNull().first()
        val level = AutomationLevel.entries.find { it.name == settings.level } ?: AutomationLevel.BALANCED
        val plan = ExecutionPlan.resolve(goal, args.background, inspectApp = args.inspectApp, level = level) { DeviceCapabilities.read(appContext) }
        val reviewed = args.reviewedUnder != null
        if (reviewed && (args.reviewedUnder != settings || !settings.autoStart ||
            level != AutomationLevel.SMART || plan.start != ExecutionPlan.Start.REVIEW ||
            args.origin == null || args.expectedProfile != args.origin.profile ||
            appPrefsRepository.chatProfileFlow.first() != args.origin.profile)) return
        val initial = TaskSnapshot(runId, goal, System.currentTimeMillis(), level = level.name,
            log = if (reviewed) appContext.getString(R.string.automation_smart_started) else "")
        when (plan) {
            is ExecutionPlan.Alarm -> runAlarm(initial, plan, level, settings, args.draft, reviewed)
            is ExecutionPlan.Unavailable -> {
                toast(plan.reason)
                if (plan.reason == R.string.automation_engine_service_error ||
                    plan.reason == R.string.automation_isolation_unavailable
                ) events.send(LaunchEvent.Permissions)
            }
            is ExecutionPlan.Screen -> {
                // Resolve the provider off the main thread and freeze the settings for this run.
                val spec = withContext(Dispatchers.IO) {
                    val clock = ClockGoal.from(appContext, plan.editor)
                    val profile = if (plan.modelRequired || args.expectedProfile != null)
                        appPrefsRepository.chatProfileFlow.first() else null
                    if (args.expectedProfile != null && args.expectedProfile != profile) return@withContext null
                    val user = args.origin?.takeIf { level == AutomationLevel.SMART && it.profile == profile }?.user
                    // An exact clock procedure has no planner. A live chat turn may still
                    // authorize an independent reviewer. Offline drafts stay model-free.
                    val credential = if (profile != null && (plan.modelRequired || user != null)) {
                        try {
                            appPrefsRepository.providers.credential(profile)
                        } catch (e: java.io.IOException) {
                            if (plan.modelRequired) throw e
                            null
                        }
                    } else null
                    if (profile == null || credential == null || (!profile.local && credential.isBlank() && !plan.modelRequired)) {
                        if (plan.modelRequired) return@withContext null
                        return@withContext RunSpec(runId, goal, plan.config, level, "", "", "", local = true,
                            background = args.background, clockGoal = clock)
                    }
                    val model = profile.resolvedModel(automation = true)
                    RunSpec(runId, goal, plan.config, level, credential, profile.remoteEndpoint(), model, profile.local,
                        args.background, clockGoal = clock, inspectApp = args.inspectApp,
                        userRequest = user,
                        reasoningEffort = if (profile.local) ReasoningEffort.DEFAULT else ReasoningEffort.from(settings.reasoningEffort))
                } ?: return toast(R.string.home_profile_changed)
                if (!plan.modelRequired && spec.clockGoal?.verifyList != true) {
                    return toast(R.string.alarm_clock_unresolved)
                }
                if (spec.modelRequired && !spec.local && spec.baseUrl.isBlank()) return modelSetup(R.string.home_invalid_endpoint)
                if (spec.modelRequired && spec.model.isBlank()) return modelSetup(R.string.settings_select_model_required)
                if (spec.modelRequired && !spec.local && spec.apiKey.isBlank()) return modelSetup(R.string.settings_api_key_missing_entry)
                if (spec.modelRequired && spec.local && !modelScopeModelDownloader.isQwen35ModelReady(appContext)) {
                    return modelSetup(R.string.m3t_sidebar_local_model_not_ready)
                }
                val run = runtime.reserve(initial.copy(isolated = args.background == true), expected = settings)
                    ?: return toast(R.string.automation_engine_busy)
                runtime.start(spec)
                args.draft?.let { events.send(LaunchEvent.DraftAccepted(it, run)) }
                if (args.runId == null) events.send(LaunchEvent.Task(runId))
            }
        }
    }

    // Android only acknowledges an intent handoff. Never retry a write or claim the clock saved it.
    private suspend fun runAlarm(
        initial: TaskSnapshot, plan: ExecutionPlan.Alarm, level: AutomationLevel, settings: AutomationSettings,
        draft: HomeDraft?, reviewed: Boolean,
    ) {
        val request = plan.request
        val direct = request.initialTime.takeIf { plan.start == ExecutionPlan.Start.IMMEDIATE || reviewed }
        val frame = if (direct == null) initial.copy(status = TaskStatus.WAITING_INPUT, sequence = 1, promptId = 1) else initial
        val run = runtime.reserve(frame, controls = null, expected = settings)
            ?: return toast(R.string.automation_engine_busy)
        val dialog = AlarmPrompt(request)
        var continuing = false
        try {
            draft?.let { events.send(LaunchEvent.DraftAccepted(it, run)) }
            val occurrence = if (direct != null) request.nextOccurrence(direct, LocalDateTime.now())
                else runtime.awaitAlarm(frame, dialog) { prompt = dialog }
            val cancelled = occurrence == null && direct == null
            val inApp = prompt === dialog
            prompt = null
            val ready = occurrence != null && dialog.awaitDismissal()
            // Return from the UI callback before handing focus to a skip-UI clock.
            if (ready && inApp) awaitFrame()
            val host = hostActivityRef?.get()?.takeIf { ready && !it.isFinishing && !it.isDestroyed }
            val watch = if (host != null && occurrence != null) AlarmContinuation.prepare(host, occurrence) else null
            val handoff = when {
                cancelled -> AlarmHandoff(false, appContext.getString(R.string.alarm_cancelled))
                occurrence == null -> AlarmHandoff(false, appContext.getString(R.string.alarm_date_unavailable))
                host == null || host !== hostActivityRef?.get() || host.isFinishing || host.isDestroyed ->
                    AlarmHandoff(false, appContext.getString(R.string.automation_handoff_failed))
                else -> request.handoff(host, occurrence)
            }
            if (handoff.sent && watch != null) {
                watch.awaitEditor()?.let { alarm ->
                    runtime.start(RunSpec(initial.runId, initial.goal, AgentConfiguration.DEFAULT, level,
                        "", "", "", local = true,
                        background = false, reviewedAlarm = alarm))
                    continuing = true
                    return
                }
            }
            val result = if (watch?.editorSeen == true) {
                handoff.copy(message = appContext.getString(R.string.alarm_editor_unverified, occurrence?.toLocalTime().toString()))
            } else handoff
            val status = when {
                cancelled -> TaskStatus.CANCELLED
                watch?.editorSeen == true -> TaskStatus.STOP
                result.sent -> TaskStatus.SUBMITTED
                else -> TaskStatus.FAILED
            }
            val line = when (status) {
                TaskStatus.CANCELLED -> appContext.getString(R.string.automation_engine_log_cancel)
                TaskStatus.SUBMITTED -> appContext.getString(R.string.automation_engine_log_finish, result.message)
                else -> appContext.getString(R.string.automation_engine_log_error, result.message)
            }
            Toast.makeText(appContext, result.message, Toast.LENGTH_LONG).show()
            runtime.finishSystemAction(initial.copy(status = status, sequence = frame.sequence + 1, message = result.message, log = listOf(initial.log, line).filter(String::isNotEmpty).joinToString("\n"),
                steps = if (result.sent) 1 else 0))
        } finally {
            dialog.dismiss()
            prompt = null
            if (!continuing) try {
                if (runtime.task.value?.status?.isTerminal != true) {
                    runtime.finishSystemAction(initial.copy(status = TaskStatus.CANCELLED, sequence = frame.sequence + 1,
                        message = appContext.getString(R.string.alarm_cancelled)))
                }
            } finally {
                runtime.release(initial.runId)
            }
        }
    }

    private suspend fun modelSetup(@StringRes reason: Int) {
        toast(reason)
        events.send(LaunchEvent.Models)
    }

    /** Explicit permission action on a chat card. Never enables unrelated permissions. */
    fun enableAccessibility() {
        if (DeviceCapabilities.read(appContext).shizukuAction != R.string.automation_enable_via_shizuku) return
        viewModelScope.launch {
            val granted = withContext(Dispatchers.IO) { PermissionSetupSupport.enableAccessibility(appContext) }
            toast(if (granted) R.string.automation_shizuku_authorize_success else R.string.automation_shizuku_authorize_failed)
        }
    }

    private fun toast(@StringRes message: Int) {
        Toast.makeText(appContext, message, Toast.LENGTH_LONG).show()
    }
}
