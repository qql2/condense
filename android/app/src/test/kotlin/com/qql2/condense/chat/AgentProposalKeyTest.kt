package com.qql2.condense.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * 提案去重的身份口径（S177）。
 *
 * 这层不测「模型怎么写」，只测一条判据：**同一条陈述的两种措辞是不是同一件事**。
 * 真机复现过两卡并列（标题都是「融合…的 1 条陈述」），根因就是旧键把 text 算了进去。
 */
class AgentProposalKeyTest {

    private fun absorb(text: String, ids: String, node: String = "测试节点") =
        AgentProposal(
            op = "stmt.absorb",
            title = node,
            headline = "融合「$node」的 1 条陈述",
            args = mapOf("title" to node, "text" to text, "absorbs" to ids),
        )

    @Test
    fun `同一条陈述换措辞 是同一张卡`() {
        val a = absorb("这是第一条用于测试的陈述。", "t1")
        val b = absorb("第一条测试陈述，用于验证基本功能。", "t1")
        assertEquals(AgentProposalKey.of(a), AgentProposalKey.of(b))
    }

    @Test
    fun `融合 id 的书写形式与顺序不影响身份`() {
        val a = absorb("x", "t2\nt1")
        val b = absorb("x", "t1,t2")
        assertEquals(AgentProposalKey.of(a), AgentProposalKey.of(b))
    }

    @Test
    fun `融合范围不同 不是同一件事`() {
        assertNotEquals(
            AgentProposalKey.of(absorb("x", "t1")),
            AgentProposalKey.of(absorb("x", "t1\nt2")),
        )
    }

    @Test
    fun `不同节点上的同名动作互不影响`() {
        assertNotEquals(
            AgentProposalKey.of(absorb("x", "t1", node = "A")),
            AgentProposalKey.of(absorb("x", "t1", node = "B")),
        )
    }

    @Test
    fun `加关系只认起点和终点 类型与说明换了还是同一条`() {
        fun add(type: String, note: String) = AgentProposal(
            op = "edge.add",
            title = "A",
            args = mapOf("from" to "A", "to" to "B", "type" to type, "note" to note),
        )
        assertEquals(AgentProposalKey.of(add("Child", "说明一")), AgentProposalKey.of(add("Base", "说明二")))
        assertNotEquals(AgentProposalKey.of(add("Child", "")), AgentProposalKey.of(
            add("Child", "").copy(args = mapOf("from" to "A", "to" to "C", "type" to "Child", "note" to "")),
        ))
    }

    @Test
    fun `改关系按 noteId 认 改类型改说明都是同一条`() {
        fun edit(type: String, note: String) = AgentProposal(
            op = "edge.edit",
            title = "A",
            args = mapOf("from" to "A", "noteId" to "n1", "type" to type, "note" to note),
        )
        assertEquals(AgentProposalKey.of(edit("Child", "x")), AgentProposalKey.of(edit("Base", "y")))
        assertNotEquals(
            AgentProposalKey.of(edit("Child", "x")),
            AgentProposalKey.of(
                edit("Child", "x").copy(args = mapOf("from" to "A", "noteId" to "n2")),
            ),
        )
    }

    @Test
    fun `删陈述按脚注 id 认`() {
        fun del(id: String) = AgentProposal(
            op = "stmt.delete",
            title = "A",
            args = mapOf("title" to "A", "footnoteId" to id),
        )
        assertEquals(AgentProposalKey.of(del("t1")), AgentProposalKey.of(del("t1")))
        assertNotEquals(AgentProposalKey.of(del("t1")), AgentProposalKey.of(del("t2")))
    }

    @Test
    fun `记忆的空白差异算同一条 内容不同就是两条`() {
        fun mem(text: String) = AgentProposal(
            op = "memory.remember",
            title = "记忆",
            args = mapOf("text" to text, "section" to "约定"),
        )
        assertEquals(AgentProposalKey.of(mem("父子粒度：清单留在子节点")), AgentProposalKey.of(mem("父子粒度：清单留在子节点 \n")))
        assertNotEquals(AgentProposalKey.of(mem("约定 A")), AgentProposalKey.of(mem("约定 B")))
    }
}
