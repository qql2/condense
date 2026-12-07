package com.qql2.condense.chat

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * [runChunked] 的编排判据（S192）：整篇跑不通时，切段能一段段把活干完。
 *
 * 这里不连网：`call` 换成假的，只验「第几次发、哪段失败、失败之后留下什么」。
 */
class ExtractChunkedTest {

    private fun node(title: String) =
        """{"title":"$title","statements":[{"content":"陈述 $title","question":"问题 $title",""" +
            """"kind":"ai_inferred","citations":[]}]}"""

    private fun ok(vararg titles: String) = ChatResult.Ok(
        """{"nodes":[${titles.joinToString(",") { node(it) }}],"edges":[]}""",
    )

    private val chunks = listOf("甲".repeat(500), "乙".repeat(500), "丙".repeat(500))

    private fun fire(
        stop: () -> Boolean = { false },
        chunks: List<String> = this.chunks,
        call: (String, String, (ChatDelta) -> Unit) -> ChatResult,
    ) = runBlocking {
        runChunked(
            chunks = chunks,
            materialName = "材料.md",
            // user 里带正文长度：子段（对半切之后）与父段能区分开
            promptFor = { idx, total, text -> Result.success("sys$idx" to "user $idx/$total len=${text.length}") },
            call = call,
            checkpoint = ExtractCheckpoint(material = "材料.md", srcHash = "h"),
            onCheckpoint = {},
            onDelta = {},
            shouldStop = stop,
            isForeground = { true },
            onHold = {},
        )
    }

    @Test
    fun `三段全成功：合并成一份，段数对得上`() {
        val calls = AtomicInteger(0)
        val r = fire { _, _, _ ->
            calls.incrementAndGet()
            ok("节点${calls.get()}")
        }
        assertEquals(3, r.done)
        assertEquals(3, r.total)
        assertNull(r.reason)
        assertNotNull(r.content)
        // 三个节点都在合并结果里
        assertTrue(r.content!!.contains("节点1"))
        assertTrue(r.content.contains("节点2"))
        assertTrue(r.content.contains("节点3"))
    }

    @Test
    fun `第二段断了：已跑完的段保住，结果里说清楚差哪一段`() {
        val calls = AtomicInteger(0)
        // 第 2 段**每一次**都断（不是只断一次）：断点续跑救不了「连不上」的那种断。
        val r = fire { _, user, _ ->
            if (user.contains("user 1/3")) {
                calls.incrementAndGet()
                ChatResult.Fail("网络断了", retryable = true, receivedFrames = 3)
            } else {
                ok("节点${calls.incrementAndGet()}")
            }
        }
        assertEquals(1, r.done)
        assertEquals(3, r.total)
        assertNotNull(r.reason)
        assertTrue(r.reason!!.contains("第 2"))
        // 第 1 段拿到的节点必须还在——否则「切段」比「整篇」还亏
        assertTrue(r.content!!.contains("节点1"))
    }

    @Test
    fun `用户喊停：不继续发后面的段`() {
        val calls = AtomicInteger(0)
        val r = fire(
            stop = { calls.get() >= 1 },
            call = { _, _, _ ->
                calls.incrementAndGet()
                ok("节点1")
            },
        )
        assertEquals(1, calls.get())
        assertTrue(r.stopped)
        assertEquals(1, r.done)
    }

    @Test
    fun `某段被掐断：把这段对半切重跑，思考档位不动，整篇仍然跑完`() {
        // 每段 1200 字（≥ MIN_SPLIT_CHARS）：够长，断了之后有「对半切」的余地。
        val big = List(3) { i -> "第${i}段".repeat(400) }
        // 顶层第 1 段必断（user 里是 "0/3"，正文 1200 字）；
        // 它的两个子段（"0/3"，正文约 600 字）能成。
        val r = fire(
            chunks = big,
            call = { _, user, _ ->
                if (user.contains("user 0/3") && user.endsWith("len=1200")) {
                    ChatResult.Fail("连接被系统掐断", retryable = true, receivedFrames = 5)
                } else {
                    ok("子段节点")
                }
            },
        )
        assertEquals(3, r.done)
        assertEquals(3, r.total)
        assertNull(r.reason)
        assertTrue(r.content!!.contains("子段节点"))
    }

    @Test
    fun `段太短切不动：直接报失败，不拿更小的段硬凑`() {
        // 500 字 < MIN_SPLIT_CHARS：没有「对半切」的余地，老老实实失败
        val r = fire { _, _, _ -> ChatResult.Fail("连接被系统掐断", retryable = true, receivedFrames = 5) }
        assertEquals(0, r.done)
        assertNotNull(r.reason)
        assertTrue(r.reason!!.contains("第 1 / 3 段没跑完"))
    }

    @Test
    fun `一段都没成：content 为空，不拿空数组去糊内核`() {
        val r = fire { _, _, _ -> ChatResult.Fail("401 未授权", retryable = false) }
        assertNull(r.content)
        assertEquals(0, r.done)
        assertNotNull(r.reason)
    }
}
