package com.qql2.condense.brain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「下一个候选」的优先级（S115）。
 *
 * 这三层的顺序不是随便排的：它按「这一跳会把你带离现在多少」递增——
 * 视野内几乎不改变上下文，同一团只是换个角，别的团等于换了本书。
 */
class NextCandidateTest {

    private fun pick(
        center: String = "C",
        inGoal: Set<String>,
        all: Set<String> = inGoal,
        visible: Set<String> = emptySet(),
        component: Map<String, Int> = emptyMap(),
        dist: Map<String, Int> = emptyMap(),
        size: Map<Int, Int> = emptyMap(),
    ) = pickNextCandidate(center, inGoal, all, visible, component, dist, size)

    @Test
    fun `优先挑视野里的_且离得最近的`() {
        val r = pick(
            inGoal = setOf("A", "B", "D"),
            visible = setOf("A", "B", "D"),
            component = mapOf("C" to 0, "A" to 0, "B" to 0, "D" to 0),
            dist = mapOf("A" to 3, "B" to 1, "D" to 2),
        )
        assertEquals("B", r?.title)
        assertEquals(Tier.VIEW, r?.tier)
        assertFalse("视野内不用确认", r!!.needsConfirm)
    }

    @Test
    fun `视野里全是认可节点_就去同一个连通团里找`() {
        val r = pick(
            center = "C",
            inGoal = setOf("X", "Y"),
            visible = setOf("A", "B"),          // 画出来的都不是候选
            component = mapOf("C" to 0, "A" to 0, "B" to 0, "X" to 0, "Y" to 0),
            dist = mapOf("X" to 2, "Y" to 4),
        )
        assertEquals("X", r?.title)
        assertEquals(Tier.COMPONENT, r?.tier)
        assertFalse("同一张网里换中心，不该弹确认", r!!.needsConfirm)
    }

    @Test
    fun `同一团也没有_就去别的团_这一跳要确认`() {
        val r = pick(
            inGoal = setOf("Z"),
            visible = setOf("A"),
            component = mapOf("C" to 0, "A" to 0, "Z" to 1),
            dist = mapOf("Z" to 9),
            size = mapOf(0 to 4, 1 to 7),
        )
        assertEquals("Z", r?.title)
        assertEquals(Tier.ELSEWHERE, r?.tier)
        assertTrue("换连通团必须二次确认", r!!.needsConfirm)
    }

    @Test
    fun `别的团有多个时先去最大的那一团`() {
        val r = pick(
            inGoal = setOf("S", "B1", "B2"),
            component = mapOf("C" to 0, "S" to 1, "B1" to 2, "B2" to 2),
            dist = mapOf("S" to 1, "B1" to 5, "B2" to 9),
            size = mapOf(0 to 2, 1 to 3, 2 to 12),
        )
        // 团 2 更大 → 先 B1（同团内按跳数）
        assertEquals("B1", r?.title)
        assertEquals(Tier.ELSEWHERE, r?.tier)
    }

    @Test
    fun `中心自己不被选中`() {
        val r = pick(
            center = "C",
            inGoal = setOf("C"),
            visible = setOf("C"),
            component = mapOf("C" to 0),
        )
        assertNull("只剩自己就没有下一个", r)
    }

    @Test
    fun `目标内没有候选时退回全库_并标记出了目标`() {
        val r = pick(
            inGoal = emptySet(),
            all = setOf("K"),
            component = mapOf("C" to 0, "K" to 1),
            size = mapOf(0 to 2, 1 to 5),
        )
        assertEquals("K", r?.title)
        assertTrue("这一跳跑到了目标之外", r!!.outsideGoal)
        assertTrue("出目标同样要确认", r.needsConfirm)
    }

    @Test
    fun `一个候选都没有时返回 null_界面据此隐藏按钮`() {
        assertNull(pick(inGoal = emptySet(), all = emptySet()))
    }

    @Test
    fun `同层之间用标题定序_同一份数据两次结果一致`() {
        // 距离都一样时不能靠 map 迭代顺序（那是随机化的），否则第二次点会跳到别处
        val pool = setOf("c", "a", "b")
        val comp = mapOf("C" to 0) + pool.associateWith { 0 }
        val d = pool.associateWith { 2 }
        val a = pick(inGoal = pool, visible = pool, component = comp, dist = d)
        val b = pick(inGoal = pool, visible = pool, component = comp, dist = d)
        assertEquals(a?.title, b?.title)
        assertEquals("a", a?.title)
    }
}
