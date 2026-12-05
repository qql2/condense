package com.qql2.condense.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.qql2.condense.data.NodeStatus

/**
 * 主题（M3 重构）。
 *
 * ## 这一版和以前的差别
 *
 * 以前是「手写一份 `lightColorScheme`/`darkColorScheme` + 自己一套令牌」，颜色角色只填了
 * 十来个，M3 规范里的 surface 层级（surfaceContainer* / surfaceBright / surfaceDim）、
 * tertiary、inverse* 全是默认值——所以卡片、弹层、导航栏之间的层次是**碰巧**分开的，
 * 换一套系统色就塌。
 *
 * 现在：
 *  1. 颜色走 **M3 完整角色集**（含 surface 五档容器、tertiary、inverse、scrim、surfaceTint）；
 *  2. Android 12+ 默认开 **动态取色**（Material You）：系统壁纸 → 整套色板，
 *     这是 M3 的规范行为，不再是「只有紫色这一套」；
 *  3. 字体走 **M3 字阶**（display/headline/title/body/label），行高按中文重排；
 *  4. 圆角走 **M3 形状阶**；动效走 **M3 Expressive 动效方案**（[MotionScheme.expressive]）；
 *  5. 主题入口换成 [MaterialExpressiveTheme]（material3 1.5.0 稳定版）。
 *
 * ## 一条没变的纪律
 *
 * 脑图和来源标签用的是**语义色**（紫=洞察、绿=结论、橙=待定…）：颜色在那里是**信息**，
 * 不是装饰。动态取色再好看也不能把「这条边是什么关系」洗掉，所以 [BrainColors] /
 * [ChipColors] 仍然独立成一套调色板，随明暗切换，不跟系统壁纸走。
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

/* ────────────────── M3 色板（品牌种子：凝结的紫） ────────────────── */

/**
 * 浅色。整份角色集都填满：以前漏掉的 surface 容器档位是「卡片和弹层一个色」的根因。
 */
private val LightScheme = lightColorScheme(
    primary = Color(0xFF534AB7),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE4DFFF),
    onPrimaryContainer = Color(0xFF17055E),
    inversePrimary = Color(0xFFC6BFFF),
    secondary = Color(0xFF5F5B74),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE5DFFD),
    onSecondaryContainer = Color(0xFF1B192C),
    tertiary = Color(0xFF7A5267),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFD8EC),
    onTertiaryContainer = Color(0xFF301122),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFFCF8FF),
    onBackground = Color(0xFF1B1B21),
    surface = Color(0xFFFCF8FF),
    onSurface = Color(0xFF1B1B21),
    surfaceVariant = Color(0xFFE4E1EC),
    onSurfaceVariant = Color(0xFF47464F),
    surfaceTint = Color(0xFF534AB7),
    inverseSurface = Color(0xFF303036),
    inverseOnSurface = Color(0xFFF3EFF7),
    outline = Color(0xFF787680),
    outlineVariant = Color(0xFFC8C5D0),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFFCF8FF),
    surfaceDim = Color(0xFFDCD9E0),
    surfaceContainer = Color(0xFFF0ECF4),
    surfaceContainerHigh = Color(0xFFEAE7EF),
    surfaceContainerHighest = Color(0xFFE5E1E9),
    surfaceContainerLow = Color(0xFFF6F2FA),
    surfaceContainerLowest = Color(0xFFFFFFFF),
)

/** 深色。深色下层次靠 surface 容器档位拉开，不靠阴影（阴影在深色里是脏的）。 */
private val DarkScheme = darkColorScheme(
    primary = Color(0xFFC6BFFF),
    onPrimary = Color(0xFF27128C),
    primaryContainer = Color(0xFF3B2C9E),
    onPrimaryContainer = Color(0xFFE4DFFF),
    inversePrimary = Color(0xFF534AB7),
    secondary = Color(0xFFC9C4E0),
    onSecondary = Color(0xFF302E42),
    secondaryContainer = Color(0xFF474459),
    onSecondaryContainer = Color(0xFFE5DFFD),
    tertiary = Color(0xFFEBB8D0),
    onTertiary = Color(0xFF482738),
    tertiaryContainer = Color(0xFF603D4F),
    onTertiaryContainer = Color(0xFFFFD8EC),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF131318),
    onBackground = Color(0xFFE5E1E9),
    surface = Color(0xFF131318),
    onSurface = Color(0xFFE5E1E9),
    surfaceVariant = Color(0xFF47464F),
    onSurfaceVariant = Color(0xFFC8C5D0),
    surfaceTint = Color(0xFFC6BFFF),
    inverseSurface = Color(0xFFE5E1E9),
    inverseOnSurface = Color(0xFF303036),
    outline = Color(0xFF928F9A),
    outlineVariant = Color(0xFF47464F),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF39383F),
    surfaceDim = Color(0xFF131318),
    surfaceContainer = Color(0xFF1F1F25),
    surfaceContainerHigh = Color(0xFF2A2930),
    surfaceContainerHighest = Color(0xFF35343B),
    surfaceContainerLow = Color(0xFF1B1B21),
    surfaceContainerLowest = Color(0xFF0E0E13),
)

/* ────────────────── M3 字阶（中文行高） ────────────────── */

/**
 * M3 字阶。字号完全照规范（display 57/45/36、headline 32/28/24、title 22/16/14、
 * body 16/14/12、label 14/12/11），只把**行高按中文放大**：M3 默认行高是给拉丁字母的
 * （1.2~1.4），中文密排会糊成一片，看不清行与行的分界。
 *
 * 字距统一清零：M3 给英文留了 0.1~0.5sp 的字距，中文加了反而松散。
 */
private val CondenseTypography = Typography(
    displayLarge = TextStyle(fontSize = 57.sp, lineHeight = 72.sp, fontWeight = FontWeight.Normal),
    displayMedium = TextStyle(fontSize = 45.sp, lineHeight = 58.sp, fontWeight = FontWeight.Normal),
    displaySmall = TextStyle(fontSize = 36.sp, lineHeight = 48.sp, fontWeight = FontWeight.Normal),
    headlineLarge = TextStyle(fontSize = 32.sp, lineHeight = 44.sp, fontWeight = FontWeight.Normal),
    headlineMedium = TextStyle(fontSize = 28.sp, lineHeight = 38.sp, fontWeight = FontWeight.Normal),
    headlineSmall = TextStyle(fontSize = 24.sp, lineHeight = 34.sp, fontWeight = FontWeight.Normal),
    titleLarge = TextStyle(fontSize = 22.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 26.sp, fontWeight = FontWeight.Normal),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal),
    labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
)

/** M3 形状阶：extraSmall 4 / small 8 / medium 12 / large 16 / extraLarge 28。 */
private val CondenseShapes = Shapes()

/**
 * 应用主题入口。
 *
 * @param dynamicColor Android 12+ 用系统壁纸取色（Material You）。默认开——这是 M3 的规范行为；
 *                     关掉就回到上面的品牌紫。语义色（脑图/来源标签）不受它影响。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CondenseTheme(
    mode: ThemeMode,
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val context = LocalContext.current
    val scheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> DarkScheme
        else -> LightScheme
    }
    CompositionLocalProvider(
        LocalIsDark provides dark,
        LocalBrainColors provides if (dark) DarkBrainColors else LightBrainColors,
        LocalChipColors provides if (dark) DarkChipColors else LightChipColors,
        LocalRatingColors provides if (dark) DarkRatingColors else LightRatingColors,
    ) {
        MaterialExpressiveTheme(
            colorScheme = scheme,
            motionScheme = MotionScheme.expressive(),
            shapes = CondenseShapes,
            typography = CondenseTypography,
            content = content,
        )
    }
}

/* ────────────────── 脑图调色板（语义色，不跟动态取色） ────────────────── */

/**
 * 脑图的颜色**不是装饰**：颜色区分「这条边是什么关系」，换主题时不能只剩明度差。
 * 深色版把明度提上来、饱和度压一点，保证在深色背景上仍然分得清紫/绿/橙/灰。
 *
 * 动态取色（Material You）**不覆盖这里**：壁纸再好看也不能把「这条边是什么关系」洗掉。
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

/* ────────────────── 四档评分的颜色 ────────────────── */

/**
 * 四档评分的颜色：**语义固定**（忘/难/好/易 = 红/橙/绿/蓝），只调明度不换色相。
 * 深色下必须提亮——`0xFFD64545` 那种深红放在 `0xFF121016` 上像块污渍，
 * 而不是「你又忘了」这个信号。
 *
 * 和 [LocalChipColors] 一样是**语义色调色板**，不受 Material You 动态取色影响：
 * 「忘了是红的」这件事不能因为壁纸换成蓝色就变成蓝的。
 */
@Immutable
data class RatingColors(
    val forgot: Color,
    val hard: Color,
    val good: Color,
    val easy: Color,
)

val LightRatingColors = RatingColors(
    forgot = Color(0xFFD64545),
    hard = Color(0xFFD98A1F),
    good = Color(0xFF2E9E5B),
    easy = Color(0xFF1F7AE0),
)

val DarkRatingColors = RatingColors(
    forgot = Color(0xFFFF9A93),
    hard = Color(0xFFE8B364),
    good = Color(0xFF6FD39A),
    easy = Color(0xFF6DB3FF),
)

val LocalRatingColors = staticCompositionLocalOf { LightRatingColors }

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
