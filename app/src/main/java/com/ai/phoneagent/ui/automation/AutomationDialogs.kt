package com.ai.phoneagent.ui.automation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import com.ai.phoneagent.core.automation.alarm.AlarmDialog
import com.ai.phoneagent.core.automation.alarm.AlarmPrompt

@Composable
internal fun AutomationDialogs(prompt: AlarmPrompt?) {
    if (prompt != null) key(prompt.id) {
        AlarmDialog(prompt.request, onConfirm = { prompt.answer(it) }, onDismiss = { prompt.dismiss() })
    }
}
