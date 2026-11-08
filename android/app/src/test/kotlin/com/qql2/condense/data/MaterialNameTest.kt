package com.qql2.condense.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 材料文件名的对抗测试（S110）。
 *
 * 名字是材料的**身份**：内核按名字判重、引文靠它对齐、列表按它过滤。
 * 所以这里专挑「看起来能过、实际会让材料消失或读不出来」的输入：
 *  - 以点开头 → 变成隐藏文件 → 列表把它过滤掉 → 用户以为材料没进去
 *  - emoji 截断 → 切出孤立代理对 → 文件名字节非法
 *  - 只有扩展名 → 名字退化成 ".md"
 */
class MaterialNameTest {

    private fun assertNoLoneSurrogate(s: String) {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c.isHighSurrogate()) {
                assertTrue("第 $i 位是孤立的高代理：$s", i + 1 < s.length && s[i + 1].isLowSurrogate())
                i += 2
            } else {
                assertFalse("第 $i 位是孤立的低代理：$s", c.isLowSurrogate())
                i += 1
            }
        }
    }

    @Test
    fun `以点开头的名字不能变成隐藏文件`() {
        // 列表用 startsWith(".") 过滤系统文件，所以材料名以点开头 = 材料直接消失
        for (raw in listOf(".md", "..md", ".hidden", "...", " .md")) {
            val name = MaterialName.finish(raw, "1234")
            assertFalse("「$raw」净化后是「$name」，会变成隐藏文件", name.startsWith("."))
            assertTrue("「$name」必须还是材料扩展名", name.endsWith(".md") || name.endsWith(".txt"))
        }
    }

    @Test
    fun `超长标题按字符截断不能切出孤立代理对`() {
        // emoji 是代理对（2 个 char），按 char 截断会把它劈开
        val raw = "a" + "😀".repeat(30) + "尾部"
        val name = MaterialName.finish(raw, "1234")
        assertNoLoneSurrogate(name)
        assertTrue("净化后不该超过 40 字 + 扩展名：${name.length}", name.length <= 44)
    }

    @Test
    fun `只有扩展名的输入要有实体名`() {
        val name = MaterialName.finish(".md", "1234")
        assertTrue("「$name」不能只剩扩展名", name.removeSuffix(".md").isNotBlank())
    }

    @Test
    fun `大写扩展名不该被再加一层`() {
        val name = MaterialName.finish("读书笔记.MD", "1234")
        assertFalse("「$name」不该变成 .MD.md（大小写不敏感的系统上会撞名）", name.endsWith(".MD.md"))
    }

    @Test
    fun `非法字符与换行都要换成空格`() {
        val name = MaterialName.finish("a/b\\c:d*e?f\"g<h>i|j\nk\tl", "1234")
        for (bad in listOf("/", "\\", ":", "*", "?", "\"", "<", ">", "|", "\n", "\r", "\t")) {
            assertFalse("「$name」里还有非法字符 $bad", name.contains(bad))
        }
        assertTrue(name.endsWith(".md"))
    }

    @Test
    fun `第一行是图片占位时改用下一行`() {
        val text = "〔图：架构图〕\n![](a.png)\n真正的标题\n正文"
        assertEquals("真正的标题.md", MaterialName.fromFirstLine(text, "1234"))
    }

    @Test
    fun `空正文退化成带时间戳的名字`() {
        val name = MaterialName.fromFirstLine("   \n\n", "1234")
        assertEquals("粘贴-1234.md", name)
        assertTrue(name.removeSuffix(".md").isNotBlank())
    }

    @Test
    fun `行首的 markdown 记号要剥掉`() {
        assertEquals("标题.md", MaterialName.fromFirstLine("## 标题\n正文", "1234"))
        assertEquals("引用标题.md", MaterialName.fromFirstLine("> 引用标题", "1234"))
    }

    @Test
    fun `名字结尾的空格和点要清掉`() {
        // Windows 会吃掉结尾的点和空格，同步到 PC 之后名字就变了
        val name = MaterialName.finish("标题.  ", "1234")
        assertFalse("「$name」结尾不该有点或空格", name.trimEnd() != name || name.removeSuffix(".md").trimEnd().endsWith("."))
    }
}
