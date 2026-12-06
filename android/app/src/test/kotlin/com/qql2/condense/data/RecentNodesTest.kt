package com.qql2.condense.data

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 「最近访问」的口径（S173）。
 *
 * 这层是纯函数，因为它决定的是**用户看到的那 5 条是什么**：
 * 顺序错了（最近访问排到最后）、去重漏了（同一节点占两格）、上限漏了（列表涨成索引），
 * 都是"看不出 bug 的 bug"——搜索面板照样打开，只是答不上"我刚才在看哪儿"。
 */
class RecentNodesTest {

    @Test
    fun `最近访问置顶 且不重复`() {
        var list = emptyList<String>()
        list = RecentNodes.push(list, "A")
        list = RecentNodes.push(list, "B")
        list = RecentNodes.push(list, "A")
        assertEquals(listOf("A", "B"), list)
    }

    @Test
    fun `最多五条 超出的从尾部丢`() {
        var list = emptyList<String>()
        (1..8).forEach { list = RecentNodes.push(list, "节点$it") }
        assertEquals(RecentNodes.LIMIT, list.size)
        assertEquals("节点8", list.first())
        assertEquals("节点4", list.last())
    }

    @Test
    fun `空白标题不算一次访问`() {
        val list = listOf("A")
        assertEquals(list, RecentNodes.push(list, "   "))
        assertEquals(list, RecentNodes.push(list, ""))
    }

    @Test
    fun `编解码能往返 且坏值只得到空列表`() {
        val list = listOf("三层交换机", "A/B 测试", "带 空格 的标题")
        assertEquals(list, RecentNodes.decode(RecentNodes.encode(list)))
        assertEquals(emptyList<String>(), RecentNodes.decode(null))
        assertEquals(emptyList<String>(), RecentNodes.decode(""))
    }

    @Test
    fun `解码时会去重并截断`() {
        val raw = listOf("A", "A", "B", "C", "D", "E", "F").joinToString("\u0001")
        assertEquals(listOf("A", "B", "C", "D", "E"), RecentNodes.decode(raw))
    }
}
