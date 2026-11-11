package com.qql2.condense.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 引用给 AI（S128）。
 *
 * 锁两件会**静默出错**的事：
 * 1. **注入文本里的 id 必须原样在**——少了它，AI 只能猜，而猜错的代价是改错陈述；
 * 2. **去重按身份而不是按文本**——同一条陈述被改过之后文本变了，它还是同一条，
 *    篮子里出现两条「第 3 条」会让 AI 拿到两个互相矛盾的原文。
 */
class QuoteTest {

    private fun stmt(id: String, text: String, note: String = "") = Quote(
        kind = QuoteKind.STMT, node = "适用范围", id = id, label = "第 1 条", text = text,
    )

    private fun edge(id: String, to: String) = Quote(
        kind = QuoteKind.EDGE, node = "适用范围", id = id, to = to,
        type = "Child", label = "→ $to", text = "说明",
    )

    @Before
    fun reset() {
        QuoteBasket.clear()
    }

    @Test
    fun `没有引用时不加任何前缀`() {
        val task = "把这三条合成一条"
        assertEquals(task, QuoteText.withQuotes(emptyList(), task))
    }

    @Test
    fun `陈述引用带脚注 id 和原文`() {
        val b = QuoteText.block(listOf(stmt("f12", "低风险、可验证的重复性")))
        assertTrue("必须带 footnoteId，否则 AI 只能猜", b.contains("footnoteId=f12"))
        assertTrue(b.contains("低风险、可验证的重复性"))
        assertTrue(b.contains("适用范围"))
    }

    @Test
    fun `关系引用要带两端和类型`() {
        val b = QuoteText.block(listOf(edge("e-7", "个人助理")))
        assertTrue(b.contains("noteId=e-7"))
        assertTrue(b.contains("type=Child"))
        assertTrue("关系的两端缺一不可，否则改哪条边说不清", b.contains("个人助理"))
    }

    @Test
    fun `引用块必须声明这是本轮的操作对象`() {
        // 真机踩到过：只说"id 可用"不够，模型仍会把「改成…」当成泛泛的结构整理请求，
        // 跑去搜索诊断 15 次，最后回一句「这次不改」。这句声明是功能可用性的分界
        val b = QuoteText.block(listOf(stmt("f12", "原文")))
        assertTrue("必须说明这些就是本轮要操作的对象", b.contains("本轮要操作的对象"))
        assertTrue("必须断开引用清单与用户要求的边界", b.contains("以下是用户的要求"))
    }

    @Test
    fun `用户那句话在引用块之后`() {
        val out = QuoteText.withQuotes(listOf(stmt("f1", "原文")), "把它改成祈使句")
        assertTrue(out.contains(QuoteText.HEADER))
        assertTrue(
            "指令必须在引用之后：反过来模型容易把「它」指到上文别的东西",
            out.indexOf("把它改成祈使句") > out.indexOf("footnoteId=f1"),
        )
    }

    @Test
    fun `同一条改过文本之后仍然只占一格`() {
        QuoteBasket.toggle(stmt("f12", "旧文本"))
        val added = QuoteBasket.toggle(stmt("f12", "新文本"))
        assertFalse("第二次点是取消，不是加第二条", added)
        assertEquals(0, QuoteBasket.count)
    }

    @Test
    fun `不同脚注是不同引用`() {
        QuoteBasket.toggle(stmt("f12", "A"))
        QuoteBasket.toggle(stmt("f13", "B"))
        assertEquals(2, QuoteBasket.count)
    }

    @Test
    fun `toggle 返回的是当前状态`() {
        val q = stmt("f12", "A")
        assertTrue(QuoteBasket.toggle(q))
        assertTrue(QuoteBasket.has(q))
        assertTrue(QuoteBasket.has(q.key))
        assertFalse(QuoteBasket.toggle(q))
        assertFalse(QuoteBasket.has(q))
    }

    @Test
    fun `键不含文本`() {
        val a = stmt("f12", "旧")
        val b = stmt("f12", "新")
        assertEquals("改文本不该改变身份", a.key, b.key)
        assertTrue("键必须区分节点", a.key != stmt("f12", "旧").copy(node = "另一个节点").key)
    }

    @Test
    fun `put 覆盖而不是并存`() {
        QuoteBasket.put(stmt("f12", "旧"))
        QuoteBasket.put(stmt("f12", "新"))
        assertEquals(1, QuoteBasket.count)
        assertEquals("新", QuoteBasket.items.first().text)
    }

    @Test
    fun `节点引用不带 id 也不带原文行`() {
        val n = Quote(kind = QuoteKind.NODE, node = "个人助理", label = "个人助理", text = "状态 正式 · 5 条陈述")
        val b = QuoteText.block(listOf(n))
        assertTrue(b.contains("节点《个人助理》"))
        assertFalse("节点引用不该造出一个空 footnoteId=", b.contains("footnoteId="))
    }
}
