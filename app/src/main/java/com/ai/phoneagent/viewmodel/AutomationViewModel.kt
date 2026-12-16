package com.ai.phoneagent.viewmodel

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ai.phoneagent.PhoneAgentAccessibilityService
import com.ai.phoneagent.R
import com.ai.phoneagent.ShizukuBridge
import com.ai.phoneagent.automation.AutomationLevel
import com.ai.phoneagent.automation.AutomationRuntime
import com.ai.phoneagent.automation.RunSpec
import com.ai.phoneagent.core.automation.DeviceCapabilities
import com.ai.phoneagent.core.automation.ExecutionPlan
import com.ai.phoneagent.core.automation.TaskSnapshot
import com.ai.phoneagent.core.automation.TaskStatus
import com.ai.phoneagent.core.automation.alarm.AlarmContinuation
import com.ai.phoneagent.core.automation.alarm.AlarmHandoff
import com.ai.phoneagent.core.automation.alarm.AlarmPrompt
import com.ai.phoneagent.core.automation.alarm.AlarmRequest
import com.ai.phoneagent.core.automation.alarm.ClockGoal
import com.ai.phoneagent.core.config.AgentConfiguration
import com.ai.phoneagent.core.automation.ReasoningEffort
import com.ai.phoneagent.data.preferences.AppPreferencesRepository
import com.ai.phoneagent.net.AriesApiClient
import com.ai.phoneagent.net.AutoGlmClient
import com.ai.phoneagent.net.ChatModelResolver
import com.ai.phoneagent.net.ModelScopeModelDownloader
import com.ai.phoneagent.data.preferences.VirtualDisplayConfigRepository.AutomationSettings
import java.lang.ref.WeakReference
import java.time.LocalDateTime
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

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
        private const val SHIZUKU_PERMISSION_REQUEST_CODE = 2026

        fun extractLaunchArgsFromIntent(intent: Intent?): LaunchArgs? {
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
                automationSource = intent.getStringExtra(EXTRA_AUTOMATION_SOURCE),
                automationAutoStart = intent.getBooleanExtra(EXTRA_AUTOMATION_AUTO_START, false),
            )
        }
    }

    data class LaunchArgs(
        val forceTopOnEntry: Boolean = false,
        val automationTask: String? = null,
        val automationSource: String? = null,
        val automationAutoStart: Boolean = false,
        val popBackImmediately: Boolean = false,
        val runId: String? = null,
        val background: Boolean? = null,
    )

    private val appContext: Context = application.applicationContext
    private var hostActivityRef: WeakReference<Activity>? = null
    private val launches = Channel<LaunchArgs>(capacity = 1)
    internal val pendingLaunches = launches.receiveAsFlow()
    private val rejected = Channel<String>(Channel.BUFFERED)
    internal val rejectedRuns = rejected.receiveAsFlow()
    internal val busy get() = runtime.busy || starting?.isActive == true
    val taskSnapshot = runtime.task
    private var starting: Job? = null
    private var statusUpdates: Job? = null
    private val serviceId = "${appContext.packageName}/${PhoneAgentAccessibilityService::class.java.name}"

    internal var prompt by mutableStateOf<AlarmPrompt?>(null)
        private set
    var statusSummary by mutableStateOf("")
        private set
    var accessibilityStatusText by mutableStateOf("")
        private set
    var shizukuStatusText by mutableStateOf("")
        private set
    var shizukuActionLabel by mutableStateOf<Int?>(null)
        private set
    var statusBadge by mutableStateOf("")
        private set

    fun attachHostActivity(activity: Activity?) {
        hostActivityRef = activity?.let { WeakReference(it) }
    }

    fun copyLog() {
        val log = taskSnapshot.value?.log?.trim().orEmpty()
        if (log.isBlank()) return
        appContext.getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText("Aries AI", log))
        toast(R.string.automation_log_copied)
    }

    internal fun enqueueLaunch(args: LaunchArgs): Boolean {
        if (args.automationAutoStart && busy) return false
        return launches.trySend(args).isSuccess
    }

    fun consumeLaunchArgs(args: LaunchArgs) {
        if (!args.automationAutoStart) return
        val goal = args.automationTask?.trim()?.takeIf(String::isNotEmpty) ?: return
        if (busy) {
            args.runId?.let(rejected::trySend)
            return toast(R.string.automation_engine_busy)
        }
        val runId = args.runId ?: UUID.randomUUID().toString()
        starting = viewModelScope.launch {
            try {
                startTask(runId, goal, args)
            } finally {
                // Setup and reservation can fail before the runtime publishes its first frame.
                if (args.runId != null && runtime.task.value?.runId != runId) rejected.trySend(runId)
            }
        }
    }

    private suspend fun startTask(runId: String, goal: String, args: LaunchArgs) {
        val settings = runtime.options.filterNotNull().first()
        val level = AutomationLevel.entries.find { it.name == settings.level } ?: AutomationLevel.BALANCED
        val plan = ExecutionPlan.resolve(goal, args.background) { DeviceCapabilities.read(appContext) }
        val initial = TaskSnapshot(runId, goal, System.currentTimeMillis(), level = level.name)
        when (plan) {
            is ExecutionPlan.Alarm -> runAlarm(initial, plan.request, level, settings)
            is ExecutionPlan.Unavailable -> {
                toast(plan.reason)
                onRefreshStatus()
            }
            is ExecutionPlan.Screen -> {
                // Resolve the provider off the main thread and freeze the settings for this run.
                val spec = withContext(Dispatchers.IO) {
                    val local = isLocalModelEnabled()
                    RunSpec(runId, goal, plan.config, level, if (local) "" else getApiKey(),
                        resolveApiBaseUrl(), resolveAutomationModel(local), local,
                        args.background, clockGoal = ClockGoal.from(appContext, plan.editor),
                        reasoningEffort = if (local) ReasoningEffort.DEFAULT else ReasoningEffort.from(settings.reasoningEffort))
                }
                if (plan.editor?.verifyList == true && spec.clockGoal == null) {
                    return toast(R.string.alarm_clock_unresolved)
                }
                if (spec.modelRequired && !spec.local && spec.apiKey.isBlank()) return toast(R.string.settings_api_key_missing_entry)
                if (spec.modelRequired && spec.local && !modelScopeModelDownloader.isQwen35ModelReady(appContext)) {
                    return toast(R.string.m3t_sidebar_local_model_not_ready)
                }
                if (!runtime.reserve(initial.copy(isolated = args.background == true), expected = settings)) {
                    return toast(R.string.automation_engine_busy)
                }
                runtime.start(spec)
            }
        }
    }

    // Android only acknowledges an intent handoff. Never retry a write or claim the clock saved it.
    private suspend fun runAlarm(initial: TaskSnapshot, request: AlarmRequest, level: AutomationLevel, settings: AutomationSettings) {
        val direct = request.initialTime.takeIf { level == AutomationLevel.FULL }
        val frame = if (direct == null) initial.copy(status = TaskStatus.WAITING_INPUT, sequence = 1, promptId = 1) else initial
        if (!runtime.reserve(frame, controls = null, expected = settings)) return toast(R.string.automation_engine_busy)
        val dialog = AlarmPrompt(request)
        var continuing = false
        try {
            val time = direct ?: runtime.awaitAlarm(frame, dialog) { prompt = dialog }
            prompt = null
            val host = hostActivityRef?.get()?.takeUnless { it.isFinishing || it.isDestroyed }
            val occurrence = time?.let { request.nextOccurrence(it, LocalDateTime.now()) }
            val watch = if (host != null && occurrence != null) AlarmContinuation.prepare(host, occurrence) else null
            val handoff = when {
                time == null -> AlarmHandoff(false, appContext.getString(R.string.alarm_cancelled))
                host == null -> AlarmHandoff(false, appContext.getString(R.string.automation_handoff_failed))
                request.nextOccurrence(time, LocalDateTime.now()) != occurrence ->
                    AlarmHandoff(false, appContext.getString(R.string.alarm_date_unavailable))
                else -> request.handoff(host, time)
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
                handoff.copy(message = appContext.getString(R.string.alarm_editor_unverified, time.toString()))
            } else handoff
            val status = when {
                time == null -> TaskStatus.CANCELLED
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
            runtime.finishSystemAction(initial.copy(status = status, sequence = frame.sequence + 1, message = result.message, log = line,
                steps = if (result.sent) 1 else 0))
        } finally {
            dialog.dismiss()
            prompt = null
            if (!continuing) try {
                if (taskSnapshot.value?.status?.isTerminal != true) {
                    runtime.finishSystemAction(initial.copy(status = TaskStatus.CANCELLED, sequence = frame.sequence + 1,
                        message = appContext.getString(R.string.alarm_cancelled)))
                }
            } finally {
                runtime.release(initial.runId)
            }
        }
    }

    fun onRefreshStatus() {
        val state = DeviceCapabilities.read(appContext)
        statusBadge = appContext.getString(when {
            state.accessibilityConnected -> R.string.perm_sheet_status_ready
            state.accessibilityEnabled || state.shizukuReady -> R.string.ui_v2_setup_incomplete
            else -> R.string.ui_v2_not_connected
        })
        shizukuActionLabel = state.shizukuAction
        updateComposeStatusSnapshot(state)
    }

    fun onResume() {
        statusUpdates?.cancel()
        statusUpdates = viewModelScope.launch {
            repeat(24) {
                onRefreshStatus()
                delay(500L)
            }
        }
    }

    fun onStop() {
        statusUpdates?.cancel()
    }

    fun authorizeShizukuAndAccessibility(action: Int?) {
        val state = DeviceCapabilities.read(appContext)
        if (action == null || action != state.shizukuAction) return onRefreshStatus()
        when (action) {
            R.string.automation_grant_shizuku -> {
                runCatching { Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE) }
                    .onSuccess { toast(R.string.automation_shizuku_permission_requested) }
                    .onFailure { toast(R.string.automation_shizuku_not_connected) }
            }
            R.string.automation_enable_via_shizuku -> viewModelScope.launch {
                val granted = withContext(Dispatchers.IO) { grantAccessibilityViaShizuku() }
                toast(if (granted) R.string.automation_shizuku_authorize_success else R.string.automation_shizuku_authorize_failed)
                onRefreshStatus()
            }
        }
    }

    private fun toast(@StringRes message: Int) {
        Toast.makeText(appContext, message, Toast.LENGTH_LONG).show()
    }

    private fun updateComposeStatusSnapshot(state: DeviceCapabilities) {
        val accLine =
            when {
                state.accessibilityConnected -> appContext.getString(R.string.automation_status_accessibility_connected)
                state.accessibilityEnabled -> appContext.getString(R.string.automation_status_accessibility_enabled_waiting)
                else -> appContext.getString(R.string.automation_status_accessibility_disabled)
            }
        val shizukuLine =
            when {
                state.shizukuReady -> appContext.getString(R.string.automation_status_shizuku_ready)
                state.shizukuBinderConnected -> appContext.getString(R.string.automation_status_shizuku_waiting_permission)
                else -> appContext.getString(R.string.automation_status_shizuku_disconnected)
            }
        statusSummary = appContext.getString(when {
            state.accessibilityConnected -> R.string.automation_status_summary_ready
            state.accessibilityEnabled -> R.string.automation_status_summary_need_accessibility_connection
            else -> R.string.automation_status_summary_need_accessibility_enabled
        })
        accessibilityStatusText = accLine
        shizukuStatusText = shizukuLine
    }

    private fun grantAccessibilityViaShizuku(): Boolean {
        if (DeviceCapabilities.read(appContext).accessibilityEnabled) return true
        if (!ShizukuBridge.isShizukuAvailable()) return false

        val existing =
            Settings.Secure.getString(
                appContext.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ) ?: ""
        val services = existing.split(':').map { it.trim() }.filter { it.isNotEmpty() }.toMutableSet()
        if (!services.any { it.equals(serviceId, ignoreCase = true) }) {
            services.add(serviceId)
        }

        val enableList = services.joinToString(":")
        val setServicesResult =
            runCatching {
                ShizukuBridge.execResultArgs(
                    listOf("settings", "put", "secure", "enabled_accessibility_services", enableList),
                )
            }.getOrNull()
        val enableServiceResult =
            runCatching {
                ShizukuBridge.execResultArgs(
                    listOf("settings", "put", "secure", "accessibility_enabled", "1"),
                )
            }.getOrNull()

        if (setServicesResult == null || setServicesResult.exitCode != 0) return false
        if (enableServiceResult == null || enableServiceResult.exitCode != 0) return false
        return DeviceCapabilities.read(appContext).accessibilityEnabled
    }

    private fun getApiKey(): String {
        if (appPrefsRepository.getUseAriesApiBlocking()) {
            return appPrefsRepository.getActiveAriesApiKeyBlocking()
        }
        val key = appPrefsRepository.getApiKeyBlocking()
        if (key.isNotBlank()) return key
        return appPrefsRepository.getAutoglmApiKeyBlocking()
    }

    private fun isLocalModelEnabled(): Boolean {
        return appPrefsRepository.getApiUseLocalModelBlocking()
    }

    private fun resolveApiBaseUrl(): String {
        if (appPrefsRepository.getUseAriesApiBlocking()) {
            return AriesApiClient.ARIES_API_V1_BASE_URL
        }
        val useThirdParty = appPrefsRepository.getApiUseThirdPartyBlocking()
        val useLocalModel = appPrefsRepository.getApiUseLocalModelBlocking()
        if (useLocalModel) return AutoGlmClient.DEFAULT_BASE_URL
        if (!useThirdParty) return AutoGlmClient.DEFAULT_BASE_URL
        val rawUrl = appPrefsRepository.getApiThirdPartyBaseUrlBlocking().trim()
        return rawUrl.ifBlank { AutoGlmClient.DEFAULT_BASE_URL }
    }

    private fun resolveAutomationModel(local: Boolean): String {
        val thirdParty = appPrefsRepository.getApiUseThirdPartyBlocking()
        return ChatModelResolver.automation(
            local = local,
            aries = appPrefsRepository.getUseAriesApiBlocking(),
            thirdParty = thirdParty,
            custom = if (thirdParty) appPrefsRepository.getApiThirdPartyModelBlocking() else "",
        )
    }
}
