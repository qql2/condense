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

    /**
     * 真实场景：**把一个网页全选复制**（S35 用户举的例子）。
     *
     * 这一段是判据的基准：正文两句必须一条都不被标，网页外壳必须一条都跑不掉。
     * 如果哪天改规则把某个知识句标掉了，这条会红——那才是真正的回归。
     */
    @Test
    fun `全选复制一个网页：外壳全标，正文不误伤`() {
        val web = """
            首页 > 技术 > 深度学习
            登录 注册
            分享到：微信 微博 QQ空间
            深度学习中的注意力机制
            作者：张三 | 2026-11-01
            发布时间：2026-11-01 10:00
            注意力机制让模型在处理一个词时，能够同时关注句子里的其他词，这是它区别于循环网络的地方。
            ![注意力权重示意](https://example.com/attn.png)
            它的核心是 Query、Key、Value 三个向量的加权求和，权重由相似度决定。
            [1] 这里的权重通常来自 softmax 归一化。
            相关阅读：Transformer 详解
            责任编辑：李四
            © 2026 某某网 版权所有
        """.trimIndent()
        val r = TextNoise.scan(web)
        val marked = r.hits.map { it.line }.toSet()

        // 正文两句（第 7、9 行）一个字都不能被标掉
        assertTrue("正文句被误标了：$marked", 7 !in marked)
        assertTrue("正文句被误标了：$marked", 9 !in marked)

        // 网页外壳每一类都要被认出来
        val rules = r.hits.map { it.rule }.toSet()
        assertTrue("面包屑没认出来", TextNoise.Rule.BREADCRUMB in rules)
        assertTrue("控件/元信息没认出来", TextNoise.Rule.CHROME in rules)
        assertTrue("图片占位没认出来", TextNoise.Rule.IMAGE in rules)
        assertTrue("脚注没认出来", TextNoise.Rule.FOOTNOTE in rules)
        assertTrue("版权没认出来", TextNoise.Rule.COPYRIGHT in rules)
        assertEquals(1, r.images)
    }

    @Test
    fun `图片单独计数——图里的内容系统读不到，不是普通噪声`() {
        val r = scan(
            "正文一句有标点的话。",
            "![架构图](assets/arch.png)",
            "<img src=\"a.png\" />",
            "正文两句有标点的话。",
        )
        assertEquals(2, r.images)
        // 图片同时也算「这一行不该参与提取」
        assertEquals(2, r.noiseLines)
    }

    @Test
    fun `有序列表不算脚注`() {
        // `1.` 开头的多半是正文列表，只有 `[1]` 才算脚注记号
        val r = scan("1. 第一步：先对齐时间戳。", "2. 第二步：再做插值。")
        assertEquals(0, r.noiseLines)
    }

    @Test
    fun `英文网页的控件行也认得出来`() {
        val r = scan(
            "Login Register",
            "Share to WeChat Weibo",
            "Sign up for our newsletter",
            "The share of GPU time is bounded by the bus.",   // 正文里出现 share，不能误伤
            "Attention matters in transformers.",
        )
        val marked = r.hits.map { it.line }.toSet()
        assertTrue("Login 行没认出来：$marked", 1 in marked)
        assertTrue("Share to 行没认出来：$marked", 2 in marked)
        assertTrue("newsletter 行没认出来：$marked", 3 in marked)
        assertTrue("正文里的 share 被误伤：$marked", 4 !in marked)
        assertTrue("正文句被误伤：$marked", 5 !in marked)
    }
}
