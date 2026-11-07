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
    ) = pruneCrossings(pos, sizes, edges, depths, center, cx, cy)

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
    fun `第二层的线穿过别家节点_裁掉这个节点`() {
        val pos = mapOf(
            "P1" to Pt(-100f, -100f),   // 第一层父
            "X" to Pt(0f, -150f),        // 挡在斜线中间的别家节点
            "C1" to Pt(100f, -200f),    // 第二层
        )
        val edges = listOf(edge("C", "P1"), edge("C", "X"), edge("P1", "C1"))
        val dropped = prune(pos, edges, mapOf("P1" to 1, "X" to 1, "C1" to 2))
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
        val pos = mapOf(
            "P1" to Pt(-100f, -100f),
            "X" to Pt(0f, -150f),
            "C1" to Pt(100f, -200f),
            "G1" to Pt(100f, -300f),   // C1 的子
        )
        val edges = listOf(
            edge("C", "P1"), edge("C", "X"),
            edge("P1", "C1"), edge("C1", "G1"),
        )
        val dropped = prune(pos, edges, mapOf("P1" to 1, "X" to 1, "C1" to 2, "G1" to 3))
        assertTrue("冲突节点没裁掉：$dropped", "C1" in dropped)
        assertTrue("C1 裁了但 G1 还在，会留一条悬空线：$dropped", "G1" in dropped)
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
