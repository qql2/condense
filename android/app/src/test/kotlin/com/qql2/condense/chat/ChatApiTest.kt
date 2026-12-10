package com.qql2.condense.chat

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 直连网关的测试：用本机 HttpServer 起一个假网关，验证**发出去的形状**和**收回来的解析**。
 *
 * 为什么不用真网关：真请求要钱、要网、要等十几秒，而且答案每次都不同——
 * 那种测试只能人工看一眼，没法进 CI。假网关能钉住真正容易错的地方：
 * system 在最前、history 顺序、user 在最后、Authorization 头、错误码映射。
 */
class ChatApiTest {

    /**
     * S211：一帧都没收到（连接层秒断）时预算更宽。
     *
     * 依据是真机台账：31 次 `BAD_RECORD_MAC` / 15 次成功，失败全部在 0.5–2.1 秒内返回。
     * 那种失败再试一次的成本是 1 秒，而放弃的成本是整篇归零——所以多给两次。
     * 收到过帧的情况**不动**（S164）：重发等于把已付的推理再买一遍。
     */
    /**
     * S211：TLS 类失败退避更慢。
     *
     * 依据是成串的真机时间线（两串各四连败、每串 6 秒以上）：1.5/3/6 的四次尝试
     * 全部落在串内，等于白试。4/8/12 才能让下一次尝试落到串外。
     */
    @Test
    fun `TLS 类失败退避更慢，普通网络错误照旧`() {
        val api = ChatApi("http://127.0.0.1:1/v1/chat/completions", "k", "m")
        assertEquals(4_000L, api.nextBackoff(1, "SSLProtocolException: BAD_RECORD_MAC"))
        assertEquals(8_000L, api.nextBackoff(2, "SSLProtocolException: BAD_RECORD_MAC"))
        assertEquals(12_000L, api.nextBackoff(3, "SSLProtocolException: BAD_RECORD_MAC"))
        assertEquals(1_500L, api.nextBackoff(1, "SocketException: connection abort"))
        assertEquals(3_000L, api.nextBackoff(2, "SocketException: connection abort"))
        assertEquals(6_000L, api.nextBackoff(4, "SocketException: connection abort"))
    }

    @Test
    fun `零帧失败给满预算，收到过帧只给一次`() {
        val api = ChatApi("http://127.0.0.1:1/v1/chat/completions", "k", "m")
        assertEquals(4, api.retryBudget(0))
        assertEquals(1, api.retryBudget(1))
        assertEquals(1, api.retryBudget(672))
    }

    private var server: HttpServer? = null
    private val lastBody = AtomicReference<String>("")
    private val lastAuth = AtomicReference<String>("")

    private fun startServer(status: Int, respBody: String): String {
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/v1/chat/completions") { ex ->
            lastBody.set(ex.requestBody.bufferedReader().readText())
            lastAuth.set(ex.requestHeaders.getFirst("Authorization").orEmpty())
            val bytes = respBody.toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(status, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        s.start()
        server = s
        return "http://127.0.0.1:${s.address.port}/v1/chat/completions"
    }

    @After
    fun tearDown() {
        server?.stop(0)
        server = null
    }

    private fun okBody(content: String) =
        """{"choices":[{"message":{"role":"assistant","content":${ChatApi.quote(content)}}}]}"""

    @Test
    fun `正常回复：请求形状正确、回复取出来`() {
        val url = startServer(200, okBody("先说结论：它是 AR 眼镜。"))
        val api = ChatApi(url, "sk-test", "deepseek-flash")
        val r = api.chat(
            system = "系统提示",
            history = listOf(ChatMsg("user", "第一问"), ChatMsg("assistant", "第一答")),
            user = "第二问",
        )
        assertTrue(r is ChatResult.Ok)
        assertEquals("先说结论：它是 AR 眼镜。", (r as ChatResult.Ok).reply)

        // 顺序是协议的一部分：system 必须最前，历史按原序，本轮在最后
        val body = lastBody.get()
        val iP = body.indexOf("\"role\":\"system\"")
        val iU1 = body.indexOf("第一问")
        val iA1 = body.indexOf("第一答")
        val iU2 = body.indexOf("第二问")
        assertTrue("system 不在最前：$body", iP in 0 until iU1)
        assertTrue("历史顺序错：$body", iU1 < iA1 && iA1 < iU2)
        assertTrue("模型名没带上：$body", body.contains("\"model\":\"deepseek-flash\""))
        assertEquals("Bearer sk-test", lastAuth.get())
    }

    @Test
    fun `401 时把网关的错误话说出来，而不是只说失败`() {
        val url = startServer(401, """{"error":{"message":"invalid api key"}}""")
        val r = ChatApi(url, "bad", "m").chat("s", emptyList(), "q")
        assertTrue(r is ChatResult.Fail)
        val reason = (r as ChatResult.Fail).reason
        assertTrue("应带状态码：$reason", reason.contains("401"))
        assertTrue("应带网关原文：$reason", reason.contains("invalid api key"))
    }

    @Test
    fun `只有思考没有正文_必须是失败而不是伪成功`() {
        val url = startServer(
            200,
            """{"choices":[{"message":{"role":"assistant","content":null,"reasoning_content":"我先想了想"}}]}""",
        )
        val r = ChatApi(url, "k", "m").chat("s", emptyList(), "q")
        // S92：旧实现把「（模型只返回了思考过程…）」这句**系统提示**当成正文返回，
        // 命名流程就把它存成了文件名。现在必须是 Fail，而且原因要能直接给用户看。
        assertTrue("只有思考必须判失败，不能是 Ok：$r", r is ChatResult.Fail)
        val why = (r as ChatResult.Fail).reason
        assertTrue("原因要说清是只有思考：$why", why.contains("思考"))
        assertTrue("不该把思考内容塞进正文：$why", !why.contains("我先想了想"))
    }

    @Test
    fun `非流式只有思考时_thinking和reasoning字段也要认_S151`() {
        for (field in listOf("reasoning", "thinking")) {
            val url = startServer(
                200,
                """{"choices":[{"message":{"role":"assistant","content":null,"$field":"我先想了想"}}]}""",
            )
            val r = ChatApi(url, "k", "m").chat("s", emptyList(), "q")
            assertTrue("$field 字段的只有思考必须判失败：$r", r is ChatResult.Fail)
            val why = (r as ChatResult.Fail).reason
            // S92：必须含「思考」两字，AgentLoop.shouldRetryWithoutThinking 靠它关思考重试。
            assertTrue("$field 字段的失败原因必须含「思考」：$why", why.contains("思考"))
        }
    }

    @Test
    fun `思考吃光配额时_失败原因要指向 max_tokens`() {
        val url = startServer(
            200,
            """{"choices":[{"message":{"role":"assistant","content":null,"reasoning_content":"想了很久"},"finish_reason":"length"}]}""",
        )
        val r = ChatApi(url, "k", "m").chat("s", emptyList(), "q")
        assertTrue(r is ChatResult.Fail)
        val why = (r as ChatResult.Fail).reason
        assertTrue("要指向 max_tokens 太小：$why", why.contains("max_tokens"))
    }

    @Test
    fun `finish_reason 为 length 时标出截断`() {
        val url = startServer(
            200,
            """{"choices":[{"message":{"role":"assistant","content":"写了一半"},"finish_reason":"length"}]}""",
        )
        val r = ChatApi(url, "k", "m").chat("s", emptyList(), "q")
        assertTrue(r is ChatResult.Ok)
        val ok = r as ChatResult.Ok
        assertEquals("写了一半", ok.reply)
        assertTrue("必须能看出被截断", ok.truncated)
        assertEquals("length", ok.finishReason)
    }

    @Test
    fun `正常结束时没有截断标记`() {
        val url = startServer(
            200,
            """{"choices":[{"message":{"role":"assistant","content":"完整回答"},"finish_reason":"stop"}]}""",
        )
        val ok = ChatApi(url, "k", "m").chat("s", emptyList(), "q") as ChatResult.Ok
        assertTrue(!ok.truncated)
        assertEquals("stop", ok.finishReason)
    }

    @Test
    fun `连不上时是失败而不是抛异常，且说清是没连上`() {
        // 用一个必然关闭的端口（1 号端口不会有人监听）
        val r = ChatApi("http://127.0.0.1:1/v1/chat/completions", "k", "m").chat("s", emptyList(), "q")
        assertTrue(r is ChatResult.Fail)
        val f = r as ChatResult.Fail
        // S49：以前三种断法都只说「没有收到回复」，分不出是没连上、没发完、还是发出去没回。
        assertTrue("要说清断在连接阶段：${f.reason}", f.reason.contains("没连上网关"))
        assertTrue("重试过就要说：${f.reason}", f.reason.contains("重试"))
    }

    /**
     * S49 的核心行为：网络层断了要**换一条连接重来**，且第二次成功就正常返回。
     * 用「第一次 503、第二次 200」的假网关钉住：请求次数必须是 2，不是 1 也不是 3。
     */
    @Test
    fun `5xx 换连接重试一次，第二次成功就正常返回`() {
        val hits = AtomicInteger(0)
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/v1/chat/completions") { ex ->
            ex.requestBody.readBytes()
            val n = hits.incrementAndGet()
            if (n == 1) {
                val b = "upstream down".toByteArray(Charsets.UTF_8)
                ex.sendResponseHeaders(503, b.size.toLong())
                ex.responseBody.use { it.write(b) }
            } else {
                val b = okBody("第二次成功").toByteArray(Charsets.UTF_8)
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, b.size.toLong())
                ex.responseBody.use { it.write(b) }
            }
        }
        s.start()
        server = s
        val r = ChatApi("http://127.0.0.1:${s.address.port}/v1/chat/completions", "k", "m")
            .chat("s", emptyList(), "q")
        assertTrue("第二次该成功：$r", r is ChatResult.Ok)
        assertEquals("第二次成功", (r as ChatResult.Ok).reply)
        assertEquals("应该恰好请求两次", 2, hits.get())
    }

    /** 4xx 是请求本身不对，重发只会再错一次还多扣一次钱——必须只请求一次。 */
    @Test
    fun `4xx 不重试，只请求一次`() {
        val hits = AtomicInteger(0)
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/v1/chat/completions") { ex ->
            ex.requestBody.readBytes()
            hits.incrementAndGet()
            val b = """{"error":{"message":"bad request"}}""".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(400, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        s.start()
        server = s
        val r = ChatApi("http://127.0.0.1:${s.address.port}/v1/chat/completions", "k", "m")
            .chat("s", emptyList(), "q")
        assertTrue(r is ChatResult.Fail)
        assertEquals("4xx 不该重试", 1, hits.get())
    }

    @Test
    fun `没填 key 直接拒绝，不发请求`() {
        val url = startServer(200, okBody("x"))
        val r = ChatApi(url, "", "m").chat("s", emptyList(), "q")
        assertTrue(r is ChatResult.Fail)
        assertTrue((r as ChatResult.Fail).reason.contains("API Key"))
        assertEquals("不该发出请求", "", lastBody.get())
    }

    @Test
    fun `JSON 转义：引号换行制表符都被正确编码`() {
        val q = ChatApi.quote("他说\"好\"\n第二行\tTab")
        assertEquals("\"他说\\\"好\\\"\\n第二行\\tTab\"", q)
    }

    /**
     * S53 的核心：**协程取消中断不了阻塞的 socket**，只有从外部 `disconnect()` 才行。
     *
     * 实测现场：点「停止」后请求继续跑了 5055 秒（84 分钟）才抛超时，用户以为「一直在跑」。
     * 这个用例用一个「收到请求后睡 30 秒才回」的假网关钉住：cancel() 之后必须几秒内结束，
     * 而不是等到对端自己回。
     */
    @Test
    fun `cancel 能中断阻塞中的请求`() {
        val gate = java.util.concurrent.CountDownLatch(1)
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.executor = java.util.concurrent.Executors.newCachedThreadPool()
        s.createContext("/v1/chat/completions") { ex ->
            gate.await(30, java.util.concurrent.TimeUnit.SECONDS)
            runCatching {
                val b = okBody("晚到的回复").toByteArray(Charsets.UTF_8)
                ex.sendResponseHeaders(200, b.size.toLong())
                ex.responseBody.use { it.write(b) }
            }
        }
        s.start()
        server = s

        val api = ChatApi("http://127.0.0.1:${s.address.port}/v1/chat/completions", "k", "m")
        val result = AtomicReference<ChatResult?>(null)
        val t0 = System.currentTimeMillis()
        val th = Thread { result.set(api.chat("s", emptyList(), "q")) }
        th.start()
        Thread.sleep(600)          // 让它真的进到「等回复」那一段
        api.cancel()
        th.join(8_000)             // 8 秒还没结束就算失败
        val dt = System.currentTimeMillis() - t0
        gate.countDown()

        assertTrue("cancel 后应该几秒内返回，实际 ${dt}ms 仍未结束", !th.isAlive)
        assertTrue("返回的应该是失败", result.get() is ChatResult.Fail)
        assertTrue(
            "文案要说清是被取消的：${(result.get() as ChatResult.Fail).reason}",
            (result.get() as ChatResult.Fail).reason.contains("取消"),
        )
    }

    @Test
    fun `起名请求要显式关掉思考`() {
        val url = startServer(200, okBody("手部追踪原理"))
        val api = ChatApi(url, "k", "m")
        api.complete(Naming.SYSTEM, Naming.user("x".repeat(200)), Naming.MAX_TOKENS, Naming.TIMEOUT_MS, thinking = false)
        val body = lastBody.get()
        // S92：不靠"不传 = 默认开"这种隐含约定。命名只要一行标题，
        // 思考会把 max_tokens 吃光、正文为空 —— 这正是用户踩到的那个事故。
        assertTrue("请求体必须显式禁用思考：$body", body.contains("\"thinking\":{\"type\":\"disabled\"}"))
        // 2026-12-08 用户裁定：**所有调用 max_tokens 一律拉满**，不再按用途切。
        // 起名的长度由提示词约束（只输出文件名），不靠掐配额——掐一次就可能撞上
        // 「思考吃满配额、正文为空」（S92 那次事故就是这么来的）。
        assertTrue(
            "起名也必须用统一上限：$body",
            body.contains("\"max_tokens\":${ChatApi.MAX_OUTPUT_TOKENS}"),
        )
    }

    @Test
    fun `提取的补全默认显式开思考_且配额顶上限`() {
        val url = startServer(200, okBody("ok"))
        ChatApi(url, "k", "m").complete("s", "u")
        val body = lastBody.get()
        // 2026-12-02 用户要求：提取的思考写死开，"开到最大级"。
        // 本网关只有开/关两档（budget_tokens / reasoning_effort 实测被忽略），
        // 所以 enabled 就是最大级；这里连"不许塞假旋钮"一起钉住。
        assertTrue("提取必须显式开思考：$body", body.contains("\"thinking\":{\"type\":\"enabled\"}"))
        assertTrue("不许塞网关不认的档位参数：$body", !body.contains("budget_tokens") && !body.contains("reasoning_effort"))
        assertTrue(
            "提取的配额要顶到统一上限：$body",
            body.contains("\"max_tokens\":${ChatApi.MAX_OUTPUT_TOKENS}"),
        )
    }

    /**
     * 2026-12-08 事故复盘：对话路（`chat`）的配额被**写死 4000**，
     * 而目标是思考模型、reasoning 也计进 max_tokens → 长材料的目标起草直接
     * 「思考吃满、正文 0 字」，用户看到「输出配额太小」。
     *
     * 这条用例钉住两点：对话路必须用同一个上限；坏值不许回来。
     */
    @Test
    fun `对话请求的配额也是统一上限_不许按用途切小`() {
        val url = startServer(200, okBody("ok"))
        ChatApi(url, "k", "m").chat("s", emptyList(), "u")
        val body = lastBody.get()
        assertTrue(
            "对话路的 max_tokens 必须拉满：$body",
            body.contains("\"max_tokens\":${ChatApi.MAX_OUTPUT_TOKENS}"),
        )
        assertTrue("不许再出现 4000 这种按用途切的小配额：$body", !body.contains("\"max_tokens\":4000"))
    }

    /**
     * S164：断了之后该不该「换条连接把整个 body 再发一遍」。
     *
     * 真机现场：切后台 → 系统掐断 → 重发 → 再掐，一炉 4 次请求全是「672 帧 / 0 字」。
     * 判据错在把「收到正文」当成「收到东西」，而整段思考的正文恰好是空的。
     */
    @Test
    fun `提取收到过帧就不再从零重发_对话保持老行为`() {
        val api = ChatApi("http://127.0.0.1:1/v1/chat/completions", "k", "m")
        // 提取：收到 672 帧思考、0 字正文 → 不许重发（这是 S164 修的那个洞）
        val thinkOnly = ChatResult.Fail("断了", retryable = true, partial = null, receivedFrames = 672)
        assertTrue("受到过帧就不该重发", !api.shouldResendFromScratch(true, thinkOnly))
        // 提取：一个字都没收到（没连上 / 没发出去）→ 重发有意义
        val nothing = ChatResult.Fail("没连上", retryable = true)
        assertTrue("完全没收到才值得重发", api.shouldResendFromScratch(true, nothing))
        // 提取：已有正文 → S161 断点续跑接得住，也不重发
        val withText = ChatResult.Fail("断了", retryable = true, partial = "{\"nodes\":[", receivedFrames = 5)
        assertTrue("有正文就该续跑，不是重发", !api.shouldResendFromScratch(true, withText))
        // 对话 / Agent：没有断点续跑，老行为不变
        assertTrue("对话保持重试", api.shouldResendFromScratch(false, thinkOnly))
        // 不可重试（4xx、用户喊停）永远不重发
        assertTrue("4xx 重发只会再错一次", !api.shouldResendFromScratch(false, ChatResult.Fail("400", retryable = false)))
    }

    @Test
    fun `只有显式传 null 才不表态`() {
        val url = startServer(200, okBody("ok"))
        ChatApi(url, "k", "m").complete("s", "u", thinking = null)
        assertTrue("传 null 是不表态，不该擅自发字段：${lastBody.get()}", !lastBody.get().contains("thinking"))
    }

    // ── S140：流式读取 = 完整结果 + 实时数据流 ──────────────────────────

    /** 拼一段最小 SSE：每帧一行 `data:`，结尾 `[DONE]`。 */
    private fun sse(vararg frames: String): String =
        frames.joinToString("\n\n") { "data: $it" } + "\n\ndata: [DONE]\n\n"

    @Test
    fun `chat 流式_思考与正文分两条流推给 UI_结果仍是完整回复`() {
        val url = startServer(
            200,
            sse(
                """{"choices":[{"delta":{"reasoning_content":"先想"}}]}""",
                """{"choices":[{"delta":{"reasoning_content":"再想"}}]}""",
                """{"choices":[{"delta":{"content":"结论"}}]}""",
                """{"choices":[{"delta":{"content":"对了"},"finish_reason":"stop"}]}""",
            ),
        )
        val got = mutableListOf<ChatDelta>()
        val r = ChatApi(url, "k", "m").chat(
            "s", emptyList(), "q", stream = true, onDelta = { got.add(it) },
        )
        assertTrue("流式也该返回完整结果：$r", r is ChatResult.Ok)
        assertEquals("结论对了", (r as ChatResult.Ok).reply)
        assertTrue("请求体要带 stream:true：${lastBody.get()}", lastBody.get().contains("\"stream\":true"))
        assertEquals(
            listOf(
                ChatDelta.Kind.THINK, ChatDelta.Kind.THINK,
                ChatDelta.Kind.TEXT, ChatDelta.Kind.TEXT,
            ),
            got.map { it.kind },
        )
        assertEquals("先想再想", got.filter { it.kind == ChatDelta.Kind.THINK }.joinToString("") { it.chunk })
        assertEquals("结论对了", got.filter { it.kind == ChatDelta.Kind.TEXT }.joinToString("") { it.chunk })
        assertEquals(4, got.last().textChars)
        assertEquals(4, got.last().thinkingChars)
        assertTrue("同一次连接里 attempt 不该变", got.all { it.attempt == 0 })
    }

    @Test
    fun `流式只有思考没有正文_失败原因必须带思考两字`() {
        val url = startServer(200, sse("""{"choices":[{"delta":{"reasoning_content":"想了很多"}}]}"""))
        val r = ChatApi(url, "k", "m").chat("s", emptyList(), "q", stream = true)
        assertTrue(r is ChatResult.Fail)
        val why = (r as ChatResult.Fail).reason
        assertTrue("关思考重试靠这个判据：$why", why.contains("思考"))
        assertTrue(AgentLoop.shouldRetryWithoutThinking(why))
    }

    @Test
    fun `chat 流式同时关思考时_两个开关都要在请求体里`() {
        // Agent 的 S92 重试路径：关掉思考 + 流式，两个开关都不能被对方挤掉。
        val url = startServer(200, sse("""{"choices":[{"delta":{"content":"答"}}]}"""))
        val r = ChatApi(url, "k", "m").chat(
            "s", emptyList(), "q", thinking = false, stream = true,
        )
        assertEquals("答", (r as ChatResult.Ok).reply)
        assertTrue("流式开关丢了：${lastBody.get()}", lastBody.get().contains("\"stream\":true"))
        assertTrue(
            "关思考开关丢了：${lastBody.get()}",
            lastBody.get().contains("\"thinking\":{\"type\":\"disabled\"}"),
        )
    }

    @Test
    fun `网关忽略 stream 时_回退路径也把思考与正文推给 UI`() {
        val url = startServer(
            200,
            """{"choices":[{"message":{"content":"整段","reasoning_content":"整段思考"}}]}""",
        )
        val got = mutableListOf<ChatDelta>()
        val r = ChatApi(url, "k", "m").complete(
            system = "s", user = "u", stream = true, onDelta = { got.add(it) },
        )
        assertEquals("整段", (r as ChatResult.Ok).reply)
        assertEquals(listOf(ChatDelta.Kind.THINK, ChatDelta.Kind.TEXT), got.map { it.kind })
        assertEquals("整段思考", got[0].chunk)
        assertEquals("整段", got[1].chunk)
    }
}
