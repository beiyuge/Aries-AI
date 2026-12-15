package com.ai.phoneagent.preview

import androidx.compose.runtime.Composable
import androidx.navigation.NavHostController
import com.ai.phoneagent.ui.automation.TaskScreen

@Composable
fun TaskDestination(navController: NavHostController, runId: String, resultPage: Boolean = false, onStartNextTask: () -> Unit) {
    TaskScreen(navController, runId, resultPage, onStartNextTask)
}
