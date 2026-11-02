package com.qql2.condense.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 选文件时的名字归一（S37）。
 *
 * 这条是从一个真 bug 反推出来的：`uri.lastPathSegment` 在 SAF 里是 provider 的内部 id
 * （`msf:1000000184`），拿它当文件名 → 所有文件都「不是 .md/.txt」，一个也导不进来。
 * 所以这里钉死两件事：**扩展名大小写不敏感**、**`.markdown` 收成 `.md`**。
 */
class SafNameTest {

    @Test
    fun `普通 md 原样收`() {
        assertEquals("手部追踪.md", SafName.materialName("手部追踪.md"))
    }

    @Test
    fun `大写扩展名也收，统一成小写`() {
        assertEquals("README.md", SafName.materialName("README.MD"))
        assertEquals("笔记.md", SafName.materialName("笔记.Md"))
        assertEquals("笔记.txt", SafName.materialName("笔记.TXT"))
    }

    @Test
    fun `markdown 全称收成 md`() {
        assertEquals("长文.md", SafName.materialName("长文.markdown"))
        assertEquals("长文.md", SafName.materialName("长文.Markdown"))
    }

    @Test
    fun `别的类型不收`() {
        assertNull(SafName.materialName("报告.docx"))
        assertNull(SafName.materialName("图.png"))
        assertNull(SafName.materialName("没有扩展名"))
        assertNull(SafName.materialName(""))
        assertNull(SafName.materialName(null))
    }

    @Test
    fun `带路径的名字只取最后一段`() {
        assertEquals("a.md", SafName.materialName("Download/sub/a.md"))
        assertEquals("a.md", SafName.materialName("C:\\Users\\x\\a.md"))
    }

    @Test
    fun `provider 的内部 id 不会被当成文件名`() {
        // 这是线上真实出现过的形态：拿它当名字，扩展名检查必然失败
        assertNull(SafName.materialName("msf:1000000184"))
        assertNull(SafName.materialName("document/12345"))
    }
}
