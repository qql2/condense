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
    fun `云团_不画当前团`() {
        val parts = (0 until 3).map { Part(List(it + 1) { i -> "n$i" }, "n0") }
        val slots = cloudSlots(parts, 1)
        // 你就站在那团里：再画一朵"你在的云"既没用，还会让人以为点了能走
        assertEquals(2, slots.size)
        assertTrue("当前团不该出现在云里", slots.none { it.partIndex == 1 })
    }

    @Test
    fun `云团_只剩一团时不出云`() {
        val parts = listOf(Part(listOf("a", "b"), "a"))
        assertTrue("只有一团（且是当前团）时不该有云", cloudSlots(parts, 0).isEmpty())
    }

    @Test
    fun `云团_团多时取最大的几团加一朵剩余`() {
        // parts 已按大小降序：大小 30,29,...,1
        val parts = (0 until 30).map { Part(List(30 - it) { i -> "n$i" }, "n0") }
        val slots = cloudSlots(parts, 0, max = 4)
        assertEquals(4, slots.size)
        assertEquals("前三个是最大的三团", listOf(1, 2, 3), slots.take(3).map { it.partIndex })
        assertTrue("最后一朵是剩余合计", slots.last().rest)
        val kept = slots.take(3).map { it.partIndex }.toSet()
        val expect = parts.indices.filter { it != 0 && it !in kept }.sumOf { parts[it].size }
        assertEquals(expect, slots.last().count)
    }

    @Test
    fun `云团_剩余那朵指向剩下里最大的`() {
        val parts = (0 until 10).map { Part(List(10 - it) { i -> "n$i" }, "n0") }
        val slots = cloudSlots(parts, 0, max = 3)
        // 当前是 0，取 1、2 两团，剩余指向 3（原表第三大）
        assertEquals(1, slots[0].partIndex)
        assertEquals(2, slots[1].partIndex)
        assertEquals(3, slots.last().partIndex)
    }

    @Test
    fun `云团_半径按节点数开方_大的那朵更大`() {
        val a = cloudAnchors(400f, 700f, listOf(1, 100))
        assertEquals(2, a.size)
        assertTrue("100 个节点的云应该比 1 个的大", a[1].r > a[0].r)
        // √ 编码：10 倍差距不该变成 10 倍半径
        assertTrue("半径比 ${a[1].r / a[0].r} 不该接近 10", a[1].r / a[0].r < 2.2f)
    }

    @Test
    fun `云团_都落在视口内`() {
        val a = cloudAnchors(400f, 700f, listOf(5, 5, 5, 5))
        a.forEach { c ->
            assertTrue("x=${c.x} 跑出视口", c.x in 0f..400f)
            assertTrue("y=${c.y} 跑出视口", c.y in 0f..700f)
            assertTrue("半径 ${c.r} 太离谱", c.r in 40f..120f)
        }
    }

    @Test
    fun `云团_命中只认云内的点`() {
        val slots = listOf(CloudSlot(5, 1, false))
        val a = cloudAnchors(400f, 700f, listOf(5))
        assertEquals(0, cloudHit(a[0].x, a[0].y, a, slots))
        assertTrue("离云心远得多不该命中", cloudHit(a[0].x + a[0].r * 2f, a[0].y, a, slots) < 0)
    }

    @Test
    fun `云团_两朵重叠取最近的那朵`() {
        val anchors = listOf(
            com.qql2.condense.brain.CloudAnchor(100f, 100f, 60f),
            com.qql2.condense.brain.CloudAnchor(140f, 100f, 60f),
        )
        val slots = listOf(CloudSlot(1, 0, false), CloudSlot(1, 1, false))
        assertEquals(0, cloudHit(105f, 100f, anchors, slots))
        assertEquals(1, cloudHit(135f, 100f, anchors, slots))
    }
}
