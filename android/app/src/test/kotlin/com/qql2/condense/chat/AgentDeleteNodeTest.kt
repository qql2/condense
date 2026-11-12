package com.qql2.condense.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S139：真机场景「引用一个节点 → 说『删除这个节点。』→ 模型跑两轮工具 → 回『你没说是哪个』」的回归锁。
 *
 * 现场证据：用户气泡上方有「节点 · …」芯片（引用已发出、已落盘），
 * AI 却回答「没有节点名或引用块我不敢猜…说标题，或者直接把那条陈述引用给我」，
 * 步骤条显示「工具 2 次」，零提案卡。
 *
 * 两个缺口各自静默出错，合起来才造成这个现象：
 * 1. 引用块只作为首轮 user 参数出现，工具循环第二轮起从 messages 里消失；
 * 2. NODE 引用没有工具指引，提示词只讲「陈述 → stmt.absorb + footnoteId」。
 *
 * 这个文件把「现场整条链路」拼起来测，而不是只测某个函数：单测分别都过、
 * 拼起来丢东西，正是这次踩到的坑。
 */
class AgentDeleteNodeTest {

    private val title = "「能力是带宽、技能是程序」的类比"

    private fun nodeQuote() = Quote(
        kind = QuoteKind.NODE,
        node = title,
        label = title,
        text = "状态 正式 · 3 条陈述 · 1 条关系",
    )

    private val task = "删除这个节点。"

    @Test
    fun `注入块把节点名和 node_delete 一起给到模型`() {
        val injected = QuoteText.withQuotes(listOf(nodeQuote()), task)
        assertTrue(injected.contains("节点《$title》"))
        assertTrue("必须点名工具，否则模型只会回头要节点名", injected.contains("node.delete"))
        assertTrue("必须说清 title 取自《》", injected.contains("title"))
        assertTrue("用户那句指令要在引用之后", injected.indexOf(task) > injected.indexOf(QuoteText.HEADER))
        assertFalse("节点引用不该伪造 footnoteId", injected.contains("footnoteId="))
    }

    @Test
    fun `系统提示词里有一节专门讲指着节点说删`() {
        val sys = AgentPrompt.system("", "通用知识")
        assertTrue(sys.contains("用户指着一个节点说「删」时"))
        assertTrue(sys.contains("node.delete"))
        assertTrue("要明说不必再索要节点名，否则模型仍会推回给用户", sys.contains("不要再向用户要节点名"))
    }

    @Test
    fun `跑完两轮工具之后_最终轮的 messages 里引用块与原话都还在`() {
        val history = mutableListOf<ChatMsg>()
        val firstUser = QuoteText.withQuotes(listOf(nodeQuote()), task)

        // 第一轮：模型说「我先查一下」并调了 graph.overview
        AgentLoop.pinTurn(history, firstUser, "我先看看概览", step = 1)
        val secondUser = AgentLoop.observe("graph.overview", "2 条悬空边")

        // 第二轮：模型再调一次 node.read（user 参数是上一轮的观察）
        assertTrue("第二轮 user 就是工具观察", secondUser.contains("[工具结果 "))
        AgentLoop.pinTurn(history, firstUser, "再读一遍节点", step = 2)
        val thirdUser = AgentLoop.observe("node.read", "节点内容…")

        // 最终轮：user 参数已经变成纯工具结果——这正是修复前引用块丢失的那一刻
        val messages = listOf(ChatMsg("system", AgentPrompt.system("", "通用知识"))) +
            history + ChatMsg("user", thirdUser)

        assertEquals("1 条 user + 2 条 assistant，user 不重复", 3, history.size)
        assertEquals("user", history[0].role)
        assertTrue("最终轮不能再靠 user 参数带引用块", thirdUser.contains("[工具结果 "))
        assertFalse("工具结果不该被误当成引用块", thirdUser.contains(QuoteText.HEADER))
        assertTrue(
            "引用块必须留在 history 的第一条 user 里",
            messages.any { it.role == "user" && QuoteText.HEADER in it.text },
        )
        assertTrue(messages.any { it.role == "user" && task in it.text })
        assertTrue(messages.any { it.role == "user" && "节点《$title》" in it.text })
    }
}
