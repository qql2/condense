package com.qql2.condense.chat

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * 一炉对话的状态搬出组合之后（S207）的三条底线。
 *
 * 锁的事都是「切页/换库时会静默丢掉用户资产」那种：
 * 1. 同一个库切页回来**不许**清——清了就是用户说的「对话自己结束了」；
 * 2. 换了库**必须**清——不然 A 库的对话会被带进 B 库的上下文里继续；
 * 3. 跑完必须能落盘——人不在这一页时界面里的防抖保存是停的。
 */
class AgentChatTest {

    private fun root(): File = File.createTempFile("agent-chat", "").let {
        it.delete()
        it.mkdirs()
        it
    }

    private val a = "/tmp/lib-a"
    private val b = "/tmp/lib-b"

    @Before
    fun setUp() {
        AgentChat.reset()
    }

    @After
    fun tearDown() {
        AgentChat.reset()
    }

    @Test
    fun `同一个库再 bind 一次不清状态`() {
        AgentChat.bind(a)
        AgentChat.turns.value = listOf(AgentTurn(1, "user", "帮我补齐目标"))
        AgentChat.sessionId.value = "s1"
        AgentChat.busy.value = true

        // 切走再切回来 = 组合重建 = 又调一次 bind（同一个库）
        val switched = AgentChat.bind(a)

        assertFalse("同一个库不该判成换库", switched)
        assertEquals("正在跑的这一轮不能被清掉", 1, AgentChat.turns.value.size)
        assertEquals("s1", AgentChat.sessionId.value)
        assertTrue(AgentChat.busy.value)
    }

    @Test
    fun `换库必须清干净`() {
        AgentChat.bind(a)
        AgentChat.turns.value = listOf(AgentTurn(1, "user", "A 库的问题"))
        AgentChat.sessionId.value = "sa"
        AgentChat.summary.value = "A 的摘要"

        val switched = AgentChat.bind(b)

        assertTrue(switched)
        assertEquals(0, AgentChat.turns.value.size)
        assertEquals("", AgentChat.sessionId.value)
        assertEquals("", AgentChat.summary.value)
        assertEquals(b, AgentChat.root)
    }

    @Test
    fun `跑完那一刻能自己落盘，不依赖界面回来`() = runBlocking {
        val dir = root()
        AgentChat.bind(dir.absolutePath)
        AgentChat.sessionId.value = "s9"
        AgentChat.createdAt.value = 1000L
        AgentChat.turns.value = listOf(
            AgentTurn(1, "user", "把目标补一下"),
            AgentTurn(2, "agent", "补完了 3 个节点"),
        )

        val ok = AgentChat.persist(dir)

        assertTrue("落盘失败", ok)
        val back = AgentSessionStore.load(dir, "s9")
        assertEquals(2, back?.turns?.size)
        assertEquals("把目标补一下", back?.turns?.first()?.text)
    }

    @Test
    fun `没有会话 id 时不写空文件`() = runBlocking {
        val dir = root()
        AgentChat.bind(dir.absolutePath)
        AgentChat.turns.value = listOf(AgentTurn(1, "user", "还没建档"))

        assertFalse(AgentChat.persist(dir))
        assertTrue(AgentSessionStore.list(dir).isEmpty())
    }
}
