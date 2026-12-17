package com.ai.phoneagent.core.designsystem.theme.glass

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.util.fastFirstOrNull
import androidx.compose.ui.util.fastRoundToInt
import androidx.compose.ui.util.fastCoerceIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 与参考实现一致的手势观察器：只观察按下/移动/抬起，不消费事件，
 * 与页签的点击区共享事件。
 */
internal suspend fun PointerInputScope.inspectDragGestures(
    onDragStart: (down: PointerInputChange) -> Unit = {},
    onDragEnd: (change: PointerInputChange) -> Unit = {},
    onDragCancel: () -> Unit = {},
    onDrag: (change: PointerInputChange, dragAmount: Offset) -> Unit,
) {
    awaitEachGesture {
        val initialDown = awaitFirstDown(false, PointerEventPass.Initial)
        val down = awaitFirstDown(false)
        val drag = initialDown

        onDragStart(down)
        onDrag(drag, Offset.Zero)
        val upEvent = drag(
            pointerId = drag.id,
            onDrag = { onDrag(it, it.positionChange()) },
        )
        if (upEvent == null) onDragCancel() else onDragEnd(upEvent)
    }
}

private suspend inline fun AwaitPointerEventScope.drag(
    pointerId: PointerId,
    onDrag: (PointerInputChange) -> Unit,
): PointerInputChange? {
    val isPointerUp = currentEvent.changes.fastFirstOrNull { it.id == pointerId }?.pressed != true
    if (isPointerUp) return null

    var pointer = pointerId
    while (true) {
        val change = awaitDragOrUp(pointer) ?: return null
        if (change.isConsumed) return null
        if (change.changedToUpIgnoreConsumed()) return change

        onDrag(change)
        pointer = change.id
    }
}

private suspend inline fun AwaitPointerEventScope.awaitDragOrUp(pointerId: PointerId): PointerInputChange? {
    var pointer = pointerId
    while (true) {
        val event = awaitPointerEvent()
        val dragEvent = event.changes.fastFirstOrNull { it.id == pointer } ?: return null
        if (dragEvent.changedToUpIgnoreConsumed()) {
            val otherDown = event.changes.fastFirstOrNull { it.pressed }
            if (otherDown == null) return dragEvent
            pointer = otherDown.id
        } else if (dragEvent.previousPosition != dragEvent.position) {
            return dragEvent
        }
    }
}

/**
 * 选中胶囊的拖动动画：位置、按压缩放、速度挤压。
 * 移植自参考实现 `DampedDragAnimation`（仅 Android 单平台，去掉 expect/actual）。
 */
class AriesTabDragAnimation(
    private val animationScope: CoroutineScope,
    initialValue: Float,
    private val valueRange: ClosedRange<Float>,
    private val visibilityThreshold: Float = 0.001f,
    private val initialScale: Float = 1f,
    private val pressedScale: Float,
    private val onDragStopped: AriesTabDragAnimation.(settledIndex: Int?) -> Unit,
    private val onDrag: AriesTabDragAnimation.(size: IntSize, dragAmount: Offset) -> Unit,
) {

    private val valueAnimationSpec = spring(1f, 1000f, visibilityThreshold)
    private val velocityAnimationSpec = spring(0.5f, 300f, visibilityThreshold * 10f)
    private val pressProgressAnimationSpec = spring(1f, 1000f, 0.001f)
    private val scaleXAnimationSpec = spring(0.6f, 250f, 0.001f)
    private val scaleYAnimationSpec = spring(0.7f, 250f, 0.001f)

    private val valueAnimation = Animatable(initialValue, visibilityThreshold)
    private val velocityAnimation = Animatable(0f, 5f)
    private val pressProgressAnimation = Animatable(0f, 0.001f)
    private val scaleXAnimation = Animatable(initialScale, 0.001f)
    private val scaleYAnimation = Animatable(initialScale, 0.001f)

    private val velocityTracker = VelocityTracker()
    // 同步记录目标，避免连点等待下一次重组时重新启动弹簧。
    var committedTargetIndex: Int = initialValue.fastRoundToInt()
        private set

    // 拖拽锚点：按下瞬间的显示位置，拖拽帧在其上累积位移（见 [dragBy]）。
    private var dragAnchorValue = initialValue

    /** 最近一次改点（retarget）时继承的飞行速度（页签/秒），供测试与调参观察。 */
    var lastRetargetVelocity: Float = 0f
        private set

    val value: Float get() = valueAnimation.value
    val targetValue: Float get() = valueAnimation.targetValue
    val pressProgress: Float get() = pressProgressAnimation.value
    val scaleX: Float get() = scaleXAnimation.value
    val scaleY: Float get() = scaleYAnimation.value
    val velocity: Float get() = velocityAnimation.value

    val modifier: Modifier = Modifier.pointerInput(this) {
        inspectDragGestures(
            onDragStart = {
                velocityTracker.resetTracking()
                dragAnchorValue = value
                val start = value
                animationScope.launch { valueAnimation.snapTo(start) }
                press(true)
            },
            onDragEnd = {
                onDragStopped(value.fastRoundToInt().fastCoerceIn(
                    valueRange.start.toInt(), valueRange.endInclusive.toInt(),
                ))
            },
            onDragCancel = { onDragStopped(null) },
        ) { _, dragAmount -> onDrag(size, dragAmount) }
    }

    private fun press(pressed: Boolean) {
        val target = if (pressed) pressedScale else initialScale
        animationScope.launch { pressProgressAnimation.animateTo(if (pressed) 1f else 0f, pressProgressAnimationSpec) }
        animationScope.launch { scaleXAnimation.animateTo(target, scaleXAnimationSpec) }
        animationScope.launch { scaleYAnimation.animateTo(target, scaleYAnimationSpec) }
    }

    fun dragBy(delta: Float) {
        dragAnchorValue = (dragAnchorValue + delta).coerceIn(valueRange)
        val target = dragAnchorValue
        animationScope.launch { valueAnimation.animateTo(target, valueAnimationSpec) { updateVelocity() } }
    }

    /** 直接继承当前位置和速度。Animatable 在新目标到达时会取消旧动画，
     * 因此只有最后一个到位的弹簧可以收起高光。 */
    fun commitTo(index: Int) {
        val target = index.coerceIn(valueRange.start.toInt(), valueRange.endInclusive.toInt())
        committedTargetIndex = target
        val inherited = valueAnimation.velocity
        lastRetargetVelocity = inherited
        press(true)
        if (velocity != 0f) animationScope.launch { velocityAnimation.animateTo(0f, velocityAnimationSpec) }
        animationScope.launch {
            valueAnimation.animateTo(target.toFloat(), valueAnimationSpec, initialVelocity = inherited)
            press(false)
        }
    }

    private fun updateVelocity() {
        velocityTracker.addPosition(
            SystemClock.uptimeMillis(),
            Offset(value, 0f),
        )
        val targetVelocity = velocityTracker.calculateVelocity().x / (valueRange.endInclusive - valueRange.start)
        animationScope.launch { velocityAnimation.animateTo(targetVelocity, velocityAnimationSpec) }
    }
}
