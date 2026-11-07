package com.qql2.condense.brain

import kotlin.math.max
import kotlin.math.min

/**
 * 方向性多层展开 + **竖向树**布局（S89 重做 S87 的极坐标版本）。
 *
 * ## 为什么推倒重来
 *
 * S87 用的是极坐标扇形，并且允许每个节点 ±14°…±70° 的角度偏移去抢位置。
 * 一旦允许偏移，「父在左、子在右」就不再是不变量——位置退化成"哪有空放哪"。
 * 用户拿真机截图指着问：为什么「知识→技能→学习」往上长、「巩固」这个子话题却在右上、
 * 「编码」在右下、「贮存于个体内的知识」在左下？**四个方向都有子话题，位置不再编码关系。**
 *
 * ## 现在的不变量（四条，全部有单测）
 *
 * 1. **父链永远在中心之上，子链永远在中心之下**——y 的符号就是关系方向，
 *    不存在"父在右上"这种中间态。
 * 2. **关联节点永远在左右两列**，不跟主链混排；纵向锚定在它所连的那个节点那一行。
 * 3. **同侧代际严格单调**：父侧第 k+1 代一定比第 k 代更靠上（子侧同理）。
 * 4. **边只连相邻代**：父侧边在上半区、子侧边在下半区、关联边横着出去，都不穿过中心。
 *
 * ## 为什么竖着
 *
 * 411dp 宽的手机上：中心胶囊 ~150dp，左右各剩 ~130dp，横着排两代放不下（字要压到 7sp）；
 * 竖向有 ~900dp，排 4–5 代很宽裕。方向轴的**符号**比它的绝对朝向重要——
 * 只要"父在上、子在下"始终成立，这张图就能读。
 *
 * ## 展开规则（比 S87 更严）
 *
 * - UP 侧只沿「父」边继续展开（一路追溯祖先），DOWN 侧只沿「子」边（一路延伸后代），
 *   两侧互不越界；
 * - 关联节点只展开一层，它的子节点计入「未展开」——关联是弱关系，
 *   展开它会把图撑成一张网，而用户要看的是主链条。
 */

/** 节点在中心的哪一侧。y 的符号 = 关系方向，这是整个布局的地基。 */
enum class Side { UP, DOWN, SIDE }

/** 一条邻居引用（出边/入边已合并，保留类型与方向用于着色和标签）。 */
data class Link(val to: String, val type: String, val dir: String)

/** 展开出来的一个节点。`gen` = 同侧代际，1 是紧贴中心的那一代。 */
data class LayerNode(
    val title: String,
    val parent: String,
    val edgeType: String,
    val dir: String,
    val side: Side,
    val gen: Int,
)

/** 展开结果。 */
data class Layered(
    val center: String,
    val nodes: List<LayerNode>,
    /** 因为配额/方向/放不下而没进图的节点数——图例要如实说 */
    val hidden: Int,
)

/** 一层一层往下展开时的配额。 */
data class LayerCaps(val perParent: Int, val perLayer: Int)

/**
 * 从中心按方向展开 [depth] 层。
 *
 * @param ring1 第一圈（已由 [buildNeighbors] 选好、排好序）。**顺序即优先级**：
 *              越靠前越不容易被配额刷掉，沿用「来路提首位 = 免疫裁剪」的老规则。
 * @param linksOf 某节点的全部邻居（出边 + 入边，调用方已合并）
 * @param caps 每一层的配额；下标 0 对应第 1 层
 */
fun expandLayered(
    center: String,
    ring1: List<Neighbor>,
    linksOf: (String) -> List<Link>,
    depth: Int,
    caps: List<LayerCaps>,
): Layered {
    val cap1 = caps.getOrNull(0) ?: LayerCaps(24, 24)
    val picked1 = ring1.take(cap1.perLayer)
    val nodes = ArrayList<LayerNode>(picked1.size + 8)
    val seen = HashSet<String>()
    seen.add(center)
    for (n in picked1) {
        if (!seen.add(n.title)) continue
        nodes.add(
            LayerNode(
                title = n.title,
                parent = center,
                edgeType = n.edgeType,
                dir = n.dir,
                side = when (n.bucket) {
                    Bucket.PARENT -> Side.UP
                    Bucket.CHILD -> Side.DOWN
                    Bucket.JUMP -> Side.SIDE
                },
                gen = 1,
            ),
        )
    }
    var hidden = (ring1.size - picked1.size).coerceAtLeast(0)
    if (depth <= 1) return Layered(center, nodes, hidden)
    // 关联节点的邻居不展开，但要**如实记账**——它们不进 frontier，
    // 所以这段必须在循环外单独数，否则「未展开」会少算（写错过一次）
    for (n in nodes.filter { it.side == Side.SIDE }) {
        hidden += linksOf(n.title).count { it.to != center && it.to !in seen }
    }

    // 只让主链节点继续展开：关联节点是弱关系，展开它会把图撑成网
    var frontier = nodes.filter { it.side != Side.SIDE }
    for (d in 2..depth) {
        if (frontier.isEmpty()) break
        val cap = caps.getOrNull(d - 1) ?: LayerCaps(3, 8)
        val next = ArrayList<LayerNode>()
        var used = 0
        for (p in frontier) {
            // 同向边才算"继续往外"：父侧只认父边、子侧只认子边
            val want = when (p.side) {
                Side.UP -> Bucket.PARENT
                Side.DOWN -> Bucket.CHILD
                // 关联节点不进 frontier，这里只是防御性兜底
                Side.SIDE -> continue
            }
            val cands = linksOf(p.title)
                .filter { l -> l.to != center && l.to !in seen && classify(l.type, l.dir) == want }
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
                if (!seen.add(l.to)) continue
                val child = LayerNode(
                    title = l.to,
                    parent = p.title,
                    edgeType = l.type,
                    dir = l.dir,
                    side = p.side,
                    gen = p.gen + 1,
                )
                nodes.add(child)
                next.add(child)
                taken++
                used++
            }
        }
        frontier = next
    }
    return Layered(center, nodes, hidden)
}

/** 竖向树布局的结果。 */
data class VerticalLayout(
    val positions: Map<String, Pt>,
    val boxes: Map<String, Box>,
    val centerBox: Box,
    val cx: Float,
    val cy: Float,
    val hidden: Int,
    val edges: List<BrainEdge>,
    /** 每个节点的代际（给绘制层调线宽/透明度用） */
    val depths: Map<String, Int>,
)

/**
 * 三列竖向树：中列父子链（父上子下），左右两列关联。
 *
 * @param capN 普通胶囊最大宽（已含 zoom 系数）
 * @param deepScale 深层（第 2 代起）与关联节点的缩放档
 */
fun layoutVertical(
    layered: Layered,
    vw: Float,
    vh: Float,
    measure: TextWidth,
    measureDeep: TextWidth,
    capN: Float,
    deepScale: Float,
    scale: Float,
    padTop: Float = 16f,
    padBottom: Float = 92f,
    /** 关系标签的实际尺寸（dp）。布局要**给标签留出空位**，不然它会因为压到节点而消失。 */
    labelW: Float = 0f,
    labelH: Float = 0f,
): VerticalLayout {
    val centerBox = BrainConst.fitTitle(layered.center, true, capN, measure, scale)
    // 主列可能左宽右窄（某一侧没有关联节点），中心跟着主列中线走
    var cx = vw / 2f

    // 三列的宽度预算：关联列**贴着屏幕边距**，主列吃掉剩下的。
    // 第一版把关联列放在"主列外沿再往外"，结果右侧那列只离屏幕边 2dp，
    // 看起来像被切掉（真机截图确认过）。现在改成从边距往里算。
    val margin = 10f
    // 横向要给标签留出整段缝：标签宽度 + 8dp，但别把关联列挤成"两字一行"。
    // 上限 30dp 是实测：再多就从关联列身上割肉，标题会碎成两个字一行。
    val sideGap = if (labelW > 0f) labelW.coerceIn(10f, 22f) + 8f else 8f
    // **按需占列**（S91）：只在真的有节点的那一侧留出关联列。
    // 之前不管有没有关联节点都把左右两列扣掉，主列白白少掉 200dp——
    // 三个同级父节点挤不进一行，只能竖着摞成一条"假链条"（真机上看着像三代）。
    val sideNodes = layered.nodes.filter { it.side == Side.SIDE }
    val leftNodes = ArrayList<LayerNode>()
    val rightNodes = ArrayList<LayerNode>()
    for (n in sideNodes) if (n.title.hashCode() and 1 == 0) leftNodes.add(n) else rightNodes.add(n)
    while (leftNodes.size > rightNodes.size + 1) rightNodes.add(leftNodes.removeAt(leftNodes.lastIndex))
    while (rightNodes.size > leftNodes.size + 1) leftNodes.add(rightNodes.removeAt(rightNodes.lastIndex))

    // 关联列宽按**实际最长标题**收缩（S93）：只有一两个短标题时不再白占 20% 屏宽，
    // 省下来的都给主列——主列越宽，一行放得下越多，行数越少，纵向也越松。
    val sideNeedW = sideNodes.maxOfOrNull {
        BrainConst.fitTitle(it.title, false, 92f, measureDeep, deepScale).w
    } ?: 92f
    var sideColW = min(92f, max(56f, sideNeedW + 6f))

    val minMain = max(140f, centerBox.w + 10f)
    fun mainBounds(): Pair<Float, Float> {
        val l = margin + if (leftNodes.isNotEmpty()) sideColW + sideGap else 0f
        val r = vw - margin - if (rightNodes.isNotEmpty()) sideColW + sideGap else 0f
        return l to r
    }
    while ((mainBounds().second - mainBounds().first) < minMain && sideColW > 48f) sideColW -= 2f
    val (mainLeft, mainRight) = mainBounds()
    val mainW = max(120f, mainRight - mainLeft)
    cx = (mainLeft + mainRight) / 2f
    val capMain = min(capN, mainW)
    // 纵向同理：标签的高度决定两代之间最小要留多宽
    // 可用高度（扣掉上下留白与中心自身）：垂直分配的唯一预算
    val availH = vh - padTop - padBottom - centerBox.h
    val gapMin = max(12f * scale, if (labelH > 0f) labelH + 8f else 0f)
    // 同代放不下时会被拆成多行。这两类"缝"必须长得不一样（S95）：
    // 一样的话，「兄弟换行」和「父子换层」在图上完全同形，
    // 用户就会把两个平行的节点读成一条链（实测投诉原话）。
    val tightGap = 6f * scale
    // 上限只是"别把两代拉成一根面条"的保险：行少时 gap 自然变大，这是**想要的**
    // （用户原话「上下有大片空白」——把富余留在那儿不用才是问题）。
    // 取可用高的 34%：9 个节点那种密度也能完全铺满；只有两三个节点时仍会被它截住，
    // 那时留白是节点太少，不是布局偷懒。
    val gapMax = max(112f, availH * 0.34f)
    val lineGap = 6f * scale

    fun boxOf(n: LayerNode): Box = when {
        n.side == Side.SIDE ->
            BrainConst.fitTitle(n.title, false, sideColW - 6f, measureDeep, deepScale)
        n.gen == 1 -> BrainConst.fitTitle(n.title, false, capMain, measure, scale)
        else -> BrainConst.fitTitle(n.title, false, capMain * 0.92f, measureDeep, deepScale)
    }

    val boxes = LinkedHashMap<String, Box>()
    for (n in layered.nodes) boxes[n.title] = boxOf(n)

    // **同级优先并排**（S95）：一代放不下就折行，可"折行"在竖排布局里长得和
    // "下一代"一模一样——用户就是这么把两个平行节点读成一条链的。
    // 所以先试一次：把这一代的框压窄到刚好一行，压不到下限才允许折行。
    run {
        val groups = layered.nodes.filter { it.side != Side.SIDE }.groupBy { it.side to it.gen }
        for ((_, items) in groups) {
            val n = items.size
            if (n < 2) continue
            val sumW = items.sumOf { boxes.getValue(it.title).w.toDouble() }.toFloat()
            if (sumW + lineGap * (n - 1) <= mainW) continue   // 本来就放得下
            val cap = (mainW - lineGap * (n - 1)) / n
            // 下限（S99 恢复 S97 的 0.55；S98 曾降到 0.25）：
            // 折行确实会增加深层连线交叉，但把框压到 ~43dp/个，fitTitle 会把标题
            // 折成三行 + 省略号，节点成细长竖条 —— 用户读不出内容，「显示了 8 个」
            // 并没有真的多显示信息。宽度是内容的下限，不拿来换数量。
            // 空间利用率改由「深层代横向铺开到空槽」解决（见 placeChain）。
            if (cap < capMain * 0.55f) continue
            for (it in items) {
                boxes[it.title] = if (it.gen == 1) {
                    BrainConst.fitTitle(it.title, false, cap, measure, scale)
                } else {
                    BrainConst.fitTitle(it.title, false, cap, measureDeep, deepScale)
                }
            }
        }
    }

    /** 一行放不下就拆成多行（同代第 2 行，视觉上仍相邻且同侧）。 */
    fun packLines(items: List<LayerNode>, maxW: Float): List<List<LayerNode>> {
        val out = ArrayList<ArrayList<LayerNode>>()
        var cur = ArrayList<LayerNode>()
        var w = 0f
        for (it in items) {
            val bw = boxes.getValue(it.title).w + lineGap
            if (cur.isNotEmpty() && w + bw - lineGap > maxW) {
                out.add(cur); cur = ArrayList(); w = 0f
            }
            cur.add(it); w += bw
        }
        if (cur.isNotEmpty()) out.add(cur)
        return out
    }

    /**
     * 一条**视觉行**：拆行之后的一行。
     *
     * 垂直预算必须按它算而不是按"代数"算：一代 6 个节点在窄屏上会折成 2 行，
     * 按代数算会少算一半高度，最后就是把节点压到中心上。
     */
    data class VLine(val side: Side, val gen: Int, val items: List<LayerNode>, val h: Float)

    var lines = ArrayList<VLine>().apply {
        for (side in listOf(Side.UP, Side.DOWN)) {
            val gens = layered.nodes.filter { it.side == side }.map { it.gen }.distinct().sorted()
            for (g in gens) {
                val items = layered.nodes.filter { it.side == side && it.gen == g }
                for (line in packLines(items, mainW)) {
                    add(VLine(side, g, line, line.maxOf { boxes.getValue(it.title).h }))
                }
            }
        }
    }
    var clipped = 0

    fun linesOf(side: Side): List<VLine> = lines.filter { it.side == side }

    fun dropOutermost(side: Side) {
        val maxGen = linesOf(side).maxOfOrNull { it.gen } ?: return
        val gone = linesOf(side).filter { it.gen == maxGen }
        lines = ArrayList(lines.filter { !(it.side == side && it.gen == maxGen) })
        clipped += gone.sumOf { it.items.size }
    }

    /** 这一侧按给定 gap 排下来要多高。**同代折行只算 [tightGap]**，不占代际缝。 */
    fun sideHeight(side: Side, g: Float): Float {
        val ls = linesOf(side)
        if (ls.isEmpty()) return 0f
        var h = 0f
        var prevGen = -1
        for ((i, l) in ls.withIndex()) {
            h += l.h
            h += when {
                i == 0 -> g                    // 与中心之间那一缝
                l.gen == prevGen -> tightGap   // 同一代的第二行：紧挨着上面那行
                else -> g                      // 换一代：这才是"父子距离"
            }
            prevGen = l.gen
        }
        return h
    }

    /** 这一侧有几个**代际缝**（含与中心那一缝）。同代折行不占 gap。 */
    fun sideGapCount(side: Side): Int = linesOf(side).map { it.gen }.distinct().size

    /** 这一侧有几处「同代折行」。 */
    fun sideTightCount(side: Side): Int {
        val ls = linesOf(side)
        var n = 0
        for (i in ls.indices) if (i > 0 && ls[i].gen == ls[i - 1].gen) n++
        return n
    }

    fun minHeight(side: Side): Float = sideHeight(side, gapMin)

    // 放不下就从**最外层**开始丢：保住靠近中心的语义层。
    // 两侧共享同一块高度，所以先丢"更高的那侧"，丢到比对面矮再换边——
    // 各自独立判断会导致一边堆满、一边被砍光。
    while (minHeight(Side.UP) + minHeight(Side.DOWN) > availH) {
        val up = minHeight(Side.UP)
        val dn = minHeight(Side.DOWN)
        when {
            up <= 0f && dn <= 0f -> break
            up >= dn && up > 0f -> dropOutermost(Side.UP)
            dn > 0f -> dropOutermost(Side.DOWN)
            up > 0f -> dropOutermost(Side.UP)
            else -> break
        }
    }

    // ── 垂直分配 + 冲突重排（S93 / S98）────────────────────────────────
    // 旧版把中心钉在可用区正中，再用 gapMax 封顶每个缝；现在反过来解：
    // 父子两侧共用一个缝宽，由可用高度反解 gap。
    //
    // S98：**裁剪必须参与重排**。以前裁剪发生在摆位之后，间距却仍按裁剪前的
    // 行数算，被裁节点留下"幽灵行"——测试机上就看到中间一大片空白、只画了
    // 3 个第二层节点。现在裁掉一个就从 lines 里摘掉，用剩下的行重算 gap / cy
    // 再摆一次，空间立刻被还回去；下一轮还可能把原本冲突的节点重新排开。
    var positions = LinkedHashMap<String, Pt>()
    var depths = HashMap<String, Int>()
    var edges = ArrayList<BrainEdge>()
    var cy = padTop + availH / 2f + centerBox.h / 2f
    var gap = gapMin
    var conflictDropped = 0

    /**
     * 一行的横向分配（S99）。
     *
     * 以前整行居中、`spread` 封顶 46dp：一行只有两三个节点时必然缩在画面中轴，
     * 两侧空出一大片；而且 x 与父节点完全无关 —— 深层节点全挤在中间，
     * 上一层里「没有子节点的那些父」对应的横向槽位白白浪费。
     *
     * 现在三步，**只改 x，不改 y、不改框宽**：
     * 1. 理想 x：第一层均匀铺满主列；深层取父节点的 x（父代已按 gen 升序摆好）。
     * 2. 多父时把父的相对次序/间距**整体拉伸铺满主列**；同一父的多个孩子则
     *    均匀铺满整行 —— 两种情况都会借走两侧空槽，正是用户说的
     *    「往没有第三层节点的空间横向铺开」。
     * 3. 按理想 x 稳定排序后一维推挤消重叠（保序 ⇒ 父子边不交叉），越界整体平移。
     *
     * 空间靠**位置**换，不靠缩节点：S98 那种 43dp 竖条不会再出现。
     */
    fun rowX(l: VLine): List<Float> {
        val n = l.items.size
        if (n == 0) return emptyList()
        val ws = l.items.map { boxes.getValue(it.title).w }
        val sumW = ws.sum()

        // 主列被两条关联列挤到比某个框还窄时，上下界会颠倒；
        // Kotlin 的 coerceIn 遇到 from > to 会直接抛 IllegalArgumentException。
        // 旧代码没有横向 clamp（越界交给 inside 静默裁掉），这里必须自己兜住。
        fun clampX(v: Float, w: Float): Float {
            val a = mainLeft + w / 2f
            val b = mainRight - w / 2f
            return if (a <= b) v.coerceIn(a, b) else cx
        }

        // 第一层保持原逻辑（居中 + spread 封顶），不动已验证的层级不变量。
        // 用户抱怨的是深层节点缩在中间、两侧空着，改的只是深层。
        if (l.gen <= 1) {
            val spread = if (n > 1) ((mainW - sumW) / n).coerceIn(lineGap, 46f) else lineGap
            val totalW = sumW + spread * (n - 1)
            var x = cx - totalW / 2f
            return List(n) { i ->
                val c = x + ws[i] / 2f
                x += ws[i] + spread
                c
            }
        }

        val lo = mainLeft + ws[0] / 2f
        val hi = max(lo, mainRight - ws[n - 1] / 2f)
        // 一行只有一个深层节点：没有"空槽"可借，铺满只会把它钉到屏幕边缘、
        // 把边斜拉成一根长线。跟着父走（近竖直）才读得出关系（模拟器截图实测）。
        if (n == 1) {
            val px = positions[l.items[0].parent]?.x ?: cx
            return listOf(clampX(px, ws[0]))
        }
        // 深层以**父节点 x**为理想位置：父代已按 gen 升序摆好，这里必然取得到。
        val px = l.items.map { positions[it.parent]?.x ?: cx }
        val minP = px.minOrNull() ?: cx
        val maxP = px.maxOrNull() ?: cx
        val anchor = if (maxP - minP > 1f) {
            // 多个父：保留父的相对次序与间距，整体拉伸铺满主列 → 借走两侧空槽
            px.map { lo + (it - minP) / (maxP - minP) * (hi - lo) }
        } else {
            // 只有一个父有孩子：它的孩子们均匀铺满整行
            List(n) { i -> lo + (hi - lo) * i / max(1, n - 1) }
        }
        // 稳定保序：理想 x 相同时保持展开顺序（= 父顺序），边才不会交叉
        val order = (0 until n).sortedWith(compareBy<Int> { anchor[it] }.thenBy { it })
        val xs = FloatArray(n)
        var prevRight = Float.NEGATIVE_INFINITY
        for (idx in order) {
            val w = ws[idx]
            val ideal = clampX(anchor[idx], w)
            xs[idx] = max(ideal, prevRight + lineGap + w / 2f)
            prevRight = xs[idx] + w / 2f
        }
        val left = xs[order.first()] - ws[order.first()] / 2f
        val right = xs[order.last()] + ws[order.last()] / 2f
        var shift = 0f
        if (right > mainRight) shift = mainRight - right
        if (left + shift < mainLeft) shift = mainLeft - left
        return List(n) { xs[it] + shift }
    }

    // 主列：从中心往上/往下铺。**父侧只往上、子侧只往下**——整个布局的地基。
    fun placeChain(side: Side) {
        val ls = linesOf(side).sortedBy { it.gen }
        var cursor = if (side == Side.UP) cy - centerBox.h / 2f else cy + centerBox.h / 2f
        var prevGen = -1
        for (l in ls) {
            // 同一代的第二行紧挨上一行；换一代才用 gap（S95：别把兄弟读成父子）
            val step = if (prevGen == l.gen) tightGap else gap
            prevGen = l.gen
            cursor += if (side == Side.UP) -step else step
            val xs = rowX(l)
            val rowCy = if (side == Side.UP) cursor - l.h / 2f else cursor + l.h / 2f
            for ((i, n) in l.items.withIndex()) {
                positions[n.title] = Pt(xs[i], rowCy)
                depths[n.title] = n.gen
                edges.add(BrainEdge(n.parent, n.title, n.edgeType, n.dir))
            }
            cursor = if (side == Side.UP) cursor - l.h else cursor + l.h
        }
    }

    // 关联：左右两列，纵向锚定在它所连的那个节点那一行
    fun placeSides() {
        fun place(list: List<LayerNode>, x: Float) {
            var cursor = padTop
            for (n in list.sortedBy { positions[it.parent]?.y ?: cy }) {
                val b = boxes.getValue(n.title)
                val anchor = (positions[n.parent]?.y ?: cy) - b.h / 2f
                val y = max(anchor, cursor)
                positions[n.title] = Pt(x, y + b.h / 2f)
                depths[n.title] = n.gen + 1
                edges.add(BrainEdge(n.parent, n.title, n.edgeType, n.dir))
                cursor = y + b.h + lineGap
            }
        }
        if (leftNodes.isNotEmpty()) place(leftNodes, margin + sideColW / 2f)
        if (rightNodes.isNotEmpty()) place(rightNodes, vw - margin - sideColW / 2f)
    }

    fun relayout() {
        val rowsH = lines.sumOf { it.h.toDouble() }.toFloat()
        val tightSum = tightGap * (sideTightCount(Side.UP) + sideTightCount(Side.DOWN))
        val nGaps = sideGapCount(Side.UP) + sideGapCount(Side.DOWN)
        gap = if (nGaps == 0) {
            gapMin
        } else {
            ((availH - rowsH - tightSum) / nGaps).coerceIn(gapMin, gapMax)
        }
        val upNeed = sideHeight(Side.UP, gap)
        val downNeed = sideHeight(Side.DOWN, gap)
        val free = (availH - upNeed - downNeed).coerceAtLeast(0f)
        cy = padTop + upNeed + free / 2f + centerBox.h / 2f
        positions = LinkedHashMap()
        depths = HashMap()
        edges = ArrayList()
        placeChain(Side.UP)
        placeChain(Side.DOWN)
        placeSides()
    }

    fun conflicts() = pruneCrossings(
        positions = positions,
        sizes = boxes.mapValues { NodeRect(it.value.w, it.value.h) },
        edges = edges,
        depths = depths,
        center = layered.center,
        cx = cx,
        cy = cy,
    )

    for (round in 0 until 4) {
        relayout()
        val bad = conflicts()
        if (bad.isEmpty()) break
        // 摘掉冲突节点（含后代）后**用剩下的行重算**：这是空间还回去的关键。
        // 重排之后原来冲突的节点可能就散开了，所以下一轮要重新判而不是直接丢。
        val next = ArrayList<VLine>(lines.size)
        for (l in lines) {
            val kept = l.items.filter { it.title !in bad }
            if (kept.isNotEmpty()) {
                next.add(l.copy(items = kept, h = kept.maxOf { boxes.getValue(it.title).h }))
            }
        }
        leftNodes.removeAll { it.title in bad }
        rightNodes.removeAll { it.title in bad }
        if (next.size == lines.size) break   // 没摘掉行（全在关联列），防死循环
        lines = next
        conflictDropped += bad.size
    }
    relayout()
    val finalBad = conflicts()

    // 越界的如实裁掉（宁裁不压）
    val inside = positions.entries.filter { (t, p) ->
        if (t in finalBad) return@filter false
        val b = boxes.getValue(t)
        p.x - b.w / 2 >= 2f && p.x + b.w / 2 <= vw - 2f &&
            p.y - b.h / 2 >= padTop - 2f && p.y + b.h / 2 <= vh - padBottom + 2f
    }.map { it.key }.toSet()

    return VerticalLayout(
        positions = positions.filterKeys { it in inside },
        boxes = boxes.filterKeys { it in inside },
        centerBox = centerBox,
        cx = cx,
        cy = cy,
        hidden = layered.hidden + clipped + conflictDropped + positions.size - inside.size,
        edges = edges.filter {
            it.to in inside && (it.from == layered.center || it.from in inside)
        },
        depths = depths.filterKeys { it in inside },
    )
}

/** 主列可用宽度 = 视口宽 - 两侧边距 - 两条关联列（含它们与主列之间的缝）。 */
private fun mainW0(vw: Float, margin: Float, col: Float, gap: Float): Float =
    vw - 2f * margin - 2f * (col + gap)

/**
 * 这块屏幕最多能展开几代（S89）。
 *
 * 竖向树之后，层数上限由**竖向**余量决定：上下各能排几行。
 * 上限仍是 3：再深字号要到 9sp 以下，只剩字的形状。
 */
fun maxDepthFor(vw: Float, vh: Float, scale: Float): Int {
    val half = (vh - 102f) / 2f
    val rowH = 64f * scale
    return (half / rowH).toInt().coerceIn(1, 3)
}
