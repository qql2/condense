package com.qql2.condense.chat

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AI 对话 / AI 提取的健壮性（S80 测试）。
 *
 * 这些用例全部来自**真实网关与模型会干、但现有用例没覆盖**的形状，
 * 每条都对应一种用户可见的坏结果，而不是「返回值应当等于 X」：
 * - role 帧 / finish 帧给 `"content": null` → 回复里凭空多出 null
 * - 网关忽略 `stream:true` → 明明收到回复却报「一个字都没收到」
 * - 回复被 max_tokens 截断 → 该有的写入按钮不出现
 * - `"text": null` / `"question": null` → 一句「null」被写进正文、复习问句变 null
 * - `content` / `usage` 是数组 → 整段回复作废（不是降级，是抛异常）
 *
 * 最后两条是**回归保护**：加了「非 SSE 回退」之后，必须确认真正的 SSE
 * （含 event/id/注释行）仍然按帧读，没有被误判成整段 JSON。
 * 不发真实请求，全部走本地 HttpServer。
 */
class AiRobustnessTest {

    private var server: HttpServer? = null

    @After
    fun tearDown() {
        server?.stop(0)
        server = null
    }

    private fun serve(status: Int = 200, body: String, contentType: String = "application/json"): String {
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/v1/chat/completions") { ex ->
            ex.requestBody.readBytes()
            val b = body.toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", contentType)
            ex.sendResponseHeaders(status, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        s.start()
        server = s
        return "http://127.0.0.1:${s.address.port}/v1/chat/completions"
    }

    private val api0 = ChatApi("http://x", "k", "m")

    // ── 1) SSE 帧里的 null ─────────────────────────────────────────────

    @Test
    fun `content 为 null 的帧不能变成字符串 null`() {
        // OpenAI 的 role 首帧、DeepSeek 的 finish 帧都会这样写：content 是 null
        val role = """{"choices":[{"index":0,"delta":{"content":null,"role":"assistant"},"finish_reason":null}]}"""
        val fin = """{"choices":[{"index":0,"delta":{"content":null},"finish_reason":"stop"}]}"""
        assertEquals("role 帧不该取到内容", "", api0.extractDelta(role))
        assertEquals("finish 帧不该取到内容", "", api0.extractDelta(fin))
    }

    // ── 2) 网关不认 stream ─────────────────────────────────────────────

    @Test
    fun `网关忽略 stream 时_要退回非流式解析而不是报错`() {
        // 不少兼容层/代理对 stream:true 直接回一整段 JSON（Content-Type 也不是 SSE）
        val url = serve(
            body = """{"choices":[{"message":{"role":"assistant","content":"整段回复"}}]}""",
        )
        val r = ChatApi(url, "k", "m").complete(system = "s", user = "u", stream = true)
        assertTrue("应当解析出正文而不是失败：$r", r is ChatResult.Ok)
        assertEquals("整段回复", (r as ChatResult.Ok).reply)
    }

    // ── 3) 回复被 max_tokens 截断 ──────────────────────────────────────

    @Test
    fun `提案块被截断没收尾围栏_也要给出按钮`() {
        // 2000 字以后被 max_tokens 掐断，``` 没来得及写
        val reply = """
            这条我按你的说法写进去。

            ```condense
            {"op":"add_stmt","title":"学习","text":"学习是经验让内部模型发生持久改变。"}
        """.trimIndent()
        val (body, props) = Proposals.split(reply)
        assertEquals("截断的提案也该被认出来", 1, props.size)
        assertEquals("学习是经验让内部模型发生持久改变。", props[0].text)
        assertTrue("正文里不该再留 JSON：$body", !body.contains("\"op\""))
    }

    // ── 4) 提案里的 null ───────────────────────────────────────────────

    @Test
    fun `text 为 null 的提案不算提案`() {
        val (_, props) = Proposals.split("""好的。```condense
            {"op":"add_stmt","title":"学习","text":null}
            ```""")
        assertTrue("text 是 null 不该变成一句「null」", props.isEmpty())
    }

    @Test
    fun `question 为 null 的提案_问句留空而不是字符串 null`() {
        val (_, props) = Proposals.split("""好的。```condense
            {"op":"add_stmt","title":"学习","text":"学习是持久改变。","question":null}
            ```""")
        assertEquals(1, props.size)
        assertTrue(
            "question 不该变成字符串 null：${props[0].question}",
            props[0].question == null,
        )
    }

    @Test
    fun `absorbs 里的 null 不变成脚注 id`() {
        val (_, props) = Proposals.split("""```condense
            {"op":"absorb","title":"学习","text":"学习是持久改变。","absorbs":["s2",null]}
            ```""")
        assertEquals(1, props.size)
        assertEquals(listOf("s2"), props[0].absorbs)
    }

    // ── 5) content 是数组（注释说认，代码会抛） ────────────────────────

    @Test
    fun `content 是分段数组时_拼成正文而不是整段作废`() {
        val url = serve(
            body = """{"choices":[{"message":{"role":"assistant","content":[{"type":"text","text":"第一段"},{"type":"text","text":"，第二段"}]}}]}""",
        )
        val r = ChatApi(url, "k", "m").complete(system = "s", user = "u")
        assertTrue("数组格式的 content 不该让整段回复作废：$r", r is ChatResult.Ok)
        assertEquals("第一段，第二段", (r as ChatResult.Ok).reply)
    }

    @Test
    fun `content 是字符串数组时也能拼`() {
        val url = serve(body = """{"choices":[{"message":{"content":["上半句","下半句"]}}]}""")
        val r = ChatApi(url, "k", "m").complete(system = "s", user = "u")
        assertTrue("$r", r is ChatResult.Ok)
        assertEquals("上半句下半句", (r as ChatResult.Ok).reply)
    }

    // ── 6) 回退不能误伤真正的 SSE ─────────────────────────────────────

    @Test
    fun `标准 SSE 仍然按帧累加`() {
        val f1 = """{"choices":[{"delta":{"content":"第一段"}}]}"""
        val f2 = """{"choices":[{"delta":{"content":"第二段"}}]}"""
        val url = serve(
            contentType = "text/event-stream",
            body = "data: $f1\n\ndata: $f2\n\ndata: [DONE]\n\n",
        )
        val r = ChatApi(url, "k", "m").complete(system = "s", user = "u", stream = true)
        assertTrue("正常流式不该被判成非流式：$r", r is ChatResult.Ok)
        assertEquals("第一段第二段", (r as ChatResult.Ok).reply)
    }

    @Test
    fun `SSE 带 event 行时仍按流式读`() {
        val f1 = """{"choices":[{"delta":{"content":"带 event 的回复"}}]}"""
        val url = serve(
            contentType = "text/event-stream",
            body = ": 心跳\nevent: message\nid: 1\ndata: $f1\n\ndata: [DONE]\n\n",
        )
        val r = ChatApi(url, "k", "m").complete(system = "s", user = "u", stream = true)
        assertTrue("event/id 都是合法 SSE 行：$r", r is ChatResult.Ok)
        assertEquals("带 event 的回复", (r as ChatResult.Ok).reply)
    }

    // ── 7) usage 只是记账，不该有权力毁掉正文 ──────────────────────────

    @Test
    fun `usage 字段形状意外时_正文还是要拿到`() {
        val url = serve(
            body = """{"choices":[{"message":{"content":"正文还在"}}],"usage":{"prompt_tokens":[1,2],"completion_tokens":7}}""",
        )
        val r = ChatApi(url, "k", "m").complete(system = "s", user = "u")
        assertTrue("usage 只是记账，不该让整段回复作废：$r", r is ChatResult.Ok)
        assertEquals("正文还在", (r as ChatResult.Ok).reply)
    }

    @Test
    fun `非流式 content 为 null 时不该变成字符串 null`() {
        val url = serve(
            body = """{"choices":[{"message":{"content":null,"reasoning_content":"想了一下"}}]}""",
        )
        val r = ChatApi(url, "k", "m").complete(system = "s", user = "u")
        // S92 改判：正文为 null 是**失败**，不是"退到 reasoning 说一句然后把那句话当答案"。
        // 后者害过用户一次——命名把它当文件名存了。
        assertTrue("content 为 null 不能算成功：$r", r is ChatResult.Fail)
        val why = (r as ChatResult.Fail).reason
        assertTrue("不该出现字面量 null：$why", !why.contains("null"))
        assertTrue("原因要能看懂：$why", why.contains("思考"))
    }
}
