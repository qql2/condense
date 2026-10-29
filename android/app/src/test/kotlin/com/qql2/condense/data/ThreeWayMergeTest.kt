package com.qql2.condense.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 三方合并（S7-C）。
 *
 * 这组测试的核心不是「能不能合」，而是**「不该问人的别问人，该问人的别偷合」**：
 *
 * - 手机认可了节点 + 电脑复习了其中一条陈述 → **不是冲突**（字段独立），
 *   文件级比对会把这类全判成冲突，条目级只剩真冲突；
 * - 两边改同一条陈述的不同内容 → **必须问人**，替人做决定就是丢东西。
 */
class ThreeWayMergeTest {

    /* ────────────────── 一边动 / 两边动不同字段 ────────────────── */

    @Test
    fun `只有一边改就直接采用`() {
        val base = node()
        val mine = node(status = "正式")
        val theirs = node()

        val r = ThreeWayMerge.merge(base, mine, theirs)

        assertTrue(r.clean)
        assertEquals(NodeStatus.FORMAL, r.merged.status)
    }

    @Test
    fun `我认可节点_对方改了另一条陈述_不冲突`() {
        // 这是设计里最重要的一条：两条改动落在**不同字段**上，本来就不矛盾。
        val base = node()
        val mine = node(status = "正式")
        val theirs = node(line2 = "第二句改过了。")

        val r = ThreeWayMerge.merge(base, mine, theirs)

        assertTrue("不同字段的改动不该算冲突：${r.conflicts}", r.clean)
        assertEquals(NodeStatus.FORMAL, r.merged.status) // 我的认可保住了
        assertEquals("第二句改过了。", r.merged.statements.first { it.footnoteId == "s2" }.text)
    }

    @Test
    fun `我改第一条陈述_对方改第二条_两条都留住`() {
        val base = node()
        val mine = node(line1 = "第一条我改的。")
        val theirs = node(line2 = "第二条对方改的。")

        val r = ThreeWayMerge.merge(base, mine, theirs)

        assertTrue(r.clean)
        val byId = r.merged.statements.associate { it.footnoteId to it.text }
        assertEquals("第一条我改的。", byId["s1"])
        assertEquals("第二条对方改的。", byId["s2"])
    }

    /* ────────────────── 真冲突 ────────────────── */

    @Test
    fun `两边改同一条陈述的不同内容_必须报冲突`() {
        val base = node()
        val mine = node(line1 = "我这里改成 A。")
        val theirs = node(line1 = "他那里改成 B。")

        val r = ThreeWayMerge.merge(base, mine, theirs)

        assertFalse("同一条陈述两个版本，不能替人决定", r.clean)
        assertEquals(1, r.conflicts.size)
        val c = r.conflicts.first() as MergeConflict.Item
        assertEquals("s1", c.key)
        // 冲突时暂用我方，但调用方不该在此时写盘
        assertEquals("我这里改成 A。", r.merged.statements.first { it.footnoteId == "s1" }.text)
    }

    @Test
    fun `一边删一边改_报冲突`() {
        val base = node()
        val mine = node(keepS2 = false)
        val theirs = node(line2 = "对方把第二条改了。")

        val r = ThreeWayMerge.merge(base, mine, theirs)

        assertFalse(r.clean)
        assertTrue(r.conflicts.any { (it as MergeConflict.Item).key == "s2" })
    }

    @Test
    fun `两边删同一条不算冲突`() {
        val base = node()
        val mine = node(keepS2 = false)
        val theirs = node(keepS2 = false)

        val r = ThreeWayMerge.merge(base, mine, theirs)

        assertTrue(r.clean)
        assertEquals(listOf("s1"), r.merged.statements.map { it.footnoteId })
    }

    /* ────────────────── 认可程度是有序的 ────────────────── */

    @Test
    fun `候选与你的不算冲突_取更高的`() {
        // 严格三路会说「两边都改了」→ 冲突。但认可程度有序，取高的就是正确答案，
        // 问人只会让人烦。这是唯一允许业务规则压过严格三路的地方。
        val base = node(status = "候选")
        val mine = node(status = "候选")
        val theirs = node(status = "你的")

        val r = ThreeWayMerge.merge(base, mine, theirs)

        assertTrue(r.clean)
        assertEquals(NodeStatus.YOURS, r.merged.status)
    }

    @Test
    fun `一边正式一边你的_取你的且留一句说明`() {
        val base = node(status = "候选")
        val mine = node(status = "正式")
        val theirs = node(status = "你的")

        val r = ThreeWayMerge.merge(base, mine, theirs)

        assertTrue(r.clean)
        assertEquals(NodeStatus.YOURS, r.merged.status)
        assertTrue("取了更高的状态要说一声", r.notes.isNotEmpty())
    }

    /* ────────────────── 复习排期 ────────────────── */

    @Test
    fun `同一张卡两边都评过_取进度更靠前的`() {
        val base = node(srsS1 = "reps: 1")
        val mine = node(srsS1 = "reps: 3")
        val theirs = node(srsS1 = "reps: 2")

        val r = ThreeWayMerge.merge(base, mine, theirs)

        assertTrue("复习是单调推进的动作，取复习得更多的那次", r.clean)
        assertEquals(3.0, r.merged.srsStmt["s1"]!!.reps, 0.001)
    }

    @Test
    fun `两边评的是不同卡片_都保留`() {
        val base = node()
        val mine = node(srsS1 = "reps: 1")
        val theirs = node(srsS2 = "reps: 1")

        val r = ThreeWayMerge.merge(base, mine, theirs)

        assertTrue(r.clean)
        assertEquals(setOf("s1", "s2"), r.merged.srsStmt.keys)
    }

    /* ────────────────── 边 ────────────────── */

    @Test
    fun `两边各加一条不同的边_都保留`() {
        val base = node()
        val mine = node(extraEdgeTo = "我的新目标")
        val theirs = node(extraEdgeTo = "对方的新目标")

        val r = ThreeWayMerge.merge(base, mine, theirs)

        assertTrue(r.clean)
        assertEquals(3, r.merged.edges.size)
        assertTrue(r.merged.edges.any { it.to == "我的新目标" })
        assertTrue(r.merged.edges.any { it.to == "对方的新目标" })
    }

    @Test
    fun `同一条边两边都改_按字段合而不是冲突`() {
        val base = node()
        val mine = node(edgeNote = "我写的说明")
        val theirs = node(edgeStatus = "正式")

        val r = ThreeWayMerge.merge(base, mine, theirs)

        assertTrue("说明和状态是两个字段，不该冲突", r.clean)
        val e = r.merged.edges.first { it.to == "另一个节点" }
        assertEquals("我写的说明", e.noteText)
        assertEquals("正式", e.status)
    }

    /* ────────────────── 历史只能累加 ────────────────── */

    @Test
    fun `两边各留一次历史_合起来都在`() {
        val base = node()
        val mine = node(history = "user · 2026-10-28T10:00")
        val theirs = node(history = "ai_written · 2026-10-28T11:00")

        val r = ThreeWayMerge.merge(base, mine, theirs)

        val hist = r.merged.footnotes.first { it.id == "s1" }.history
        assertEquals("历史只能累加，丢一条就是丢一段来路", 2, hist.size)
    }

    @Test
    fun `冲突里给人看的是人话不是toString`() {
        // 第一版直接把 V.toString() 塞进冲突里，界面上显示的是
        // `Statement(text=…, footnoteId=…)` —— 那是调试信息，人读不懂
        // 「哪一版是我要留的」。测试只断言 key 的话，这个错一整个版本都发现不了。
        val base = node()
        val mine = node(line1 = "我这版。")
        val theirs = node(line1 = "他那版。")

        val r = ThreeWayMerge.merge(base, mine, theirs)
        val c = r.conflicts.single() as MergeConflict.Item

        assertEquals("我这版。", c.mine)
        assertEquals("他那版。", c.theirs)
        assertFalse("不该出现调试信息: ${c.mine}", c.mine!!.contains("Statement("))
        assertFalse("不该出现调试信息: ${c.theirs}", c.theirs!!.contains("footnoteId="))
    }

    /* ────────────────── 落盘往返（最关键） ────────────────── */

    @Test
    fun `合并结果能写出且读回来一致`() {
        // 合并出来的节点必须能过 writeNode 这一关，否则「合成了但存不下」等于没合。
        val base = node()
        val mine = node(status = "正式", srsS1 = "reps: 2", extraEdgeTo = "新目标")
        val theirs = node(line2 = "对方改的第二句。", edgeStatus = "正式")

        val r = ThreeWayMerge.merge(base, mine, theirs)
        assertTrue(r.clean)

        val md = writeNode(r.merged)
        val back = readNode(md)

        assertEquals(r.merged.title, back.title)
        assertEquals(r.merged.status, back.status)
        assertEquals(r.merged.statements.size, back.statements.size)
        assertEquals(r.merged.edges.size, back.edges.size)
        assertEquals(2.0, back.srsStmt["s1"]!!.reps, 0.001)
    }

    @Test
    fun `脚注跟着陈述走_不会正文一句引文另一句`() {
        // 陈述取了我方版本、脚注却取了对方版本 → 「正文说 A、引文是 B」。
        // 所以脚注必须按合并后的陈述重建，而不是两边列表各自合并。
        val base = node()
        val mine = node(line1 = "我改的陈述。")
        val theirs = node(line2 = "对方改的第二句。")

        val r = ThreeWayMerge.merge(base, mine, theirs)
        assertTrue(r.clean)

        val st = r.merged.statements.first { it.footnoteId == "s1" }
        val fn = r.merged.footnotes.first { it.id == "s1" }
        assertEquals(st.footnoteId, fn.id)

        // 每条脚注都必须被某条陈述或某条边引用——孤儿脚注会让 reader 拒读整个文件
        val referenced = r.merged.statements.map { it.footnoteId } + r.merged.edges.map { it.noteId }
        assertTrue(
            "合并结果里有孤儿脚注: " + r.merged.footnotes.map { it.id }.filterNot { it in referenced },
            r.merged.footnotes.all { it.id in referenced },
        )
        // 反过来：每条陈述都要有脚注，否则写出来的文件读不回来
        val fnIds = r.merged.footnotes.map { it.id }.toSet()
        assertTrue(
            "有陈述没有脚注: " + r.merged.statements.map { it.footnoteId }.filterNot { it in fnIds },
            r.merged.statements.all { it.footnoteId in fnIds },
        )
    }

    /* ────────────────── 夹具 ────────────────── */

    /**
     * 造一份节点。所有参数都是「相对基线改了什么」——刻意用这种形式，
     * 因为合并测试要表达的正是「这边改了什么、那边改了什么」。
     *
     * **用行列表拼，不用 trimIndent 的三引号模板**：多行插值里只有首行继承模板缩进，
     * 后面顶格的行会把 trimIndent 的最小缩进拉到 0，于是 `---` 前面带着空格、
     * frontmatter 整段失效（S5-f 踩过一次，这次又踩）。行列表没有这个问题。
     */
    private fun node(
        status: String = "候选",
        line1: String = "第一句。",
        line2: String = "第二句。",
        keepS2: Boolean = true,
        srsS1: String? = null,
        srsS2: String? = null,
        edgeStatus: String = "候选",
        edgeNote: String = "边说明",
        extraEdgeTo: String? = null,
        history: String? = null,
    ): CondenseNode {
        val l = mutableListOf<String>()
        l += "---"
        l += "title: 测试节点"
        l += "status: $status"
        l += "srs: {due: null, interval: 0, ease: 2.5, reps: 0}"
        srsS1?.let { l += "srs_stmt.s1: {due: 2026-11-01, interval: 1, ease: 2.5, $it}" }
        srsS2?.let { l += "srs_stmt.s2: {due: 2026-11-01, interval: 1, ease: 2.5, $it}" }
        l += "edges:"
        l += "- {type: Base, to: 另一个节点, status: $edgeStatus, note: \"[^e1]\"}"
        extraEdgeTo?.let { l += "- {type: Use, to: $it, status: 候选, note: \"[^e2]\"}" }
        l += "built:"
        l += "---"
        l += ""
        l += "# 测试节点"
        l += ""
        l += "$line1[^s1]"
        if (keepS2) l += "$line2[^s2]"
        l += ""
        l += "<!-- ── 脚注区：正文不显示，点角标才展开 ── -->"
        l += ""
        l += "[^s1]: user · 2026-10-20T10:00 · me"
        history?.let { l += "     历史[$it]: 旧内容" }
        if (keepS2) l += "[^s2]: ai_written · 2026-10-20T10:00 · ai"
        l += "[^e1]: $edgeNote"
        if (extraEdgeTo != null) l += "[^e2]: 新边的说明"

        return readNode(l.joinToString("\n") + "\n")
    }
}
