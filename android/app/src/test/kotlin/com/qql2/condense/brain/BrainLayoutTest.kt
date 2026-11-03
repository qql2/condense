package com.qql2.condense.brain

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 布局的不变量测试。
 *
 * 布局出错的方式很特别：**它不会报错，只会难看**——节点叠在一起、或者被裁掉却不说。
 * 所以这里不测"坐标等于多少"（那是实现细节，改一个间距就全红），
 * 只测四条不变量：
 *   1. 画出来的框互不重叠（宁裁不压的底线）
 *   2. 都在视口内，且不钻进顶部/底部净空
 *   3. 来路节点一定在画面里（它是用户唯一的回溯锚点）
 *   4. 没画出来的数量被如实记账（图例要能说「未展开 N 个」）
 */
class BrainLayoutTest {

    /** 测试用的等宽近似：CJK 一个字 = 1em，西文/数字 0.55em。 */
    private val measure = TextWidth { text, center ->
        val size = if (center) 15f else 13f
        text.sumOf { c -> if (isCjk(c)) 1.0 else 0.55 }.toFloat() * size
    }

    private fun isCjk(c: Char): Boolean =
        c in '\u4e00'..'\u9fff' || c in '\u3000'..'\u303f' || c in '\uff00'..'\uffef'

    private fun neighbors(p: Int, c: Int, j: Int): List<Neighbor> {
        val out = mutableListOf<Neighbor>()
        repeat(p) { out.add(Neighbor("父级节点 $it", Bucket.PARENT, "parent", "out", "Child")) }
        repeat(c) { out.add(Neighbor("子级节点 $it", Bucket.CHILD, "child", "in", "Child")) }
        repeat(j) { out.add(Neighbor("关联节点 $it", Bucket.JUMP, "jump", "out", "Use")) }
        return out
    }

    /** 标签字符串只用于断言消息，不参与几何。 */
    private fun assertNoOverlap(l: BrainLayout, tag: String) {
        val all = l.positions.mapValues { (t, p) -> rect(p, l.boxes.getValue(t)) }.toMutableMap()
        all["（中心）"] = rect(Pt(l.cx, l.cy), l.centerBox)
        val entries = all.entries.toList()
        for (i in entries.indices) {
            for (k in i + 1 until entries.size) {
                val a = entries[i]
                val b = entries[k]
                assertTrue(
                    "$tag：节点框重叠「${a.key}」与「${b.key}」——这是「宁裁不压」被破坏",
                    !overlap(a.value, b.value),
                )
            }
        }
    }

    private data class Rect(val x0: Float, val y0: Float, val x1: Float, val y1: Float)

    private fun rect(p: Pt, b: Box) = Rect(p.x - b.w / 2, p.y - b.h / 2, p.x + b.w / 2, p.y + b.h / 2)

    private fun overlap(a: Rect, b: Rect): Boolean =
        !(a.x1 <= b.x0 || a.x0 >= b.x1 || a.y1 <= b.y0 || a.y0 >= b.y1)

    @Test
    fun `390x844 手机上装满但装得下：不重叠、不越界、一个都不裁`() {
        val l = layoutBrain("中心节点", neighbors(4, 6, 8), 390f, 844f, measure)
        assertNoOverlap(l, "装得下")
        for ((title, p) in l.positions) {
            val b = l.boxes.getValue(title)
            assertTrue("$title 超出上边界", p.y - b.h / 2 >= BrainConst.EDGE_T - 0.5f)
            assertTrue("$title 超出下边界", p.y + b.h / 2 <= 844f - BrainConst.EDGE_B + 0.5f)
            assertTrue("$title 超出左边界", p.x - b.w / 2 >= -0.5f)
            assertTrue("$title 超出右边界", p.x + b.w / 2 <= 390f + 0.5f)
        }
        assertEquals("这个配置装得下，不该裁任何节点", 0, l.hidden)
        assertEquals(18, l.positions.size)
    }

    @Test
    fun `几何装不下就裁那一个，而且说得出为什么`() {
        // 6/8/10 时：子级 8 个切成上下各 4，下半带只有 620-484=136px，
        // 4 个 34 高的胶囊 + 3 个 6px 沟 = 154 > 136 → 只能放 3 个。
        // 这条断言把"为什么裁"写死在测试里：不是配额不够，是空间不够。
        val l = layoutBrain("中心节点", neighbors(6, 8, 10), 390f, 844f, measure)
        assertNoOverlap(l, "6/8/10")
        assertEquals("应该正好裁掉 1 个子级", 1, l.hidden)
        assertEquals(7, l.positions.keys.count { it.startsWith("子级") })
        assertEquals(6, l.positions.keys.count { it.startsWith("父级") })
    }

    @Test
    fun `邻居超量时裁掉并如实报数，不是静默少画`() {
        // 每桶配额 6/8/10，这里给 10/12/20
        val l = layoutBrain("中心节点", neighbors(10, 12, 20), 390f, 844f, measure)
        assertNoOverlap(l, "超量")
        val drawn = l.positions.size
        assertTrue("应该裁掉一些", l.hidden > 0)
        assertEquals("hidden 必须等于 全部 - 画出来的", 42 - drawn, l.hidden)
        // 配额是硬上限
        val parents = l.positions.keys.count { it.startsWith("父级") }
        val children = l.positions.keys.count { it.startsWith("子级") }
        assertTrue("父级超过配额 $parents", parents <= BrainConst.MAX_PARENT)
        assertTrue("子级超过配额 $children", children <= BrainConst.MAX_CHILD)
    }

    @Test
    fun `来路一定在画面里，哪怕它排在所在桶最后`() {
        // 关联 10 个超出配额，来路是最后一个 —— 不豁免的话它必被裁
        val ns = neighbors(0, 0, 10)
        val from = ns.last().title
        val l = layoutBrain("中心节点", ns, 390f, 844f, measure, from = from)
        assertTrue("来路「$from」被裁掉了，用户会丢失回溯锚点", l.positions.containsKey(from))
        assertNoOverlap(l, "来路")
    }

    @Test
    fun `窄屏下 jump 行有竖直预算，不会把父级列挤成零`() {
        // T4 回归：390 宽时一行只放得下一个 118 宽胶囊，9 个关联会排成 9 行
        // 从 y=48 一路顶到 649，把中心带吃光、列被裁成 0，还和中心胶囊硬压在一起。
        val l = layoutBrain("中心节点", neighbors(3, 3, 9), 390f, 844f, measure)
        assertNoOverlap(l, "窄屏 jump")
        assertTrue("父级列被 jump 行挤没了", l.positions.keys.any { it.startsWith("父级") })
        assertTrue("子级列被 jump 行挤没了", l.positions.keys.any { it.startsWith("子级") })
    }

    @Test
    fun `长标题折行后高度增加，宽度不超过上限`() {
        val capN = BrainConst.capNFor(390f)
        val short = BrainConst.fitTitle("短", false, capN, measure)
        val long = BrainConst.fitTitle(
            "一个非常非常长的节点标题用来验证折行逻辑是否正常工作并且不会撑破胶囊",
            false,
            capN,
            measure,
        )
        assertTrue("长标题没有折行", long.lines.size >= 2)
        assertTrue("折行后仍然超宽：${long.w}", long.w <= capN)
        assertTrue("行数多了高度必须跟着涨", long.h > short.h)
    }

    @Test
    fun `胶囊宽度上限随视口收窄但有上下界`() {
        assertEquals(118f, BrainConst.capNFor(390f), 0.01f)
        assertEquals(165f, BrainConst.capNFor(1200f), 0.01f)
        assertEquals(118f, BrainConst.capNFor(200f), 0.01f)
        assertTrue(BrainConst.capNFor(430f) >= BrainConst.capNFor(390f))
    }

    @Test
    fun `tokenize 把 CJK 逐字切、西文整词保留`() {
        assertEquals(listOf("AR", "眼", "镜"), BrainConst.tokenize("AR眼镜"))
        assertEquals(listOf("v-html", "指", "令"), BrainConst.tokenize("v-html指令"))
        assertEquals(emptyList<String>(), BrainConst.tokenize(""))
    }

    @Test
    fun `方向语义：Child 出边是父级、Base 出边也是父级`() {
        // D25b 修过 Base、Child 漏修过一次——这两条是防倒回的断言
        assertEquals(Bucket.PARENT, classify("Child", "out"))
        assertEquals(Bucket.CHILD, classify("Child", "in"))
        assertEquals(Bucket.PARENT, classify("Base", "out"))
        assertEquals(Bucket.CHILD, classify("Base", "in"))
        assertEquals(Bucket.JUMP, classify("Use", "out"))
    }

    @Test
    fun `只有一个邻居时贴中心带上沿，不飘到顶部净空`() {
        val l = layoutBrain("中心节点", neighbors(1, 0, 0), 390f, 844f, measure)
        val p = l.positions.getValue("父级节点 0")
        val bottom = p.y + l.boxes.getValue("父级节点 0").h / 2
        // anchorBottom：单个节点应该贴着 CY-BAND（422-62=360）的下沿
        assertTrue("单节点没有贴中心带上沿，实际底边 $bottom", abs(bottom - (422f - BrainConst.BAND)) < 1f)
    }
}

/* ────────────────────────── CJK 禁则（S11-6） ────────────────────────── */

/**
 * 折行禁则：中文排版里「）」不该出现在行首、「（」不该留在行尾。
 *
 * 这条没有任何报错，只有肉眼可见的丑——真机上看到
 * 「XREAL SDK 的 Hand Tracking（手部追踪」+ 下一行一个「）」，就是这么来的。
 */
/**
 * 空框回归（S47）。
 *
 * 线上表现：脑图上有一个虚线小胶囊，里面一个字都没有（w=26 = 只剩内边距）。
 * 纯西文标题（`XREAL AR Lab`）才会中招——中文标题有 CJK 逐字断行兜着，看不出问题。
 */
class EmptyBoxTest {

    private val measure = TextWidth { text, center ->
        val size = if (center) 15f else 13f
        text.sumOf { c -> if (c in '\u4e00'..'\u9fff') 1.0 else 0.55 }.toFloat() * size
    }

    @Test
    fun `纯西文标题不许变成空框`() {
        val l = layoutBrain(
            "中心节点",
            listOf(Neighbor("XREAL AR Lab", Bucket.CHILD, "child", "out", "Child")),
            390f, 844f, measure,
        )
        val b = l.boxes.getValue("XREAL AR Lab")
        assertTrue("框里必须有至少一行字，实际 ${b.lines}", b.lines.isNotEmpty())
        assertTrue("有字就不该是只剩内边距的窄框，实际 w=${b.w}", b.w > 30f)
    }
}

class CjkBreakTest {

    @Test
    fun `行首收尾标点挪回上一行`() {
        val out = applyCjkBreaks(listOf("XREAL SDK 的 Hand Tracking（手部追踪", "）"))
        assertEquals(listOf("XREAL SDK 的 Hand Tracking（手部追踪）"), out)
    }

    @Test
    fun `行尾开括号挪到下一行`() {
        val out = applyCjkBreaks(listOf("手部追踪（", "Hand Tracking）"))
        assertEquals(listOf("手部追踪", "（Hand Tracking）"), out)
    }

    @Test
    fun `单行不受影响`() {
        assertEquals(listOf("一句话"), applyCjkBreaks(listOf("一句话")))
    }

    @Test
    fun `挪完不留下空行`() {
        // 「）「整行只有一个标点：挪走后这行空了，必须过滤掉，否则布局里多一个空框
        val out = applyCjkBreaks(listOf("前一行", "）"))
        assertEquals(listOf("前一行）"), out)
        assertTrue(out.none { it.isEmpty() })
    }

    @Test
    fun `逗号顿号也不能在行首`() {
        val out = applyCjkBreaks(listOf("这是前半句", "，后半句"))
        assertEquals(listOf("这是前半句，", "后半句"), out)
    }
}
