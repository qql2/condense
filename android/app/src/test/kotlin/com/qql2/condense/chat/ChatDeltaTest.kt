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
}
