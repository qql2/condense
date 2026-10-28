package com.qql2.condense.data

import java.util.TreeMap

/**
 * node_file —— 节点文件的读取（Kotlin 版，只读）
 *
 * 从 Rust `src/node_file.rs` 的 `read_node` 平移。格式 v0.1 的三条决策不变：
 *   D1 节点身份 = title，文件 = nodes/<title>.md，边 to: 引 title
 *   D2 脚注严格首行 `[^id]: kind · at · by`（kind ∈ ai_written/ai_inferred/user/fused），
 *      依据锚点 `依据《file:line》` + `> 逐字引文`，历史锚点 `历史[kind · at]: content`
 *      其余自由 Markdown，parser 只咬死上述锚点
 *   D3 零第三方依赖（与 Rust 版同构，便于逐条对照）
 *
 * **本轮只做读**。写回（序列化 md）排在 S5，且必须先过三道防线
 * （共享 fixture / 字节级往返 / 端到端对账）才允许碰用户数据——
 * 读错只是显示错，写错是把人家的知识库改坏。
 */
class NodeFileException(message: String) : Exception(message)

enum class SourceKind(val wire: String) {
    AI_WRITTEN("ai_written"),
    AI_INFERRED("ai_inferred"),
    USER("user"),

    /** 融合陈述（归并自其它陈述的新内容）。徽章常驻——认可后 kind 不动。 */
    FUSED("fused");

    companion object {
        fun parse(s: String): SourceKind? = entries.firstOrNull { it.wire == s }
    }
}

/**
 * 节点状态。**不是 enum，是「包着原始字符串的值类」**——这一点在写回（S5）时是硬要求。
 *
 * Rust 侧 `CondenseNode.status` 是 `String`，写回时原样吐出。Kotlin 侧原来把它解析成
 * 四个枚举值，未知值（手改的「草案」、以后新增的「归档」）一律折成 `UNKNOWN("")`——
 * 读的时候只丢一个标签，写回的时候就是把别人的 status 清空。**读错只是显示错，
 * 写错是改坏知识库**，所以这里必须能保存原文。
 *
 * 换成 value class 后 `status == NodeStatus.FORMAL` 仍然成立（按 raw 比较），
 * 调用方不用改判断逻辑。
 */
@JvmInline
value class NodeStatus(val wire: String) {
    /** UI 显示用。未知值原样显示——比显示「?」诚实：文件里写了什么就能看见什么。 */
    val label: String get() = wire.ifEmpty { "?" }

    override fun toString(): String = label

    companion object {
        val CANDIDATE = NodeStatus("候选")
        val FORMAL = NodeStatus("正式")
        val YOURS = NodeStatus("你的")

        /** 占位用（节点查不到时）。写回路径不该出现——真写出去就是一个空 status。 */
        val UNKNOWN = NodeStatus("")

        fun parse(s: String): NodeStatus = NodeStatus(s)
    }
}

data class Citation(val file: String, val line: Int, val quote: String)

/**
 * 一条历史项。`depth` 让它能表达**树**：
 * 0 = 这条陈述自己的旧版本；≥1 = 被吸收陈述带来的子树，深度由 md 里 `↳` 的个数承载。
 *
 * 不做 children 递归：md 是唯一真相源，缩进/前缀本来就是扁平序列上的相对量，
 * 写成扁平 List 后读写各改一处即可。实际树深只有 1~2 层。
 */
data class HistoryEntry(
    val kind: SourceKind,
    val at: String,
    val content: String,
    val citation: Citation?,
    val depth: Int,
)

/** 陈述脚注（kind 存在）或边说明脚注（kind 为空） */
data class Footnote(
    val id: String,
    val kind: SourceKind?,
    val at: String?,
    val by: String?,
    val text: String,
    val citations: List<Citation>,
    val history: List<HistoryEntry>,
)

data class Statement(val text: String, val footnoteId: String)

data class Edge(
    val type: String,
    val to: String,
    val status: String,
    val noteId: String,
    val noteText: String,
)

data class Srs(
    val due: String? = null,
    val snooze: String? = null,
    val interval: Double = 0.0,
    val ease: Double = 2.5,
    val reps: Double = 0.0,
)

data class BuiltEntry(
    val by: String,
    val model: String?,
    val at: String,
    val via: String,
    val src: String?,
    val targets: List<String>,
)

data class CondenseNode(
    val title: String,
    val status: NodeStatus,
    val aliases: List<String>,
    val srs: Srs,
    val srsStmt: Map<String, Srs>,
    val srsEdge: Map<String, Srs>,
    val edges: List<Edge>,
    val built: List<BuiltEntry>,
    val statements: List<Statement>,
    val footnotes: List<Footnote>,
) {
    /** 陈述脚注（有 kind 的那些），UI 展开陈述依据时用。 */
    val statementFootnotes: Map<String, Footnote> by lazy {
        footnotes.filter { it.kind != null }.associateBy { it.id }
    }
}

/* ────────────────────────── 锚点解析 ────────────────────────── */

/** `^(ai_written|ai_inferred|user|fused)\s*·\s*(.+?)\s*·\s*(.+)$` */
private fun parseKindLine(s: String): Triple<SourceKind, String, String>? {
    for (k in SourceKind.entries) {
        if (!s.startsWith(k.wire)) continue
        var rest = s.substring(k.wire.length).trimStart()
        // 前缀命中但不是分隔符：不再试其它 kind（与 Rust 一致——前缀互不重叠）
        if (!rest.startsWith("·")) return null
        rest = rest.substring(1).trimStart()
        val pos = rest.indexOf('·')
        if (pos < 0) return null
        val g2 = rest.substring(0, pos).trim()
        val g3 = rest.substring(pos + 1).trim()
        if (g2.isEmpty() || g3.isEmpty()) return null
        return Triple(k, g2, g3)
    }
    return null
}

/** `^依据《(.+?):(\d+)》$` */
private fun parseCitAnchor(s: String): Pair<String, Int>? {
    if (!s.startsWith("依据《") || !s.endsWith("》")) return null
    val inner = s.substring(3, s.length - 1)
    var i = inner.length - 1
    while (i > 0) {
        if (inner[i] == ':') {
            val after = inner.substring(i + 1)
            // 只认 ASCII 数字（与 Rust 的 is_ascii_digit 一致，全角数字不算）
            if (after.isNotEmpty() && after.all { it in '0'..'9' }) {
                return inner.substring(0, i) to (after.toIntOrNull() ?: return null)
            }
        }
        i--
    }
    return null
}

private class HistAnchor(val kind: SourceKind, val at: String, val content: String, val depth: Int)

/** `^↳*历史\[(kind)\s*·\s*(.+?)\]:\s*(.*)$` —— 返回 (来源, 时间, 内容, 层级) */
private fun parseHistAnchor(s: String): HistAnchor? {
    var depth = 0
    var rest = s
    while (rest.startsWith("↳")) {
        depth = if (depth < 255) depth + 1 else 255
        rest = rest.substring(1)
    }
    if (!rest.startsWith("历史[")) return null
    rest = rest.substring(3)
    val sp = rest.indexOf('·')
    if (sp < 0) return null
    // kind 取到第一个 · 为止，交给 SourceKind.parse 认——不在这里再抄一份名单：
    // Rust 版这里手写过 [ai_written, ai_inferred, user]，漏了 fused，
    // 于是 `历史[fused · …]` 解析失败、被当成脚注正文吞掉。
    val kind = SourceKind.parse(rest.substring(0, sp).trim()) ?: return null
    var after = rest.substring(sp)
    after = after.substring(1).trimStart()
    val pos = after.indexOf("]:")
    if (pos < 0) return null
    val g2 = after.substring(0, pos).trim()
    if (g2.isEmpty()) return null
    return HistAnchor(kind, g2, after.substring(pos + 2).trim(), depth)
}

/** `^(.+)\[\^([^\]]+)\]\s*$` —— 贪婪：取行尾最后一个 `[^id]` */
private fun parseStmtLine(line: String): Pair<String, String>? {
    val t = line.trimEnd()
    if (!t.endsWith("]")) return null
    val start = t.lastIndexOf("[^")
    if (start < 0) return null
    val id = t.substring(start + 2, t.length - 1)
    if (id.isEmpty() || id.contains(']')) return null
    val text = t.substring(0, start)
    if (text.isEmpty()) return null
    return text to id
}

/** 正文里是否还残留另一个脚注标记（一句只能有一个句尾标记） */
private fun hasFootnoteMarker(s: String): Boolean {
    var rest = s
    while (true) {
        val i = rest.indexOf("[^")
        if (i < 0) return false
        val after = rest.substring(i + 2)
        val j = after.indexOf(']')
        if (j >= 0 && after.substring(0, j).isNotEmpty()) return true
        rest = after
    }
}

/** `^\[\^([^\]]+)\]:(.*)$` —— 脚注定义首行 */
private fun footnoteHead(line: String): Pair<String, String>? {
    if (!line.startsWith("[^")) return null
    val p = line.indexOf(']')
    if (p < 0) return null
    if (p + 1 >= line.length || line[p + 1] != ':') return null
    val id = line.substring(2, p)
    if (id.isEmpty()) return null
    return id to line.substring(p + 2).trim()
}

/* ────────────────────────── 读 ────────────────────────── */

private fun splitFrontmatter(md: String): Pair<String, String> {
    val normalized = md.replace("\r\n", "\n")
    val lines = normalized.split('\n')
    if (lines.firstOrNull()?.trim() != "---") {
        throw NodeFileException("文件必须以 --- frontmatter 开头")
    }
    var end = -1
    for (i in 1 until lines.size) {
        if (lines[i].trim() == "---") {
            end = i
            break
        }
    }
    if (end < 0) throw NodeFileException("frontmatter 未闭合（缺第二个 ---）")
    return lines.subList(1, end).joinToString("\n") to lines.subList(end + 1, lines.size).joinToString("\n")
}

private fun numField(m: Map<String, YamlValue>, key: String, default: Double): Double =
    (m[key] as? YamlValue.Num)?.v ?: default

/** `^\[\^([^\]]+)\]$` */
private fun parseNoteRef(s: String): String? {
    if (!s.startsWith("[^") || !s.endsWith("]")) return null
    val inner = s.substring(2, s.length - 1)
    return if (inner.isEmpty() || inner.contains(']')) null else inner
}

private fun fmToEdges(v: YamlValue?): List<Edge> {
    if (v == null || v is YamlValue.Null) return emptyList()
    val items = v.asSeqOrNull() ?: throw NodeFileException("edges 必须是列表")
    return items.mapIndexed { i, item ->
        val m = item.asMapOrNull() ?: throw NodeFileException("edges[$i] 必须是映射")
        val vals = listOf("type", "to", "status", "note").map { k ->
            m[k]?.asStrOrNull() ?: throw NodeFileException("edges[$i].$k 缺失或不是字符串")
        }
        val noteId = parseNoteRef(vals[3])
            ?: throw NodeFileException("edges[$i].note 必须是 [^id] 形式，得到: ${vals[3]}")
        Edge(vals[0], vals[1], vals[2], noteId, "")
    }
}

private fun fmToBuilt(v: YamlValue?): List<BuiltEntry> {
    if (v == null || v is YamlValue.Null) return emptyList()
    val items = v.asSeqOrNull() ?: throw NodeFileException("built 必须是列表")
    return items.mapIndexed { i, item ->
        val m = item.asMapOrNull() ?: throw NodeFileException("built[$i] 必须是映射")
        val by = m["by"]?.asStrOrNull()
        val at = m["at"]?.asStrOrNull()
        val via = m["via"]?.asStrOrNull()
        if (by == null || at == null || via == null) throw NodeFileException("built[$i] 缺 by/at/via")
        BuiltEntry(
            by = by,
            model = m["model"]?.asStrOrNull(),
            at = at,
            via = via,
            src = m["src"]?.asStrOrNull(),
            targets = m["targets"]?.asStrOrNull()?.split('|')?.filter { it.isNotEmpty() } ?: emptyList(),
        )
    }
}

private fun collectSrsMap(fm: Map<String, YamlValue>, prefix: String): Map<String, Srs> {
    val out = TreeMap<String, Srs>()
    for ((k, v) in fm) {
        if (!k.startsWith(prefix)) continue
        // 值不是流式映射的条目忽略（容忍手改坏行，不让整个文件读不出来）
        val m = v.asMapOrNull() ?: continue
        out[k.substring(prefix.length)] = srsFromMap(m)
    }
    return out
}

private fun srsFromMap(m: Map<String, YamlValue>): Srs = Srs(
    due = m["due"]?.asStrOrNull(),
    snooze = m["snooze"]?.asStrOrNull(),
    interval = numField(m, "interval", 0.0),
    ease = numField(m, "ease", 2.5),
    reps = numField(m, "reps", 0.0),
)

private class Collected(val id: String, var payload: String, val cont: MutableList<String>, val next: Int)

/** 收集一个脚注的原始行（首行 payload + 续行数组，续行已去缩进） */
private fun collectFootnotes(bodyLines: List<String>, startIdx: Int, startLineNo: Int): Collected {
    val head = footnoteHead(bodyLines[startIdx])
        ?: throw NodeFileException("第 $startLineNo 行不是脚注定义: ${bodyLines[startIdx]}")
    var payload = head.second
    val cont = mutableListOf<String>()
    var i = startIdx + 1
    var indent: Int? = null
    while (i < bodyLines.size) {
        val l = bodyLines[i]
        if (l.isBlank()) {
            i++
            continue // 脚注之间的空行
        }
        val first = l.firstOrNull() ?: 'x'
        if (!(first == ' ' || first == '\t')) break // 回到列 0：下一个脚注或结束
        val ind = l.length - l.trimStart().length
        if (indent == null) indent = ind
        val stripped = l.substring(minOf(indent, l.length)).trimEnd()
        if (payload.isEmpty() && cont.isEmpty()) payload = stripped else cont.add(stripped)
        i++
    }
    return Collected(head.first, payload, cont, i)
}

private sealed interface CitSlot {
    data class Own(val i: Int) : CitSlot
    data class Hist(val i: Int) : CitSlot
}

private fun parseStatementFootnote(id: String, payload: String, cont: List<String>, lineNo: Int): Footnote {
    val (kind, at, by) = parseKindLine(payload)
        ?: throw NodeFileException("第 $lineNo 行脚注 [$id] 首行不是 kind · at · by: $payload")
    val citations = mutableListOf<Citation>()
    val history = mutableListOf<HistoryEntry>()
    var openHist: Int? = null
    var openCit: CitSlot? = null
    // 自由文本按原顺序累积。**不能事后重扫一遍再 join**：Rust 版是
    // 「text 为空就赋这一行、否则 concatenate」，当某行续行缩进不足首行、被剥成空串时，
    // 它会把这个空串吸收掉；重扫再 join 会留下一个前导换行，字节级比对就差了。
    var text = ""
    for (line in cont) {
        val h = parseHistAnchor(line)
        if (h != null) {
            // 夹一层：扁平表示法允许「跳到不存在的父级」（手改文件能造出来），
            // 前端按 depth 缩进时那种行会悬空。深度最多比上一条多 1。
            val prev = history.lastOrNull()?.depth ?: 0
            val depth = minOf(h.depth, prev + 1)
            history.add(HistoryEntry(h.kind, h.at, h.content, null, depth))
            openHist = history.size - 1
            openCit = null
            continue
        }
        val cit = parseCitAnchor(line)
        if (cit != null) {
            val c = Citation(cit.first, cit.second, "")
            val hi = openHist
            if (hi != null) {
                history[hi] = history[hi].copy(citation = c)
                openCit = CitSlot.Hist(hi)
            } else {
                citations.add(c)
                openCit = CitSlot.Own(citations.size - 1)
            }
            continue
        }
        if (line.startsWith(">")) {
            // 只剥 writer 固定写的那一个空格，引文自身的缩进要原样保留——
            // 引文是「逐字」的，缩进有意义（代码块的层级）。
            val after = line.substring(1)
            val q = if (after.startsWith(" ")) after.substring(1) else after
            when (val slot = openCit) {
                null -> throw NodeFileException("第 $lineNo 行脚注 [$id] 的引文行前面没有 依据《》: $line")
                is CitSlot.Own -> {
                    val old = citations[slot.i]
                    citations[slot.i] = old.copy(quote = if (old.quote.isEmpty()) q else old.quote + "\n" + q)
                }
                is CitSlot.Hist -> {
                    val old = history[slot.i]
                    // 进 Hist 分支的前提就是这轮刚给 history[i] 赋过 citation，不会是 null
                    val cit = old.citation ?: Citation("", 0, "")
                    history[slot.i] = old.copy(
                        citation = cit.copy(quote = if (cit.quote.isEmpty()) q else cit.quote + "\n" + q),
                    )
                }
            }
            continue
        }
        openCit = null
        text = if (text.isEmpty()) line else text + "\n" + line
    }
    return Footnote(id, kind, at, by, text, citations, history)
}

private fun parseEdgeFootnote(id: String, payload: String, cont: List<String>): Footnote = Footnote(
    id = id,
    kind = null,
    at = null,
    by = null,
    text = (listOf(payload) + cont).filter { it.isNotEmpty() }.joinToString("\n"),
    citations = emptyList(),
    history = emptyList(),
)

/**
 * 解析一个节点文件。
 *
 * 严格的边界：正文第一行必须是 `# 标题` 且与 frontmatter title 一致；每句陈述必须
 * 以 `[^id]` 结尾；所有脚注必须被引用（孤儿脚注报错）；陈述脚注必须有 kind、
 * 边说明脚注不能有 kind。这些不是「过度严格」，是让格式漂移在第一时间暴露。
 */
fun readNode(md: String): CondenseNode {
    val (fmText, body) = splitFrontmatter(md)
    val fm = try {
        parseYaml(fmText)
    } catch (e: YamlException) {
        throw NodeFileException("frontmatter 解析失败: ${e.message}")
    }

    val title = fm["title"]?.asStrOrNull() ?: throw NodeFileException("frontmatter 缺 title")
    val statusRaw = fm["status"]?.asStrOrNull() ?: throw NodeFileException("frontmatter 缺 status")
    val srs = fm["srs"]?.asMapOrNull()?.let { srsFromMap(it) } ?: Srs()
    val aliases = fm["aliases"]?.asSeqOrNull()?.mapNotNull { it.asStrOrNull() } ?: emptyList()

    val bodyLines = body.split('\n')
    val statements = mutableListOf<Statement>()
    val footnotes = mutableListOf<Footnote>()
    val edges = fmToEdges(fm["edges"])

    var i = 0
    var headingSeen = false
    var inFootnotes = false
    while (i < bodyLines.size) {
        val line = bodyLines[i].trimEnd('\r')
        val lineNo = i + 1
        if (line.isBlank()) {
            i++
            continue
        }

        if (!headingSeen && !inFootnotes) {
            if (line.startsWith("# ") && line.length > 2) {
                val h = line.substring(2)
                if (h.trim() != title) {
                    throw NodeFileException("第 $lineNo 行：正文标题「$h」与 frontmatter title「$title」不一致")
                }
                headingSeen = true
                i++
                continue
            }
            throw NodeFileException("第 $lineNo 行：正文必须以 \"# 标题\" 开头，得到: $line")
        }

        if (!inFootnotes && footnoteHead(line) != null) {
            inFootnotes = true
            continue // 下一轮同一行进 inFootnotes 分支
        }
        if (inFootnotes) {
            val collected = collectFootnotes(bodyLines, i, lineNo)
            val isStatement = parseKindLine(collected.payload) != null
            footnotes.add(
                if (isStatement) {
                    parseStatementFootnote(collected.id, collected.payload, collected.cont, lineNo)
                } else {
                    parseEdgeFootnote(collected.id, collected.payload, collected.cont)
                },
            )
            i = collected.next
            continue
        }

        if (line.startsWith("<!--")) {
            if (!line.trimEnd().endsWith("-->")) throw NodeFileException("第 $lineNo 行：暂不支持跨行注释")
            i++
            continue
        }
        val stmt = parseStmtLine(line)
        if (stmt != null) {
            if (hasFootnoteMarker(stmt.first)) {
                throw NodeFileException("第 $lineNo 行：一句陈述只能有一个句尾脚注标记")
            }
            statements.add(Statement(stmt.first.trim(), stmt.second))
            i++
            continue
        }
        throw NodeFileException("第 $lineNo 行：正文出现无法识别的行: $line")
    }
    if (!headingSeen) throw NodeFileException("正文缺少 \"# 标题\" 行")

    // 引用完整性
    val byId = footnotes.associateBy { it.id }
    val used = mutableSetOf<String>()
    statements.forEachIndexed { idx, st ->
        val f = byId[st.footnoteId]
            ?: throw NodeFileException("第 ${idx + 1} 句的脚注 [^${st.footnoteId}] 不存在")
        if (f.kind == null) throw NodeFileException("陈述 [^${st.footnoteId}] 的脚注缺少 kind 首行")
        used.add(st.footnoteId)
    }
    val edgesWithText = edges.map { e ->
        val f = byId[e.noteId]
            ?: throw NodeFileException("边 ${e.type}→${e.to} 的说明脚注 [^${e.noteId}] 不存在")
        if (f.kind != null) throw NodeFileException("边说明脚注 [^${e.noteId}] 不应带 kind 首行")
        used.add(e.noteId)
        e.copy(noteText = f.text)
    }
    footnotes.firstOrNull { it.id !in used }?.let {
        throw NodeFileException("脚注 [^${it.id}] 没有被任何陈述或边引用（孤儿脚注）")
    }

    return CondenseNode(
        title = title,
        status = NodeStatus.parse(statusRaw),
        aliases = aliases,
        srs = srs,
        srsStmt = collectSrsMap(fm, "srs_stmt."),
        srsEdge = collectSrsMap(fm, "srs_edge."),
        edges = edgesWithText,
        built = fmToBuilt(fm["built"]),
        statements = statements,
        footnotes = footnotes,
    )
}

/* ────────────────────────── 文件名净化（D1「title 即文件名」的写入层职责） ────────────────────────── */

/**
 * 文件名非法字符 → 全角替身。
 * `/` `\` 是路径分隔符；`:` 在 Windows 非法且 macOS 下易被误认 scheme；
 * `*` `?` `"` `<` `>` `|` 在 Windows 非法。
 *
 * **净化只改文件名，文件内 title 一律原样不动**——title 是身份，文件名只是存储键。
 */
private val FILENAME_ESCAPES = mapOf(
    '/' to '／', '\\' to '＼', ':' to '：', '*' to '＊', '?' to '？',
    '"' to '＂', '<' to '＜', '>' to '＞', '|' to '｜',
)

/** Windows 保留设备名（不带扩展名也中招，如 `con.md` 就是 CON 设备）。 */
private val WINDOWS_RESERVED: Set<String> =
    setOf("con", "prn", "aux", "nul") + (1..9).flatMap { listOf("com$it", "lpt$it") }

/** 文件名主体（不含 .md）的字节上限。ext4 / APFS 都是 255 字节，给 `.md` 留余量。 */
private const val FILENAME_MAX_BYTES = 240

/**
 * title → 落盘文件名（不含 `.md` 后缀）。逐条对照 Rust `title_to_filename`。
 *
 * 写操作必须靠它把 title 反推成路径。读的时候不需要——读是 `list()` 拿到的真名。
 * 所以这条规则只要有一点和 Rust 不一致，手机认可节点就会去找一个不存在的路径，
 * 报「找不到节点文件」，而电脑上同一个节点好好的。
 *
 * 真实语料 537 个文件的往返测试会顺带验证这一点（每个节点的 title 反推回来必须
 * 等于它自己的文件名），不用另外造样例。
 */
fun titleToFilename(title: String): String {
    var s = title
        .filter { !it.isISOControl() } // 控制字符（含 \n \r \t \0）直接丢弃
        .map { FILENAME_ESCAPES[it] ?: it }
        .joinToString("")
    // 收尾清理：Windows 吃掉尾部点/空格，前导点会变成隐藏文件
    s = s.trim().trim('.').trim()
    if (s.isEmpty()) s = "untitled"
    if (WINDOWS_RESERVED.any { it.equals(s, ignoreCase = true) }) s = s + "_"
    return truncateBytes(s, FILENAME_MAX_BYTES)
}

/** 按字节截断，且不切断 UTF-8 字符（Rust 用 `is_char_boundary`，这里按首字节判断）。 */
private fun truncateBytes(s: String, max: Int): String {
    val bytes = s.toByteArray(Charsets.UTF_8)
    if (bytes.size <= max) return s
    var end = max
    // UTF-8 续字节是 10xxxxxx；退到第一个「不是续字节」的位置 = 字符起点 = 合法截断点
    while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) end--
    return String(bytes, 0, end, Charsets.UTF_8)
}

/* ────────────────────────── 写 ────────────────────────── */

/** 脚注续行缩进。读取时按「首条续行的缩进」推断，写出时统一用它——canonical 格式。 */
private const val CONT_INDENT = 5

private fun footnoteBlock(f: Footnote): String {
    val pad = " ".repeat(CONT_INDENT)
    val kind = f.kind
    if (kind == null) {
        // 边说明脚注（无 kind 首行）。多行时**必须**缩进续行：collectFootnotes 见到
        // 顶格行就当「下一个脚注」，于是写出来的文件自己读不回来。
        if (!f.text.contains('\n')) return "[^${f.id}]: ${f.text}"
        return f.text.split('\n').mapIndexed { i, t ->
            if (i == 0) "[^${f.id}]: $t" else "$pad$t"
        }.joinToString("\n")
    }
    val out = mutableListOf("[^${f.id}]: ${kind.wire} · ${f.at ?: ""} · ${f.by ?: ""}")
    fun emitCit(c: Citation) {
        out.add("${pad}依据《${c.file}:${c.line}》")
        for (q in c.quote.split('\n')) out.add("$pad> $q")
    }
    if (f.text.isNotEmpty()) {
        for (t in f.text.split('\n')) out.add("$pad$t")
    }
    for (c in f.citations) emitCit(c)
    for (h in f.history) {
        // `↳` 的个数 = 层级；缩进不动（CONT_INDENT 是续行收集的锚）
        out.add("$pad${"↳".repeat(h.depth)}历史[${h.kind.wire} · ${h.at}]: ${h.content}")
        h.citation?.let { emitCit(it) }
    }
    return out.joinToString("\n")
}

/**
 * D19 细颗粒调度一行（`srs_stmt.<id>: {…}`）。
 * id 含会破坏顶层键解析的字符（`: { } , [ ] # 空白`）时跳过不写——
 * 调度不丢内容，只是该条暂不排期。
 */
private fun srsItemLine(prefix: String, id: String, s: Srs): String? {
    if (id.isEmpty() || id.any { it in ":{}[],# \t" }) return null
    val pairs = mutableListOf<Pair<String, YamlValue>>(
        "due" to (s.due?.let { YamlValue.Str(it) } ?: YamlValue.Null),
        "interval" to YamlValue.Num(s.interval),
        "ease" to YamlValue.Num(s.ease),
        "reps" to YamlValue.Num(s.reps),
    )
    s.snooze?.let { pairs.add("snooze" to YamlValue.Str(it)) }
    return "$prefix.$id: ${flowMap(pairs)}"
}

/**
 * 序列化一个节点文件（canonical 格式）。逐行对照 Rust `write_node`。
 *
 * 三条不变量（写回路径的地基，测试直接按它们断言）：
 *  1. **幂等**：`readNode(writeNode(n)).let { writeNode(it) } == writeNode(n)`；
 *  2. **字段不丢**：读出来什么就写回去什么，不认识的 frontmatter 键是唯一例外
 *     （writer 只写自己知道的键——这与 Rust 一致，也是 PC 端的既有行为）；
 *  3. **顺序稳定**：陈述按正文顺序、脚注按首次引用顺序、srs_* 按 id 字典序。
 *
 * 校验先于输出：陈述脚注必须有 kind、边说明脚注必须没有 kind、被引用的脚注必须存在。
 * 这些在读的时候就检过了，这里再检一次是为了「手工拼出来的 CondenseNode」也拦得住——
 * 写坏一个文件比抛一个异常贵得多。
 */
fun writeNode(node: CondenseNode): String {
    val l = mutableListOf<String>()
    l.add("---")
    l.add("title: ${flowValue(YamlValue.Str(node.title))}")
    l.add("status: ${flowValue(YamlValue.Str(node.status.wire))}")

    val srsPairs = mutableListOf<Pair<String, YamlValue>>(
        "due" to (node.srs.due?.let { YamlValue.Str(it) } ?: YamlValue.Null),
        "interval" to YamlValue.Num(node.srs.interval),
        "ease" to YamlValue.Num(node.srs.ease),
        "reps" to YamlValue.Num(node.srs.reps),
    )
    // snooze 只在有值时写——旧文件没这个字段，重写保持逐字节不变
    node.srs.snooze?.let { srsPairs.add("snooze" to YamlValue.Str(it)) }
    l.add("srs: ${flowMap(srsPairs)}")

    // 别名空则一个键都不写（旧文件逐字节不变），块式列表逐行
    if (node.aliases.isNotEmpty()) {
        l.add("aliases:")
        for (a in node.aliases) l.add("- ${flowValue(YamlValue.Str(a))}")
    }
    for ((id, s) in node.srsStmt) srsItemLine("srs_stmt", id, s)?.let { l.add(it) }
    for ((id, s) in node.srsEdge) srsItemLine("srs_edge", id, s)?.let { l.add(it) }

    l.add("edges:")
    for (e in node.edges) {
        l.add(
            "- " + flowMap(
                listOf(
                    "type" to YamlValue.Str(e.type),
                    "to" to YamlValue.Str(e.to),
                    "status" to YamlValue.Str(e.status),
                    "note" to YamlValue.Str("[^${e.noteId}]"),
                ),
            ),
        )
    }

    l.add("built:")
    for (b in node.built) {
        val entries = mutableListOf<Pair<String, YamlValue>>(
            "by" to YamlValue.Str(b.by),
            "at" to YamlValue.Str(b.at),
            "via" to YamlValue.Str(b.via),
        )
        b.model?.takeIf { it.isNotEmpty() }?.let { entries.add("model" to YamlValue.Str(it)) }
        b.src?.takeIf { it.isNotEmpty() }?.let { entries.add("src" to YamlValue.Str(it)) }
        if (b.targets.isNotEmpty()) {
            entries.add("targets" to YamlValue.Str(b.targets.joinToString("|")))
        }
        l.add("- ${flowMap(entries)}")
    }
    l.add("---")
    l.add("")
    l.add("# ${node.title}")
    l.add("")
    for (st in node.statements) l.add("${st.text}[^${st.footnoteId}]")
    l.add("")
    l.add("<!-- ── 脚注区：正文不显示，点角标才展开 ── -->")
    l.add("")

    val byId = node.footnotes.associateBy { it.id }
    val emitted = mutableSetOf<String>()
    for (st in node.statements) {
        if (!emitted.add(st.footnoteId)) continue
        val f = byId[st.footnoteId]
        if (f == null || f.kind == null) {
            throw NodeFileException("陈述引用的脚注 [^${st.footnoteId}] 缺失或无 kind")
        }
        l.add(footnoteBlock(f))
        l.add("")
    }
    for (e in node.edges) {
        if (!emitted.add(e.noteId)) continue
        val f = byId[e.noteId] ?: throw NodeFileException("边说明脚注 [^${e.noteId}] 缺失")
        if (f.kind != null) throw NodeFileException("边说明脚注 [^${e.noteId}] 不应带 kind")
        l.add(footnoteBlock(f))
        l.add("")
    }
    while (l.isNotEmpty() && l.last().isEmpty()) l.removeAt(l.size - 1)
    return l.joinToString("\n") + "\n"
}
