package com.qql2.condense.sheet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 抽屉判据的测试。
 *
 * 这里的每一条都对应一次真实的手感事故（见 `sheet.js` 里的注释）。
 * 断言不测"实现"，测的是**用户能感觉到的那条规则**：
 * 「同方向同位移必须同结果」「一次手势只走一档」「停住再松手不算甩」。
 */
class SheetMathTest {

    private val hs = SheetMath.heights(844f, 56f)

    @Test
    fun `速度越快需要的行程越短，量程要够宽`() {
        // 量程是这一块最容易被"调对参数却感受不出"搞砸的地方：
        // v0.9.29 的 BASE=56/PROJ=90，人手区间 0.2~0.4 上 need 只从 45 降到 27（1.7×），
        // 手指分辨不出来。现在 110/260，同一区间是 79 → 27（3×）。
        assertEquals(110f, SheetMath.needTravel(110f, 0f), 0.01f)
        assertEquals(78.8f, SheetMath.needTravel(110f, 0.2f), 0.01f)
        assertEquals(52.8f, SheetMath.needTravel(110f, 0.3f), 0.01f)
        assertEquals(26.8f, SheetMath.needTravel(110f, 0.4f), 0.01f)
        // 0.5 以上都压到 FLOOR：甩一下几乎只剩手抖线
        assertEquals(8f, SheetMath.needTravel(110f, 0.5f), 0.01f)
        assertEquals(8f, SheetMath.needTravel(110f, 3.0f), 0.01f)
        assertEquals(8f, SheetMath.needTravel(110f, 99f), 0.01f)
    }

    @Test
    fun `低于起算速度完全不投影，免得手抖被当速度`() {
        assertEquals(0f, SheetMath.inertia(0.05f), 0.01f)
        assertEquals(0f, SheetMath.inertia(0.08f), 0.01f)
        assertEquals(31.2f, SheetMath.inertia(0.2f), 0.01f)
    }

    @Test
    fun `反向速度只算 15%，不归零`() {
        // 手指抬手前常有 1~3px 回收；归零会让一次正常快甩被读成零速度。
        assertEquals(0.4f, SheetMath.along(0.4f, 10f), 0.01f)
        assertEquals(0.06f, SheetMath.along(-0.4f, 10f), 0.01f)
        assertEquals(0.06f, SheetMath.along(0.4f, -10f), 0.01f)
    }

    @Test
    fun `位移不到手抖线就什么都不做，速度不救场`() {
        // 只走 5px 的是 tap。若让速度参与"算不算动了"，点击会被读成翻页。
        assertEquals(Snap.PEEK, SheetMath.resolveDrag(Snap.PEEK, 5f, 3f, null, hs))
        assertEquals(Snap.BROWSE, SheetMath.resolveDrag(Snap.BROWSE, -5f, -3f, null, hs))
    }

    @Test
    fun `一次手势只走一档，不许跨档`() {
        // focus 一甩到底会跳过 browse，用户丢了一个中间态
        assertEquals(Snap.BROWSE, SheetMath.resolveDrag(Snap.PEEK, 600f, 2f, null, hs))
        assertEquals(Snap.PEEK, SheetMath.resolveDrag(Snap.BROWSE, -600f, -2f, hs.browse, hs))
    }

    @Test
    fun `向上：focus 停住，上滑不是关掉`() {
        assertEquals(Snap.FOCUS, SheetMath.resolveDrag(Snap.FOCUS, 300f, 2f, null, hs))
    }

    @Test
    fun `慢速下拉 peek 不到 110 就回弹`() {
        assertEquals(Snap.PEEK, SheetMath.resolveDrag(Snap.PEEK, -50f, 0f, null, hs))
        assertNull(SheetMath.resolveDrag(Snap.PEEK, -120f, 0f, null, hs))
    }

    @Test
    fun `换档与收起用同一个 BASE，同位移必须同结果`() {
        // 若 CLOSE_BASE 比 STEP_BASE 长，就会出现
        // 「browse 下拉 110 降档、peek 下拉 110 不收」——同方向同位移不同结果。
        assertEquals(SheetMath.STEP_BASE, SheetMath.CLOSE_BASE, 0.01f)
        // browse 下拉 110 → peek；peek 下拉 110 → 收起
        assertEquals(Snap.PEEK, SheetMath.resolveDrag(Snap.BROWSE, -110f, 0f, hs.browse, hs))
        assertNull(SheetMath.resolveDrag(Snap.PEEK, -110f, 0f, null, hs))
    }

    @Test
    fun `向下收起看下探深度，不看总位移`() {
        // 从 browse(675) 拖到 peek 高度(287)：总位移 388px，但下探是 0。
        // 按总位移算会「一拖到 peek 就关掉」——用户只想降一档，抽屉没了。
        assertEquals(Snap.PEEK, SheetMath.resolveDrag(Snap.BROWSE, -388f, 0f, hs.peek, hs))
        // 真的继续往下探到 120（dragHeight 的下限）→ 下探 167 → 收起
        assertNull(SheetMath.resolveDrag(Snap.BROWSE, -555f, 0f, 120f, hs))
    }

    @Test
    fun `快甩用很短的行程就换档`() {
        // 0.5px/ms 时 need=8，走 12px 就够
        assertEquals(Snap.BROWSE, SheetMath.resolveDrag(Snap.PEEK, 12f, 0.5f, null, hs))
        // 同样的 12px，慢速（0）不够 → 回弹
        assertEquals(Snap.PEEK, SheetMath.resolveDrag(Snap.PEEK, 12f, 0f, null, hs))
    }

    @Test
    fun `三档高度单调且符合 34-80-满屏 的比例`() {
        val h = SheetMath.heights(844f, 56f)
        assertTrue(h.peek < h.browse)
        assertTrue(h.browse < h.focus)
        assertEquals(287f, h.peek, 0.01f)
        assertEquals(675f, h.browse, 0.01f)
        assertEquals(788f, h.focus, 0.01f)
        // 小屏兜底：320 高度时 peek 不低于 240（实测 218 时内容区只剩 65px）
        assertEquals(240f, SheetMath.heights(320f, 0f).peek, 0.01f)
    }

    @Test
    fun `拖动高度夹在 120 与 focus 之间`() {
        assertEquals(hs.focus, SheetMath.dragHeight(hs.focus, 500f, hs), 0.01f)
        assertEquals(120f, SheetMath.dragHeight(hs.peek, -900f, hs), 0.01f)
        assertEquals(hs.peek + 40f, SheetMath.dragHeight(hs.peek, 40f, hs), 0.01f)
    }
}
