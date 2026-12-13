package com.qql2.condense.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 别名质量口径（S203）：质检台与 Agent 必须数出同一个结果。 */
class AliasCoverageTest {

    private fun node(title: String, vararg aliases: String) =
        CondenseNode(title = title, aliases = aliases.toList())

    @Test
    fun `有任何非空别名就算覆盖`() {
        val s = AliasCoverage.of(
            listOf(
                node("甲", "甲A"),
                node("乙", ""),
                node("丙"),
            ),
        )
        assertEquals(3, s.total)
        assertEquals(1, s.covered)
        assertEquals(listOf("丙", "乙"), s.missing)
    }

    @Test
    fun `空标题不算节点也不进缺口`() {
        val s = AliasCoverage.of(listOf(node(""), node("甲")))
        assertEquals(1, s.total)
        assertEquals(listOf("甲"), s.missing)
    }

    @Test
    fun `已覆盖的节点不进缺口清单`() {
        // S204：质检台只显示缺口，已有 alias 的节点一律不出现在清单里
        val s = AliasCoverage.of(listOf(node("甲", "甲A"), node("乙")))
        assertEquals(listOf("乙"), s.missing)
    }

    @Test
    fun `带上 Agent 的任务写清入口_全量口径`() {
        val task = AliasCoverage.agentTask(12)
        assertTrue("要指向 alias.list(full=1)（实际：$task）", task.contains("alias.list(full=1)"))
        assertTrue("要报总数（实际：$task）", task.contains("12 个全部补完"))
        assertTrue("要写别名口径", task.contains("至少 2 个字"))
    }

    @Test
    fun `不分批_任务里不写死批次上限`() {
        // S204：批次由 Agent 的 REACT 循环自己拆，提示词不再限制「前 20 个」
        listOf(12, 40, 200).forEach { n ->
            val task = AliasCoverage.agentTask(n)
            assertTrue("$n 个不该出现「前 20 个」（实际：$task）", !task.contains("前 20 个"))
            assertTrue("$n 个也要报总数（实际：$task）", task.contains("$n 个全部补完"))
            assertTrue("$n 个要说明可以自己分批（实际：$task）", task.contains("按你自己的节奏分批做"))
        }
    }
    @Test
    fun `一键补全说明会自动写入_普通任务不说`() {
        // S238：这句话是「不用人工干预」的口头承诺，只有真会自动写的时候才能出现。
        val auto = AliasCoverage.agentTask(9, auto = true)
        assertTrue("要说明自动写入（实际：$auto）", auto.contains("不用等我确认"))
        assertTrue("普通任务不能这么写（实际：${AliasCoverage.agentTask(9)}）",
            !AliasCoverage.agentTask(9).contains("不用等我确认"))
    }

    @Test
    fun `任务要求补完一批再读下一批`() {
        val task = AliasCoverage.agentTask(219)
        assertTrue("要写清分批上限（实际：$task）", task.contains("一批最多 60 个"))
        assertTrue("要让它补完再读一次（实际：$task）", task.contains("再调一次 alias.list(full=1)"))
        assertTrue("仍要报总数（实际：$task）", task.contains("219 个全部补完"))
    }
}
