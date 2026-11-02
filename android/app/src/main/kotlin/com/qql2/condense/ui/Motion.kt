package com.qql2.condense.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.delay

/**
 * 动效的**唯一规格表**（S27 立，S28 补齐原语）。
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

    /**
     * 交错进场的间隔。列表一次性出现会「糊」成一片，错开一点才看得出「一条一条来的」。
     *
     * 为什么是 20ms（S29 从 24 调下来）：一屏 6 条走完是 120ms，正好等于 [FAST] 一档。
     * 上一版 8 条 × 24ms 加上 220ms 淡入要 412ms——用户的原话是「还没加载出来」。
     */
    const val STAGGER = 20

    /**
     * 交错最多叠几项。列表很长时不能让第 40 条等 960ms——
     * 那时候用户已经在滑了，晚到的条目看起来就像「加载慢」。
     */
    const val STAGGER_MAX = 6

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

    /**
     * 吸附/落位用：**几乎不回弹**。抽屉换档、进度条追平这类「机械件归位」的动作
     * 不该有弹性——它不是在被人扔出去，是在找位置。
     */
    fun settle() = spring<Float>(
        dampingRatio = 0.9f,
        stiffness = Spring.StiffnessMediumLow,
    )

    /**
     * 「弹上来」用的弹簧（抽屉进场）。
     *
     * 和 [springy] 的区别是刚度：那个是机械件归位（慢、稳），这个是**一整块面板被推上来**。
     * 刚度 1200 + 阻尼 0.72 大约 190ms 到位，末尾有一下很小的回弹——
     * 这一下就是「弹」的来源。换成 tween 无论多快都只是「滑」。
     */
    fun popUp() = spring<Float>(dampingRatio = 0.72f, stiffness = 1200f)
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
    durationMs: Int = Motion.BASE,
): Modifier {
    val p by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(
            (durationMs + delayMs).coerceAtMost(520),
            easing = Motion.EASE,
        ),
        label = "enterFrom",
    )
    return graphicsLayer {
        alpha = p
        translationY = (1f - p) * distanceDp * density
    }
}

/**
 * 从屏幕下方弹上来（抽屉进场，S29）。
 *
 * [progress] 0 = 整块还在屏幕外，1 = 到位。
 *
 * 为什么改成位移驱动、**不再带透明度**：上一版是「淡入 0.4→1 + 上移 28dp」。
 * 28dp 在 2400px 的屏上只占 1%，肉眼几乎看不到位移，剩下的就只有透明度——
 * 用户的原话是「我看抽屉怎么是渐变展现的」。要弹起来，位移就得等于它的整个高度。
 *
 * 两个参数都收 lambda：读数发生在图层里（`graphicsLayer` 的 block），
 * 每帧只更新图层、不重组那整棵抽屉树。
 */
fun Modifier.slideUpFrom(progress: () -> Float, travelPx: () -> Float): Modifier = graphicsLayer {
    translationY = (1f - progress()) * travelPx()
}

/**
 * 横向进场：从右侧推进来。给「换了一页同类内容」用（下一张复习卡）。
 *
 * 为什么只有**进场**、没有退场：复习卡的内容来自外层状态（todo / handled / results），
 * 用 `AnimatedContent` 做双向转场时，退场中的旧卡片会在那 220ms 里读到**新卡**的
 * `cardTodo`，于是旧卡瞬间变成新卡的内容再滑出去——看着像闪了一下。
 * 换页本来也只有「下一张」一个方向，进去就够了。
 */
@Composable
fun Modifier.enterFromX(shown: Boolean, distanceDp: Float = 26f): Modifier {
    val p by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(Motion.BASE, easing = Motion.EASE),
        label = "enterFromX",
    )
    return graphicsLayer {
        alpha = p
        translationX = (1f - p) * distanceDp * density
    }
}

/**
 * 交错进场：按 [index] 晚 [Motion.STAGGER] 毫秒，封顶 [Motion.STAGGER_MAX] 层。
 *
 * 为什么抽出来：S27 在两个地方手写了「remember + LaunchedEffect + delay + enterFrom」，
 * 三行样板重复两次就开始各写各的（一个 delay 22ms、一个 24ms）。间隔一旦分叉，
 * 做减法时没法一键调。
 *
 * [key] 变化时重放一次。列表项用条目 id 当 key：序号变了但同一条内容不该重放。
 *
 * **[enabled] = false 时不进场，直接以最终状态出现。**
 * 这条是为滚动加的（S29）：`LazyColumn` 里新划进屏幕的条目会**重新组合**，
 * 于是每一条都要先透明 20~120ms 再淡 120ms。用户滑得快时半屏都是空的——
 * 他报的原话是「滚动到差不多半屏了，一半以上的列表项都没加载出来」。
 * 进场只该发生在「这一屏第一次出现」，不该发生在「你划到了第 30 条」。
 */
@Composable
fun Modifier.staggerIn(
    index: Int,
    key: Any? = Unit,
    distanceDp: Float = 8f,
    enabled: Boolean = true,
    durationMs: Int = Motion.BASE,
): Modifier {
    // **remember 的 key 必须带上 enabled**（S43）：
    // 只按 key 记的话，`enabled` 从 true 变 false 时 remember 不会重算，
    // 而 `shown` 那一刻可能还是 false（动画还没跑到），于是列表项永远是透明的——
    // 复习页的队列预览就这样整片看不见，只剩几条分隔线。
    var shown by remember(key, enabled) { mutableStateOf(!enabled) }
    LaunchedEffect(key, enabled) {
        if (!enabled) {
            shown = true
            return@LaunchedEffect
        }
        val wait = index.coerceIn(0, Motion.STAGGER_MAX) * Motion.STAGGER
        if (wait > 0) delay(wait.toLong())
        shown = true
    }
    return enterFrom(shown, distanceDp = distanceDp, durationMs = durationMs)
}

/**
 * 弹出：从 [from] 缩放 + 淡入。给「刚刚出现的结果」用（评分结果、完成页的数字）。
 *
 * 与 [enterFrom] 的分工：那个是「内容排队进场」（位移为主），
 * 这个是「这一下就有了」（缩放为主，原地不动）。同一屏里两者混用会显得乱，
 * 一个容器里只用一种。
 */
@Composable
fun Modifier.popIn(shown: Boolean, from: Float = 0.92f): Modifier {
    val p by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(Motion.BASE, easing = Motion.EASE),
        label = "popIn",
    )
    return graphicsLayer {
        alpha = p
        scaleX = from + (1f - from) * p
        scaleY = from + (1f - from) * p
    }
}

/**
 * 一次性染色：`trigger` 变成**新值**的那一下铺一层 [color]，然后 500ms 淡掉。
 *
 * 为什么要这个：评分之后条目会整体变淡（「退到后面去」），但「变淡」只说清了
 * 「它不再是当前项」，说不出「你点的是哪一档」。染的那一下用的是档位色，
 * 于是「忘了」红、「记得」绿——颜色和触感强度同时到位。
 *
 * 第一次组合不染色（`prev == trigger`），否则重新进页面时整屏会闪一遍。
 */
@Composable
fun Modifier.washOn(
    trigger: Any?,
    color: Color,
    peak: Float = 0.16f,
    durationMs: Int = 520,
): Modifier {
    val a = remember { Animatable(0f) }
    var prev by remember { mutableStateOf(trigger) }
    LaunchedEffect(trigger) {
        if (prev == trigger) return@LaunchedEffect
        prev = trigger
        a.snapTo(peak)
        a.animateTo(0f, tween(durationMs, easing = Motion.EASE))
    }
    return drawBehind {
        val v = a.value
        if (v > 0.002f) drawRect(color.copy(alpha = v))
    }
}

/**
 * 阶段转场：新内容从一侧推进、旧内容往另一侧退出。
 *
 * [rank] 给每个状态一个**单调序号**（队列=0、卡片=1、完成=2），方向由它算：
 * 前进时新内容从右边来，后退时从左边来。手写 `forward: Boolean` 不行——
 * 转场发生在 `AnimatedContent` 内部，只有那里同时知道初始态和目标态。
 *
 * 位移取**屏宽的 1/10**（不是固定 dp）：转场是「换了一页」，位移该随屏幕走；
 * 固定 dp 在大屏上会小到看不出方向。
 */
fun <S> slideFade(
    rank: (S) -> Int,
): AnimatedContentTransitionScope<S>.() -> ContentTransform = {
    val forward = rank(targetState) >= rank(initialState)
    val dir = if (forward) 1 else -1
    // 位移的 spec 是 IntOffset（按像素算的），淡入淡出的是 Float——两套不能混用，
    // 类型写错会在编译期报「expected FiniteAnimationSpec<IntOffset>」。
    val slide = tween<IntOffset>(Motion.BASE, easing = Motion.EASE)
    val slowSlide = tween<IntOffset>(Motion.FAST, easing = Motion.EASE)
    val enter = slideInHorizontally(slide) { full -> dir * full / 10 } +
        fadeIn(tween(Motion.BASE, easing = Motion.EASE))
    val exit = slideOutHorizontally(slowSlide) { full -> -dir * full / 12 } +
        fadeOut(tween(Motion.FAST, easing = Motion.EASE))
    enter togetherWith exit
}
