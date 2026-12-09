package com.qql2.condense.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 目标面板的跨页面请求（S200）。
 *
 * 这一层只有一个职责：**把「要开面板、开到哪一档」从对话流传到 Activity 根部**。
 * 它的两个失效方式都是静默的：
 * 1. 第二次点「补齐目标」时 key 没变 → 面板不重跑，用户看到的是上一轮的结果；
 * 2. 关掉时没清请求 → 下次重组面板又自己弹出来。
 */
class GoalPanelTest {

    @Test
    fun `每次打开都换新序号_同一份参数也能重跑`() {
        GoalPanel.close()
        GoalPanel.open(maintain = true, autoStart = true)
        val a = GoalPanel.request!!
        GoalPanel.open(maintain = true, autoStart = true)
        val b = GoalPanel.request!!
        assertTrue("第二次打开必须换 key（实际 ${a.seq} → ${b.seq}）", a.seq != b.seq)
        assertTrue(b.seq > a.seq)
        assertEquals("不加参数时的默认档", true, b.maintain)
    }

    @Test
    fun `关闭后不留请求_不会自己弹回来`() {
        GoalPanel.open()
        GoalPanel.close()
        assertNull(GoalPanel.request)
    }

    @Test
    fun `起草档与自动开跑都能带过去`() {
        GoalPanel.open(maintain = false, prefill = "考试大纲：…", autoStart = false)
        val r = GoalPanel.request!!
        assertFalse(r.maintain)
        assertEquals("考试大纲：…", r.prefill)
        assertFalse("只有用户点补齐才自动开跑", r.autoStart)
        GoalPanel.close()
    }
}
