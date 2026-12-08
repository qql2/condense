package com.qql2.condense.chat

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 起名全链路（S31）：请求形状 → 假端点 → 解析成文件名。
 *
 * 为什么要有这一条：`Naming.parse` 的单测只能证明「给了脏回答能洗」，证明不了
 * **这条链路真的会发出去、发出去的形状对、回来的东西进得了 parse**。
 * 而 adb 没法在设备上稳定输入 120 字以上的中文（`input text` 会掉字符），
 * 所以设备上只验到「退回首行名」那一条分支。
 *
 * 假端点跑在本机随机端口：不联网、不花钱、不依赖 key。
 */
class NamingEndToEndTest {

    @Test
    fun `起名全链路_请求形状对_脏回答能洗成文件名`() {
        val captured = AtomicReference<String>("")
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/chat/completions") { ex ->
            captured.set(ex.requestBody.readBytes().toString(Charsets.UTF_8))
            // 故意带上「」包裹：模型脏输出是常态，闸门要能洗掉
            val body = """{"choices":[{"message":{"role":"assistant","content":"「手部追踪的光学定位原理」"}}]}"""
            val bytes = body.toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val port = server.address.port
            val api = ChatApi("http://127.0.0.1:$port/v1/chat/completions", "test-key", "mock")
            val text = "Hand tracking uses optical sensors to capture the positions of the fingers " +
                "in space, then reconstructs a 21-joint skeleton and exposes it to developers " +
                "through the tracking subsystem. Latency matters more than accuracy here."

            // 与生产调用点一致（DataScreen 起名那段）：起名显式关思考，
            // 别让「complete 默认开」把这条测试的请求形状带偏。
            val r = api.complete(Naming.SYSTEM, Naming.user(text), Naming.MAX_TOKENS, 5_000, thinking = false)
            assertTrue("假端点应该回 Ok，实际：$r", r is ChatResult.Ok)

            val name = Naming.parse((r as ChatResult.Ok).reply, "1102-1100")
            assertEquals("手部追踪的光学定位原理.md", name)

            // 请求体：系统提示词在、正文开头在、token 预算被控住
            val req = captured.get()
            assertTrue("系统提示词必须发出去", req.contains("起一个文件名"))
            assertTrue("正文开头必须发出去", req.contains("Hand tracking uses optical sensors"))
            // 2026-12-08：统一拉满（见 ChatApi.MAX_OUTPUT_TOKENS）。输出长度靠提示词，
            // 不靠掐配额——思考与正文共用 max_tokens，掐小了一定会在某次长输入上翻车。
            assertTrue(
                "起名也要用统一上限：$req",
                req.contains("\"max_tokens\":${ChatApi.MAX_OUTPUT_TOKENS}"),
            )
        } finally {
            server.stop(0)
        }
    }
}
