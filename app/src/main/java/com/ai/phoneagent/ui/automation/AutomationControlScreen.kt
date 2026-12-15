package com.ai.phoneagent.ui.automation

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.ai.phoneagent.R
import com.ai.phoneagent.core.designsystem.theme.AriesGlassButton
import com.ai.phoneagent.core.designsystem.theme.AriesGlassCard
import com.ai.phoneagent.core.designsystem.theme.AriesGlassIconButton
import com.ai.phoneagent.core.designsystem.theme.ariesGlass
import com.ai.phoneagent.ui.components.AriesPageTopBar
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.RefreshCw

enum class AutomationStatusTone {
    Ready,
    Partial,
    Inactive,
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AutomationControlScreen(
    statusSummary: String,
    accessibilityStatusText: String,
    shizukuStatusText: String,
    statusTone: AutomationStatusTone,
    logText: String,
    @StringRes shizukuActionLabel: Int?,
    onBack: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onAuthorizeShizuku: () -> Unit,
    onRefreshStatus: () -> Unit,
    onCopyLog: () -> Unit,
    onOpenTask: (() -> Unit)? = null,
) {
    val spacingXs = dimensionResource(com.ai.phoneagent.core.designsystem.R.dimen.m3t_spacing_xs)
    val spacingSm = dimensionResource(com.ai.phoneagent.core.designsystem.R.dimen.m3t_spacing_sm)
    val spacingMd = dimensionResource(com.ai.phoneagent.core.designsystem.R.dimen.m3t_spacing_md)

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = Color.Transparent,
        topBar = {
            AriesPageTopBar(stringResource(R.string.automation_console_overview_title), onBack) {
                // 顶栏动作按钮：与返回按钮一致的圆形液态玻璃。
                AriesGlassIconButton(onClick = onRefreshStatus) {
                    Icon(Lucide.RefreshCw, stringResource(R.string.automation_refresh_status))
                }
            }
        },
    ) { innerPadding ->
        BoxWithConstraints(
            Modifier.fillMaxSize().padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .padding(dimensionResource(com.ai.phoneagent.core.designsystem.R.dimen.aries_page_padding)),
        ) {
            // 设置项在窄屏或大字体下换行时，预留可读的日志空间。
            val reservedLogHeight = minOf(
                dimensionResource(com.ai.phoneagent.core.designsystem.R.dimen.aries_log_panel_min_height),
                maxHeight * .45f,
            )
            val configurationMaxHeight = (maxHeight - reservedLogHeight - spacingMd)
                .coerceAtLeast(maxHeight * .2f)
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(spacingMd)) {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = configurationMaxHeight),
                    contentPadding = PaddingValues(spacingXs),
                    verticalArrangement = Arrangement.spacedBy(spacingMd),
                ) {
                    if (onOpenTask != null) item {
                        TextButton(onClick = onOpenTask, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.automation_engine_open_task))
                        }
                    }
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(spacingXs)) {
                            Text(
                                stringResource(R.string.automation_automatic_title),
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                stringResource(R.string.automation_automatic_note),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    item {
                        AriesGlassCard(Modifier.fillMaxWidth()) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    stringResource(R.string.automation_console_runtime_title),
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                AutomationStatusBadge(statusTone)
                            }
                            Text(statusSummary, style = MaterialTheme.typography.bodyMedium)
                            Text(accessibilityStatusText, style = MaterialTheme.typography.bodySmall)
                            Text(shizukuStatusText, style = MaterialTheme.typography.bodySmall)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(spacingSm)) {
                                AriesGlassButton(onClick = onOpenAccessibility) {
                                    Text(stringResource(R.string.automation_open_accessibility))
                                }
                                if (shizukuActionLabel != null) {
                                    AriesGlassButton(onClick = onAuthorizeShizuku) {
                                        Text(stringResource(shizukuActionLabel))
                                    }
                                }
                            }
                        }
                    }
                }
                AutomationLogPanel(logText, onCopyLog, Modifier.fillMaxWidth().weight(1f))
            }
        }
    }
}

@Composable
private fun AutomationLogPanel(logText: String, onCopyLog: () -> Unit, modifier: Modifier = Modifier) {
    val spacingSm = dimensionResource(com.ai.phoneagent.core.designsystem.R.dimen.m3t_spacing_sm)
    val shape = RoundedCornerShape(dimensionResource(com.ai.phoneagent.core.designsystem.R.dimen.aries_card_radius))
    // Material B：日志内容面板（滚动内容，静态玻璃）。
    Surface(modifier = modifier.ariesGlass(shape), shape = shape, color = Color.Transparent) {
        Column(Modifier.fillMaxSize().padding(dimensionResource(com.ai.phoneagent.core.designsystem.R.dimen.aries_setting_padding))) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacingSm)) {
                Text(stringResource(R.string.ui_v2_logs), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = onCopyLog, enabled = logText.isNotBlank()) {
                    Text(stringResource(R.string.ui_v2_copy_logs))
                }
            }
            Box(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) {
                if (logText.isBlank()) {
                    Text(stringResource(R.string.ui_v2_no_logs), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = spacingSm))
                } else {
                    SelectionContainer { Text(logText, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
}

@Composable
private fun AutomationStatusBadge(tone: AutomationStatusTone) {
    val contentColor = when (tone) {
        AutomationStatusTone.Ready -> MaterialTheme.colorScheme.primary
        AutomationStatusTone.Partial -> MaterialTheme.colorScheme.tertiary
        AutomationStatusTone.Inactive -> MaterialTheme.colorScheme.error
    }
    val spacingXs = dimensionResource(com.ai.phoneagent.core.designsystem.R.dimen.m3t_spacing_xs)
    val spacingSm = dimensionResource(com.ai.phoneagent.core.designsystem.R.dimen.m3t_spacing_sm)

    Surface(
        color = Color.Transparent,
        shape = MaterialTheme.shapes.large,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = spacingSm, vertical = spacingXs),
            horizontalArrangement = Arrangement.spacedBy(spacingSm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(dimensionResource(com.ai.phoneagent.core.designsystem.R.dimen.m3t_automation_status_dot))
                        .background(contentColor, MaterialTheme.shapes.small),
            )
            Text(
                text = tone.badgeText(),
                style = MaterialTheme.typography.labelLarge,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AutomationStatusTone.badgeText(): String =
    when (this) {
        AutomationStatusTone.Ready -> stringResource(R.string.perm_sheet_status_ready)
        AutomationStatusTone.Partial -> stringResource(R.string.ui_v2_setup_incomplete)
        AutomationStatusTone.Inactive -> stringResource(R.string.ui_v2_not_connected)
    }
