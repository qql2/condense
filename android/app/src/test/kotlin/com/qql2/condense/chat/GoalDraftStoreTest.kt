package com.qql2.condense.chat

import com.qql2.condense.test.TestDirs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import java.io.File

/**
 * 细粒度起草的断点（S159）。
 *
 * 锁的是「钱不能白花」：一批几十秒、一次起草几十批，断点坏了等于每次中断都从头再来。
 * 所以这里测的不是"能不能存"，是**坏了也不能把好数据读成坏数据**：
 * 文件损坏、核心集变了、同名不同批——每种都要有明确结论。
 */
class GoalDraftStoreTest {

    private fun tmp(): File =
        File(System.getProperty("java.io.tmpdir"), "condense-cp-${System.nanoTime()}").apply { mkdirs() }

    private fun cp(
        title: String = "医保差异",
        cores: List<String> = listOf("甲", "乙", "丙"),
        picks: Map<String, List<String>> = mapOf("甲" to listOf("甲-s1")),
        done: List<Int> = listOf(0),
        goalId: String = "",
    ) = DraftCheckpoint(
        // 全用具名参数：S194 在 title 之后插了 goalId，位置参数会把整个断点错位。
        title = title,
        goalId = goalId,
        cores = cores,
        picks = picks,
        done = done,
        at = 1_700_000_000_000,
    )

    @Test
    fun `往返_存进去读出来一模一样`() {
        val dir = tmp()
        val c = cp()
        GoalDraftStore.save(dir, c)
        val back = GoalDraftStore.load(dir)
        assertEquals(c, back)
    }

    @Test
    fun `没存过时返回 null_不是空对象`() {
        assertNull(GoalDraftStore.load(tmp()))
    }

    @Test
    fun `文件坏了返回 null_不抛异常`() {
        val dir = tmp()
        GoalDraftStore.file(dir).writeText("{ 这不是 JSON")
        assertNull("断点坏了只是丢断点，不能让面板炸", GoalDraftStore.load(dir))
    }

    @Test
    fun `清掉之后读不到`() {
        // S268：本机文件系统会"删了返回成功、文件还在"（同步盘+过滤驱动），这条断言在这类机器上必假红，跳过而不是赖代码
        Assume.assumeTrue("本机删除不可靠，跳过", TestDirs.canDeleteFiles)
        val dir = tmp()
        GoalDraftStore.save(dir, cp())
        GoalDraftStore.clear(dir)
        assertNull(GoalDraftStore.load(dir))
    }

    @Test
    fun `同一件活_标题和核心集都一致才算`() {
        val c = cp()
        assertTrue(c.isSameWork("医保差异", listOf("甲", "乙", "丙")))
        assertFalse("换了描述就是新活", c.isSameWork("别的目标", listOf("甲", "乙", "丙")))
        assertFalse("核心集变了批号就对不上", c.isSameWork("医保差异", listOf("甲", "乙")))
    }

    @Test
    fun `剩余批_只跑没完成的`() {
        val c = cp(done = listOf(0, 2))
        // 总共 5 批 → 还剩 1、3、4
        assertEquals(listOf(1, 3, 4), c.remaining(5))
        assertEquals("全跑完时没有剩余", emptyList<Int>(), cp(done = listOf(0, 1, 2)).remaining(3))
    }

    @Test
    fun `重复保存是覆盖_不留 tmp 也不丢内容`() {
        // 早先实现是「删原文件 → rename」，删完被杀就两个文件都没有。
        // 这条用例锁住「原子覆盖」：写第二次之后，读到的必须是第二次的内容，
        // 目录里也不该残留 tmp。
        val dir = tmp()
        GoalDraftStore.save(dir, cp(done = listOf(0)))
        GoalDraftStore.save(dir, cp(done = listOf(0, 1)))
        assertEquals(listOf(0, 1), GoalDraftStore.load(dir)?.done)
        val leftovers = dir.listFiles()?.map { it.name }.orEmpty()
        assertTrue("不该留临时文件（实际：$leftovers）", leftovers.none { it.endsWith(".tmp") })
    }

    @Test
    fun `核心集顺序变了也算不同活_因为批号会错位`() {
        val c = cp(cores = listOf("甲", "乙", "丙"))
        assertFalse(c.isSameWork("医保差异", listOf("丙", "乙", "甲")))
    }

    @Test
    fun `补目标的断点_按目标加节点清单比对`() {
        // S194：补目标也能细到条目。断点必须区分「给哪个目标补」——
        // 混着用会把 A 目标挑出来的条目写进 B。
        val c = cp(goalId = "g1", cores = listOf("甲", "乙"))
        assertTrue(c.isSameWorkFor("g1", listOf("甲", "乙")))
        assertFalse("换了目标就不是同一次活", c.isSameWorkFor("g2", listOf("甲", "乙")))
        assertFalse("勾选变了也不算", c.isSameWorkFor("g1", listOf("甲")))
        assertFalse("没标 goalId 的起草断点不能被补目标认领", cp(goalId = "").isSameWorkFor("g1", listOf("甲", "乙", "丙")))
    }
}
