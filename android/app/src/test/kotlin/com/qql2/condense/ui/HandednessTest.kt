package com.qql2.condense.ui

import androidx.compose.ui.Alignment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * 手别与镜像（S119）。
 *
 * 锁的是三件会**静默出错**的事：
 * 1. 偏好里的坏值不能让界面落到一个既不是左也不是右的状态（必须兜回右手）；
 * 2. 换手**不许**改变底部导航的顺序——位置本身就是语义，见 `navOrderFor`；
 * 3. 贴角对齐必须真的是右下的镜像，否则左手模式下主按钮还在右手边。
 */
class HandednessTest {

    @Test
    fun `没存过偏好时回落到右手`() {
        assertSame(Handedness.RIGHT, Handedness.of(null))
    }

    @Test
    fun `读得懂自己写出去的值`() {
        for (h in Handedness.entries) {
            assertSame("wire=${h.wire} 读回来必须是同一档", h, Handedness.of(h.wire))
        }
    }

    @Test
    fun `读到不认识的值也回落到右手_不能落到空档`() {
        // 以后若有人手改配置文件、或版本回退留下新值，界面必须还能用
        assertSame(Handedness.RIGHT, Handedness.of("both"))
        assertSame(Handedness.RIGHT, Handedness.of(""))
    }

    @Test
    fun `两档之间来回切`() {
        assertSame(Handedness.LEFT, Handedness.RIGHT.next())
        assertSame(Handedness.RIGHT, Handedness.LEFT.next())
    }

    /**
     * S126b：这条以前断的是「左手整排反序」，那是个真实发生过的回归——
     * 用户原话「切换左右手的时候，把导航栏的顺序也意外改变了，我希望是不要改变的」。
     * 现在锁相反的事实：**两只手必须一模一样**。
     */
    @Test
    fun `换手不改变导航顺序`() {
        val tabs = listOf("脑图", "复习", "质检", "知识库", "Agent", "手感")
        assertEquals(tabs, tabs.navOrderFor(Handedness.RIGHT))
        assertEquals("左手也是同一排——位置本身就是语义", tabs, tabs.navOrderFor(Handedness.LEFT))
    }

    @Test
    fun `空列表取顺序不崩`() {
        assertEquals(emptyList<String>(), emptyList<String>().navOrderFor(Handedness.LEFT))
    }

    @Test
    fun `贴角对齐_左手是右手的水平镜像`() {
        assertEquals(Alignment.BottomEnd, Handedness.RIGHT.edge)
        assertEquals(Alignment.BottomStart, Handedness.LEFT.edge)
    }
}
