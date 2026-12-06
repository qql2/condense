package com.qql2.condense.ui

import com.qql2.condense.chat.AgentPending
import com.qql2.condense.chat.AgentProposal
import com.qql2.condense.chat.AgentStep
import com.qql2.condense.chat.AgentTurn
import com.qql2.condense.chat.PendingState
import com.qql2.condense.chat.Quote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 多选导出的两层纯逻辑（S173）：选哪些条、写成什么。
 *
 * 为什么值得单测：导出是**拿去给人看**的产物，排版错了不会有崩溃提醒——
 * 只会让人收到一份看不懂的记录。而这两层都不需要 Android：选择是个 Set，
 * Markdown 是个字符串。
 */
class ChatExportTest {

    private fun turn(id: Long, role: String, text: String) =
        AgentTurn(id = id, role = role, text = text)

    @Test
    fun `只导出被勾选的那几条且保持原顺序`() {
        val all = listOf(
            AgentTurn(id = 1, role = "user", text = "第一句"),
            AgentTurn(id = 2, role = "agent", text = "第二句"),
            AgentTurn(id = 3, role = "user", text = "第三句"),
        )
        val md = ChatExport.markdown("会话", null, all.filter { it.id in setOf(3L, 1L) })
        assertTrue(md.contains("第一句"))
        assertTrue(md.contains("第三句"))
        assertTrue("没勾的那条不该出现", !md.contains("第二句"))
        assertTrue("顺序必须是会话顺序，不是勾选顺序", md.indexOf("第一句") < md.indexOf("第三句"))
    }

    @Test
    fun `标题 来源 条数 时间都在头部`() {
        val md = ChatExport.markdown("三层交换机的坑", "节点 · 三层交换机", listOf(turn(1, "user", "x")))
        assertTrue(md.startsWith("# 三层交换机的坑"))
        assertTrue(md.contains("- 来源：节点 · 三层交换机"))
        assertTrue(md.contains("- 条数：1"))
        assertTrue(md.contains("- 导出："))
    }

    @Test
    fun `标题空时给默认名 来源空时不留空行`() {
        val md = ChatExport.markdown("   ", "", listOf(turn(1, "user", "x")))
        assertTrue(md.startsWith("# 对话记录"))
        assertTrue(!md.contains("- 来源："))
    }

    @Test
    fun `引用 工具次数 提案状态都写进记录`() {
        val t = AgentTurn(
            id = 1,
            role = "agent",
            text = "改好了",
            quotes = listOf(Quote(kind = "node", node = "根", label = "适用范围")),
            steps = listOf(
                AgentStep(name = "思考", summary = "想一想"),
                AgentStep(name = "graph.search", summary = "搜"),
            ),
            pendings = listOf(
                AgentPending(
                    proposal = AgentProposal(headline = "把 A 并进 B"),
                    state = PendingState.DONE,
                    result = "ok",
                ),
            ),
            plan = true,
        )
        val md = ChatExport.markdown("会话", null, listOf(t))
        assertTrue(md.contains("> 引用：适用范围"))
        assertTrue(md.contains("- 工具 1 次：graph.search"))
        assertTrue("思考不算工具", !md.contains("工具 2 次"))
        assertTrue(md.contains("- 提案：把 A 并进 B（已执行）"))
        assertTrue(md.contains("这一轮是方案，未执行"))
    }

    @Test
    fun `文件名可读且带时间戳 不同时间不重名`() {
        val a = ChatExport.fileName("三层交换机 / 端口镜像", at = 1_000_000_000_000L)
        val b = ChatExport.fileName("三层交换机 / 端口镜像", at = 1_060_000_000_000L)
        assertTrue("中文前缀要留着", a.startsWith("三层交换机-端口镜像"))
        assertTrue("必须是 .md", a.endsWith(".md"))
        assertTrue("时间戳不同 → 文件名不同", a != b)
        assertTrue("标题空也要有可读前缀", ChatExport.fileName("", 0L).startsWith("对话-"))
    }
}
