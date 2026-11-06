package com.qql2.condense.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.qql2.condense.brain.CloudAnchor

/**
 * 背景雾团（S94）：未连通子图的那几团，画成**背景里的一角雾**。
 *
 * ## 为什么不再是"四角各一朵"
 *
 * 上一版把云当控件：四角各占一格、当前团固定左上、还描一圈主色。于是它必须去抢
 * 四角那四块地（目标导轨、缩放胶囊、未展开文字都在那儿），看起来就是几个浮在
 * 图上的图标——用户的原话是「非常难看」。
 *
 * 这一版换掉的不只是画法，是**它的身份**：它不再是按钮，而是背景。
 * 于是它不需要占位、不需要对齐、不需要描边，只要"那儿隐约有东西"。
 *
 * ## 形状为什么是四团叠加
 *
 * 单个圆看起来是"一个点"；三个到四个大小不一的圆错位叠在一起，边缘互相吃掉，
 * 才会读成"云"。每个圆都用径向渐变到透明，所以最外缘没有硬边——
 * 云是没有轮廓的，这一点决定了它不会被当成图形元素。
 *
 * ## 关于亮度
 *
 * 峰值 alpha 0.165：这是调出来的量级——0.09 时在深色屏上几乎看不见（实测截图确认），
 * 0.20 以上就开始像"图上有块污"。现在它在 #121016 上是一层能察觉、但不会被当成
 * 图形元素的微光。**它的任务是"提示那个方向还有东西"，不是"叫你点我"**：
 * 要跳过去得先点，点了再确认，两道门槛。
 */
/**
 * 几套错位叠法，按云团下标轮换。
 *
 * 四朵云都用同一套偏移时，一眼能看出是同一个形状复制了四次——背景不该这么齐。
 * 三套够用：位置本来就分散在四个角，相邻两朵不会是同一套。
 */
private val LOBE_SETS = arrayOf(
    arrayOf(
        floatArrayOf(0f, 0f, 1f),
        floatArrayOf(-0.46f, 0.12f, 0.70f),
        floatArrayOf(0.44f, -0.08f, 0.62f),
        floatArrayOf(0.08f, 0.38f, 0.52f),
    ),
    arrayOf(
        floatArrayOf(0f, 0f, 1f),
        floatArrayOf(0.40f, 0.16f, 0.66f),
        floatArrayOf(-0.40f, -0.14f, 0.60f),
        floatArrayOf(-0.10f, 0.40f, 0.50f),
    ),
    arrayOf(
        floatArrayOf(0f, 0f, 1f),
        floatArrayOf(-0.50f, -0.10f, 0.64f),
        floatArrayOf(0.34f, 0.22f, 0.68f),
        floatArrayOf(0.18f, -0.34f, 0.48f),
    ),
)

internal fun DrawScope.drawClouds(
    anchors: List<CloudAnchor>,
    color: Color,
    density: Float,
    alpha: Float = 1f,
) {
    if (alpha <= 0.01f) return
    anchors.forEachIndexed { i, a ->
        val c = Offset(a.x * density, a.y * density)
        val r = a.r * density
        // 中间最大最实，另外三团偏外、更淡——边缘叠起来才不像"一个圆"
        val lobes = LOBE_SETS[i % LOBE_SETS.size]
        for (l in lobes) {
            val rr = r * l[2]
            val cc = Offset(c.x + l[0] * r, c.y + l[1] * r)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        color.copy(alpha = 0.165f * alpha),
                        color.copy(alpha = 0.060f * alpha),
                        Color.Transparent,
                    ),
                    center = cc,
                    radius = rr,
                ),
                radius = rr,
                center = cc,
            )
        }
    }
}
