package com.qql2.condense.data

import java.io.File
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 同步基线 + 改动包。
 *
 * 这块的判据只有一句话：**能不能准确说出「手机上哪些改动还没回传」**。
 * 说多了（把没改的算成改了）用户会不信，说少了（漏掉改动）就是丢数据。
 */
class SyncTest {

    private fun tempNodes(vararg files: Pair<String, String>): File {
        val root = java.nio.file.Files.createTempDirectory("condense-sync").toFile()
        val nodes = File(root, "nodes").apply { mkdirs() }
        for ((name, md) in files) File(nodes, name).writeText(md)
        return nodes
    }

    /* ── 指纹 ── */

    @Test
    fun `内容一样哈希一样_改一个字符就变`() {
        val nodes = tempNodes("甲.md" to "内容 A")
        val h1 = Sync.fingerprint(nodes)
        val h2 = Sync.fingerprint(nodes)
        assertEquals(h1, h2) // 稳定

        File(nodes, "甲.md").writeText("内容 B")
        val h3 = Sync.fingerprint(nodes)
        assertNotEquals(h1["甲.md"], h3["甲.md"])
    }

    @Test
    fun `指纹只收节点文件`() {
        val nodes = tempNodes("甲.md" to "x")
        File(nodes, "._甲.md").writeText("mac 元数据") // 必须被排除
        File(nodes, "readme.txt").writeText("不是节点")
        val fp = Sync.fingerprint(nodes)
        assertEquals(setOf("甲.md"), fp.keys)
    }

    /* ── 差异 ── */

    @Test
    fun `差异分三类`() {
        val baseline = SyncBaseline(mapOf("甲.md" to "h1", "乙.md" to "h2", "丙.md" to "h3"), "2026-10-29T10:00")
        val current = mapOf(
            "甲.md" to "h1", // 没变
            "乙.md" to "CHANGED", // 改
            "丁.md" to "h4", // 新增
            // 丙.md 不见了 → 删除
        )
        val d = Sync.diff(baseline, current)
        assertEquals(listOf("丁.md"), d.added)
        assertEquals(listOf("乙.md"), d.modified)
        assertEquals(listOf("丙.md"), d.deleted)
        assertEquals(3, d.total)
        assertEquals("要打包的只有新增+修改（删除的没内容）", listOf("丁.md", "乙.md"), d.toExport)
    }

    @Test
    fun `空基线时不做任何假设`() {
        // 从没建立过基线 → 不能把 537 个文件全算成「新增」，那比不给信息更糟
        val d = Sync.diff(SyncBaseline.EMPTY, mapOf("甲.md" to "h"))
        assertTrue(d.isEmpty)
    }

    @Test
    fun `没有任何变化时差异为空`() {
        val fp = mapOf("甲.md" to "h1")
        val d = Sync.diff(SyncBaseline(fp, "t"), fp)
        assertTrue(d.isEmpty)
    }

    /* ── 改动包 ── */

    @Test
    fun `包里含清单和改动文件_不含删除项`() {
        val nodes = tempNodes(
            "甲.md" to "甲的内容",
            "乙.md" to "乙的新内容",
            "丙.md" to "丙还在",
        )
        val dir = java.nio.file.Files.createTempDirectory("condense-export").toFile()
        val changes = ChangeSet(added = listOf("甲.md"), modified = listOf("乙.md"), deleted = listOf("丁.md"))
        val zip = Sync.buildZip(dir, nodes, changes)

        assertTrue(zip.isFile)
        ZipFile(zip).use { zf ->
            val names = zf.entries().toList().map { it.name }
            assertTrue("要有清单", names.contains("CHANGES.md"))
            assertTrue(names.contains("nodes/甲.md"))
            assertTrue(names.contains("nodes/乙.md"))
            assertFalse("删除的没有内容可打", names.contains("nodes/丁.md"))

            val body = zf.getInputStream(zf.getEntry("nodes/乙.md")).readBytes().toString(Charsets.UTF_8)
            assertEquals("乙的新内容", body)

            val manifest = zf.getInputStream(zf.getEntry("CHANGES.md")).readBytes().toString(Charsets.UTF_8)
            assertTrue(manifest.contains("新增 1 · 修改 1 · 删除 1"))
            assertTrue("删除项要在清单里点名，否则 PC 端不知道要删", manifest.contains("丁.md"))
        }
    }

    @Test
    fun `清单说清楚怎么用和冲突怎么办`() {
        val m = Sync.manifest(ChangeSet(listOf("a.md"), emptyList(), emptyList()))
        assertTrue(m.contains("新增（直接放进 nodes/）"))
        assertTrue("要提醒先看 git status", m.contains("git status"))
        assertTrue("要提醒冲突由人看，不要机械覆盖", m.contains("不要机械覆盖"))
    }
}
