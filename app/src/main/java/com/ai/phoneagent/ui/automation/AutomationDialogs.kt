package com.ai.phoneagent.ui.automation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.ai.phoneagent.core.automation.alarm.AlarmPrompt
import com.ai.phoneagent.home.ConversationSurface

@Composable
internal fun AutomationDialogs(prompt: AlarmPrompt?) {
    if (prompt != null) BackHandler { prompt.dismiss() }
    Box(Modifier.safeDrawingPadding()) { ConversationSurface(prompt) }
}
