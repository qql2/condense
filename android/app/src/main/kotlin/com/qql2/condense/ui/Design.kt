package com.qql2.condense.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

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
}

/**
 * M3 形状阶。取值直接对齐 [androidx.compose.material3.Shapes]：
 * small 8 / medium 12 / large 16 / full 999。
 *
 * 组件层如果能拿到 `MaterialTheme.shapes` 就直接用它；这里给**非 Composable 上下文**
 * （`Modifier` 扩展、Canvas、remember 之外的地方）一个同值的静态出口。
 */
object Rd {
    /** 卡片：M3 large */
    val card = RoundedCornerShape(16.dp)

    /** 卡片里的内嵌块：M3 medium */
    val inner = RoundedCornerShape(12.dp)

    /** 小控件（标签、输入框）：M3 small */
    val small = RoundedCornerShape(8.dp)

    /** 药丸：M3 full */
    val pill = RoundedCornerShape(999.dp)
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
}
