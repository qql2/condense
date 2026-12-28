package com.qql2.condense.ui

import com.qql2.condense.review.PendingItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S274：复习页把一条陈述/关系移出目标后，当前这张卡的待过列表该怎么变。
 *
 * 卡内条目在进卡时冻结、之后不重扫（重扫会让整张卡当场消失）。移出若只记账、
 * 不从卡里摘掉它，它就既不在 handled 里、又排在待过列表上——用户看到的是
 * 「我刚把它移出，它反而要我重新过一遍」，必须再评一次才能前进。
 */
class GoalCardRemovalTest {

    private val stmt = PendingItem(id = "s1", due = null, isStatement = true)
    private val edge = PendingItem(id = "e1", due = "2026-12-20", isStatement = false)
    private val stmt2 = PendingItem(id = "s2", due = "2026-12-21", isStatement = true)

    @Test
    fun `移出的那条不再留在卡里`() {
        val left = removeFromCardTodo(listOf(stmt, edge, stmt2), "e1")
        assertEquals(listOf("s1", "s2"), left.map { it.id })
    }

    @Test
    fun `其它条目原样保留且顺序不变`() {
        val left = removeFromCardTodo(listOf(stmt, edge, stmt2), "s1")
        assertEquals(listOf(edge, stmt2), left)
    }

    @Test
    fun `卡里只剩这一条时摘完就是空 —— 界面据此翻页`() {
        val left = removeFromCardTodo(listOf(edge), "e1")
        assertTrue("移出最后一条后卡应空，否则会留一张没有按钮的空卡", left.isEmpty())
    }

    @Test
    fun `id 不在卡里时一条都不能误删`() {
        val before = listOf(stmt, edge, stmt2)
        assertEquals("拿一个不在卡里的 id 来删，卡必须原样返回", before, removeFromCardTodo(before, "不存在"))
    }

    @Test
    fun `删陈述不连带删关系`() {
        val left = removeFromCardTodo(listOf(stmt, edge), "s1")
        assertEquals(listOf(edge), left)
    }

    @Test
    fun `空卡再摘一次还是空`() {
        assertTrue(removeFromCardTodo(emptyList(), "e1").isEmpty())
    }
}