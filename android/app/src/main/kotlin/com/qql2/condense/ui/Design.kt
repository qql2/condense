package com.qql2.condense.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 设计令牌（S41）。
 *
 * ## 为什么要有一层令牌，而不是继续用 MaterialTheme 的默认值
 *
 * 改之前数了一遍：`labelSmall` 出现 **152 次**、卡片 43 个各配各的底色、
 * 圆角用了 **10 种**（2/3/5/6/8/10/12/14/16/999）。
 * 后果不是"不好看"，是**没有主次**——当所有说明文字都是同一个灰、一样大，
 * 眼睛找不到"这一段在讲什么"，每个页面都像一堵灰墙。
 *
 * 令牌只做三件事：
 *  1. **间距只有 6 档**（4/8/12/16/20/24）——手不用再猜 10 还是 14；
 *  2. **字号只有 5 档**，而且每一档都捆好颜色和字重（[Ty.title] 天生就是"行标题"，
 *     不是"某个 size + 某个 color 的组合"）；
 *  3. **圆角只有 3 档**：卡片 14、内块 10、药丸 999。
 *
 * ## 一条纪律
 *
 * 新代码**不许**再直接写 `MaterialTheme.typography.xxx` + 自己配颜色。
 * 要新的层级就加一档到这里，让"这个字该多大"变成一次全系统决策，而不是每处各写一遍。
 */
object Sp {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 20.dp
    val xxl = 24.dp

    /** 卡片内边距：**一律这个值**。以前 12/14/16 混着来，一排卡片看起来是歪的。 */
    val cardPad = 14.dp

    /** 屏幕左右边距：卡片、分隔线、标题行都对齐到这条线。 */
    val screen = 16.dp
}

object Rd {
    val card = RoundedCornerShape(14.dp)
    val inner = RoundedCornerShape(10.dp)
    val pill = RoundedCornerShape(999.dp)
}

/**
 * 五档文字。**每一档都把颜色捆进来**——「说明文字」永远是这个灰，
 * 不用在每个调用点重新决定用 onSurfaceVariant 还是它的 0.7。
 */
object Ty {

    /** 屏幕标题（一屏只有一个） */
    @Composable
    @ReadOnlyComposable
    fun screen(): TextStyle = MaterialTheme.typography.titleLarge.copy(
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
    )

    /**
     * 抽屉标题。比 [screen] 小一档：抽屉里标题下面是内容，标题占三行就等于把内容挤没了。
     * 18sp 仍然明显大于行标题（14sp），层次还在。
     */
    @Composable
    @ReadOnlyComposable
    fun sheetTitle(): TextStyle = MaterialTheme.typography.titleMedium.copy(
        fontSize = 18.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
    )

    /** 卡片标题 / 分区标题 */
    @Composable
    @ReadOnlyComposable
    fun section(): TextStyle = MaterialTheme.typography.titleSmall.copy(
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
    )

    /** 行标题：列表里每一行的主文字 */
    @Composable
    @ReadOnlyComposable
    fun row(): TextStyle = MaterialTheme.typography.bodyMedium.copy(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        color = MaterialTheme.colorScheme.onSurface,
    )

    /** 正文：长段落。行高放到 1.6，中文密排会糊成一团 */
    @Composable
    @ReadOnlyComposable
    fun body(): TextStyle = MaterialTheme.typography.bodySmall.copy(
        fontSize = 13.sp,
        lineHeight = 21.sp,
        color = MaterialTheme.colorScheme.onSurface,
    )

    /**
     * 阅读正文：陈述、答案、选项。
     *
     * 比 [body] 大一档、行高 1.6：这些字是**要被读进去的**，
     * 说明文字那种 12~13sp 在这里会显得"待办清单"，读三行就累。
     */
    @Composable
    @ReadOnlyComposable
    fun content(): TextStyle = MaterialTheme.typography.bodyLarge.copy(
        fontSize = 15.sp,
        lineHeight = 24.sp,
        color = MaterialTheme.colorScheme.onSurface,
    )

    /** 卡片上的主问题：一张卡上最重的那句话（比 [section] 大一档、比 [screen] 小） */
    @Composable
    @ReadOnlyComposable
    fun question(): TextStyle = MaterialTheme.typography.titleMedium.copy(
        fontSize = 18.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
    )

    /** 说明 / 元信息：**全系统唯一的灰** */
    @Composable
    @ReadOnlyComposable
    fun caption(): TextStyle = MaterialTheme.typography.labelSmall.copy(
        fontSize = 12.sp,
        lineHeight = 17.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    /** 数字 / 计数：等宽一点，扫一列数字时才对齐 */
    @Composable
    @ReadOnlyComposable
    fun num(): TextStyle = MaterialTheme.typography.labelMedium.copy(
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

/**
 * 表面。三档，对应三种"层次"，不再出现第四种底色。
 */
object Surface2 {
    /** 卡片：比页面背景亮一点点，靠边界而不是阴影分层（阴影在深色下是脏的） */
    @Composable
    @ReadOnlyComposable
    fun card(): Color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.32f)

    /** 卡片里的内嵌块（代码块、提示条） */
    @Composable
    @ReadOnlyComposable
    fun inset(): Color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)

    /** 强调底（主操作、选中态） */
    @Composable
    @ReadOnlyComposable
    fun accent(): Color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
}
