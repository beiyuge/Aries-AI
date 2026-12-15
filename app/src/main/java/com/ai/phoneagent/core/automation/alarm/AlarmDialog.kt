package com.ai.phoneagent.core.automation.alarm

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import com.ai.phoneagent.R
import java.time.LocalDateTime
import java.time.LocalTime

/** One explicit confirmation for both a complete command and a command with no time. */
@Composable
fun AlarmDialog(request: AlarmRequest, onConfirm: (LocalTime) -> Unit, onDismiss: () -> Unit) {
    var input by rememberSaveable(request) {
        mutableStateOf(request.initialText)
    }
    var reference by remember(request, input) { mutableStateOf(LocalDateTime.now()) }
    var submitted by remember(request) { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val review = AlarmReview(request, input, reference)
    val dismiss = {
        if (!submitted) {
            submitted = true
            onDismiss()
        }
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = {
            Text(stringResource(request.title))
        },
        text = {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                label = { Text(stringResource(R.string.alarm_time_label)) },
                supportingText = { Text(review.description(LocalContext.current)) },
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                singleLine = true,
                isError = review.invalid,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            )
            if (request.initialTime == null) LaunchedEffect(request) { focus.requestFocus() }
        },
        confirmButton = {
            TextButton(
                enabled = review.valid && !submitted,
                onClick = {
                    if (!submitted) {
                        val now = LocalDateTime.now()
                        val time = review.confirmedTime(now)
                        if (time == null) {
                            // Never silently move today's alarm to tomorrow while the dialog is open.
                            reference = now
                        } else {
                            submitted = true
                            onConfirm(time)
                        }
                    }
                },
            ) { Text(stringResource(R.string.alarm_submit)) }
        },
        dismissButton = {
            TextButton(onClick = dismiss, enabled = !submitted) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
