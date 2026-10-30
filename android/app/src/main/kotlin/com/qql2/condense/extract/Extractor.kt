package com.qql2.condense.extract

import com.qql2.condense.data.BuiltEntry
import com.qql2.condense.data.Citation
import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.Edge
import com.qql2.condense.data.Footnote
import com.qql2.condense.data.NodeStatus
import com.qql2.condense.data.SourceKind
import com.qql2.condense.data.Srs
import com.qql2.condense.data.Statement
import com.qql2.condense.data.nowShanghai
import com.qql2.condense.data.readNode
import com.qql2.condense.data.titleToFilename
import com.qql2.condense.data.writeNode
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 提取（S10-6）：原材料 → 候选节点。
 *
 * 这是 PC 端 `src/extract.rs` 的**同口径精简版**。精简的地方只有三处，都不涉及判据：
 *  - 不做 `<known_concepts>` 的 bigram 检索（手机上先投喂**全部**已有标题，上限 64 条）；
 *  - 不做 bigram 近重复告警（PC 上也只是告警，不合并）；
 *  - 不做磁盘断点缓存（用「已提取」标记文件代替，粒度是整篇）。
 *
 * **不精简的是三条底线**（项目的地基是「可核对」，不是「不假」）：
 *  1. 每条陈述带 kind：材料里有依据 = ai_written（必须有引文），否则 ai_inferred；
 *  2. 引文必须**逐字**出现在原文的那一行；对不上就丢掉这条引文，并把它降级成 ai_inferred;
 *  3. 节点状态一律「候选」——没经过人的眼，不算数。
 */
object Extractor {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; prettyPrint = false }

    /* ────────────────────────── 提示词 ────────────────────────── */

    /**
     * 与 `src/extract.rs` 的 `EXTRACTION_SYSTEM_PROMPT` 同源。**改动要两边一起改**，
     * 否则手机和电脑切出来的图谱会分叉（同一批材料、两种粒度，最难查的那种不一致）。
     */
    val SYSTEM_PROMPT: String = """
你是知识图谱编译引擎（切片工，不是作者）。从原材料里切出概念节点，并给出概念间的关系边。

硬规则（违反任何一条即为废品）：
1. 陈述（content）的主语必须是本概念本身，独立成立。原文的逐字摘抄不许放进 content——摘抄只能作为引文支撑陈述。
2. 每条陈述必须标 kind：
   - "ai_written"：材料里有依据。citations 必须非空，每条引文给出 file（文件名）、line（行号）、quote（从原文逐字复制，含标点，不许改写删节）。
   - "ai_inferred"：材料里没有、来自你的训练知识。citations 必须为空数组。这类陈述要克制，宁缺毋滥。
3. 边的 type 只能是五类之一：Base（概念基础）/ Child（上下级）/ Use（使用）/ Mention（提及）/ Contradicts（矛盾）。
   note 必须用一句话说清这两个概念具体是什么关系，禁止「两者相关」「有关联」这类空话——写不出具体关系就别建这条边。
4. 不许编造材料里没有的引文。line 是该句在原文件中的行号（原文带行号提供）。
5. 只输出符合 schema 的 JSON。
6. 粒度（图谱好不好用全看这一条，违反即废品）：
   - 覆盖率优先：材料里讲到的每个独立事实都必须落到某个节点上。粒度变细 = 节点更多更聚焦，**不是**陈述更少——漏提同样算废品。
   - 一个节点只装一个概念：它的全部陈述必须关于同一件事。发现「其实在讲 A 和 B 两件事」，就把 B 拆出去单建节点。
   - 一条陈述只讲一件事：不许用「并且 / 同时 / 此外 / 也可以」把两个事实缝成一句，缝了就拆成两条。
   - 关系里的另一个概念要建节点：一条陈述若在讲「本概念 与 X」是什么关系，X 必须单独成节点（要有它自己的陈述），本节点只留「本概念本身是什么 / 怎么样」，两者关系写进 edges 的 note。
   - 每个节点 1-5 条陈述。超过 5 条 = 混进了别的概念，那就**拆**（拆不是删：拆走的每一条都必须在它自己的新节点里出现）。
   - 孤立可读（硬要求）：把节点标题和它的陈述单独抽出来、不参照任何其他节点，读者也必须看得懂。标题自带所属语境。
7. 同名消歧：<known_concepts> 里每个规范名标了它已收的材料。若与你手里的原材料属不同技术栈/库/生态，同名即不同物——新概念 title 必须带限定定语，绝不复用旧名。
8. 每条陈述必须配一个**问题**（question）——复习时它是卡片正面，陈述本身是背面答案。
   - 问题要自足：单独看也知道在问什么（带上主语，别写「它怎么样」）。
   - 不许是是非题或选择题，要让人真的回忆得出一段内容。
   - **不许在问题里泄露答案的关键词**。
""".trimIndent()

    private const val FORMAT_ANCHOR = """

输出要求：只输出一个 JSON 对象，禁止 markdown 代码围栏和任何解释文字。结构：
{"nodes":[{"title":"概念名","statements":[{"content":"…","question":"卡片正面要问的话","kind":"ai_written 或 ai_inferred","citations":[{"file":"文件名","line":行号,"quote":"逐字原文"}]}]}],
"edges":[{"from":"概念A","to":"概念B","type":"Base|Child|Use|Mention|Contradicts","note":"一句话具体关系"}]}
"""

    /** 原材料带行号喂给模型——引文的 line 必须能对回原文，这是「可核对」的实现方式。 */
    fun numbered(text: String): String =
        text.lines().mapIndexed { i, l -> "${i + 1}|$l" }.joinToString("\n")

    fun userPrompt(fileName: String, text: String, knownTitles: List<String>): String {
        val known = if (knownTitles.isEmpty()) {
            ""
        } else {
            buildString {
                append("\n\n<known_concepts>\n下面是知识图谱里已经存在的概念名（规范名）。\n")
                append("纪律：① 同一个东西 → title 必须逐字等于规范名；② 不同的东西 → 照常新建，不要硬凑；\n")
                append("③ 这段清单只是名字参考，不是可截取素材。\n规范名：")
                knownTitles.take(64).forEach { append("\n- ").append(it) }
                append("\n</known_concepts>")
            }
        }
        return "原材料文件：$fileName\n\n<material>\n${numbered(text)}\n</material>$known$FORMAT_ANCHOR"
    }

    /* ────────────────────────── 模型输出 ────────────────────────── */

    @Serializable
    data class RawStatement(
        val content: String = "",
        val question: String = "",
        val kind: String = "ai_written",
        val citations: List<RawCitation> = emptyList(),
    )

    @Serializable
    data class RawCitation(val file: String = "", val line: Int = 0, val quote: String = "")

    @Serializable
    data class RawNode(val title: String = "", val statements: List<RawStatement> = emptyList())

    @Serializable
    data class RawEdge(
        val from: String = "",
        val to: String = "",
        val type: String = "Mention",
        val note: String = "",
    )

    @Serializable
    data class RawResult(val nodes: List<RawNode> = emptyList(), val edges: List<RawEdge> = emptyList())

    /** 解析模型输出。带围栏、带解释文字、末尾多余内容都要能救回来——模型不保证听话。 */
    fun parse(text: String): RawResult? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching { json.decodeFromString<RawResult>(text.substring(start, end + 1)) }.getOrNull()
    }

    /* ────────────────────────── 构建节点 ────────────────────────── */

    /** Cortex 同款归一：小写 + 去空白 + 去 ASCII 标点。只用于「认不认为是同一个名字」。 */
    fun normalizeName(name: String): String =
        name.lowercase().filter { !it.isWhitespace() && !it.isAsciiPunctuation() }

    private fun Char.isAsciiPunctuation(): Boolean =
        this in '!'..'/' || this in ':'..'@' || this in '['..'`' || this in '{'..'~'

    fun slug(title: String): String = titleToFilename(title)

    data class BuildStats(
        var statements: Int = 0,
        var inferred: Int = 0,
        var citationsDropped: Int = 0,
        var citationsRepointed: Int = 0,
        var edges: Int = 0,
        var danglingEdges: Int = 0,
    )

    /**
     * 一次提取的结果：要写的节点 + 记账。
     *
     * 记账不是装饰——「丢掉了几条引文」是这个功能**可信度的唯一证据**。
     * 静默丢引文等于把 ai_written 的说法留在库里而依据没了。
     */
    data class Batch(
        val nodes: List<CondenseNode>,
        val stats: BuildStats,
        val dropped: List<String>,
    )

    /**
     * @param sourceText 原文（**不带行号**），引文逐字校验用这个
     */
    fun build(
        res: RawResult,
        sourceName: String,
        sourceText: String,
        model: String,
        at: String = nowShanghai(),
    ): Batch {
        val stats = BuildStats()
        val sourceLines = sourceText.replace("\r\n", "\n").lines()
        val out = mutableListOf<CondenseNode>()
        // 名字归一 → 本次产出的节点（边的两端要能对上，哪怕模型写的顺序是乱的）
        val byKey = HashMap<String, Int>()
        val keys = mutableListOf<String>()

        for (raw in res.nodes) {
            val title = raw.title.trim()
            if (title.isEmpty()) continue
            val base = slug(title)
            val statements = mutableListOf<Statement>()
            val footnotes = mutableListOf<Footnote>()
            var n = 0
            for (st in raw.statements) {
                val content = st.content.trim()
                if (content.isEmpty()) continue
                n += 1
                val id = "$base-s$n"
                var kind = SourceKind.parse(st.kind) ?: SourceKind.AI_WRITTEN
                val kept = mutableListOf<Citation>()
                for (c in st.citations) {
                    val quote = c.quote.trim()
                    if (quote.isEmpty()) continue
                    val atLine = sourceLines.getOrNull(c.line - 1).orEmpty()
                    if (atLine.contains(quote)) {
                        kept += Citation(sourceName, c.line, quote)
                        continue
                    }
                    // 行号错了但原文里确实有这句 → 把行号纠正过来，引文仍然是逐字的
                    val idx = sourceLines.indexOfFirst { it.contains(quote) }
                    if (idx >= 0) {
                        kept += Citation(sourceName, idx + 1, quote)
                        stats.citationsRepointed += 1
                    } else {
                        stats.citationsDropped += 1
                    }
                }
                if (kind == SourceKind.AI_WRITTEN && kept.isEmpty()) {
                    // 没有一条引文能对上 → 这句话没有依据，只能算推断。
                    // 不删它（删了就是悄悄吞掉内容），但必须降级，让待审队列能抓到。
                    kind = SourceKind.AI_INFERRED
                }
                if (kind == SourceKind.AI_INFERRED) stats.inferred += 1
                statements += Statement(content, id)
                footnotes += Footnote(
                    id = id,
                    kind = kind,
                    at = at,
                    by = model,
                    text = if (st.question.isBlank()) "" else "问「${st.question.trim()}」",
                    citations = kept,
                    history = emptyList(),
                )
                stats.statements += 1
            }
            if (statements.isEmpty()) continue
            val node = CondenseNode(
                title = title,
                status = NodeStatus.CANDIDATE,
                aliases = emptyList(),
                srs = Srs(),
                srsStmt = emptyMap(),
                srsEdge = emptyMap(),
                edges = emptyList(),
                built = listOf(
                    BuiltEntry(
                        by = "ai",
                        model = model,
                        at = at,
                        via = "extract",
                        src = sourceName,
                        targets = statements.map { it.footnoteId },
                    ),
                ),
                statements = statements,
                footnotes = footnotes,
            )
            out += node
            keys += normalizeName(title)
            byKey[normalizeName(title)] = out.lastIndex
        }

        // 边：两端都在本批产出里才挂（悬空边不建，否则节点里会出现指向不存在概念的 to）。
        // 先攒在 map 里再 copy 一次——CondenseNode 是不可变的，边还要写脚注，边建边改很别扭。
        val edgesByKey = HashMap<String, MutableList<Edge>>()
        val edgeNoteByKey = HashMap<String, MutableList<Footnote>>()
        for (e in res.edges) {
            val fromKey = normalizeName(e.from.trim())
            val toKey = normalizeName(e.to.trim())
            if (!byKey.containsKey(fromKey)) continue
            if (!byKey.containsKey(toKey)) {
                stats.danglingEdges += 1
                continue
            }
            val to = e.to.trim()
            if (to.isEmpty()) continue
            val list = edgesByKey.getOrPut(fromKey) { mutableListOf() }
            if (list.any { normalizeName(it.to) == toKey }) continue // 同一条边不重复挂
            val id = "e-${list.size + 1}"
            val note = e.note.trim()
            list += Edge(e.type, to, NodeStatus.CANDIDATE.wire, id, note)
            edgeNoteByKey.getOrPut(fromKey) { mutableListOf() } += Footnote(
                id = id, kind = null, at = at, by = null, text = note,
                citations = emptyList(), history = emptyList(),
            )
            stats.edges += 1
        }
        val finalNodes = out.mapIndexed { i, n ->
            val k = keys[i]
            n.copy(
                edges = edgesByKey[k].orEmpty(),
                footnotes = n.footnotes + edgeNoteByKey[k].orEmpty(),
            )
        }

        return Batch(finalNodes, stats, finalNodes.map { it.title })
    }

    /**
     * 落盘：已有的同名节点**合并**（续号追加陈述与边），不覆盖。
     *
     * 合并而不是覆盖，是因为同一批材料里不同文件会讲到同一个概念——PC 端实测
     * 5 份材料 → 35 节点里有 10 个是同名合并出来的。覆盖会把先提取的内容扔掉。
     */
    fun write(nodesDir: java.io.File, batch: Batch): Pair<Int, Int> {
        var written = 0
        var merged = 0
        for (node in batch.nodes) {
            val f = java.io.File(nodesDir, titleToFilename(node.title) + ".md")
            val existing = if (f.exists()) {
                runCatching { readNode(f.readText()) }.getOrNull()
            } else {
                null
            }
            if (existing == null) {
                f.writeText(writeNode(node))
                written += 1
                continue
            }
            // 续号：{base}-sN 接着现有的最大号往后排
            val base = slug(existing.title)
            var next = existing.footnotes
                .filter { it.id.startsWith("$base-s") }
                .mapNotNull { it.id.removePrefix("$base-s").toIntOrNull() }
                .maxOrNull() ?: 0
            val addSt = mutableListOf<Statement>()
            val addFn = mutableListOf<Footnote>()
            for (i in node.statements.indices) {
                next += 1
                val oldId = node.statements[i].footnoteId
                val newId = "$base-s$next"
                addSt += Statement(node.statements[i].text, newId)
                val fn = node.footnotes.firstOrNull { it.id == oldId } ?: continue
                addFn += fn.copy(id = newId)
            }
            val addEdges = mutableListOf<Edge>()
            val addEdgeFn = mutableListOf<Footnote>()
            for (e in node.edges) {
                if (existing.edges.any { normalizeName(it.to) == normalizeName(e.to) && it.type == e.type }) continue
                var k = existing.footnotes.size + addEdgeFn.size + 1
                while (existing.footnotes.any { it.id == "e-$k" } || addEdgeFn.any { it.id == "e-$k" }) k += 1
                val id = "e-$k"
                addEdges += e.copy(noteId = id)
                addEdgeFn += Footnote(id, null, nowShanghai(), null, e.noteText, emptyList(), emptyList())
            }
            val mergedNode = existing.copy(
                statements = existing.statements + addSt,
                footnotes = existing.footnotes + addFn + addEdgeFn,
                edges = existing.edges + addEdges,
                built = existing.built + node.built,
            )
            f.writeText(writeNode(mergedNode))
            merged += 1
        }
        return written to merged
    }
}
