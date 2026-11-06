package com.qql2.condense.chat

import com.qql2.condense.data.MaterialName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 材料名规则与「AI 起的名字怎么收拾」的单测（S31）。
 *
 * 为什么值得写测试：名字是材料的身份——内核按它判重，引文按它指回原文。
 * 这里放过去的每一个脏字符，都会变成一条指向不存在文件的引文。
 * 而模型输出是不可控的，能测的只有**闸门**：`parse` 是最容易被模型糊一脸的地方。
 */
class NamingTest {

    private val stamp = "1102-1050"

    /* ── MaterialName：默认名与清洗 ── */

    @Test
    fun `首行推名，去掉 markdown 行首记号`() {
        assertEquals("手部追踪原理.md", MaterialName.fromFirstLine("## 手部追踪原理\n正文…", stamp))
        assertEquals("手部追踪原理.md", MaterialName.fromFirstLine("\n\n> 手部追踪原理", stamp))
        assertEquals("手部追踪原理.md", MaterialName.fromFirstLine("- 手部追踪原理", stamp))
    }

    @Test
    fun `首行是空行时往下找`() {
        assertEquals("第二行才是标题.md", MaterialName.fromFirstLine("\n  \n第二行才是标题", stamp))
    }

    @Test
    fun `一个字都没有时用时间戳兜底`() {
        assertEquals("粘贴-$stamp.md", MaterialName.fromFirstLine("   \n\n ", stamp))
    }

    @Test
    fun `非法字符换空格，斜杠不会造出子目录`() {
        assertEquals("a b c.md", MaterialName.finish("a/b:c", stamp))
        assertEquals("a b.md", MaterialName.finish("a\\b", stamp))
    }

    @Test
    fun `自己写了扩展名就不再叠一层`() {
        assertEquals("笔记.txt", MaterialName.finish("笔记.txt", stamp))
        assertEquals("笔记.md", MaterialName.finish("笔记.md", stamp))
        assertEquals("笔记.md", MaterialName.finish("笔记", stamp))
    }

    /* ── Naming.parse：模型输出 → 文件名 ── */

    @Test
    fun `干净的一行直接用`() {
        assertEquals("手部追踪的光学原理.md", Naming.parse("手部追踪的光学原理", stamp))
    }

    @Test
    fun `带前后空行也认第一行`() {
        assertEquals("手部追踪的光学原理.md", Naming.parse("\n\n  手部追踪的光学原理  \n", stamp))
    }

    @Test
    fun `削掉前缀标签`() {
        assertEquals("手部追踪的光学原理.md", Naming.parse("文件名：手部追踪的光学原理", stamp))
        assertEquals("手部追踪的光学原理.md", Naming.parse("标题是: 手部追踪的光学原理", stamp))
        assertEquals("手部追踪的光学原理.md", Naming.parse("名称：手部追踪的光学原理。", stamp))
    }

    @Test
    fun `削掉各种包裹符号与结尾标点`() {
        assertEquals("手部追踪的光学原理.md", Naming.parse("「手部追踪的光学原理」", stamp))
        assertEquals("手部追踪的光学原理.md", Naming.parse("《手部追踪的光学原理》", stamp))
        assertEquals("手部追踪的光学原理.md", Naming.parse("“手部追踪的光学原理”", stamp))
        assertEquals("手部追踪的光学原理.md", Naming.parse("`手部追踪的光学原理`", stamp))
        assertEquals("手部追踪的光学原理.md", Naming.parse("\"手部追踪的光学原理\"。", stamp))
    }

    @Test
    fun `模型自己带了扩展名也不叠`() {
        assertEquals("手部追踪的光学原理.md", Naming.parse("手部追踪的光学原理.md", stamp))
        assertEquals("手部追踪.txt", Naming.parse("手部追踪.txt", stamp))
    }

    @Test
    fun `空回答与纯空白判失败`() {
        assertNull(Naming.parse("", stamp))
        assertNull(Naming.parse("   \n\t ", stamp))
        // 只有包裹符号，削完是空的
        assertNull(Naming.parse("「」", stamp))
    }

    @Test
    fun `长篇解释判失败，让调用方退回首行名`() {
        val chatty = "这段文字讲的是 XREAL 系列 AR 眼镜在跨平台 SDK 上的渲染指标采集方式，" +
            "包括头盔侧的 postPrd / postPrdA 两帧时间戳如何对齐"
        assertNull(Naming.parse(chatty, stamp))
    }

    @Test
    fun `用户消息只取开头，并说明后面还有`() {
        val long = "标题\n" + "正文".repeat(1000)
        val msg = Naming.user(long)
        assertTrue("应以「材料开头：」起手", msg.startsWith("材料开头："))
        assertTrue("长文本要告诉模型后面被截断了", msg.contains("后面还有"))
        assertTrue("别把整篇文章发过去：实际 ${msg.length} 字", msg.length < Naming.HEAD_CHARS + 100)
    }

    @Test
    fun `纯图片占位不当标题`() {
        // S36：从网页粘来的第一行常常是图注占位，拿它当文件名谁也认不出
        assertEquals("手部追踪原理.md", MaterialName.fromFirstLine("〔图：架构图〕\n手部追踪原理", stamp))
        assertEquals("手部追踪原理.md", MaterialName.fromFirstLine("![](a.png)\n手部追踪原理", stamp))
    }

    @Test
    fun `系统提示语不许当文件名`() {
        // S92 真机事故：命名只给 32 token，思考把配额吃光，ChatApi 把这句话当正文返回，
        // 于是材料被存成 `模型只返回了思考过程，没有正式回答.md`。
        assertNull(Naming.parse("（模型只返回了思考过程，没有正式回答）\n我先想了想", stamp))
        assertNull(Naming.parse("（模型返回了空回复）", stamp))
        assertNull(Naming.parse("模型报错：{...}", stamp))
        assertNull(Naming.parse("模型返回了空回复", stamp))
    }

    @Test
    fun `正常的短标题仍然通过`() {
        assertEquals("手部追踪原理.md", Naming.parse("手部追踪原理", stamp))
        assertEquals("手部追踪原理.md", Naming.parse("「手部追踪原理」", stamp))
        assertEquals("手部追踪原理.md", Naming.parse("文件名：手部追踪原理。", stamp))
    }
}
