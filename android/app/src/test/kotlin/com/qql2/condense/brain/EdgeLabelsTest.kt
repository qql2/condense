package com.qql2.condense.brain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 边标签放置（S79）。
 *
 * 锁的是线上出过的那次事故：中心「提取与迁移」→「巩固」的连线上没有标签。
 *
 * 几何全部取自**真机截图反推**（realme RMX3357，1080×2400 @480dpi → 360dp 宽，
 * 标准档 72%）：
 * - 中心胶囊 89.7×34.3dp，中心 (179.8, 415.2)
 * - 「巩固」在左列 COL_X，位置 (85.2, 472)，胶囊 45×26
 * - 标签「基座」26×17
 *
 * 315dp 宽时（模拟器 411dp）这条边反而放得下——所以**屏幕越窄越容易中招**，
 * 用模拟器验会漏掉，这也是当初没发现的第二个原因。
 */
class EdgeLabelsTest {

    private fun box(w: Float, h: Float) = Box(listOf("x"), "x", w, h, 16f)

    // 真机几何
    private val cx = 179.8f
    private val cy = 415.2f
    private val center = box(89.7f, 34.3f)
    private val gong = Pt(85.2f, 472f)
    private val gongBox = box(45f, 26f)
    private val labelW = 26f
    private val labelH = 17f

    private fun overlapsBox(s: LabelSpot, p: Pt, b: Box): Boolean {
        val x0 = p.x - b.w / 2f; val x1 = p.x + b.w / 2f
        val y0 = p.y - b.h / 2f; val y1 = p.y + b.h / 2f
        return !(s.x1 < x0 || s.x0 > x1 || s.y1 < y0 || s.y0 > y1)
    }

    /** 旧算法（S11~S78）：t 从 0.58 只往中心退，y 固定 -9。留着当"事故复现"。 */
    private fun oldPlace(px: Float, py: Float, w: Float, h: Float): Float? {
        val rects = listOf(
            Triple(gong, gongBox, 0),
            Triple(Pt(cx, cy), center, 0),
        )
        var t = 0.58f
        while (t >= 0.18f) {
            val lx = cx + (px - cx) * t
            val ly = cy + (py - cy) * t - 9f
            val s = LabelSpot(lx, ly, w, h)
            if (rects.none { (p, b, _) -> overlapsBox(s, p, b) }) return t
            t -= 0.05f
        }
        return null
    }

    @Test
    fun `事故现场_这条边必须有标签`() {
        val out = placeEdgeLabels(
            cx, cy, center,
            mapOf("巩固" to gong), mapOf("巩固" to gongBox), listOf("巩固"),
        ) { labelW to labelH }
        val s = out["巩固"]
        assertNotNull("这条边必须有标签（线上就是它消失）", s)
        s!!
        assertTrue("标签压住了中心胶囊", !overlapsBox(s, Pt(cx, cy), center))
        assertTrue("标签压住了邻居", !overlapsBox(s, gong, gongBox))
    }

    @Test
    fun `旧算法在同一几何下必定失败_这是根因的证据`() {
        // 旧算法只朝中心退；而这条边能放下的位置全在 t>=0.62（靠邻居那一侧），
        // 于是 0.58→0.18 每一个候选都撞在中心胶囊上 → 静默丢弃
        assertNull("旧算法在这里应当放不下——这就是「连线没有文字」的根因", oldPlace(gong.x, gong.y, labelW, labelH))
    }

    @Test
    fun `同一个几何_新算法给出的位置确实放得下`() {
        val out = placeEdgeLabels(
            cx, cy, center,
            mapOf("巩固" to gong), mapOf("巩固" to gongBox), listOf("巩固"),
        ) { labelW to labelH }
        val s = out.getValue("巩固")
        // 位置应当在靠邻居那侧（t > 0.6），而不是被推向中心
        val t = (s.x - cx) / (gong.x - cx)
        assertTrue("应当落在靠邻居那侧（t=$t）", t > 0.6f)
    }

    @Test
    fun `长边的标签落在两框中间_不再偏到五十八点`() {
        // S118 用户裁决：长边明明有一大段空白，标签就该在正中间。
        val far = Pt(cx + 300f, cy + 60f)
        val out = placeEdgeLabels(
            cx, cy, center,
            mapOf("远" to far), mapOf("远" to box(120f, 34f)), listOf("远"),
        ) { 24f to 17f }
        val s = out.getValue("远")
        val dx = far.x - cx; val dy = far.y - cy
        val t = ((s.x - cx) * dx + (s.y - cy) * dy) / (dx * dx + dy * dy)
        assertTrue("长边上的标签应当在中段（t=$t）", abs(t - 0.5f) < 0.06f)
    }

    @Test
    fun `深层边的标签跟的是父到子这条线_不是中心的射线`() {
        // 线上看到的「飘影」：第二层→第三层那一大段空白里，标签全挤在屏幕中间几列叠成竖排。
        // 根因是旧算法把所有边都当成「中心 → 目标」的射线——第二层的父在横向几百 dp 之外，
        // 算出来的落点和实际那条线毫无关系，于是全部堆到中心脚下互相避让。
        val parent = Pt(60f, 470f)
        val child = Pt(100f, 620f)
        val out = placeEdgeLabels(
            edges = listOf(BrainEdge("父", "子", "Base", "out")),
            center = "中心",
            cx = 180f,
            cy = 400f,
            centerBox = center,
            positions = mapOf("父" to parent, "子" to child),
            boxes = mapOf("父" to box(70f, 30f), "子" to box(80f, 30f)),
        ) { 27f to 17f }
        val s = out.getValue("子")
        val dx = child.x - parent.x
        val dy = child.y - parent.y
        val t = ((s.x - parent.x) * dx + (s.y - parent.y) * dy) / (dx * dx + dy * dy)
        assertTrue("应当落在父→子之间的中段（t=$t）", t > 0.4f && t < 0.62f)
        // 到这条线的垂距：贴线放置时只有 h/2+1 ≈ 9.5dp 的偏移
        val perp = abs((s.x - parent.x) * dy - (s.y - parent.y) * dx) / hypot(dx, dy)
        assertTrue("标签离父→子这条线太远（垂距 $perp dp）", perp < 14f)
    }

    @Test
    fun `多个深层边的标签各在各的线上_不叠成一列`() {
        // 三个父各自一个子，纵向拉开。修好起点之后，标签应当跟着各自的线散开，而不是挤成一堆。
        val parents = mapOf("甲" to Pt(60f, 470f), "乙" to Pt(180f, 470f), "丙" to Pt(300f, 470f))
        val children = mapOf("甲子" to Pt(40f, 640f), "乙子" to Pt(180f, 640f), "丙子" to Pt(320f, 640f))
        val pos = parents + children
        val out = placeEdgeLabels(
            edges = listOf(
                BrainEdge("甲", "甲子", "Base", "out"),
                BrainEdge("乙", "乙子", "Base", "out"),
                BrainEdge("丙", "丙子", "Base", "out"),
            ),
            center = "中心",
            cx = 180f,
            cy = 400f,
            centerBox = center,
            positions = pos,
            boxes = pos.mapValues { box(70f, 30f) },
        ) { 27f to 17f }
        assertEquals("三条边都应当拿到标签（实际 ${out.size}/3）", 3, out.size)
        for ((title, s) in out) {
            for ((other, o) in out) if (other != title) {
                assertTrue("$title 与 $other 的标签叠在一起", !s.hits(o))
            }
        }
        // 每个标签都该在**自己那条线**附近（垂距 < 14dp），不是被避让推到别处
        for (e in listOf("甲" to "甲子", "乙" to "乙子", "丙" to "丙子")) {
            val a = pos.getValue(e.first); val b = pos.getValue(e.second)
            val s = out.getValue(e.second)
            val dx = b.x - a.x; val dy = b.y - a.y
            val perp = abs((s.x - a.x) * dy - (s.y - a.y) * dx) / hypot(dx, dy)
            assertTrue("${e.second} 的标签不在自己那条线上（垂距 $perp dp）", perp < 14f)
        }
    }

    @Test
    fun `线上被两个框夹死时_退到线外`() {
        // 中心 200 宽，邻居就在左边、同一高度，两个框之间没有缝
        val wide = box(200f, 44f)
        val p = Pt(-90f, 0f)
        val out = placeEdgeLabels(
            0f, 0f, wide,
            mapOf("邻居" to p), mapOf("邻居" to box(40f, 30f)), listOf("邻居"),
        ) { 24f to 17f }
        val s = out["邻居"]
        assertNotNull("线上没位置时应当退到线外，而不是直接消失", s)
        s!!
        assertTrue("应当离开中线（|y| 变大）", abs(s.y) > 20f)
        assertTrue("线外也不能压框", !overlapsBox(s, Pt(0f, 0f), wide))
        assertTrue(!overlapsBox(s, p, box(40f, 30f)))
    }

    @Test
    fun `多个邻居_每个放下的标签都不压节点也不互相压`() {
        val pos = mapOf(
            "上" to Pt(cx, cy - 70f),
            "下" to Pt(cx, cy + 70f),
            "左" to Pt(cx - 96f, cy + 40f),
            "右" to Pt(cx + 96f, cy - 30f),
        )
        val boxes = pos.mapValues { box(60f, 34f) }
        val out = placeEdgeLabels(cx, cy, center, pos, boxes, pos.keys.toList()) { 27f to 17f }
        assertTrue("至少一半邻居应当拿到标签（实际 ${out.size}/4）", out.size >= 2)
        for ((title, s) in out) {
            assertTrue("$title 的标签压住了中心", !overlapsBox(s, Pt(cx, cy), center))
            for ((other, p) in pos) {
                assertTrue("$title 的标签压住了节点 $other", !overlapsBox(s, p, boxes.getValue(other)))
            }
            for ((other, o) in out) {
                if (other != title) assertTrue("$title 与 $other 的标签重叠", !s.hits(o))
            }
        }
    }

    @Test
    fun `两个节点几乎重合时_要么不放要么不压字`() {
        // 线外退让让"完全夹死"变得少见，但底线不变：**绝不压在任何框上**。
        // 所以这里不断言"一定为空"，只断言"放下来就必须干净"
        val out = placeEdgeLabels(
            cx, cy, center,
            mapOf("贴脸" to Pt(cx + 2f, cy + 1f)),
            mapOf("贴脸" to box(110f, 32f)),
            listOf("贴脸"),
        ) { 24f to 17f }
        out["贴脸"]?.let { s ->
            assertTrue("标签压住了中心", !overlapsBox(s, Pt(cx, cy), center))
            assertTrue("标签压住了邻居", !overlapsBox(s, Pt(cx + 2f, cy + 1f), box(110f, 32f)))
        }
    }

    @Test
    fun `邻居不在布局里时跳过而不是崩`() {
        val out = placeEdgeLabels(cx, cy, center, emptyMap(), emptyMap(), listOf("幽灵")) { 24f to 17f }
        assertTrue(out.isEmpty())
    }

    @Test
    fun `同方向的两个邻居_标签不会叠在一起`() {
        val a = Pt(cx + 120f, cy - 20f)
        val b = Pt(cx + 120f, cy + 40f)
        val out = placeEdgeLabels(
            cx, cy, center,
            mapOf("A" to a, "B" to b),
            mapOf("A" to box(70f, 34f), "B" to box(70f, 34f)),
            listOf("A", "B"),
        ) { 24f to 17f }
        assertEquals(2, out.size)
        assertTrue("两个标签重叠了", !out.getValue("A").hits(out.getValue("B")))
    }
}
