package com.qql2.condense.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 无障碍自愈的决策表（S229）。
 *
 * 这些用例钉住的是**别把系统设置写坏**：这个类会去改
 * `ENABLED_ACCESSIBILITY_SERVICES` 那串全局设置，写错的代价是用户别的无障碍
 * 应用一起被关掉（S228 现场踩过一次：混进一条无效条目，整串变 null）。
 * 所以增删两条路径、短类名识别、退避节奏都单独测。
 */
class A11yKeeperPlanTest {

    private val pkg = "com.qql2.condense"
    private val cls = "com.qql2.condense.data.A11yKeepService"
    private val me = "$pkg/$cls"
    private val other = "com.ccch1mneyyy.dsh_app/com.ccch1mneyyy.dsh_app.phone.a11y.PhoneA11yService"

    private fun plan() = A11yKeeperPlan(pkg, cls)

    /* ── 什么时候动手 ── */

    @Test
    fun `没说要保活就一律不动手`() {
        val p = plan()
        assertEquals(A11yKeeperPlan.Step.NONE, p.next(on = false, granted = true, list = null, connected = false, now = 0))
        assertEquals(A11yKeeperPlan.Step.NONE, p.next(on = false, granted = true, list = "x/y", connected = false, now = 1_000))
    }

    @Test
    fun `没权限就只看不写`() {
        val p = plan()
        assertEquals(A11yKeeperPlan.Step.NONE, p.next(on = true, granted = false, list = null, connected = false, now = 0))
        assertEquals(A11yKeeperPlan.Step.NONE, p.next(on = true, granted = false, list = null, connected = false, now = 999_999))
    }

    @Test
    fun `被摘掉了就补回去`() {
        val p = plan()
        assertEquals(A11yKeeperPlan.Step.ADD, p.next(on = true, granted = true, list = other, connected = false, now = 0))
    }

    @Test
    fun `列表为空也要补`() {
        assertEquals(
            A11yKeeperPlan.Step.ADD,
            plan().next(on = true, granted = true, list = null, connected = false, now = 0),
        )
    }

    @Test
    fun `已经绑上就什么都不做`() {
        val p = plan()
        assertEquals(
            A11yKeeperPlan.Step.NONE,
            p.next(on = true, granted = true, list = me, connected = true, now = 0),
        )
    }

    @Test
    fun `在列表里但没绑上 先等十秒再逼它重绑`() {
        val p = plan()
        // 系统正常绑定要几百毫秒，刚起的时候不能立刻拔插。
        assertEquals(
            A11yKeeperPlan.Step.NONE,
            p.next(on = true, granted = true, list = me, connected = false, now = 0),
        )
        assertEquals(
            A11yKeeperPlan.Step.NONE,
            p.next(on = true, granted = true, list = me, connected = false, now = 9_999),
        )
        assertEquals(
            A11yKeeperPlan.Step.REBIND,
            p.next(on = true, granted = true, list = me, connected = false, now = 10_000),
        )
    }

    /* ── 退避：不能变成每秒写一次系统设置 ── */

    @Test
    fun `写过一次之后短时间内不再写`() {
        val p = plan()
        assertEquals(A11yKeeperPlan.Step.ADD, p.next(on = true, granted = true, list = other, connected = false, now = 0))
        // 5 秒退避内：即使列表还是没我们，也不再写。
        assertEquals(
            A11yKeeperPlan.Step.NONE,
            p.next(on = true, granted = true, list = other, connected = false, now = 4_999),
        )
        // 过了退避窗口才允许下一次。
        assertEquals(
            A11yKeeperPlan.Step.ADD,
            p.next(on = true, granted = true, list = other, connected = false, now = 5_000),
        )
    }

    @Test
    fun `绑稳一分钟后退避清零 下次掉线立刻补`() {
        val p = plan()
        assertEquals(A11yKeeperPlan.Step.ADD, p.next(on = true, granted = true, list = other, connected = false, now = 0))
        // 被绑上，并且稳定存在了 60 秒 → 计数清零。
        assertEquals(A11yKeeperPlan.Step.NONE, p.next(on = true, granted = true, list = me, connected = true, now = 1_000))
        assertEquals(A11yKeeperPlan.Step.NONE, p.next(on = true, granted = true, list = me, connected = true, now = 61_000))
        // 之后又掉线：不该还在上一轮的退避里等着。
        assertEquals(
            A11yKeeperPlan.Step.ADD,
            p.next(on = true, granted = true, list = other, connected = false, now = 62_000),
        )
    }

    @Test
    fun `退避节奏 5 秒起步 十分钟封顶`() {
        assertEquals(5_000L, A11yKeeperPlan.backoff(1))
        assertEquals(10_000L, A11yKeeperPlan.backoff(2))
        assertEquals(20_000L, A11yKeeperPlan.backoff(3))
        assertEquals(10 * 60_000L, A11yKeeperPlan.backoff(8))
        assertEquals(10 * 60_000L, A11yKeeperPlan.backoff(99))
    }

    /* ── 改那串全局设置：只许碰自己那一条 ── */

    @Test
    fun `补进去时别人的条目原样保留`() {
        val p = plan()
        val out = p.withMe(other)
        assertEquals("$other:$me", out)
        assertTrue(p.listed(out))
        assertTrue("别人的那条不能被吃掉", out.contains(other))
    }

    @Test
    fun `已经在列表里就原样返回 不重复追加`() {
        val p = plan()
        val list = "$me:$other"
        assertEquals(list, p.withMe(list))
    }

    @Test
    fun `空列表补进去只有我们自己`() {
        assertEquals(me, plan().withMe(null))
        assertEquals(me, plan().withMe(""))
    }

    @Test
    fun `摘掉自己时别人的条目原样保留`() {
        val p = plan()
        assertEquals(other, p.withoutMe("$other:$me"))
        assertEquals(other, p.withoutMe("$me:$other"))
        assertEquals("", p.withoutMe(me))
        assertEquals("", p.withoutMe(null))
    }

    @Test
    fun `认短类名写法`() {
        val p = plan()
        val short = "$pkg/.data.A11yKeepService"
        assertTrue(p.listed(short))
        // 已经在了就别再追加一条全名——两条同名条目会让系统行为不可预期。
        assertEquals(short, p.withMe(short))
        assertEquals("", p.withoutMe(short))
    }

    @Test
    fun `不把同包别的服务当成自己`() {
        val p = plan()
        val sibling = "$pkg/com.qql2.condense.ExtractService"
        assertFalse(p.listed(sibling))
        assertEquals("$sibling:$me", p.withMe(sibling))
        assertEquals(sibling, p.withoutMe(sibling))
    }

    @Test
    fun `不把别的包当成自己`() {
        val p = plan()
        val alien = "com.qql2.condense2/com.qql2.condense.data.A11yKeepService"
        assertFalse(p.listed(alien))
        assertEquals(alien, p.withoutMe(alien))
    }
}
