package com.qql2.condense.chat

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 提取链路最前面那一跳：**网关回来的到底是什么**（S111）。
 *
 * 提取一次要花几十秒和真金白银，而失败最常见的现场不是模型答错，是**根本没答**：
 * 证书页、代理错误页、限流页、空 body。这些如果被当成「模型回复」送进解析，
 * 用户看到的是一句「解析失败：期望 { 得到 <」，完全不知道真正发生了什么。
 * 所以这里从 HTTP 层逐个钉住「什么样的响应算失败、失败原因要说人话」。
 */
class MaterialExtractHttpTest {

    private var server: HttpServer? = null

    @After
    fun tearDown() {
        server?.stop(0)
        server = null
    }

    private fun serve(
        status: Int = 200,
        body: String,
        contentType: String = "application/json",
    ): String {
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/v1/chat/completions") { ex ->
            ex.requestBody.readBytes()
            val b = body.toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", contentType)
            ex.sendResponseHeaders(status, if (b.isEmpty()) -1 else b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        s.start()
        server = s
        return "http://127.0.0.1:${s.address.port}/v1/chat/completions"
    }

    private fun reasonOf(r: ChatResult): String = when (r) {
        is ChatResult.Ok -> "OK:${r.reply.take(40)}"
        is ChatResult.Fail -> r.reason
    }

    // ── 1) 200 + 网页：证书/代理/限流都会这么干 ─────────────────────────

    @Test
    fun `200 返回 HTML 错误页_要报网关问题而不是解析问题`() {
        val html = "<html><head><title>502 Bad Gateway</title></head><body>nginx</body></html>"
        val url = serve(body = html, contentType = "text/html")
        val r = ChatApi(url, "k", "m").complete(system = "s", user = "u", stream = true)
        assertTrue("HTML 页面不能被当成模型回复：${reasonOf(r)}", r is ChatResult.Fail)
        val why = reasonOf(r)
        assertTrue(
            "失败原因要让人知道「回来的不是模型的话」：$why",
            why.contains("不是") || why.contains("网页") || why.contains("网关"),
        )
    }

    // ── 2) 200 + 空 body / 只有空白 ────────────────────────────────────

    @Test
    fun `200 空 body 必须是失败`() {
        val url = serve(body = "")
        val r = ChatApi(url, "k", "m").complete(system = "s", user = "u", stream = false)
        assertTrue("空 body 不能当成功：${reasonOf(r)}", r is ChatResult.Fail)
    }

    @Test
    fun `200 只有空白字符也必须是失败`() {
        val url = serve(body = "  \n\n \t  ")
        val r = ChatApi(url, "k", "m").complete(system = "s", user = "u", stream = false)
        assertTrue("纯空白不能当成功：${reasonOf(r)}", r is ChatResult.Fail)
    }

    // ── 3) 空 choices ──────────────────────────────────────────────────

    @Test
    fun `choices 为空数组必须是失败`() {
        val url = serve(body = """{"choices":[]}""")
        val r = ChatApi(url, "k", "m").complete(system = "s", user = "u", stream = true)
        assertTrue("没有 choices 就没有回答：${reasonOf(r)}", r is ChatResult.Fail)
    }

    // ── 4) 截断但有正文：要保住已写出来的部分（提取能救回来） ────────────

    @Test
    fun `finish_reason 是 length 但已有正文_要当成功`() {
        val body = """{"choices":[{"message":{"role":"assistant","content":"{\"nodes\":[]}"},"finish_reason":"length"}]}"""
        val url = serve(body = body)
        val r = ChatApi(url, "k", "m").complete(system = "s", user = "u", stream = false)
        assertTrue("截断但有正文要尽量救：${reasonOf(r)}", r is ChatResult.Ok)
        assertFalse("救回来的正文不能是空的", (r as ChatResult.Ok).reply.isBlank())
    }
}
