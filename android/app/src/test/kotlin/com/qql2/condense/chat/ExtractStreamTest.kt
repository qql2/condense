package com.qql2.condense.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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
    fun `新的一段用分段说明，不告诉模型上次断线了`() {
        // S234：分段提取时第 2 段起以前吃的是「连接被中断，只提尚未覆盖的部分」，
        // 模型于是把与本段重合的内容整段跳过。这条钉住「新段走新文案」。
        val asks = mutableListOf<String>()
        val before = ExtractCheckpoint(material = "m.md", nodes = listOf(node("甲")))
        val stream = ExtractStream(
            call = { _, user, _ ->
                asks.add(user)
                ChatResult.Ok("""{"nodes":[${node("乙")}],"edges":[]}""")
            },
        )
        stream.run(
            checkpoint = before,
            system = "系统",
            user = "第二段原文",
            onDelta = {},
            nodesBeforeChunk = before.nodes.size, // 断点里的全是前面段落的
            chunkTag = "第 2 / 5 段",
        )
        assertEquals(1, asks.size)
        assertTrue("要用分段说明", asks[0].contains("<分段说明>"))
        assertFalse("不能说上次断线", asks[0].contains("连接被中断"))
        assertFalse("不能要求只提未覆盖部分", asks[0].contains("尚未覆盖"))
        assertTrue("要先强调这段完整提取", asks[0].contains("完整提取"))
        assertTrue("要带上已提标题当去重名单", asks[0].contains("甲"))
        assertTrue("不能弄丢本段原文", asks[0].contains("第二段原文"))
        assertTrue("要带上段号", asks[0].contains("第 2 / 5 段"))
    }

    @Test
    fun `本段自己跑到一半断了，仍然用续跑说明`() {
        // 同一个 chunkTag，但断点里的节点是本段自己挣来的 → 必须回到「续跑」语义。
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
            user = "第二段原文",
            onDelta = {},
            nodesBeforeChunk = 0,
            chunkTag = "第 2 / 5 段",
        )
        assertEquals(2, asks.size)
        assertTrue("本段断流要用续跑说明", asks[1].contains("<续跑说明>"))
        assertFalse("不能混进分段说明", asks[1].contains("<分段说明>"))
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

    // ── S161：停止 ────────────────────────────────────────────────────
    //
    // 用户反馈「点停止按钮没有效果」。真机实测：停止只置了个标志，
    // 当前篇照常跑（真网关上一篇 3~4 分钟），面板全程没变化——
    // 看起来就是「点了没反应」。而且续跑那层不知道这个标志，
    // 流断了还会再发一轮请求。

    @Test
    fun `用户喊停：算「已停止」而不是失败`() {
        val stream = ExtractStream(
            call = { _, _, _ ->
                ChatResult.Fail("已取消（你点了停止），等了 12 秒", retryable = false, byUserStop = true)
            },
        )
        val out = stream.run(
            checkpoint = ExtractCheckpoint(material = "m.md"),
            system = "系统",
            user = "原材料",
            onDelta = {},
        )
        assertTrue("用户喊停不是失败", out is ExtractStream.Outcome.Stopped)
        assertEquals("只发一次", 1, out.attempts)
    }

    @Test
    fun `用户喊停：已收到的那些要存进断点`() {
        // 用户点停止 = 立刻断连。断连前收到的内容是真金白银买来的，
        // 存进断点，下次提取接着来——不能跟着进程一起没。
        var saved: ExtractCheckpoint? = null
        val stream = ExtractStream(
            call = { _, _, _ ->
                ChatResult.Fail("已取消（你点了停止）", retryable = false, partial = cutAfterOne, byUserStop = true)
            },
        )
        val out = stream.run(
            checkpoint = ExtractCheckpoint(material = "m.md"),
            system = "系统",
            user = "原材料",
            onDelta = {},
            onCheckpoint = { saved = it },
        )
        assertTrue(out is ExtractStream.Outcome.Stopped)
        assertNotNull("断点要写盘", saved)
        assertEquals("断点里要保住那个节点", 1, saved!!.nodeCount)
        assertEquals(1, (out as ExtractStream.Outcome.Stopped).salvaged)
    }

    @Test
    fun `看门狗超时（不可重试）：已收到的也要存进断点`() {
        // 超时不是用户喊停，但已付过钱的推理同样不该丢。
        var saved: ExtractCheckpoint? = null
        val stream = ExtractStream(
            call = { _, _, _ ->
                ChatResult.Fail("等了 120 秒网关一个字都没回，已主动断开。", retryable = false, partial = cutAfterOne)
            },
        )
        val out = stream.run(
            checkpoint = ExtractCheckpoint(material = "m.md"),
            system = "系统",
            user = "原材料",
            onDelta = {},
            onCheckpoint = { saved = it },
        )
        assertTrue(out is ExtractStream.Outcome.Failed)
        assertNotNull("断点要写盘", saved)
        assertEquals(1, saved!!.nodeCount)
    }

    @Test
    fun `用户喊停后：不再发新一轮请求`() {
        // 续跑最多 3 轮。用户点了停止，后两轮就不该再发出去——那是在烧钱。
        var calls = 0
        val stop = { calls >= 1 }
        val stream = ExtractStream(
            call = { _, _, _ ->
                calls++
                ChatResult.Fail("断了", retryable = true, partial = cutAfterOne)
            },
            shouldStop = stop,
        )
        val out = stream.run(
            checkpoint = ExtractCheckpoint(material = "m.md"),
            system = "系统",
            user = "原材料",
            onDelta = {},
        )
        assertTrue(out is ExtractStream.Outcome.Stopped)
        assertEquals("只发一轮就停", 1, calls)
    }

    @Test
    fun `停止标志一开始就成立：一个请求都不发`() {
        var calls = 0
        val stream = ExtractStream(
            call = { _, _, _ -> calls++; ChatResult.Ok("""{"nodes":[],"edges":[]}""") },
            shouldStop = { true },
        )
        val out = stream.run(
            checkpoint = ExtractCheckpoint(material = "m.md"),
            system = "系统",
            user = "原材料",
            onDelta = {},
        )
        assertTrue(out is ExtractStream.Outcome.Stopped)
        assertEquals("一个请求都不该发", 0, calls)
    }

    // ── S164：断在「只有思考、没有正文」那一段 ─────────────────────────────

    /**
     * 真机现场：切后台 → 系统掐断 → 重发 → 再掐。一炉 4 次请求全是「0 字」，钱照扣。
     *
     * 这条守的是：**什么都没捞到时，人不在前台就别急着重发**——等回来再发。
     */
    @Test
    fun `后台断了什么都没捞到_先等回到前台再发下一轮`() {
        val asks = AtomicInteger(0)
        val holds = mutableListOf<String>()
        val fg = AtomicBoolean(false)
        val secondSentWhileFg = AtomicBoolean(false)

        val stream = ExtractStream(
            call = { _, _, _ ->
                if (asks.incrementAndGet() == 2) secondSentWhileFg.set(fg.get())
                ChatResult.Fail("断了", retryable = true, partial = null, receivedFrames = 30)
            },
            isForeground = { fg.get() },
            onHold = { synchronized(holds) { holds.add(it) } },
            holdPollMs = 10,
        )
        // 150ms 后用户回到前台
        Thread {
            Thread.sleep(150)
            fg.set(true)
        }.start()

        val out = stream.run(ExtractCheckpoint(material = "m.md"), "系统", "原材料", {})

        assertTrue("两轮都没捞到东西 → 失败", out is ExtractStream.Outcome.Failed)
        assertEquals("后台只该发 1 次；第二轮等回到前台才发", 2, asks.get())
        assertTrue("第二轮必须发生在回到前台之后", secondSentWhileFg.get())
        assertTrue("要告诉用户为什么停住了：${holds}", holds.any { it.contains("后台") })
    }

    @Test
    fun `人在前台时断了_立刻重发_不写等待说明`() {
        val asks = AtomicInteger(0)
        val holds = mutableListOf<String>()

        val stream = ExtractStream(
            call = { _, _, _ ->
                asks.incrementAndGet()
                ChatResult.Fail("断了", retryable = true, partial = null, receivedFrames = 30)
            },
            isForeground = { true },
            onHold = { synchronized(holds) { holds.add(it) } },
            holdPollMs = 10,
        )
        stream.run(ExtractCheckpoint(material = "m.md"), "系统", "原材料", {})

        assertEquals(2, asks.get())
        assertTrue("前台不需要等，不该有等待说明：$holds", holds.isEmpty())
    }

    @Test
    fun `等前台时用户喊停_不再发请求且不是失败`() {
        val asks = AtomicInteger(0)
        val stop = AtomicBoolean(false)

        val stream = ExtractStream(
            call = { _, _, _ ->
                asks.incrementAndGet()
                ChatResult.Fail("断了", retryable = true, partial = null, receivedFrames = 30)
            },
            isForeground = { false },
            holdPollMs = 10,
            shouldStop = { stop.get() },
        )
        Thread {
            Thread.sleep(120)
            stop.set(true)
        }.start()

        val out = stream.run(ExtractCheckpoint(material = "m.md"), "系统", "原材料", {})

        assertTrue("喊停不是失败", out is ExtractStream.Outcome.Stopped)
        assertEquals("喊停之后不许再发", 1, asks.get())
    }
}
