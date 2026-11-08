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
 * ## S79 的做法（保留为回退）
 *
 * 1. **双向搜索**：候选 t 以 0.58 为中心向两边铺（0.58 → 0.63 → 0.53 → 0.68 …），
 *    先从"离中心远一点"那侧开始——那是原来唯一没试过的方向。
 * 2. **退一步到线外**：整条线都撞时，把标签沿**垂直方向**推开 ±(h+3) 再试。
 * 3. 仍然放不下才放弃——此时两个节点几乎贴在一起，硬写就是压字。
 *
 * ## S118：起点不再是"中心"，停靠点不再是"58%"
 *
 * 线上看到的实例（真机截图）：第二层 → 第三层那一大段空白里，"子话题/顶层"全挤在
 * 屏幕中间几列、叠成竖排的"飘影"，而它们各自那条线明明横在很远的地方。
 *
 * 两个原因叠在一起：
 *
 * 1. **起点写死成中心**。多层之后边是树形的（父 → 子），标签却仍按「中心 → 目标」
 *    这条**不存在的射线**算位置。第二层往下的边，父节点在横向几百 dp 之外，
 *    算出来的落点和实际那条线没有关系——于是所有标签都挤在中心脚下的同一片区域，
 *    互相避让、逐个被推开，最后叠成一列。
 * 2. **首选 0.58 而不是中点**。这个偏置起源于「中心胶囊挡在 0 附近」的时代；
 *    长边本来就宽松，没有理由不标在正中间。
 *
 * 现在：起点取这条边自己那一端（父节点中心 / 父框），第一条候选就是
 * **两框之间那段空白的中点**——也就是人眼说的"线中间"。0.58 那组停靠点降级为回退，
 * 只有空白带被夹死时才用。
 *
 * 优先级：空白带中点 > 沿线停靠（58% → 向外）> 线外推开 > 不放。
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
 * 候选位置（沿线比例）。**只在空白带中点放不下时才走这里**（S118）。
 * 以 0.58 为起点向外扩张：右边（靠邻居）先走，因为「靠中心那一侧」是旧算法已经证明失败的方向。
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

/**
 * 空白带内的相对位置：**0.5 先**——那就是"线中间"。
 * 后面几档是给"中点恰好压着一条无关的线/别的标签"准备的，先近后远。
 */
private val SPAN_STOPS = floatArrayOf(0.5f, 0.42f, 0.58f, 0.34f, 0.66f, 0.26f, 0.74f)

/** 线外退让的垂直位移（倍数 × (标签半高 + 3dp)）。先近后远。 */
private val NUDGES = floatArrayOf(1f, -1f, 2f, -2f)

/**
 * 给每条边找一个放标签的位置（S118 主入口）。
 *
 * @param edges        要标注的边（顺序 = 放置优先级，靠前的先挑位置）
 * @param center       中心节点的标题（`from == center` 的边走中心胶囊那个框）
 * @param cx,cy        中心节点中心（dp）
 * @param centerBox    中心胶囊尺寸
 * @param positions    节点标题 → 位置（dp）
 * @param boxes        节点标题 → 尺寸
 * @param sizeOf       标题 → 标签尺寸（dp，宽,高）
 * @return 标题 → 落点。**没有条目 = 这条边这次没地方放**（调用方据此不画）
 */
fun placeEdgeLabels(
    edges: List<BrainEdge>,
    center: String,
    cx: Float,
    cy: Float,
    centerBox: Box,
    positions: Map<String, Pt>,
    boxes: Map<String, Box>,
    sizeOf: (String) -> Pair<Float, Float>,
): Map<String, LabelSpot> {
    val taken = occupied(positions, boxes, cx, cy, centerBox)
    val centerPt = Pt(cx, cy)
    val out = LinkedHashMap<String, LabelSpot>()
    for (e in edges) {
        val to = positions[e.to] ?: continue
        val (w, h) = sizeOf(e.to)
        if (w <= 0f || h <= 0f) continue
        // 起点必须是**这条边自己那一端**：多层时是父节点，第一圈才是中心
        val fromPt = if (e.from == center) centerPt else (positions[e.from] ?: centerPt)
        val fromBox = if (e.from == center) centerBox else (boxes[e.from] ?: centerBox)
        val toBox = boxes[e.to]
        val spot = findSpot(
            from = fromPt,
            fromBox = fromBox,
            to = to,
            toW = toBox?.w ?: 0f,
            toH = toBox?.h ?: 0f,
            w = w,
            h = h,
            taken = taken,
        ) ?: continue
        taken += Taken(spot.x0, spot.y0, spot.x1, spot.y1)
        out[e.to] = spot
    }
    return out
}

/**
 * 旧签名（S79/S91）：所有边都从中心出发。
 *
 * 只留给单测和"星形"时代的调用点。新代码走 [placeEdgeLabels] 的边版本——
 * 多层图用这个版本会把标签全算到中心脚下那一片（S118 修的正是它）。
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
    val taken = occupied(positions, boxes, cx, cy, centerBox)
    val out = LinkedHashMap<String, LabelSpot>()
    for (title in order) {
        val to = positions[title] ?: continue
        val (w, h) = sizeOf(title)
        if (w <= 0f || h <= 0f) continue
        val nb = boxes[title]
        val spot = findSpot(
            from = Pt(cx, cy),
            fromBox = centerBox,
            to = to,
            toW = nb?.w ?: 0f,
            toH = nb?.h ?: 0f,
            w = w,
            h = h,
            taken = taken,
        ) ?: continue
        taken += Taken(spot.x0, spot.y0, spot.x1, spot.y1)
        out[title] = spot
    }
    return out
}

/** 邻居框先全部占位：标签不许压任何节点（包括还没轮到放的那几个），也不许压中心。 */
private fun occupied(
    positions: Map<String, Pt>,
    boxes: Map<String, Box>,
    cx: Float,
    cy: Float,
    centerBox: Box,
): MutableList<Taken> {
    val taken = mutableListOf<Taken>()
    positions.forEach { (title, p) ->
        val b = boxes[title] ?: return@forEach
        taken += Taken(p.x - b.w / 2f, p.y - b.h / 2f, p.x + b.w / 2f, p.y + b.h / 2f)
    }
    taken += Taken(
        cx - centerBox.w / 2f, cy - centerBox.h / 2f,
        cx + centerBox.w / 2f, cy + centerBox.h / 2f,
    )
    return taken
}

/** 射线从框内穿出的参数 t（框半宽 hw、半高 hh，方向 dx,dy）。 */
private fun exitT(hw: Float, hh: Float, dx: Float, dy: Float): Float {
    val tx = if (kotlin.math.abs(dx) > 0.001f) hw / kotlin.math.abs(dx) else Float.MAX_VALUE
    val ty = if (kotlin.math.abs(dy) > 0.001f) hh / kotlin.math.abs(dy) else Float.MAX_VALUE
    return kotlin.math.min(tx, ty)
}

private fun findSpot(
    from: Pt,
    fromBox: Box,
    to: Pt,
    toW: Float,
    toH: Float,
    w: Float,
    h: Float,
    taken: List<Taken>,
): LabelSpot? {
    val dx = to.x - from.x
    val dy = to.y - from.y
    val len = kotlin.math.sqrt(dx * dx + dy * dy)
    // 两个框几乎重合（极端缩放/极短边）：没有任何「线上」位置有意义，交给线外退让
    val ux = if (len > 0.01f) dx / len else 0f
    val uy = if (len > 0.01f) dy / len else 0f

    fun tryAt(x: Float, y: Float): LabelSpot? {
        val s = LabelSpot(x, y, w, h)
        return if (taken.none { it.hits(s) }) s else null
    }

    // 标签框的**底边**贴着线：中心上移半个标签高 + 1dp 的缝
    fun onLine(t: Float): LabelSpot? = tryAt(from.x + dx * t, from.y + dy * t - h / 2f - 1f)

    // ① 两框之间那段空白的中点（S118）——**首选**，就是人眼说的"线中间"。
    //
    // 用几何算"从起点框出去到终点框进来"这段区间，取其中点；不用固定比例。
    // 长边从此不再偏到 58%，短边也不会因为固定停靠点全落在框上而消失。
    if (len > 0.01f) {
        val t0 = exitT(fromBox.w / 2f, fromBox.h / 2f, dx, dy)
        val t1 = if (toW > 0f || toH > 0f) 1f - exitT(toW / 2f, toH / 2f, -dx, -dy) else 1f
        if (t1 > t0) {
            val span = t1 - t0
            for (k in SPAN_STOPS) {
                onLine(t0 + span * k)?.let { return it }
            }
        }
    }

    // ② 固定停靠点（S79 的手感，现在只作回退）：空白带全被占时沿边往外试
    for (t in T_STOPS) {
        onLine(t)?.let { return it }
    }

    // ③ 线外：垂直方向推开。短边的唯一出路——线上被两个框夹死了
    if (len > 0.01f) {
        val nx = -uy
        val ny = ux
        for (t in floatArrayOf(0.5f, 0.58f, 0.42f, 0.66f, 0.34f)) {
            val bx = from.x + dx * t
            val by = from.y + dy * t
            for (k in NUDGES) {
                val off = (h / 2f + 3f) * k
                tryAt(bx + nx * off, by + ny * off - h / 2f - 1f)?.let { return it }
            }
        }
    }
    return null
}
