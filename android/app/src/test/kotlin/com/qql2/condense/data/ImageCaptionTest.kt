package com.qql2.condense.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 图注捞取（S36）。
 *
 * 两条底线在这里测出来：
 *  1. **不能把文件名当图注**（`img_001.png` 进正文就是垃圾）；
 *  2. **不能猜位置**：HTML 的图注一律追加在末尾，正文里原有的 markdown 图就地换。
 */
class ImageCaptionTest {

    @Test
    fun `从 HTML 里按顺序取 alt`() {
        val html = """
            <p>正文</p>
            <img src="a.png" alt="XREAL 三层渲染管线">
            <img src="b.png" alt='帧提交顺序'>
        """.trimIndent()
        assertEquals(listOf("XREAL 三层渲染管线", "帧提交顺序"), ImageCaption.fromHtml(html))
    }

    @Test
    fun `文件名式的 alt 不算图注`() {
        val html = """<img src="a.png" alt="img_001"><img src="b.png" alt="image-2">"""
        assertTrue(ImageCaption.fromHtml(html).isEmpty())
    }

    @Test
    fun `空 alt 与单字被跳过`() {
        val html = """<img src="a.png" alt=""><img src="b.png" alt="图">"""
        assertTrue(ImageCaption.fromHtml(html).isEmpty())
    }

    @Test
    fun `同一张图重复贴两次只留一条`() {
        val html = """<img alt="架构图"><img alt="架构图">"""
        assertEquals(listOf("架构图"), ImageCaption.fromHtml(html))
    }

    @Test
    fun `没有 HTML 时返回空而不是崩`() {
        assertTrue(ImageCaption.fromHtml(null).isEmpty())
        assertTrue(ImageCaption.fromHtml("").isEmpty())
        assertTrue(ImageCaption.fromHtml("纯文字，没有图").isEmpty())
    }

    @Test
    fun `markdown 图片就地换成图注`() {
        val (text, n) = ImageCaption.inlineize("前一句。\n![注意力权重](https://a/b.png)\n后一句。")
        assertEquals(1, n)
        assertTrue(text.contains("〔图：注意力权重〕"))
        assertTrue("URL 必须被扔掉", !text.contains("https://a/b.png"))
    }

    @Test
    fun `没有 alt 的图片只留一个占位`() {
        val (text, n) = ImageCaption.inlineize("![](a.png)")
        assertEquals(1, n)
        assertEquals("〔图〕", text)
    }

    @Test
    fun `正文里没有图片语法时一个字都不改`() {
        val src = "这是一段普通正文，含 [链接](https://a) 但不是图片。"
        val (text, n) = ImageCaption.inlineize(src)
        assertEquals(0, n)
        assertEquals(src, text)
    }

    @Test
    fun `追加段带序号，方便和原文的图对上`() {
        val block = ImageCaption.appendix(listOf("架构图", "时序图"))
        assertTrue(block.startsWith("\n\n〔图片说明〕\n"))
        assertTrue(block.contains("1. 架构图"))
        assertTrue(block.contains("2. 时序图"))
        assertEquals("", ImageCaption.appendix(emptyList()))
    }
}
