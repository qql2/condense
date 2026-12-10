package com.qql2.condense.chat

import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.Edge
import com.qql2.condense.data.Goal
import com.qql2.condense.data.GoalsFile
import com.qql2.condense.data.NodeStatus
import com.qql2.condense.data.Statement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 条目级目标（S208）：AI 要能和面板一样细到「这条陈述 / 这条关系」。
 *
 * 锁三件事：
 * 1. 条目 id 必须在工具返回里——模型拿不到 id 就只能按节点整块加，粒度又退回节点级；
 * 2. 解析器不能和 `goal.batch` 抢分隔符——两处都用竖线，但含义相反；
 * 3. 提案要能一次带多个节点，且「一条都改不了」必须说清为什么（不能让模型以为成了）。
 */
class GoalItemsTest {

    private val 甲 = CondenseNode(
        title = "甲",
        status = NodeStatus.FORMAL,
        statements = listOf(
            Statement("甲的第一句陈述，讲的是定义", "甲-s1"),
            Statement("甲的第二句陈述，讲的是适用范围", "甲-s2"),
        ),
        edges = listOf(Edge(type = "Use", to = "乙", noteId = "甲-e1", noteText = "用乙来做甲")),
    )

    private fun goal(items: Map<String, List<String>>, excludedItems: Map<String, List<String>> = emptyMap()) =
        Goal(
            id = "g1", title = "QA目标", created = "2026-11-01T09:00", note = null,
            items = items, legacyNodes = emptyMap(), logCount = 0,
            excludedItems = excludedItems,
        )

    private fun ctx(g: Goal) = AgentTools.GoalCtx(GoalsFile(listOf(g), "g1"), { null })

    @Test
    fun `条目清单带 id 并标出在不在目标里`() {
        val c = ctx(goal(mapOf("甲" to listOf("甲-s1"))))
        val out = AgentTools.runRead("goal.items", mapOf("title" to "甲"), listOf(甲), c)!!

        assertTrue("要给出陈述 id（实际：$out）", out.contains("甲-s1"))
        assertTrue("要给出关系 id", out.contains("甲-e1"))
        assertTrue("要在/不在分开标", out.contains("[在]") && out.contains("[不在]"))
        assertTrue("要点明已有几条", out.contains("已有 1 条"))
        // 关系行要能看出是关系，不然模型会把 e1 当陈述
        assertTrue("关系要有类型与目标", out.contains("关系 Use→乙"))
    }

    @Test
    fun `节点不存在时不编造条目`() {
        val c = ctx(goal(emptyMap()))
        val out = AgentTools.runRead("goal.items", mapOf("title" to "丙"), listOf(甲), c)!!
        assertTrue(out.contains("没有「丙」"))
    }

    @Test
    fun `挑选串解析标题与条目_条目分隔符不与标题串冲突`() {
        val picks = AgentTools.parseItemPicks("甲|甲-s1、甲-s2\n乙 | 乙-e1,乙-e2")
        assertEquals(2, picks.size)
        assertEquals("甲", picks[0].first)
        assertEquals(listOf("甲-s1", "甲-s2"), picks[0].second)
        assertEquals(listOf("乙-e1", "乙-e2"), picks[1].second)
        // 没有竖线的行不是有效挑选，不能被当成「标题里有顿号」
        assertTrue(AgentTools.parseItemPicks("甲-s1、甲-s2").isEmpty())
    }

    @Test
    fun `提案一次能带多个节点的条目`() {
        val 乙 = CondenseNode(
            title = "乙", status = NodeStatus.FORMAL,
            statements = listOf(Statement("乙的一句", "乙-s1")),
        )
        val c = ctx(goal(emptyMap()))
        val r = AgentTools.proposal(
            "goal.items.add",
            mapOf("entries" to "甲|甲-s1、甲-e1\n乙|乙-s1"),
            "用户要细到陈述",
            listOf(甲, 乙),
            c,
        )
        assertTrue("要出提案（实际：$r）", r is AgentTools.ProposalResult.Ok)
        val p = (r as AgentTools.ProposalResult.Ok).proposal
        assertEquals("加 3 条", true, p.headline.contains("3 条"))
        assertTrue("两个节点都要在卡上", p.headline.contains("2 个节点"))
        assertEquals("add", p.args["mode"])
        assertTrue("唯一条目要在 args 里", p.args["picks"]!!.contains("甲-s1"))
    }

    @Test
    fun `已在目标里的条目跳过并说明_一条不剩就拒`() {
        val c = ctx(goal(mapOf("甲" to listOf("甲-s1"))))
        val r = AgentTools.proposal(
            "goal.items.add",
            mapOf("entries" to "甲|甲-s1"),
            "",
            listOf(甲),
            c,
        )
        assertTrue(r is AgentTools.ProposalResult.Bad)
        assertTrue((r as AgentTools.ProposalResult.Bad).reason.contains("本来就这样"))
    }

    @Test
    fun `用户移出过的条目不会被 AI 悄悄塞回来`() {
        val c = ctx(goal(emptyMap(), excludedItems = mapOf("甲" to listOf("甲-s2"))))
        val r = AgentTools.proposal(
            "goal.items.add",
            mapOf("entries" to "甲|甲-s2"),
            "",
            listOf(甲),
            c,
        )
        assertFalse("进排除列表的条目加不回来", r is AgentTools.ProposalResult.Ok)
        assertTrue((r as AgentTools.ProposalResult.Bad).reason.contains("用户移出过"))
    }
}
