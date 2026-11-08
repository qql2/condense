package com.qql2.condense.brain

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 多层展开 + 竖向树的断言。
 *
 * 这里的每一条都对应「图看起来乱」的一个具体成因，不是泛泛的正确性：
 *  - 父链往上、子链往下 —— 位置必须编码关系方向（S89 的核心）
 *  - 关联只在左右两列 —— 不许跟主链混排
 *  - 同侧代际单调 —— 第 2 代不能跑到第 1 代内侧
 *  - 越界记账 —— 宁裁不压
 */

private fun isCjk(c: Char): Boolean =
    c in '\u4e00'..'\u9fff' || c in '\u3000'..'\u303f' || c in '\uff00'..'\uffef'

private val measure = TextWidth { text, center ->
    val size = if (center) 15f else 13f
    text.sumOf { c -> if (isCjk(c)) 1.0 else 0.55 }.toFloat() * size
}
private val measureDeep = TextWidth { text, center ->
    val size = (if (center) 15f else 13f) * 0.82f
    text.sumOf { c -> if (isCjk(c)) 1.0 else 0.55 }.toFloat() * size
}

/** 造图：中心 A；P* 是父（Child 出边）、C* 是子（Child 入边）、J* 是关联（Use）。 */
private class Graph {
    val links = HashMap<String, MutableList<Link>>()
    fun edge(a: String, b: String, type: String) {
        // a 是 from、b 是 to；对 b 来说这是 in，对 a 来说这是 out
        links.getOrPut(a) { mutableListOf() }.add(Link(b, type, "out"))
        links.getOrPut(b) { mutableListOf() }.add(Link(a, type, "in"))
    }

    fun of(t: String): List<Link> = links[t].orEmpty()
}

private fun ring(parents: Int, children: Int, jumps: Int): List<Neighbor> {
    val out = ArrayList<Neighbor>()
    repeat(parents) { out.add(Neighbor("父级$it", Bucket.PARENT, "parent", "out", "Child")) }
    repeat(children) { out.add(Neighbor("子级$it", Bucket.CHILD, "child", "in", "Child")) }
    repeat(jumps) { out.add(Neighbor("关联$it", Bucket.JUMP, "jump", "out", "Use")) }
    return out
}

private fun caps() = listOf(
    LayerCaps(24, 24),
    LayerCaps(4, 10),
    LayerCaps(3, 8),
)

class LayeredTest {

    @Test
    fun `一层时按桶分到上_下_关联`() {
        val g = Graph()
        g.edge("A", "父1", "Child") // A → 父1：A 是子，父1 是父
        g.edge("A", "子1", "Child") // 反过来的方向在 ring 里体现
        val out = expandLayered("A", ring(1, 1, 1), g::of, depth = 1, caps = caps())
        assertEquals(3, out.nodes.size)
        assertEquals(Side.UP, out.nodes.first { it.title == "父级0" }.side)
        assertEquals(Side.DOWN, out.nodes.first { it.title == "子级0" }.side)
        assertEquals(Side.SIDE, out.nodes.first { it.title == "关联0" }.side)
        assertTrue("一层全是第 1 代", out.nodes.all { it.gen == 1 })
    }

    @Test
    fun `父侧只沿父边继续展开`() {
        val g = Graph()
        // 父级0 → 祖父（Child）= 我把祖父当父项 → 祖父是父侧第二代
        g.edge("父级0", "祖父", "Child")
        // 反过来：别人→父级0，说明那是父级0 的子，不许被拉到父侧去
        g.edge("侄", "父级0", "Child")
        val out = expandLayered("A", ring(1, 0, 0), g::of, depth = 2, caps = caps())
        val zu = out.nodes.firstOrNull { it.title == "祖父" }
        assertTrue("祖父应该被展开到父侧第二代", zu != null && zu.gen == 2 && zu.side == Side.UP)
        assertFalse("子边不该出现在父侧", out.nodes.any { it.title == "侄" })
    }

    @Test
    fun `子侧只沿子边继续展开`() {
        val g = Graph()
        g.edge("孙", "子级0", "Child")
        g.edge("子级0", "祖父2", "Child")
        val out = expandLayered("A", ring(0, 1, 0), g::of, depth = 2, caps = caps())
        val sun = out.nodes.firstOrNull { it.title == "孙" }
        assertTrue("孙应该在子侧第二代", sun != null && sun.gen == 2 && sun.side == Side.DOWN)
        assertFalse("父边不该出现在子侧", out.nodes.any { it.title == "祖父2" })
    }

    @Test
    fun `关联节点不再往下长_但计入未展开`() {
        val g = Graph()
        g.edge("关联0", "更远的东西", "Use")
        val out = expandLayered("A", ring(0, 0, 1), g::of, depth = 3, caps = caps())
        assertFalse(out.nodes.any { it.title == "更远的东西" })
        assertTrue("关联节点的邻居要如实记进未展开", out.hidden >= 1)
    }

    @Test
    fun `不会重复展开同一个节点`() {
        val g = Graph()
        g.edge("父级0", "共享", "Child")
        g.edge("父级1", "共享", "Child")
        val out = expandLayered("A", ring(2, 0, 0), g::of, depth = 3, caps = caps())
        assertEquals(out.nodes.size, out.nodes.map { it.title }.distinct().size)
    }

    @Test
    fun `配额生效且记账`() {
        val g = Graph()
        repeat(5) { i -> g.edge("父级0", "祖$i", "Child") }
        val out = expandLayered(
            "A", ring(1, 0, 0), g::of, depth = 2,
            caps = listOf(LayerCaps(24, 24), LayerCaps(2, 99)),
        )
        assertEquals(2, out.nodes.count { it.gen == 2 })
        assertEquals(3, out.hidden)
    }
}

class VerticalLayoutTest {

    private fun rect(p: Pt, b: Box) =
        floatArrayOf(p.x - b.w / 2, p.y - b.h / 2, p.x + b.w / 2, p.y + b.h / 2)

    private fun overlap(a: FloatArray, b: FloatArray): Boolean =
        a[0] < b[2] && b[0] < a[2] && a[1] < b[3] && b[1] < a[3]

    /** 造一张「2 个父、3 个子、2 个关联，各自再带 1 代」的图。 */
    private fun build(vw: Float = 411f, vh: Float = 900f): VerticalLayout {
        val g = Graph()
        val ring = ArrayList<Neighbor>()
        repeat(2) { i ->
            ring.add(Neighbor("父级$i", Bucket.PARENT, "parent", "out", "Child"))
            g.edge("父级$i", "祖父$i", "Child")
        }
        repeat(3) { i ->
            ring.add(Neighbor("子级$i", Bucket.CHILD, "child", "in", "Child"))
            g.edge("孙$i", "子级$i", "Child")
        }
        repeat(2) { i ->
            ring.add(Neighbor("关联$i", Bucket.JUMP, "jump", "out", "Use"))
            g.edge("中心节点", "关联$i", "Use")
        }
        val layered = expandLayered("中心节点", ring, g::of, depth = 2, caps = caps())
        return layoutVertical(
            layered = layered,
            vw = vw, vh = vh,
            measure = measure, measureDeep = measureDeep,
            capN = BrainConst.capNFor(vw),
            deepScale = 0.82f,
            scale = 1f,
        )
    }

    @Test
    fun `父在上_子在下的绝对分野`() {
        val l = build()
        val up = l.positions.filterKeys { it.startsWith("父级") || it.startsWith("祖父") }
        val down = l.positions.filterKeys { it.startsWith("子级") || it.startsWith("孙") }
        assertTrue("父链没画出来", up.isNotEmpty())
        assertTrue("子链没画出来", down.isNotEmpty())
        up.forEach { (t, p) ->
            assertTrue(
                "父侧节点「$t」跑到中心下面去了（y=${p.y} vs cy=${l.cy}）",
                p.y < l.cy,
            )
        }
        down.forEach { (t, p) ->
            assertTrue(
                "子侧节点「$t」跑到中心上面去了（y=${p.y} vs cy=${l.cy}）",
                p.y > l.cy,
            )
        }
    }

    @Test
    fun `同侧代际严格单调`() {
        val l = build()
        val up1 = l.positions["父级0"]
        val up2 = l.positions["祖父0"]
        assertTrue("父侧第 1 代没画出来", up1 != null)
        assertTrue("父侧第 2 代没画出来（展开逻辑或测试图写错了）", up2 != null)
        assertTrue("父侧第 2 代必须在第 1 代更上方", up2!!.y < up1!!.y)
        val dn1 = l.positions["子级0"]
        val dn2 = l.positions["孙0"]
        assertTrue("子侧第 1 代没画出来", dn1 != null)
        assertTrue("子侧第 2 代没画出来", dn2 != null)
        assertTrue("子侧第 2 代必须在第 1 代更下方", dn2!!.y > dn1!!.y)
    }

    @Test
    fun `关联节点在左右两列_不占中列`() {
        val l = build()
        val jumps = l.positions.filterKeys { it.startsWith("关联") }
        assertTrue("关联节点没画出来", jumps.isNotEmpty())
        jumps.forEach { (t, p) ->
            assertTrue(
                "关联节点「$t」挤到主列里了（x=${p.x}, cx=${l.cx}）",
                abs(p.x - l.cx) > 60f,
            )
        }
    }

    @Test
    fun `互不重叠`() {
        val l = build()
        val all = l.positions.mapValues { (t, p) -> rect(p, l.boxes.getValue(t)) }.toMutableMap()
        all["（中心）"] = rect(Pt(l.cx, l.cy), l.centerBox)
        val e = all.entries.toList()
        for (i in e.indices) for (k in i + 1 until e.size) {
            assertFalse(
                "盒子重叠「${e[i].key}」与「${e[k].key}」",
                overlap(e[i].value, e[k].value),
            )
        }
    }

    @Test
    fun `全在画布里`() {
        val l = build()
        for ((t, p) in l.positions) {
            val b = l.boxes.getValue(t)
            assertTrue("$t 越界 x", p.x - b.w / 2 >= -0.5f && p.x + b.w / 2 <= 411.5f)
            assertTrue("$t 越界 y", p.y - b.h / 2 >= -0.5f && p.y + b.h / 2 <= 900.5f)
        }
    }

    @Test
    fun `放不下就记账_不静默消失`() {
        // 竖着只给 240dp：两代放不下，必须裁掉并记账
        val l = build(vh = 240f)
        assertTrue("小画布上必须诚实记账", l.hidden > 0)
    }

    @Test
    fun `边都指向画出来的节点`() {
        val l = build()
        l.edges.forEach { e ->
            assertTrue("边的终点必须在图里：$e", l.positions.containsKey(e.to))
        }
    }

    @Test
    fun `同输入同输出`() {
        assertEquals(build().positions, build().positions)
    }

    @Test
    fun `大屏放得下更多`() {
        val phone = build(vw = 411f, vh = 700f)
        val tablet = build(vw = 900f, vh = 1200f)
        assertTrue(
            "大屏不该看得更少（${phone.positions.size} vs ${tablet.positions.size}）",
            tablet.positions.size >= phone.positions.size,
        )
        assertTrue("大屏的未展开数不应更多", tablet.hidden <= phone.hidden)
    }
}

/**
 * 垂直空间分配（S93）。
 *
 * 三条锚点，对应"为什么以前上下有大片空白"：
 *  - 父子两侧**同一个缝宽**（视觉密度一致，而不是各排各的）
 *  - 空间够就把整段高度用满（不再被 gapMax 卡在 41dp 留白）
 *  - 一侧没节点时中心**让位**，不写死在正中
 */
class VerticalSpaceTest {

    private fun layout(
        vh: Float,
        parents: Int,
        children: Int,
        jumps: Int = 0,
        vw: Float = 411f,
    ): VerticalLayout {
        val g = Graph()
        val ring = ring(parents, children, jumps)
        repeat(parents) { g.edge("父级$it", "祖父$it", "Child") }
        repeat(children) { g.edge("孙$it", "子级$it", "Child") }
        repeat(jumps) { g.edge("中心节点", "关联$it", "Use") }
        val layered = expandLayered("中心节点", ring, g::of, depth = 2, caps = caps())
        return layoutVertical(
            layered = layered,
            vw = vw, vh = vh,
            measure = measure, measureDeep = measureDeep,
            capN = BrainConst.capNFor(vw),
            deepScale = 0.82f,
            scale = 1f,
            // 真实的「父话题」标签量级：布局按它留缝
            labelW = 33f,
            labelH = 21f,
        )
    }

    @Test
    fun `父子两侧的缝宽一致`() {
        val l = layout(vh = 900f, parents = 2, children = 2)
        val gapUp = (l.positions.getValue("父级0").y - l.boxes.getValue("父级0").h / 2) -
            (l.positions.getValue("祖父0").y + l.boxes.getValue("祖父0").h / 2)
        val gapDown = (l.positions.getValue("孙0").y - l.boxes.getValue("孙0").h / 2) -
            (l.positions.getValue("子级0").y + l.boxes.getValue("子级0").h / 2)
        assertTrue(
            "父侧缝 ${gapUp}dp、子侧缝 ${gapDown}dp —— 两侧密度必须一致",
            abs(gapUp - gapDown) < 1f,
        )
    }

    @Test
    fun `空间够时把整段高度用满`() {
        val l = layout(vh = 520f, parents = 2, children = 2)
        val top = l.positions.entries.minOf { it.value.y - l.boxes.getValue(it.key).h / 2 }
        val bottom = l.positions.entries.maxOf { it.value.y + l.boxes.getValue(it.key).h / 2 }
        // 默认 padTop = 16、padBottom = 92（底部那排控件）
        assertTrue("顶部空着 $top dp，应该贴到 16dp 边距", top <= 18f)
        assertTrue("底部空着 ${520f - bottom} dp，应该贴到 vh-92", bottom >= 520f - 92f - 2f)
    }

    @Test
    fun `节点少时缝隙被拉开_不再卡在旧上限`() {
        val l = layout(vh = 900f, parents = 1, children = 1)
        val gap = (l.positions.getValue("子级0").y - l.boxes.getValue("子级0").h / 2) -
            (l.positions.getValue("父级0").y + l.boxes.getValue("父级0").h / 2)
        // 旧实现这里封顶在 2.4 × 最小缝（≈41dp），于是大屏上上下各留一大块空白
        assertTrue("只有两行时缝宽才 $gap dp，富余没有用上", gap > 70f)
    }

    @Test
    fun `一侧没节点时中心让位`() {
        val l = layout(vh = 700f, parents = 2, children = 0)
        val mid = 16f + (700f - 16f - 92f) / 2f
        assertTrue(
            "父侧两行、子侧空着，中心还钉在中点（cy=${l.cy} vs 中点=$mid）",
            l.cy > mid + 20f,
        )
    }

    @Test
    fun `同代折行比换代更紧_否则兄弟像父子`() {
        // 一代放不下会拆成多行。若两种间距一样，用户就会把"同代第二行"
        // 读成"下一代"——这正是「两个平行的顶层节点看起来像一条链」的成因（S95）。
        val g = Graph()
        val ring = ArrayList<Neighbor>()
        val long = "这是一个相当长的节点标题用来强制折行"
        repeat(3) { i ->
            ring.add(Neighbor("父级$i$long", Bucket.PARENT, "parent", "out", "Child"))
            g.edge("父级$i$long", "祖父$i", "Child")
        }
        val layered = expandLayered("中心节点", ring, g::of, depth = 2, caps = caps())
        val l = layoutVertical(
            layered = layered,
            vw = 300f, vh = 900f,
            measure = measure, measureDeep = measureDeep,
            capN = BrainConst.capNFor(300f),
            deepScale = 0.82f,
            scale = 1f,
            labelW = 33f, labelH = 21f,
        )
        fun cy(t: String) = l.positions[t]?.y
        fun half(t: String) = (l.boxes[t]?.h ?: 0f) / 2f
        val p0 = cy("父级0$long")
        val p1 = cy("父级1$long")
        val p2 = cy("父级2$long")
        val gp = cy("祖父0")
        assertTrue("同代三行没排出来（测试图或布局变了）", p0 != null && p1 != null && p2 != null && gp != null)
        // UP 侧是往上长：y 越小越远
        val sameGen = (p0!! - half("父级0$long")) - (p1!! + half("父级1$long"))
        val nextGen = (p2!! - half("父级2$long")) - (gp!! + half("祖父0"))
        assertTrue(
            "同代行距 ${sameGen}dp 不比代距 ${nextGen}dp 明显更小",
            sameGen < nextGen - 8f,
        )
    }
}

/**
 * 用**真实布局结果**验证不变量：不是拿手工坐标测裁剪函数本身，
 * 而是造一张和测试机截图同形的拥挤图（第一层 4 个折两行、第二层 8 个折多行），
 * 跑完 layoutVertical 后逐条检查深层边。
 */
class LayoutNoCrossTest {

    /**
     * 两条用例共用同一套几何口径（审查 L2）：+1dp 余量、穿框与交叉都查。
     * 之前「父多子少」只查穿框、且不加余量，比另一条弱，交叉了也发现不了。
     */
    private fun assertDeepEdgesClean(l: VerticalLayout, center: String) {
        val centerPt = Pt(l.cx, l.cy)
        val visible = l.edges.mapNotNull { e ->
            val a = if (e.from == center) centerPt else l.positions[e.from] ?: return@mapNotNull null
            val b = l.positions[e.to] ?: return@mapNotNull null
            Triple(e, a, b)
        }
        for ((e, a, b) in visible) {
            if ((l.depths[e.to] ?: 1) < 2) continue   // 第一层豁免
            for ((t, c) in l.positions) {
                if (t == e.to || t == e.from) continue
                val bx = l.boxes[t] ?: continue
                assertFalse(
                    "深层边 ${e.from}→${e.to} 穿过了「$t」的框",
                    segHitsBox(a, b, c, bx.w / 2f + 1f, bx.h / 2f + 1f),
                )
            }
            for ((o, c, d) in visible) {
                if (o === e || sharesEndpoint(e, o)) continue
                assertFalse(
                    "深层边 ${e.from}→${e.to} 与 ${o.from}→${o.to} 交叉",
                    segCross(a, b, c, d),
                )
            }
        }
    }

    /**
     * S99：S98 那两条「8 个全留」的断言，是靠把框压到 0.25×capMain（~43dp 竖条）
     * 才达标的。用户明确否决了这条路（「你只是缩小了节点的大小，文字都被压缩了」）。
     * 恢复尺寸之后，411dp 主列一行放不下 8 个 114dp 大框，折行不可避免，
     * 深层边必然穿过前一行的框 —— S97 用户已授权「宁可折叠一些节点」。
     *
     * 所以这里守的是两条**不能退**的底线，而不是硬凑显示数量：
     * ① 不许靠压窄框来凑数（S99 的核心回归）；
     * ② 留下来的深层边仍不穿框、不交叉。
     */
    @Test
    fun `极端拥挤图_宁可折叠也不许把节点压窄`() {
        val g = Graph()
        val ring = ArrayList<Neighbor>()
        val long = "这是一个足够长的节点标题用来触发折行"
        repeat(4) { i ->
            ring.add(Neighbor("父$i$long", Bucket.PARENT, "parent", "out", "Child"))
            repeat(2) { k -> g.edge("父$i$long", "祖${i}_$k$long", "Child") }
        }
        val layered = expandLayered("中心节点", ring, g::of, depth = 2, caps = caps())
        val l = layoutVertical(
            layered = layered,
            vw = 411f, vh = 900f,
            measure = measure, measureDeep = measureDeep,
            capN = BrainConst.capNFor(411f),
            deepScale = 0.82f, scale = 1f,
            labelW = 33f, labelH = 21f,
        )
        // 审查 S1：只数总节点会让「深层全裁光」也通过（第一层本身就有 4 个）。
        // 恢复大尺寸后允许折叠，但不许把深层归零 —— 实测这张图稳定留 3 个。
        val keptDeep = l.positions.keys.count { (l.depths[it] ?: 1) >= 2 }
        assertTrue(
            "8 个深层节点只留下 $keptDeep 个（hidden=${l.hidden}）：允许折叠，但不许归零",
            keptDeep >= 3,
        )
        assertTrue("至少要有几个节点留下来，否则是把图裁空了", l.positions.size >= 3)

        // 长标题节点一律不许被压到 0.55×capMain 以下（S98 曾压到 43dp）
        val floor = 0.55f * BrainConst.capNFor(411f)
        for (t in l.positions.keys) {
            if (long !in t) continue
            val w = l.boxes.getValue(t).w
            assertTrue(
                "「$t」只剩 ${w}dp（下限 ${floor}dp）—— 又在用尺寸换数量",
                w >= floor - 1f,
            )
        }

        assertDeepEdgesClean(l, "中心节点")
    }

    /**
     * **第二层的线不许穿过第一层的框**（S113，主力机截图）。
     *
     * 真机现场：「Personal Agent 的责任范围 → 在边界内自主生成任务」这条线
     * 一路穿过「目标」「主动巡检」「OpenAI dots」三个框。原因是
     * `pruneCrossings.homologous()` 有一条豁免——框的父、边起点的父**都等于中心**
     * 就放过。于是「第一层节点 → 它自己的第二层孩子」这条线穿任何第一层框都免检。
     *
     * 这条用例搭的是同一形态：第一层 9 个节点折成 3 行，只给**第一行**的节点挂孩子。
     * 从第一行往下走到深层，必然要跨过第二、三行——几何上躲不开，
     * 所以正确行为只有一个：**折掉那个孩子**，并如实计入未展开。
     */
    @Test
    fun `第二层边不许穿过第一层的任何框`() {
        val g = Graph()
        val ring = ArrayList<Neighbor>()
        repeat(9) { i ->
            val t = "第一层节点${'０' + i}号"
            ring.add(Neighbor(t, Bucket.CHILD, "child", "in", "Child"))
            if (i == 0) g.edge("挂在第一行的孩子", t, "Child")
        }
        val layered = expandLayered("中心节点", ring, g::of, depth = 2, caps = caps())
        val l = layoutVertical(
            layered = layered, vw = 360f, vh = 660f,
            measure = measure, measureDeep = measureDeep,
            capN = BrainConst.capNFor(360f),
            deepScale = 0.82f, scale = 1f,
            labelW = 33f, labelH = 21f,
        )
        // ① 底线：留下来的深层边一条都不许穿框（旧实现这里必挂）
        assertDeepEdgesClean(l, "中心节点")
        // ② 躲不开就得折，且折了要报数
        if ("挂在第一行的孩子" !in l.positions) {
            assertTrue("折掉的节点必须算进未展开（hidden=${l.hidden}）", l.hidden >= 1)
        }
    }

    /**
     * 窄视口 + 两侧都有长标题关联节点时，主列会被挤到比某个深层框还窄。
     * 横向 clamp 的上下界会颠倒，Kotlin `coerceIn` 直接抛异常 ——
     * 旧版没有横向 clamp（越界交给 inside 静默裁掉）不会崩，S99 引入了就必须兜住。
     */
    @Test
    fun `主列比框还窄时不崩溃`() {
        val g = Graph()
        val ring = ArrayList<Neighbor>()
        val long = "一个足够长的节点标题用来触发折行"
        ring.add(Neighbor("子0$long", Bucket.CHILD, "child", "in", "Child"))
        g.edge("孙0$long", "子0$long", "Child")
        ring.add(Neighbor("关联左$long", Bucket.JUMP, "jump", "out", "Use"))
        ring.add(Neighbor("关联右$long", Bucket.JUMP, "jump", "out", "Use"))
        val layered = expandLayered("中心节点", ring, g::of, depth = 2, caps = caps())
        val l = layoutVertical(
            layered = layered,
            vw = 280f, vh = 700f,
            measure = measure, measureDeep = measureDeep,
            capN = BrainConst.capNFor(280f),
            deepScale = 0.82f, scale = 1f,
            labelW = 33f, labelH = 21f,
        )
        assertTrue("布局要能完整返回（cx=${l.cx}, cy=${l.cy}）", l.cx > 0f && l.cy > 0f)
        assertTrue("中心框必须还在", l.centerBox.w > 0f)
    }

    /**
     * 用户给的正解（S99）：「第三层，你可以往第二层中没有第三层节点的空间横向铺开」。
     * 真实图形态 = 上一层节点多、但只有少数几个有孩子。那几个孩子不该缩在画面中轴，
     * 而应借走两侧空槽；边跟着父走（近竖直），于是不穿框、不交叉、一个都不用裁。
     */
    @Test
    fun `父多子少_深层节点借空槽横向铺开且一个不裁`() {
        val g = Graph()
        val ring = ArrayList<Neighbor>()
        val long = "一个足够长的节点标题用来触发折行"
        repeat(4) { i -> ring.add(Neighbor("子$i$long", Bucket.CHILD, "child", "in", "Child")) }
        // 只有最左和最右两个父各带一个孩子，中间两列是空的
        g.edge("孙左$long", "子0$long", "Child")
        g.edge("孙右$long", "子3$long", "Child")
        val layered = expandLayered("中心节点", ring, g::of, depth = 2, caps = caps())
        val l = layoutVertical(
            layered = layered,
            vw = 411f, vh = 900f,
            measure = measure, measureDeep = measureDeep,
            capN = BrainConst.capNFor(411f),
            deepScale = 0.82f, scale = 1f,
            labelW = 33f, labelH = 21f,
        )
        val deep = l.positions.keys.filter { (l.depths[it] ?: 1) >= 2 }
        assertEquals("两个深层节点都该留下（hidden=${l.hidden}）", 2, deep.size)

        // 两个父亲被排到同代最后一行（S116），各占一行里的 1/4、3/4 位，
        // 孩子跟着父亲走 —— 所以判据是「分居中心两侧」，不是「跨度必须超过某个数」。
        val xs = deep.map { l.positions.getValue(it).x }.sorted()
        val mid = l.cx
        assertTrue(
            "深层节点仍缩在中间一小撮：x=$xs（中心 $mid），两侧空槽没用上",
            xs[0] < mid - 40f && xs[1] > mid + 40f,
        )
        // 铺开不等于压窄：两个大框都得保住宽度
        val floor = 0.55f * BrainConst.capNFor(411f)
        for (t in deep) {
            assertTrue(
                "「$t」被压到 ${l.boxes.getValue(t).w}dp（下限 ${floor}dp）",
                l.boxes.getValue(t).w >= floor - 1f,
            )
        }
        assertDeepEdgesClean(l, "中心节点")
    }

    /**
     * 审查 L1：原来的宽度断言其实只防到 ~0.34 —— 极端图算出的 cap≈43.6dp，
     * 下限常数哪怕从 0.55 悄悄降到 0.35 也照样「不压窄」，测试照过。
     * 这里造 7 个同代长标题节点：cap≈50.7dp，正好落在
     * [0.35×capMain≈44.5, 0.55×capMain≈69.9] 之间 ——
     * 0.55 时必须保持大框（宁可折行），一旦降档就会被压成 50dp 竖条。
     */
    @Test
    fun `同代七个节点时不许被压窄`() {
        val ring = ArrayList<Neighbor>()
        val long = "一个足够长的节点标题用来触发折行"
        repeat(7) { i -> ring.add(Neighbor("子$i$long", Bucket.CHILD, "child", "in", "Child")) }
        val layered = expandLayered(
            "中心节点", ring, { _: String -> emptyList<Link>() }, depth = 1, caps = caps(),
        )
        val l = layoutVertical(
            layered = layered,
            vw = 411f, vh = 1200f,
            measure = measure, measureDeep = measureDeep,
            capN = BrainConst.capNFor(411f),
            deepScale = 0.82f, scale = 1f,
            labelW = 33f, labelH = 21f,
        )
        val floor = 0.55f * BrainConst.capNFor(411f)
        assertTrue("七个节点要都在图上才测得准（留下 ${l.boxes.size}，hidden=${l.hidden}）", l.boxes.size >= 7)
        for ((t, b) in l.boxes) {
            assertTrue(
                "「$t」被压到 ${b.w}dp（0.55 下限 ${floor}dp）—— 压宽下限被偷偷调低了",
                b.w >= floor - 1f,
            )
        }
    }

    /**
     * 同一张中心图，来路不同必须长得一样（S103）。
     *
     * 用户实测：A→B 看到一张图，C→B 看到另一张，问「稳定性是不是刚需」。
     * 结论是刚需——空间记忆靠它，A→B→A 能回到原样靠它，截图能当回归基线也靠它。
     * 旧版为了保住来路节点，把它的 bucket 提到首位，于是**顺序**跟着路走，图就变了。
     * 现在顺序只由数据决定，来路交给 keep 参数。
     */
    @Test
    fun `来路不影响展开顺序_同一中心同一张图`() {
        val g = Graph()
        val r = ring(parents = 2, children = 3, jumps = 1)
        for (n in r) g.edge("中心", n.title, n.edgeType)
        g.edge("子级0", "孙X", "Child")
        g.edge("子级2", "孙Y", "Child")
        val viaA = expandLayered("中心", r, g::of, depth = 2, caps = caps(), keep = setOf("子级0"))
        val viaC = expandLayered("中心", r, g::of, depth = 2, caps = caps(), keep = setOf("子级2"))
        assertEquals(
            "两张图的节点顺序必须完全一致",
            viaA.nodes.map { it.title },
            viaC.nodes.map { it.title },
        )
        assertEquals(viaA.hidden, viaC.hidden)
    }

    /** 配额真的装不下时，来路节点仍然要留下（这时允许顺序上有一次插队）。 */
    @Test
    fun `配额装不下时来路节点仍然留下`() {
        val many = ring(parents = 0, children = 6, jumps = 0)
        val tight = listOf(LayerCaps(24, 4), LayerCaps(4, 10), LayerCaps(3, 8))
        val plain = expandLayered("中心", many, { emptyList() }, depth = 1, caps = tight)
        val kept = expandLayered("中心", many, { emptyList() }, depth = 1, caps = tight, keep = setOf("子级5"))
        assertEquals(4, plain.nodes.size)
        assertFalse("默认情况下第 5 个是被配额刷掉的", plain.nodes.any { it.title == "子级5" })
        assertTrue("来路节点必须留下", kept.nodes.any { it.title == "子级5" })
    }

    /**
     * 主力机 Snapshot（S104）：中心有 7 个子话题、两侧各有一个长标题关联节点。
     *
     * 旧版**无条件**把两列关联列（各 92dp + 缝）从主列里扣掉，主列只剩 132dp，
     * 而每个子话题标题折行后 ~120dp —— 于是一行只放得下一个，7 个竖着摞成一条，
     * 左右两片全空。关联节点只在中心那一行有东西，下面几行的宽度不该被它们扣走。
     */
    @Test
    fun `子话题多且两侧有关联节点时不该竖着摞成一条`() {
        val g = Graph()
        val ring = ArrayList<Neighbor>()
        repeat(7) { i ->
            ring.add(
                Neighbor(
                    "Super Agent 的第${i}个子话题标题够长会折成两三行",
                    Bucket.CHILD, "child", "in", "Child",
                ),
            )
        }
        ring.add(Neighbor("传统 Agent 编排的一个很长很长的标题", Bucket.JUMP, "jump", "out", "Use"))
        ring.add(Neighbor("Super Agent 的另一个很长很长的关联标题", Bucket.JUMP, "jump", "out", "Use"))
        val layered = expandLayered("Super Agent（AI Agent 架构语境）", ring, g::of, depth = 1, caps = caps())
        val l = layoutVertical(
            layered = layered, vw = 360f, vh = 665.33f,
            measure = measure, measureDeep = measureDeep,
            capN = BrainConst.capNFor(360f) * 0.72f,
            deepScale = 0.72f * 0.82f, scale = 0.72f,
            labelW = 37f, labelH = 17.67f,
        )
        val gen1 = l.positions.filterKeys { (l.depths[it] ?: 0) == 1 }
        assertEquals("7 个子话题都要在", 7, gen1.size)
        val rows = gen1.values.map { it.y }.distinct().size
        assertTrue("7 个子话题摞成了 $rows 行，左右两侧的宽度没用上", rows <= 4)
        // 还要真的用上两侧：最左/最右的子话题不可能都挤在中轴附近
        val xs = gen1.values.map { it.x }
        assertTrue("横向没铺开：${xs.minOrNull()}..${xs.maxOrNull()}", xs.max() - xs.min() > 200f)
    }

    /**
     * 档位越低，「未展开」不能更少（S105）。
     *
     * 用户实测到反过来的情况：全图（3 层）说「还有 1 个未展开」，标准（1 层）一个都没有。
     * 旧口径是「这次因配额/冲突丢掉的个数」——低档位压根不尝试展开，所以是 0；
     * 高档位尝试得多、失败也多，数字反而变大，读起来就是「看得越全，缺得越多」。
     * 现在口径是「可达但没画出来」，它必须随层数单调不增。
     */
    @Test
    fun `档位越低_未展开数不该更少`() {
        val g = Graph()
        val r = ring(parents = 1, children = 6, jumps = 1)
        for (n in r) g.edge("中心", n.title, n.edgeType)
        for (i in 0 until 6) {
            g.edge("子级$i", "孙$i", "Child")
            g.edge("孙$i", "曾孙$i", "Child")
        }
        val h1 = expandLayered("中心", r, g::of, depth = 1, caps = caps()).hidden
        val h2 = expandLayered("中心", r, g::of, depth = 2, caps = caps()).hidden
        val h3 = expandLayered("中心", r, g::of, depth = 3, caps = caps()).hidden
        assertTrue(
            "depth1=$h1 depth2=$h2 depth3=$h3：层数越多，剩下的不能更多",
            h1 >= h2 && h2 >= h3,
        )
        assertTrue("低档位必须承认有东西没画（旧口径这里是 0）", h1 > 0)
    }
}
