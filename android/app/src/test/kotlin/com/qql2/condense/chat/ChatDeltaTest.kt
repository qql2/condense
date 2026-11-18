package com.qql2.condense.chat

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * SSE 增量解析（S63）。
 *
 * 这段是「流式能不能用」的地基：解析错一格，用户看到的就是乱码或者空。
 * 而线上跑一次要等几分钟、还要花一次钱——所以把各种帧形状都钉在这里。
 */
class ChatDeltaTest {

    private val api = ChatApi(endpoint = "http://x", apiKey = "k", model = "m")

    @Test
    fun `标准 OpenAI 增量帧`() {
        val frame = """{"id":"1","choices":[{"index":0,"delta":{"content":"知识"},"finish_reason":null}]}"""
        assertEquals("知识", api.extractDelta(frame))
    }

    @Test
    fun `只有 role 的首帧取不到内容，返回空串`() {
        val frame = """{"choices":[{"index":0,"delta":{"role":"assistant"},"finish_reason":null}]}"""
        assertEquals("", api.extractDelta(frame))
    }

    @Test
    fun `结束帧 finish_reason 后面没有 content`() {
        val frame = """{"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}"""
        assertEquals("", api.extractDelta(frame))
    }

    @Test
    fun `兼容层用 message_content 回帧也要认`() {
        val frame = """{"choices":[{"index":0,"message":{"content":"整段"}}]}"""
        assertEquals("整段", api.extractDelta(frame))
    }

    @Test
    fun `坏帧不抛，返回空串`() {
        assertEquals("", api.extractDelta("{半截"))
        assertEquals("", api.extractDelta("not json at all"))
        assertEquals("", api.extractDelta(""))
    }

    @Test
    fun `没有 choices 的帧（心跳、usage-only）返回空串`() {
        assertEquals("", api.extractDelta("""{"usage":{"prompt_tokens":10}}"""))
        assertEquals("", api.extractDelta("""{"choices":[]}"""))
    }

    @Test
    fun `换行与转义在 content 里要原样还原`() {
        val frame = """{"choices":[{"delta":{"content":"第一行\n第二行\t缩进"}}]}"""
        assertEquals("第一行\n第二行\t缩进", api.extractDelta(frame))
    }

    // ── S140：思考链路与正文必须分成两条流 ──────────────────────────────

    @Test
    fun `思考帧三种字段都要认`() {
        listOf(
            "reasoning_content" to "先看原文",
            "reasoning" to "再查概念",
            "thinking" to "最后落盘",
        ).forEach { (key, value) ->
            val frame = """{"choices":[{"delta":{"$key":"$value"}}]}"""
            assertEquals(ChatFrame("", value), api.extractFrame(frame))
            assertEquals("$key 不该混进正文", "", api.extractDelta(frame))
        }
    }

    @Test
    fun `正文帧不能混进思考`() {
        val frame = """{"choices":[{"delta":{"content":"答案"}}]}"""
        assertEquals(ChatFrame("答案", ""), api.extractFrame(frame))
    }

    @Test
    fun `同一帧既有思考又有正文时各归各`() {
        val frame = """{"choices":[{"delta":{"reasoning_content":"推一下","content":"结论"}}]}"""
        assertEquals(ChatFrame("结论", "推一下"), api.extractFrame(frame))
    }

    @Test
    fun `message 形状与分段数组形状也要认`() {
        assertEquals(
            ChatFrame("", "想了一下"),
            api.extractFrame("""{"choices":[{"message":{"reasoning_content":"想了一下"}}]}"""),
        )
        assertEquals(
            ChatFrame("分段答案", ""),
            api.extractFrame("""{"choices":[{"delta":{"content":["分段","答案"]}}]}"""),
        )
    }

    @Test
    fun `content 为 null 时不产生正文也不产生思考`() {
        val frame = """{"choices":[{"delta":{"content":null,"reasoning_content":null}}]}"""
        assertEquals(ChatFrame(), api.extractFrame(frame))
    }

    @Test
    fun `网关回整段 JSON 时思考也要能取出来`() {
        val body = """{"choices":[{"message":{"content":"整段","reasoning_content":"整段思考"}}]}"""
        assertEquals("整段思考", api.extractWholeReasoning(body))
        assertEquals("", api.extractWholeReasoning("""{"choices":[{"message":{"content":"x"}}]}"""))
    }

    @Test
    fun `整段JSON的三种思考字段与帧口径一致_S151`() {
        // S151 把 parsePayload / extractFrame / extractWholeReasoning 统一到 firstReasoning。
        // 这条守住整段路径也认三种字段，不能只有流式认。
        listOf("reasoning_content", "reasoning", "thinking").forEach { key ->
            val body = """{"choices":[{"message":{"content":"正文","$key":"整段思考"}}]}"""
            assertEquals("$key 整段路径没认", "整段思考", api.extractWholeReasoning(body))
        }
    }
}
