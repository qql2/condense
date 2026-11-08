package com.qql2.condense.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 单手可达设计（S119）。
 *
 * ## 为什么要有这一层
 *
 * 用户的报法是「单手够不到上面的按钮」：现在 6.7 寸屏 + 拇指，屏幕上半部是**视觉区**，
 * 下半部才是**操作区**。之前好几处高频控件按「信息从上往下读」的顺序摆，
 * 阅读顺序对了，手的顺序是错的：
 *
 * - 复习页：目标切换 / 排序口径 / 「开始复习」全在标题下面——看起来合理（先选再看列表），
 *   但每天点「开始复习」的动作要跨越半个屏幕；
 * - 知识库页：设置与重新读取在页头——想改点东西得先把手伸到最上面；
 * - 脑图：「下一个候选」贴着右下角（这条本来就对，但左手用户够不着）。
 *
 * ## 两条约束
 *
 * 1. **下沉的只能是「决策」，不能是「内容」**。列表、正文还是从上面读，
 *    下沉的是那些「点一下就改变接下来看什么」的控件。把正文也搬下去，就变成要反向阅读了。
 * 2. **镜像只换位置，不换语义**。左手模式下「开始复习」从左到右仍然只有一个按钮，
 *    不会把「忘了/记得」这类有序档位反过来——那会让肌肉记忆每次都要重新学。
 *
 * ## 三件东西
 *
 * - [Handedness]：右手 / 左手，存本机（跟屏幕和握持习惯有关，不同步）；
 * - [LocalHandedness]：让贴边控件不必层层传参；
 * - [ThumbDock]：**全系统唯一的底部操作条**。位置、底色、分割线、边距都在这里定，
 *   页面只负责往里放控件——否则每个页面的「底部条」会长得不一样，下沉就白做了。
 */

/** 用手习惯。只影响界面镜像，不改任何业务数据。 */
enum class Handedness(val label: String, val wire: String) {
    RIGHT("右手", "right"),
    LEFT("左手", "left"),
    ;

    val isLeft: Boolean get() = this == LEFT

    /** 切换开关的顺序：只有两档，来回切。 */
    fun next(): Handedness = if (this == RIGHT) LEFT else RIGHT

    companion object {
        val DEFAULT = RIGHT

        /** 读到不认识的值就回落右手：界面镜像错了比没镜像更难受，不能赌。 */
        fun of(wire: String?): Handedness =
            entries.firstOrNull { it.wire == wire } ?: DEFAULT
    }
}

/**
 * 当前手别。默认右手——不改任何既有用户看到的样子。
 *
 * 用 CompositionLocal 而不是层层传参：这个值被底部导航、脑图浮动件、各页 dock 同时读，
 * 传参会沿着十几个 composable 穿一遍，而它本身就是一个「整棵树共享的显示偏好」。
 */
val LocalHandedness = compositionLocalOf { Handedness.DEFAULT }

/** 贴角对齐：右手贴右下，左手贴左下。 */
val Handedness.edge: Alignment
    get() = if (isLeft) Alignment.BottomStart else Alignment.BottomEnd

/**
 * 贴角留白：把 [inset] 加在**贴着的那一侧**，另一侧为 0。
 *
 * 不写成 `padding(start = x, end = x)`：浮动件贴边才显得是"角上的东西"，
 * 两侧都留白就飘到中间了。
 */
fun Modifier.edgePad(hand: Handedness, inset: Dp = 12.dp): Modifier =
    if (hand.isLeft) padding(start = inset) else padding(end = inset)

/**
 * 底部拇指区（S119）。
 *
 * 一条通栏、贴页面底部、**不滚动**的操作带：放进去的控件拇指自然够得着。
 * 底色与会话内容区分开（surface + 一条 hairline），不做阴影——深色下阴影是脏的。
 *
 * 用法上只有一条纪律：**这个页面里"改变接下来看什么"的控件，全部放进来**。
 * 放一个留一个，用户还是得伸手。
 */
@Composable
fun ThumbDock(
    modifier: Modifier = Modifier,
    /** 主操作靠哪一侧（右手在右、左手在左）。默认按手别自动决定。 */
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface),
        verticalArrangement = Arrangement.spacedBy(Sp.sm),
    ) {
        // 分割线画在 dock 内部顶端：dock 与页面内容是两块东西，
        // 没有这条线时，内容滚到底会看起来像"列表还没结束"
        Hairline(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = Sp.screen)
                .padding(top = Sp.sm, bottom = Sp.sm),
            verticalArrangement = Arrangement.spacedBy(Sp.sm),
            content = content,
        )
    }
}

/**
 * 底部导航的顺序镜像（S119 纯函数，可单测）。
 *
 * 左手：反序。理由是**拇指的物理距离**——右手时第一个 tab（脑图）在左侧、
 * 是右手拇指最难够到的一角；反序之后它落到左手最容易的那一角。
 *
 * 语义不变：每个 tab 还是它自己，只是排队的顺序反了。
 */
fun <T> List<T>.mirroredFor(hand: Handedness): List<T> =
    if (hand.isLeft) asReversed() else this
