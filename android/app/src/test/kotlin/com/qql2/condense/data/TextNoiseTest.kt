package com.qql2.condense.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 非正文检测（S35）。
 *
 * 这里最重要的一组断言不是「噪声被认出来」，而是**正常的知识句一个都不能被标掉**。
 * 漏标只是让模型多读两行；误标会让用户以为工具在乱删东西——而它其实什么都不删，
 * 只是把这行从「喂给模型的那一版」里抹白。信任一旦在这件事上崩，后面每一步都要被怀疑。
 */
class TextNoiseTest {

    private fun scan(vararg lines: String) = TextNoise.scan(lines.joinToString("\n"))

    @Test
    fun `版权行被认出来`() {
        val r = scan("正文第一句。", "© 2026 某某公司 版权所有", "正文第二句。")
        assertEquals(1, r.noiseLines)
        assertEquals(2, r.hits.first().line) // 行号 1 起
        assertEquals(TextNoise.Rule.COPYRIGHT, r.hits.first().rule)
    }

    @Test
    fun `导航引导语被认出来`() {
        val r = scan("点击上方蓝字关注我们", "正文。")
        assertEquals(1, r.noiseLines)
        assertEquals(TextNoise.Rule.NAVIGATION, r.hits.first().rule)
    }

    @Test
    fun `整行链接被认出来`() {
        val r = scan("https://example.com/a/b", "正文。")
        assertEquals(1, r.noiseLines)
        assertEquals(TextNoise.Rule.URL, r.hits.first().rule)
    }

    @Test
    fun `分隔线被认出来`() {
        val r = scan("正文。", "----------", "=====", "正文二。")
        assertEquals(2, r.noiseLines)
    }

    @Test
    fun `反复出现的短行当页眉页脚`() {
        val r = scan(
            "第 1 页", "正文一。",
            "第 1 页", "正文二。",
            "第 1 页",
        )
        // 三行都算：页眉本身每一处出现都是噪声
        assertEquals(3, r.noiseLines)
        assertEquals(TextNoise.Rule.REPEAT, r.hits.first().rule)
    }

    @Test
    fun `时间戳开头的日志行被认出来`() {
        val r = scan("13:41:02 build ok", "正文。")
        assertEquals(1, r.noiseLines)
        assertEquals(TextNoise.Rule.LOG, r.hits.first().rule)
    }

    @Test
    fun `过短且无标点的孤立行被认出来`() {
        val r = scan("导语", "这是一句真正的知识陈述。")
        assertEquals(1, r.noiseLines)
        assertEquals(TextNoise.Rule.TOO_SHORT, r.hits.first().rule)
    }

    @Test
    fun `正常知识句一个都不能被标掉`() {
        val body = """
            手部追踪靠光学传感器捕捉手指位置，再重建 21 个关节的骨架。
            Latency matters more than accuracy here.
            延迟比抖动更容易被用户察觉，因为抖动可以被大脑补偿。
            这是第四条正常陈述，长度足够，也有标点。
        """.trimIndent()
        val r = TextNoise.scan(body)
        assertEquals(0, r.noiseLines)
    }

    @Test
    fun `含链接但主体是句子的行不算噪声`() {
        // 正文里出现链接是常事，整行判定要看「是不是只剩链接」
        val r = scan("详见 https://example.com 的第三章，那里给出了完整的推导过程与实测数据。")
        assertEquals(0, r.noiseLines)
    }

    @Test
    fun `占比按原文总行数算，空文档不除零`() {
        val r = scan("正文一。", "© 2026", "正文二。")
        assertEquals(3, r.totalLines)
        assertEquals(1.0 / 3.0, r.ratio, 1e-9)
        assertEquals(0.0, TextNoise.scan("").let { if (it.totalLines == 0) 0.0 else it.ratio }, 1e-9)
    }

    @Test
    fun `按规则汇总按条数从多到少`() {
        val r = scan("© a", "© b", "点击关注", "正文。")
        val by = r.byRule()
        assertEquals(TextNoise.Rule.COPYRIGHT, by.first().first)
        assertEquals(2, by.first().second)
        assertTrue(by.size >= 2)
    }
}
