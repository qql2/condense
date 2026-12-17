package com.qql2.condense.chat

import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.Edge
import com.qql2.condense.data.Footnote
import com.qql2.condense.data.Goal
import com.qql2.condense.data.GoalsFile
import com.qql2.condense.data.NodeStatus
import com.qql2.condense.data.SourceKind
import com.qql2.condense.data.Statement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Agent 工具面（S120）。
 *
 * 锁三类会**静默出错**的地方：
 * 1. 冗余判据太松/太紧——松了满屏假重复，紧了真重复看不见，两种都让人不再相信这个功能；
 * 2. 提案校验漏了 id——模型编一个脚注 id，用户点了确认却改错条目；
 * 3. 观察文本里没有 id——模型没法精确指认，只能猜标题。
 */
class AgentToolsTest {

    private fun node(
        title: String,
        stmts: List<Pair<String, String>> = emptyList(),
        edges: List<Edge> = emptyList(),
        status: NodeStatus = NodeStatus.FORMAL,
        kind: SourceKind = SourceKind.AI_WRITTEN,
    ) = CondenseNode(
        title = title,
        status = status,
        statements = stmts.map { Statement(it.second, it.first) },
        footnotes = stmts.map {
            Footnote(id = it.first, kind = kind, text = it.second)
        },
        edges = edges,
    )

    @Test
    fun `相似度_同一句话得一分_不相干接近零`() {
        assertEquals(1.0, AgentTools.dice("适用范围", "适用范围"), 0.001)
        assertTrue("完全不相干应当很低", AgentTools.dice("适用范围", "复习排期") < 0.2)
        // 换词序 + 加一个字，人看是同一件事
        assertTrue("近似标题应当明显偏高", AgentTools.dice("适用范围", "适用的范围") > 0.6)
    }

    @Test
    fun `冗余_标题几乎一样但陈述不同_仍然报警_因为人该看一眼`() {
        val a = node("适用范围", listOf("s1" to "能接低风险重复工作"))
        val b = node("适用范围与边界", listOf("s2" to "不接需要审批的决策"))
        val out = AgentTools.redundancy(listOf(a, b), 0.4)
        assertTrue("标题很像就该报出来（实际：$out）", out.contains("适用范围"))
    }

    @Test
    fun `冗余_陈述照抄的会被标出来`() {
        val text = "低风险、可验证、重复性的准备工作可以交给它"
        val a = node("适用范围", listOf("a1" to text))
        val b = node("它接哪类活", listOf("b1" to text))
        val out = AgentTools.redundancy(listOf(a, b), 0.4)
        assertTrue("陈述相同应当命中（实际：$out）", out.contains("它接哪类活"))
    }

    @Test
    fun `父子重叠_子把父的条目抄了一遍`() {
        val p = node(
            "Personal Agent",
            listOf(
                "p1" to "归类、打标、格式转换属于低风险重复工作",
                "p2" to "写回复草稿、整理日程也属于这类",
            ),
        )
        val c = node(
            "适用范围",
            listOf(
                "c1" to "归类、打标、格式转换属于低风险重复工作",
                "c2" to "写回复草稿、整理日程也属于这类",
            ),
        )
        val parent = p.copy(edges = listOf(Edge("Base", "适用范围", noteId = "n1")))
        val out = AgentTools.parentChildOverlap(listOf(parent, c), 0.5)
        assertTrue("应当报出这对父子（实际：$out）", out.contains("适用范围"))
        assertTrue("应当给出比例", out.contains("%"))
    }

    @Test
    fun `父子重叠_各自说不同层次时不要误报`() {
        val p = node("Personal Agent", listOf("p1" to "它是能承接一类工作的代理实体"))
        val c = node("适用范围", listOf("c1" to "归类与打标", "c2" to "写回复草稿"))
        val parent = p.copy(edges = listOf(Edge("Base", "适用范围", noteId = "n1")))
        val out = AgentTools.parentChildOverlap(listOf(parent, c), 0.5)
        assertTrue("不同层次不该报重叠（实际：$out）", out.contains("没有发现"))
    }

    @Test
    fun `node_read_必须带脚注 id_否则模型没法精确指认`() {
        val n = node("巩固", listOf("s3" to "巩固是把短时记忆转成长期", "s4" to "间隔重复能提升巩固"))
        val out = AgentTools.runRead("node.read", mapOf("title" to "巩固"), listOf(n))
        assertNotNull(out)
        assertTrue("缺 s3（实际：$out）", out!!.contains("[s3]"))
        assertTrue("缺 s4（实际：$out）", out.contains("[s4]"))
    }

    @Test
    fun `提案_融合合法时给出影响面`() {
        val n = node("适用范围", listOf("s1" to "归类与打标", "s2" to "格式转换"))
        val r = AgentTools.proposal(
            "stmt.absorb",
            mapOf("title" to "适用范围", "text" to "低风险重复工作", "absorbs" to "s1\ns2"),
            why = "父亲已经列过",
            nodes = listOf(n),
        )
        assertTrue(r is AgentTools.ProposalResult.Ok)
        val p = (r as AgentTools.ProposalResult.Ok).proposal
        assertTrue("标题要写清做什么（实际：${p.headline}）", p.headline.contains("融合"))
        assertTrue("要说清陈述数变化（实际：${p.detail}）", p.detail.contains("2"))
    }

    @Test
    fun `提案_脚注 id 不存在时拒绝_并且说清是哪几个`() {
        val n = node("适用范围", listOf("s1" to "归类与打标"))
        val r = AgentTools.proposal(
            "stmt.absorb",
            mapOf("title" to "适用范围", "text" to "合并后", "absorbs" to "s1\ns9"),
            why = "",
            nodes = listOf(n),
        )
        assertTrue(r is AgentTools.ProposalResult.Bad)
        val msg = (r as AgentTools.ProposalResult.Bad).reason
        assertTrue("要指出 s9（实际：$msg）", msg.contains("s9"))
    }

    @Test
    fun `提案_节点不存在时拒绝`() {
        val r = AgentTools.proposal(
            "node.rename",
            mapOf("old" to "不存在", "new" to "新名"),
            why = "",
            nodes = listOf(node("甲")),
        )
        assertTrue(r is AgentTools.ProposalResult.Bad)
    }

    @Test
    fun `提案_加关系到不存在的节点时拒绝`() {
        val r = AgentTools.proposal(
            "edge.add",
            mapOf("from" to "甲", "to" to "乙", "type" to "Base"),
            why = "",
            nodes = listOf(node("甲")),
        )
        assertTrue(r is AgentTools.ProposalResult.Bad)
        assertTrue((r as AgentTools.ProposalResult.Bad).reason.contains("乙"))
    }

    @Test
    fun `提案_删关系要先在节点里找到那条边`() {
        val n = node("甲", edges = listOf(Edge("Base", "乙", noteId = "n7")))
        val ok = AgentTools.proposal(
            "edge.remove", mapOf("from" to "甲", "noteId" to "n7"), "", listOf(n),
        )
        assertTrue(ok is AgentTools.ProposalResult.Ok)
        val bad = AgentTools.proposal(
            "edge.remove", mapOf("from" to "甲", "noteId" to "n8"), "", listOf(n),
        )
        assertTrue(bad is AgentTools.ProposalResult.Bad)
    }

    @Test
    fun `未知工具给出可用清单_而不是静默失败`() {
        // 用一个真的还没实现的（node.create 要等"计划模式 + 二次确认"那批才开）
        val r = AgentTools.proposal("node.create", mapOf("title" to "甲"), "", listOf(node("甲")))
        assertTrue(r is AgentTools.ProposalResult.Bad)
        assertTrue((r as AgentTools.ProposalResult.Bad).reason.contains("stmt.absorb"))
    }

    @Test
    fun `概览_数清节点关系与孤立`() {
        val a = node("甲", edges = listOf(Edge("Base", "乙", noteId = "n1")))
        val b = node("乙")
        val lonely = node("丙")
        val out = AgentTools.runRead("graph.overview", emptyMap(), listOf(a, b, lonely))
        assertNotNull(out)
        assertTrue("缺节点数（实际：$out）", out!!.contains("节点 3"))
        assertTrue("缺孤立节点（实际：$out）", out.contains("丙"))
    }

    @Test
    fun `搜索_标题与陈述都算命中`() {
        val a = node("适用范围", listOf("s1" to "归类与打标"))
        val b = node("不适用范围", listOf("s2" to "需要审批的决策"))
        val out = AgentTools.runRead("graph.search", mapOf("q" to "适用范围"), listOf(a, b))
        assertNotNull(out)
        assertTrue("缺不适用范围（实际：$out）", out!!.contains("不适用范围"))
    }

    @Test
    fun `提案_记忆不需要节点存在_但内容不能为空`() {
        val ok = AgentTools.proposal(
            "memory.remember",
            mapOf("text" to "父子粒度：清单留子节点", "section" to "这个库的约定"),
            why = "用户说的",
            nodes = emptyList(),
        )
        assertTrue(ok is AgentTools.ProposalResult.Ok)
        val p = (ok as AgentTools.ProposalResult.Ok).proposal
        assertTrue("要说清写到哪（实际：${p.detail}）", p.detail.contains("memory.md"))

        val empty = AgentTools.proposal("memory.remember", mapOf("text" to "  "), "", emptyList())
        assertTrue(empty is AgentTools.ProposalResult.Bad)
    }

    @Test
    fun `提案_记忆里已有的内容不再给卡片`() {
        val known = "## 这个库的约定\n- 审阅顺序偏好：先核心后外围\n"
        val r = AgentTools.proposal(
            "memory.remember",
            mapOf("text" to "审阅顺序偏好：先核心后外围"),
            why = "用户又确认了一次",
            nodes = emptyList(),
            knownMemory = known,
        )
        assertTrue("重复记忆应当拒绝（实际：$r）", r is AgentTools.ProposalResult.Bad)
    }

    /* ── 删除 / 移动（S122 补 JNI 之后才有） ── */

    @Test
    fun `删陈述_自己的原话要在确认卡上说清楚`() {
        val n = node("适用范围", listOf("s1" to "归类和打标", "s2" to "格式转换"), kind = SourceKind.USER)
        val r = AgentTools.proposal(
            "stmt.delete", mapOf("title" to "适用范围", "footnoteId" to "s1"), "", listOf(n),
        )
        assertTrue(r is AgentTools.ProposalResult.Ok)
        val p = (r as AgentTools.ProposalResult.Ok).proposal
        assertTrue("必须标明这是用户的话（实际：${p.detail}）", p.detail.contains("你自己的原话"))
        assertTrue("要说清陈述数变化", p.detail.contains("2 → 1"))
    }

    @Test
    fun `删陈述_只剩一条时拒绝_内核也会拒`() {
        val n = node("甲", listOf("s1" to "唯一一条"))
        val r = AgentTools.proposal("stmt.delete", mapOf("title" to "甲", "footnoteId" to "s1"), "", listOf(n))
        assertTrue(r is AgentTools.ProposalResult.Bad)
        assertTrue((r as AgentTools.ProposalResult.Bad).reason.contains("空"))
    }

    @Test
    fun `删陈述_脚注 id 不对时拒绝`() {
        val n = node("甲", listOf("s1" to "一", "s2" to "二"))
        val r = AgentTools.proposal("stmt.delete", mapOf("title" to "甲", "footnoteId" to "s9"), "", listOf(n))
        assertTrue(r is AgentTools.ProposalResult.Bad)
        assertTrue((r as AgentTools.ProposalResult.Bad).reason.contains("s9"))
    }

    @Test
    fun `挪陈述_两边陈述数都要写进影响面`() {
        val a = node("甲", listOf("s1" to "一", "s2" to "二"))
        val b = node("乙", listOf("t1" to "别的"))
        val r = AgentTools.proposal(
            "stmt.move", mapOf("from" to "甲", "footnoteId" to "s1", "to" to "乙"), "", listOf(a, b),
        )
        assertTrue(r is AgentTools.ProposalResult.Ok)
        val p = (r as AgentTools.ProposalResult.Ok).proposal
        assertTrue("源节点变化（实际：${p.detail}）", p.detail.contains("2 → 1"))
        assertTrue("目标节点变化", p.detail.contains("1 → 2"))
    }

    @Test
    fun `挪陈述_同节点或源只剩一条都拒绝`() {
        val a = node("甲", listOf("s1" to "一"))
        val r1 = AgentTools.proposal(
            "stmt.move", mapOf("from" to "甲", "footnoteId" to "s1", "to" to "甲"), "", listOf(a),
        )
        assertTrue(r1 is AgentTools.ProposalResult.Bad)
        val b = node("乙", listOf("t1" to "别的"))
        val r2 = AgentTools.proposal(
            "stmt.move", mapOf("from" to "甲", "footnoteId" to "s1", "to" to "乙"), "", listOf(a, b),
        )
        assertTrue(r2 is AgentTools.ProposalResult.Bad)
    }

    @Test
    fun `删节点_含用户原话时提前拒绝_并给出替代路径`() {
        val n = node("适用范围", listOf("s1" to "我自己的话", "s2" to "另一条"), kind = SourceKind.USER)
        val r = AgentTools.proposal("node.delete", mapOf("title" to "适用范围"), "", listOf(n))
        assertTrue(r is AgentTools.ProposalResult.Bad)
        val msg = (r as AgentTools.ProposalResult.Bad).reason
        assertTrue("要说清为什么（实际：$msg）", msg.contains("你自己的原话"))
        assertTrue("要给替代做法", msg.contains("stmt.move"))
    }

    @Test
    fun `删节点_正常时把入边数量写进影响面`() {
        val target = node("适用范围", listOf("s1" to "一", "s2" to "二"))
        val p1 = node("父", edges = listOf(Edge("Base", "适用范围", noteId = "n1")))
        val p2 = node("另一个", edges = listOf(Edge("Mention", "适用范围", noteId = "n2")))
        val r = AgentTools.proposal("node.delete", mapOf("title" to "适用范围"), "", listOf(target, p1, p2))
        assertTrue(r is AgentTools.ProposalResult.Ok)
        val detail = (r as AgentTools.ProposalResult.Ok).proposal.detail
        assertTrue("要说明会清理 2 条关系（实际：$detail）", detail.contains("2 条关系"))
        assertTrue("要说明不可撤销", detail.contains("不可撤销"))
    }

    @Test
    fun `非只读工具名返回 null_由调用方转提案`() {
        assertNull(AgentTools.runRead("stmt.absorb", emptyMap(), emptyList()))
    }
}

/// S171：Agent 一次拿全孤立节点，避免逐个 node.read 耗尽 6 步。
class AgentBatchAuditTest {
    private fun n(title: String, stmt: String, edges: List<Edge> = emptyList()) = CondenseNode(
        title = title,
        statements = listOf(Statement(stmt, "$title-s1")),
        edges = edges,
    )

    @Test
    fun `audit一次给出孤立节点陈述和全库标题`() {
        val out = AgentTools.runRead(
            "graph.audit", mapOf("scope" to "isolated"),
            listOf(n("甲", "甲使用乙。"), n("乙", "乙是工具。")),
        )
        assertNotNull(out)
        assertTrue("要有甲的陈述：$out", out!!.contains("甲使用乙"))
        assertTrue("要有全库标题：$out", out.contains("全库标题"))
        assertTrue("要有乙的标题：$out", out.contains("乙"))
    }

    @Test
    fun `edges一次列出类型与noteId`() {
        val a = n("甲", "甲使用乙。", listOf(Edge(type = "Use", to = "乙", noteId = "e-1", noteText = "甲使用乙")))
        val out = AgentTools.runRead("graph.edges", emptyMap(), listOf(a, n("乙", "乙是工具。")))
        assertNotNull(out)
        assertTrue("要带类型：$out", out!!.contains("--Use-->"))
        assertTrue("要带 noteId：$out", out.contains("noteId=e-1"))
    }
}

class SystemNoticesTest {
    @Test
    fun `全干净时 noticeSummary 返回 null 且 system_notices 提示无需处理`() {
        val a = CondenseNode(
            title = "甲",
            aliases = listOf("甲别名"),
            statements = listOf(Statement("甲使用乙。", "s1")),
            edges = listOf(Edge("Use", "乙", noteId = "e1")),
        )
        val b = CondenseNode(
            title = "乙",
            aliases = listOf("乙别名"),
            statements = listOf(Statement("乙是工具。", "s2")),
        )
        val goal = AgentTools.GoalCtx(
            GoalsFile(
                goals = listOf(
                    Goal(
                        id = "g1",
                        title = "理解甲乙",
                        created = "2026-11-01T09:00",
                        note = null,
                        items = mapOf(
                            "甲" to listOf("s1", "e1"),
                            "乙" to listOf("s2"),
                        ),
                        legacyNodes = emptyMap(),
                        logCount = 0,
                    ),
                ),
                active = "g1",
            ),
        )
        assertNull(AgentTools.noticeSummary(listOf(a, b), goal))
        val out = AgentTools.runRead("system.notices", emptyMap(), listOf(a, b), goal = goal)
        assertNotNull(out)
        assertTrue(out!!.contains("当前没有待处理系统建议"))
    }

    @Test
    fun `有缺别名_孤立节点_待入目标时_noticeSummary与system_notices准确汇总`() {
        val a = CondenseNode(
            title = "甲",
            aliases = listOf("甲别名"),
            statements = listOf(Statement("甲使用乙。", "s1")),
            edges = listOf(Edge("Use", "乙", noteId = "e1")),
        )
        val b = CondenseNode(
            title = "乙",
            aliases = emptyList(),
            statements = listOf(Statement("乙是工具。", "s2")),
        )
        val c = CondenseNode(
            title = "丙",
            aliases = emptyList(),
            statements = listOf(Statement("丙孤立。", "s3")),
        )
        val goal = AgentTools.GoalCtx(
            GoalsFile(
                goals = listOf(
                    Goal(
                        id = "g1",
                        title = "理解甲乙",
                        created = "2026-11-01T09:00",
                        note = null,
                        items = mapOf("甲" to listOf("s1", "e1")),
                        legacyNodes = emptyMap(),
                        logCount = 0,
                    ),
                ),
                active = "g1",
            ),
        )
        val summary = AgentTools.noticeSummary(listOf(a, b, c), goal)
        assertNotNull(summary)
        assertEquals(2, summary!!.missingAliases)
        assertEquals(2, summary.goalCandidates)
        assertEquals(1, summary.isolatedNodes)
        assertEquals("缺别名 2 · 待入目标 2 · 孤立 1", summary.label)

        val out = AgentTools.runRead("system.notices", emptyMap(), listOf(a, b, c), goal = goal)
        assertNotNull(out)
        assertTrue("要有缺别名提示：$out", out!!.contains("alias.list(full=1)"))
        assertTrue("要有目标候选提示：$out", out.contains("goal.candidates(full=1)"))
        assertTrue("要有孤立节点提示：$out", out.contains("graph.audit(scope=isolated)"))
    }
}
