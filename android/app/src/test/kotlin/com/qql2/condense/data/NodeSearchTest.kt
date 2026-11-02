package com.qql2.condense.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 节点搜索（S40）。
 *
 * 三条在钉：标题命中排在正文命中前面；正文命中要把那句话带出来；
 * 孤立节点的判据**两边都看**（有入边不算孤立）。
 */
class NodeSearchTest {

    private fun node(title: String, vararg stmts: String, edges: List<Edge> = emptyList()) =
        CondenseNode(title = title, statements = stmts.map { Statement(it) }, edges = edges)

    @Test
    fun `标题命中排在正文命中前面`() {
        val nodes = listOf(
            node("注意力机制", "这里提到了 softmax 的具体做法。"),
            node("Softmax 归一化", "和注意力机制配合使用。"),
        )
        val hits = NodeSearch.search(nodes, "注意力")
        assertEquals("注意力机制", hits.first().title)
        assertTrue("标题命中必须在第一", hits.first().inTitle)
        // 第二条是正文命中（Softmax 节点的正文里提到了注意力机制）
        assertEquals("Softmax 归一化", hits[1].title)
        assertEquals("和注意力机制配合使用。", hits[1].snippet)
    }

    @Test
    fun `完全相等比包含更靠前`() {
        val nodes = listOf(node("手部追踪的实现细节"), node("手部追踪"))
        val hits = NodeSearch.search(nodes, "手部追踪")
        assertEquals("手部追踪", hits.first().title)
    }

    @Test
    fun `大小写不敏感`() {
        val hits = NodeSearch.search(listOf(node("Latency Budget")), "latency")
        assertEquals("Latency Budget", hits.first().title)
    }

    @Test
    fun `别名也能搜到`() {
        val n = CondenseNode(title = "手部追踪", aliases = listOf("Hand Tracking"))
        val hits = NodeSearch.search(listOf(n), "hand")
        assertEquals("手部追踪", hits.first().title)
        assertTrue(hits.first().inTitle)
    }

    @Test
    fun `空查询不返回任何东西`() {
        // 「孤立节点」列表是另一件事，不能混进搜索结果冒充命中
        assertTrue(NodeSearch.search(listOf(node("a", "b")), "  ").isEmpty())
    }

    @Test
    fun `正文只带第一句命中的`() {
        val n = node("X", "没有", "这里提到了 关键词", "又提到了 关键词")
        val hits = NodeSearch.search(listOf(n), "关键词")
        assertEquals("这里提到了 关键词", hits.first().snippet)
    }

    @Test
    fun `孤立节点：出边和入边都算连上了`() {
        val a = node("A", "陈述。", edges = listOf(Edge(type = "上下级", to = "B")))
        val b = node("B", "陈述。") // 别人指向它，自己没有出边 —— 不算孤立
        val c = node("C", "陈述。") // 谁也不连
        val iso = NodeSearch.isolated(listOf(a, b, c))
        assertEquals(listOf("C"), iso)
    }

    @Test
    fun `自环也算连上自己`() {
        val a = node("A", "陈述。", edges = listOf(Edge(type = "相关", to = "A")))
        assertTrue(NodeSearch.isolated(listOf(a)).isEmpty())
    }

    @Test
    fun `指向一个还不存在的节点时，那个名字不算节点`() {
        val a = node("A", "陈述。", edges = listOf(Edge(type = "上下级", to = "还不存在的")))
        assertEquals(emptyList<String>(), NodeSearch.isolated(listOf(a)))
    }
}
