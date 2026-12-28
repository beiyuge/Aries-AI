package com.ai.phoneagent.ui.home

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import com.ai.phoneagent.R
import com.ai.phoneagent.core.designsystem.R as DesignR
import com.ai.phoneagent.core.designsystem.theme.LocalAriesBackdrop
import com.ai.phoneagent.core.designsystem.theme.glass.AriesLiquidTabs
import com.ai.phoneagent.core.designsystem.theme.glass.LocalAriesGlassBackdrop
import com.ai.phoneagent.navigation.HomeBackAction
import com.ai.phoneagent.navigation.homeBackAction
import com.composables.icons.lucide.History
import com.composables.icons.lucide.House
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Settings
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop

/** Only the native tab strip handles horizontal gestures. The body remains
 * one full-size Flutter view, including while the keyboard or a subpage opens. */
@Composable
fun HomeScreen(
    selectedPage: Int = 1,
    onPageSelected: (Int) -> Boolean,
    settingsAtRoot: Boolean = true,
    composerModal: Boolean = false,
    content: @Composable (topInset: Double) -> Unit,
) {
    val spacing = dimensionResource(DesignR.dimen.m3t_spacing_sm)
    val navWidth = dimensionResource(DesignR.dimen.aries_nav_width)
    val navHeight = dimensionResource(DesignR.dimen.aries_nav_height)
    val hapticContext = LocalContext.current
    val status = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navRegion = status + spacing * 2 + navHeight
    val navVisible = !composerModal && (selectedPage != 2 || settingsAtRoot)
    val contentBackdrop = rememberLayerBackdrop()
    val navBackdrop = rememberCombinedBackdrop(LocalAriesGlassBackdrop.current, contentBackdrop)
    BackHandler(enabled = homeBackAction(selectedPage, settingsAtRoot) == HomeBackAction.HOME) {
        onPageSelected(1)
    }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().layerBackdrop(contentBackdrop)) {
            val colors = MaterialTheme.colorScheme
            val fade = LocalAriesBackdrop.current.composerScrim(colors)
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .height(dimensionResource(R.dimen.m3t_home_bottom_fade_height) * 2)
                .background(Brush.verticalGradient(colorStops = arrayOf(
                    0f to fade.copy(alpha = 0f), 0.22f to fade.copy(alpha = 0.32f),
                    0.45f to fade.copy(alpha = 0.72f), 0.68f to fade.copy(alpha = 0.93f),
                    1f to colors.background,
                ))))
            content(navRegion.value.toDouble())
        }
        AnimatedVisibility(
            visible = navVisible,
            enter = fadeIn() + slideInVertically { -it / 2 },
            exit = fadeOut() + slideOutVertically { -it / 2 },
        ) {
            BoxWithConstraints(
                Modifier.fillMaxWidth().statusBarsPadding().padding(vertical = spacing),
                contentAlignment = Alignment.Center,
            ) {
                val width = minOf(navWidth, maxWidth - dimensionResource(DesignR.dimen.aries_touch_target) * 2)
                AriesLiquidTabs(
                    selectedIndex = selectedPage,
                    onSelect = { page ->
                        val accepted = navVisible && page != selectedPage && onPageSelected(page)
                        if (accepted) hapticTick(hapticContext)
                        accepted
                    },
                    backdrop = navBackdrop,
                    modifier = Modifier.width(width),
                    onEdgeHaptic = { hapticTick(hapticContext) },
                ) { index -> HomeNavTab(index, selectedPage == index) }
            }
        }
    }
}

/** 顶部胶囊导航的单个页签内容（跨三层复用：可见层、折射副本层）。 */
@Composable
private fun HomeNavTab(index: Int, selected: Boolean) {
    val icon = when (index) {
        0 -> Lucide.History
        1 -> Lucide.House
        else -> Lucide.Settings
    }
    val label = stringResource(
        when (index) {
            0 -> R.string.ui_v2_history
            1 -> R.string.ui_v2_home
            else -> R.string.drawer_settings
        }
    )
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxSize()
            // 对齐参考：可见层保持 1x，仅折射副本层由 CompositionLocal 放大；
            // 这里不能再乘一次，否则副本图标会被放大 1.2×1.2。
            .semantics { this.selected = selected },
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            icon,
            contentDescription = null,
            modifier = Modifier.size(dimensionResource(DesignR.dimen.aries_nav_icon)),
            tint = if (selected) colors.primary else colors.onSurfaceVariant,
        )
        Text(
            label,
            Modifier.padding(start = dimensionResource(DesignR.dimen.m3t_spacing_xxxs)),
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = with(LocalDensity.current) {
                    dimensionResource(DesignR.dimen.aries_nav_text).toSp()
                },
            ),
            color = if (selected) colors.onSurface else colors.onSurfaceVariant,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

private fun hapticTick(context: Context) {
    val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    } ?: return
    runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createOneShot(30, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(30)
        }
    }
}
