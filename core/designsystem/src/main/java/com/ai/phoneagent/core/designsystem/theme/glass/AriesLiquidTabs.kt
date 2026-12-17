package com.ai.phoneagent.core.designsystem.theme.glass

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer

import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.lerp
import com.ai.phoneagent.core.designsystem.R
import com.ai.phoneagent.core.designsystem.theme.LocalAriesBackdrop
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.Capsule
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

/** 仅顶栏接收横向拖动。页面由宿主选定，玻璃层和滑块共用同一个弹簧位置。 */
@Composable
fun AriesLiquidTabs(
    selectedIndex: Int,
    onSelect: (index: Int) -> Boolean,
    backdrop: Backdrop,
    modifier: Modifier = Modifier,
    tabCount: Int = 3,
    onEdgeHaptic: () -> Unit = {},
    content: @Composable (index: Int) -> Unit,
) {
    val dark = LocalAriesBackdrop.current.dark
    val accent = MaterialTheme.colorScheme.primary
    // 主页导航要“透明液态玻璃”：比通用 Bar 表面更透，让壁纸/内容透上来。
    val containerColor = colorResource(
        if (dark) R.color.aries_nav_surface_dark else R.color.aries_nav_surface_light
    )
    val restTint = colorResource(
        if (dark) R.color.aries_liquid_selected_dark else R.color.aries_liquid_selected_light
    )
    val selectedLensHeight = dimensionResource(R.dimen.aries_liquid_selected_lens_height)
    val selectedLensAmount = dimensionResource(R.dimen.aries_liquid_selected_lens_amount)
    val selectedInnerShadowRadius = dimensionResource(R.dimen.aries_liquid_selected_inner_shadow_radius)
    val inset = dimensionResource(R.dimen.aries_nav_inset_x)
    val barHeight = dimensionResource(R.dimen.aries_nav_height)
    val barBlur = dimensionResource(R.dimen.aries_liquid_blur_bar)
    val barLensHeight = dimensionResource(R.dimen.aries_liquid_lens_bar_height)
    val barLensAmount = dimensionResource(R.dimen.aries_liquid_lens_bar_amount)
    val pressGrow = dimensionResource(R.dimen.aries_liquid_bar_press_grow)
    val shape = remember { Capsule() }

    val tabsBackdrop = rememberLayerBackdrop()
    val combinedBackdrop = rememberCombinedBackdrop(backdrop, tabsBackdrop)

    BoxWithConstraints(modifier, contentAlignment = Alignment.CenterStart) {
        val density = LocalDensity.current
        val tabWidthPx = with(density) { (constraints.maxWidth.toFloat() - inset.toPx() * 2f) / tabCount }
        val insetPx = with(density) { inset.toPx() }
        val scope = rememberCoroutineScope()
        val offsetAnimation = remember { Animatable(0f) }
        val panelOffset by remember(density, constraints.maxWidth) {
            derivedStateOf {
                val fraction = (offsetAnimation.value / constraints.maxWidth).fastCoerceIn(-1f, 1f)
                with(density) { 4.dp.toPx() * fraction.sign * EaseOut.transform(abs(fraction)) }
            }
        }

        val currentOnSelect by rememberUpdatedState(onSelect)
        val currentSettledIndex by rememberUpdatedState(selectedIndex)
        val currentHaptic by rememberUpdatedState(onEdgeHaptic)
        var edgeHit by remember { mutableIntStateOf(0) }
        val drag = remember(scope, tabCount, tabWidthPx) {
            AriesTabDragAnimation(
                animationScope = scope,
                initialValue = selectedIndex.toFloat(),
                valueRange = 0f..(tabCount - 1).toFloat(),
                visibilityThreshold = 0.001f,
                initialScale = 1f,
                pressedScale = 78f / 56f,
                onDragStopped = { settled ->
                    edgeHit = 0
                    scope.launch { offsetAnimation.animateTo(0f, spring(1f, 300f, 0.5f)) }
                    val target = settled?.takeIf { it != currentSettledIndex && currentOnSelect(it) }
                    commitTo(target ?: currentSettledIndex)
                },
                onDrag = { _, dragAmount ->
                    dragBy(dragAmount.x / tabWidthPx)
                    scope.launch { offsetAnimation.snapTo(offsetAnimation.value + dragAmount.x) }
                    val edge = when {
                        targetValue <= 0f -> -1
                        targetValue >= tabCount - 1 -> 1
                        else -> 0
                    }
                    if (dragAmount.x != 0f && edge != 0 && edge != edgeHit) currentHaptic()
                    edgeHit = edge
                },
            )
        }

        LaunchedEffect(drag, selectedIndex) {
            if (drag.committedTargetIndex != selectedIndex) drag.commitTo(selectedIndex)
        }

        val press = rememberAriesPressState(
            position = { size, _ ->
                Offset(
                    x = insetPx + (drag.value + 0.5f) * tabWidthPx + panelOffset,
                    y = size.height / 2f,
                )
            }
        )
        // UI 测试钩子：每帧把滑块状态写给读取器（仅测试提供 Local 时存在）。
        val tabsStateReader = LocalAriesLiquidTabsStateReader.current
        if (tabsStateReader != null) {
            LaunchedEffect(drag, tabsStateReader) {
                while (true) {
                    withFrameNanos { }
                    tabsStateReader.sliderPosition = drag.value
                    tabsStateReader.retargetVelocity = drag.lastRetargetVelocity
                }
            }
        }

        // 1) 胶囊容器 + 可见内容（对齐参考 LiquidBottomTabs:161-188 的单层结构）：
        //    内容直接画在玻璃层里，表面色 40% alpha 盖在上面，内容仍透出可读。
        // 参考实现只放大供滑块采样的透明副本，可见页签本身保持 1x。
        CompositionLocalProvider(LocalAriesTabScale provides { 1f }) {
            Row(
                Modifier
                    .graphicsLayer { translationX = panelOffset }
                    .drawBackdrop(
                        backdrop = backdrop,
                        shape = { shape },
                        effects = {
                            vibrancy()
                            blur(barBlur.toPx())
                            lens(barLensHeight.toPx(), barLensAmount.toPx())
                        },
                        layerBlock = {
                            val scale = lerp(1f, 1f + pressGrow.toPx() / size.width, drag.pressProgress)
                            scaleX = scale
                            scaleY = scale
                        },
                        onDrawSurface = {
                            // onDrawSurface 不带 shape 裁剪，必须自己 clipPath 再画表面色。
                            clipPath(ariesShapePath(shape)) { drawRect(containerColor) }
                        },
                    )
                    // 容器的按压高光按胶囊裁剪，避免直角矩形亮块。
                    .clip(shape)
                    .then(press.highlightModifier(shape))
                    .height(barHeight)
                    .fillMaxWidth()
                    .padding(inset),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(tabCount) { index ->
                    TabSlot(
                        onClick = {
                            if (currentOnSelect(index) && index != drag.committedTargetIndex) {
                                drag.commitTo(index)
                            }
                        },
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    ) {
                        content(index)
                    }
                }
            }
        }
        CompositionLocalProvider(LocalAriesTabScale provides {
            lerp(1f, 1.2f, drag.pressProgress)
        }) {
            Row(
                Modifier
                    .clearAndSetSemantics {}
                    .alpha(0f)
                    .layerBackdrop(tabsBackdrop)
                    .graphicsLayer { translationX = panelOffset }
                    .drawBackdrop(
                        backdrop = backdrop,
                        shape = { shape },
                        effects = {
                            val p = drag.pressProgress
                            vibrancy()
                            blur(barBlur.toPx())
                            lens(barLensHeight.toPx() * p, barLensAmount.toPx() * p)
                        },
                        highlight = { Highlight.Default.copy(alpha = drag.pressProgress) },
                        onDrawSurface = {
                            // onDrawSurface 不带 shape 裁剪，必须自己 clipPath 再画表面色。
                            clipPath(ariesShapePath(shape)) { drawRect(containerColor) }
                        },
                    )
                    .height(barHeight - inset * 2)
                    .fillMaxWidth()
                    .padding(horizontal = inset)
                    .graphicsLayer(colorFilter = ColorFilter.tint(accent)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(tabCount) { index ->
                    Box(Modifier.weight(1f).fillMaxHeight()) { content(index) }
                }
            }
        }

        // 3) 选中滑块（玻璃折射层，位于可见内容之上，对齐参考 LiquidBottomTabs:231-286 的层级）：
        //    静止时 highlight/shadow/lens 全为 0，只剩 10% tint；按压/拖动时 lens 全量
        //    折射副本层，不透明采样盖住下方真实文字，避免双层文字叠加。
        Box(
            Modifier
                .padding(horizontal = inset)
                .graphicsLayer { translationX = drag.value * tabWidthPx + panelOffset }
                .testTag(AriesLiquidTabSliderTestTag)
                // 手势直接挂在滑块层上，与参考 LiquidBottomTabs:239-240 一致。
                .then(press.gestureModifier)
                .then(drag.modifier)
                .drawBackdrop(
                    backdrop = combinedBackdrop,
                    shape = { shape },
                    effects = {
                        // 对齐参考 LiquidBottomTabs:244-250：lens 随按压进度从 0 增到
                        // 10/14dp 全量并常开色散；静止时无折射，仅剩 10% tint。
                        val p = drag.pressProgress
                        lens(
                            selectedLensHeight.toPx() * p,
                            selectedLensAmount.toPx() * p,
                            chromaticAberration = true,
                        )
                    },
                    highlight = {
                        Highlight.Default.copy(alpha = drag.pressProgress)
                    },
                    shadow = { Shadow(alpha = drag.pressProgress) },
                    innerShadow = {
                        InnerShadow(
                            radius = selectedInnerShadowRadius * drag.pressProgress,
                            alpha = drag.pressProgress,
                        )
                    },
                    layerBlock = {
                        scaleX = drag.scaleX
                        scaleY = drag.scaleY
                        val velocity = drag.velocity / 10f
                        scaleX /= 1f - (velocity * 0.75f).fastCoerceIn(-0.2f, 0.2f)
                        scaleY *= 1f - (velocity * 0.25f).fastCoerceIn(-0.2f, 0.2f)
                    },
                    onDrawSurface = {
                        // 滑块表面色同样要按胶囊裁剪（按压缩放 1.39x 时会泄出矩形）。
                        // 对齐参考 LiquidBottomTabs:274-281：静止 tint 10%，按压时淡出。
                        clipPath(ariesShapePath(Capsule())) {
                            drawRect(restTint, alpha = 1f - drag.pressProgress)
                            drawRect(Color.Black.copy(alpha = 0.03f * drag.pressProgress))
                        }
                    },
                )
                .height(barHeight - inset * 2)
                .fillMaxWidth(1f / tabCount),
        )
    }
}

/** 可见 tab 槽位：点击 + 按压放大。 */
@Composable
private fun TabSlot(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val scale = LocalAriesTabScale.current
    Box(
        modifier
            .graphicsLayer {
                val s = scale()
                scaleX = s
                scaleY = s
            }
            .clip(Capsule())
            .clickable(
                interactionSource = null,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/** 文字/图标的按压放大比例，由 [AriesLiquidTabs] 提供。 */
val LocalAriesTabScale = staticCompositionLocalOf { { 1f } }

/** UI 测试钩子：选中滑块节点的 testTag（供手势注入定位）。 */
const val AriesLiquidTabSliderTestTag = "aries_liquid_tab_slider"

/**
 * UI 测试钩子：[AriesLiquidTabs] 的实时状态读取器。
 * 通过 [LocalAriesLiquidTabsStateReader] 提供时，组件每帧写出滑块位置与改点
 * 继承速度，供 Robolectric 合成测试在 mainClock 推帧后读取。语义属性无法保证
 * 逐帧刷新，故测试数据走此通道；生产代码不提供该 Local，零开销。
 */
class AriesLiquidTabsStateReader internal constructor() {
    /** 滑块当前绘制位置（页签单位，支持小数）。 */
    var sliderPosition: Float = 0f
        internal set

    /** 最近一次改点（retarget）继承的飞行速度（页签/秒）。 */
    var retargetVelocity: Float = 0f
        internal set
}

/** UI 测试钩子：提供 [AriesLiquidTabsStateReader] 以逐帧收集滑块状态。 */
val LocalAriesLiquidTabsStateReader = staticCompositionLocalOf<AriesLiquidTabsStateReader?> { null }
