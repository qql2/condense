package com.qql2.condense.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [TextChunker] 的判据（S192）：切出来的段拼回去还是原文，且不留「只有标题的段」。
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

    /* ── S236：段大小可调 ── */

    /**
     * 最关键的一条：默认档推出来的三件套必须**一字不差**等于旧常量。
     * 否则「升级后行为不变」就是空话——老用户的材料会被切成不同的段数。
     */
    @Test
    fun `默认 900 推出来的规格与旧常量一致`() {
        val l = ChunkLimits.of(TextChunker.TARGET)
        assertEquals(TextChunker.TARGET, l.target)
        assertEquals(TextChunker.MAX, l.max)
        assertEquals(TextChunker.MIN_TAIL, l.minTail)
    }

    @Test
    fun `超出范围的段大小被夹回边界`() {
        assertEquals(ChunkLimits.MIN_TARGET, ChunkLimits.of(0).target)
        assertEquals(ChunkLimits.MIN_TARGET, ChunkLimits.of(-500).target)
        assertEquals(ChunkLimits.MAX_TARGET, ChunkLimits.of(999_999).target)
    }

    /**
     * 上限必须跟着目标走。这是本改动最容易犯的错：target 调大、max 还是 1300，
     * `splitOversized` 会把每段又切回 1300，界面上设置「生效」了、实际请求还是老大小。
     */
    @Test
    fun `max 跟着 target 走——调大不会被旧上限切回去`() {
        val l = ChunkLimits.of(2_000)
        assertEquals(2_400, l.max)
        val chunks = TextChunker.split(body(20, 500), l) // 约 10k 字
        assertTrue("应该只有几段：${chunks.size}", chunks.size <= 7)
        chunks.forEach { assertTrue("段太长：${it.length}", it.length <= l.max + 8) }
    }

    @Test
    fun `段调小后尾段阈值跟着缩小`() {
        assertEquals(133, ChunkLimits.of(400).minTail)
        assertEquals(300, ChunkLimits.of(2_000).minTail)
    }

    /** 调小后同一篇材料必须切出**更多**段——否则「调小更稳」是假的。 */
    @Test
    fun `调小比调大切出更多段，且都拼得回原文`() {
        val text = body(12, 400)
        val small = TextChunker.split(text, ChunkLimits.of(400))
        val large = TextChunker.split(text, ChunkLimits.of(2_500))
        assertTrue("小段 ${small.size} 应多于大段 ${large.size}", small.size > large.size)
        assertEquals(text, small.joinToString("\n\n"))
        assertEquals(text, large.joinToString("\n\n"))
    }

    /**
     * S237「整篇」档：用户要的是「填满 1M 上下文、接近不分段」。
     * 判据就一条——**现实长度的材料不再被切成多段**，而且切出来的就是原文本身
     * （`split` 对不超上限的正文原样返回，一个字都不动）。
     */
    @Test
    fun `整篇档下现实长度的材料不再切段`() {
        val text = body(40, 500) // 约 2 万字，比现有最长材料还长
        val whole = TextChunker.split(text, ChunkLimits.of(ChunkLimits.WHOLE_TARGET))
        assertEquals(1, whole.size)
        assertEquals(text, whole[0])
    }

    /**
     * 「整篇」是独立语义，不能拿数值比较到处猜。`isWhole` 只认整篇档；
     * 曾经的 6000 上限（现在只是一个能设的中间值）不算整篇。
     */
    @Test
    fun `isWhole 只认整篇档`() {
        assertTrue(ChunkLimits.isWhole(ChunkLimits.WHOLE_TARGET))
        assertFalse(ChunkLimits.isWhole(6_000))
        assertFalse(ChunkLimits.isWhole(TextChunker.TARGET))
    }

    /** 超出上限（包括手输 999999）一律夹到整篇档，不能溢出成更离谱的值。 */
    @Test
    fun `超过整篇档的字数被夹到整篇`() {
        assertEquals(ChunkLimits.WHOLE_TARGET, ChunkLimits.of(999_999).target)
        assertEquals(ChunkLimits.WHOLE_TARGET, ChunkLimits.of(1_000_000).target)
    }

    /**
     * S237 兜底：整篇档失败后必须换回默认 900 重切。
     *
     * 不换的话 `chunks` 只有 1 段，兜底等于把那个几万字的大请求原样再买一次——
     * 「掐了会自动退回分段」就成了空话。这条是那句话的实现依据。
     */
    @Test
    fun `整篇档失败后的兜底会换回 900 切成多段`() {
        val text = body(40, 500) // 约 2 万字
        assertEquals(1, TextChunker.split(text, ChunkLimits.of(ChunkLimits.WHOLE_TARGET)).size)
        val retry = TextChunker.splitAsFallback(text)
        assertTrue("兜底应该切成多段：${retry.size}", retry.size > 10)
        assertEquals(text, retry.joinToString("\n\n"))
    }

    /** 短材料兜底仍只有 1 段：它本来就切不开，不能凭空多花钱。 */
    @Test
    fun `短材料的兜底仍是一段`() {
        val text = "# 标题\n\n一小段话。"
        assertEquals(listOf(text), TextChunker.splitAsFallback(text))
    }
}
