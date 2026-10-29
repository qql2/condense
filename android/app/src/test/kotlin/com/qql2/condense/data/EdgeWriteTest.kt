package com.qql2.condense.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 边操作（加 / 删 / 改）。三条最容易做错的地方：
 *  1. 删边不删脚注 = 孤儿脚注，reader 直接拒读整个文件；
 *  2. 只改边不改脚注 = 脑图画新的、抽屉显示旧的（同一份数据两个说法）；
 *  3. 指向不存在的节点 = 悬空引用，脑图那条线画不出来，对账也对不上。
 */
class EdgeWriteTest {

    private fun tempNodes(vararg files: Pair<String, String>): File {
        val root = java.nio.file.Files.createTempDirectory("condense-edge").toFile()
        val nodes = File(root, "nodes").apply { mkdirs() }
        for ((name, md) in files) File(nodes, name).writeText(md)
        return nodes
    }

    private fun nodeMd(title: String, edgeType: String = "Child", to: String = "另一个节点") = """
        ---
        title: $title
        status: 正式
        srs: {due: null, interval: 0, ease: 2.5, reps: 0}
        edges:
        - {type: $edgeType, to: $to, status: 正式, note: "[^e-1]"}
        built:
        ---

        # $title

        一句话。[^s1]

        <!-- ── 脚注区：正文不显示，点角标才展开 ── -->

        [^s1]: user · 2026-10-20T10:00 · me
        [^e-1]: 原来的关系说明
    """.trimIndent() + "\n"

    private val other = """
        ---
        title: 另一个节点
        status: 正式
        srs: {due: null, interval: 0, ease: 2.5, reps: 0}
        edges:
        built:
        ---

        # 另一个节点

        对面那句话。[^s1]

        <!-- ── 脚注区：正文不显示，点角标才展开 ── -->

        [^s1]: user · 2026-10-20T10:00 · me
    """.trimIndent() + "\n"

    /* ── 加边 ── */

    @Test
    fun `加边_写边写脚注记built`() {
        val nodes = tempNodes("测试节点.md" to nodeMd("测试节点"), "另一个节点.md" to other)
        val out = NodeWrite.addEdge(nodes, "测试节点", "另一个节点", "Use", "A 用到 B")
        assertEquals(EdgeOutcome.Added("e-2"), out)

        val n = readNode(File(nodes, "测试节点.md").readText())
        assertEquals(2, n.edges.size)
        val added = n.edges.last()
        assertEquals("Use", added.type)
        assertEquals("另一个节点", added.to)
        assertEquals("候选", added.status) // 新边一律候选，等认可
        assertEquals("A 用到 B", added.noteText)
        // 脚注真的写进去了（写边不写脚注 = reader 报「脚注不存在」）
        assertEquals("A 用到 B", n.footnotes.first { it.id == "e-2" }.text)
        assertEquals(null, n.footnotes.first { it.id == "e-2" }.kind) // 边脚注不能带 kind
        assertEquals("add_edge", n.built.last().via)
        // 写完能读回来、再写回去逐字节一致
        val after = File(nodes, "测试节点.md").readText()
        assertEquals(after, writeNode(n))
    }

    @Test
    fun `加边_目标不存在时拒绝`() {
        val nodes = tempNodes("测试节点.md" to nodeMd("测试节点"))
        val before = File(nodes, "测试节点.md").readText()
        val e = runCatching {
            NodeWrite.addEdge(nodes, "测试节点", "不存在的节点", "Use", "说明")
        }.exceptionOrNull()
        assertTrue("应当拒绝，实际：$e", e is NodeFileException)
        assertTrue(e!!.message!!.contains("不存在"))
        assertEquals("拒绝时不该动文件", before, File(nodes, "测试节点.md").readText())
    }

    @Test
    fun `加边_自连和非法类型和空说明都拒绝`() {
        val nodes = tempNodes("测试节点.md" to nodeMd("测试节点"), "另一个节点.md" to other)
        for ((args, want) in listOf(
            Triple("测试节点", "Use", "说明") to "连到自己", // from == to
            Triple("另一个节点", "Fake", "说明") to "边类型", // 词表外
            Triple("另一个节点", "Use", "   ") to "不能为空", // 空说明
            Triple("另一个节点", "Use", "两行\n说明") to "不能含换行",
            Triple("另一个节点", "Use", "带脚注[^x]") to "不能含",
        )) {
            val (to, type, note) = args
            val e = runCatching { NodeWrite.addEdge(nodes, "测试节点", to, type, note) }.exceptionOrNull()
            assertTrue("应当拒绝（$want），实际：$e", e is NodeFileException)
            assertTrue("错误文案要说明原因：${e!!.message}", e.message!!.contains(want))
        }
    }

    @Test
    fun `加多条边_脚注编号递增不撞`() {
        val nodes = tempNodes("测试节点.md" to nodeMd("测试节点"), "另一个节点.md" to other)
        assertEquals(EdgeOutcome.Added("e-2"), NodeWrite.addEdge(nodes, "测试节点", "另一个节点", "Use", "第二条"))
        assertEquals(EdgeOutcome.Added("e-3"), NodeWrite.addEdge(nodes, "测试节点", "另一个节点", "Mention", "第三条"))
        val n = readNode(File(nodes, "测试节点.md").readText())
        assertEquals(listOf("e-1", "e-2", "e-3"), n.edges.map { it.noteId })
    }

    /* ── 删边 ── */

    @Test
    fun `删边_连带删脚注不留孤儿`() {
        val nodes = tempNodes("测试节点.md" to nodeMd("测试节点"))
        assertEquals(EdgeOutcome.Removed, NodeWrite.removeEdge(nodes, "测试节点", "e-1"))
        val after = File(nodes, "测试节点.md").readText()
        val n = readNode(after) // 孤儿脚注会让这一步直接抛
        assertTrue(n.edges.isEmpty())
        assertTrue(n.footnotes.none { it.id == "e-1" })
        assertEquals("remove_edge", n.built.last().via)
        // 陈述和它的脚注一个没动
        assertEquals(1, n.statements.size)
        assertEquals("s1", n.footnotes.single().id)
    }

    @Test
    fun `删不存在的边报错`() {
        val nodes = tempNodes("测试节点.md" to nodeMd("测试节点"))
        val before = File(nodes, "测试节点.md").readText()
        val e = runCatching { NodeWrite.removeEdge(nodes, "测试节点", "e-9") }.exceptionOrNull()
        assertTrue(e is NodeFileException)
        assertTrue(e!!.message!!.contains("没有脚注"))
        assertEquals(before, File(nodes, "测试节点.md").readText())
    }

    /* ── 改边 ── */

    @Test
    fun `改边说明_边与脚注同时改`() {
        val nodes = tempNodes("测试节点.md" to nodeMd("测试节点"))
        NodeWrite.editEdge(nodes, "测试节点", "e-1", newNote = "改过的说明")
        val n = readNode(File(nodes, "测试节点.md").readText())
        assertEquals("改过的说明", n.edges[0].noteText)
        // 只改边不改脚注的话，这里还是旧的
        assertEquals("改过的说明", n.footnotes.first { it.id == "e-1" }.text)
        assertEquals("edit_edge", n.built.last().via)
    }

    @Test
    fun `改边类型_不动status`() {
        val nodes = tempNodes("测试节点.md" to nodeMd("测试节点"))
        NodeWrite.editEdge(nodes, "测试节点", "e-1", newType = "Contradicts")
        val n = readNode(File(nodes, "测试节点.md").readText())
        assertEquals("Contradicts", n.edges[0].type)
        assertEquals("正式", n.edges[0].status) // 改内容 ≠ 改认可状态
        assertEquals("原来的关系说明", n.edges[0].noteText)
    }

    @Test
    fun `改边_非法类型或空说明都拒绝`() {
        val nodes = tempNodes("测试节点.md" to nodeMd("测试节点"))
        val before = File(nodes, "测试节点.md").readText()
        for ((ty, note, want) in listOf(
            Triple("Fake", null, "边类型"),
            Triple(null, "  ", "不能为空"),
            Triple(null, "a\nb", "不能含换行"),
        )) {
            val e = runCatching { NodeWrite.editEdge(nodes, "测试节点", "e-1", ty, note) }.exceptionOrNull()
            assertTrue("应当拒绝（$want），实际：$e", e is NodeFileException)
            assertTrue(e!!.message!!.contains(want))
        }
        assertEquals(before, File(nodes, "测试节点.md").readText())
    }

    @Test
    fun `改边_什么都没给时拒绝`() {
        val nodes = tempNodes("测试节点.md" to nodeMd("测试节点"))
        val e = runCatching { NodeWrite.editEdge(nodes, "测试节点", "e-1") }.exceptionOrNull()
        assertTrue(e is NodeFileException)
        assertTrue(e!!.message!!.contains("没有要改的内容"))
    }

    /* ── 备份 ── */

    @Test
    fun `每次边操作都留备份`() {
        val nodes = tempNodes("测试节点.md" to nodeMd("测试节点"), "另一个节点.md" to other)
        NodeWrite.addEdge(nodes, "测试节点", "另一个节点", "Use", "新边")
        assertEquals(1, NodeWrite.listBackups(nodes, "测试节点").size)
        NodeWrite.removeEdge(nodes, "测试节点", "e-1")
        assertEquals(2, NodeWrite.listBackups(nodes, "测试节点").size)
    }
}
