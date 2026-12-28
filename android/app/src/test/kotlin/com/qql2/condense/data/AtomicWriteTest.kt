package com.qql2.condense.data

import com.qql2.condense.test.TestDirs
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test

/**
 * 原子写的两条契约：**内容整份换掉**、**mtime 必须是新的**。
 *
 * 第二条是真机上踩出来的。同一个节点被改过之后，**大小和 mtime 都可能不变**：
 * `候选` → `正式` 都是 6 字节，size 一样；真机上 mtime 还停在几天前，只有 ctime 变了。
 *
 * 为什么这条不能将就——mtime 是「这个文件变过」的**唯一**判据：
 *  - 微力同步按 size + mtime 决定传不传，它不变就等于没改过；
 *  - `KnowledgeStore.Fingerprint` 也是 `(name, lastModified, length)`，它不变缓存就不失效。
 *
 * 两处都是**不报错**的错。所以契约写死在这里：写完 mtime 就是现在，
 * 由 [FsUtil.atomicWrite] 自己兜（文件系统不保证）。
 */
class AtomicWriteTest {

    private fun tempDir(): File = java.nio.file.Files.createTempDirectory("condense-atomic").toFile()

    @Test
    fun `同长度改写之后 mtime 必须是新的`() {
        val dir = tempDir()
        val f = File(dir, "节点.md")
        f.writeText("候选内容")
        val old = System.currentTimeMillis() - 3L * 24 * 3600 * 1000
        f.setLastModified(old)
        val baseline = f.lastModified()
        assertTrue("前提：mtime 得真的停在几天前（当前 $baseline）", baseline < System.currentTimeMillis() - 3600_000)

        val sizeBefore = f.length()
        FsUtil.atomicWrite(f, "正式内容", "test")

        // 「候选内容」和「正式内容」都是 4 个字 / 12 字节——这正是最难发现的那种改动
        assertEquals("长度不该变（变了就不是这个坑了）", sizeBefore, f.length())
        assertEquals("正式内容", f.readText())
        assertTrue(
            "mtime 没更新（还是 $baseline），同步工具和缓存都会当它没变过",
            f.lastModified() > baseline + 60_000,
        )
    }

    @Test
    fun `写完不留临时文件`() {
        val dir = tempDir()
        val f = File(dir, "节点.md")
        f.writeText("原文")
        FsUtil.atomicWrite(f, "新文", "test")
        assertEquals(listOf("节点.md"), dir.list()?.sorted())
    }

    @Test
    fun `写失败要把临时文件收走`() {
        // S268：本机文件系统会"删了返回成功、文件还在"（同步盘+过滤驱动），这条断言在这类机器上必假红，跳过而不是赖代码
        Assume.assumeTrue("本机删除不可靠，跳过", TestDirs.canDeleteFiles)
        val dir = tempDir()
        File(dir, "节点.md").writeText("原文")
        // 目标是个目录时 rename 必失败。失败路径上最危险的不是「没写成」，
        // 是**半截临时文件留在 nodes/ 里**——它会被当节点读进去。
        val asDir = File(dir, "冲突名.md").apply { mkdirs() }
        assertTrue("写到目录上应当失败", runCatching { FsUtil.atomicWrite(asDir, "x", "test") }.isFailure)
        val leftovers = dir.list()?.filter { ".tmp." in it }.orEmpty()
        assertEquals("临时文件没被收走：$leftovers", emptyList<String>(), leftovers)
        assertEquals("原文", File(dir, "节点.md").readText())
    }
}
