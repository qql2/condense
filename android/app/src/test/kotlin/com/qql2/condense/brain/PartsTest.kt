package com.qql2.condense.brain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 连通分量的断言。
 *
 * 这里最容易错、也最难靠肉眼发现的三种情况：
 *  1. **入边忘了算**——节点文件只存出边，反向索引要在调用方补；这里用无向函数，
 *     测试里必须保证 A→B 时 B 也认为 A 是邻居，否则切出来的团比图上多。
 *  2. **scope 泄漏**——目标模式只该在目标节点里切，团不能被外部节点拉大。
 *  3. **同大小团的顺序不稳**——顺序不稳会让缩略图上的云每次重排都换位置，
 *     用户会以为「子图变了」。
 */
class PartsTest {

    /** 双向邻接：与 BrainScreen 里的 adjacency 同口径（出边 + 反向边）。 */
    private fun adj(vararg edges: Pair<String, String>): (String) -> Collection<String> {
        val m = HashMap<String, MutableSet<String>>()
        for ((a, b) in edges) {
            m.getOrPut(a) { mutableSetOf() }.add(b)
            m.getOrPut(b) { mutableSetOf() }.add(a)
        }
        return { t -> m[t].orEmpty() }
    }

    @Test
    fun `全连通只有一个分量`() {
        val f = adj("A" to "B", "B" to "C", "C" to "D")
        val parts = connectedParts(listOf("A", "B", "C", "D"), f)
        assertEquals(1, parts.size)
        assertEquals(4, parts[0].size)
    }

    @Test
    fun `两团分开_大的在前`() {
        val f = adj("A" to "B", "B" to "C", "X" to "Y")
        val parts = connectedParts(listOf("A", "B", "C", "X", "Y"), f)
        assertEquals(2, parts.size)
        assertEquals(listOf("A", "B", "C"), parts[0].titles)
        assertEquals(listOf("X", "Y"), parts[1].titles)
    }

    @Test
    fun `孤立节点自成一团`() {
        val f = adj("A" to "B")
        val parts = connectedParts(listOf("A", "B", "孤岛"), f)
        assertEquals(2, parts.size)
        assertEquals(listOf("孤岛"), parts[1].titles)
        assertEquals("孤岛", parts[1].hub)
    }

    @Test
    fun `没有边的图_每个节点一团`() {
        val f = adj()
        val parts = connectedParts(listOf("A", "B", "C"), f)
        assertEquals(3, parts.size)
        assertTrue(parts.all { it.size == 1 })
    }

    @Test
    fun `scope 之外不参与_团不被拉大`() {
        // A-B 连着，B-C 也连着，但 C 不在 scope 里：A、B 应成一团且不含 C
        val f = adj("A" to "B", "B" to "C")
        val parts = connectedParts(listOf("A", "B"), f)
        assertEquals(1, parts.size)
        assertEquals(listOf("A", "B"), parts[0].titles)
    }

    @Test
    fun `枢纽取团内度数最高的`() {
        // B 有 3 个邻居，是这团的枢纽
        val f = adj("B" to "A", "B" to "C", "B" to "D")
        val parts = connectedParts(listOf("A", "B", "C", "D"), f)
        assertEquals("B", parts[0].hub)
    }

    @Test
    fun `同大小团的顺序稳定`() {
        val f = adj("A" to "B", "C" to "D")
        val p1 = connectedParts(listOf("C", "D", "A", "B"), f).map { it.titles }
        val p2 = connectedParts(listOf("A", "B", "C", "D"), f).map { it.titles }
        // 两团都是 2 个：先按大小（相同），再按首个标题字典序 → A/B 在前，且两种输入顺序结果一致
        assertEquals(p1.map { it.sorted() }, p2.map { it.sorted() })
        assertEquals(listOf("A", "B"), p2[0])
    }

    @Test
    fun `自环不影响分量划分`() {
        val f = adj("A" to "A", "A" to "B")
        val parts = connectedParts(listOf("A", "B"), f)
        assertEquals(1, parts.size)
        assertEquals(2, parts[0].size)
    }

    @Test
    fun `partOf 找得到也找得到空`() {
        val f = adj("A" to "B")
        val parts = connectedParts(listOf("A", "B", "C"), f)
        assertEquals(listOf("A", "B"), partOf(parts, "B")?.titles)
        assertNull(partOf(parts, "不存在"))
    }

    @Test
    fun `槽位_团少时全画`() {
        val parts = (0 until 3).map { Part(listOf("n$it"), "n$it") }
        val slots = minimapSlots(parts, 1)
        assertEquals(3, slots.size)
        assertTrue(slots.none { it.rest })
        assertEquals(listOf(0, 1, 2), slots.map { it.partIndex })
    }

    @Test
    fun `槽位_团多时前五加剩余`() {
        val parts = (0 until 30).map { Part(List(it + 1) { i -> "n$i" }, "n0") }
        val slots = minimapSlots(parts, 0)
        assertEquals(6, slots.size)
        assertEquals(5, slots.count { !it.rest })
        assertTrue(slots.last().rest)
        // 剩余格装的是第 6..30 团（大小 6..30）的合计 = 450
        assertEquals((6..30).sum(), slots.last().count)
    }

    @Test
    fun `槽位_当前团必须到场`() {
        val parts = (0 until 30).map { Part(List(it + 1) { i -> "n$i" }, "n0") }
        val slots = minimapSlots(parts, 20)
        assertTrue("当前团被并进剩余就找不到『我在哪』了", slots.any { it.partIndex == 20 })
    }

    @Test
    fun `槽位_空输入返回空`() {
        assertTrue(minimapSlots(emptyList(), -1).isEmpty())
    }
}
