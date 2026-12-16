package com.ai.phoneagent.home

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.navigation.NavHostController
import com.ai.phoneagent.R
import com.ai.phoneagent.core.automation.AutomationDispatchAuthenticator
import com.ai.phoneagent.core.automation.AutomationInstructionRequest
import com.ai.phoneagent.core.automation.DeviceCapabilities
import com.ai.phoneagent.core.automation.ExecutionPlan
import com.ai.phoneagent.core.automation.alarm.AlarmRequest
import com.ai.phoneagent.data.local.StoredMessageRecord
import com.ai.phoneagent.navigation.Routes
import com.ai.phoneagent.viewmodel.AutomationViewModel
import com.ai.phoneagent.viewmodel.AutomationViewModel.LaunchArgs
import com.ai.phoneagent.viewmodel.ChatViewModel
import java.util.UUID

/** Activity-scoped navigation. Exported intents cross one authentication boundary,
 * while actions from the home page go directly to the same task entry point. */
internal class HomeRouter(
    private val context: Context,
    private val authenticator: AutomationDispatchAuthenticator,
    val chat: ChatViewModel,
    val automation: AutomationViewModel,
    initialPage: Int,
    val picker: HomeFilePicker,
) {
    var page by mutableIntStateOf(initialPage.coerceIn(0, 2))
    var showModels by mutableStateOf(false)
    var pickerVisible by mutableStateOf(false)
    private var navigation: NavHostController? = null
    private var pending: String? = null

    fun attach(controller: NavHostController?) {
        navigation = controller
        if (controller != null) pending?.let { pending = null; navigate(it) }
    }

    fun navigate(route: String) {
        val nav = navigation
        if (nav == null) {
            pending = route
        } else if (route == Routes.Home.route || route == Routes.Settings.route) {
            page = if (route == Routes.Home.route) 1 else 2
            nav.popBackStack(Routes.Home.route, false)
        } else if (nav.currentDestination?.route != route) {
            nav.navigate(route) { launchSingleTop = true }
        }
    }

    fun models() {
        showModels = true
        navigate(Routes.Settings.route)
    }

    fun toast(@StringRes id: Int) = Toast.makeText(context, id, Toast.LENGTH_SHORT).show()

    fun accept(intent: Intent?) {
        intent ?: return
        if (intent.getBooleanExtra("extra_scroll_to_bottom", false) ||
            intent.getBooleanExtra("extra_show_automation_stop", false)) chat.scrollSignal++
        intent.removeExtra("extra_scroll_to_bottom")
        intent.removeExtra("extra_show_automation_stop")
        val args = try {
            if (!authenticator.isAuthorized(intent)) {
                authenticator.logRejected(intent)
                return
            }
            AutomationViewModel.extractLaunchArgsFromIntent(intent)
        } finally {
            with(AutomationViewModel) {
                listOf(EXTRA_AUTOMATION_TASK, EXTRA_AUTOMATION_BACKGROUND, EXTRA_AUTOMATION_SOURCE,
                    EXTRA_AUTOMATION_AUTO_START, EXTRA_FORCE_TOP_ON_ENTRY, EXTRA_KEEP_MAIN_ON_TOP,
                    EXTRA_AUTOMATION_DISPATCH_TOKEN).forEach(intent::removeExtra)
            }
        } ?: return
        if (args.automationTask.isNullOrBlank() && args.forceTopOnEntry) {
            automation.taskSnapshot.value?.let { return navigate("task/${it.runId}") }
        }
        open(args)
    }

    private fun open(args: LaunchArgs): Boolean {
        if (args.automationAutoStart && automation.busy) {
            toast(R.string.automation_engine_busy)
            return false
        }
        if (args.automationAutoStart && args.background != true && AlarmRequest.parse(args.automationTask.orEmpty()) != null) {
            automation.consumeLaunchArgs(args)
            return true
        }
        if (!automation.enqueueLaunch(args)) {
            toast(R.string.automation_engine_busy)
            return false
        }
        navigate(Routes.Automation.route)
        return true
    }

    fun submit(): Boolean {
        if (chat.generating || chat.importing || chat.book == null) return false
        val text = chat.draft.trim()
        val files = chat.attachments.attachments.value
        if (!chat.agent && (files.isNotEmpty() || AlarmRequest.parse(text) == null)) return chat.generate()
        if (files.isNotEmpty() || text.isEmpty()) {
            toast(if (files.isNotEmpty()) R.string.home_agent_attachments else R.string.home_agent_needs_text)
            return false
        }
        if (!open(LaunchArgs(automationTask = text, automationAutoStart = true,
                automationSource = AutomationInstructionRequest.Source.MANUAL_AGENT_MODE.wireValue))) return false
        chat.replaceDraft("")
        return true
    }

    fun confirm(rowId: Long, index: Int, message: StoredMessageRecord) {
        val instruction = message.card?.instruction ?: return
        val plan = ExecutionPlan.resolve(instruction, message.automationBackground) { DeviceCapabilities.read(context) }
        if (plan is ExecutionPlan.Unavailable) return toast(plan.reason)
        if (automation.busy) return toast(R.string.automation_engine_busy)
        val id = UUID.randomUUID().toString()
        if (!chat.bindRun(rowId, index, message, id)) return
        val accepted = open(LaunchArgs(
            runId = id, automationTask = instruction, background = message.automationBackground,
            automationSource = AutomationInstructionRequest.Source.ADVANCED_AI.wireValue,
            automationAutoStart = true,
        ))
        if (!accepted) chat.launchFailed(id)
    }
}
