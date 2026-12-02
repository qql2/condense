package com.qql2.condense.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ExtractStream] 的判据：断流之后**续跑**，而不是从零重来（S161）。
 *
 * 真发请求要钱、要网、还不确定，所以这里把「发请求」换成假的 lambda，
 * 只验编排逻辑：第几次发、带什么提示词、最后合出什么。
 */
class ExtractStreamTest {

    private fun node(title: String) =
        """{"title":"$title","statements":[{"content":"陈述 $title","question":"问题 $title",""" +
            """"kind":"ai_inferred","citations":[]}]}"""

    /** 断在半截的回复：第一个节点完整，第二个写到一半。 */
    private val cutAfterOne = """{"nodes":[${node("甲")},{"title":"乙","statements":[{"content":"写到一半"""

    @Test
    fun `第一轮断流第二轮成功：合出来的内容两边都在`() {
        val asks = mutableListOf<String>()
        val stream = ExtractStream(
            call = { _, user, _ ->
                asks.add(user)
                if (asks.size == 1) {
                    ChatResult.Fail("断了", retryable = true, partial = cutAfterOne)
                } else {
                    ChatResult.Ok("""{"nodes":[${node("丙")}],"edges":[]}""")
                }
            },
        )
        val out = stream.run(
            checkpoint = ExtractCheckpoint(material = "m.md"),
            system = "系统",
            user = "原材料",
            onDelta = {},
        )
        assertTrue(out is ExtractStream.Outcome.Done)
        val done = out as ExtractStream.Outcome.Done
        assertEquals(2, done.attempts)
        assertEquals(1, done.salvaged)
        // 断点里那个节点 + 第二轮那个节点，都要在这份内容里
        assertTrue(done.content.contains("甲"))
        assertTrue(done.content.contains("丙"))
    }

    @Test
    fun `第二轮的提问带上续跑说明和已收到的节点`() {
        val asks = mutableListOf<String>()
        val stream = ExtractStream(
            call = { _, user, _ ->
                asks.add(user)
                if (asks.size == 1) {
                    ChatResult.Fail("断了", retryable = true, partial = cutAfterOne)
                } else {
                    ChatResult.Ok("""{"nodes":[],"edges":[]}""")
                }
            },
        )
        stream.run(
            checkpoint = ExtractCheckpoint(material = "m.md"),
            system = "系统",
            user = "原材料正文",
            onDelta = {},
        )
        assertEquals(2, asks.size)
        assertEquals("原材料正文", asks[0]) // 第一轮是原样的
        assertTrue("第二轮要有续跑说明", asks[1].contains("<续跑说明>"))
        assertTrue("续跑说明里要带上已收到的节点", asks[1].contains("甲"))
        assertTrue("续跑说明里不能忘了原文", asks[1].contains("原材料正文"))
    }

    @Test
    fun `一个字都没收到：重试一次就放弃，不无限烧钱`() {
        var calls = 0
        val stream = ExtractStream(
            call = { _, _, _ ->
                calls++
                ChatResult.Fail("连不上", retryable = true, partial = null)
            },
        )
        val out = stream.run(
            checkpoint = ExtractCheckpoint(material = "m.md"),
            system = "系统",
            user = "原材料",
            onDelta = {},
        )
        assertTrue(out is ExtractStream.Outcome.Failed)
        assertEquals(2, calls)
        assertEquals(0, (out as ExtractStream.Outcome.Failed).salvaged)
    }

    @Test
    fun `回复被 max_tokens 截断：当成半截，下一轮补齐`() {
        var calls = 0
        val stream = ExtractStream(
            call = { _, _, _ ->
                calls++
                if (calls == 1) {
                    ChatResult.Ok(
                        """{"nodes":[${node("甲")}],"edges":[]}""",
                        truncated = true, finishReason = "length",
                    )
                } else {
                    ChatResult.Ok("""{"nodes":[${node("乙")}],"edges":[]}""")
                }
            },
        )
        val out = stream.run(
            checkpoint = ExtractCheckpoint(material = "m.md"),
            system = "系统",
            user = "原材料",
            onDelta = {},
        )
        assertEquals(2, calls)
        assertTrue(out is ExtractStream.Outcome.Done)
        assertTrue((out as ExtractStream.Outcome.Done).content.contains("甲"))
        assertTrue(out.content.contains("乙"))
    }

    @Test
    fun `进来的断点会被带进第一次提问（跨进程续跑）`() {
        val asks = mutableListOf<String>()
        val stream = ExtractStream(
            call = { _, user, _ ->
                asks.add(user)
                ChatResult.Ok("""{"nodes":[${node("乙")}],"edges":[]}""")
            },
        )
        stream.run(
            checkpoint = ExtractCheckpoint(material = "m.md", nodes = listOf(node("甲"))),
            system = "系统",
            user = "原材料",
            onDelta = {},
        )
        assertEquals(1, asks.size)
        assertTrue(asks[0].contains("<续跑说明>"))
        assertTrue(asks[0].contains("甲"))
    }

    @Test
    fun `每轮之后都写一次断点`() {
        var saved = 0
        var lastNodes = 0
        val stream = ExtractStream(
            call = { _, _, _ ->
                ChatResult.Fail("断了", retryable = true, partial = cutAfterOne)
            },
            maxAttempts = 2,
        )
        val out = stream.run(
            checkpoint = ExtractCheckpoint(material = "m.md"),
            system = "系统",
            user = "原材料",
            onDelta = {},
            onCheckpoint = { cp -> saved++; lastNodes = cp.nodeCount },
        )
        assertTrue(out is ExtractStream.Outcome.Failed)
        assertTrue("至少写过一次断点", saved >= 1)
        assertEquals(1, lastNodes)
    }

    @Test
    fun `截断且续不动：不落盘，失败原因要说清能重提`() {
        // S126 原来的判据跟着搬过来了：截断的回复**不许**当成功落盘。
        // 现在多一层：先当半截捞出完整的那些去续，续不动才报失败。
        val stream = ExtractStream(
            call = { _, _, _ ->
                ChatResult.Ok(
                    """{"nodes":[${node("甲")}],"edges":[]}""",
                    truncated = true, finishReason = "length",
                )
            },
            maxAttempts = 2,
        )
        val out = stream.run(
            checkpoint = ExtractCheckpoint(material = "m.md"),
            system = "系统",
            user = "原材料",
            onDelta = {},
        )
        assertTrue(out is ExtractStream.Outcome.Failed)
        val why = (out as ExtractStream.Outcome.Failed).reason
        assertTrue("要说清没落盘：$why", why.contains("没有落盘"))
        assertTrue("要说清能重提：$why", why.contains("重提"))
    }

    @Test
    fun `用户喊停或证书不对：不续跑`() {
        // 不可重试的失败是**决定**不是抖动：续跑等于无视用户按的「停止」。
        var calls = 0
        val stream = ExtractStream(
            call = { _, _, _ ->
                calls++
                ChatResult.Fail("已取消（你点了停止）", retryable = false, partial = cutAfterOne)
            },
        )
        val out = stream.run(
            checkpoint = ExtractCheckpoint(material = "m.md"),
            system = "系统",
            user = "原材料",
            onDelta = {},
        )
        assertTrue(out is ExtractStream.Outcome.Failed)
        assertEquals("只发一次，不能再续", 1, calls)
        assertTrue((out as ExtractStream.Outcome.Failed).reason.contains("已取消"))
    }

    @Test
    fun `token 跨轮累加，不漏账`() {
        val stream = ExtractStream(
            call = { _, _, _ ->
                ChatResult.Fail("断了", retryable = true, partial = cutAfterOne)
            },
            maxAttempts = 3,
        )
        val out = stream.run(
            checkpoint = ExtractCheckpoint(material = "m.md"),
            system = "系统",
            user = "原材料",
            onDelta = {},
        )
        assertNotNull(out)
        // 失败时也要能报出花了多少（这里没有 usage，就是 0，但字段必须在）
        assertEquals(0, out.inTok)
    }

    @Test
    fun `续跑提示只给标题，不塞整份节点内容`() {
        // 塞整份节点 = 实测 11 万字符、3.7 万 token，把模型写正文的预算吃光了。
        // 续跑只需要知道「哪些概念做完了」，标题就是身份。
        val asks = mutableListOf<String>()
        val stream = ExtractStream(
            call = { _, user, _ ->
                asks.add(user)
                ChatResult.Ok("""{"nodes":[],"edges":[]}""")
            },
        )
        stream.run(
            checkpoint = ExtractCheckpoint(material = "m.md", nodes = listOf(node("甲"))),
            system = "系统",
            user = "原材料",
            onDelta = {},
        )
        val ask = asks[0]
        assertTrue("要列出标题：$ask", ask.contains("甲"))
        assertTrue("不该带陈述正文：$ask", !ask.contains("陈述 甲"))
        assertTrue("不该带引文结构：$ask", !ask.contains("citations"))
        assertTrue("不该带 JSON 原文：$ask", !ask.contains("\"statements\""))
    }

    @Test
    fun `续跑提示要叮嘱模型：连到旧节点的边照样要输出`() {
        // 不叮嘱的话，模型看到「这些概念做完了」会把连到它们的边也省掉，
        // 新概念就变成孤立节点——关系是这套东西的产出物，丢了等于白跑。
        val asks = mutableListOf<String>()
        val stream = ExtractStream(
            call = { _, user, _ ->
                asks.add(user)
                ChatResult.Ok("""{"nodes":[],"edges":[]}""")
            },
        )
        stream.run(
            checkpoint = ExtractCheckpoint(material = "m.md", nodes = listOf(node("甲"))),
            system = "系统",
            user = "原材料",
            onDelta = {},
        )
        assertTrue("要叮嘱照样输出边：${asks[0]}", asks[0].contains("仍然要照常输出这条边"))
    }

    @Test
    fun `模型回的形状不标准：原文原样交给内核，不能拼成空的`() {
        // 真机回归：模型那次回的是一整段带引号的 JSON 字符串。
        // 我们在外面猜形状 → 拼出来是 {"nodes":[]} → 交进内核就是「0 个节点」，
        // 和没修之前一模一样。内核（core/src/extract.rs）其实认这种形状，
        // 所以：没被掐断的回复一律原样交出去。
        val weird = "\"{\\\"nodes\\\":[{\\\"title\\\":\\\"甲\\\"}]}\""
        val stream = ExtractStream(
            call = { _, _, _ -> ChatResult.Ok(weird) },
        )
        val out = stream.run(
            checkpoint = ExtractCheckpoint(material = "m.md"),
            system = "系统",
            user = "原材料",
            onDelta = {},
        )
        assertTrue(out is ExtractStream.Outcome.Done)
        assertEquals("原文要一字不差地交给内核", weird, (out as ExtractStream.Outcome.Done).content)
    }

    @Test
    fun `续跑时新一轮形状认不出：断点里的节点要保住`() {
        // 断点里已经有一个好节点了，新一轮的形状又认不出 → 不能把断点也丢了。
        var calls = 0
        val stream = ExtractStream(
            call = { _, _, _ ->
                calls++
                if (calls == 1) {
                    ChatResult.Fail("断了", retryable = true, partial = cutAfterOne)
                } else {
                    ChatResult.Ok("这不是提取结果的形状")
                }
            },
        )
        val out = stream.run(
            checkpoint = ExtractCheckpoint(material = "m.md"),
            system = "系统",
            user = "原材料",
            onDelta = {},
        )
        assertTrue(out is ExtractStream.Outcome.Done)
        assertTrue("断点里的甲要保住", (out as ExtractStream.Outcome.Done).content.contains("甲"))
    }
}
