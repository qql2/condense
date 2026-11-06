package com.qql2.condense.brain

/**
 * 边标签（连线中点那行小字）的**放置算法**。纯函数，不碰 Compose——这样能单测。
 *
 * ## 为什么要有这个文件（S79）
 *
 * 原来的算法在 `BrainScreen` 里，只有一行：
 * ```
 * t = 0.58; while (t >= 0.18) { 试位置; t -= 0.05 }   // 放不下就不放
 * ```
 * 它只能**朝中心方向退**。而它最容易撞的恰恰是**中心胶囊本身**——往中心退＝越退越深，
 * 于是整条边一个候选都没试成功，标签静默消失。
 *
 * 线上出现的实例：中心「提取与迁移」→「巩固」这条边。PARENT 节点排在 `COL_X = 84dp`
 * 的左右列里、纵向就在中心带边缘，斜度接近水平（dx≈112dp、dy≈79dp）。
 * 标签「底层」（S81 叫「下层」，更早叫「基座」，三版同为两字，几何不变）在 t=0.58 处的左边缘距中心 65dp，
 * 而中心胶囊半宽 57.5 + 标签半宽 12 = 69.5
 * ——差 4dp 撞上；继续往中心退，每个候选都撞。标签就没了。
 *
 * ## 现在的做法
 *
 * 1. **双向搜索**：候选 t 以 0.58 为中心向两边铺（0.58 → 0.63 → 0.53 → 0.68 …），
 *    先从"离中心远一点"那侧开始——那是原来唯一没试过的方向。
 * 2. **退一步到线外**：整条线都撞时，把标签沿**垂直方向**推开 ±(h+3) 再试。
 *    短边上唯一能放下标签的地方，往往就是线旁边那一格。
 * 3. 仍然放不下才放弃——此时两个节点几乎贴在一起，硬写就是压字。
 *
 * 优先级仍是「越接近 58% 越好」：长边上的标签永远不会跑到别处，
 * 只有短边（本来就挤不出中点）才会被推向外侧或线旁。
 */

/** 标签落点（dp）。`y` 是标签框的**中心**。 */
data class LabelSpot(val x: Float, val y: Float, val w: Float, val h: Float) {
    val x0: Float get() = x - w / 2f
    val y0: Float get() = y - h / 2f
    val x1: Float get() = x + w / 2f
    val y1: Float get() = y + h / 2f

    fun hits(other: LabelSpot): Boolean =
        !(x1 < other.x0 || x0 > other.x1 || y1 < other.y0 || y0 > other.y1)
}

/**
 * 一个已经占位的矩形（节点框或已放好的标签）。
 *
 * 相交判定四个方向都要写全：少写「标签在框左侧 / 上方」那两项，会把明明不重叠的
 * 位置判成撞上——标签就永远放不下去（这条自己踩过，`EdgeLabelsTest` 现在盯着它）。
 */
private data class Taken(val x0: Float, val y0: Float, val x1: Float, val y1: Float) {
    fun hits(s: LabelSpot): Boolean = !(s.x1 < x0 || s.x0 > x1 || s.y1 < y0 || s.y0 > y1)
}

/**
 * 候选位置（沿线比例）。以 0.58 为起点**向外扩张**：右边（靠邻居）先走，
 * 因为「靠中心那一侧」是旧算法已经证明失败的方向。
 */
private val T_STOPS = floatArrayOf(
    0.58f,
    0.63f, 0.53f,
    0.68f, 0.48f,
    0.73f, 0.43f,
    0.78f, 0.38f,
    0.82f, 0.33f,
    0.86f, 0.28f,
    0.23f, 0.18f, 0.12f,
)

/** 线外退让的垂直位移（倍数 × (标签半高 + 3dp)）。先近后远。 */
private val NUDGES = floatArrayOf(1f, -1f, 2f, -2f)

/**
 * 给每条边找一个放标签的位置。
 *
 * @param cx,cy      中心节点中心（dp）
 * @param centerBox  中心胶囊尺寸
 * @param positions  邻居标题 → 位置（dp）
 * @param boxes      邻居标题 → 尺寸
 * @param order      放置顺序（= neighbors 顺序，靠前的先挑位置）
 * @param sizeOf     标题 → 标签尺寸（dp，宽,高）
 * @return 标题 → 落点。**没有条目 = 这条边这次没地方放**（调用方据此不画）
 */
fun placeEdgeLabels(
    cx: Float,
    cy: Float,
    centerBox: Box,
    positions: Map<String, Pt>,
    boxes: Map<String, Box>,
    order: List<String>,
    sizeOf: (String) -> Pair<Float, Float>,
): Map<String, LabelSpot> {
    val taken = mutableListOf<Taken>()
    // 邻居框先全部占位：标签不许压任何节点（包括还没轮到放的那几个）
    positions.forEach { (title, p) ->
        val b = boxes[title] ?: return@forEach
        taken += Taken(p.x - b.w / 2f, p.y - b.h / 2f, p.x + b.w / 2f, p.y + b.h / 2f)
    }
    taken += Taken(
        cx - centerBox.w / 2f, cy - centerBox.h / 2f,
        cx + centerBox.w / 2f, cy + centerBox.h / 2f,
    )

    val out = LinkedHashMap<String, LabelSpot>()
    for (title in order) {
        val pt = positions[title] ?: continue
        val (w, h) = sizeOf(title)
        if (w <= 0f || h <= 0f) continue
        val spot = findSpot(cx, cy, pt, w, h, taken) ?: continue
        taken += Taken(spot.x0, spot.y0, spot.x1, spot.y1)
        out[title] = spot
    }
    return out
}

private fun findSpot(
    cx: Float,
    cy: Float,
    pt: Pt,
    w: Float,
    h: Float,
    taken: List<Taken>,
): LabelSpot? {
    val dx = pt.x - cx
    val dy = pt.y - cy
    val len = kotlin.math.sqrt(dx * dx + dy * dy)
    // 两个框几乎重合（极端缩放/极短边）：没有任何「线上」位置有意义，交给线外退让
    val ux = if (len > 0.01f) dx / len else 0f
    val uy = if (len > 0.01f) dy / len else 0f

    fun tryAt(x: Float, y: Float): LabelSpot? {
        val s = LabelSpot(x, y, w, h)
        return if (taken.none { it.hits(s) }) s else null
    }

    // ① 沿边（标签底边贴着线：中心上移半个标签高 + 1dp 的缝）
    for (t in T_STOPS) {
        tryAt(cx + dx * t, cy + dy * t - h / 2f - 1f)?.let { return it }
    }
    // ② 线外：垂直方向推开。短边的唯一出路——线上被两个框夹死了
    if (len > 0.01f) {
        val nx = -uy
        val ny = ux
        for (t in floatArrayOf(0.5f, 0.58f, 0.42f, 0.66f, 0.34f)) {
            val bx = cx + dx * t
            val by = cy + dy * t
            for (k in NUDGES) {
                val off = (h / 2f + 3f) * k
                tryAt(bx + nx * off, by + ny * off - h / 2f - 1f)?.let { return it }
            }
        }
    }
    return null
}
