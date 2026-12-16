package com.ai.phoneagent.ui.settings

import com.ai.phoneagent.ui.components.AriesPageTopBar
import android.app.Activity
import android.content.ContextWrapper
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import com.ai.phoneagent.automation.AutomationLevel
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModelStoreOwner
import com.ai.phoneagent.R
import com.ai.phoneagent.core.automation.ReasoningEffort
import com.ai.phoneagent.data.preferences.AppPreferencesRepository
import com.ai.phoneagent.ui.automation.AutomationReasoningControl
import com.ai.phoneagent.viewmodel.AutomationViewModel
import com.ai.phoneagent.core.designsystem.theme.AriesSettingsSwitchItem
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject

/** 自动化偏好设置页：展示自动执行规则、权限状态与确认选项。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutomationPreferencesScreen(onBack: () -> Unit, onOpenControl: () -> Unit) {
    val context = LocalContext.current
    // 向上查找承载的 Activity，作为共享的 ViewModelStoreOwner
    val owner = remember(context) {
        var current = context
        while (current is ContextWrapper && current !is Activity) current = current.baseContext
        current as ViewModelStoreOwner
    }
    val vm: AutomationViewModel = koinViewModel(viewModelStoreOwner = owner)
    val task by vm.taskSnapshot.collectAsState()
    val options by vm.runtime.options.collectAsState()
    val localModel by koinInject<AppPreferencesRepository>().apiUseLocalModelFlow.collectAsState(initial = null)
    // 无任务或任务已结束时才允许修改配置
    val editable = task == null || task?.status?.isTerminal == true
    val spacing = dimensionResource(com.ai.phoneagent.core.designsystem.R.dimen.aries_page_padding)
    var warnFull by remember { mutableStateOf(false) }
    if (warnFull && editable) {
        AlertDialog(
            onDismissRequest = { warnFull = false },
            title = { Text(stringResource(R.string.automation_full_warning_title)) },
            text = { Text(stringResource(R.string.automation_full_warning_body)) },
            confirmButton = {
                TextButton(onClick = {
                    warnFull = false
                    options?.let { vm.runtime.changeOptions(it.copy(level = AutomationLevel.FULL.name)) }
                }) { Text(stringResource(R.string.automation_full_enable)) }
            },
            dismissButton = {
                TextButton(onClick = { warnFull = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
    LaunchedEffect(editable) { if (!editable) warnFull = false }
    LaunchedEffect(Unit) { vm.onRefreshStatus() }
    Scaffold(containerColor = Color.Transparent, topBar = {
        AriesPageTopBar(stringResource(R.string.settings_entry_automation_title), onBack)
    }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(spacing), verticalArrangement = Arrangement.spacedBy(spacing)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(spacing / 2)) {
                    Text(stringResource(R.string.automation_automatic_title), style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(R.string.automation_automatic_note),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(vm.statusSummary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            val config = options
            if (config != null) {
                item {
                    AutomationReasoningControl(
                        effort = ReasoningEffort.from(config.reasoningEffort),
                        localModel = localModel == true,
                        enabled = editable && localModel != null,
                    ) { effort ->
                        vm.runtime.changeOptions(config.copy(reasoningEffort = effort.wire))
                    }
                }
                item {
                    Text(stringResource(R.string.automation_engine_risk_level), style = MaterialTheme.typography.titleMedium)
                }
                items(AutomationLevel.entries.size, key = { AutomationLevel.entries[it].name }) { index ->
                    val level = AutomationLevel.entries[index]
                    val (name, note) = when (level) {
                        AutomationLevel.CAUTIOUS -> R.string.automation_engine_level_cautious to R.string.automation_engine_level_cautious_note
                        AutomationLevel.BALANCED -> R.string.automation_engine_level_balanced to R.string.automation_engine_level_balanced_note
                        AutomationLevel.CONVENIENT -> R.string.automation_engine_level_convenient to R.string.automation_engine_level_convenient_note
                        AutomationLevel.FULL -> R.string.automation_level_full to R.string.automation_level_full_note
                    }
                    val selected = config.level == level.name
                    Row(
                        Modifier.fillMaxWidth().selectable(
                            selected = selected, enabled = editable, role = Role.RadioButton,
                            onClick = {
                                if (level == AutomationLevel.FULL && !selected) warnFull = true
                                else vm.runtime.changeOptions(config.copy(level = level.name))
                            },
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(spacing),
                    ) {
                        RadioButton(selected, onClick = null, enabled = editable)
                        Column {
                            Text(stringResource(name), style = MaterialTheme.typography.bodyLarge)
                            Text(stringResource(note), style = MaterialTheme.typography.bodySmall,
                                color = if (level == AutomationLevel.FULL) MaterialTheme.colorScheme.error
                                    else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            item {
                AriesSettingsSwitchItem(
                    headlineText = stringResource(R.string.ui_v2_auto_confirmation),
                    supportingText = stringResource(R.string.ui_v2_auto_confirm_note),
                    checked = config?.countdown == true,
                    enabled = editable && config != null,
                    onCheckedChange = { checked ->
                        config?.let { vm.runtime.changeOptions(it.copy(countdown = checked)) }
                    },
                )
            }
            item {
                Button(onClick = onOpenControl, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.automation_console_overview_title))
                }
            }
        }
    }
}
