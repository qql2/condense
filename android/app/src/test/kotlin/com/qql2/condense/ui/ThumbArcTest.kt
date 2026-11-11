package com.qql2.condense.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 拇指弧的几何（S132）。
 *
 * **只管页面内的操作条，不管底部导航。** 导航是地图，位置本身就是语义，
 * 不跟着拇指弧重排（S126b 的教训）。这里锁的是：
 * 1. 层数按「离屏幕中心的距离」算，左右对称；
 * 2. 弧线必须中间低、两端高——反过来就是拇指最费力的形状；
 * 3. 空/单个不崩（页面可能只有一个操作）。
 */
class ThumbArcTest {

    @Test
    fun `层数按离中心的距离算`() {
        assertEquals(listOf(2, 1, 0, 0, 1, 2), (0 until 6).map { thumbLayer(it, 6) })
        assertEquals(listOf(2, 1, 0, 1, 2), (0 until 5).map { thumbLayer(it, 5) })
    }

    @Test
    fun `弧线是中间低两端高`() {
        val n = 6
        assertEquals(3f, thumbArcOffset(2, n).value, 0.001f)
        assertEquals(-4f, thumbArcOffset(0, n).value, 0.001f)
        assertTrue("中间必须比两端低（更靠近拇指）", thumbArcOffset(2, n) > thumbArcOffset(0, n))
        assertTrue(thumbArcOffset(1, n) > thumbArcOffset(0, n))
    }

    @Test
    fun `同层左右对称`() {
        for (n in 2..8) {
            for (i in 0 until n) {
                val mirror = n - 1 - i
                assertEquals("n=$n i=$i 的层数不对称", thumbLayer(i, n), thumbLayer(mirror, n))
                assertEquals(
                    "n=$n i=$i 的偏移不对称",
                    thumbArcOffset(i, n).value,
                    thumbArcOffset(mirror, n).value,
                    0.0001f,
                )
            }
        }
    }

    @Test
    fun `四档评分两端上抬中间不动`() {
        // 有序档位不能重排，只做微弧：两端 -0.5dp、中间 +3dp
        assertTrue(thumbArcOffset(0, 4) < thumbArcOffset(1, 4))
        assertEquals(thumbArcOffset(1, 4), thumbArcOffset(2, 4))
        assertEquals(thumbArcOffset(0, 4), thumbArcOffset(3, 4))
    }

    @Test
    fun `空与单个不崩`() {
        assertEquals(0, thumbLayer(0, 0))
        assertEquals(0, thumbLayer(0, 1))
        assertEquals(3f, thumbArcOffset(0, 1).value, 0.001f)
    }
}
