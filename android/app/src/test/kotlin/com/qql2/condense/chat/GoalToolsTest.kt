package com.qql2.condense.chat

import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.Goal
import com.qql2.condense.data.GoalsFile
import com.qql2.condense.data.NodeStatus
import com.qql2.condense.data.Statement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 目标面工具（S199）。
 *
 * 锁三件会**静默出错**的事：
 * 1. 候选清单被塞进上下文——数量级上百行，模型还只能靠逐字复述标题点名，
 *    错一个字就匹配失败；这条一旦回退，对话会变慢变贵还更容易出错。
 * 2. 目标边界判错——已在目标里的反复建议、不在的让用户移出，都是让确认卡失去意义。
 * 3. goalId 没在提案里定死——执行时再读盘，就可能出现"卡上写 A 目标、写进 B 目标"。
 */
class GoalToolsTest {

    private fun node(title: String, stmts: Int) = CondenseNode(
        title = title,
        status = NodeStatus.FORMAL,
        statements = (1..stmts).map { Statement("$title 的第 $it 条", "$title-s$it") },
        footnotes = emptyList(),
    )

    private fun goal(
        id: String,
        title: String,
        items: Map<String, List<String>>,
        excludedNodes: List<String> = emptyList(),
        excludedItems: Map<String, List<String>> = emptyMap(),
    ) = Goal(id = id, title = title, created = "2026-11-01T09:00", note = null,
        items = items, legacyNodes = emptyMap(), logCount = 0,
        excludedNodes = excludedNodes, excludedItems = excludedItems)

    private fun ctx(
        goals: List<Goal>,
        active: String?,
        candidates: (String) -> AgentTools.CandidateStat? = { null },
    ) = AgentTools.GoalCtx(GoalsFile(goals, active), candidates)

    @Test
    fun `目标清单报当前目标与已覆盖节点_模型据此判边界`() {
        val c = ctx(
            listOf(
                goal("g1", "QA目标", mapOf("甲" to listOf("甲-s1"), "乙" to listOf("乙-s1"))),
                goal("g2", "别的目标", mapOf("丙" to listOf("丙-s1"))),
            ),
            "g1",
        )
        val out = AgentTools.runRead("goal.list", emptyMap(), emptyList(), c)!!
        assertTrue("要标出哪个是当前（实际：$out）", out.contains("QA目标（当前）"))
        assertTrue("要报覆盖的节点标题", out.contains("甲") && out.contains("乙"))
        assertTrue("要报规模", out.contains("2 个节点"))
        assertTrue("别的目标也要在列表里", out.contains("别的目标"))
    }

    @Test
    fun `候选只给数量_不给清单`() {
        val c = ctx(listOf(goal("g1", "QA目标", emptyMap())), "g1") {
            AgentTools.CandidateStat(total = 49, fresh = 34, truncated = false)
        }
        val out = AgentTools.runRead("goal.candidates", emptyMap(), emptyList(), c)!!
        assertTrue("要报总数（实际：$out）", out.contains("49"))
        assertTrue("要报新摄入", out.contains("34"))
        assertTrue("要把人引到面板勾选", out.contains("补齐已有目标"))
        // 真机踩过：模型拿到「还差 1 个」就自己编「就是刚才移出的那个」，用户读到错解释
        assertTrue("必须禁止模型猜是哪些节点（实际：$out）", out.contains("不要猜"))
        // 49 这个数的来源是内核候选，工具不该自己编清单
        assertTrue("不许把候选标题塞进上下文", !out.contains("专利"))
    }

    @Test
    fun `候选拿不到时照实说_不编数字`() {
        val c = ctx(listOf(goal("g1", "QA目标", emptyMap())), "g1") { null }
        val out = AgentTools.runRead("goal.candidates", emptyMap(), emptyList(), c)!!
        assertTrue("实际：$out", out.contains("拉不到"))
        assertTrue("不能凭空给候选数", !out.contains("0 个候选"))
    }

    @Test
    fun `已在目标里的不再建议加入_不在目标的不能建议移出`() {
        val nodes = listOf(node("甲", 2), node("丙", 3))
        val c = ctx(listOf(goal("g1", "QA目标", mapOf("甲" to listOf("甲-s1")))), "g1")

        val dup = AgentTools.proposal("goal.add", mapOf("title" to "甲"), "", nodes, c)
        assertTrue("实际：$dup", dup is AgentTools.ProposalResult.Bad)

        val absent = AgentTools.proposal("goal.remove", mapOf("title" to "丙"), "", nodes, c)
        assertTrue("实际：$absent", absent is AgentTools.ProposalResult.Bad)
    }

    @Test
    fun `加节点提案把目标 id 定死_执行时不再读盘`() {
        val nodes = listOf(node("丙", 3))
        val c = ctx(listOf(goal("g1", "QA目标", emptyMap())), "g1")
        val ok = AgentTools.proposal("goal.add", mapOf("title" to "丙"), "考纲里有", nodes, c)
        val p = (ok as AgentTools.ProposalResult.Ok).proposal
        assertEquals("g1", p.args["goalId"])
        assertTrue("标题要能看出加进哪个目标（实际：${p.headline}）", p.headline.contains("QA目标"))
        assertTrue("确认前要告诉用户多几条进队列（实际：${p.detail}）", p.detail.contains("3 条"))
    }

    @Test
    fun `移出提案说明会进排除列表`() {
        val nodes = listOf(node("甲", 2))
        val c = ctx(listOf(goal("g1", "QA目标", mapOf("甲" to listOf("甲-s1")))), "g1")
        val ok = AgentTools.proposal("goal.remove", mapOf("title" to "甲"), "", nodes, c)
        val p = (ok as AgentTools.ProposalResult.Ok).proposal
        assertEquals("g1", p.args["goalId"])
        assertTrue("后果要说清（实际：${p.detail}）", p.detail.contains("排除列表"))
    }

    @Test
    fun `没有激活目标时所有目标工具都拒`() {
        val nodes = listOf(node("丙", 1))
        val c = ctx(listOf(goal("g1", "QA目标", emptyMap())), active = null)
        assertTrue(AgentTools.proposal("goal.add", mapOf("title" to "丙"), "", nodes, c)
            is AgentTools.ProposalResult.Bad)
        assertTrue(AgentTools.runRead("goal.candidates", emptyMap(), emptyList(), c)!!
            .contains("没有激活"))
    }

    @Test
    fun `工具目录里写清了禁止替用户挑候选`() {
        val cat = AgentTools.catalog()
        assertTrue(cat.contains("goal.add") && cat.contains("goal.candidates"))
        assertTrue("要点明候选不进上下文（实际不含这句）", cat.contains("候选清单不会进你的上下文"))
        // S200：目录要把人指向那枚一键按钮，否则模型只会说「去面板里找」
        assertTrue("要提到补齐目标按钮（实际：$cat）", cat.contains("「补齐目标」按钮"))
    }

    @Test
    fun `目标清单报用户移出过的节点与条目`() {
        val c = ctx(
            listOf(
                goal(
                    "g1", "QA目标", mapOf("甲" to listOf("甲-s1")),
                    excludedNodes = listOf("专利入门", "乙"),
                    excludedItems = mapOf("甲" to listOf("甲-s2", "甲-s3")),
                ),
            ),
            "g1",
        )
        val out = AgentTools.runRead("goal.list", emptyMap(), emptyList(), c)!!
        assertTrue("要名单（实际：$out）", out.contains("专利入门") && out.contains("乙"))
        assertTrue("要报条目数（实际：$out）", out.contains("2 条"))
        // 关键：模型不知道这是用户否决的，就会把刚移出的节点当「还差的候选」再建议一次
        assertTrue("要禁止主动加回（实际：$out）", out.contains("不要建议把它们加回来"))
        assertTrue("用户点名要加时仍允许（实际：$out）", out.contains("除非用户这一轮点名"))
    }

    @Test
    fun `没有排除表时不出现那一段噪音`() {
        val c = ctx(listOf(goal("g1", "QA目标", mapOf("甲" to listOf("甲-s1")))), "g1")
        val out = AgentTools.runRead("goal.list", emptyMap(), emptyList(), c)!!
        assertTrue("空排除表不该写「移出过 0 个」（实际：$out）", !out.contains("移出过"))
    }
}
