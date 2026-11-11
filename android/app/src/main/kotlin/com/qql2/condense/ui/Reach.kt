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
 * 底部导航的显示顺序（S126b 修正，用户报的 bug）。
 *
 * **与手别无关。** 这里以前是 `if (hand.isLeft) asReversed() else this`——左手时整排反序，
 * 理由是想让第一个 tab 落到拇指更容易够到的那一角。实测代价更大：换手之后**整排位置全变**，
 * 而用户点的是「第二个」，不是「复习」；每次换手都得重学一遍。
 *
 * 那恰好违反本文件开头第二条约束「镜像只换位置，不换语义」——
 * **一排并列项里，位置本身就是语义**。所以顺序归零：右手左手同一排。
 *
 * 参数 [hand] 故意留着不用：删掉它，就等于把「顺序可以按手别变」这扇门重新打开。
 * 要解决够不着，去用 [ThumbDock] 把高频动作下沉，不要翻导航——导航是地图，地图不跟着握法转。
 */
@Suppress("UNUSED_PARAMETER")
fun <T> List<T>.navOrderFor(hand: Handedness): List<T> = this

/* ────────────────── S131 · 拇指弧带导航 ────────────────── */

/**
 * 拇指的舒适区不是「下半屏」，是**一条弧**：从屏幕底部中点出发，向两侧画半圆扫到边缘。
 * 离中点太近要弯拇指，离边缘太远要伸直——两头都不舒服，只有这条弧上最省力。
 *
 * 所以底栏不再等分一排，而是**按重要性从中心向两端排**：
 * 最重要的两个落在弧的最低点（拇指自然停留处），越往外越靠上、越窄、越淡。
 * 这不是装饰：位置本身在说「这个常用，那个不常用」。
 *
 * 三条硬约束：
 * 1. **顺序只按重要性，不跟手别变**（S126b）。左右手共用同一条弧——弧线本身左右对称，
 *    中心区两只手都够得着，翻整排的代价远大于收益。
 * 2. **不增加底栏高度**（S74 的结论：80dp 太浪费，52dp 够）。弧线在 52dp 里靠垂直偏移做，
 *    不是把整条加高。
 * 3. **中央热区更宽**（weight 更大），两端更窄：重要的不仅更近，还更容易点中；
 *    不重要的不只更远，也更不容易误触。
 */

/** 离中心的层数：0 = 正中，1 = 次内，2 = 最外。6 个 tab 时是 2,1,1,0,0,1,1,2 里的两两成对。 */
fun thumbLayer(index: Int, count: Int): Int {
    if (count <= 1) return 0
    val center = (count - 1) / 2.0
    return kotlin.math.floor(kotlin.math.abs(index - center)).toInt()
}

/** 垂直偏移：正中下沉 3dp（拇指自然停留处），每往外一层上抬 3.5dp。 */
fun thumbArcOffset(index: Int, count: Int): Dp =
    3.dp - (thumbLayer(index, count) * 3.5f).dp

/** 宽度权重：正中 1.12，每层 -0.12——中间更容易点中，两端更不容易误触。 */
fun thumbWeight(index: Int, count: Int): Float =
    1.12f - thumbLayer(index, count) * 0.12f

/** 未选中时的对比度：正中 0.90，每层 -0.14。不是禁用，只是把视觉重量让给中间。 */
fun thumbInk(index: Int, count: Int): Float =
    0.90f - thumbLayer(index, count) * 0.14f

/**
 * 按重要性从中心向两端排（rank 越小越重要）。
 *
 * 纯函数，可单测。最稳妥的铺法不是「排序后取中间」，而是**从中心往两边长**：
 * 先占正中（偶数个时占中间两格），再左右交替各放一个，保证同一层的左右两边重要性相邻，
 * 不会出现「左边第 4 重要、右边第 6 重要」这种歪掉的排法。
 */
fun <T> List<T>.thumbArcOrder(rank: (T) -> Int): List<T> {
    if (size <= 1) return this
    val sorted = sortedBy(rank)
    val out = arrayOfNulls<Any?>(size)
    var left = (size - 1) / 2
    var right = if (size % 2 == 0) left + 1 else left
    var k = 0
    if (size % 2 == 0) {
        out[left] = sorted[k++]
        out[right] = sorted[k++]
    } else {
        out[left] = sorted[k++]
    }
    while (k < size) {
        if (left > 0) out[--left] = sorted[k++]
        if (k < size && right < size - 1) out[++right] = sorted[k++]
    }
    @Suppress("UNCHECKED_CAST")
    return out.map { it as T }
}
