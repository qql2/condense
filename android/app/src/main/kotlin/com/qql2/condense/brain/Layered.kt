package com.qql2.condense.brain

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * 方向性多层展开 + 极坐标布局（S87）。
 *
 * ## 为什么必须另起一个布局，而不是在带式布局上加一圈
 *
 * `layoutBrain` 是**单圈带式**：左列父级、右列子级、上下行关联，而且它把整块画布
 * 用满了（列贴在 x=84、行贴着 EDGE_T/EDGE_B）。它没有"第二圈"的位置——
 * 想加一层就得把环 1 缩进去，而缩进去之后环 1 的尺寸/位置全变，等于重写。
 *
 * 所以：**depth=1 仍走 `layoutBrain`（零回归），depth≥2 走这里**。
 * 两套布局互不干扰，出问题可以只回滚一套。
 *
 * ## 方向判据（用户举的例子）
 *
 * 「B 在中心右边，展开后只显示 B 右边的节点，不显示 B 与中心之间的那些」。
 * 实现上不判几何角度，判**图上的方向**：候选 c 只要有任何一个邻居比它的父
 * 更靠近中心（除了父自己），就说明 c 落在父子之间，跳过。
 *
 * 好处是不需要先有坐标（布局还没跑），纯图论判据，可单测。
 *
 * ## 布局：椭圆极坐标 + 贪心避让
 *
 * - 环 1 的角度沿用旧语义：父级 180°、子级 0°、关联 90°/270° 交替；
 * - 环 2+ 继承父角度，兄弟在父角度两侧展开；
 * - 半径 = 层号 × (rx, ry)：横窄竖宽的椭圆，正是手机的屏幕形状；
 * - 放不下就转角度、再放不下就往外推，最后仍放不下 → 裁掉并计入 hidden。
 *
 * 「宁裁不压」这条底线没变：宁可少画一个，也不能叠在一起。
 */

/** 一层一层往下展开时的配额。 */
data class LayerCaps(
    /** 每个节点最多带出几个子节点 */
    val perParent: Int,
    /** 这一层总共最多几个 */
    val perLayer: Int,
)

/** 一条邻居引用（出边/入边已合并，保留类型用于着色）。 */
data class Link(val to: String, val type: String)

/** 展开出来的一个节点。depth 从 1 起；parent 是它在图上的来路。 */
data class LayerNode(
    val title: String,
    val depth: Int,
    val parent: String,
    val edgeType: String,
    /** 环 1 的方向归属（父级/子级/关联）；深层节点无意义，沿用父的即可 */
    val bucket: Bucket = Bucket.JUMP,
)

/** 展开结果。 */
data class Layered(
    val center: String,
    val nodes: List<LayerNode>,
    /** 因为配额/方向/放不下而没进图的节点数——图例要如实说 */
    val hidden: Int,
)

/**
 * 从中心按方向往外展开 [depth] 层。
 *
 * @param ring1 第一圈（已由 [buildNeighbors] 选好、排好序）。**顺序即优先级**：
 *              越靠前越不容易被配额刷掉，沿用「来路提首位 = 免疫裁剪」的老规则。
 * @param linksOf 某节点的全部邻居及其边类型（出边 + 入边，调用方已合并）
 * @param caps 每一层的配额；下标 0 对应第 1 层
 */
fun expandLayered(
    center: String,
    ring1: List<Neighbor>,
    linksOf: (String) -> List<Link>,
    depth: Int,
    caps: List<LayerCaps>,
): Layered {
    if (depth <= 1) {
        return Layered(
            center = center,
            nodes = ring1.map { LayerNode(it.title, 1, center, it.edgeType, it.bucket) },
            hidden = 0,
        )
    }
    val depthOf = HashMap<String, Int>()
    depthOf[center] = 0
    val nodes = ArrayList<LayerNode>()
    var hidden = 0

    // 第 1 层：直接采用调用方给的顺序（它已经按「父/子/关联」排过）
    val cap1 = caps.getOrNull(0) ?: LayerCaps(24, 24)
    ring1.take(cap1.perLayer).forEach { n ->
        depthOf[n.title] = 1
        nodes.add(LayerNode(n.title, 1, center, n.edgeType, n.bucket))
    }
    hidden += (ring1.size - cap1.perLayer).coerceAtLeast(0)

    var frontier = nodes.filter { it.depth == 1 }.map { it.title }
    for (d in 2..depth) {
        if (frontier.isEmpty()) break
        val cap = caps.getOrNull(d - 1) ?: LayerCaps(3, 8)
        val next = ArrayList<String>()
        var used = 0
        for (p in frontier) {
            if (used >= cap.perLayer) {
                // 这一层满了：后面父节点的候选全算"未展开"
                hidden += countCandidates(p, center, depthOf, linksOf)
                continue
            }
            val pd = depthOf[p] ?: 1
            val cands = linksOf(p)
                .filter { l ->
                    val c = l.to
                    c != center && c !in depthOf && outward(c, p, pd, depthOf, linksOf)
                }
                // 同层内：度数高的先占位（它更可能是这一片的枢纽），再按标题稳定排序
                .distinctBy { it.to }
                .sortedWith(
                    compareByDescending<Link> { l -> linksOf(l.to).size }.thenBy { it.to },
                )
            var taken = 0
            for (l in cands) {
                if (taken >= cap.perParent || used >= cap.perLayer) {
                    hidden++
                    continue
                }
                depthOf[l.to] = d
                nodes.add(LayerNode(l.to, d, p, l.type))
                next.add(l.to)
                taken++
                used++
            }
        }
        frontier = next
    }
    return Layered(center, nodes, hidden)
}

/** 数一下某个父节点在这一层"本来能带出几个"（层满时把它们全记成未展开）。 */
private fun countCandidates(
    parent: String,
    center: String,
    depthOf: Map<String, Int>,
    linksOf: (String) -> List<Link>,
): Int {
    val pd = depthOf[parent] ?: 1
    return linksOf(parent)
        .map { it.to }
        .distinct()
        .count { c -> c != center && c !in depthOf && outward(c, parent, pd, depthOf, linksOf) }
}

/**
 * 方向判据：c 是否在 parent 的**外侧**。
 *
 * 「外侧」= c 不与任何一个比 parent 更靠近中心的节点相邻（parent 自己除外）。
 * 落在父子之间的那个节点，恰好同时挨着 parent 和某个更内层的节点，于是被排除——
 * 这就是用户说的「B 左边的节点不显示，不然和中心那一圈冲突」。
 */
private fun outward(
    c: String,
    parent: String,
    parentDepth: Int,
    depthOf: Map<String, Int>,
    linksOf: (String) -> List<Link>,
): Boolean {
    for (l in linksOf(c)) {
        val d = depthOf[l.to] ?: continue
        if (d < parentDepth && l.to != parent) return false
    }
    return true
}

/** 极坐标布局的结果。 */
data class RadialLayout(
    val positions: Map<String, Pt>,
    val boxes: Map<String, Box>,
    val centerBox: Box,
    val cx: Float,
    val cy: Float,
    val hidden: Int,
    val edges: List<BrainEdge>,
    val depths: Map<String, Int>,
)

/**
 * 把展开结果摆到画布上。
 *
 * @param measure 正常字号（环 1）
 * @param measureDeep 深层字号（环 2+）；和 [deepScale] 一起决定盒子宽度与内边距
 * @param innerScale 环 1 相对正常档要不要再缩一点（层数越多缩得越多，给外圈腾位置）
 */
fun layoutRadial(
    layered: Layered,
    vw: Float,
    vh: Float,
    measure: TextWidth,
    measureDeep: TextWidth,
    capN: Float,
    deepScale: Float,
    innerScale: Float = 1f,
    scale: Float = 1f,
    /** 顶部净空：画布上面还有目标导轨 */
    padTop: Float = 10f,
    /** 底部净空：图例、子图缩略图、缩放/搜索/显示那一排都在下面，不许压上去 */
    padBottom: Float = 92f,
): RadialLayout {
    val cx = vw / 2f
    // 中心在"可用区"里居中，而不是整块画布：否则底部那一条永远被操作件盖住
    val cy = padTop + (vh - padTop - padBottom) / 2f
    val centerBox = BrainConst.fitTitle(layered.center, true, capN, measure, scale)
    // 每层往外推的距离：横向以"中心 + 一个胶囊"为底线，纵向可以更激进
    val dx = maxOf(centerBox.w / 2f + capN / 2f + 12f, 96f) * innerScale
    val dy = maxOf(centerBox.h / 2f + 34f + 16f, 84f) * innerScale

    val positions = LinkedHashMap<String, Pt>()
    val boxes = LinkedHashMap<String, Box>()
    val depths = HashMap<String, Int>()
    val edges = ArrayList<BrainEdge>()
    fun obstacles(): List<Pair<Pt, Box>> {
        val out = ArrayList<Pair<Pt, Box>>(positions.size + 1)
        out.add(Pt(cx, cy) to centerBox)
        positions.forEach { (t, p) -> out.add(p to boxes.getValue(t)) }
        return out
    }
    fun fits(p: Pt, b: Box): Boolean {
        // 左右留 8dp：实测 4dp 时贴边的胶囊看起来像被切掉了
        if (p.x - b.w / 2 < 8f || p.x + b.w / 2 > vw - 8f) return false
        if (p.y - b.h / 2 < padTop || p.y + b.h / 2 > vh - padBottom) return false
        for ((op, ob) in obstacles()) {
            val gapX = abs(p.x - op.x) - (b.w + ob.w) / 2
            val gapY = abs(p.y - op.y) - (b.h + ob.h) / 2
            // 两个方向都有重叠才算撞：胶囊是横向的，只在 X 上压着不算
            if (gapX < 6f && gapY < 6f) return false
        }
        return true
    }

    // 角度基准：沿用旧语义（父级在左、子级在右、关联上下分散）
    val baseAngle = HashMap<String, Float>()
    // 同桶内的兄弟按序铺开，避免全挤在同一个角度上；桶之间按语义分居左右/上下
    layered.nodes.filter { it.depth == 1 }.groupBy { it.bucket }.forEach { (bucket, group) ->
        if (bucket == Bucket.JUMP) {
            // 关联节点**必须上下对半分**（S87 实测修）：原来按 group.first() 取一次基角，
            // 于是整组都落到同一侧——实测上半屏全空、所有关联节点堆在下面。
            val half = (group.size + 1) / 2
            group.forEachIndexed { i, n ->
                val down = i < half
                val k = if (down) i else i - half
                val cnt = if (down) half else group.size - half
                // 屏幕坐标里 sin 为正 = 往下：90° 是下方，270° 是上方
                val a0 = if (down) 90f else 270f
                val step = if (cnt <= 1) 0f else min(30f, 60f / (cnt - 1))
                baseAngle[n.title] = a0 + (k - (cnt - 1) / 2f) * step
            }
        } else {
            val a0 = bucketAngle(bucket, group.first().title)
            // 扇面放宽到 150°（S87 实测修）：只按 ±24° 摊，十来个子节点全挤在右侧，
            // 上半屏整整空着——而手机是竖的，竖向才是空间最多的方向。
            val step = if (group.size <= 1) 0f else min(30f, 150f / (group.size - 1))
            group.forEachIndexed { i, n ->
                baseAngle[n.title] = a0 + (i - (group.size - 1) / 2f) * step
            }
        }
    }

    val dStep = 14f
    var clipped = 0
    for (n in layered.nodes) {
        depths[n.title] = n.depth
        val deep = n.depth >= 2
        val b = if (deep) {
            BrainConst.fitTitle(n.title, false, capN * 0.78f, measureDeep, deepScale)
        } else {
            BrainConst.fitTitle(n.title, false, capN, measure, scale)
        }
        // 环 1 的"父"是中心，中心没有角度（也不该有）——这里必须用**这个节点自己的**
        // 预分配角度。曾经写成 baseAngle[n.parent]，于是环 1 全部拿到兜底 90°，
        // 整圈节点被塞到正下方，上半屏全空（实测踩到）。
        val parentAngle = if (n.depth == 1) {
            baseAngle[n.title] ?: 90f
        } else {
            baseAngle[n.parent] ?: angleOf(n.parent, layered, positions, cx, cy)
        }
        // 候选角度：先原地，再左右各让 14°/28°/42°；最后试正上/正下（竖屏那边空间最大）
        val angles = floatArrayOf(
            0f, 14f, -14f, 28f, -28f, 42f, -42f, 70f, -70f,
        )
        var placed = false
        var chosen: Pt? = null
        for (da in angles) {
            val a = Math.toRadians((parentAngle + da).toDouble())
            for (k in 0..4) {
                val r = n.depth + k * 0.42f
                val px = (cx + dx * r * cos(a)).toFloat()
                val py = (cy + dy * r * sin(a)).toFloat()
                val p = Pt(px, py)
                if (fits(p, b)) {
                    chosen = p
                    baseAngle[n.title] = parentAngle + da
                    placed = true
                    break
                }
            }
            if (placed) break
        }
        if (chosen == null) {
            clipped++
            continue
        }
        positions[n.title] = chosen
        boxes[n.title] = b
        edges.add(BrainEdge(n.parent, n.title, n.edgeType))
    }
    return RadialLayout(
        positions = positions,
        boxes = boxes,
        centerBox = centerBox,
        cx = cx,
        cy = cy,
        hidden = layered.hidden + clipped,
        edges = edges,
        depths = depths,
    )
}

/**
 * 环 1 的方向基准角（度）：父级 180°（左）、子级 0°（右）、关联上下交替。
 * 沿用旧带式布局的语义，用户换到多层时不会「左右颠倒」。
 */
private fun bucketAngle(bucket: Bucket, title: String): Float = when (bucket) {
    Bucket.PARENT -> 180f
    Bucket.CHILD -> 0f
    // 关联上下交替：靠标题哈希稳定决定，不会每次重排都换边。
    // 注意屏幕坐标里 sin 为正 = **往下**，所以 90° 是下方、270° 是上方。
    Bucket.JUMP -> if (title.hashCode() and 1 == 0) 90f else 270f
}

/** 深层节点的父角度：父已经放过就用父的角度，否则从父的位置反推。 */
private fun angleOf(
    parent: String,
    layered: Layered,
    positions: Map<String, Pt>,
    cx: Float,
    cy: Float,
): Float {
    val p = positions[parent] ?: return 90f
    return Math.toDegrees(kotlin.math.atan2((p.y - cy).toDouble(), (p.x - cx).toDouble())).toFloat()
}

/**
 * 这块屏幕最多能展开几层（S87）。
 *
 * 用户的要求是「屏幕大的能看得更远」，所以上限必须**由屏幕算**，不是写死 3 层：
 * 半径够不够再放一圈，取决于短边的一半能容下几个层间距。
 *
 * 手机竖屏 + 标准字号 → 2 层；切到「全图」档（0.72）→ 3 层；
 * 平板/横屏自然多一层。上限 3 是因为再深字号就到 9sp 以下，只剩字的形状了。
 */
fun maxDepthFor(vw: Float, vh: Float, scale: Float): Int {
    val radius = minOf(vw, vh) / 2f - 8f
    val step = 84f * scale
    return (radius / step).toInt().coerceIn(1, 3)
}
