package com.qql2.condense.brain

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 「看多远」这条轴（S95）。
 *
 * 这一组断言守的是**手感边界**，不是数据结构：
 * - 手势到顶必须停住（弹回最近会让人以为"捏错了"）
 * - 胶囊到顶要能回到最近（否则点到最后一下毫无反应）
 * - 小屏退档不能把人的选择改掉（换大屏要能自己回来）
 */
class ViewLevelTest {

    @Test
    fun `往远走到顶停住`() {
        assertEquals(ViewLevel.MAP, ViewLevel.MAP.next())
    }

    @Test
    fun `往近走到底停住`() {
        assertEquals(ViewLevel.STANDARD, ViewLevel.STANDARD.prev())
    }

    @Test
    fun `胶囊到顶回到最近`() {
        assertEquals(ViewLevel.STANDARD, ViewLevel.MAP.cycle())
    }

    @Test
    fun `档位顺序是逐层展开再缩字`() {
        // 1 层 → 2 层 → 2 层更小 → 3 层更小：每走一步只该变一件事
        val seq = ViewLevel.entries
        assertEquals(listOf(1, 2, 2, 3), seq.map { it.depth })
        assertEquals(
            listOf(BrainZoom.STANDARD, BrainZoom.STANDARD, BrainZoom.DENSE, BrainZoom.MAP),
            seq.map { it.zoom },
        )
    }

    @Test
    fun `屏幕只放得下两层时_全图档退到两层`() {
        assertEquals(ViewLevel.DENSE, ViewLevel.MAP.clamped(2))
        assertEquals(2, ViewLevel.MAP.depthOn(2))
    }

    @Test
    fun `屏幕只放得下一层时_全都退到标准`() {
        assertEquals(ViewLevel.STANDARD, ViewLevel.EXPANDED.clamped(1))
        assertEquals(1, ViewLevel.DENSE.depthOn(1))
    }

    @Test
    fun `放得下时不改档`() {
        assertEquals(ViewLevel.MAP, ViewLevel.MAP.clamped(3))
        assertEquals(ViewLevel.EXPANDED, ViewLevel.EXPANDED.clamped(3))
    }

    @Test
    fun `从持久化的密度能找回档位`() {
        // 老版本只存 zoom：升级后不能把人的选择丢掉
        assertEquals(ViewLevel.STANDARD, ViewLevel.of(BrainZoom.STANDARD))
        assertEquals(ViewLevel.DENSE, ViewLevel.of(BrainZoom.DENSE))
        assertEquals(ViewLevel.MAP, ViewLevel.of(BrainZoom.MAP))
    }
}
