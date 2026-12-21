package com.ai.phoneagent.home

import android.content.Context
import com.ai.phoneagent.data.preferences.VirtualDisplayConfigRepository.AutomationSettings
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.navigation.NavHostController
import com.ai.phoneagent.R
import com.ai.phoneagent.core.automation.AutomationDispatchAuthenticator
import com.ai.phoneagent.core.automation.DeviceCapabilities
import com.ai.phoneagent.core.automation.ExecutionPlan
import com.ai.phoneagent.data.local.StoredMessageRecord
import com.ai.phoneagent.navigation.Routes
import com.ai.phoneagent.viewmodel.AutomationViewModel
import com.ai.phoneagent.viewmodel.AutomationViewModel.HomeDraft
import com.ai.phoneagent.viewmodel.AutomationViewModel.LaunchArgs
import com.ai.phoneagent.viewmodel.AutomationViewModel.LaunchEvent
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
    enum class Menu { ATTACHMENTS, MODELS, EFFORT }

    var menu by mutableStateOf<Menu?>(null)
    val pickerVisible get() = menu == Menu.ATTACHMENTS
    val choosingModel get() = menu == Menu.MODELS
    val choosingEffort get() = menu == Menu.EFFORT
    val menuVisible get() = menu != null

    fun dismissMenu() { menu = null }

    private var navigation: NavHostController? = null
    private var pending: (() -> Unit)? = null

    fun attach(controller: NavHostController?) {
        navigation = controller
        if (controller != null) pending?.let { pending = null; it() }
    }

    fun navigate(route: String) {
        dismissMenu()
        val nav = navigation
        if (nav == null) {
            pending = { navigate(route) }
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
        open(args)
    }

    internal fun handle(event: LaunchEvent) {
        when (event) {
            is LaunchEvent.DraftAccepted -> {
                val (conversationId, version) = event.draft
                val task = event.run.value
                chat.recordTask(conversationId, task)
                // Do not clear an edit made while the task prerequisites were loading.
                if (chat.book?.activeId == conversationId && chat.draftVersion == version &&
                    chat.draft.trim() == task.goal
                ) chat.replaceDraft("")
            }
            is LaunchEvent.Rejected -> chat.launchFailed(event.runId)
            LaunchEvent.Permissions -> navigate(Routes.PermissionGuide.route)
            LaunchEvent.Models -> models()
            is LaunchEvent.Task -> showTask(event.runId)
        }
    }

    internal fun showTask(id: String) {
        if (id.isBlank() || automation.runtime.task.value?.runId != id) return
        if (navigation == null) {
            pending = { showTask(id) }
            return
        }
        val entry = navigation?.currentBackStackEntry
        if (entry?.arguments?.getString("runId") == id) return
        navigate("task/${Uri.encode(id)}")
    }

    private fun open(args: LaunchArgs): Boolean {
        if (args.automationAutoStart && automation.busy) {
            toast(R.string.automation_engine_busy)
            return false
        }
        automation.consumeLaunchArgs(args)
        return true
    }

    fun submit(): Boolean {
        val conversation = chat.book?.activeId ?: return false
        if (chat.generating || chat.importing) return false
        val text = chat.draft.trim()
        val files = chat.attachments.attachments.value
        // Keep deterministic clock flows available offline. Configured chat models
        // always receive user requests through the same tool-enabled turn.
        val profile = chat.profile.value
        val offline = profile?.let { it.local || (!it.aries && it.keyId.isEmpty()) } == true
        if (!offline || files.isNotEmpty() || !ExecutionPlan.offlineAlarm(text)) return chat.generate()
        return open(LaunchArgs(
            automationTask = text, automationAutoStart = true, draft = HomeDraft(conversation, chat.draftVersion),
        ))
    }

    fun confirm(rowId: Long, index: Int, message: StoredMessageRecord, reviewedUnder: AutomationSettings? = null) {
        val instruction = message.card?.instruction ?: return
        val plan = ExecutionPlan.resolve(instruction, message.automationBackground, inspectApp = message.card.inspectApp) { DeviceCapabilities.read(context) }
        if (plan is ExecutionPlan.Unavailable) return toast(plan.reason)
        if (automation.busy) return toast(R.string.automation_engine_busy)
        val origin = chat.reviewOrigin(rowId, message)
        if (reviewedUnder != null && (origin == null || automation.runtime.options.value != reviewedUnder)) return
        val id = UUID.randomUUID().toString()
        if (!chat.bindRun(rowId, index, message, id)) return
        val accepted = open(LaunchArgs(
            runId = id, automationTask = instruction, background = message.automationBackground,
            expectedProfile = chat.profile.value, inspectApp = message.card.inspectApp,
            origin = origin, reviewedUnder = reviewedUnder,
            automationAutoStart = true,
        ))
        if (!accepted) chat.launchFailed(id)
    }
}
