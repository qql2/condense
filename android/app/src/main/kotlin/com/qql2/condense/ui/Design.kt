package com.qql2.condense.ui

import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 设计令牌（M3 重构）。
 *
 * ## 这一层为什么还在
 *
 * 17k 行界面里到处是 `Ty.caption()` / `Sp.md` / `Rd.card` / `Surface2.card()`。
 * 直接删掉这层、让每个调用点自己写 `MaterialTheme.typography.labelSmall`，
 * 等于把「这个字该多大」这件事重新交给 17000 行代码各决定一次——上一版就是这么长出来的。
 *
 * 所以保留**名字**，把**取值全部换成 M3 规范**：
 *  - 间距 = M3 间距阶（4/8/12/16/24）；
 *  - 圆角 = M3 形状阶（small 8 / medium 12 / large 16 / full 999）；
 *  - 字号 = M3 字阶里的角色（titleLarge / titleMedium / bodyMedium / labelSmall…），颜色跟着角色走；
 *  - 表面 = M3 的 surface 容器角色（surfaceContainerLow / High / primaryContainer），
 *    不再用 `surfaceVariant.copy(alpha = 0.32f)` 这种「半透明碰运气」的分层。
 *
 * 一条纪律不变：新代码要新的层级，先加到 M3 的角色上（或在这里加一档），
 * 不要在调用点自己拼 `size + color`。
 */
object Sp {
    /** M3 间距阶：4 / 8 / 12 / 16 / 24。 */
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 32.dp

    /** 卡片内边距：**一律这个值**。M3 卡片内边距推荐 16dp。 */
    val cardPad = 16.dp

    /** 屏幕左右边距：卡片、分隔线、标题行都对齐到这条线。 */
    val screen = 16.dp

    /**
     * 底部导航栏高度（S74）。
     *
     * 为什么不是 M3 `NavigationBar` 的 80dp：真机（1440×3168 @640dpi）量出来正好 320px = 80dp，
     * 等于屏高的 1/10 常年给一排图标，用户的原话是「占用的高度太高了，浪费了太多空间」。
     * 52dp 的分配：图标药丸 24 + 间距 2 + 标签 13 + 上下各 6.5，仍高于 48dp 的最小点击目标。
     *
     * 撤销条、退出提示条的底部偏移都从这一条算，别再各自写死数字。
     */
    val navBar = 52.dp
}

/**
 * 形状。**不再自己写死 dp**，改成从 [androidx.compose.material3.Shapes] 读（2026-12-06 用户裁定）。
 *
 * 原来这里是四个写死的 `RoundedCornerShape(16/12/8/999.dp)`，取值「碰巧」等于 M3 的
 * large / medium / small，但主题一换形状阶（比如开 Expressive 的更圆一档）它们不跟着走——
 * 全库 `MaterialTheme.shapes` 只被引用了 2 次，等于形状阶整条被绕开了。
 *
 * 现在 `Rd` 只是**别名层**：名字留着（83 处调用点不用改），取值来自主题。
 * 唯一没有对应 token 的是 [pill]：M3 的 `Shapes` 里没有「全圆角」这一档，
 * 组件自己用的是 `RoundedCornerShape(percent = 50)`，这里跟它对齐。
 *
 * 全部是 `@Composable @ReadOnlyComposable` getter：调用点都在 Composable 里（已逐个核过）。
 */
object Rd {
    /** 卡片：M3 large（默认 16dp） */
    val card: CornerBasedShape
        @Composable @ReadOnlyComposable get() = MaterialTheme.shapes.large

    /** 卡片里的内嵌块：M3 medium（默认 12dp） */
    val inner: CornerBasedShape
        @Composable @ReadOnlyComposable get() = MaterialTheme.shapes.medium

    /** 小控件（标签、输入框）：M3 small（默认 8dp） */
    val small: CornerBasedShape
        @Composable @ReadOnlyComposable get() = MaterialTheme.shapes.small

    /** 药丸：M3 的 full —— `Shapes` 里没有这一档，组件内部用的是 percent = 50 */
    val pill: CornerBasedShape
        @Composable @ReadOnlyComposable get() = RoundedCornerShape(percent = 50)

    /** 最小一档：M3 extraSmall（默认 4dp），给以前写死 6dp / 8dp 的小圆角用 */
    val tiny: CornerBasedShape
        @Composable @ReadOnlyComposable get() = MaterialTheme.shapes.extraSmall
}

/**
 * 文字层级。**每一档都把颜色捆进来**——「说明文字」永远是这个灰，
 * 不用在每个调用点重新决定用 onSurfaceVariant 还是它的 0.7。
 *
 * 每一档对应 M3 字阶里的一个角色（括号里是角色名），字号/行高由主题的
 * [androidx.compose.material3.Typography] 统一决定，这里只补**字重和颜色**。
 */
object Ty {

    /** 屏幕标题（一屏只有一个）——M3 titleLarge */
    @Composable
    @ReadOnlyComposable
    fun screen(): TextStyle = MaterialTheme.typography.titleLarge.copy(
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
    )

    /**
     * 抽屉标题。比 [screen] 小一档：抽屉里标题下面是内容，标题占三行就等于把内容挤没了。
     * M3 titleMedium。
     */
    @Composable
    @ReadOnlyComposable
    fun sheetTitle(): TextStyle = MaterialTheme.typography.titleMedium.copy(
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
    )

    /** 卡片标题 / 分区标题——M3 titleSmall */
    @Composable
    @ReadOnlyComposable
    fun section(): TextStyle = MaterialTheme.typography.titleSmall.copy(
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
    )

    /** 行标题：列表里每一行的主文字——M3 bodyLarge */
    @Composable
    @ReadOnlyComposable
    fun row(): TextStyle = MaterialTheme.typography.bodyMedium.copy(
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.onSurface,
    )

    /** 正文：长段落——M3 bodyMedium */
    @Composable
    @ReadOnlyComposable
    fun body(): TextStyle = MaterialTheme.typography.bodyMedium.copy(
        color = MaterialTheme.colorScheme.onSurface,
    )

    /**
     * 聊天正文（S251，参考 ChatGPT）：M3 bodyLarge + 1.62 行高。
     *
     * 对话页的段落是连续读的，不是卡片里扫一眼的行；M3 默认 bodyLarge 16/24 在中文长段
     * 里偏挤。只给聊天回复用这一档，不动全局字阶（Theme 里「字阶不覆盖」的裁定仍成立）。
     */
    @Composable
    @ReadOnlyComposable
    fun chatBody(): TextStyle = MaterialTheme.typography.bodyLarge.copy(
        fontSize = 16.sp,
        lineHeight = 26.sp,
        color = MaterialTheme.colorScheme.onSurface,
    )

    /**
     * 阅读正文：陈述、答案、选项——M3 bodyLarge。
     *
     * 比 [body] 大一档：这些字是**要被读进去的**，说明文字那种 12sp 在这里会显得"待办清单"。
     */
    @Composable
    @ReadOnlyComposable
    fun content(): TextStyle = MaterialTheme.typography.bodyLarge.copy(
        color = MaterialTheme.colorScheme.onSurface,
    )

    /** 卡片上的主问题：一张卡上最重的那句话——M3 headlineSmall */
    @Composable
    @ReadOnlyComposable
    fun question(): TextStyle = MaterialTheme.typography.headlineSmall.copy(
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
    )

    /** 说明 / 元信息：**全系统唯一的灰**——M3 bodySmall + onSurfaceVariant */
    @Composable
    @ReadOnlyComposable
    fun caption(): TextStyle = MaterialTheme.typography.bodySmall.copy(
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    /** 数字 / 计数：字重加一档，扫一列数字时才对齐——M3 labelLarge */
    @Composable
    @ReadOnlyComposable
    fun num(): TextStyle = MaterialTheme.typography.labelLarge.copy(
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
    )

    /**
     * 等宽小字：日志、提示词、原始输出这类**给人核对**的文本。
     *
     * 三处（ChatKit 的实时流、ExtractSheet 的提示词块、Agent 的工具输出）原本各写一遍
     * `labelSmall + Monospace + 11sp/16sp + onSurfaceVariant`；这里是唯一一份。
     */
    @Composable
    @ReadOnlyComposable
    fun mono(): TextStyle = MaterialTheme.typography.labelSmall.copy(
        fontFamily = FontFamily.Monospace,
        fontSize = 11.sp,
        lineHeight = 16.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    /**
     * 底部导航的标签（S74）。
     *
     * **不捆颜色**：导航标签的颜色是选中态动画出来的（primary ↔ onSurfaceVariant），
     * 由调用方传，这里只给字号行高。行高压到 13sp 是 52dp 导航栏预算的一部分
     * （图标药丸 24 + 间距 2 + 标签 13 + 上下各 6.5），改成 labelSmall 默认的 16sp 会把栏顶高。
     */
    @Composable
    @ReadOnlyComposable
    fun navLabel(): TextStyle = MaterialTheme.typography.labelSmall.copy(
        fontSize = 11.sp,
        lineHeight = 13.sp,
    )
}

/**
 * 表面。三档，对应 M3 的三个 surface 容器角色，不再出现第四种底色。
 *
 * 以前是 `surfaceVariant.copy(alpha = 0.32f / 0.55f)`：半透明叠在背景上，
 * 背景一换（尤其是动态取色）层次就没了。M3 的容器角色是**实色**，
 * 由主题保证与背景的对比度。
 */
object Surface2 {
    /** 卡片：比页面背景高一档——M3 surfaceContainerLow */
    @Composable
    @ReadOnlyComposable
    fun card(): Color = MaterialTheme.colorScheme.surfaceContainerLow

    /** 卡片里的内嵌块（代码块、提示条）——M3 surfaceContainerHigh */
    @Composable
    @ReadOnlyComposable
    fun inset(): Color = MaterialTheme.colorScheme.surfaceContainerHigh

    /** 强调底（主操作、选中态）——M3 primaryContainer */
    @Composable
    @ReadOnlyComposable
    fun accent(): Color = MaterialTheme.colorScheme.primaryContainer

    /**
     * 条状物（底部导航栏、顶部工具条）——M3 surfaceContainer。
     *
     * 以前是 `surfaceVariant.copy(alpha = 0.7f)`：半透明叠在内容上，脑图抽屉从底下透出来，
     * 层次就乱了。容器角色是实色，由主题保证与内容的对比度。
     */
    @Composable
    @ReadOnlyComposable
    fun bar(): Color = MaterialTheme.colorScheme.surfaceContainer

    /** 浮在内容之上的最高一层（浮层、提示条）——M3 surfaceContainerHighest */
    @Composable
    @ReadOnlyComposable
    fun raised(): Color = MaterialTheme.colorScheme.surfaceContainerHighest
}
