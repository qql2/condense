package com.qql2.condense.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [TextChunker] 的判据（S187）：切出来的段拼回去还是原文，且不留「只有标题的段」。
 *
 * 为什么这两条最重要：
 * - **拼回去等于原文** = 切段没有偷偷丢内容。丢内容是最难发现的一种错：
 *   界面报「完成」，知识库里少一段。
 * - **不以标题结尾** = 模型不会拿到一个只有 `## 某某` 的段去瞎编。
 */
class TextChunkerTest {

    private fun body(paras: Int, chars: Int): String =
        (1..paras).joinToString("\n\n") { i -> "第 $i 段：" + "知".repeat(chars) }

    @Test
    fun `短正文原样一段，不做任何改动`() {
        val text = "# 标题\n\n一小段话。"
        assertEquals(listOf(text), TextChunker.split(text))
    }

    @Test
    fun `长正文切段后拼回去等于原文`() {
        val text = body(12, 400)
        val chunks = TextChunker.split(text)
        assertTrue("应该切成多段：${chunks.size}", chunks.size > 1)
        assertEquals(text, chunks.joinToString("\n\n"))
    }

    @Test
    fun `每一段都不超过硬上限`() {
        val chunks = TextChunker.split(body(20, 500), target = 1_200, max = 2_000)
        chunks.forEach { assertTrue("段太长：${it.length}", it.length <= 2_000 + 8) }
    }

    @Test
    fun `标题跟着下一段走，不留只有标题的段`() {
        val text = buildString {
            append("前文。".repeat(400))
            append("\n\n## 只有标题的一段\n\n")
            append("正文在这里。".repeat(400))
        }
        val chunks = TextChunker.split(text)
        assertTrue(chunks.size > 1)
        chunks.forEach { c ->
            val lines = c.lines().filter { it.isNotBlank() }
            assertTrue("这一段只有标题：$c", lines.any { !it.trimStart().startsWith("#") })
        }
    }

    @Test
    fun `尾巴太短并进上一段`() {
        // 第一段刚好填满目标，第二段只有一句话 → 应该只剩一段。
        val text = "甲".repeat(1_100) + "\n\n" + "乙".repeat(100) + "\n\n" + "短。"
        val chunks = TextChunker.split(text, target = 1_200, max = 2_000, minTail = 320)
        assertEquals(1, chunks.size)
    }

    @Test
    fun `一整行超长（没有换行）也能切，且不丢字`() {
        val long = "这是一句没有换行的长文。".repeat(200) // 2400 字，单行
        val chunks = TextChunker.split(long, target = 1_200, max = 2_000)
        assertTrue(chunks.size >= 2)
        assertEquals(long, chunks.joinToString(""))
        chunks.forEach { assertTrue("段太长：${it.length}", it.length <= 2_000) }
    }
}
