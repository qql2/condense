package com.qql2.condense.chat

import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.Edge
import com.qql2.condense.data.NodeStatus
import com.qql2.condense.data.Statement
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 跨库工具（S204）。
 *
 * 锁住四件容易「看起来对、实际错」的事：
 * 1. 当前库不能被当成「别的库」重复搜/搬（会给出「复制到自己」这种提案）；
 * 2. lib.copy 必须把目标库的根路径写进提案——执行时再按名字解析，库改名后就搬错地方；
 * 3. 本地已有同名节点必须**跳过并说明**，不能静默覆盖（import_node 也会拒，但用户该先看到）；
 * 4. 复制过去会悬空的出边要在卡上先说出来。
 */
class LibToolsTest {

    private val mainRoot = File("/libs/main")
    private val wikiRoot = File("/libs/wiki")
    private val emptyRoot = File("/libs/empty")

    private fun node(
        title: String,
        stmts: Int,
        edges: List<Edge> = emptyList(),
        aliases: List<String> = emptyList(),
    ) = CondenseNode(
        title = title,
        status = NodeStatus.FORMAL,
        aliases = aliases,
        edges = edges,
        statements = (1..stmts).map { Statement("$title 的第 $it 条", "$title-s$it") },
    )

    private fun ctx(
        libs: List<AgentTools.LibRef> = listOf(
            AgentTools.LibRef("main", mainRoot),
            AgentTools.LibRef("wiki", wikiRoot),
        ),
        load: (String) -> List<CondenseNode>? = { label ->
            when (label) {
                "main" -> listOf(node("甲", 1))
                "wiki" -> listOf(node("乙", 2), node("丙", 1, aliases = listOf("丙A")))
                else -> null
            }
        },
        count: (String) -> Int = { if (it == "main") 1 else 2 },
        raw: (String, String) -> String? = { _, _ -> "---\ntitle: x\n---\n" },
        broken: (String) -> List<String> = { emptyList() },
    ) = AgentTools.LibCtx("main", mainRoot, libs, load, count, raw, broken)

    @Test
    fun `库清单标出当前库与其它库_并说不默认读别处`() {
        val out = AgentTools.runRead("lib.list", emptyMap(), emptyList(), null, ctx())!!
        assertTrue("要标当前（实际：$out）", out.contains("main（当前）"))
        assertTrue("要列别的库与节点数", out.contains("wiki — 2 个节点"))
        assertTrue("要说明别的库默认不读（实际：$out）", out.contains("默认不读"))
    }

    @Test
    fun `搜别的库_命中标题别名与陈述_不搜当前库`() {
        val out = AgentTools.runRead(
            "lib.search", mapOf("q" to "丙A"), emptyList(), null, ctx(),
        )!!
        assertTrue("别名要能命中（实际：$out）", out.contains("「wiki」命中 1 个"))
        assertTrue("要给出标题与规模", out.contains("丙（1 条陈述"))
        assertTrue("不该把当前库算进结果", !out.contains("「main」命中"))
    }

    @Test
    fun `指定库名写错时说清有哪些库`() {
        val out = AgentTools.runRead(
            "lib.search", mapOf("q" to "乙", "lib" to "不存在"), emptyList(), null, ctx(),
        )!!
        assertTrue("要点名现有库（实际：$out）", out.contains("没有叫「不存在」的库"))
        assertTrue(out.contains("main") && out.contains("wiki"))
    }

    @Test
    fun `读别的库的节点_给出陈述与出边并声明只读`() {
        val edges = listOf(Edge(type = "Base", to = "丁", noteText = "说明"))
        val c = ctx(load = { if (it == "wiki") listOf(node("乙", 2, edges)) else null })
        val out = AgentTools.runRead(
            "lib.node", mapOf("lib" to "wiki", "title" to "乙"), emptyList(), null, c,
        )!!
        assertTrue("要列陈述（实际：$out）", out.contains("1. 乙 的第 1 条"))
        assertTrue("要列出边", out.contains("Base → 丁"))
        assertTrue("要说明是只读、怎么搬（实际：$out）", out.contains("lib.copy"))
    }

    @Test
    fun `复制提案把源库根路径定死_并报出悬空边`() {
        val edges = listOf(Edge(type = "Base", to = "本地没有的节点"))
        val wiki = listOf(node("乙", 3, edges, aliases = listOf("乙B")))
        val c = ctx(load = { if (it == "wiki") wiki else listOf(node("甲", 1)) })
        val ok = AgentTools.proposal(
            "lib.copy",
            mapOf("lib" to "wiki", "titles" to "乙"),
            "用户要把 wiki 里的乙拿过来",
            listOf(node("甲", 1)),
            null,
            "",
            c,
        )
        val p = (ok as AgentTools.ProposalResult.Ok).proposal
        assertEquals("wiki", p.args["lib"])
        assertEquals("执行时按卡上的路径来，不再按名字解析", wikiRoot.absolutePath, p.args["libRoot"])
        assertEquals("乙", p.args["titles"])
        assertTrue("要写清搬什么（实际：${p.detail}）", p.detail.contains("3 条陈述 · 1 条出边"))
        assertTrue("悬空边要先说（实际：${p.detail}）", p.detail.contains("悬空"))
        assertTrue("标题要标源库（实际：${p.headline}）", p.headline.contains("wiki"))
    }

    @Test
    fun `本地已有同名节点时跳过并说明_不全拒`() {
        val wiki = listOf(node("甲", 2), node("乙", 1))
        val c = ctx(load = { if (it == "wiki") wiki else listOf(node("甲", 1)) })
        val ok = AgentTools.proposal(
            "lib.copy", mapOf("lib" to "wiki", "titles" to "甲\n乙"), "", listOf(node("甲", 1)), null, "", c,
        )
        val p = (ok as AgentTools.ProposalResult.Ok).proposal
        assertEquals("只搬不冲突的", "乙", p.args["titles"])
        assertTrue("要说清略过了谁（实际：${p.detail}）", p.detail.contains("当前库已有 甲"))
    }

    @Test
    fun `不许从当前库复制到自己`() {
        val bad = AgentTools.proposal(
            "lib.copy", mapOf("lib" to "main", "titles" to "甲"), "", listOf(node("甲", 1)), null, "", ctx(),
        )
        val msg = (bad as AgentTools.ProposalResult.Bad).reason
        assertTrue("要拒绝并说原因（实际：$msg）", msg.contains("就是当前库"))
    }

    @Test
    fun `库读不出来时不编内容`() {
        val c = ctx(load = { null })
        val out = AgentTools.runRead("lib.node", mapOf("lib" to "wiki", "title" to "乙"), emptyList(), null, c)!!
        assertTrue("要说读不出来（实际：$out）", out.contains("读不出来"))
    }

    @Test
    fun `目录写明跨库的边界_整节点搬而不是单条`() {
        val cat = AgentTools.catalog()
        assertTrue("要列 lib.copy（实际：$cat）", cat.contains("lib.copy"))
        assertTrue("要写「整棵」", cat.contains("整棵"))
        assertTrue("要说明单条跨库还没有工具（实际：$cat）", cat.contains("单条陈述"))
        assertTrue("别的库默认不读（实际：$cat）", cat.contains("默认不读"))
    }

    /* ── 坏文件不能说成「没有」（2026-12-09 真机翻车） ── */

    @Test
    fun `标题能对上坏文件时说文件在但读不出来`() {
        // 真机现场：CopySource.md 的 edges 写成 noteId，内核拒了这个文件；
        // 工具却回「「qa_src」里没有：CopySource」——用户看到的是 AI 睁眼说瞎话。
        val c = ctx(
            load = { if (it == "wiki") listOf(node("乙", 1)) else listOf(node("甲", 1)) },
            broken = { if (it == "wiki") listOf("CopySource.md：edges[0].note 缺失或不是字符串") else emptyList() },
        )
        val out = AgentTools.runRead(
            "lib.search", mapOf("q" to "CopySource", "lib" to "wiki"), emptyList(), null, c,
        )!!
        assertTrue("仍要如实说搜不到（实际：$out）", out.contains("没找到「CopySource」"))
        assertTrue("但必须补上「文件在、是坏了」（实际：$out）", out.contains("文件在、但读不出来"))
        assertTrue("要带上内核给的原因（实际：$out）", out.contains("edges[0].note"))
        assertTrue("不能把「没有这个节点」当结论（实际：$out）", !out.contains("里没有节点"))
    }

    @Test
    fun `坏文件名对不上时只提醒另有文件读不出来_不说找到了`() {
        val c = ctx(
            load = { listOf(node("甲", 1)) },
            broken = { listOf("CopySource.md：edges 必须是列表") },
        )
        val out = AgentTools.runRead("lib.search", mapOf("q" to "丙"), emptyList(), null, c)!!
        assertTrue("要说另有文件读不出来（实际：$out）", out.contains("另有 1 个文件读不出来"))
        assertTrue("不能谎称命中（实际：$out）", !out.contains("命中"))
        assertTrue("也不该说标题对上了", !out.contains("文件在、但读不出来"))
    }

    @Test
    fun `复制时未知标题若对应坏文件_卡上要解释而不是只说没有`() {
        val c = ctx(
            load = { if (it == "wiki") listOf(node("乙", 1)) else listOf(node("甲", 1)) },
            broken = { if (it == "wiki") listOf("CopySource.md：edges[0].note 缺失或不是字符串") else emptyList() },
        )
        val bad = AgentTools.proposal(
            "lib.copy", mapOf("lib" to "wiki", "titles" to "CopySource"),
            "", listOf(node("甲", 1)), null, "", c,
        )
        val msg = (bad as AgentTools.ProposalResult.Bad).reason
        assertTrue("要拒绝（实际：$msg）", msg.contains("一个都搬不过来"))
        assertTrue("要说文件在、是坏了（实际：$msg）", msg.contains("文件在、但读不出来"))
    }

    @Test
    fun `没有坏文件时一个字的提示都不加`() {
        val out = AgentTools.runRead("lib.search", mapOf("q" to "没有这个词"), emptyList(), null, ctx())!!
        assertEquals("在 wiki 里没找到「没有这个词」。", out)
    }
}
