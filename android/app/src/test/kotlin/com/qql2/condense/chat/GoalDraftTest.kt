package com.qql2.condense.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** AI 起草目标的输出解析（S71）。模型很爱裹围栏、爱加解释，这里就是那层容错。 */
class GoalDraftTest {

    @Test
    fun `标准 JSON`() {
        val g = GoalDraft.parse("""{"title":"渲染管线","cores":["A","B"]}""")!!
        assertEquals("渲染管线", g.title)
        assertEquals(listOf("A", "B"), g.cores)
    }

    @Test
    fun `裹了 json 围栏`() {
        val raw = """
            好的，我挑这些：
            ```json
            {"title":"手部追踪","cores":["XREAL SDK 的 Hand Tracking"]}
            ```
        """.trimIndent()
        val g = GoalDraft.parse(raw)!!
        assertEquals("手部追踪", g.title)
        assertEquals(1, g.cores.size)
    }

    @Test
    fun `前后带解释文字也能截出 JSON`() {
        val raw = """我挑了 2 个：{"title":"ADB","cores":["无线连接","日志"]} 就这样。"""
        val g = GoalDraft.parse(raw)!!
        assertEquals("ADB", g.title)
        assertEquals(2, g.cores.size)
    }

    @Test
    fun `缺 cores 或 title 视为失败`() {
        assertNull(GoalDraft.parse("""{"title":"只有名字"}"""))
        assertNull(GoalDraft.parse("""{"cores":["A"]}"""))
        assertNull(GoalDraft.parse("""{"title":"","cores":["A"]}"""))
        assertNull(GoalDraft.parse("完全不是 JSON"))
    }

    @Test
    fun `cores 里的空串被丢掉`() {
        val g = GoalDraft.parse("""{"title":"T","cores":["A","","  ","B"]}""")!!
        assertEquals(listOf("A", "B"), g.cores)
    }
}
