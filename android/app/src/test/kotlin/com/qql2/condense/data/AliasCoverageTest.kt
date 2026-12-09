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
    fun `样本只给前几条_别名用顿号连起来`() {
        val s = AliasCoverage.of(
            // 标题用 a/b/c 开头：样本按标题排序，用汉字时 Unicode 顺序不是阅读顺序
            listOf(node("a甲", "A1", "A2"), node("b乙", "B1"), node("c丙", "C1")),
            sampleLimit = 2,
        )
        assertEquals(2, s.samples.size)
        // 样本按标题排序，别假设插入顺序
        assertEquals("a甲" to "A1、A2", s.samples[0])
        assertEquals("b乙", s.samples[1].first)
        assertTrue("只取前 2 条（实际：${s.samples.map { it.first }}）",
            s.samples.none { it.first == "c丙" })
    }

    @Test
    fun `空标题不算节点也不进缺口`() {
        val s = AliasCoverage.of(listOf(node(""), node("甲")))
        assertEquals(1, s.total)
        assertEquals(listOf("甲"), s.missing)
    }

    @Test
    fun `带上 Agent 的任务写清入口_批量上限与口径`() {
        val task = AliasCoverage.agentTask(12)
        assertTrue("要指向 alias.list(full=1)（实际：$task）", task.contains("alias.list(full=1)"))
        assertTrue("要写先处理前 20 个", task.contains("前 20 个"))
        assertTrue("要报总数（实际：$task）", task.contains("一共缺 12 个"))
        assertTrue("要写别名口径", task.contains("至少 2 个字"))
    }

    @Test
    fun `缺口超过一批时不写具体总数_免得和清单对不上`() {
        val task = AliasCoverage.agentTask(40)
        assertTrue("40 个不该说「一共缺 40 个」还只做 20", !task.contains("一共缺"))
    }
}
