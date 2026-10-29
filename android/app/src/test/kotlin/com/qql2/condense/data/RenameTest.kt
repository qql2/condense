package com.qql2.condense.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 改名。这是唯一会**动很多个文件**的写操作——所以测试的重点不在「改对了一个」，
 * 而在「级联一个不漏」和「中途不该留下半张图」。
 */
class RenameTest {

    private fun tempNodes(vararg files: Pair<String, String>): File {
        val root = java.nio.file.Files.createTempDirectory("condense-rename").toFile()
        val nodes = File(root, "nodes").apply { mkdirs() }
        for ((name, md) in files) File(nodes, name).writeText(md)
        return nodes
    }

    /**
     * 拼一个节点 md。
     *
     * **多行插值的每一行都要带缩进**：`joinToString("\n")` 只有首行继承模板缩进，
     * 后面的行会顶格，`trimIndent` 于是按 0 缩进处理，把 `edges:` 也变成带缩进——
     * 整个 frontmatter 结构就错了（测试第一次跑就栽在这里：两条边的节点读出来没有边）。
     */
    private fun nodeMd(
        title: String,
        edges: List<Triple<String, String, String>> = emptyList(), // (type, to, noteId)
        aliases: List<String> = emptyList(),
    ): String {
        val indent = "            "
        val edgeLines = edges.joinToString("\n$indent") { (t, to, nid) ->
            "- {type: $t, to: $to, status: 正式, note: \"[^$nid]\"}"
        }
        val aliasLines =
            if (aliases.isEmpty()) "" else "aliases:\n$indent" + aliases.joinToString("\n$indent") { "- $it" } + "\n$indent"
        val noteBlocks = edges.joinToString("\n$indent") { (_, _, nid) -> "[^$nid]: 说明 $nid" }
        return """
            ---
            title: $title
            status: 正式
            srs: {due: null, interval: 0, ease: 2.5, reps: 0}
            ${aliasLines}edges:
            $edgeLines
            built:
            ---

            # $title

            一句话。[^s1]

            <!-- ── 脚注区：正文不显示，点角标才展开 ── -->

            [^s1]: user · 2026-10-20T10:00 · me
            $noteBlocks
        """.trimIndent() + "\n"
    }

    /* ── 基本 ── */

    @Test
    fun `改名_文件换了内容换了旧名进别名`() {
        val nodes = tempNodes("旧名.md" to nodeMd("旧名"))
        val out = NodeWrite.rename(nodes, "旧名", "新名")

        assertFalse("旧文件应当消失", File(nodes, "旧名.md").exists())
        assertTrue("新文件应当存在", File(nodes, "新名.md").isFile)
        assertEquals(0, out.edgesUpdated)

        val n = readNode(File(nodes, "新名.md").readText())
        assertEquals("新名", n.title)
        assertEquals(listOf("旧名"), n.aliases) // 旧名进别名，别处检索不断
        assertEquals("rename", n.built.last().via)
        assertEquals("旧名", n.built.last().src)
        // **脚注 id 不动**：正文的 [^s1] 引用不能断
        assertEquals("s1", n.statements[0].footnoteId)
    }

    @Test
    fun `改名_级联改掉别处指向旧名的边`() {
        val nodes = tempNodes(
            "旧名.md" to nodeMd("旧名"),
            "甲.md" to nodeMd("甲", listOf(Triple("Child", "旧名", "e-1"), Triple("Use", "丙", "e-2"))),
            "乙.md" to nodeMd("乙", listOf(Triple("Base", "旧名", "e-1"))),
            "丙.md" to nodeMd("丙"), // 与改名无关，必须一个字节都不动
        )
        val before丙 = File(nodes, "丙.md").readText()

        val out = NodeWrite.rename(nodes, "旧名", "新名")

        assertEquals("两条边要改（甲一条、乙一条）", 2, out.edgesUpdated)
        val 甲 = readNode(File(nodes, "甲.md").readText())
        assertEquals(listOf("新名", "丙"), 甲.edges.map { it.to })
        assertEquals("Child", 甲.edges[0].type) // 只改 to，别的字段不动
        val 乙 = readNode(File(nodes, "乙.md").readText())
        assertEquals(listOf("新名"), 乙.edges.map { it.to })
        assertEquals("无关节点不该被写", before丙, File(nodes, "丙.md").readText())
    }

    @Test
    fun `改名_级联后的文件仍可读写往返幂等`() {
        val nodes = tempNodes(
            "旧名.md" to nodeMd("旧名"),
            "甲.md" to nodeMd("甲", listOf(Triple("Child", "旧名", "e-1"))),
        )
        NodeWrite.rename(nodes, "旧名", "新名")
        for (name in listOf("新名.md", "甲.md")) {
            val md = File(nodes, name).readText()
            assertEquals("$name 往返不幂等", md, writeNode(readNode(md)))
        }
    }

    /* ── 拒绝 ── */

    @Test
    fun `撞名拒绝_不覆盖已有节点`() {
        val nodes = tempNodes("旧名.md" to nodeMd("旧名"), "已存在.md" to nodeMd("已存在"))
        val before = File(nodes, "已存在.md").readText()
        val e = runCatching { NodeWrite.rename(nodes, "旧名", "已存在") }.exceptionOrNull()
        assertTrue("必须拒绝，实际：$e", e is NodeFileException)
        assertTrue(e!!.message!!.contains("已经有一个节点叫"))
        assertEquals("不能覆盖", before, File(nodes, "已存在.md").readText())
        assertTrue("旧文件还在", File(nodes, "旧名.md").isFile)
    }

    @Test
    fun `空名_含换行_同名都拒绝`() {
        val nodes = tempNodes("旧名.md" to nodeMd("旧名"))
        for ((name, want) in listOf(
            "   " to "不能为空",
            "两\n行" to "不能含换行",
            "旧名" to "和现在一样",
        )) {
            val e = runCatching { NodeWrite.rename(nodes, "旧名", name) }.exceptionOrNull()
            assertTrue("「$name」应当被拒，实际：$e", e is NodeFileException)
            assertTrue("错误文案要说明原因：${e!!.message}", e.message!!.contains(want))
        }
        assertEquals("拒绝时不该动任何文件", 1, nodes.listFiles()!!.size)
    }

    @Test
    fun `改名不存在的节点报错`() {
        val nodes = tempNodes("甲.md" to nodeMd("甲"))
        val e = runCatching { NodeWrite.rename(nodes, "不存在", "新名") }.exceptionOrNull()
        assertTrue(e is NodeFileException)
        assertTrue(e!!.message!!.contains("没有节点"))
    }

    /* ── 备份（级联失败的唯一退路） ── */

    @Test
    fun `被改动的每个文件都留了备份`() {
        val nodes = tempNodes(
            "旧名.md" to nodeMd("旧名"),
            "甲.md" to nodeMd("甲", listOf(Triple("Child", "旧名", "e-1"))),
        )
        NodeWrite.rename(nodes, "旧名", "新名")
        // 旧节点 + 甲，两个都要有备份
        assertEquals(1, NodeWrite.listBackups(nodes, "旧名").size)
        assertEquals(1, NodeWrite.listBackups(nodes, "甲").size)
        // 备份里甲还指向旧名——恢复就能回到改名前的状态
        assertTrue(NodeWrite.listBackups(nodes, "甲")[0].file.readText().contains("to: 旧名"))
    }

    @Test
    fun `坏文件不让改名整体失败`() {
        val nodes = tempNodes(
            "旧名.md" to nodeMd("旧名"),
            "甲.md" to nodeMd("甲", listOf(Triple("Child", "旧名", "e-1"))),
        )
        // 一个解析不了的文件（没有 frontmatter）：它本来就不在脑图里，不该挡住改名
        File(nodes, "坏的.md").writeText("这不是节点文件\n")
        val out = NodeWrite.rename(nodes, "旧名", "新名")
        assertEquals(1, out.edgesUpdated)
        assertTrue(File(nodes, "新名.md").isFile)
    }
}
