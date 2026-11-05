package com.qql2.condense.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 提案块解析（S68）。
 *
 * 这块的失败模式很具体：解析错了，用户要么看到一堆 JSON，要么得到一颗点了没反应的按钮。
 * 所以用例围绕「该抹的抹掉、该留的留住、坏块不许静默吞掉」。
 */
class ProposalsTest {

    @Test
    fun `没有提案块时原文不动`() {
        val reply = "整段回复，没有任何围栏。"
        val (body, props) = Proposals.split(reply)
        assertEquals(reply, body)
        assertTrue(props.isEmpty())
    }

    @Test
    fun `add_stmt 被摘出来，正文里不留围栏`() {
        val reply = """
            好的，这条我按你的说法写进去。

            ```condense
            {"op":"add_stmt","title":"学习","text":"学习是经验让内部模型发生持久改变。"}
            ```
        """.trimIndent()
        val (body, props) = Proposals.split(reply)
        assertEquals(1, props.size)
        assertEquals("学习是经验让内部模型发生持久改变。", props[0].text)
        assertTrue(props[0].absorbs.isEmpty())
        assertTrue("围栏要从正文里消失", !body.contains("```condense"))
        assertTrue(body.contains("按你的说法写进去"))
    }

    @Test
    fun `absorb 会带上被取代的脚注 id`() {
        val reply = """
            两条旧说法合并成一条。

            ```condense
            {"op":"absorb","title":"学习","text":"学习不是搬运知识，而是经验让内部模型发生持久改变。","absorbs":["s2","s5"]}
            ```
        """.trimIndent()
        val (_, props) = Proposals.split(reply)
        assertEquals(1, props.size)
        assertEquals(listOf("s2", "s5"), props[0].absorbs)
    }

    @Test
    fun `多个提案块各自成一条`() {
        val reply = """
            分两步改。

            ```condense
            {"op":"add_stmt","title":"学习","text":"第一条。"}
            ```

            ```condense
            {"op":"absorb","title":"学习","text":"第二条。","absorbs":["s1"]}
            ```
        """.trimIndent()
        val (_, props) = Proposals.split(reply)
        assertEquals(2, props.size)
        assertEquals("第一条。", props[0].text)
        assertEquals(listOf("s1"), props[1].absorbs)
    }

    @Test
    fun `坏 JSON 原样留在正文里`() {
        val reply = """
            改好了。

            ```condense
            {"op":"add_stmt","title":"学习","text":
            ```
        """.trimIndent()
        val (body, props) = Proposals.split(reply)
        assertTrue("解析不了就不该假装成功", props.isEmpty())
        assertTrue("模型说的话不能被 App 吞掉", body.contains("```condense"))
    }

    @Test
    fun `不认识的 op 不产出按钮`() {
        // 手机端没有 add_edge 的写回，认了就等于给一颗点了没反应的按钮
        val reply = """
            ```condense
            {"op":"add_edge","title":"学习","to":"记忆","type":"Use"}
            ```
        """.trimIndent()
        val (body, props) = Proposals.split(reply)
        assertTrue(props.isEmpty())
        assertTrue(body.contains("add_edge"))
    }

    @Test
    fun `空 text 不算提案`() {
        val reply = """
            ```condense
            {"op":"add_stmt","title":"学习","text":"   "}
            ```
        """.trimIndent()
        val (_, props) = Proposals.split(reply)
        assertTrue(props.isEmpty())
    }

    @Test
    fun `别的语言的围栏不受影响`() {
        val reply = """
            示例代码：

            ```json
            {"a":1}
            ```
        """.trimIndent()
        val (body, props) = Proposals.split(reply)
        assertTrue(props.isEmpty())
        assertTrue(body.contains("```json"))
    }
}
