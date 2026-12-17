package com.qql2.condense.ui

import com.qql2.condense.chat.AgentChatRuntime
import com.qql2.condense.chat.AgentRunner
import com.qql2.condense.chat.AgentSessionFile
import com.qql2.condense.chat.AgentTurn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S258：顶栏去掉并行会话条、并行状态进会话列表。
 *
 * 两条不依赖真机的底线：
 * 1. 状态文案只从运行登记表 + 心跳算（活跃 / 心跳停 / 已完成 / 已停止 / 出错）；
 * 2. 会话列表要把内存里正在跑、还没落盘的那段也列出来，并且内存内容盖过磁盘旧副本。
 */
class SessionStatusTest {

    private fun rec(
        state: String,
        lastEventAt: Long = 1_000_000L,
        session: String = "s1",
        startedAt: Long = 1_000_000L,
    ) = AgentRunner.RunRecord(
        owner = "Agent:$session",
        session = session,
        startedAt = startedAt,
        lastEventAt = lastEventAt,
        state = state,
    )

    @Test
    fun `没有登记记录的普通历史会话不硬加状态`() {
        assertNull(sessionBadge(null, now = 1_000_000L))
    }

    @Test
    fun `运行中按真实心跳秒数显示活跃`() {
        val b = sessionBadge(rec("running", lastEventAt = 1_000_000L), now = 1_003_000L)!!
        assertEquals("活跃 · 3s", b.label)
        assertEquals(RunTone.LIVE, b.tone)
    }

    @Test
    fun `心跳超过 90 秒改成心跳停并变成警告色`() {
        val b = sessionBadge(rec("running", lastEventAt = 1_000_000L), now = 1_095_000L)!!
        assertEquals("心跳停 95s", b.label)
        assertEquals(RunTone.WARN, b.tone)
    }

    @Test
    fun `90 秒整是分界点`() {
        assertEquals(RunTone.LIVE, sessionBadge(rec("running"), now = 1_089_999L)!!.tone)
        assertEquals(RunTone.WARN, sessionBadge(rec("running"), now = 1_090_000L)!!.tone)
    }

    @Test
    fun `时钟偏差不会显示负秒数`() {
        val b = sessionBadge(rec("running", lastEventAt = 1_005_000L), now = 1_000_000L)!!
        assertEquals("活跃 · 0s", b.label)
    }

    @Test
    fun `结束态各自有文案和语气`() {
        assertEquals(RunBadge("已完成", RunTone.MUTED), sessionBadge(rec("done"), 1_000_000L))
        assertEquals(RunBadge("已停止", RunTone.MUTED), sessionBadge(rec("stopped"), 1_000_000L))
        assertEquals(RunBadge("出错", RunTone.ERROR), sessionBadge(rec("error"), 1_000_000L))
        assertNull(sessionBadge(rec("unknown"), 1_000_000L))
    }

    @Test
    fun `会话列表合并磁盘与内存——正在跑还没落盘的那段排最上面`() {
        val disk = listOf(
            AgentSessionFile(id = "old", title = "磁盘旧会话", updatedAt = 500, turns = listOf(AgentTurn(1, "user", "旧"))),
        )
        val live = AgentChatRuntime("live", 2000L).apply {
            turns.value = listOf(AgentTurn(1, "user", "正在跑的新会话"))
            busy.value = true
        }
        val rows = effectiveSessions(disk, listOf(live), activeId = "live")
        assertEquals(listOf("live", "old"), rows.map { it.id })
        assertEquals("正在跑的新会话", rows[0].title)
        assertTrue(rows[0].turns.isNotEmpty())
    }

    @Test
    fun `内存里的会话内容盖过磁盘旧副本`() {
        val disk = listOf(
            AgentSessionFile(
                id = "s1",
                title = "旧标题",
                updatedAt = 777,
                summary = "",
                turns = listOf(AgentTurn(1, "user", "旧的一轮")),
            ),
        )
        val rt = AgentChatRuntime("s1", 100L).apply {
            sessionTitle.value = "改过的标题"
            summary.value = "新摘要"
            turns.value = listOf(
                AgentTurn(1, "user", "旧的一轮"),
                AgentTurn(2, "agent", "新回复"),
            )
        }
        val rows = effectiveSessions(disk, listOf(rt), activeId = "s1")
        assertEquals(1, rows.size)
        assertEquals("改过的标题", rows[0].title)
        assertEquals("新摘要", rows[0].summary)
        assertEquals(2, rows[0].turns.size)
        // 磁盘上的时间元信息保留（列表排序/显示用）
        assertEquals(777L, rows[0].updatedAt)
    }

    @Test
    fun `空白新会话只有当前选中时才进列表，后台空壳不显示`() {
        val emptyActive = AgentChatRuntime("new", 900L)
        val emptyBackground = AgentChatRuntime("ghost", 800L)
        val rows = effectiveSessions(emptyList(), listOf(emptyActive, emptyBackground), activeId = "new")
        assertEquals(listOf("new"), rows.map { it.id })
        assertEquals("新会话", rows[0].title)
    }

    @Test
    fun `后台空闲的历史内存段不重复也不丢磁盘行`() {
        val disk = listOf(AgentSessionFile(id = "a", title = "A", updatedAt = 10))
        val rt = AgentChatRuntime("a", 1L) // 内存空壳，磁盘有正文
        val rows = effectiveSessions(disk, listOf(rt), activeId = "")
        assertEquals(1, rows.size)
        assertEquals("A", rows[0].title)
    }
}
