package com.qql2.condense.data

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 导入体积闸（S111）。
 *
 * 这里守的是「点错一个文件不会把 App 搞崩」：内核那条 2MB 上限在读完文件之后才生效，
 * 而读完文件本身就可能 OOM。所以闸必须在读之前。
 */
class ImportSizeTest {

    @Test
    fun `正好 2MB 要放行`() {
        assertNull(ImportSize.rejectIfTooBig(ImportSize.MAX_BYTES))
    }

    @Test
    fun `超出一个字节就要拒`() {
        val why = ImportSize.rejectIfTooBig(ImportSize.MAX_BYTES + 1)
        assertNotNull("超限必须拒", why)
        assertTrue("原因要说清多大：$why", why!!.contains("2.0MB"))
    }

    @Test
    fun `大小未知时不读整个文件`() {
        // 3MB 的流：读了也只能读 2MB 就停，返回 null 表示超限
        val big = ByteArrayInputStream(ByteArray(3 * 1024 * 1024) { 'a'.code.toByte() })
        assertNull("超过上限必须返回 null（不是读完整流再判）", ImportSize.readText(big))
    }

    @Test
    fun `上限内的流要正常读出来`() {
        val text = "第一行\n第二行"
        val got = ImportSize.readText(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)))
        assertEquals(text, got)
    }

    @Test
    fun `中文按 UTF-8 读写不能乱码`() {
        val text = "学习（内部模型的持久改变）——材料的提取"
        val got = ImportSize.readText(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)))
        assertEquals(text, got)
    }

    @Test
    fun `大小要写成人话`() {
        assertEquals("512B", ImportSize.human(512))
        assertEquals("3KB", ImportSize.human(3L * 1024))
        assertEquals("12.5MB", ImportSize.human((12.5 * 1024 * 1024).toLong()))
    }
}
