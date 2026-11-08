package com.qql2.condense.review

import org.junit.Assert.assertEquals
import org.junit.Test
import java.text.Collator
import java.util.Locale

/**
 * 复习队列的三种排序口径（S117）。
 *
 * 排序不是「好看」，它决定你今天先过什么：
 * 到期驱动最省记忆成本，核心驱动最省「塌一片」的风险，快清驱动最省意志力。
 * 三种都得对，且同分时结果必须稳定——否则同一个库两次打开顺序不同，用户会以为卡了。
 */
class ReviewOrderTest {

    private data class Row(val name: String, val rank: QueueRank)

    private val coll = Collator.getInstance(Locale.CHINA)

    private fun row(
        name: String,
        isNew: Boolean = false,
        due: String? = "2026-11-01",
        degree: Int = 0,
        pending: Int = 1,
    ) = Row(name, QueueRank(isNew, due, degree, pending, coll.getCollationKey(name)))

    private fun order(rows: List<Row>, o: ReviewOrder) = orderByReviewRule(rows, o) { it.rank }.map { it.name }

    @Test
    fun `核心口径_连接数多的排前面`() {
        val rows = listOf(
            row("边缘一", degree = 1),
            row("枢纽", degree = 12),
            row("中间", degree = 5),
        )
        assertEquals(listOf("枢纽", "中间", "边缘一"), order(rows, ReviewOrder.CORE))
    }

    @Test
    fun `核心口径_连接数相同仍按到期排`() {
        val rows = listOf(
            row("B", degree = 3, due = "2026-11-05"),
            row("A", degree = 3, due = "2026-10-20"),
        )
        assertEquals(listOf("A", "B"), order(rows, ReviewOrder.CORE))
    }

    @Test
    fun `到期口径_逾期的在前_新卡最前`() {
        val rows = listOf(
            row("逾期久", due = "2026-10-01"),
            row("新卡", isNew = true, due = null),
            row("刚到期", due = "2026-11-08"),
        )
        assertEquals(listOf("新卡", "逾期久", "刚到期"), order(rows, ReviewOrder.DUE))
    }

    @Test
    fun `快清口径_要过的条目少的在前`() {
        val rows = listOf(
            row("大块头", pending = 9),
            row("零碎", pending = 1),
            row("中等", pending = 4),
        )
        assertEquals(listOf("零碎", "中等", "大块头"), order(rows, ReviewOrder.QUICK))
    }

    @Test
    fun `三种口径对同一批数据给出不同顺序`() {
        val rows = listOf(
            row("核心但零碎", degree = 9, pending = 1, due = "2026-11-07"),
            row("边缘且逾期", degree = 1, pending = 6, due = "2026-10-01"),
        )
        assertEquals(listOf("核心但零碎", "边缘且逾期"), order(rows, ReviewOrder.CORE))
        assertEquals(listOf("边缘且逾期", "核心但零碎"), order(rows, ReviewOrder.DUE))
        assertEquals(listOf("核心但零碎", "边缘且逾期"), order(rows, ReviewOrder.QUICK))
    }

    @Test
    fun `同分时按标题拼音_结果稳定可复现`() {
        val rows = listOf(row("丙"), row("甲"), row("乙"))
        val once = order(rows, ReviewOrder.CORE)
        val twice = order(rows.shuffled(), ReviewOrder.CORE)
        assertEquals("同一批数据两次结果必须一样", once, twice)
        // 中文按拼音：甲(jia) < 乙(yi) < 丙(bing)? 不——拼音序是 bing < jia < yi
        assertEquals(listOf("丙", "甲", "乙"), once)
    }

    @Test
    fun `不认识的存值兜回到期口径`() {
        // 老版本/手改过的 prefs 里可能是任何字符串；不能因此崩或者排成随机顺序
        assertEquals(ReviewOrder.CORE, ReviewOrder.of("core"))
        assertEquals(ReviewOrder.DUE, ReviewOrder.of("未来某档"))
        assertEquals(ReviewOrder.DUE, ReviewOrder.of(null))
    }
}
