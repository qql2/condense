package com.qql2.condense.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 导入的三条判据（S9-3）。
 *
 * 导入是「外部文件第一次进知识库」的入口，它的失败方式都比「不让导入」更糟：
 *  - 半解析的东西写进去 → 库里多一条打不开的脏数据，还会被微力同步到每台设备；
 *  - 撞名就另存「名字 2」 → 库里有**两个同标题节点**，而写操作按 title 反推路径，
 *    只会命中其中一个（这是本项目最著名的静默 bug 入口）。
 *
 * 所以：能解析才写、撞名就跳过、失败要带原因。
 */
class NodeImportTest {

    private fun tempDir(): File = java.nio.file.Files.createTempDirectory("condense-import").toFile()

    private fun nodeMd(title: String, statement: String = "一句话。"): String = """
        ---
        title: $title
        status: 正式
        ---

        # $title

        $statement[^a]

        [^a]: ai_written · 2026-10-22T21:32 · m
    """.trimIndent()

    @Test
    fun `能解析的节点会被写进去，内容逐字节不变`() {
        val dir = tempDir()
        val md = nodeMd("导入的节点")
        val r = NodeImport.importAll(dir, listOf("随便什么名.md" to md))

        assertTrue("应该成功：${r.failed}", r.ok)
        assertEquals(listOf("导入的节点"), r.added)
        // 文件名按 **title** 生成，不是按原文件名——否则库里会出现「文件名和 title 不一致」
        val f = NodeWrite.nodeFile(dir, "导入的节点")
        assertTrue("文件应该落在 nodes/ 里：$f", f.exists())
        assertEquals("导入不做格式归一，原文进去原文出来", md, f.readText())
    }

    @Test
    fun `已有同名节点就跳过，绝不另存成名字2`() {
        val dir = tempDir()
        NodeImport.importAll(dir, listOf("a.md" to nodeMd("撞名的节点")))
        val before = File(dir, "撞名的节点.md").readText()

        val r = NodeImport.importAll(dir, listOf("a.md" to nodeMd("撞名的节点", "另一句话。")))

        assertTrue("不许成功（成功就意味着库里有两个同标题节点）", !r.ok)
        assertEquals("不该新增任何节点", 0, r.added.size)
        assertTrue("原因要说人话：${r.failed}", r.failed[0].second.contains("同名"))
        assertEquals("原文件不能被覆盖", before, File(dir, "撞名的节点.md").readText())
        // 关键：目录里仍然只有一个 md
        assertEquals(1, dir.listFiles { f -> f.name.endsWith(".md") }!!.size)
    }

    @Test
    fun `不是节点文件就不写盘，并且报出原因`() {
        val dir = tempDir()
        val r = NodeImport.importAll(
            dir,
            listOf("笔记.md" to "# 随便一篇 markdown\n\n没有 frontmatter，也没有脚注。"),
        )

        assertTrue("不能成功", !r.ok)
        assertEquals(0, r.added.size)
        assertEquals(0, dir.listFiles { f -> f.name.endsWith(".md") }?.size ?: 0)
        assertTrue("失败要带原因，不能只说「失败了」", r.failed[0].second.isNotBlank())
    }

    @Test
    fun `一批里有好的有坏的，好的照进，坏的报原因`() {
        val dir = tempDir()
        val r = NodeImport.importAll(
            dir,
            listOf(
                "好.md" to nodeMd("好节点"),
                "坏.md" to "没有 frontmatter",
            ),
        )

        assertEquals(listOf("好节点"), r.added)
        assertEquals(1, r.failed.size)
        assertEquals("坏.md", r.failed[0].first)
    }
}
