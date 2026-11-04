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
    fun `content 为空但只有思考过程时要说清楚`() {
        val url = startServer(
            200,
            """{"choices":[{"message":{"role":"assistant","content":null,"reasoning_content":"我先想了想"}}]}""",
        )
        val r = ChatApi(url, "k", "m").chat("s", emptyList(), "q")
        assertTrue(r is ChatResult.Ok)
        val t = (r as ChatResult.Ok).reply
        // 静默返回空串最糟：用户会以为模型不想回答
        assertTrue("应提示只有思考过程：$t", t.contains("只返回了思考过程"))
        assertTrue("应带上思考内容：$t", t.contains("我先想了想"))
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
}
