package com.qql2.condense.brain

import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 缩略图上的「云团」摆位（S87）。
 *
 * ## 为什么不是缩小的脑图
 *
 * 真正的缩略图要画出每一条边，在 60dp 见方里那只会是一团噪点。这里要回答的问题
 * 只有一个：**「一共有几团、各多大、我在哪一团」**。所以每团画成一朵云，
 * 半径 ∝ √节点数——用面积编码数量，扫一眼就能比出大小，不用读数字。
 *
 * ## 为什么是"松弛"而不是"网格"
 *
 * 云团本来就该是松散的：网格会把它排成一张表格，那就变成仪表盘了。
 * 这里从黄金角螺旋起步，再做几十轮"推开重叠"，结果是**每朵云的位置只由
 * 团的大小顺序决定**（确定性、可测），但看起来是自然的聚散。
 *
 * 纯函数，结果可断言：不越界、不叠在一起、顺序与输入一一对应。
 */

/** 一朵云：圆心 + 半径。`index` 回到 [placeClouds] 的输入下标。 */
data class Cloud(val x: Float, val y: Float, val r: Float, val index: Int)

/**
 * @param counts 各团的节点数（调用方已按大小降序；这里不重排，保持下标对应关系）
 * @param w 缩略图内宽（dp）
 * @param h 缩略图内高（dp）
 */
fun placeClouds(counts: List<Int>, w: Float, h: Float): List<Cloud> {
    if (counts.isEmpty() || w <= 0f || h <= 0f) return emptyList()
    val n = counts.size
    val m = min(w, h)
    val pad = 2f
    // 半径：面积编码数量。最大那团占 0.34 个短边 → 单团时是个"团"，多团时不至于糊成一片
    val rMax = min(m * 0.34f, m * 0.34f)
    val rMin = maxOf(2.5f, m * 0.09f)
    val maxCount = counts.max().coerceAtLeast(1)
    var radii = counts.map { c ->
        // √ 而不是线性：节点数差 10 倍，视觉上只该差 3 倍
        (rMin + (rMax - rMin) * sqrt(c.toFloat() / maxCount)).coerceIn(pad + 1f, m / 2f - pad)
    }
    // 团多了就整体缩小（S87 修）：半径是按"最大团"定的，六团同时摆进来时
    // 总面积会超过框——不缩的话怎么松弛都压不进 60dp，只能叠在一起。
    // 用圆填充率 0.62 估可用面积，超了就等比缩。
    run {
        val avail = (w - pad * 2) * (h - pad * 2) * 0.62f
        val need = radii.sumOf { (Math.PI * it * it).toDouble() }.toFloat()
        if (need > avail && need > 0f) {
            val k = sqrt(avail / need)
            radii = radii.map { maxOf(2.2f, it * k) }
        }
    }
    // 黄金角螺旋起步：任何团数下都不出现「挤在一条线上」的退化
    val xs = FloatArray(n)
    val ys = FloatArray(n)
    for (i in 0 until n) {
        val angle = i * 2.39996323f
        val dist = 0.36f * m * sqrt((i + 0.5f) / n)
        xs[i] = w / 2f + dist * cos(angle)
        ys[i] = h / 2f + dist * sin(angle)
    }
    // 松弛：推开重叠 + 夹回边界。60 轮足够 6 团以内收敛（每轮 O(n²)，n 很小）
    val gap = 1.2f
    repeat(60) {
        var moved = false
        for (i in 0 until n) {
            for (k in i + 1 until n) {
                val dx = xs[k] - xs[i]
                val dy = ys[k] - ys[i]
                val d = sqrt(dx * dx + dy * dy)
                val need = radii[i] + radii[k] + gap
                if (d < need && d > 0.0001f) {
                    val push = (need - d) / 2f
                    val ux = dx / d
                    val uy = dy / d
                    xs[i] -= ux * push
                    ys[i] -= uy * push
                    xs[k] += ux * push
                    ys[k] += uy * push
                    moved = true
                } else if (d <= 0.0001f) {
                    // 完全重合（极端输入）：沿 45° 拆开，别留着除零
                    xs[i] -= 0.5f
                    ys[i] -= 0.5f
                    xs[k] += 0.5f
                    ys[k] += 0.5f
                    moved = true
                }
            }
        }
        // 夹回可视范围（先夹再松弛会让最后一轮又推出去，所以每轮都夹）
        for (i in 0 until n) {
            xs[i] = xs[i].coerceIn(radii[i] + pad, w - radii[i] - pad)
            ys[i] = ys[i].coerceIn(radii[i] + pad, h - radii[i] - pad)
        }
        if (!moved) return@repeat
    }
    return counts.indices.map { Cloud(xs[it], ys[it], radii[it], it) }
}
