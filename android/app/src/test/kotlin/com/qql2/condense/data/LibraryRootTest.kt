package com.qql2.condense.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 目录迁移（S7-B）：私有 → 公共。
 *
 * 这段代码只在一个时刻跑一次，而且跑的时候**动的是用户全部的知识**。
 * 所以每条纪律都单独一条测试，尤其「不删源」——手机没有 git，删错了没退路。
 */
class LibraryRootTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun node(title: String): String = """
        ---
        title: $title
        status: 候选
        srs: {due: null, interval: 0, ease: 2.5, reps: 0}
        built:
        ---

        # $title

        一句话。[^s1]

        <!-- ── 脚注区：正文不显示，点角标才展开 ── -->

        [^s1]: user · 2026-10-20T10:00 · me
    """.trimIndent() + "\n"

    /* ────────────────── 正常路径 ────────────────── */

    @Test
    fun `搬到公共目录并且源文件一个不少`() {
        val from = tmp.newFolder("private")
        val to = File(tmp.newFolder("public"), "nodes")
        File(from, "甲.md").writeText(node("甲"))
        File(from, "乙.md").writeText(node("乙"))

        val r = migrateNodes(from, to)

        assertEquals(2, r.copied)
        assertEquals(null, r.failed)
        // 目标有内容且逐字节一致
        assertEquals(node("甲"), File(to, "甲.md").readText())
        // **源还在**：这是「可回滚」的兑现处，手机没有 git，删了就没了
        assertTrue("源文件被删了——没有退路了", File(from, "甲.md").isFile)
        assertTrue(File(from, "乙.md").isFile)
    }

    @Test
    fun `goals_json 一起搬`() {
        val from = tmp.newFolder("private")
        val to = tmp.newFolder("nodes")
        File(from, "甲.md").writeText(node("甲"))
        val goalsFrom = File(from, "goals.json")
        goalsFrom.writeText("""{"goals":[],"active":null}""")
        val goalsTo = File(to.parentFile!!, "goals.json")

        migrateNodes(from, to, goalsFrom, goalsTo)

        // 目标模式的地基：不搬过去等于目标丢了
        assertTrue(goalsTo.isFile)
    }

    /* ────────────────── 三种「不动」────────────────── */

    @Test
    fun `私有目录是空的不报错也不搬`() {
        val from = tmp.newFolder("private")
        val to = tmp.newFolder("nodes")
        val r = migrateNodes(from, to)
        assertTrue(r.nothingToMove)
        assertEquals(0, r.copied)
    }

    @Test
    fun `公共目录已有数据就不覆盖`() {
        val from = tmp.newFolder("private")
        val to = tmp.newFolder("nodes")
        File(from, "甲.md").writeText(node("甲"))
        to.mkdirs()
        File(to, "丙.md").writeText(node("丙"))

        val r = migrateNodes(from, to)

        assertTrue("公共目录已经有数据，这时搬就是覆盖", r.alreadyThere)
        assertEquals(0, r.copied)
        // 原样不动
        assertFalse(File(to, "甲.md").exists())
        assertEquals(node("丙"), File(to, "丙.md").readText())
    }

    @Test
    fun `同步残留不搬过去`() {
        val from = tmp.newFolder("private")
        val to = tmp.newFolder("nodes")
        File(from, "甲.md").writeText(node("甲"))
        // macOS AppleDouble
        File(from, "._甲.md").writeText("binary junk")
        // 冲突副本：搬过去等于把「没合并的旧版本」当成新数据塞进新库
        File(from, "甲.md.sync-conflict-20261029-201500-ABCDEFG.md").writeText(node("甲"))

        val r = migrateNodes(from, to)

        assertEquals(1, r.copied)
        assertFalse(File(to, "._甲.md").exists())
        assertFalse(
            File(to, "甲.md.sync-conflict-20261029-201500-ABCDEFG.md").exists(),
        )
    }

    /* ────────────────── 布局回归（两次踩坑的形状） ────────────────── */

    @Test
    fun `私有根下的节点在 nodes 子目录里`() {
        // 真实布局：<根>/nodes/*.md + <根>/goals.json
        // 第一版把「根」当成了「nodes 目录」传进去，于是 list() 只看到
        // ["nodes", "goals.json"] 两个名字、isNodeFileName 全 false，
        // 结论是「没有什么可搬」——不报错，静默什么都没做。
        val fromRoot = tmp.newFolder("knowledge")
        val nodes = File(fromRoot, "nodes")
        nodes.mkdirs()
        File(nodes, "甲.md").writeText(node("甲"))
        File(nodes, "乙.md").writeText(node("乙"))
        File(fromRoot, "goals.json").writeText("""{"goals":[],"active":null}""")

        val toRoot = File(tmp.newFolder("public"), "Condense")
        val r = migrateRoots(fromRoot, toRoot)

        assertEquals("按真实布局搬，两个节点都要过去", 2, r.copied)
        assertTrue(File(toRoot, "nodes/甲.md").isFile)
        assertTrue(File(toRoot, "goals.json").isFile)
        // 源不动
        assertTrue(File(nodes, "甲.md").isFile)
    }

    @Test
    fun `空根不冒充有数据`() {
        // 只有 goals.json、没有 nodes/ 时不能算「有东西可搬」
        val fromRoot = tmp.newFolder("knowledge")
        File(fromRoot, "goals.json").writeText("{}")
        val r = migrateRoots(fromRoot, tmp.newFolder("public"))
        assertTrue(r.nothingToMove)
    }

    /* ────────────────── 重复调用 ────────────────── */

    @Test
    fun `再搬一次是空操作`() {
        val from = tmp.newFolder("private")
        val to = tmp.newFolder("nodes")
        File(from, "甲.md").writeText(node("甲"))

        assertEquals(1, migrateNodes(from, to).copied)
        // 第二次：公共目录已有数据 → alreadyThere，不会重复复制也不会报错
        val second = migrateNodes(from, to)
        assertTrue(second.alreadyThere)
        assertEquals(0, second.copied)
    }
}
