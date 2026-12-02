package com.qql2.condense.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [PartialJson] 的判据：从被截断的 JSON 里捞出完整的部分（S161）。
 *
 * 这些用例的形状全部来自真机现场：模型的回复是 `{"nodes":[…],"edges":[…]}`，
 * 流断的时候停在某个节点对象中间。
 */
class PartialJsonTest {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun node(title: String) =
        """{"title":"$title","statements":[{"content":"陈述 $title","question":"问题 $title",""" +
            """"kind":"ai_inferred","citations":[]}]}"""

    private fun full(nodes: List<String>, edges: List<String> = emptyList()) =
        """{"nodes":[${nodes.joinToString(",")}],"edges":[${edges.joinToString(",")}]}"""

    /** 把一段文本变成一个 JSON 字符串字面量（模型把整个 JSON 又包了一层引号时就是这个形状）。 */
    private fun jsonStringOf(inner: String): String {
        val sb = StringBuilder()
        for (c in inner) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> sb.append(c)
            }
        }
        return "\"$sb\""
    }

    @Test
    fun `完整 JSON：全部捞出来，且标记为完整`() {
        val raw = full(listOf(node("甲"), node("乙")))
        val s = PartialJson.salvage(raw)
        assertTrue(s.complete)
        assertEquals(2, s.nodeCount)
        assertEquals("甲", PartialJson.titleOf(s.nodes[0]))
    }

    @Test
    fun `截断在第三个节点中间：前两个保住，第三个不算`() {
        val raw = """{"nodes":[${node("甲")},${node("乙")},{"title":"丙","statements":[{"content":"写到一半"""
        val s = PartialJson.salvage(raw)
        assertFalse(s.complete)
        assertEquals(2, s.nodeCount)
        assertEquals("甲", PartialJson.titleOf(s.nodes[0]))
        assertEquals("乙", PartialJson.titleOf(s.nodes[1]))
    }

    @Test
    fun `截断在字符串中间：后面的整段都不算`() {
        // 引号没闭合就断了——扫描器不能把后面的内容当字符串的一部分吞掉
        val raw = """{"nodes":[${node("甲")},{"title":"乙","statements":[{"content":"带 \\" 引号"""
        val s = PartialJson.salvage(raw)
        assertEquals(1, s.nodeCount)
    }

    @Test
    fun `节点里有嵌套对象和数组：不会被截断错`() {
        // raw string 里的 \" 就是 JSON 里的转义引号——字符串里带引号和括号是常事，
        // 扫描器必须认出来，不然会把后面的 } 当成对象结束
        val nested = """{"title":"嵌套","statements":[],"extra":{"a":[1,2,{"b":"}"}],"c":"引号\"和括号]"}}"""
        val raw = """{"nodes":[$nested,"""
        val s = PartialJson.salvage(raw)
        assertEquals(1, s.nodeCount)
        assertEquals("嵌套", PartialJson.titleOf(s.nodes[0]))
    }

    @Test
    fun `空输入不炸`() {
        val s = PartialJson.salvage("")
        assertTrue(s.isEmpty)
        assertEquals(0, s.nodeCount)
    }

    @Test
    fun `正文里出现过 nodes 这个词不会骗到扫描器`() {
        // 材料正文里可能写着「nodes 字段」，那是假货
        val raw = """说明文字 nodes 字段在这里 {"nodes":[${node("甲")}"""
        val s = PartialJson.salvage(raw)
        assertEquals(1, s.nodeCount)
    }

    @Test
    fun `同 title 的节点只留第一个`() {
        val a = node("重复")
        val b = """{"title":"重复","statements":[{"content":"另一份说法","question":"?","kind":"ai_inferred","citations":[]}]}"""
        val deduped = PartialJson.dedupeNodes(listOf(a, b))
        assertEquals(1, deduped.size)
        assertTrue(deduped[0].contains("陈述 重复"))
    }

    @Test
    fun `同 from-to-type 的边只留一个`() {
        val e1 = """{"from":"甲","to":"乙","type":"Use","note":"一"}"""
        val e2 = """{"from":"甲","to":"乙","type":"Use","note":"二"}"""
        assertEquals(1, PartialJson.dedupeEdges(listOf(e1, e2)).size)
    }

    @Test
    fun `assemble 出来的是能解析的合法 JSON`() {
        val out = PartialJson.assemble(listOf(node("甲"), node("乙")), listOf())
        val o = json.parseToJsonElement(out).jsonObject
        assertEquals(2, o["nodes"]!!.jsonArray.size)
        assertEquals(0, o["edges"]!!.jsonArray.size)
    }

    @Test
    fun `assemble 会去重`() {
        val out = PartialJson.assemble(listOf(node("甲"), node("甲")), listOf())
        val o = json.parseToJsonElement(out).jsonObject
        assertEquals(1, o["nodes"]!!.jsonArray.size)
    }

    @Test
    fun `整段被当成字符串包回来：拆开照样捞得到`() {
        // 真机实测踩到：模型那次回的是一整段带引号的 JSON 字符串。
        // 外面这层引号让扫描器找不到 "nodes"，一个节点都捞不出来。
        val inner = full(listOf(node("甲"), node("乙")))
        val raw = jsonStringOf(inner)
        val s = PartialJson.salvage(raw)
        assertEquals(2, s.nodeCount)
        assertEquals("甲", PartialJson.titleOf(s.nodes[0]))
    }

    @Test
    fun `包了一层外壳：里面的也要能捞到`() {
        val inner = full(listOf(node("甲")))
        val raw = """{"result":${jsonStringOf(inner)}}"""
        val s = PartialJson.salvage(raw)
        assertEquals(1, s.nodeCount)
    }

    @Test
    fun `一个节点写坏了：跳过它，后面的照样要`() {
        // 模型把某个节点的字段写错了（比如多了个逗号）——不能因为它一个就把整篇扔掉。
        val broken = """{"title":"坏","statements":[],"x":,}"""
        val raw = """{"nodes":[${node("甲")},$broken,${node("丙")}],"edges":[]}"""
        val s = PartialJson.salvage(raw)
        assertEquals(2, s.nodeCount)
        assertEquals("甲", PartialJson.titleOf(s.nodes[0]))
        assertEquals("丙", PartialJson.titleOf(s.nodes[1]))
    }
}
