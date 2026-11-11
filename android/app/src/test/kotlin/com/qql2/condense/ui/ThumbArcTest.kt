package com.qql2.condense.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 拇指弧带导航（S131）。
 *
 * 锁四件会「静默变丑/变难用」的事：
 * 1. 重要性排序必须真的把最重要的放在正中，而不是排完取中间；
 * 2. 弧线方向必须是「中间低、两端高」——反过来就成了拇指最费力的形状；
 * 3. 中央热区必须比两端宽（重要的不仅更近，还更容易点中）；
 * 4. 同一层的左右两边权重/偏移必须一致，否则整排看起来是歪的。
 */
class ThumbArcTest {

    @Test
    fun `偶数个时最重要的两个落在正中`() {
        val ordered = listOf(0, 1, 2, 3, 4, 5).thumbArcOrder { it }
        assertEquals(listOf(4, 2, 0, 1, 3, 5), ordered)
        // 正中两格是 rank 0 / 1（脑图 / 复习），最外是 rank 4 / 5
        assertEquals(0, ordered[2])
        assertEquals(1, ordered[3])
        assertEquals(setOf(4, 5), setOf(ordered[0], ordered[5]))
    }

    @Test
    fun `奇数个时正中间是最重要的`() {
        val ordered = listOf(0, 1, 2, 3, 4).thumbArcOrder { it }
        assertEquals(listOf(3, 1, 0, 2, 4), ordered)
        assertEquals(0, ordered[2])
    }

    @Test
    fun `空与单个不崩`() {
        assertEquals(emptyList<Int>(), emptyList<Int>().thumbArcOrder { it })
        assertEquals(listOf(7), listOf(7).thumbArcOrder { it })
    }

    @Test
    fun `弧线是中间低两端高`() {
        val n = 6
        assertEquals(3f, thumbArcOffset(2, n).value, 0.001f)
        assertEquals(-4f, thumbArcOffset(0, n).value, 0.001f)
        assertTrue("中间必须比两端低（更靠近拇指）", thumbArcOffset(2, n) > thumbArcOffset(0, n))
        assertTrue(thumbArcOffset(1, n) > thumbArcOffset(0, n))
        assertTrue(thumbArcOffset(3, n) > thumbArcOffset(5, n))
    }

    @Test
    fun `中央热区比两端宽`() {
        val n = 6
        assertEquals(1.12f, thumbWeight(2, n), 0.001f)
        assertEquals(0.88f, thumbWeight(0, n), 0.001f)
        assertTrue(thumbWeight(2, n) > thumbWeight(1, n))
        assertTrue(thumbWeight(1, n) > thumbWeight(0, n))
    }

    @Test
    fun `同一层左右对称`() {
        for (n in 2..8) {
            for (i in 0 until n) {
                val mirror = n - 1 - i
                assertEquals("n=$n i=$i 的层数不对称", thumbLayer(i, n), thumbLayer(mirror, n))
                assertEquals(
                    "n=$n i=$i 的权重不对称",
                    thumbWeight(i, n),
                    thumbWeight(mirror, n),
                    0.0001f,
                )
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
    fun `视觉重量从中间向两端递减`() {
        val n = 6
        val center = thumbInk(2, n)
        val mid = thumbInk(1, n)
        val edge = thumbInk(0, n)
        assertTrue(center > mid)
        assertTrue(mid > edge)
        assertEquals(0.90f, center, 0.001f)
        assertEquals(0.62f, edge, 0.001f)
    }

    @Test
    fun `排序与手别无关_两次结果一致`() {
        val tabs = listOf(0, 1, 2, 3, 4, 5)
        val a = tabs.thumbArcOrder { it }
        val b = tabs.thumbArcOrder { it }
        assertEquals(a, b)
        // 手别仍不改变顺序（S126b 的既有约定，不能因为 S131 改坏）
        assertEquals(a, a.navOrderFor(Handedness.LEFT))
        assertEquals(a, a.navOrderFor(Handedness.RIGHT))
    }
}
