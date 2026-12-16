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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import com.ai.phoneagent.R

/** Fallback when the home composer is unavailable, e.g. during an external launch. */
@Composable
internal fun AlarmDialog(prompt: AlarmPrompt) {
    val request = prompt.request
    val review = prompt.review
    var submitted by remember(prompt) { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val dismiss: () -> Unit = { if (!submitted) submitted = prompt.dismiss() }
    AlertDialog(
        onDismissRequest = dismiss,
        title = {
            Text(stringResource(request.title))
        },
        text = {
            OutlinedTextField(
                value = review.input,
                onValueChange = { prompt.edit(it) },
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
                onClick = { if (!submitted) submitted = prompt.confirm(review, review.input) },
            ) { Text(stringResource(R.string.alarm_submit)) }
        },
        dismissButton = {
            TextButton(onClick = dismiss, enabled = !submitted) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
