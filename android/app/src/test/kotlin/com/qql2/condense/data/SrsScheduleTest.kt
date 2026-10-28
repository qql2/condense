package com.qql2.condense.data

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 调度核心（D9 表）。期望值不是猜的：间隔和 due 的口径必须与 PC 端 Rust 逐字一致
 * （同一张卡两边评分要排出同一天），所以每档都按 Rust `schedule_srs` 的行为算出来。
 */
class SrsScheduleTest {

    private val today = "2026-10-28"

    /* ── 首评（interval < 1）── */

    @Test
    fun `首评_忘了_ease降_interval归零_明天再来`() {
        val s = scheduleSrs(Srs(), Rating.FORGOT, today)
        assertEquals(2.3, s.ease, 1e-9)
        assertEquals(0.0, s.interval, 1e-9)
        assertEquals("2026-10-29", s.due)
        assertEquals(1.0, s.reps, 1e-9)
    }

    @Test
    fun `首评_有点难_interval为1`() {
        val s = scheduleSrs(Srs(), Rating.HARD, today)
        assertEquals(2.35, s.ease, 1e-9)
        assertEquals(1.0, s.interval, 1e-9)
        assertEquals("2026-10-29", s.due)
    }

    @Test
    fun `首评_记得_interval为1`() {
        val s = scheduleSrs(Srs(), Rating.GOOD, today)
        assertEquals(2.5, s.ease, 1e-9)
        assertEquals(1.0, s.interval, 1e-9)
        assertEquals("2026-10-29", s.due)
    }

    @Test
    fun `首评_太简单_interval为4_ease升`() {
        val s = scheduleSrs(Srs(), Rating.EASY, today)
        assertEquals(2.65, s.ease, 1e-9)
        assertEquals(4.0, s.interval, 1e-9)
        assertEquals("2026-11-01", s.due)
    }

    /* ── 非首评（interval=10, ease=2.5）── */

    @Test
    fun `再评_记得_interval乘ease`() {
        val s = scheduleSrs(Srs(interval = 10.0), Rating.GOOD, today)
        assertEquals(25.0, s.interval, 1e-9)
        assertEquals("2026-11-22", s.due)
    }

    @Test
    fun `再评_有点难_interval乘1点2`() {
        val s = scheduleSrs(Srs(interval = 10.0), Rating.HARD, today)
        assertEquals(12.0, s.interval, 1e-9)
        assertEquals("2026-11-09", s.due)
    }

    @Test
    fun `再评_太简单_interval乘ease乘1点3`() {
        val s = scheduleSrs(Srs(interval = 10.0), Rating.EASY, today)
        // 10 * 2.5 * 1.3 = 32.5 → round = 33（与 Rust 的 f64::round 一致）
        assertEquals(33.0, s.interval, 1e-9)
        assertEquals("2026-11-30", s.due)
    }

    @Test
    fun `再评_忘了_间隔重置但明天就来`() {
        val s = scheduleSrs(Srs(interval = 10.0), Rating.FORGOT, today)
        assertEquals(0.0, s.interval, 1e-9)
        assertEquals("2026-10-29", s.due)
    }

    /* ── 边界 ── */

    @Test
    fun `ease下限1点3_上限3点0`() {
        val low = scheduleSrs(Srs(ease = 1.35), Rating.FORGOT, today)
        assertEquals(1.3, low.ease, 1e-9)
        val high = scheduleSrs(Srs(ease = 2.95), Rating.EASY, today)
        assertEquals(3.0, high.ease, 1e-9)
    }

    @Test
    fun `评分清掉埋卡_reps累加`() {
        val s = scheduleSrs(Srs(snooze = "2026-10-28T21:00", reps = 3.0), Rating.GOOD, today)
        assertEquals(null, s.snooze)
        assertEquals(4.0, s.reps, 1e-9)
    }

    /* ── 日期 ── */

    @Test
    fun `datePlusDays_跨月跨年闰年`() {
        assertEquals("2026-02-01", datePlusDays("2026-01-31", 1))
        assertEquals("2027-01-01", datePlusDays("2026-12-31", 1))
        assertEquals("2024-02-29", datePlusDays("2024-02-28", 1)) // 闰年
        assertEquals("2025-03-01", datePlusDays("2025-02-28", 1)) // 平年
    }

    @Test
    fun `datePlusDays_解析失败原样返回_不写坏文件`() {
        assertEquals("bad", datePlusDays("bad", 1))
        assertEquals("", datePlusDays("", 3))
    }
}
