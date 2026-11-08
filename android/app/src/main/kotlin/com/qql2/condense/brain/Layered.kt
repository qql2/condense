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
 * @param ring1 第一圈（已由 [buildNeighbors] 选好、排好序）。**顺序即优先级**，
 *              而这个顺序**只由数据决定，与来路无关**（S103）：同一张中心图，
 *              不管从哪个节点走进来，排出来的顺序必须一模一样 —— 否则图会「变」。
 * @param keep 这一路必须留下的节点（来路节点）。唯一允许影响结果的例外：
 *             它只在**配额真的装不下**时插队，其余情况一概不动顺序。
 * @param linksOf 某节点的全部邻居（出边 + 入边，调用方已合并）
 * @param caps 每一层的配额；下标 0 对应第 1 层
 */
fun expandLayered(
    center: String,
    ring1: List<Neighbor>,
    linksOf: (String) -> List<Link>,
    depth: Int,
    caps: List<LayerCaps>,
    keep: Set<String> = emptySet(),
): Layered {
    val cap1 = caps.getOrNull(0) ?: LayerCaps(24, 24)
    val picked1 = run {
        val take = ring1.take(cap1.perLayer).toMutableList()
        // 来路节点被配额刷掉了才能插队（正常情况下它本来就在里面，顺序一点不动）
        if (keep.isNotEmpty() && take.none { it.title in keep }) {
            val rescue = ring1.firstOrNull { it.title in keep && take.none { t -> t.title == it.title } }
            if (rescue != null) {
                if (take.isNotEmpty()) take[take.lastIndex] = rescue else take.add(rescue)
            }
        }
        take
    }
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
    // 「还有 N 个未展开」的 N 是什么（S105）
    //
    // 旧口径是「这次展开因为配额/冲突没画出来的个数」。它有个致命问题：
    // 档位越低，压根不去尝试展开，N 就是 0；档位越高，尝试得多、失败也多，N 反而变大。
    // 于是真机上出现「全图说还有 1 个，标准说一个都没有」——用户直接读成 bug。
    //
    // 现在的口径是**存在但没画出来的相关节点数**：从中心沿关系走遍整个可达子图，
    // 减去已经放进图里的。它天然单调——画得越多，剩下的越少；
    // 也和 BrainLayoutTest 里那条「hidden 必须等于 全部 - 画出来的」一致。
    fun countUnshown(): Int {
        val visited = HashSet<String>(seen)
        visited.add(center)
        // **从所有已知节点一起出发**：只从中心走的话，一到「已经画出来的那些」
        // 就被当成走过了不再展开，永远看不到它们外面还有谁（写错过一次）。
        val queue = ArrayDeque(visited)
        var n = 0
        while (queue.isNotEmpty()) {
            val t = queue.removeFirst()
            for (l in linksOf(t)) {
                if (!visited.add(l.to)) continue
                n++
                if (n >= 9999) return n          // 上限：数字只是提示，不值得为它把库走穿
                queue.add(l.to)
            }
        }
        return n
    }

    if (depth <= 1) return Layered(center, nodes, countUnshown())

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
                val overCap = taken >= cap.perParent || used >= cap.perLayer
                if (overCap && l.to !in keep) continue   // 没画出来的都由 countUnshown 计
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
    return Layered(center, nodes, countUnshown())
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
    /**
     * 严格模式（S106 / S114）：默认开。
     *
     * 关掉只放宽**线与线交叉**这一条，**穿框永远不放宽**。
     *
     * S106 当初关的是整个 `conflicts()`（穿框 + 交叉一起放），理由是「全部」档
     * 只为看一眼全展开的形状。结果用户在那一档里看到第二层的线照旧穿过第一层的框，
     * 又报了一次——规矩是规矩，不该因为档位不同就失效。
     * 现在「全部」档仍比日常档宽松（允许线交叉），但**不会**再画一条穿过节点框的线。
     */
    strictCrossings: Boolean = true,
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
    fun packLines(
        items: List<LayerNode>,
        maxW: Float,
        weight: (LayerNode) -> Float = { boxes.getValue(it.title).w },
    ): List<List<LayerNode>> {
        val out = ArrayList<ArrayList<LayerNode>>()
        var cur = ArrayList<LayerNode>()
        var w = 0f
        for (it in items) {
            val bw = weight(it) + lineGap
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
    data class VLine(val side: Side, val gen: Int, val items: List<LayerNode>, val h: Float) {
        /** 深层行的 x 在编排阶段就算好了（见 [deepLines]）；第一层留空，由 [spreadRow] 现算。 */
        var xs: List<Float>? = null
    }

    /**
     * 第一层的横向分配：均匀铺满主列，再按顺序右推消重叠。
     *
     * 深层**不用**它 —— 见 [deepLines]。第一层所有节点的父都是中心，天然不冲突，
     * 均匀铺开就是最优。
     */
    fun spreadRow(items: List<LayerNode>, l: Float = mainLeft, r: Float = mainRight): List<Float> {
        val n = items.size
        if (n == 0) return emptyList()
        val ws = items.map { boxes.getValue(it.title).w }
        val span = r - l

        // 这一行可能比某个框还窄（关联列占着的时候）：上下界会颠倒，
        // coerceIn 遇 from>to 会抛异常，必须自己兜住。
        fun clampX(v: Float, w: Float): Float {
            val a = l + w / 2f
            val b = r - w / 2f
            return if (a <= b) v.coerceIn(a, b) else (l + r) / 2f
        }

        val xs = FloatArray(n)
        var prevRight = Float.NEGATIVE_INFINITY
        for (i in 0 until n) {
            val w = ws[i]
            xs[i] = max(clampX(l + span * (i + 0.5f) / n, w), prevRight + lineGap + w / 2f)
            prevRight = xs[i] + w / 2f
        }
        var minL = Float.POSITIVE_INFINITY
        var maxR = Float.NEGATIVE_INFINITY
        for (i in 0 until n) {
            minL = min(minL, xs[i] - ws[i] / 2f)
            maxR = max(maxR, xs[i] + ws[i] / 2f)
        }
        // 一次求解：两个独立 if 会互相覆盖，窄主列下右边界仍溢出（审查 M4）
        val shift = when {
            maxR - minL > span -> l - minL
            maxR > r -> r - maxR
            minL < l -> l - minL
            else -> 0f
        }
        return List(n) { xs[it] + shift }
    }

    /** 上一轮布局的真实 y（title → y）。深层选行要用真实斜线几何。 */
    val prevY = HashMap<String, Float>()

    /** 一个**块**：同一个父的全部孩子，横向上不许拆开。 */
    data class Block(val parent: String, val items: List<LayerNode>, val w: Float)

    fun blocksOf(items: List<LayerNode>): List<Block> {
        val raw = ArrayList<MutableList<LayerNode>>()
        for (it in items) {
            val last = raw.lastOrNull()
            if (last != null && last[0].parent == it.parent) last.add(it) else raw.add(mutableListOf(it))
        }
        return raw.map { g ->
            Block(
                parent = g[0].parent,
                items = g,
                w = g.sumOf { boxes.getValue(it.title).w.toDouble() }.toFloat() + lineGap * (g.size - 1),
            )
        }
    }

    /**
     * 深层的行编排（S102）—— **按父分块 + 贪心选行**，替掉旧的「一条队往右推」。
     *
     * ## 旧版错在哪（测试机截图）
     *
     * 旧版把所有孩子排成一条队，x 从父的位置起步、撞到谁就往右推。于是
     * 「编码」的两个孩子在 218dp 的主列里被一路推到「能力」正下方 ——
     * 占了「能力」的槽位；「能力」的孩子再往下就被判穿框裁掉，
     * 屏幕上就是「编码的两个挤在右边，能力下面一个都没有，左边一片空」。
     *
     * ## 现在的两条规则
     *
     * 1. **块不可拆**：同一个父的孩子永远连着放，块中心尽量对准父的 x
     *    （全局位移最小，而不是一味向右）；
     * 2. **选最早的一行，但要求块扫过的竖条在这行及以上都是空的**。
     *    这条约束等价于「父→子」的线不会穿过别人的框——不要去裁，
     *    一开始就别把它们摆到别人的轨道上。
     *
     * 深层允许用**整个画布宽度**（[deepL]..[deepR]）：关联列只在中心那一行有节点，
     * 下方本来就有大片空地，旧版把这半屏白白让出来，才把三块挤进 218dp。
     */
    fun deepLines(
        side: Side,
        gen: Int,
        items: List<LayerNode>,
        parentX: Map<String, Float>,
        l: Float,
        r: Float,
    ): List<VLine> {
        /** 这一行在 a..b 这条竖条上有没有东西（[skipParent] 是「同源」豁免，见下）。 */
        fun occupied(
            row: List<Pair<LayerNode, Float>>,
            a: Float,
            b: Float,
            skipParent: String? = null,
        ): Boolean {
            for ((n, x) in row) {
                // 同一个父的兄弟不算挡路：pruneCrossings 的 homologous() 本来就豁免它们
                // （线穿过自己兄弟的框读不出歧义），这里必须用同一套判据，
                // 否则布局会为了避免一个「不会被裁」的冲突而把节点丢掉。
                if (skipParent != null && n.parent == skipParent) continue
                val w = boxes.getValue(n.title).w
                if (b > x - w / 2f - 2f && a < x + w / 2f + 2f) return true
            }
            return false
        }

        /** 上一轮这一行的真实 y（第一轮还没有，退回等距估算）。 */
        fun rowY(rows: List<List<Pair<LayerNode, Float>>>, idx: Int): Float? =
            rows.getOrNull(idx)?.firstOrNull()?.let { prevY[it.first.title] }

        /** 斜线在第 j 行的高度比例：有真实 y 就用真实的，否则退回等距。 */
        fun frac(rows: List<List<Pair<LayerNode, Float>>>, j: Int, k: Int, parent: String): Float {
            val yp = prevY[parent]
            // 新行还没有真实 y：按「同一代折行」的缝往**外侧**推一行。
            // 父侧朝上（y 变小）、子侧朝下（y 变大）——方向搞反会让走廊比例算成负数。
            val yk = rowY(rows, k) ?: rowY(rows, k - 1)?.let {
                if (side == Side.UP) it - tightGap else it + tightGap
            }
            val yj = rowY(rows, j)
            return if (yp != null && yk != null && yj != null && yk != yp) {
                ((yj - yp) / (yk - yp)).coerceIn(0f, 1f)
            } else {
                (j + 1f) / (k + 1f)
            }
        }

        // 两种排法各试一次，谁放下的孩子多就用谁（S102）：
        //  - 优先「对准自己的父」：这正是用户要的「往空槽横向铺开」；
        //  - 放不下时退回「整行贴左起排」：把右边整块让给下一行的父，
        //    否则右边父的走廊会被挡住（真机「能力」就是这么被挡的）。
        val blocks = blocksOf(items).sortedBy { parentX[it.parent] ?: cx }

        fun attempt(leftPack: Boolean): ArrayList<ArrayList<Pair<LayerNode, Float>>> {
            val out = ArrayList<ArrayList<Pair<LayerNode, Float>>>()
            val cursors = ArrayList<Float>()

            /** 把一段孩子放进最早可行的行。放不下就返回 false，绝不硬塞。 */
            fun place(group: List<LayerNode>, px: Float): Boolean {
                val w = group.sumOf { boxes.getValue(it.title).w.toDouble() }.toFloat() +
                    lineGap * (group.size - 1)
                for (k in 0..out.size) {
                    val cursor = cursors.getOrElse(k) { l }
                    val ideal = if (r - l > w) (px - w / 2f).coerceIn(l, r - w) else l
                    val left0 = if (leftPack && k == 0) cursor else max(cursor, ideal)
                    if (left0 + w > r + 0.5f) continue
                    if (k < out.size && occupied(out[k], left0, left0 + w)) continue
                    // 「父→子」的斜线不许扫到上面任何一行的框
                    var ok = true
                    var c0 = left0
                    val cxLocal = ArrayList<Float>()
                    for (n in group) {
                        val bw = boxes.getValue(n.title).w
                        cxLocal.add(c0 + bw / 2f); c0 += bw + lineGap
                    }
                    for (j in 0 until k) {
                        val t = frac(out, j, k, group[0].parent)
                        for (cx0 in cxLocal) {
                            val xj = px + (cx0 - px) * t
                            if (occupied(out[j], xj - 3f, xj + 3f, skipParent = group[0].parent)) {
                                ok = false; break   // 3dp 余量：比例是估的
                            }
                        }
                        if (!ok) break
                    }
                    if (!ok) continue
                    if (k >= out.size) {
                        out.add(ArrayList())
                        cursors.add(l)
                    }
                    val row = out[k]
                    var cur = left0
                    for (n in group) {
                        val bw = boxes.getValue(n.title).w
                        row.add(n to (cur + bw / 2f))
                        cur += bw + lineGap
                    }
                    cursors[k] = cur
                    return true
                }
                return false
            }

            for (b in blocks) {
                val px = parentX[b.parent] ?: cx
                // 一整块先试；整块放不下就**拆成单个孩子**再试——宁可多占一行，
                // 也不要把这个父的孩子整批丢掉（旧版就是整批丢，「能力」下面才一个不剩）。
                if (b.w <= r - l && place(b.items, px)) continue
                for (n in b.items) place(listOf(n), px)
            }
            return out
        }

        val centered = attempt(leftPack = false)
        val packed = attempt(leftPack = true)
        val nCentered = centered.sumOf { it.size }
        val nPacked = packed.sumOf { it.size }
        val rows = if (nPacked > nCentered) packed else centered
        return rows.mapNotNull { row ->
            if (row.isEmpty()) {
                null
            } else {
                VLine(side, gen, row.map { it.first }, row.maxOf { boxes.getValue(it.first.title).h })
                    .also { v -> v.xs = row.map { it.second } }
            }
        }
    }

    // 深层可以用整幅画布：关联列只贴在中心那一行，下方是空的
    val deepL = margin
    val deepR = vw - margin

    var lines = ArrayList<VLine>()
    /** 冲突裁剪掉的节点：重排时永远不再放回来。 */
    val dropped = HashSet<String>()

    /**
     * 关联列**实际占着的纵向区间**（用上一轮真实 y 估）。左右各一段。
     *
     * 关联节点全挂在中心上，所以它们只可能出现在中心那一行附近；主链往下走的
     * 那些行根本没有东西，宽度不该被它们扣掉（S104）。旧版无条件把两列 92dp
     * 从主列里扣走，于是主列只剩 132dp：7 个子话题只能一个一行、竖着摞成一条，
     * 左右两片全空——主力机截图就是这样。
     */
    fun sideBand(list: List<LayerNode>): Pair<Float, Float>? {
        if (list.isEmpty()) return null
        var lo = Float.POSITIVE_INFINITY
        var hi = Float.NEGATIVE_INFINITY
        for (n in list) {
            val y = prevY[n.title] ?: continue
            val h = boxes.getValue(n.title).h
            lo = min(lo, y - h / 2f)
            hi = max(hi, y + h / 2f)
        }
        return if (lo <= hi) lo to hi else null
    }

    /**
     * 一个节点**连它自己的子树**需要多宽。
     *
     * 折行时按它算，而不是按框宽算：一个只占 84dp 的父如果有 2 个 76dp 的孩子，
     * 它需要 158dp 的槽位；按 84dp 排行会把它塞到边角，孩子只能横着跑出去，
     * 于是走廊互相挡、最后整块被丢（真机「学习」图上 Fitts 就是这么丢的）。
     */
    /**
     * 这个节点下面还挂着孩子吗（同一侧、没被裁掉）。
     *
     * 判据只回答「它有没有下一层」，不关心下一层画没画出来——摆放顺序要在这里定，
     * 那时深层还没排。
     */
    fun hasKids(n: LayerNode): Boolean = layered.nodes.any {
        it.parent == n.title && it.side == n.side && it.title !in dropped
    }

    fun needWidth(n: LayerNode): Float {
        val kids = layered.nodes.filter { it.parent == n.title && it.side == n.side && it.title !in dropped }
        if (kids.isEmpty()) return boxes.getValue(n.title).w
        val kw = kids.sumOf { boxes.getValue(it.title).w.toDouble() }.toFloat() + lineGap * (kids.size - 1)
        return max(boxes.getValue(n.title).w, kw)
    }

    /**
     * 排版一套行。`permissive` = 允许把关联列没占着的那一侧宽度收回来。
     *
     * 为什么要两套（S104）：放宽宽度在「一堆窄孩子」的图上能一行放 2~3 个，
     * 是明显改善；但在「几个宽孩子」的图上，父被摊得更开，它们的子块就没有
     * 干净的行可放，反而会丢节点。所以两套都排，**谁能放下更多节点用谁**，
     * 打平时用放宽的那套（同样多节点，当然选更会用空间的那个）。
     */
    fun planLines(permissive: Boolean): ArrayList<VLine> {
        val out = ArrayList<VLine>()
        val bandL = sideBand(leftNodes)
        val bandR = sideBand(rightNodes)

        /** 这一行的可用横向范围：哪一侧的关联列在这条带子上没东西，就把那一侧还回来。 */
        fun boundsFor(items: List<LayerNode>): Pair<Float, Float> {
            if (!permissive) return mainLeft to mainRight
            val ys = items.mapNotNull { prevY[it.title] }
            if (ys.isEmpty()) return mainLeft to mainRight      // 第一轮还不知道 y：保守
            val h = items.maxOf { boxes.getValue(it.title).h }
            val top = ys.min() - h / 2f
            val bot = ys.max() + h / 2f
            val l = if (bandL != null && bandL.first < bot && bandL.second > top) mainLeft else margin
            val r = if (bandR != null && bandR.first < bot && bandR.second > top) mainRight else vw - margin
            return l to r
        }

        for (side in listOf(Side.UP, Side.DOWN)) {
            val mine = layered.nodes.filter { it.side == side && it.title !in dropped }
            if (mine.isEmpty()) continue
            val parentX = HashMap<String, Float>()
            for (g in mine.map { it.gen }.distinct().sorted()) {
                val items = mine.filter { it.gen == g }
                if (g <= 1) {
                    // 折行带宽与行内定位用**同一个**范围：否则会先按 132dp 折成一列，
                    // 再拿 340dp 去摊，行数已经错了（S104）。
                    val (bl, br) = boundsFor(items)
                    // **有孩子的排到最后一行**（S116，用户指出的正解）。
                    //
                    // 一代折成多行时，「父→子」的线要从父所在的那一行跨到下面的深层，
                    // 中间隔着同代后面几行的框——这就是主力机上那条穿过三个框的长线。
                    // 把有孩子的节点全排到**最靠近深层的那一行**，它的线只跨代际缝，
                    // 中间不再隔着任何同代框。分支多的图靠这一步就能不裁一个节点。
                    //
                    // 顺序只在「有没有孩子」这一维上重排，同组内保持数据原序
                    // （稳定排序），所以同一份数据永远排出同一张图。
                    // 分两组**分开折行**：叶子全部排在前面，有孩子的从新的一行开始。
                    // 只做「排序」不够——一行能放 3 个时，排完序第 3 个（有孩子的）
                    // 还是会被塞进第一行，它的线照样横穿后面那行（真机就是这样）。
                    val leaves = items.filter { !hasKids(it) }
                    val parents = items.filter { hasKids(it) }
                    for (line in packLines(leaves, br - bl) + packLines(parents, br - bl)) {
                        val xs = spreadRow(line, bl, br)
                        out.add(VLine(side, g, line, line.maxOf { boxes.getValue(it.title).h }).also { it.xs = xs })
                        for ((i, n) in line.withIndex()) parentX[n.title] = xs[i]
                    }
                } else {
                    for (v in deepLines(side, g, items, parentX, deepL, deepR)) {
                        out.add(v)
                        for ((i, n) in v.items.withIndex()) parentX[n.title] = v.xs!![i]
                    }
                }
            }
        }
        return out
    }

    /** 两套各排一次，放下的节点多者胜；打平用放宽的那套。 */
    fun buildLines() {
        val strict = planLines(permissive = false)
        val loose = planLines(permissive = true)
        lines = if (loose.sumOf { it.items.size } >= strict.sumOf { it.items.size }) loose else strict
    }

    fun linesOf(side: Side): List<VLine> = lines.filter { it.side == side }
    buildLines()

    fun dropOutermost(side: Side) {
        val maxGen = linesOf(side).maxOfOrNull { it.gen } ?: return
        val gone = linesOf(side).filter { it.gen == maxGen }
        lines = ArrayList(lines.filter { !(it.side == side && it.gen == maxGen) })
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
            val xs = l.xs ?: spreadRow(l.items)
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
        // 「全部」档只放宽线交叉；穿框一律照裁（S114）
        checkCrossings = strictCrossings,
    )

    var fed = false
    for (round in 0 until 5) {
        buildLines()
        relayout()
        val bad = conflicts()
        if (bad.isEmpty() && fed) break
        if (!fed) {
            // 第一轮用的是「保守宽度」：关联列还占着两侧。把真实 y 喂回去重排一次，
            // 才开始知道哪些行的两侧其实是空的（S104）。
            //
            // **第一轮一律不裁**（S113）：这一轮里深层还不知道祖辈框在哪，
            // 摆错是正常的。先喂 y、让它带着真实几何重排，再把剩下的冲突裁掉——
            // 否则「布局本来能摆对」的节点会被第一轮的临时位置判死。
            prevY.clear()
            for ((t, p) in positions) prevY[t] = p.y
            fed = true
            continue
        }
        // S102：深层行的编排依赖**真实 y**（斜线会不会扫到别的框，跟行距直接相关）。
        // 所以把上一轮的真实 y 喂回去，下一轮重新选行——而不是留在原地硬裁。
        prevY.clear()
        for ((t, p) in positions) prevY[t] = p.y
        // 摘掉冲突节点（含后代），下一轮用剩下的节点重排：这是空间还回去的关键。
        dropped.addAll(bad)
        leftNodes.removeAll { it.title in bad }
        rightNodes.removeAll { it.title in bad }
    }
    buildLines()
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
        // 「还有 N 个未展开」= 这一层展开没能进图的节点，**只数一遍**（S113）。
        //
        // 旧式子是 `clipped + conflictDropped + (positions - inside) + (没落位的)`。
        // 前几项互相重叠：冲突裁掉的节点同时也在 positions 里、不在 inside 里，
        // 于是同一个节点被数了两次——真机上「学习」图 17 个报成 19。
        // 现在只有两段：① 根本没进本次展开的（[Layered.hidden]）；
        // ② 进了展开、但没能画出来的（不在 inside 里，含冲突/越界/放不下）。
        hidden = layered.hidden + layered.nodes.count { it.title !in inside },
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
