package com.qql2.condense.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.qql2.condense.data.NodeStatus

/**
 * 主题（S9）：浅色 / 深色 / 跟随系统。
 *
 * 为什么不能只切 `MaterialTheme.colorScheme`：脑图和来源标签用的是**手挑的颜色**
 * （紫=洞察、绿=结论、橙=待定…），这些色在深色背景上饱和度一高就刺眼、一低就分不出。
 * 所以它们单独做一份调色板（[BrainColors] / [ChipColors]），随主题一起换，
 * 而不是让 Material 的通用色糊过去。
 */

enum class ThemeMode(val label: String) {
    SYSTEM("跟随系统"),
    LIGHT("浅色"),
    DARK("深色"),
    ;

    fun next(): ThemeMode = when (this) {
        SYSTEM -> LIGHT
        LIGHT -> DARK
        DARK -> SYSTEM
    }
}

/** 放在 CompositionLocal 里，避免每个画布函数都多一个参数。 */
val LocalIsDark = staticCompositionLocalOf { false }

private val LightScheme = lightColorScheme(
    primary = Color(0xFF534AB7),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE6E1FF),
    onPrimaryContainer = Color(0xFF1B1440),
    secondary = Color(0xFF5F5B74),
    background = Color(0xFFFBF9FF),
    onBackground = Color(0xFF14131A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF14131A),
    surfaceVariant = Color(0xFFEDEAF4),
    onSurfaceVariant = Color(0xFF4A4A55),
    outline = Color(0xFFD8D4E4),
    error = Color(0xFFA32D2D),
    errorContainer = Color(0xFFFFE8E8),
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFFB9AFFF),
    onPrimary = Color(0xFF231A54),
    primaryContainer = Color(0xFF3A2E7A),
    onPrimaryContainer = Color(0xFFE6E1FF),
    secondary = Color(0xFFBFBAD4),
    background = Color(0xFF121016),
    onBackground = Color(0xFFEDEAF4),
    surface = Color(0xFF1A1720),
    onSurface = Color(0xFFEDEAF4),
    surfaceVariant = Color(0xFF262230),
    onSurfaceVariant = Color(0xFFB4B0C4),
    outline = Color(0xFF3B3648),
    error = Color(0xFFFFB4AB),
    errorContainer = Color(0xFF5C1B1B),
)

@Composable
fun CondenseTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    CompositionLocalProvider(
        LocalIsDark provides dark,
        LocalBrainColors provides if (dark) DarkBrainColors else LightBrainColors,
        LocalChipColors provides if (dark) DarkChipColors else LightChipColors,
    ) {
        MaterialTheme(colorScheme = if (dark) DarkScheme else LightScheme, content = content)
    }
}

/* ────────────────── 脑图调色板 ────────────────── */

/**
 * 脑图的颜色**不是装饰**：颜色区分「这条边是什么关系」，换主题时不能只剩明度差。
 * 深色版把明度提上来、饱和度压一点，保证在 0xFF121016 上仍然分得清紫/绿/橙/灰。
 */
@Immutable
data class BrainColors(
    val accent: Color,
    val parent: Color,
    val child: Color,
    val jump: Color,
    val warn: Color,
    val trail: Color,
    /** 关系类型色（S11）：五类必须一眼分得开，否则「强类型」只是文件里的一个字符串。 */
    val edgeBase: Color,
    val centerBg: Color,
    val text: Color,
    val textStrong: Color,
    val nodeBg: Color,
    val dashed: Color,
    val yoursColor: Color,
    /**
     * 中心节点的专属描边色（S93）。
     *
     * 它是图上**唯一**不用关系色描边的框——因为中心不是「与谁的关系」，
     * 它是「你正在读的那一个」。所以给它一个不属于五个关系色相的值：
     * 浅色主题近黑、深色主题近白，靠**对比**而不是靠色相站出队列。
     */
    val centerRing: Color,
    /**
     * 中心节点的文字色（S103）。
     *
     * 中心改用饱和填充之后，文字不能再跟 `textStrong` 走：浅色主题的 textStrong
     * 近黑，压在饱和紫上直接糊掉。中心自己的字号也最大，必须给一个专属值。
     */
    val centerText: Color,
    /**
     * 背景云团的浓淡系数（S94）。
     *
     * 同一份 alpha 在两套主题上不等价：深色下 0.165 是"一层微光"，
     * 浅色下同样的值会变成"屏幕上的一块灰污"（实测截图确认）。
     * 浅色降到 0.55 倍才回到"几乎只是背景不纯白"的程度。
     */
    val cloudAlpha: Float,

    /* ── 语义色（S48）─────────────────────────────────────────────
     * 以前「关系类型色」和「节点状态色」散在 4 个文件里各写一份 when，
     * 结果是同一个「候选」节点在脑图上是灰、在抽屉里是紫。
     * 这 9 个字段全部**从上面的既有色派生**，浅/深两套自动各自适配，
     * 不重新配色、不抄第二份色值；要换色相时只改这一处。
     *
     * 通道分工（不要在别的通道复用）：
     *   关系类型 = **节点描边色** / 连线 / 关系标签 / 图例 / 关系行色点
     *   节点状态 = **描边线型**（候选虚线 / 正式实线）+「你的」双圈 / 状态圆点
     *   目标档位 = 右上角角标点；评分 = 复习卡反馈色。
     *
     * S93 换过一次分工：原来颜色给了状态，于是「它和中心是什么关系」这条图上最重要
     * 的信息只能靠线色（默认关）；现在颜色归关系、线型归状态——两者各占一个通道，
     * 不再互相挤。抽屉 / 数据页没有「与中心的关系」这回事，那边仍用 status()。
     */
    val relChild: Color = parent,
    val relBase: Color = edgeBase,
    val relUse: Color = child,
    val relMention: Color = jump,
    val relContradicts: Color = warn,
    val stCandidate: Color = parent,
    val stFormal: Color = child,
    val stYours: Color = yoursColor,
    val stUnknown: Color = jump,
) {
    /**
     * 关系类型 → 颜色。**全 App 唯一入口**。
     * 未知/空类型回退中性灰：内核以后加新类型不该让界面崩，也不该假装成某一类。
     * 普通成员函数（不依赖 Composable）：DrawScope 和 JVM 单测都能直接调。
     */
    fun relation(type: String?): Color = when (type) {
        "Base" -> relBase
        "Child" -> relChild
        "Use" -> relUse
        "Contradicts" -> relContradicts
        else -> relMention
    }

    /** 节点状态 → 颜色。**全 App 唯一入口**（脑图描边 / 抽屉 / 数据页）。 */
    fun status(s: NodeStatus): Color = when (s) {
        NodeStatus.CANDIDATE -> stCandidate
        NodeStatus.FORMAL -> stFormal
        NodeStatus.YOURS -> stYours
        else -> stUnknown
    }
}

val LightBrainColors = BrainColors(
    accent = Color(0xFF7C5CFF),
    parent = Color(0xFF7C5CFF),
    child = Color(0xFF2E9E5B),
    jump = Color(0xFF8A8A94),
    warn = Color(0xFFD98A1F),
    trail = Color(0xFF7C5CFF),
    edgeBase = Color(0xFF1F7AE0),
    // 中心改用饱和主色填充（S103）：用户原话「中心节点换一个更突出的颜色」。
    // 以前是 0xFFEFEBFF（近乎白的淡紫），在一堆浅色框里靠描边区分，太弱。
    centerBg = Color(0xFF4E3BD4),
    text = Color(0xFF4A4A55),
    textStrong = Color(0xFF14131A),
    nodeBg = Color(0xFFF7F7FA),
    dashed = Color(0xFFC9C6D6),
    yoursColor = Color(0xFF1F7AE0),
    centerRing = Color(0xFFFFFFFF),
    centerText = Color(0xFFFFFFFF),
    cloudAlpha = 0.45f,
)

val DarkBrainColors = BrainColors(
    accent = Color(0xFFB9AFFF),
    parent = Color(0xFFA99BFF),
    child = Color(0xFF6FD39A),
    jump = Color(0xFF9C9AA8),
    warn = Color(0xFFE8B364),
    trail = Color(0xFFB9AFFF),
    edgeBase = Color(0xFF6DB3FF),
    centerBg = Color(0xFF4E3BD4),
    text = Color(0xFFC7C3D4),
    textStrong = Color(0xFFF2EFFA),
    nodeBg = Color(0xFF1F1B28),
    dashed = Color(0xFF4A4558),
    yoursColor = Color(0xFF6DB3FF),
    centerRing = Color(0xFFEDE8FF),
    centerText = Color(0xFFFFFFFF),
    cloudAlpha = 1f,
)

val LocalBrainColors = staticCompositionLocalOf { LightBrainColors }

/**
 * 组合期取关系色。UI 组件用这个；Canvas 的 DrawScope 里用已取到的 `bc.relation(type)`
 * ——DrawScope 不是 Composable，读不了 CompositionLocal。
 */
@Composable
@ReadOnlyComposable
fun relationColor(type: String?): Color = LocalBrainColors.current.relation(type)

/** 组合期取节点状态色：抽屉、数据页、搜索结果共用，不再各写一份 when。 */
@Composable
@ReadOnlyComposable
fun nodeStatusColor(s: NodeStatus): Color = LocalBrainColors.current.status(s)

/* ────────────────── 来源 / 状态标签的底色 ────────────────── */

/**
 * 陈述的来源标签：`AI 写的` / `推断的` / `你的` / `融合`。
 * 浅色是淡底深字，深色必须反过来（深底浅字），否则一片白块糊在深色卡片上。
 */
@Immutable
data class ChipColors(
    val aiWrittenBg: Color,
    val aiWrittenFg: Color,
    val inferredBg: Color,
    val inferredFg: Color,
    val userBg: Color,
    val userFg: Color,
    val fusedBg: Color,
    val fusedFg: Color,
)

val LightChipColors = ChipColors(
    aiWrittenBg = Color(0xFFEFEBFF), aiWrittenFg = Color(0xFF6A4BE0),
    inferredBg = Color(0xFFFFF3E0), inferredFg = Color(0xFFB26A00),
    userBg = Color(0xFFE6F6EC), userFg = Color(0xFF1F7A46),
    fusedBg = Color(0xFFE8F0FE), fusedFg = Color(0xFF1F5FC0),
)

val DarkChipColors = ChipColors(
    aiWrittenBg = Color(0xFF322A5C), aiWrittenFg = Color(0xFFC9BCFF),
    inferredBg = Color(0xFF43331A), inferredFg = Color(0xFFF0C079),
    userBg = Color(0xFF1C3A29), userFg = Color(0xFF8FD9AC),
    fusedBg = Color(0xFF1D2F4D), fusedFg = Color(0xFF9CC1F5),
)

val LocalChipColors = staticCompositionLocalOf { LightChipColors }

/* ────────────────── 圆角可点区域的底 ────────────────── */

/**
 * 「背景带形状 + 可点」的地方一律走这个：**先裁形状、再画背景、再挂 clickable**。
 *
 * 顺序是硬的。涟漪是 `clickable` 在**节点边界**内画的，不先裁的话一颗圆形药丸按下去
 * 会出现一个方方正正的深色块——用户第一眼就指出来了：「圆按钮配了个黑方框」。
 * 手写 `background(color, shape) → clickable` 永远会漏，所以收成一个函数。
 */
fun Modifier.pillSurface(
    color: Color,
    shape: Shape = RoundedCornerShape(percent = 50),
): Modifier = this.clip(shape).background(color, shape)
