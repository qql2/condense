package com.qql2.condense.chat

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S251：界面要能说清「这一轮调用了什么 Skill」。
 *
 * 验证三条口径：
 * 1. 工具名能反推出所属 Skill（goal.* → 目标管理，graph.lint → 结构体检…）；
 * 2. 显式引用与工具反推合并去重，顺序稳定按 Skills.all；
 * 3. 思考/格式不是工具，旧会话没有 skills 字段时也能靠 steps 兜底。
 */
class SkillUsageTest {

    private fun step(name: String) = AgentStep(name = name, summary = "演示步骤", result = "ok")

    private fun turn(steps: List<AgentStep> = emptyList(), skills: List<String> = emptyList()) =
        AgentTurn(id = 1, role = "agent", text = "答", steps = steps, skills = skills)

    @Test
    fun `goal 工具反推出目标管理`() {
        val t = turn(
            steps = listOf(
                step("goal.list"),
                step("goal.candidates"),
                step("goal.batch"),
            ),
        )
        assertEquals(listOf("goal"), SkillUsage.of(t))
        assertEquals(listOf("目标管理"), SkillUsage.names(SkillUsage.of(t)))
    }

    @Test
    fun `显式引用与工具反推合并去重且顺序稳定`() {
        val t = turn(
            steps = listOf(step("graph.lint"), step("goal.list"), step("graph.edges")),
            skills = listOf("lint", "dedupe"),
        )
        // Skills.all 的顺序：goal, dedupe, lint, alias, libcopy
        assertEquals(listOf("goal", "dedupe", "lint"), SkillUsage.of(t))
    }

    @Test
    fun `思考和格式步骤不算工具也不产生 Skill`() {
        val t = turn(
            steps = listOf(
                step("思考"),
                step("格式"),
                step("未知工具"),
            ),
        )
        assertTrue(SkillUsage.of(t).isEmpty())
    }

    @Test
    fun `旧会话没有 skills 字段时用步骤兜底`() {
        val t = turn(steps = listOf(step("alias.list"), step("alias.set")))
        assertTrue("旧数据读回来 skills 为空", t.skills.isEmpty())
        assertEquals(listOf("alias"), SkillUsage.of(t))
        assertEquals(listOf("补别名", "gone"), SkillUsage.names(listOf("alias", "gone")))
    }

    @Test
    fun `skills 随回合落盘读回还在`() {
        val root = File.createTempFile("skill-usage", "").let {
            it.delete()
            it.mkdirs()
            it
        }
        try {
            val t = turn(steps = listOf(step("goal.batch")), skills = listOf("goal"))
            val s = AgentSessionFile(id = "s251", title = "补目标", turns = listOf(t))
            assertTrue(AgentSessionStore.save(root, s))
            val back = AgentSessionStore.load(root, "s251")!!
            assertEquals(listOf("goal"), back.turns.single().skills)
            assertEquals(listOf("goal"), SkillUsage.of(back.turns.single()))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `流式可见正文把工具围栏藏在后面`() {
        assertEquals(
            "我先查一下。",
            AgentProtocol.liveVisible("我先查一下。\n```condense\n{\"op\":\"tool\"}"),
        )
        assertEquals(
            "",
            AgentProtocol.liveVisible("```condense\n{\"op\":\"tool\"}"),
        )
        assertEquals(
            "正文还在",
            AgentProtocol.liveVisible("正文还在"),
        )
    }
}
