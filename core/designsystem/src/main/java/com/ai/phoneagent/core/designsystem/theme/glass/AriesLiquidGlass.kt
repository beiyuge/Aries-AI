package com.ai.phoneagent.core.designsystem.theme.glass

import android.annotation.SuppressLint
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.util.fastCoerceIn
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.RuntimeShader
import com.kyant.backdrop.asComposeShader
import com.kyant.backdrop.backdrops.emptyBackdrop
import com.kyant.backdrop.isRuntimeShaderSupported
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 当前窗口背景录制层。
 *
 * 液态玻璃的所有折射、模糊与增艳都基于这一层真实像素，而不是绘制时伪造的渐变边缘。
 * 由 [com.ai.phoneagent.core.designsystem.theme.AriesBackdrop] 在主题根部提供；
 * 页面希望内容从玻璃下方穿过时，可额外录制一层内容 backdrop 后与主题 backdrop 组合。
 */
val LocalAriesGlassBackdrop = staticCompositionLocalOf<Backdrop> { emptyBackdrop() }

/** DrawScope 内按 shape 构建 Path（Outline → Path），用于 onDrawSurface 裁剪与描边。 */
internal fun DrawScope.ariesShapePath(shape: Shape): Path {
    val path = Path()
    when (val outline = shape.createOutline(size, layoutDirection, this)) {
        is Outline.Rectangle -> path.addRect(outline.rect)
        is Outline.Rounded -> path.addRoundRect(outline.roundRect)
        is Outline.Generic -> path.addPath(outline.path)
    }
    return path
}

/** 首页浮动导航的高光跟随选中页签。 */
internal class AriesPressState(
    private val scope: CoroutineScope,
    private val positionProvider: (size: Size, offset: Offset) -> Offset,
) {

    private val pressProgressAnimation = Animatable(0f, 0.001f)
    private val positionAnimation = Animatable(Offset.Zero, Offset.VectorConverter, Offset.VisibilityThreshold)

    private var startPosition = Offset.Zero

    private val shader: RuntimeShader? =
        if (isRuntimeShaderSupported()) {
            RuntimeShader(
                """
uniform float2 size;
layout(color) uniform half4 color;
uniform float radius;
uniform float2 position;

half4 main(float2 coord) {
    float dist = distance(coord, position);
    float intensity = smoothstep(radius, radius * 0.5, dist);
    return color * intensity;
}"""
            )
        } else {
            null
        }

    /**
     * 绘制层：先按 shape 裁剪叠加高光，再绘制内容，保证图标文字始终在最上层。
     * 依赖本实例的按压进度/着色器状态，无法改为 Modifier 扩展函数。
     */
    @SuppressLint("ModifierFactoryExtensionFunction")
    fun highlightModifier(shape: Shape): Modifier = Modifier.drawWithContent {
        val highlight = Color.White
        val progress = pressProgressAnimation.value
        // 高光自带 shape 裁剪：drawRect(BlendMode.Plus) 在透明角落会留下白色矩形，
        // 必须把高光约束进玻璃形状的 Path 内。
        val clipPath = ariesShapePath(shape)
        if (progress > 0f) {
            val shader = shader
            if (shader != null) {
                drawPath(clipPath, highlight.copy(alpha = 0.08f * progress), blendMode = BlendMode.Plus)
                shader.apply {
                    val position = positionProvider(size, positionAnimation.value)
                    setFloatUniform("size", size.width, size.height)
                    setColorUniform("color", highlight.copy(alpha = 0.15f * progress))
                    setFloatUniform("radius", size.minDimension * 1.5f)
                    setFloatUniform(
                        "position",
                        position.x.fastCoerceIn(0f, size.width),
                        position.y.fastCoerceIn(0f, size.height),
                    )
                }
                drawPath(clipPath, ShaderBrush(shader.asComposeShader()), blendMode = BlendMode.Plus)
            } else {
                // API 31/32 没有 AGSL：退化为整体白色渐显。
                drawPath(clipPath, highlight.copy(alpha = 0.25f * progress), blendMode = BlendMode.Plus)
            }
        }
        drawContent()
    }

    /** 手势层：不消费事件，因此不会影响原有的 clickable / draggable。 */
    val gestureModifier: Modifier = Modifier.pointerInput(scope) {
        inspectDragGestures(
            onDragStart = { down ->
                startPosition = down.position
                scope.launch {
                    launch { pressProgressAnimation.animateTo(1f, PressSpring) }
                    launch { positionAnimation.snapTo(startPosition) }
                }
            },
            onDragEnd = { release() },
            onDragCancel = { release() },
        ) { change, _ ->
            scope.launch { positionAnimation.snapTo(change.position) }
        }
    }

    private fun release() {
        scope.launch {
            launch { pressProgressAnimation.animateTo(0f, PressSpring) }
            launch { positionAnimation.animateTo(startPosition, PositionSpring) }
        }
    }

    private companion object {
        val PressSpring = spring<Float>(0.5f, 300f, 0.001f)
        val PositionSpring = spring(0.5f, 300f, Offset.VisibilityThreshold)
    }
}

@Composable
internal fun rememberAriesPressState(
    position: (size: Size, offset: Offset) -> Offset = { _, offset -> offset },
): AriesPressState {
    val scope = rememberCoroutineScope()
    val currentPosition = rememberUpdatedState(position)
    return remember(scope) {
        AriesPressState(scope) { size, offset -> currentPosition.value(size, offset) }
    }
}
