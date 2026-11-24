package com.qql2.condense.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 脑图手势的方向锁（S154）。
 *
 * 锁的是**一次手势只能有一种意图**：右滑起步那几帧 dx 天然很小，如果每帧都重算
 * "上滑是否超过 slop"，手指带一点上移就会把整程判成拉抽屉，外层分页从此收不到事件。
 * 真机表现：「右滑到一半停住，抽屉还弹出来」。
 *
 * 这些用例锁的就是那个判据的形状——改判据时会红，不用靠人再滑一遍。
 */
class BrainGestureTest {

    private val slop = 8f

    @Test
    fun `纯右滑_锁定横向`() {
        assertEquals(DragAxis.HORIZONTAL, lockDragAxis(30f, 0f, slop))
    }

    @Test
    fun `右滑带一点上移_仍然锁横向_这是真机那个 bug`() {
        // 用户描述的正是这一下：右滑过程中手指往上带了一点
        assertEquals(DragAxis.HORIZONTAL, lockDragAxis(26f, -9f, slop))
    }

    @Test
    fun `纯上滑_锁定拉抽屉`() {
        assertEquals(DragAxis.PULL, lockDragAxis(0f, -30f, slop))
    }

    @Test
    fun `斜上但纵向更多_归抽屉`() {
        assertEquals(DragAxis.PULL, lockDragAxis(18f, -40f, slop))
    }

    @Test
    fun `斜上但横向更多_仍归翻页`() {
        assertEquals(DragAxis.HORIZONTAL, lockDragAxis(40f, -30f, slop))
    }

    @Test
    fun `下滑不拉抽屉_也不归翻页`() {
        assertEquals(DragAxis.OTHER, lockDragAxis(0f, 30f, slop))
    }

    @Test
    fun `没超过阈值时方向未定_继续看下一帧`() {
        assertNull(lockDragAxis(5f, -5f, slop))
        assertNull(lockDragAxis(0f, 0f, slop))
    }

    @Test
    fun `刚过阈值就定性_不等拖远`() {
        // 9dp 刚过 8dp 的 slop：越早定性，越不会在中途被另一条手势抢走
        assertEquals(DragAxis.HORIZONTAL, lockDragAxis(9f, 0f, slop))
    }
}
