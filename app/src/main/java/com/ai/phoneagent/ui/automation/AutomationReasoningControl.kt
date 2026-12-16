package com.ai.phoneagent.ui.automation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import com.ai.phoneagent.R
import com.ai.phoneagent.core.automation.ReasoningEffort
import com.ai.phoneagent.core.designsystem.R as DesignR
import com.ai.phoneagent.core.designsystem.theme.AriesSettingsValueItem

@Composable
internal fun AutomationReasoningControl(
    effort: ReasoningEffort,
    localModel: Boolean,
    enabled: Boolean,
    compact: Boolean = false,
    onChange: (ReasoningEffort) -> Unit,
) {
    val editable = enabled && !localModel
    // Some light palettes use a pale primary accent on the input bar gradient.
    val textColors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant)
    var expanded by rememberSaveable(editable) { mutableStateOf(false) }
    val title = stringResource(R.string.automation_reasoning_title)
    val label = stringResource(if (localModel) R.string.automation_reasoning_unavailable else effort.label())
    val note = stringResource(if (localModel) R.string.automation_reasoning_local else R.string.automation_reasoning_note)
    if (compact) {
        val description = if (localModel) note else stringResource(R.string.automation_reasoning_description, label)
        TextButton(
            onClick = { expanded = true },
            enabled = editable,
            colors = textColors,
            modifier = Modifier.semantics { contentDescription = description },
            contentPadding = PaddingValues(horizontal = dimensionResource(DesignR.dimen.m3t_spacing_xs)),
        ) {
            Text(stringResource(R.string.automation_reasoning_button, label), style = MaterialTheme.typography.labelSmall)
        }
    } else {
        AriesSettingsValueItem(
            headlineText = title,
            supportingText = note,
            value = label,
            modifier = Modifier.semantics {
                role = Role.Button
                if (!editable) disabled()
            },
            onClick = if (editable) ({ expanded = true }) else null,
        )
    }
    if (expanded && editable) {
        AlertDialog(
            onDismissRequest = { expanded = false },
            title = { Text(title) },
            text = {
                val spacing = dimensionResource(DesignR.dimen.m3t_spacing_sm)
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(spacing)) {
                    Text(note)
                    Column(Modifier.selectableGroup()) {
                        ReasoningEffort.entries.forEach { option ->
                            val selected = option == effort
                            Row(
                                Modifier.fillMaxWidth()
                                    .heightIn(min = dimensionResource(DesignR.dimen.m3t_compact_button_height))
                                    .selectable(selected, role = Role.RadioButton, onClick = {
                                        expanded = false
                                        if (!selected) onChange(option)
                                    }),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(spacing),
                            ) {
                                RadioButton(
                                    selected = selected,
                                    onClick = null,
                                    colors = RadioButtonDefaults.colors(selectedColor = MaterialTheme.colorScheme.onSurface),
                                )
                                Text(stringResource(option.label()))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { expanded = false }, colors = textColors) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

private fun ReasoningEffort.label() = when (this) {
    ReasoningEffort.DEFAULT -> R.string.automation_reasoning_default
    ReasoningEffort.NONE -> R.string.automation_reasoning_none
    ReasoningEffort.LOW -> R.string.automation_reasoning_low
    ReasoningEffort.MEDIUM -> R.string.automation_reasoning_medium
    ReasoningEffort.HIGH -> R.string.automation_reasoning_high
}
