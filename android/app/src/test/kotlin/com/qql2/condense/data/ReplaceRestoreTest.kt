package com.qql2.condense.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 改陈述（replace）与备份恢复（restore）——手机第一次**改已有内容**。
 *
 * 这两件事是一对：replace 是最容易「改错」的操作（用户手一抖、我刚写的实现有 bug），
 * restore 是它唯一的退路。所以测试放在一起，测的是「改错了能不能退回去」这个闭环。
 */
class ReplaceRestoreTest {

    private fun tempNodes(md: String, name: String = "测试节点.md"): File {
        val root = java.nio.file.Files.createTempDirectory("condense-replace").toFile()
        val nodes = File(root, "nodes").apply { mkdirs() }
        File(nodes, name).writeText(md)
        return nodes
    }

    /** 一条 AI 陈述（带两条引文）+ 一条边说明，用来验「旧引文进历史、一个不少」。
     *  缩进写 **5 个空格**——那是 writer 的 CONT_INDENT，也是真实语料的样子；
     *  写成 2 个空格 reader 也能读（按首条续行推断），但写回去就成另一份格式了。 */
    private val md = """
        ---
        title: 测试节点
        status: 正式
        srs: {due: null, interval: 0, ease: 2.5, reps: 0}
        edges:
        - {type: Base, to: 另一个节点, status: 正式, note: "[^e1]"}
        built:
        ---

        # 测试节点

        AI 说的一句话。[^s1]

        <!-- ── 脚注区：正文不显示，点角标才展开 ── -->

        [^s1]: ai_written · 2026-10-20T10:00 · deepseek-flash
             依据《材料.md:12》
             > 原文第一处
             依据《材料.md:30》
             > 原文第二处
        [^e1]: 边说明
    """.trimIndent() + "\n"

    /* ────────────────── replace ────────────────── */

    @Test
    fun `改陈述_旧版进历史且两条引文各一条历史项`() {
        val nodes = tempNodes(md)
        val out = NodeWrite.replace(nodes, "测试节点", "s1", "我自己的说法。")
        assertEquals(ReplaceOutcome.Replaced(SourceKind.AI_WRITTEN), out)

        val n = readNode(File(nodes, "测试节点.md").readText())
        // 陈述原位替换，脚注 id 不变
        assertEquals("我自己的说法。", n.statements[0].text)
        assertEquals("s1", n.statements[0].footnoteId)
        // 新脚注是「你的原话」，无引文
        val f = n.statementFootnotes["s1"]!!
        assertEquals(SourceKind.USER, f.kind)
        assertEquals("原话「我自己的说法。」", f.text)
        assertTrue(f.citations.isEmpty())
        // 旧版进历史：**两条引文 → 两条历史项**（丢依据不可接受，宁可内容重复）
        assertEquals(2, f.history.size)
        assertTrue(f.history.all { it.content == "AI 说的一句话。" })
        assertEquals(listOf("材料.md", "材料.md"), f.history.map { it.citation!!.file })
        assertEquals(listOf(12, 30), f.history.map { it.citation!!.line })
        assertEquals("原文第一处", f.history[0].citation!!.quote)
        // 旧 kind/at 留痕
        assertEquals(SourceKind.AI_WRITTEN, f.history[0].kind)
        assertEquals("2026-10-20T10:00", f.history[0].at)
        // 节点转「你的」，built 记 via=replace
        assertEquals(NodeStatus.YOURS, n.status)
        assertEquals("replace", n.built.last().via)
        assertEquals(listOf("s1"), n.built.last().targets)
        // 落盘的文件自己读得回来、写回去逐字节一致
        val after = File(nodes, "测试节点.md").readText()
        assertEquals(after, writeNode(n))
    }

    @Test
    fun `改陈述_无引文的旧版也要留一条历史`() {
        val inferred = md.replace("ai_written", "ai_inferred")
            .lines()
            .filterNot { it.trimStart().startsWith("依据《") || it.trimStart().startsWith("> ") }
            .joinToString("\n")
        val nodes = tempNodes(inferred)
        NodeWrite.replace(nodes, "测试节点", "s1", "我的版本。")
        val f = readNode(File(nodes, "测试节点.md").readText()).statementFootnotes["s1"]!!
        assertEquals(1, f.history.size)
        assertEquals(null, f.history[0].citation)
        assertEquals("AI 说的一句话。", f.history[0].content)
    }

    @Test
    fun `重复提交同样的文本_无操作不写文件`() {
        val nodes = tempNodes(md)
        NodeWrite.replace(nodes, "测试节点", "s1", "我自己的说法。")
        val file = File(nodes, "测试节点.md")
        val before = file.readText()
        val mtime = file.lastModified()

        // 已经是 user 且文本没变 → AlreadyYours，文件一个字节都不动
        assertEquals(
            ReplaceOutcome.AlreadyYours,
            NodeWrite.replace(nodes, "测试节点", "s1", "我自己的说法。"),
        )
        assertEquals(before, file.readText())
        assertEquals(mtime, file.lastModified())
    }

    @Test
    fun `改陈述的三种非法输入都拒绝`() {
        val nodes = tempNodes(md)
        val file = File(nodes, "测试节点.md")
        val before = file.readText()

        for ((text, want) in listOf(
            "   " to "不能为空",
            "两句\n话" to "不能含换行",
            "带脚注[^x]" to "不能含",
        )) {
            val e = runCatching { NodeWrite.replace(nodes, "测试节点", "s1", text) }.exceptionOrNull()
            assertTrue("「$text」应当被拒，实际：$e", e is NodeFileException)
            assertTrue("错误文案要说明原因：${e!!.message}", e.message!!.contains(want))
        }
        assertEquals("拒绝时不该动文件", before, file.readText())
    }

    @Test
    fun `幽灵脚注id拒绝`() {
        val nodes = tempNodes(md)
        val e = runCatching { NodeWrite.replace(nodes, "测试节点", "不存在", "随便") }.exceptionOrNull()
        assertTrue(e is NodeFileException)
        assertTrue(e!!.message!!.contains("没有脚注为"))
    }

    /* ────────────────── 备份与恢复 ────────────────── */

    @Test
    fun `改错了能退回去_且恢复前也会备份`() {
        val nodes = tempNodes(md)
        val original = File(nodes, "测试节点.md").readText()

        // 改一次 → 会产生一份「改动前」的备份
        NodeWrite.replace(nodes, "测试节点", "s1", "我自己的说法。")
        val list = NodeWrite.listBackups(nodes, "测试节点")
        assertEquals("改一次应有 1 份备份", 1, list.size)
        assertEquals(original, list[0].file.readText())

        // 恢复：逐字节回到改动前
        NodeWrite.restoreBackup(nodes, "测试节点", list[0])
        assertEquals("恢复后必须与原文逐字节一致", original, File(nodes, "测试节点.md").readText())

        // 恢复本身也留了痕：现在有 2 份备份（改动前的 + 恢复前的）
        val after = NodeWrite.listBackups(nodes, "测试节点")
        assertEquals("恢复也要可回滚，所以恢复前要再备一份", 2, after.size)
        assertNotEquals(after[0].stamp, after[1].stamp)
    }

    @Test
    fun `备份列表最新在前`() {
        val nodes = tempNodes(md)
        NodeWrite.replace(nodes, "测试节点", "s1", "第一次改。")
        Thread.sleep(1100) // 时间戳精确到秒
        NodeWrite.replace(nodes, "测试节点", "s1", "第二次改。")
        val list = NodeWrite.listBackups(nodes, "测试节点")
        assertEquals(2, list.size)
        assertTrue("最新的排在前面", list[0].stamp > list[1].stamp)
    }

    @Test
    fun `恢复一个标题对不上的备份会被拒绝`() {
        val nodes = tempNodes(md)
        NodeWrite.replace(nodes, "测试节点", "s1", "我自己的说法。")
        val good = NodeWrite.listBackups(nodes, "测试节点")[0]
        // 造一份「标题是别的节点」的备份文件
        val alien = File(good.file.parentFile, "测试节点.md.99999999-000000.bak")
        alien.writeText(md.replace("title: 测试节点", "title: 别的节点").replace("# 测试节点", "# 别的节点"))
        val before = File(nodes, "测试节点.md").readText()

        val e = runCatching {
            NodeWrite.restoreBackup(nodes, "测试节点", Backup(alien, "99999999-000000", alien.length()))
        }.exceptionOrNull()
        assertTrue("拿别的节点的备份盖过来必须拒绝，实际：$e", e is NodeFileException)
        assertTrue(e!!.message!!.contains("不一致"))
        assertEquals("拒绝时不该动文件", before, File(nodes, "测试节点.md").readText())
    }

    @Test
    fun `没有备份时列表为空不报错`() {
        val nodes = tempNodes(md)
        assertTrue(NodeWrite.listBackups(nodes, "测试节点").isEmpty())
    }
}
