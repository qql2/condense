package com.qql2.condense.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S261：陈述/关系行「在目标内 / 不在当前目标」样式判据。
 *
 * 样式本身（普通行、不铺圆角容器、不画勾）由 Compose 渲染保证；这里锁住唯一
 * 会出错的纯逻辑：没选目标时所有行一样；选了目标时只有不在目标里的行淡化，
 * 目标内保持 1.0。淡化值必须是 M3 的弱化内容口径 0.38，不能淡到看不见。
 */
class GoalRowStyleTest {

    @Test
    fun `没选目标时所有行都不淡化`() {
        assertEquals(1f, goalRowAlpha(hasGoal = false, inGoal = true), 0f)
        assertEquals(1f, goalRowAlpha(hasGoal = false, inGoal = false), 0f)
    }

    @Test
    fun `选了目标且在目标内保持正常不透明`() {
        assertEquals(1f, goalRowAlpha(hasGoal = true, inGoal = true), 0f)
    }

    @Test
    fun `选了目标但不在目标内淡化到 M3 弱化口径`() {
        assertEquals(0.38f, goalRowAlpha(hasGoal = true, inGoal = false), 0f)
        assertEquals(0.38f, GOAL_OUT_ROW_ALPHA, 0f)
    }

    @Test
    fun `淡化值可见但明显弱于正常行`() {
        val faded = goalRowAlpha(hasGoal = true, inGoal = false)
        assertTrue("必须真的弱下去", faded < goalRowAlpha(hasGoal = true, inGoal = true))
        assertTrue("不能淡到看不见", faded >= 0.30f)
    }
}
