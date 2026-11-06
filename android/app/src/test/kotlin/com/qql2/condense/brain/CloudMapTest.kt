package com.qql2.condense.brain

import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 云团摆位的断言：全部在框内、互不重叠、下标对得上。
 *
 * 这三条是「缩略图别变成噪点」的底线。位置本身不测——那是审美，
 * 改一个系数就全红，没有意义。
 */
class CloudMapTest {

    private fun check(counts: List<Int>, w: Float = 60f, h: Float = 60f) {
        val clouds = placeClouds(counts, w, h)
        assertEquals("云团数必须等于分量数", counts.size, clouds.size)
        for (c in clouds) {
            assertTrue("云团越界：$c", c.x - c.r >= -0.5f && c.x + c.r <= w + 0.5f)
            assertTrue("云团越界：$c", c.y - c.r >= -0.5f && c.y + c.r <= h + 0.5f)
            assertTrue("半径必须是正的：$c", c.r > 1f)
        }
        for (i in clouds.indices) {
            for (k in i + 1 until clouds.size) {
                val a = clouds[i]
                val b = clouds[k]
                val d = hypot(a.x - b.x, a.y - b.y)
                // 允许 0.8dp 的松弛残差：迭代不是解析解，要求完全相切会永远红
                assertTrue(
                    "云团重叠：$a 与 $b（距离 $d < ${a.r + b.r}）",
                    d >= a.r + b.r - 0.8f,
                )
            }
        }
        // 下标必须回到输入顺序，否则「点第 3 朵云」会去错团
        clouds.forEachIndexed { i, c -> assertEquals(i, c.index) }
    }

    @Test
    fun `两团`() = check(listOf(40, 6))

    @Test
    fun `六团`() = check(listOf(40, 20, 9, 4, 2, 1))

    @Test
    fun `单团也能放下`() {
        val c = placeClouds(listOf(120), 60f, 60f)
        assertEquals(1, c.size)
        assertTrue(c[0].x in 0f..60f && c[0].y in 0f..60f)
    }

    @Test
    fun `大团半径严格大于小团`() {
        val c = placeClouds(listOf(100, 10), 60f, 60f)
        assertTrue("面积编码数量：大团的半径必须更大", c[0].r > c[1].r)
    }

    @Test
    fun `空输入不炸`() {
        assertTrue(placeClouds(emptyList(), 60f, 60f).isEmpty())
        assertTrue(placeClouds(listOf(3), 0f, 60f).isEmpty())
    }

    @Test
    fun `结果确定_同输入同输出`() {
        val a = placeClouds(listOf(9, 5, 2), 60f, 60f)
        val b = placeClouds(listOf(9, 5, 2), 60f, 60f)
        assertEquals(a, b)
    }
}
