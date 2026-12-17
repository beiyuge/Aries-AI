package com.ai.phoneagent.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.navigation.NavType
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.navArgument
import com.ai.phoneagent.ui.onboarding.OnboardingRoute
import com.ai.phoneagent.ui.settings.SettingsRoute
import com.ai.phoneagent.ui.settings.AboutRoute
import com.ai.phoneagent.ui.settings.LicensesScreen
import com.ai.phoneagent.ui.settings.PermissionGuideScreen
import com.ai.phoneagent.ui.settings.UserAgreementScreen
import com.ai.phoneagent.ui.updates.UpdateHistoryScreen

/**
 * 应用主导航图。
 *
 * @param homeContent 首页内容（由调用方注入，避免导航层依赖具体首页实现）。
 * @param onStartNextTask 在任务详情页触发「开始下一个任务」的回调。
 */
@Composable
fun AriesNavGraph(
    navController: NavHostController,
    homeContent: @Composable () -> Unit,
    onStartNextTask: () -> Unit,
) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    var isRoutePopInFlight by remember(currentRoute) { mutableStateOf(false) }

    // 非首页且无正在进行的出栈时才拦截返回键，防止重复出栈。
    BackHandler(enabled = currentRoute != null && currentRoute != Routes.Home.route && !isRoutePopInFlight) {
        isRoutePopInFlight = true
        if (!navController.popBackStack()) {
            isRoutePopInFlight = false
        }
    }

    NavHost(
        navController = navController,
        startDestination = Routes.Home.route,
        enterTransition = { fadeIn(tween(250, 40)) + slideInHorizontally(tween(360, easing = FastOutSlowInEasing)) { it / 12 } },
        exitTransition = { fadeOut(tween(180)) + slideOutHorizontally(tween(300, easing = FastOutSlowInEasing)) { -it / 16 } },
        popEnterTransition = { fadeIn(tween(220, 30)) + slideInHorizontally(tween(300, easing = FastOutSlowInEasing)) { -it / 16 } },
        popExitTransition = { fadeOut(tween(160)) + slideOutHorizontally(tween(260, easing = FastOutSlowInEasing)) { it / 12 } },
    ) {
        composable(Routes.Home.route) { homeContent() }
        composable(Routes.Settings.route) { SettingsRoute(navController = navController) }
        composable(Routes.About.route) { AboutRoute(navController = navController) }
        composable("task/{runId}", arguments = listOf(navArgument("runId") { type = NavType.StringType })) { entry ->
            com.ai.phoneagent.automation.TaskDestination(navController, entry.arguments?.getString("runId").orEmpty(), onStartNextTask = onStartNextTask)
        }
        composable("task/{runId}/result", arguments = listOf(navArgument("runId") { type = NavType.StringType })) { entry ->
            com.ai.phoneagent.automation.TaskDestination(navController, entry.arguments?.getString("runId").orEmpty(), true, onStartNextTask)
        }
        composable(Routes.UpdateHistory.route) { UpdateHistoryScreen(navController = navController) }
        composable(Routes.PermissionGuide.route) { PermissionGuideScreen(navController = navController) }
        composable(Routes.UserAgreement.route) { UserAgreementScreen(navController = navController) }
        composable(Routes.Licenses.route) { LicensesScreen(navController = navController) }
        composable(Routes.Onboarding.route) {
            OnboardingRoute(
                navController = navController,
                flow = null,
            )
        }
        composable(
            route = Routes.Onboarding.routeWithOptionalFlow,
            arguments =
                listOf(
                    navArgument(Routes.Onboarding.FLOW_ARG) {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = Routes.Onboarding.FLOW_ONBOARDING
                    },
                ),
        ) { entry ->
            OnboardingRoute(
                navController = navController,
                flow = entry.arguments?.getString(Routes.Onboarding.FLOW_ARG),
            )
        }
    }
}
