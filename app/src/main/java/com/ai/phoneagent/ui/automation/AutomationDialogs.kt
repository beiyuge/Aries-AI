package com.ai.phoneagent.ui.automation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import com.ai.phoneagent.core.automation.alarm.AlarmPrompt
import com.ai.phoneagent.home.ConversationSurface

@Composable
internal fun AutomationDialogs(prompt: AlarmPrompt?) {
    // A detached input overlay can return focus while the standalone Flutter engine is
    // starting. Let Android finish the focus event before mounting this prompt. Once
    // mounted, keep its editor and dismissal receipt across later focus changes.
    var ready by remember(prompt) { mutableStateOf(false) }
    if (prompt != null) {
        BackHandler { prompt.dismiss() }
        val window = LocalWindowInfo.current
        if (!ready && window.isWindowFocused) {
            LaunchedEffect(prompt) {
                withFrameNanos { ready = window.isWindowFocused }
            }
        }
    }
    Box(Modifier.safeDrawingPadding()) { ConversationSurface(if (ready) prompt else null) }
}
