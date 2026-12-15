package com.ai.phoneagent.ui.settings

import com.ai.phoneagent.ui.components.AriesPageTopBar
import android.app.Activity
import android.content.ContextWrapper
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import com.ai.phoneagent.BuildConfig
import com.ai.phoneagent.preview.PreviewLevel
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
import com.ai.phoneagent.viewmodel.AutomationViewModel
import com.ai.phoneagent.core.designsystem.theme.AriesSettingsSwitchItem
import com.composables.icons.lucide.ArrowLeft
import com.composables.icons.lucide.Lucide
import org.koin.androidx.compose.koinViewModel

/** 自动化偏好设置页：展示任务状态、执行模式与自动确认开关。 */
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
    // 无任务或任务已结束时才允许修改配置
    val editable = task == null || task?.status?.isTerminal == true
    val spacing = dimensionResource(com.ai.phoneagent.core.designsystem.R.dimen.aries_page_padding)
    LaunchedEffect(Unit) { vm.onRefreshStatus() }
    Scaffold(containerColor = Color.Transparent, topBar = {
        AriesPageTopBar(stringResource(R.string.settings_entry_automation_title), onBack)
    }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(spacing), verticalArrangement = Arrangement.spacedBy(spacing)) {
            item { Text(vm.statusSummary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            item { AriesSettingsSwitchItem(headlineText = stringResource(R.string.ui_v2_background_execution), checked = vm.isBackgroundMode, enabled = editable, onCheckedChange = vm::onExecutionModeChange) }
            item { AriesSettingsSwitchItem(headlineText = stringResource(R.string.ui_v2_shizuku_execution), checked = vm.useShizukuInteraction, enabled = editable, onCheckedChange = vm::onShizukuModeChange) }
            val config = options
            if (BuildConfig.ARIES_PREVIEW && config != null) {
                item {
                    AriesSettingsSwitchItem(
                        headlineText = stringResource(R.string.preview_enabled),
                        checked = config.enabled, enabled = editable,
                        onCheckedChange = { vm.runtime.changeOptions(config.copy(enabled = it)) },
                    )
                    Text(stringResource(R.string.preview_explanation), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (config.enabled) {
                    item {
                        Column(Modifier.selectableGroup()) {
                            Text(stringResource(R.string.preview_risk_level), style = MaterialTheme.typography.titleMedium)
                            PreviewLevel.entries.forEach { level ->
                                val (name, note) = when (level) {
                                    PreviewLevel.CAUTIOUS -> R.string.preview_level_cautious to R.string.preview_level_cautious_note
                                    PreviewLevel.BALANCED -> R.string.preview_level_balanced to R.string.preview_level_balanced_note
                                    PreviewLevel.CONVENIENT -> R.string.preview_level_convenient to R.string.preview_level_convenient_note
                                }
                                val selected = config.level == level.name
                                Row(
                                    Modifier.fillMaxWidth().selectable(
                                        selected = selected, enabled = editable, role = Role.RadioButton,
                                        onClick = { vm.runtime.changeOptions(config.copy(level = level.name)) },
                                    ).padding(vertical = spacing / 2),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(spacing),
                                ) {
                                    RadioButton(selected, onClick = null, enabled = editable)
                                    Column {
                                        Text(stringResource(name), style = MaterialTheme.typography.bodyLarge)
                                        Text(stringResource(note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item { AriesSettingsSwitchItem(headlineText = stringResource(R.string.ui_v2_auto_confirmation), checked = vm.autoApprove, enabled = editable, onCheckedChange = vm::onAutoApproveChange) }
            item { Text(stringResource(if (config?.enabled == true) R.string.preview_auto_confirm_note else R.string.ui_v2_auto_confirm_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            item { Button(onClick = onOpenControl, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.automation_console_overview_title)) } }
        }
    }
}
