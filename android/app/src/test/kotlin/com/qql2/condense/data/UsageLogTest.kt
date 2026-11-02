package com.qql2.condense.data

import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 用量账本（S34）的算术。
 *
 * 这几条必须钉死，因为它们是**钱**：
 * 换算错一个数量级，页面上就会显示「¥6.00」而实际是「¥0.006」——
 * 用户要么被吓到、要么以为不要钱，两种都不行。
 */
class UsageLogTest {

    private fun e(ts: Long, tag: String, i: Int, o: Int, ok: Boolean = true) =
        UsageEntry(ts = ts, tag = tag, model = "m", inTok = i, outTok = o, ok = ok)

    @Test
    fun `token 求和就是逐条相加`() {
        val list = listOf(e(1, "提取", 100, 20), e(2, "起名", 5, 1))
        assertEquals(105L to 21L, UsageLog.tokens(list))
    }

    @Test
    fun `空账本求和是零不是崩`() {
        assertEquals(0L to 0L, UsageLog.tokens(emptyList()))
        assertEquals(0.0, UsageLog.cost(emptyList(), 2.0, 8.0), 1e-9)
    }

    @Test
    fun `单价按百万 token 折算`() {
        // 100 万输入 @2 元 + 100 万输出 @8 元 = 10 元
        val list = listOf(e(1, "提取", 1_000_000, 1_000_000))
        assertEquals(10.0, UsageLog.cost(list, 2.0, 8.0), 1e-9)
    }

    @Test
    fun `一千 token 的零头不会被算成整块钱`() {
        // 1000 输入 + 500 输出，2/8 元每百万 → 0.002 + 0.004 = 0.006
        val list = listOf(e(1, "对话", 1_000, 500))
        assertEquals(0.006, UsageLog.cost(list, 2.0, 8.0), 1e-9)
    }

    @Test
    fun `按时间切分：边界那一刻算在内`() {
        val list = listOf(e(100, "a", 1, 0), e(200, "b", 1, 0), e(300, "c", 1, 0))
        assertEquals(2, UsageLog.since(list, 200).size)
    }

    @Test
    fun `按用途汇总：次数多的排前面`() {
        val list = listOf(
            e(1, "提取", 100, 10),
            e(2, "对话", 10, 2),
            e(3, "对话", 20, 3),
        )
        val by = UsageLog.byTag(list)
        assertEquals("对话", by[0].first)
        assertEquals(2, by[0].second)
        assertEquals(30L to 5L, by[0].third)
        assertEquals("提取", by[1].first)
    }

    @Test
    fun `失败也留在账本里——它可能已经计费`() {
        val list = listOf(e(1, "提取", 0, 0, ok = false))
        assertEquals(1, list.size)
        assertEquals(0L to 0L, UsageLog.tokens(list))
    }

    @Test
    fun `今日起点落在本地时区的 0 点`() {
        val tz = TimeZone.getTimeZone("Asia/Shanghai")
        val now = 1_793_519_100_000L
        val start = UsageLog.dayStart(now, tz)
        val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA)
            .apply { timeZone = tz }.format(java.util.Date(now))
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA)
            .apply { timeZone = tz }
        assertTrue("起点必须不晚于现在", start <= now)
        assertTrue("不能越过 24 小时", now - start < 86_400_000L)
        assertEquals("$day 00:00", fmt.format(java.util.Date(start)))
    }

    @Test
    fun `本月起点落在 1 号 0 点`() {
        val tz = TimeZone.getTimeZone("Asia/Shanghai")
        val now = 1_793_519_100_000L
        val start = UsageLog.monthStart(now, tz)
        val month = java.text.SimpleDateFormat("yyyy-MM", java.util.Locale.CHINA)
            .apply { timeZone = tz }.format(java.util.Date(now))
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA)
            .apply { timeZone = tz }
        assertEquals("$month-01 00:00", fmt.format(java.util.Date(start)))
    }
}
