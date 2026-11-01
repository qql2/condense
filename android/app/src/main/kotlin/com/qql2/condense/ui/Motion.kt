package com.qql2.condense.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer

/**
 * 动效的**唯一规格表**（S27）。
 *
 * 用户的原话是「先有动画，后面再做减法」——所以这一版的目标是把「该有的反馈」
 * 都补上，而不是每个地方各自发明一个时长。时长一散，后面做减法时会发现
 * 每个界面都有自己的手感，减不动。
 *
 * 三个档位足够：
 * - [FAST] 120ms：按压、勾选、开关这种「瞬间回应」
 * - [BASE] 220ms：出现/消失、面板展开这种「一段动作」
 * - [SLOW] 320ms：整块内容进场（抽屉、卡片翻面）
 *
 * 缓动只用一条：起步快、收尾慢。Compose 自带的 linear/ease-in 在短时长里会显得发木。
 */
object Motion {
    const val FAST = 120
    const val BASE = 220
    const val SLOW = 320

    /** 起步快、收尾慢。短时长里比 Material 默认的更容易读成「动作」而不是「渐变」。 */
    val EASE = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    fun fast() = tween<Float>(FAST, easing = EASE)
    fun base() = tween<Float>(BASE, easing = EASE)
    fun slow() = tween<Float>(SLOW, easing = EASE)

    /** 需要一点回弹时用它（抽屉落位、卡片放大）。阻尼偏大，别晃。 */
    fun springy() = spring<Float>(
        dampingRatio = Spring.DampingRatioLowBouncy,
        stiffness = Spring.StiffnessMediumLow,
    )
}

/**
 * 按下时缩小一点（0.96），松开弹回。
 *
 * 为什么用缩放而不是换背景色：手机上手指盖住了按钮本身，
 * **颜色变化经常看不见**，而尺寸变化在手指边缘是能感觉到的。
 * 这和触感是同一件事的两个通道，一起给才像「按下去了」。
 *
 * 只在**有按压态**的组件上用（clickable 已提供 interactionSource）；
 * 列表项这种大面积元素不要用，整体缩放会像页面在抖。
 */
fun Modifier.pressScale(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.96f,
    enabled: Boolean = true,
): Modifier = composed {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (enabled && pressed) pressedScale else 1f,
        animationSpec = if (pressed) Motion.fast() else Motion.springy(),
        label = "pressScale",
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * 进场：淡入 + 上移一点点。
 *
 * `shown` 由调用方在 `LaunchedEffect` 里翻成 true，这样「进场」和「数据到齐」
 * 是两件事——列表项先量好再动，不会一边加载一边抖。
 */
@Composable
fun Modifier.enterFrom(
    shown: Boolean,
    distanceDp: Float = 10f,
    delayMs: Int = 0,
): Modifier {
    val p by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(Motion.BASE + delayMs.coerceAtMost(120), easing = Motion.EASE),
        label = "enterFrom",
    )
    return graphicsLayer {
        alpha = p
        translationY = (1f - p) * distanceDp * density
    }
}

/** 大块内容进场（抽屉、整页）：比 [enterFrom] 多走一点距离，慢一档。 */
@Composable
fun Modifier.enterSheet(shown: Boolean): Modifier {
    val p by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(Motion.SLOW, easing = Motion.EASE),
        label = "enterSheet",
    )
    return graphicsLayer {
        alpha = 0.4f + 0.6f * p
        translationY = (1f - p) * 28f * density
        scaleX = 0.985f + 0.015f * p
        scaleY = 0.985f + 0.015f * p
        transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f)
    }
}
