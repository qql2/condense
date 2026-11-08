package com.qql2.condense.brain

/**
 * 连线冲突裁剪（S97）。
 *
 * ## 用户原话
 * 「宁愿折叠一些节点，也不要让节点之间的连线出现交叉。」
 * 「只允许第一层节点的连线能穿过节点；第二、三层的连线不能穿过节点——
 * 因为第二、三层的节点有多个源头节点，而第一层只有一个中心源头。」
 *
 * ## 为什么放在布局里、而不是绘制里
 *
 * 布局只保证「父上子下、同代一行」，从不校验边与边、边与框。
 * 一代塞不下被拆成多行之后，不同代各自居中、行内各自摊开，斜线必然交叉，
 * 还会横穿别的节点框。绘制层再怎么把线变细都只是遮丑。
 * 所以：摆好位置之后，**把造成冲突的深层节点连同它的后代一起裁掉**，
 * 如实计入「还有 N 个未展开」。宁可少显示，也不给一张读不出谁连谁的图。
 *
 * ## 两条判据
 * 1. 深层边（`depths[to] >= 2`）的线段不许穿过**会让人误读**的节点框；
 * 2. 深层边不许与**其他深层边**交叉（共享端点的不算交叉，那是正常连接）。
 *
 * 第一层边完全豁免：它们都从同一个中心出发，是辐射线，穿过节点也读得出。
 * S98 起也不参与"交叉"判定——否则中心→P2 的辐射线会把 P1→C1 这条本来
 * 干净的深层线连带裁掉，实测砍多了好几个本该显示的第二层节点。
 *
 * ## S100：同源穿框不算冲突
 *
 * 真机「学习」图暴露的病灶：左侧一个长标题关联节点占掉 122dp，主列只剩 218dp，
 * 第一层 5 个节点被迫折成 2 行；第 2 行恰好挡在第一层与深层之间，于是
 * 「编码→贮存于个体内的知识」这条几乎竖直的边穿过兄弟「提取与迁移」，
 * 「技能→Fitts & Posner」穿过同父兄弟「ACT-R」—— 3 个深层节点被裁，
 * 而 `clipped=0`、越界 0、屏幕高度从 620 改到 800dp 结果完全一样。
 * 用户原话：「明明下面还有这么多空间」。
 *
 * 这类穿框的框与这条边**同源**：要么是同一个父的兄弟，要么与边的起点一样
 * 都直接从中心长出（第一层折行行）。线的源头唯一、终点明确，不会被读成
 * 「连到中间那个框」，正是 S97 那条约束真正要防的「多个源头分不清」的反面。
 * 所以只豁免这两种，**深层边之间的交叉一条都不放过**，穿过旁支深层节点也照裁。
 *
 * ## S113：第二种豁免撤销（用户否决）
 *
 * 主力机截图：以「Personal Agent（个人智能体）」为中心时，第一层 21 个节点折成
 * 7 行；「Personal Agent 的责任范围 → 在边界内自主生成任务」（第二层边）一路穿过
 * 「Personal Agent 的目标」「…的主动巡检…」「OpenAI dots」三个第一层框。
 *
 * 它被判成「同源」是因为：被穿过的框的父是中心，而这条边的起点（责任范围）的父
 * 也是中心 —— 判据只问了「两者是不是都从中心长出来」，没问**边本身是不是从中心
 * 出发的**。于是「第一层 → 第二层」这种边，穿任何第一层框都免检。
 *
 * 用户定的规矩原话：「只允许第一层节点的连线能穿过节点；第二、三层的连线不能
 * 穿过节点」。第二层边正是「第二、三层的连线」。同源不是理由：读者看到的是线从
 * 框里穿过去，而不是「这两个框有同一个爸爸」。
 *
 * 代价：第一层一折行，内层行的父节点，它的孩子几何上躲不开下面那几行的框
 * （主列没有能走线的空隙），只能跟着折——如实计入「还有 N 个未展开」。
 * 要同时保住它们得让连线绕行（折线/弧线），那是另一件事。
 */
data class NodeRect(val w: Float, val h: Float)

/** 线段与轴对齐矩形是否相交（Liang–Barsky）。半宽/半高由调用方给。 */
internal fun segHitsBox(p: Pt, q: Pt, c: Pt, hw: Float, hh: Float): Boolean {
    val minX = c.x - hw
    val maxX = c.x + hw
    val minY = c.y - hh
    val maxY = c.y + hh
    var t0 = 0f
    var t1 = 1f
    val dx = q.x - p.x
    val dy = q.y - p.y

    fun clip(pp: Float, qq: Float): Boolean {
        if (pp == 0f) return qq >= 0f
        val r = qq / pp
        if (pp < 0f) {
            if (r > t1) return false
            if (r > t0) t0 = r
        } else {
            if (r < t0) return false
            if (r < t1) t1 = r
        }
        return true
    }

    if (!clip(-dx, p.x - minX)) return false
    if (!clip(dx, maxX - p.x)) return false
    if (!clip(-dy, p.y - minY)) return false
    if (!clip(dy, maxY - p.y)) return false
    return t0 <= t1
}

private fun cross(o: Pt, a: Pt, b: Pt): Float =
    (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)

/** 两线段是否**真正**交叉（严格异侧；接触端点、共线都算不交叉）。 */
internal fun segCross(a: Pt, b: Pt, c: Pt, d: Pt): Boolean {
    val d1 = cross(c, d, a)
    val d2 = cross(c, d, b)
    val d3 = cross(a, b, c)
    val d4 = cross(a, b, d)
    return ((d1 > 0f && d2 < 0f) || (d1 < 0f && d2 > 0f)) &&
        ((d3 > 0f && d4 < 0f) || (d3 < 0f && d4 > 0f))
}

internal fun sharesEndpoint(a: BrainEdge, b: BrainEdge): Boolean =
    a.from == b.from || a.from == b.to || a.to == b.from || a.to == b.to

/**
 * 返回**要裁掉的标题**（含被裁节点的全部后代，避免留下悬空边）。
 *
 * 迭代处理：裁掉一个节点后，剩下的边可能才暴露出新的冲突，所以最多重扫 6 轮。
 * 每轮按深度升序处理深层边——离中心近的先留，冲突时裁更远的那个。
 */
fun pruneCrossings(
    positions: Map<String, Pt>,
    sizes: Map<String, NodeRect>,
    edges: List<BrainEdge>,
    depths: Map<String, Int>,
    center: String,
    cx: Float,
    cy: Float,
    /**
     * 是否也裁「线与线交叉」（S114）。
     *
     * 调试模式的「全部」档传 false：那一档要的是「一眼看全」，线交叉还能读，
     * 所以放过。但**穿框永远照裁**——线从框里穿过去，那条边就读不出连给谁了，
     * 与「看全」的目的正好相反。
     */
    checkCrossings: Boolean = true,
): Set<String> {
    val alive = LinkedHashSet(positions.keys)
    val centerPt = Pt(cx, cy)
    // 每个节点的父（edges 是「每节点一条、from=parent」）；用来判同父兄弟，见文件头 S100/S113。
    val parentOf = HashMap<String, String>()
    for (e in edges) parentOf[e.to] = e.from

    /**
     * 穿过的框是不是**同一个父**下的兄弟。
     *
     * 只保留这一条。S100 曾经还豁免「框的父与边起点的父都等于中心」——那实际放开的是
     * 「第一层节点 → 它自己的第二层孩子」整类边，实测直接违反用户定的规矩（见 S113）。
     */
    fun homologous(t: String, e: BrainEdge): Boolean {
        val pt = parentOf[t] ?: return false
        val pe = parentOf[e.to] ?: return false
        if (pt == pe) return true
        // S113：删掉「框的父 == 边的起点的父 == 中心」这条豁免。
        // 它实际放开的是「第一层节点 → 它自己的第二层孩子」这种边：
        // 起点是第一层、被穿过的框也是第一层（两者同父=中心），于是全部豁免。
        // 真机上「责任范围 → 在边界内自主生成任务」就这样穿过「目标」「主动巡检」
        // 「OpenAI dots」三个框——正是用户这次报的那一幕。
        return false
    }

    fun pointOf(t: String): Pt? = if (t == center) centerPt else positions[t]?.takeIf { t in alive }

    /** 裁一个节点必须连它的后代一起裁，否则会留下"父没了、子还在"的悬空线。 */
    fun dropWithDescendants(root: String) {
        val queue = ArrayDeque<String>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val t = queue.removeFirst()
            if (!alive.remove(t)) continue
            for (e in edges) if (e.from == t && e.to in alive) queue.add(e.to)
        }
    }

    repeat(6) {
        val visible = edges.mapNotNull { e ->
            if (e.to !in alive) return@mapNotNull null
            val a = pointOf(e.from) ?: return@mapNotNull null
            val b = positions[e.to] ?: return@mapNotNull null
            Triple(e, a, b)
        }
        val deep = visible
            .filter { (depths[it.first.to] ?: 1) >= 2 }
            .sortedBy { depths[it.first.to] ?: 1 }

        var droppedOne = false
        for ((e, a, b) in deep) {
            val hitsBox = alive.any { t ->
                if (t == e.to || t == e.from) return@any false
                if (homologous(t, e)) return@any false   // S100：同父兄弟 / 第一层折行行
                val r = sizes[t] ?: return@any false
                val c = positions[t] ?: return@any false
                segHitsBox(a, b, c, r.w / 2f, r.h / 2f)
            }
            val crosses = checkCrossings && !hitsBox && visible.any { (o, c, d) ->
                (depths[o.to] ?: 1) >= 2 &&
                    o !== e && !sharesEndpoint(e, o) && segCross(a, b, c, d)
            }
            if (hitsBox || crosses) {
                dropWithDescendants(e.to)
                droppedOne = true
                break
            }
        }
        if (!droppedOne) return@repeat
    }
    return positions.keys - alive
}
