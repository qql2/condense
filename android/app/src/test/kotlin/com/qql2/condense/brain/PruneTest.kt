package com.qql2.condense.brain

import com.qql2.condense.ui.AnimSpeed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 连线冲突裁剪（S97）+ 动画速度档位。
 *
 * 这里守的是用户那两条硬约束：
 *  - 第二、三层的线不能穿过节点、不能互相交叉
 *  - 第一层的线**可以**穿过节点（它们只有一个源头，读得出来）
 */
class PruneTest {

    private fun box(w: Float = 30f, h: Float = 20f) = NodeRect(w, h)

    private fun edge(from: String, to: String) = BrainEdge(from, to, "Child", "out")

    private fun prune(
        pos: Map<String, Pt>,
        edges: List<BrainEdge>,
        depths: Map<String, Int>,
        sizes: Map<String, NodeRect> = pos.keys.associateWith { box() },
        center: String = "C",
        cx: Float = 0f,
        cy: Float = 0f,
        checkCrossings: Boolean = true,
    ) = pruneCrossings(pos, sizes, edges, depths, center, cx, cy, checkCrossings)

    @Test
    fun `第一层的线穿过节点_不裁`() {
        // 中心 → A 的线正好穿过 B，但第一层只有一个源头，允许
        val pos = mapOf("A" to Pt(0f, -100f), "B" to Pt(0f, -50f))
        val dropped = prune(
            pos,
            listOf(edge("C", "A"), edge("C", "B")),
            mapOf("A" to 1, "B" to 1),
        )
        assertTrue("第一层豁免被破坏了：$dropped", dropped.isEmpty())
    }

    @Test
    fun `第二层的线穿过旁支深层节点_裁掉这个节点`() {
        // S100 起「同父兄弟 / 第一层折行行」的穿框被豁免，所以挡路节点必须真的是
        // **另一条支路的深层节点**（父 P2），才能继续测「穿过别家节点 → 裁」。
        val pos = mapOf(
            "P1" to Pt(-100f, -100f),
            "P2" to Pt(250f, -100f),
            "X" to Pt(0f, -150f),        // P2 的深层子节点，挡在 P1→C1 中间
            "C1" to Pt(200f, -250f),
        )
        val edges = listOf(
            edge("C", "P1"), edge("C", "P2"), edge("P2", "X"), edge("P1", "C1"),
        )
        val dropped = prune(pos, edges, mapOf("P1" to 1, "P2" to 1, "X" to 2, "C1" to 2))
        assertEquals(setOf("C1"), dropped)
    }

    @Test
    fun `两条第二层的线交叉_至少裁掉一条`() {
        val pos = mapOf(
            "P1" to Pt(-100f, -100f),
            "P2" to Pt(100f, -100f),
            "C1" to Pt(100f, -220f),   // P1 → 右边
            "C2" to Pt(-100f, -220f),  // P2 → 左边：两条线交叉成 X
        )
        val edges = listOf(
            edge("C", "P1"), edge("C", "P2"),
            edge("P1", "C1"), edge("P2", "C2"),
        )
        val dropped = prune(pos, edges, mapOf("P1" to 1, "P2" to 1, "C1" to 2, "C2" to 2))
        assertTrue("交叉的两条深层边必须裁掉一条：$dropped", dropped.isNotEmpty())
        assertTrue("不该把第一层也裁了：$dropped", dropped.none { it == "P1" || it == "P2" })
    }

    @Test
    fun `裁掉父节点时连带裁掉它的后代_不留悬空边`() {
        // 同上：X 改成旁支深层节点，避免被 S100 的同源豁免放过。
        val pos = mapOf(
            "P1" to Pt(-100f, -100f),
            "P2" to Pt(250f, -100f),
            "X" to Pt(0f, -150f),
            "C1" to Pt(200f, -250f),
            "G1" to Pt(200f, -350f),   // C1 的子
        )
        val edges = listOf(
            edge("C", "P1"), edge("C", "P2"), edge("P2", "X"),
            edge("P1", "C1"), edge("C1", "G1"),
        )
        val dropped = prune(pos, edges, mapOf("P1" to 1, "P2" to 1, "X" to 2, "C1" to 2, "G1" to 3))
        assertTrue("冲突节点没裁掉：$dropped", "C1" in dropped)
        assertTrue("C1 裁了但 G1 还在，会留一条悬空线：$dropped", "G1" in dropped)
    }

    // ── S100：同源穿框豁免的边界，逐条钉死 ──────────────────────────────

    @Test
    fun `深层线穿过同父兄弟_不裁`() {
        // 真机「技能 → Fitts & Posner」的线穿过同父兄弟「ACT-R」，
        // 源头唯一、终点明确，不该因此把节点裁掉（裁了下方就空一大片）。
        val pos = mapOf(
            "P1" to Pt(0f, -100f),
            "S1" to Pt(0f, -200f),
            "S2" to Pt(0f, -320f),     // P1→S2 必然穿过 S1
        )
        val edges = listOf(edge("C", "P1"), edge("P1", "S1"), edge("P1", "S2"))
        val dropped = prune(pos, edges, mapOf("P1" to 1, "S1" to 2, "S2" to 2))
        assertTrue("同父兄弟的穿框被误裁：$dropped", dropped.isEmpty())
    }

    /**
     * 第二层边穿过第一层折行行的兄弟 → **必须裁**（S113）。
     *
     * S100 曾经豁免过这一条（理由是「两者同源于中心，读得出谁连谁」），
     * 实测的代价是主力机上「责任范围 → 在边界内自主生成任务」这条线
     * 一路穿过「目标」「主动巡检」「OpenAI dots」三个框——用户直接指着截图说违规。
     *
     * 按用户定的规矩：**只有从中心出发的第一层辐射线能穿框**，
     * 第二层往下的线一条都不许。同源不是理由：读者看到的是线从框里穿过去，
     * 而不是「这两个框有同一个爸爸」。
     */
    @Test
    fun `深层线穿过第一层折行行的兄弟_必须裁`() {
        val pos = mapOf(
            "P1" to Pt(0f, -100f),
            "B1" to Pt(0f, -160f),     // 第一层折行行
            "C1" to Pt(0f, -300f),
        )
        val edges = listOf(edge("C", "P1"), edge("C", "B1"), edge("P1", "C1"))
        val dropped = prune(pos, edges, mapOf("P1" to 1, "B1" to 1, "C1" to 2))
        assertTrue("穿框的深层节点必须裁掉：$dropped", "C1" in dropped)
    }

    @Test
    fun `同源穿框被豁免_但深层边交叉仍裁`() {
        // 豁免只放宽「穿框」，S97 最核心的「深层线不许交叉」一条都没松。
        val pos = mapOf(
            "P1" to Pt(-100f, -100f),
            "P2" to Pt(100f, -100f),
            "B1" to Pt(0f, -160f),     // 同源折行行（豁免穿框）
            "C1" to Pt(100f, -260f),   // P1 → 右
            "C2" to Pt(-100f, -260f),  // P2 → 左：两条深层边交叉
        )
        val edges = listOf(
            edge("C", "P1"), edge("C", "P2"), edge("C", "B1"),
            edge("P1", "C1"), edge("P2", "C2"),
        )
        val dropped = prune(pos, edges, mapOf("P1" to 1, "P2" to 1, "B1" to 1, "C1" to 2, "C2" to 2))
        assertTrue("深层边交叉必须裁掉一条：$dropped", dropped.isNotEmpty())
    }

    @Test
    fun `从同一源头出发的边不算交叉`() {
        val pos = mapOf("P1" to Pt(-100f, -100f), "P2" to Pt(100f, -100f))
        val dropped = prune(
            pos,
            listOf(edge("C", "P1"), edge("C", "P2")),
            mapOf("P1" to 1, "P2" to 1),
        )
        assertTrue("共享中心的辐射线被误判成交叉：$dropped", dropped.isEmpty())
    }

    @Test
    fun `没有深层边时不裁`() {
        val pos = mapOf("P1" to Pt(-80f, -100f), "P2" to Pt(80f, -100f))
        assertTrue(
            prune(pos, listOf(edge("C", "P1"), edge("C", "P2")), mapOf("P1" to 1, "P2" to 1)).isEmpty(),
        )
    }

    /**
     * 「全部」档只放宽**线与线交叉**，**穿框照裁**（S114）。
     *
     * S106 当初在这一档把整个 `conflicts()` 关掉了，用户于是又在那一档里看到
     * 第二层的线穿过第一层的框。规矩不该因为档位不同就失效：
     * 线交叉还能读（还能看出谁连谁），线穿过框就读不出那条边连给谁了。
     */
    @Test
    fun `不裁交叉时穿框仍然要裁`() {
        val pos = mapOf(
            "P1" to Pt(0f, -100f),
            "B1" to Pt(0f, -160f),     // 第一层折行行，挡在中间
            "C1" to Pt(0f, -300f),     // P1 的第二层孩子
        )
        val edges = listOf(edge("C", "P1"), edge("C", "B1"), edge("P1", "C1"))
        val depths = mapOf("P1" to 1, "B1" to 1, "C1" to 2)
        assertTrue(
            "穿框必须照裁：${prune(pos, edges, depths, checkCrossings = false)}",
            "C1" in prune(pos, edges, depths, checkCrossings = false),
        )
        // 两条深层边交叉、但不穿框：放宽后都留下
        val cross = mapOf(
            "P1" to Pt(-100f, -100f),
            "P2" to Pt(100f, -100f),
            "C1" to Pt(100f, -260f),
            "C2" to Pt(-100f, -260f),
        )
        val crossEdges = listOf(
            edge("C", "P1"), edge("C", "P2"), edge("P1", "C1"), edge("P2", "C2"),
        )
        val crossDepths = mapOf("P1" to 1, "P2" to 1, "C1" to 2, "C2" to 2)
        assertTrue(
            "放宽档不该再为交叉裁人：${prune(cross, crossEdges, crossDepths, checkCrossings = false)}",
            prune(cross, crossEdges, crossDepths, checkCrossings = false).isEmpty(),
        )
        assertTrue(
            "严格档仍然要裁：${prune(cross, crossEdges, crossDepths)}",
            prune(cross, crossEdges, crossDepths).isNotEmpty(),
        )
    }
}

class AnimSpeedTest {

    @Test
    fun `三档循环_快档回到慢档`() {
        assertEquals(AnimSpeed.NORMAL, AnimSpeed.SLOW.next())
        assertEquals(AnimSpeed.FAST, AnimSpeed.NORMAL.next())
        assertEquals(AnimSpeed.SLOW, AnimSpeed.FAST.next())
    }

    @Test
    fun `时长与刚度都是单调的`() {
        assertTrue(AnimSpeed.SLOW.ms(220) > AnimSpeed.NORMAL.ms(220))
        assertTrue(AnimSpeed.NORMAL.ms(220) > AnimSpeed.FAST.ms(220))
        assertTrue(AnimSpeed.SLOW.stiffness < AnimSpeed.NORMAL.stiffness)
        assertTrue(AnimSpeed.NORMAL.stiffness < AnimSpeed.FAST.stiffness)
    }

    @Test
    fun `时长有下限_快档不会快到看不见`() {
        assertTrue(AnimSpeed.FAST.ms(100) >= 60)
        assertTrue(AnimSpeed.SLOW.ms(1000) <= 1200)
    }

    @Test
    fun `未知存档回落标准档`() {
        assertEquals(AnimSpeed.NORMAL, AnimSpeed.parse(null))
        assertEquals(AnimSpeed.NORMAL, AnimSpeed.parse("???"))
        assertEquals(AnimSpeed.FAST, AnimSpeed.parse("FAST"))
    }

}
