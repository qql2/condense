package com.qql2.condense.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S251：聊天 Markdown 排版（参考 ChatGPT）的解析口径。
 *
 * 锁的是「模型天然会写的结构要真的排出来，且标记本身不能露在字里」：
 * 标题 / 粗体 / 列表 / 表格 / 引用 / 分隔线，以及流式半截 `**` 的容错。
 */
class ChatMdTest {

    @Test
    fun `标题粗体列表和表格解析成对应块`() {
        val blocks = ChatMd.parse(
            """
            # 最近三天的新闻

            正文里**重点**和`code`。

            - 第一条
            - 第二条

            1. 首项
            2. 次项

            | 列A | 列B |
            | --- | --- |
            | 值1 | 值2 |

            > 引用一句

            ---
            """.trimIndent(),
        )
        assertTrue(blocks[0] is ChatMdBlock.Heading)
        assertEquals(1, (blocks[0] as ChatMdBlock.Heading).level)
        assertEquals("最近三天的新闻", (blocks[0] as ChatMdBlock.Heading).text)
        assertTrue(blocks.any { it is ChatMdBlock.Paragraph && it.text.contains("**重点**") })
        val bullets = blocks.filterIsInstance<ChatMdBlock.Bullets>().single()
        assertEquals(listOf("第一条", "第二条"), bullets.items)
        val numbered = blocks.filterIsInstance<ChatMdBlock.Numbered>().single()
        assertEquals(listOf("1" to "首项", "2" to "次项"), numbered.items)
        val table = blocks.filterIsInstance<ChatMdBlock.Table>().single()
        assertEquals(listOf(listOf("列A", "列B"), listOf("值1", "值2")), table.rows)
        assertEquals("引用一句", blocks.filterIsInstance<ChatMdBlock.Quote>().single().text)
        assertTrue(blocks.last() is ChatMdBlock.Divider)
    }

    @Test
    fun `行内粗体不显示星号_不闭合的也不把标记露出来`() {
        assertEquals("这是重点。", ChatMd.inline("这是**重点**。").toString())
        assertEquals("计算 2 * 3 = 6", ChatMd.inline("计算 2 * 3 = 6").toString())
        assertEquals("the Camellia sinensis leaf", ChatMd.inline("the *Camellia sinensis* leaf").toString())
        assertEquals("流式半截重点", ChatMd.inline("流式半截**重点").toString())
        assertEquals("点我看文档", ChatMd.inline("点我[看文档](https://example.com)").toString())
        assertTrue("表格里的粗体星号也要拆掉", ChatMd.plain("**甲**").let { it == "甲" })
        assertFalse("拆完不能剩星号", ChatMd.plain("**甲**").contains("**"))
    }

    @Test
    fun `普通段落不被误判成列表`() {
        val blocks = ChatMd.parse("2026 年有 3 个变化。\n- 不是粗体也不是列表的情况：* 号前没有空格保留\n")
        // 第二行以 "- " 开头才是列表；这里为了中文说明保留为列表块，确认首段仍是段落
        assertTrue(blocks.first() is ChatMdBlock.Paragraph)
        assertEquals("2026 年有 3 个变化。", (blocks.first() as ChatMdBlock.Paragraph).text)
    }
}
