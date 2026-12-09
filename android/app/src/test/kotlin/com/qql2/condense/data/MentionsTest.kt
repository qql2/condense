package com.qql2.condense.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 隐式提及的匹配口径（S202）。全是纯函数，不需要 Android 环境。 */
class MentionsTest {

    private fun node(title: String, vararg aliases: String) =
        CondenseNode(title = title, aliases = aliases.toList())

    private fun hits(index: Mentions.Index, text: String, self: String? = null) =
        index.find(text, self).map { text.substring(it.start, it.end) to it.target }

    @Test
    fun `标题在正文里出现就能跳到那个节点`() {
        val idx = Mentions.build(listOf(node("知识图谱"), node("凝结")))
        assertEquals(
            listOf("知识图谱" to "知识图谱"),
            hits(idx, "知识图谱是一种结构化的表达方式"),
        )
    }

    @Test
    fun `别名与标题同等对待`() {
        val idx = Mentions.build(listOf(node("知识图谱", "KG", "知识图")))
        assertEquals(
            listOf("知识图" to "知识图谱"),
            hits(idx, "先看这张知识图"),
        )
    }

    @Test
    fun `重叠时取最长的那个`() {
        val idx = Mentions.build(listOf(node("知识"), node("知识图谱")))
        // 「知识」单独出现归它自己，「知识图谱」整体出现归长的那一个
        assertEquals(
            listOf("知识图谱" to "知识图谱", "知识" to "知识"),
            hits(idx, "知识图谱比普通知识更强调关系"),
        )
    }

    @Test
    fun `单字标题不参与匹配`() {
        val idx = Mentions.build(listOf(node("熵"), node("凝结")))
        assertTrue("单字标题会把正文染满（实际：${hits(idx, "熵增是熵的一种变化")}）",
            hits(idx, "熵增是熵的一种变化").isEmpty())
    }

    @Test
    fun `ASCII 词边界_AI 不命中 MAIN 里的 AI`() {
        val idx = Mentions.build(listOf(node("AI")))
        assertTrue("MAIN 里的 AI 不该是链接", hits(idx, "MAIN 是入口").isEmpty())
        assertEquals(listOf("AI" to "AI"), hits(idx, "用 AI 做提取"))
    }

    @Test
    fun `不链回当前节点自己`() {
        val idx = Mentions.build(listOf(node("知识图谱"), node("凝结")))
        assertEquals(
            listOf("凝结" to "凝结"),
            hits(idx, "知识图谱是凝结的核心概念", self = "知识图谱"),
        )
    }

    @Test
    fun `同一个词指向两个节点时不匹配_宁可少一个链接`() {
        val idx = Mentions.build(listOf(node("甲", "共用"), node("乙", "共用")))
        assertTrue("歧义词不能猜一个（实际：${hits(idx, "这里提到共用")}）",
            hits(idx, "这里提到共用").isEmpty())
    }

    @Test
    fun `大小写不敏感_但命中区间按原文长度`() {
        val idx = Mentions.build(listOf(node("Condense")))
        val r = idx.find("用 condense 记笔记")
        assertEquals(1, r.size)
        assertEquals("condense", "用 condense 记笔记".substring(r[0].start, r[0].end))
    }

    @Test
    fun `空文本与空库都不炸`() {
        assertTrue(Mentions.build(emptyList()).find("随便一段话").isEmpty())
        assertTrue(Mentions.build(listOf(node("凝结"))).find("").isEmpty())
    }

    @Test
    fun `空白标题与空白别名不进索引`() {
        val idx = Mentions.build(listOf(node("  "), node("凝结", "  ")))
        assertEquals(1, idx.size)
        assertEquals(listOf("凝结" to "凝结"), hits(idx, "凝结"))
    }
}
