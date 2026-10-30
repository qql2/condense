package com.qql2.condense.extract

import com.qql2.condense.data.SourceKind
import com.qql2.condense.data.readNode
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 提取的四条底线，每条一个用例。
 *
 * 提取是**唯一会让库里凭空多出内容**的功能，所以它的失败方式比 bug 更严重：
 * 引文对不上却留在库里 = 一条永远查不到依据的说法；边指向不存在的概念 = 图上多一根断线；
 * 同名覆盖 = 上一篇材料的成果被静默替换。三条都必须在这里挡住。
 */
class ExtractTest {

    private val source = """
        第一行：手部追踪依赖 26 个关节。
        第二行：XREAL SDK 支持双手同时追踪。
        第三行：采样率是 60Hz。
    """.trimIndent()

    private fun buildOne(
        kind: String = "ai_written",
        line: Int = 1,
        quote: String = "手部追踪依赖 26 个关节",
        title: String = "手部追踪的关键点",
    ): Extractor.Batch {
        val res = Extractor.RawResult(
            nodes = listOf(
                Extractor.RawNode(
                    title = title,
                    statements = listOf(
                        Extractor.RawStatement(
                            content = "手部追踪使用 26 个关节描述手。",
                            question = "手部追踪用多少个关节描述手？",
                            kind = kind,
                            citations = listOf(Extractor.RawCitation("m.md", line, quote)),
                        ),
                    ),
                ),
            ),
        )
        return Extractor.build(res, "m.md", source, "test-model")
    }

    @Test
    fun `引文逐字命中就保留，kind 仍是 ai_written`() {
        val b = buildOne()
        val fn = b.nodes.single().footnotes.single()
        assertEquals(SourceKind.AI_WRITTEN, fn.kind)
        assertEquals(1, fn.citations.size)
        assertEquals(1, fn.citations[0].line)
        assertEquals("m.md", fn.citations[0].file)
    }

    @Test
    fun `行号错了但原文有这句，纠正行号而不是丢掉引文`() {
        // 模型常把行号写偏；只要能逐字找到，就该救回来（引文的价值在「可核对」，不在行号本身）
        val b = buildOne(line = 99)
        val fn = b.nodes.single().footnotes.single()
        assertEquals(SourceKind.AI_WRITTEN, fn.kind)
        assertEquals(1, fn.citations.size)
        assertEquals(1, fn.citations[0].line)
        assertEquals(1, b.stats.citationsRepointed)
    }

    @Test
    fun `引文对不上原文就丢掉，并把陈述降级成 ai_inferred`() {
        val b = buildOne(quote = "这句话原文里没有")
        val fn = b.nodes.single().footnotes.single()
        assertEquals("没有依据的说法不能留成 ai_written", SourceKind.AI_INFERRED, fn.kind)
        assertTrue("对不上的引文必须删掉", fn.citations.isEmpty())
        assertEquals(1, b.stats.citationsDropped)
        assertEquals(1, b.stats.inferred)
    }

    @Test
    fun `边指向本批没建的概念就不挂，只记账`() {
        val res = Extractor.RawResult(
            nodes = listOf(
                Extractor.RawNode(
                    title = "A",
                    statements = listOf(
                        Extractor.RawStatement("A 是基础。", "A 是什么？", "ai_inferred"),
                    ),
                ),
            ),
            edges = listOf(
                Extractor.RawEdge("A", "不存在的B", "Base", "A 是 B 的基础"),
                Extractor.RawEdge("A", "A", "Mention", "自指"),
            ),
        )
        val b = Extractor.build(res, "m.md", source, "test-model")
        val node = b.nodes.single()
        assertEquals("自指边也要建（它两端都成立）", 1, node.edges.size)
        assertEquals(1, b.stats.danglingEdges)
        // 边说明要写进脚注，否则节点里会有一个没有 noteId 的边
        assertTrue(node.footnotes.any { it.kind == null && it.id == node.edges[0].noteId })
    }

    @Test
    fun `同名节点第二次提取是追加，不是覆盖`() {
        val dir = java.nio.file.Files.createTempDirectory("condense-extract").toFile()
        val first = buildOne(quote = "手部追踪依赖 26 个关节")
        Extractor.write(dir, first)

        // 第二篇材料讲同一件事的另一面
        val res2 = Extractor.RawResult(
            nodes = listOf(
                Extractor.RawNode(
                    title = "手部追踪的关键点",
                    statements = listOf(
                        Extractor.RawStatement(
                            content = "采样率是 60Hz。", question = "采样率多少？",
                            kind = "ai_written",
                            citations = listOf(Extractor.RawCitation("m.md", 3, "采样率是 60Hz")),
                        ),
                    ),
                ),
            ),
        )
        val b2 = Extractor.build(res2, "m.md", source, "test-model")
        val (added, merged) = Extractor.write(dir, b2)
        assertEquals(0, added)
        assertEquals(1, merged)

        val f = File(dir, "手部追踪的关键点.md")
        val node = readNode(f.readText())
        assertEquals("两次提取的陈述都要在", 2, node.statements.size)
        // 脚注 id 必须续号，不能撞
        assertEquals(node.statements.size, node.footnotes.map { it.id }.toSet().size)
        assertTrue("第一次的陈述还在", node.statements.any { it.text.contains("26 个关节") })
        assertTrue("第二次的陈述也在", node.statements.any { it.text.contains("60Hz") })
        assertEquals("状态保持候选（没经过人的眼）", "候选", node.status.wire)
    }

    @Test
    fun `模型输出带围栏和解释文字也能解析`() {
        val raw = """
            好的，这是结果：
            ```json
            {"nodes":[{"title":"X","statements":[{"content":"X 是 X。","kind":"ai_inferred"}]}],"edges":[]}
            ```
            希望有帮助。
        """.trimIndent()
        val r = Extractor.parse(raw)
        assertTrue("必须能救回来——模型不保证只输出 JSON", r != null)
        assertEquals(1, r!!.nodes.size)
        assertEquals("X", r.nodes[0].title)
    }
}
