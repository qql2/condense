package com.qql2.condense.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 冲突处理（S7-D）：从「只报出来」到「能在手机上处理完」。
 *
 * 这组测试盯的是**四条不可逆的边界**：
 * 1. 没裁决完不许写（少一处就是替用户做决定）；
 * 2. 副本归档而不是删除（被丢掉的那一版只存在于副本里，手机没有 git）；
 * 3. 写失败时副本还在（顺序反了就等于把对方那一版藏起来）；
 * 4. 合并结果必须能落盘（写不出来的合并等于没合）。
 */
class ConflictResolverTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var nodes: File
    private lateinit var baseline: File

    private fun setup(mine: String?, theirs: String, base: String? = null) {
        nodes = tmp.newFolder("nodes")
        baseline = tmp.newFolder("sync-baseline")
        if (mine != null) File(nodes, "测试节点.md").writeText(mine)
        File(nodes, CONFLICT).writeText(theirs)
        if (base != null) Baseline.put(baseline, "测试节点.md", base)
    }

    /* ────────────────── 文件名反推 ────────────────── */

    @Test
    fun `三种同步工具的副本名都能反推出主文件`() {
        // 微力/Syncthing：原名本身已经带 .md，截断后不要再补一个
        assertEquals(
            "XREAL.md",
            ConflictResolver.baseNameOf("XREAL.md.sync-conflict-20261029-201500-ABCDEFG.md"),
        )
        // Dropbox
        assertEquals(
            "XREAL.md",
            ConflictResolver.baseNameOf("XREAL (conflicted copy 2026-10-29).md"),
        )
        // 本地化过的
        assertEquals("XREAL.md", ConflictResolver.baseNameOf("XREAL (冲突副本).md"))
    }

    /* ────────────────── 能自动合 ────────────────── */

    @Test
    fun `不同字段的改动能自动合_且合并结果可落盘`() {
        // 我认可了节点，对方改了第二条陈述 —— 不该冲突
        setup(
            mine = node(status = "正式"),
            theirs = node(line2 = "对方改的第二句。"),
            base = node(),
        )

        val p = ConflictResolver.analyze(nodes, baseline, CONFLICT)
        assertTrue("不同字段的改动不该冲突：${p.conflicts}", p.clean)
        assertEquals(NodeStatus.FORMAL, p.merged.status)

        val out = ConflictResolver.resolve(nodes, baseline, p, emptyMap())

        // 文件真的写下去了，而且能读回来
        val onDisk = readNode(File(nodes, "测试节点.md").readText())
        assertEquals(NodeStatus.FORMAL, onDisk.status)
        assertEquals("对方改的第二句。", onDisk.statements.first { it.footnoteId == "s2" }.text)
        assertEquals(out.written.edges.size, onDisk.edges.size)
    }

    /* ────────────────── 必须问人 ────────────────── */

    @Test
    fun `没裁决完就拒绝写盘`() {
        setup(
            mine = node(line1 = "我改成 A。"),
            theirs = node(line1 = "他改成 B。"),
            base = node(),
        )

        val p = ConflictResolver.analyze(nodes, baseline, CONFLICT)
        assertFalse(p.clean)
        assertEquals(1, p.conflicts.size)

        // 一个决定都不给 → 拒绝
        val e = runCatching { ConflictResolver.resolve(nodes, baseline, p, emptyMap()) }.exceptionOrNull()
        assertNotNull("没裁决完就写盘等于替用户做决定", e)

        // 主文件原封不动
        assertEquals("我改成 A。", readNode(File(nodes, "测试节点.md").readText())
            .statements.first { it.footnoteId == "s1" }.text)
    }

    @Test
    fun `选了用对方那一版_写进去的就是对方的内容`() {
        setup(
            mine = node(line1 = "我改成 A。"),
            theirs = node(line1 = "他改成 B。"),
            base = node(),
        )
        val p = ConflictResolver.analyze(nodes, baseline, CONFLICT)
        val id = p.conflicts.single().id()

        ConflictResolver.resolve(nodes, baseline, p, mapOf(id to true))

        val onDisk = readNode(File(nodes, "测试节点.md").readText())
        assertEquals("他改成 B。", onDisk.statements.first { it.footnoteId == "s1" }.text)
    }

    @Test
    fun `选了用我这一版_写进去的就是我的内容`() {
        setup(
            mine = node(line1 = "我改成 A。"),
            theirs = node(line1 = "他改成 B。"),
            base = node(),
        )
        val p = ConflictResolver.analyze(nodes, baseline, CONFLICT)
        val id = p.conflicts.single().id()

        ConflictResolver.resolve(nodes, baseline, p, mapOf(id to false))

        val onDisk = readNode(File(nodes, "测试节点.md").readText())
        assertEquals("我改成 A。", onDisk.statements.first { it.footnoteId == "s1" }.text)
    }

    /* ────────────────── 副本归档（不是删除） ────────────────── */

    @Test
    fun `处理完副本进backup_不留在nodes里继续报冲突`() {
        setup(mine = node(status = "正式"), theirs = node(line2 = "对方的。"), base = node())
        val p = ConflictResolver.analyze(nodes, baseline, CONFLICT)

        val out = ConflictResolver.resolve(nodes, baseline, p, emptyMap())

        // nodes/ 里不再有这个副本——否则它会被一直当成冲突报出来
        assertFalse(File(nodes, CONFLICT).exists())
        assertNotNull(out.archived)
        assertTrue("副本必须还在（合错了要能找回）", File(out.archived!!).isFile)
        assertEquals(0, out.remaining)
    }

    @Test
    fun `归档的内容就是对方那一版原文`() {
        val theirsText = node(line2 = "对方的第二句。")
        setup(mine = node(), theirs = theirsText, base = node())
        val p = ConflictResolver.analyze(nodes, baseline, CONFLICT)

        val out = ConflictResolver.resolve(nodes, baseline, p, emptyMap())

        assertEquals(theirsText, File(out.archived!!).readText())
    }

    /* ────────────────── 没有主文件 / 没有基线 ────────────────── */

    @Test
    fun `主文件不存在时直接采用副本内容`() {
        setup(mine = null, theirs = node(title = "只在对面的节点"))

        val p = ConflictResolver.analyze(nodes, baseline, CONFLICT)
        assertTrue(p.mineMissing)
        assertFalse("主文件不存在就没有「两边都改」这回事", p.conflicts.isNotEmpty())

        ConflictResolver.resolve(nodes, baseline, p, emptyMap())
        assertTrue(File(nodes, "测试节点.md").isFile)
    }

    @Test
    fun `没有基线时退化成两路_宁可多留不丢`() {
        // 基线没建立过（第一次同步就撞车）。此时拿主文件当基线，
        // 结果会是「两边的并集」：可能把我删掉的加回来，但不会丢任何一边的改动。
        setup(mine = node(status = "正式"), theirs = node(line2 = "对方的。"), base = null)

        val p = ConflictResolver.analyze(nodes, baseline, CONFLICT)
        assertFalse(p.hasBase)
        assertEquals(NodeStatus.FORMAL, p.merged.status)
        assertTrue(p.merged.statements.any { it.text == "对方的。" })
    }

    /* ────────────────── 基线 ────────────────── */

    @Test
    fun `合并成功后基线跟着走到新内容`() {
        setup(mine = node(status = "正式"), theirs = node(line2 = "对方的。"), base = node())
        val p = ConflictResolver.analyze(nodes, baseline, CONFLICT)

        ConflictResolver.resolve(nodes, baseline, p, emptyMap())

        // 基线 = 刚写进去的内容，否则下次冲突会拿过期基线去合
        val base = Baseline.read(baseline, "测试节点.md")
        assertNotNull(base)
        val baseNode = readNode(base!!)
        assertEquals(NodeStatus.FORMAL, baseNode.status)
        assertEquals("对方的。", baseNode.statements.first { it.footnoteId == "s2" }.text)
    }

    @Test
    fun `基线只重写变化的文件`() {
        // 537 个文件全量重写每次都要 0.5 秒，而这个动作每次打开知识库都会触发
        baseline = tmp.newFolder("sync-baseline")
        val texts = mapOf("A.md" to node(title = "A"), "B.md" to node(title = "B"))
        assertEquals(2, Baseline.refresh(baseline, texts))
        assertEquals("第二次不该重写没变的", 0, Baseline.refresh(baseline, texts))

        val changed = mapOf("A.md" to node(title = "A", status = "正式"), "B.md" to node(title = "B"))
        assertEquals(1, Baseline.refresh(baseline, changed))
    }

    @Test
    fun `已经不在库里的节点_基线也清掉`() {
        baseline = tmp.newFolder("sync-baseline")
        Baseline.refresh(baseline, mapOf("A.md" to node(title = "A"), "B.md" to node(title = "B")))
        Baseline.refresh(baseline, mapOf("A.md" to node(title = "A")))

        assertFalse("B 已经不在库里，基线留着只会越积越多", File(baseline, "B.md").exists())
        assertTrue(File(baseline, "A.md").isFile)
    }

    /* ────────────────── 批量：坏的别拖垮好的 ────────────────── */

    @Test
    fun `一个副本坏了不影响其他副本被分析出来`() {
        setup(mine = node(), theirs = node(line2 = "对方的。"), base = node())
        File(nodes, "测试节点.md.sync-conflict-20261029-201501-BADBAD1.md")
            .writeText("这不是一个节点文件")

        val (ok, bad) = ConflictResolver.analyzeAll(
            nodes, baseline,
            listOf(CONFLICT, "测试节点.md.sync-conflict-20261029-201501-BADBAD1.md"),
        )

        assertEquals(1, ok.size)
        assertEquals(1, bad.size)
        assertTrue(bad.single().first.contains("BADBAD1"))
    }

    /* ────────────────── 夹具 ────────────────── */

    private val CONFLICT = "测试节点.md.sync-conflict-20261029-201500-ABCDEFG.md"

    private fun node(
        title: String = "测试节点",
        status: String = "候选",
        line1: String = "第一句。",
        line2: String = "第二句。",
    ): String {
        val l = mutableListOf<String>()
        l += "---"
        l += "title: $title"
        l += "status: $status"
        l += "srs: {due: null, interval: 0, ease: 2.5, reps: 0}"
        l += "edges:"
        l += "- {type: Base, to: 另一个节点, status: 候选, note: \"[^e1]\"}"
        l += "built:"
        l += "---"
        l += ""
        l += "# $title"
        l += ""
        l += "$line1[^s1]"
        l += "$line2[^s2]"
        l += ""
        l += "<!-- ── 脚注区：正文不显示，点角标才展开 ── -->"
        l += ""
        l += "[^s1]: user · 2026-10-20T10:00 · me"
        l += "[^s2]: ai_written · 2026-10-20T10:00 · ai"
        l += "[^e1]: 边说明"
        return l.joinToString("\n") + "\n"
    }
}
