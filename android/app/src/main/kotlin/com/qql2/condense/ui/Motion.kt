package com.qql2.condense.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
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
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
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
 * ## 2026-12-06 用户裁定：规格改从 `MaterialTheme.motionScheme` 取
 *
 * 原来这里是三个写死的时长（[FAST] 120 / [BASE] 220 / [SLOW] 320）+ 一条自定义缓动。
 * 主题里明明装了 `MotionScheme.expressive()`，但全库 **78 处**引用的都是这张表，
 * motionScheme 除主题那一行声明外一次都没被读过——等于 Expressive 的动效方案整条被绕开。
 * 结果就是「组件是 M3E 的、手感是自己的」。
 *
 * 现在 `Motion` 只做**分档映射**，规格本身交给主题：
 *
 * | 档位 | 空间（位移/缩放/尺寸） | 效果（透明度/颜色/计数） |
 * |---|---|---|
 * | fast | [fastSpatial] | [fastEffects] |
 * | base | [baseSpatial] | [baseEffects] |
 * | slow | [slowSpatial] | [slowEffects] |
 *
 * **空间 vs 效果怎么选**：M3 的规矩是「位置、尺寸、缩放走 spatial；透明度、颜色走 effects」。
 * 两者都是弹簧，区别在阻尼：spatial 有回弹（Expressive 的"活气"来自这里），
 * effects 阻尼为 1 不回弹——颜色和透明度回弹会像没做完。
 *
 * 泛型 `<T>` 是必须的：同一个档位要喂给 `Float` / `Color` / `Int` / `IntOffset` / `IntSize`
 * 五种动画目标，`spring<T>` 靠 `TwoWayConverter` 适配，不是只有 Float 能用。
 *
 * ## 仍然写死的两处（都有理由）
 *
 * 1. [STAGGER] / [STAGGER_MAX] / [STAGGER_SETTLE_MS]：交错进场的**间隔**和「等它播完」的
 *    delay 预算。motionScheme 是弹簧、没有时长可读，这几个数只能自己给。
 * 2. [EASE] + `AnimSpeed.ms()`：脑图有用户可调的「慢/标准/快」三档，
 *    它同时缩放弹簧刚度和 tween 时长（见 [AnimSpeed]）。motionScheme 没有「倍率」这个概念，
 *    套上去等于把那个设置删掉。所以脑图那 7 处继续用 tween。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
object Motion {

    /**
     * 交错进场的间隔。列表一次性出现会「糊」成一片，错开一点才看得出「一条一条来的」。
     *
     * 为什么是 20ms（S29 从 24 调下来）：一屏 6 条走完是 120ms。
     * 上一版 8 条 × 24ms 加上 220ms 淡入要 412ms——用户的原话是「还没加载出来」。
     */
    const val STAGGER = 20

    /**
     * 交错最多叠几项。列表很长时不能让第 40 条等 960ms——
     * 那时候用户已经在滑了，晚到的条目看起来就像「加载慢」。
     */
    const val STAGGER_MAX = 6

    /**
     * 一屏交错全部到位的**估算**预算，给「等它播完再干别的」的 `delay` 用。
     *
     * 弹簧没有固定时长，这个数是「最慢一档也该收住了」的保守上界，不是精确值。
     * 原来这里是 `STAGGER_MAX * STAGGER + FAST`（= 140ms），现在弹簧收尾比 120ms 的 tween 长，
     * 沿用 140 会让「完成页」在最后一条还在飘的时候就出来。
     */
    const val STAGGER_SETTLE_MS = STAGGER_MAX * STAGGER + 320

    /**
     * M3 的标准缓动（`EasingTokens.StandardCubicBezierEasing`）——起步快、收尾慢。
     *
     * **只给脑图的 [AnimSpeed] 缩放那几处 tween 用**。其余全部走 motionScheme 的弹簧，
     * 弹簧自己带缓动，不需要这条。
     */
    val EASE = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    // ── 空间：位移 / 缩放 / 尺寸。有回弹。 ──

    @Composable
    @ReadOnlyComposable
    fun <T> fastSpatial(): FiniteAnimationSpec<T> = MaterialTheme.motionScheme.fastSpatialSpec()

    @Composable
    @ReadOnlyComposable
    fun <T> baseSpatial(): FiniteAnimationSpec<T> = MaterialTheme.motionScheme.defaultSpatialSpec()

    @Composable
    @ReadOnlyComposable
    fun <T> slowSpatial(): FiniteAnimationSpec<T> = MaterialTheme.motionScheme.slowSpatialSpec()

    // ── 效果：透明度 / 颜色 / 计数。阻尼 1，不回弹。 ──

    @Composable
    @ReadOnlyComposable
    fun <T> fastEffects(): FiniteAnimationSpec<T> = MaterialTheme.motionScheme.fastEffectsSpec()

    @Composable
    @ReadOnlyComposable
    fun <T> baseEffects(): FiniteAnimationSpec<T> = MaterialTheme.motionScheme.defaultEffectsSpec()

    @Composable
    @ReadOnlyComposable
    fun <T> slowEffects(): FiniteAnimationSpec<T> = MaterialTheme.motionScheme.slowEffectsSpec()

    /**
     * 「机械件归位」：换档、吸附这类**不该有弹性**的动作。
     *
     * **这一档故意不套 motionScheme。** 它的原话是「几乎不回弹——它不是在被人扔出去，
     * 是在找位置」。motionScheme 的三个 spatial 档阻尼都在 0.8 左右（都有回弹），
     * 三个 effects 档阻尼是 1（不弹）但语义是给颜色/透明度的，拿来驱动尺寸变化是误用。
     * 也就是说 M3E **没有**「不反弹的空间归位」这一档。
     *
     * 用在节点抽屉的多档切换（`NodeSheet` 的 `height.animateTo`）——那个抽屉的档位判据
     * 在 `sheet/SheetMath`，是三轮调参调出来的，UI-M3.md 已声明不在迁移范围。
     * 换成 `baseSpatial` 会给它加上回弹，那是手感变更，不是"回到规范"。
     */
    fun settle() = spring<Float>(
        dampingRatio = 0.9f,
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
    // 缩放是空间量：按下要立刻给反馈（fast），松开让它弹回来（base，带一点回弹）。
    val spec = if (pressed) Motion.fastSpatial<Float>() else Motion.baseSpatial<Float>()
    val scale by animateFloatAsState(
        targetValue = if (enabled && pressed) pressedScale else 1f,
        animationSpec = spec,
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
 *
 * **时长不再由调用方给**：原来这里有 `durationMs` / `delayMs` 两个参数，
 * 现在交给 motionScheme 的 base spatial 档。调用方还想调快慢的话，
 * 调的是 [staggerIn] 的交错层数，不是时长——时长一旦散到各调用点，
 * 做减法时就没法一键调了（S27 的原话）。
 */
@Composable
fun Modifier.enterFrom(
    shown: Boolean,
    distanceDp: Float = 10f,
): Modifier {
    val p by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = Motion.baseSpatial<Float>(),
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
 * 用 `AnimatedContent` 做双向转场时，退场中的旧卡片会在那段时间里读到**新卡**的
 * `cardTodo`，于是旧卡瞬间变成新卡的内容再滑出去——看着像闪了一下。
 * 换页本来也只有「下一张」一个方向，进去就够了。
 */
@Composable
fun Modifier.enterFromX(shown: Boolean, distanceDp: Float = 26f): Modifier {
    val p by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = Motion.baseSpatial<Float>(),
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
    return enterFrom(shown, distanceDp = distanceDp)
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
        animationSpec = Motion.baseSpatial<Float>(),
        label = "popIn",
    )
    return graphicsLayer {
        alpha = p
        scaleX = from + (1f - from) * p
        scaleY = from + (1f - from) * p
    }
}

/**
 * 一次性染色：`trigger` 变成**新值**的那一下铺一层 [color]，然后淡掉。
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
): Modifier {
    val a = remember { Animatable(0f) }
    var prev by remember { mutableStateOf(trigger) }
    // 规格在组合期读好：LaunchedEffect 的块不是 Composable，里面读不到 MaterialTheme。
    val spec = Motion.slowEffects<Float>()
    LaunchedEffect(trigger) {
        if (prev == trigger) return@LaunchedEffect
        prev = trigger
        a.snapTo(peak)
        a.animateTo(0f, spec)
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
 *
 * **规格只能在这里写死**：`AnimatedContent` 的 `transitionSpec` 是个普通 lambda，
 * 不是 Composable，读不到 `MaterialTheme.motionScheme`。这一处保留 tween + [Motion.EASE]
 * （M3 标准缓动），值与 motionScheme 的 default 档对齐。要跟着主题走的话，
 * 得把调用点改成在组合期先取好 spec 再传进来——目前只有这一处，先不做。
 */
fun <S> slideFade(
    rank: (S) -> Int,
): AnimatedContentTransitionScope<S>.() -> ContentTransform = {
    val forward = rank(targetState) >= rank(initialState)
    val dir = if (forward) 1 else -1
    // 位移的 spec 是 IntOffset（按像素算的），淡入淡出的是 Float——两套不能混用，
    // 类型写错会在编译期报「expected FiniteAnimationSpec<IntOffset>」。
    val slide = tween<IntOffset>(220, easing = Motion.EASE)
    val slowSlide = tween<IntOffset>(120, easing = Motion.EASE)
    val enter = slideInHorizontally(slide) { full -> dir * full / 10 } +
        fadeIn(tween(220, easing = Motion.EASE))
    val exit = slideOutHorizontally(slowSlide) { full -> -dir * full / 12 } +
        fadeOut(tween(120, easing = Motion.EASE))
    enter togetherWith exit
}
