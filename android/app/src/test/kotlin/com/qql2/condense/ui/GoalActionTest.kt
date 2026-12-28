package com.qql2.condense.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S271：复习页长按陈述/关系、节点长按菜单里那一行「加入 / 移出目标」的判据。
 *
 * 样式与摆放由 Compose 渲染保证；这里锁住唯一会出错的纯逻辑：
 * **在目标里只给「移出」、不在只给「加入」，点下去传的值永远是当前状态的反面。**
 * 这条一旦写反，用户看到的不是报错，而是"点了反而加进去"——真机上极难复现。
 */
class GoalActionTest {

    @Test
    fun `不在目标里时给的是加入目标`() {
        val a = goalAction(inGoal = false)
        assertEquals("加入目标", a.label)
        assertFalse("加入不是危险动作，不该用 error 色", a.danger)
        assertTrue("点「加入目标」传给写入方的必须是 true", a.next)
    }

    @Test
    fun `在目标里时给的是移出目标`() {
        val a = goalAction(inGoal = true)
        assertEquals("移出目标", a.label)
        assertTrue("拿掉东西要走危险语气", a.danger)
        assertFalse("点「移出目标」传给写入方的必须是 false", a.next)
    }

    @Test
    fun `每一态点完都翻面`() {
        // 点完之后界面拿到的状态就是 next：再用它算一次，必须落到相反的那一行。
        assertEquals("移出目标", goalAction(goalAction(inGoal = false).next).label)
        assertEquals("加入目标", goalAction(goalAction(inGoal = true).next).label)
    }

    @Test
    fun `两个状态的文案互不相同且都不是空的`() {
        val out = goalAction(inGoal = false)
        val inside = goalAction(inGoal = true)
        assertTrue("文案不能为空，否则菜单会出现一行空白", out.label.isNotBlank() && inside.label.isNotBlank())
        assertTrue("说明不能为空，否则用户不知道这一行会做什么", out.hint.isNotBlank() && inside.hint.isNotBlank())
        assertTrue("两种状态的文案必须不同，否则看不出自己在哪一边", out.label != inside.label)
    }
}