package com.qql2.condense.brain

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 方向性多层展开的断言。
 *
 * 这里最要紧的一条是用户明确说出的规则：**展开 B 时不显示 B 与中心之间的节点**。
 * 写成可测的形式就是「候选只要还挨着任何一个更内层的节点（父除外），就不许进来」。
 * 这条判据错了不会崩，只会让图越展越乱——所以必须锁死。
 */
class LayeredTest {

    private fun links(vararg e: Triple<String, String, String>): (String) -> List<Link> {
        val m = HashMap<String, MutableList<Link>>()
        for ((a, b, t) in e) {
            m.getOrPut(a) { mutableListOf() }.add(Link(b, t))
            m.getOrPut(b) { mutableListOf() }.add(Link(a, t))
        }
        return { t -> m[t].orEmpty() }
    }

    private fun ring1(vararg titles: String): List<Neighbor> =
        titles.map { Neighbor(it, Bucket.CHILD, "child", "in", "Child") }

    @Test
    fun `一层时不展开`() {
        val f = links(Triple("A", "B", "Child"))
        val out = expandLayered("A", ring1("B"), f, depth = 1, caps = listOf(LayerCaps(4, 8)))
        assertEquals(1, out.nodes.size)
        assertEquals("A", out.nodes[0].parent)
        assertEquals(0, out.hidden)
    }

    @Test
    fun `两层时展开子节点的外侧邻居`() {
        // A-B 是环 1；B-D 是 B 的外侧（D 只挨着 B）
        val f = links(Triple("A", "B", "Child"), Triple("B", "D", "Child"))
        val out = expandLayered(
            "A", ring1("B"), f, depth = 2,
            caps = listOf(LayerCaps(8, 8), LayerCaps(4, 8)),
        )
        val d = out.nodes.firstOrNull { it.title == "D" }
        assertTrue("外侧节点必须被展开", d != null)
        assertEquals(2, d!!.depth)
        assertEquals("B", d.parent)
    }

    @Test
    fun `两层时不展开父子之间的节点`() {
        // C 同时挨着 A（中心）和 B —— 它落在 B 与中心之间，正是用户说的「会冲突」
        val f = links(
            Triple("A", "B", "Child"),
            Triple("B", "C", "Child"),
            Triple("A", "C", "Child"),
        )
        val out = expandLayered(
            "A", ring1("B"), f, depth = 2,
            caps = listOf(LayerCaps(8, 8), LayerCaps(4, 8)),
        )
        assertFalse(
            "落在父子之间的节点不该出现在第二层",
            out.nodes.any { it.title == "C" },
        )
    }

    @Test
    fun `不会重复展开同一个节点`() {
        val f = links(
            Triple("A", "B", "Child"),
            Triple("A", "E", "Child"),
            Triple("B", "D", "Child"),
            Triple("E", "D", "Child"),
        )
        val out = expandLayered(
            "A", ring1("B", "E"), f, depth = 3,
            caps = listOf(LayerCaps(8, 8), LayerCaps(4, 8), LayerCaps(3, 8)),
        )
        assertEquals(out.nodes.size, out.nodes.map { it.title }.distinct().size)
    }

    @Test
    fun `每父节点配额生效且记账`() {
        val f = links(
            Triple("A", "B", "Child"),
            Triple("B", "D1", "Child"),
            Triple("B", "D2", "Child"),
            Triple("B", "D3", "Child"),
        )
        val out = expandLayered(
            "A", ring1("B"), f, depth = 2,
            caps = listOf(LayerCaps(8, 8), LayerCaps(1, 8)),
        )
        assertEquals(1, out.nodes.count { it.depth == 2 })
        assertEquals("被配额挡掉的要记进未展开", 2, out.hidden)
    }

    @Test
    fun `每层配额生效`() {
        val f = links(
            Triple("A", "B", "Child"), Triple("A", "E", "Child"),
            Triple("B", "D1", "Child"), Triple("B", "D2", "Child"),
            Triple("E", "D3", "Child"), Triple("E", "D4", "Child"),
        )
        val out = expandLayered(
            "A", ring1("B", "E"), f, depth = 2,
            caps = listOf(LayerCaps(8, 8), LayerCaps(4, 2)),
        )
        assertEquals(2, out.nodes.count { it.depth == 2 })
        assertTrue(out.hidden >= 1)
    }

    @Test
    fun `三层能继续往外长`() {
        val f = links(
            Triple("A", "B", "Child"),
            Triple("B", "C", "Child"),
            Triple("C", "D", "Child"),
        )
        val out = expandLayered(
            "A", ring1("B"), f, depth = 3,
            caps = listOf(LayerCaps(8, 8), LayerCaps(4, 8), LayerCaps(3, 8)),
        )
        assertEquals(3, out.nodes.size)
        assertEquals(3, out.nodes.first { it.title == "D" }.depth)
    }
}

/**
 * 极坐标布局的不变量。
 *
 * 和带式布局同一套底线：不重叠、不出画布、裁掉的要记账。
 * 多层之后这三种错都更容易出现（半径更小、盒子更小、角度更密），所以断言不放松。
 */
class RadialLayoutTest {

    private val measure = TextWidth { text, center ->
        val size = if (center) 15f else 13f
        text.sumOf { c -> if (isCjk(c)) 1.0 else 0.55 }.toFloat() * size
    }
    private val measureDeep = TextWidth { text, center ->
        val size = (if (center) 15f else 13f) * 0.8f
        text.sumOf { c -> if (isCjk(c)) 1.0 else 0.55 }.toFloat() * size
    }

    private fun isCjk(c: Char): Boolean =
        c in '\u4e00'..'\u9fff' || c in '\u3000'..'\u303f' || c in '\uff00'..'\uffef'

    private fun rect(p: Pt, b: Box) =
        floatArrayOf(p.x - b.w / 2, p.y - b.h / 2, p.x + b.w / 2, p.y + b.h / 2)

    private fun overlap(a: FloatArray, b: FloatArray): Boolean =
        a[0] < b[2] && b[0] < a[2] && a[1] < b[3] && b[1] < a[3]

    private fun build(n1: Int, n2: Int, vw: Float, vh: Float): RadialLayout {
        // 造一张星形 + 一跳的图：中心 A，环 1 是 B0..Bn1，每个 B 往外挂 n2 个
        val ring = (0 until n1).map { "子级节点$it" }
        val links = HashMap<String, MutableList<Link>>()
        fun add(a: String, b: String) {
            links.getOrPut(a) { mutableListOf() }.add(Link(b, "Child"))
            links.getOrPut(b) { mutableListOf() }.add(Link(a, "Child"))
        }
        ring.forEach { add("中心节点", it) }
        ring.forEach { b -> repeat(n2) { i -> add(b, "$b-外$i") } }
        val layered = expandLayered(
            "中心节点", ring.map { Neighbor(it, Bucket.CHILD, "child", "in", "Child") },
            { t -> links[t].orEmpty() }, depth = 2,
            caps = listOf(LayerCaps(8, 8), LayerCaps(4, 12)),
        )
        return layoutRadial(
            layered = layered,
            vw = vw, vh = vh,
            measure = measure, measureDeep = measureDeep,
            capN = BrainConst.capNFor(vw),
            deepScale = 0.8f,
        )
    }

    @Test
    fun `两层布局不重叠`() {
        val l = build(4, 2, 390f, 700f)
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
    fun `都在画布里`() {
        val l = build(6, 3, 390f, 700f)
        for ((t, p) in l.positions) {
            val b = l.boxes.getValue(t)
            assertTrue("$t 越界 x", p.x - b.w / 2 >= -0.5f && p.x + b.w / 2 <= 390.5f)
            assertTrue("$t 越界 y", p.y - b.h / 2 >= -0.5f && p.y + b.h / 2 <= 700.5f)
        }
    }

    @Test
    fun `边都指向画出来的节点`() {
        val l = build(4, 2, 390f, 700f)
        for (e in l.edges) {
            assertTrue("边的两端都得在图里：$e", l.positions.containsKey(e.to))
        }
    }

    @Test
    fun `层号记录正确`() {
        val l = build(3, 2, 390f, 700f)
        assertTrue(l.depths.values.contains(1))
        assertTrue(l.depths.values.contains(2))
        assertFalse(l.depths.values.contains(3))
    }

    @Test
    fun `放不下的会被记账`() {
        // 极小画布：几乎什么都放不下，hidden 必须大于 0，而不是悄悄消失
        val l = build(8, 3, 200f, 240f)
        assertTrue("小画布上必须诚实记账", l.hidden > 0)
    }

    @Test
    fun `同输入同输出`() {
        val a = build(4, 2, 390f, 700f)
        val b = build(4, 2, 390f, 700f)
        assertEquals(a.positions, b.positions)
    }

    @Test
    fun `大屏放得下更多`() {
        val phone = build(6, 3, 390f, 700f)
        val tablet = build(6, 3, 800f, 1200f)
        assertTrue(
            "大屏能看得更远：平板上的节点数不该少于手机（${phone.positions.size} vs ${tablet.positions.size}）",
            tablet.positions.size >= phone.positions.size,
        )
        assertTrue("大屏的未展开数不应更多", tablet.hidden <= phone.hidden)
    }
}
