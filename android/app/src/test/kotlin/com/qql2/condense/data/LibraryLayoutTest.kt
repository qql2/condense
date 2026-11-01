package com.qql2.condense.data

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 老布局 → 平行布局（S24）的迁移逻辑测试。
 *
 * 这类测试的价值不在「证明它能跑」，而在**钉住失败形态**：搬一半、搬第二次、
 * 覆盖已有数据——每一条都是数据丢失的入口。用真实临时目录，不 mock File。
 */
class LibraryLayoutTest {

    private fun tmp(): File = Files.createTempDirectory("condense-layout").toFile()

    private fun mkNode(dir: File, name: String) {
        dir.mkdirs()
        File(dir, "$name.md").writeText("title: $name\n")
    }

    @Test
    fun `老布局整体搬进 repos_default`() {
        val base = tmp()
        mkNode(File(base, "nodes"), "甲")
        mkNode(File(base, "nodes"), "乙")
        File(base, "raw").mkdirs()
        File(base, "raw/材料.md").writeText("x")
        File(base, "goals.json").writeText("{\"goals\":[]}")

        val r = migrateLegacyLayout(base)

        assertTrue("不该失败：${r.failed}", r.failed == null)
        assertEquals(listOf("nodes", "raw", "goals.json"), r.moved)
        // 根上只剩 repos
        assertEquals(listOf("repos"), base.list()!!.sorted())
        val def = File(base, "repos/default")
        assertEquals(2, File(def, "nodes").list()!!.count { it.endsWith(".md") })
        assertTrue(File(def, "raw/材料.md").isFile)
        assertTrue(File(def, "goals.json").isFile)
    }

    @Test
    fun `再跑一次什么都不做`() {
        val base = tmp()
        mkNode(File(base, "nodes"), "甲")
        migrateLegacyLayout(base)

        val again = migrateLegacyLayout(base)

        assertTrue("已经迁过就必须跳过", again.skipped)
        assertTrue(again.moved.isEmpty())
        // 不能因为第二次迁移把数据搬到别处
        assertEquals(1, File(base, "repos/default/nodes").list()!!.count { it.endsWith(".md") })
    }

    @Test
    fun `目标已有数据时不覆盖`() {
        val base = tmp()
        mkNode(File(base, "nodes"), "旧的")
        // 目标先有（比如同步先下来了）
        val def = File(base, "repos/default/nodes")
        mkNode(def, "新的")

        val r = migrateLegacyLayout(base)

        assertTrue("目标已有 nodes 就该整个跳过，绝不能覆盖", r.skipped)
        val names = File(base, "repos/default/nodes").list()!!.sorted()
        assertEquals(listOf("新的.md"), names)
        // 老数据原地不动（用户自己决定去留）
        assertTrue(File(base, "nodes/旧的.md").isFile)
    }

    @Test
    fun `名字校验挡住路径穿越`() {
        listOf("..", "a/b", "", "  ", "x".repeat(33)).forEach { bad ->
            val err = runCatching { LibraryRoot.validateName(bad) }.exceptionOrNull()
            assertTrue("「$bad」必须被拒绝", err != null)
        }
        assertEquals("我的库-1", LibraryRoot.validateName("  我的库-1  "))
    }
}
