package com.ai.phoneagent.ui.automation

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.provider.Settings
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NavHostController
import com.ai.phoneagent.viewmodel.AutomationViewModel
import org.koin.androidx.compose.koinViewModel

@Composable
fun AutomationScreen(
    navController: NavHostController,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val hostActivity = remember(context) { context.findActivity() }
    // ViewModel 作用域限定为 Activity，导航返回时仍存活（智能体在后台继续运行）
    val activityOwner = hostActivity as? androidx.lifecycle.ViewModelStoreOwner
    val viewModel: AutomationViewModel = koinViewModel(
        viewModelStoreOwner = activityOwner ?: LocalViewModelStoreOwner.current!!,
    )
    val task by viewModel.taskSnapshot.collectAsState()
    // 在启动参数可能触发新运行之前，先捕获既有运行。
    var lastObservedRunId by rememberSaveable { mutableStateOf(task?.runId) }

    // 消费 MainActivity intent 分发带来的待处理启动参数
    LaunchedEffect(viewModel) {
        viewModel.pendingLaunches.collect { args ->
            if (args.forceTopOnEntry && args.automationTask.isNullOrBlank()) {
                val restored = viewModel.runtime.restoredTask()
                if (restored != null) {
                    navController.navigate("task/${restored.runId}") {
                        popUpTo("automation") { inclusive = true }
                        launchSingleTop = true
                    }
                    return@collect
                }
            }
            viewModel.consumeLaunchArgs(args)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> viewModel.onResume()
                Lifecycle.Event.ON_STOP -> viewModel.onStop()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(task?.runId) {
        val currentTask = task
        val openDetails = com.ai.phoneagent.navigation.shouldOpenNewTask(lastObservedRunId, currentTask)
        lastObservedRunId = currentTask?.runId
        if (openDetails && currentTask != null && navController.currentDestination?.route == "automation") {
            navController.navigate("task/${currentTask.runId}") {
                popUpTo("automation") { inclusive = true }
                launchSingleTop = true
            }
        }
    }
    val permissionAction = viewModel.shizukuActionLabel
    AutomationControlScreen(
        statusSummary = viewModel.statusSummary,
        accessibilityStatusText = viewModel.accessibilityStatusText,
        shizukuStatusText = viewModel.shizukuStatusText,
        statusTone = viewModel.statusTone(),
        logText = task?.log.orEmpty(),
        shizukuActionLabel = permissionAction,
        onBack = { navController.popBackStack() },
        onOpenAccessibility = {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        },
        onAuthorizeShizuku = { viewModel.authorizeShizukuAndAccessibility(permissionAction) },
        onRefreshStatus = { viewModel.onRefreshStatus() },
        onCopyLog = { viewModel.copyLog() },
        onOpenTask = task?.let { frame ->
            { navController.navigate("task/${frame.runId}") { launchSingleTop = true } }
        },
    )
}

private tailrec fun Context.findActivity(): Activity? {
    return when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
}
