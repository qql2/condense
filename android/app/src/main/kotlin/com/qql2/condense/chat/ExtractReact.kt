package com.qql2.condense.chat

import com.qql2.condense.data.CoreOps
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.security.MessageDigest

/**
 * 文档提取的 **ReAct 会话状态**（S255）。
 *
 * ## 为什么改成 ReAct
 *
 * 旧提取是「一次请求提整篇 → 太长了按 900 字机械切段 → 每段各发一次请求」：
 * - 切段是按字数硬切的，常把一段完整论述拆到两段，模型看不到前后文，跨段关系变少；
 * - 段号、段长、重试、续跑散在 UI 里，用户得自己盯着面板；
 * - 只有「断点」能续，**为什么这么切、读到哪里、提了哪些**都没落盘。
 *
 * ReAct 化之后：Agent（本地或对话里的）自己循环「想 → 读一片 → 提一片 → 落状态 → 看结果 → 定下一步」。
 * 每一步都写进本机 JSON 会话文件（原子覆盖），于是：
 * - **不用分段**：读多大、按标题还是按段读，由模型按材料结构自己规划（[plan]）；
 * - **断点续传**：进程被杀/切后台/用户离开，下次 [status] 就能看到游标、计划、已提节点；
 * - **可质量把关**：每次提交都走 [PartialJson] 语义去重，重复概念不会变两份；
 * - **操作 UI 省了**：Agent 里调用 Skill / 自然语言触发这套工具即可，不再需要用户点面板。
 *
 * 状态只是**本地工作文件**（`<库根>/.react_extract/<哈希>.json`），不等于知识库：
 * 只有最后 `extract.apply` 提案经用户确认后才调内核落盘（与其它写操作同一条门）。
 */
@Serializable
data class ReactPlanStep(
    val title: String,
    val done: Boolean = false,
    val note: String = "",
)

@Serializable
data class ExtractReactSession(
    val material: String = "",
    /** 原文指纹：材料改过就作废旧会话（与断点同一条纪律，防串内容） */
    val srcHash: String = "",
    val totalChars: Int = 0,
    /** 计划：模型自己拆的语义步骤（不是固定字数段） */
    val plan: List<ReactPlanStep> = emptyList(),
    /** 已经**提交过**（stage 成功）的原文游标：0..totalChars。续读从这里开始 */
    val cursor: Int = 0,
    /** 已提交的节点 / 边（JSON 对象原文，按语义去重） */
    val nodes: List<String> = emptyList(),
    val edges: List<String> = emptyList(),
    /** 中间过程记录：读了哪段、提了什么、agent 的备注 */
    val log: List<String> = emptyList(),
    /** active（还在读/提） / ready（原文读完，可提交落盘） / applied（已落盘） */
    val status: String = "active",
    /** 落盘后的结果摘要（applied 时有值） */
    val result: String = "",
    val updatedAt: Long = 0,
) {
    val nodeCount: Int get() = nodes.size
    val edgeCount: Int get() = edges.size
    val isEmpty: Boolean get() = nodes.isEmpty() && edges.isEmpty()
    /** 还要不要继续读原文（已 applied 当然不用） */
    val needsReading: Boolean get() = status != "applied" && cursor < totalChars
}

object ExtractReactStore {
    private const val DIR = ".react_extract"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun dir(root: File): File = File(root, DIR)

    fun file(root: File, material: String): File = File(dir(root), keyOf(material) + ".json")

    fun keyOf(material: String): String {
        val md = MessageDigest.getInstance("SHA-1")
        return md.digest(material.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    fun load(root: File, material: String): ExtractReactSession? = runCatching {
        val f = file(root, material)
        if (!f.isFile) return null
        json.decodeFromString<ExtractReactSession>(f.readText())
    }.getOrNull()

    fun save(root: File, session: ExtractReactSession) {
        runCatching {
            val d = dir(root)
            d.mkdirs()
            val f = file(root, session.material)
            val body = json.encodeToString(session.copy(updatedAt = System.currentTimeMillis()))
            val tmp = File(d, f.name + ".tmp")
            tmp.writeText(body)
            if (tmp.renameTo(f)) return@runCatching
            runCatching { f.writeText(body) }
            tmp.delete()
        }
    }
}

object ExtractReact {

    private const val DEFAULT_READ = 4_000
    private const val MIN_READ = 300
    private const val MAX_READ = 12_000

    data class Ctx(val root: File)

    private fun rawDir(root: File): File = File(root, "raw")
    private fun outDir(root: File): File = File(root, "out")
    private fun nodesDir(root: File): File = File(root, "nodes")

    /** 材料名只能是 `raw/` 下的文件名，挡住路径穿越。 */
    private fun safeName(name: String): Boolean =
        name.isNotBlank() && name != "." && name != ".." &&
            !name.contains('/') && !name.contains('\\') && !name.contains('\u0000')

    private fun srcFile(root: File, material: String): File? {
        if (!safeName(material)) return null
        val f = File(rawDir(root), material)
        return f.takeIf { it.isFile }
    }

    private fun srcHash(text: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    /**
     * 读会话；材料变了 → 旧会话作废（从头开始，不混入改版前的内容）。
     * 没有会话时建一份空的并落盘（先有状态，才谈得上续跑）。
     */
    private fun sessionFor(root: File, material: String, text: String): ExtractReactSession {
        val hash = srcHash(text)
        val old = ExtractReactStore.load(root, material)
        if (old != null && old.srcHash == hash) return old
        val fresh = ExtractReactSession(
            material = material,
            srcHash = hash,
            totalChars = text.length,
            updatedAt = System.currentTimeMillis(),
        )
        ExtractReactStore.save(root, fresh)
        return fresh
    }

    fun list(root: File): String {
        val mats = CoreOps.materialList(rawDir(root), outDir(root))
        if (mats.isEmpty()) {
            val raw = rawDir(root)
            if (!raw.isDirectory) return "这个库还没有 raw/ 原文目录：先在「知识库」页导入材料。"
            return "raw/ 里还没有材料（没有可提取的原文）。"
        }
        return buildString {
            append("材料（共 ").append(mats.size).append(" 篇）：\n")
            for (m in mats.take(80)) {
                append("- ").append(m.name)
                append(" · ").append(m.bytes).append(" 字节 · ")
                append(if (m.extracted) "已提取" else "未提取")
                val s = ExtractReactStore.load(root, m.name)
                if (s != null) {
                    append(" · ReAct: ").append(s.status)
                    append(" 游标 ").append(s.cursor).append("/").append(s.totalChars)
                    append("，暂存 ").append(s.nodeCount).append(" 节点 / ").append(s.edgeCount).append(" 边")
                }
                append('\n')
            }
            if (mats.size > 80) append("…还有 ${mats.size - 80} 篇未列出\n")
            append("\n提取一篇：extract.read(material=…, from=0) 读原文 → extract.stage(...) 暂存 → 读完 extract.apply(material=…) 提交。")
        }.trimEnd()
    }

    fun status(root: File, material: String): String {
        val src = srcFile(root, material)
            ?: return "raw/ 里没有材料「$material」。先 extract.list() 看现有材料名（逐字复制）。"
        val text = runCatching { src.readText() }.getOrNull()
            ?: return "读不出原文「$material」（编码或权限问题）。"
        val s = sessionFor(root, material, text)
        return buildString {
            append("《").append(s.material).append("》 ReAct 会话\n")
            append("- 原文 ").append(s.totalChars).append(" 字，游标 ").append(s.cursor)
            append("（").append(if (s.cursor >= s.totalChars) "原文已读完" else "还有 ${s.totalChars - s.cursor} 字没读").append("）\n")
            append("- 暂存 ").append(s.nodeCount).append(" 节点 / ").append(s.edgeCount).append(" 边 · 状态 ").append(s.status).append('\n')
            if (s.result.isNotBlank()) append("- 已落盘：").append(s.result).append('\n')
            if (s.plan.isNotEmpty()) {
                append("计划：\n")
                s.plan.forEachIndexed { i, st ->
                    append("  ").append(i + 1).append(". [").append(if (st.done) "x" else " ").append("] ")
                    append(st.title)
                    if (st.note.isNotBlank()) append(" · ").append(st.note)
                    append('\n')
                }
            }
            if (s.log.isNotEmpty()) {
                append("最近步骤：\n")
                s.log.takeLast(8).forEach { append("  · ").append(it).append('\n') }
            }
            append(
                if (s.nodeCount > 0 && s.status != "applied" && s.cursor >= s.totalChars) {
                    "下一步：extract.apply(material=\"${s.material}\") 提交落盘。"
                } else if (s.status == "applied") {
                    "这篇已经落盘；重提请先 extract.reset(material=\"${s.material}\")。"
                } else {
                    "下一步：extract.read(material=\"${s.material}\", from=${s.cursor}) 接着读。"
                },
            )
        }.trimEnd()
    }

    fun reset(root: File, material: String): String {
        val f = ExtractReactStore.file(root, material)
        runCatching { f.delete() }
        return "已清掉《$material》的 ReAct 会话（原文与知识库不动）。"
    }

    fun plan(root: File, material: String, stepsRaw: String): String {
        val src = srcFile(root, material)
            ?: return "raw/ 里没有材料「$material」。先 extract.list() 看现有材料名。"
        val text = runCatching { src.readText() }.getOrNull()
            ?: return "读不出原文「$material」。"
        val s0 = sessionFor(root, material, text)
        val steps = stepsRaw.replace("\r", "").split('\n')
            .map { it.trim().trimStart('-', '*', '·').trim() }
            .filter { it.isNotEmpty() }
        if (steps.isEmpty()) return "steps 为空：一行写一个从材料结构拆出来的步骤（如「1. 概念与边界」）。"
        val oldByTitle = s0.plan.associateBy { it.title }
        val s = s0.copy(
            plan = steps.map { item ->
                val title = item.removePrefix("${s0.plan.size + 1}.").trim().ifEmpty { item }
                oldByTitle[title] ?: ReactPlanStep(title = title)
            },
            log = s0.log + "规划 ${steps.size} 步：${steps.joinToString(" / ") { it.take(24) }}",
        )
        ExtractReactStore.save(root, s)
        return buildString {
            append("已把这 ${steps.size} 步计划写进本机会话文件（断点续传也带着它）：\n")
            s.plan.forEachIndexed { i, st -> append("${i + 1}. ").append(st.title).append('\n') }
            append("现在从 extract.read(material=\"$material\", from=${s.cursor}, limit=$DEFAULT_READ) 开始读。")
        }.trimEnd()
    }

    fun read(root: File, material: String, from: Int?, limit: Int?): String {
        val src = srcFile(root, material)
            ?: return "raw/ 里没有材料「$material」。先 extract.list() 看现有材料名。"
        val text = runCatching { src.readText() }.getOrNull()
            ?: return "读不出原文「$material」。"
        if (text.isBlank()) return "《$material》是空材料，没有可提取内容。"
        val s = sessionFor(root, material, text)
        val lim = (limit ?: DEFAULT_READ).coerceIn(MIN_READ, MAX_READ)
        val start = (from ?: s.cursor).coerceIn(0, text.length)
        if (start >= text.length) {
            return buildString {
                append("原文已经读到头了（游标 ${s.cursor}/${text.length}，暂存 ${s.nodeCount} 节点 / ${s.edgeCount} 边）。")
                if (s.nodeCount > 0) append("下一步：extract.apply(material=\"$material\") 提交落盘。")
                else append("还没暂存任何节点：检查是不是漏了 extract.stage。")
            }
        }
        val end = (start + lim).coerceAtMost(text.length)
        val slice = text.substring(start, end)
        return buildString {
            append("《").append(material).append("》原文 ").append(text.length).append(" 字。")
            append("本次读 ").append(start).append("–").append(end).append("（剩 ").append(text.length - end).append(" 字）。")
            if (s.nodeCount > 0) {
                append("已暂存 ").append(s.nodeCount).append(" 节点 / ").append(s.edgeCount)
                    .append(" 边（去重名单：").append(PartialJson.titlesOf(s.nodes).take(60).joinToString("、")).append("）。")
            }
            append("\n<原文 从 $start 到 $end>\n").append(slice).append("\n</原文>\n")
            append("下一步：读完后调 extract.stage(material=\"$material\", result={\"nodes\":[…],\"edges\":[…]}, readTo=$end, note=\"这一片提了什么\") 把这一片落进会话状态；")
            append(if (end >= text.length) "原文已到头 → extract.apply 提交。" else "再从 from=$end 接着读。")
        }
    }

    fun stage(root: File, material: String, result: String, readTo: Int?, note: String? = null): String {
        val src = srcFile(root, material)
            ?: return "raw/ 里没有材料「$material」。先 extract.list() 看现有材料名。"
        val text = runCatching { src.readText() }.getOrNull()
            ?: return "读不出原文「$material」。"
        val s = sessionFor(root, material, text)
        if (result.isBlank()) {
            return "result 为空：把这一片提成的 JSON 放进 result（{\"nodes\":[…],\"edges\":[…]}）。"
        }
        val got = PartialJson.salvage(result)
        if (got.isEmpty) {
            return "这次 result 里没捞出完整节点/边（需要 JSON：{\"nodes\":[{title,statements:[…]}],\"edges\":[…]}" +
                "）；请重发这一片的提取结果，格式照内核提取同一套。"
        }
        val newNodes = PartialJson.dedupeNodes(s.nodes + got.nodes.map { normalizeStaged(it) })
        val newEdges = PartialJson.dedupeEdges(s.edges + got.edges.map { normalizeStagedEdge(it) })
        val addedN = newNodes.size - s.nodes.size
        val addedE = newEdges.size - s.edges.size
        val cursor = (readTo ?: s.cursor).coerceIn(0, text.length).let { maxOf(it, s.cursor) }
        val done = cursor >= text.length
        val s2 = s.copy(
            nodes = newNodes,
            edges = newEdges,
            cursor = cursor,
            status = if (done) "ready" else "active",
            log = s.log + buildString {
                append("暂存 +").append(addedN).append(" 节点 +").append(addedE).append(" 边")
                append("，累计 ").append(newNodes.size).append(" 节点 / ").append(newEdges.size).append(" 边")
                append("，游标 ").append(cursor).append("/").append(text.length)
                if (!note.isNullOrBlank()) append(" · ").append(note.trim().take(80))
            },
        )
        ExtractReactStore.save(root, s2)
        return buildString {
            append("已暂存：新增 ").append(addedN).append(" 节点 / ").append(addedE).append(" 边；")
            append("累计 ").append(newNodes.size).append(" 节点 / ").append(newEdges.size).append(" 边；")
            append("游标 ").append(cursor).append("/").append(text.length).append("。")
            append(
                if (done) "原文已读完 → 下一步 extract.apply(material=\"$material\") 提交落盘。"
                else "下一步从 from=$cursor 读下一片。",
            )
        }
    }

    /** 提交提案前给确认卡看的摘要。 */
    /**
     * S255 真机（2026-12-16）：模型按 Skill 里的简短 schema 写 `statements: ["句子", …]`
     * （字符串数组），而内核 `parse_extraction` 要 `statements: [{"content": …}]`（对象数组）。
     * 原样落盘时内核把每条陈述都判「缺 content，跳过」→ 0 节点、边全悬空——整篇白提。
     * 暂存前统一归一成内核格式：字符串陈述 → {kind: ai_written, content: 句子}；
     * 对象陈述把 text/statement 补成 content；没有合法 file+quote 的引文丢掉。
     */
    private val stagedJson = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun textOf(el: kotlinx.serialization.json.JsonElement?): String? =
        el?.let { e -> runCatching { if (e is JsonPrimitive) e.content else null }.getOrNull() }
            ?.trim()?.takeIf { it.isNotEmpty() }

    internal fun normalizeStaged(raw: String): String {
        val o = runCatching { stagedJson.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return raw
        val title = textOf(o["title"]) ?: return raw
        val rawStmts = (o["statements"] ?: o["content"])?.let { e ->
            when (e) {
                is JsonArray -> e.toList()
                is JsonPrimitive -> listOf(e)
                else -> null
            }
        }.orEmpty()
        val stmts = buildJsonArray {
            for (el in rawStmts) {
                when (el) {
                    is JsonPrimitive -> textOf(el)?.let { s ->
                        add(buildJsonObject {
                            put("kind", JsonPrimitive("ai_written"))
                            put("content", JsonPrimitive(s))
                        })
                    }
                    is JsonObject -> {
                        val content = textOf(el["content"]) ?: textOf(el["text"]) ?: textOf(el["statement"])
                        if (content == null) continue
                        val kind = textOf(el["kind"])?.takeIf { it == "ai_written" || it == "ai_inferred" } ?: "ai_written"
                        val cites = buildJsonArray {
                            (el["citations"] as? JsonArray)?.forEach { c ->
                                if (c is JsonObject) {
                                    val file = textOf(c["file"]) ?: return@forEach
                                    val quote = textOf(c["quote"]) ?: return@forEach
                                    add(buildJsonObject {
                                        put("file", JsonPrimitive(file))
                                        put("quote", JsonPrimitive(quote))
                                        val line = textOf(c["line"])?.toLongOrNull() ?: 0L
                                        put("line", JsonPrimitive(line))
                                    })
                                }
                            }
                        }
                        add(buildJsonObject {
                            put("kind", JsonPrimitive(kind))
                            put("content", JsonPrimitive(content))
                            textOf(el["question"])?.let { put("question", JsonPrimitive(it)) }
                            if (cites.isNotEmpty()) put("citations", cites)
                        })
                    }
                    else -> {}
                }
            }
        }
        if (stmts.isEmpty()) return raw
        return buildJsonObject {
            put("title", JsonPrimitive(title))
            put("statements", stmts)
        }.toString()
    }

    private val EDGE_TYPES = listOf("Base", "Child", "Use", "Mention", "Contradicts")

    /** 边同样归一：source/target/relation 别名补成 from/to/type，类型大小写对齐内核枚举。 */
    internal fun normalizeStagedEdge(raw: String): String {
        val o = runCatching { stagedJson.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return raw
        val from = textOf(o["from"]) ?: textOf(o["source"]) ?: return raw
        val to = textOf(o["to"]) ?: textOf(o["target"]) ?: return raw
        val t0 = textOf(o["type"]) ?: textOf(o["relation"]) ?: textOf(o["kind"]) ?: return raw
        val type = EDGE_TYPES.firstOrNull { it.equals(t0, ignoreCase = true) } ?: t0
        return buildJsonObject {
            put("from", JsonPrimitive(from))
            put("to", JsonPrimitive(to))
            put("type", JsonPrimitive(type))
            put("note", JsonPrimitive(textOf(o["note"]) ?: ""))
        }.toString()
    }

    fun pendingSummary(root: File, material: String): String {
        val s = ExtractReactStore.load(root, material)
            ?: return "还没有《$material》的 ReAct 会话"
        return "${s.nodeCount} 节点 / ${s.edgeCount} 边 · 游标 ${s.cursor}/${s.totalChars}"
    }

    /** 真正落盘（只由 AgentOps 在用户确认后调用）。 */
    fun apply(root: File, material: String): String {
        val src = srcFile(root, material)
            ?: return "raw/ 里没有材料「$material」。"
        val text = runCatching { src.readText() }.getOrNull()
            ?: return "读不出原文「$material」。"
        val s = sessionFor(root, material, text)
        if (s.status == "applied") return "《$material》已经落过盘了：${s.result}"
        if (s.isEmpty) {
            return "《$material》会话里没有暂存节点：先用 extract.read + extract.stage 提完整篇再提交。"
        }
        val content = PartialJson.assemble(s.nodes, s.edges)
        val r = CoreOps.extractApply(
            rawDir(root),
            nodesDir(root),
            outDir(root),
            material,
            content,
            "ReAct",
        ).getOrElse { e ->
            throw IllegalStateException("落盘失败：${e.message ?: e.javaClass.simpleName}")
        }
        val summary = buildString {
            append("写入 ").append(r.newNodes).append(" 个新节点（共 ").append(r.nodes)
            append("）、").append(r.statements).append(" 条陈述、").append(r.edges).append(" 条关系")
            if (r.danglingEdges.isNotEmpty()) append("；悬空边 ").append(r.danglingEdges.size).append(" 条已跳过")
            if (r.skipped.isNotEmpty()) append("；格式不对跳过 ").append(r.skipped.size).append(" 条")
            if (r.citationErrors.isNotEmpty()) append("；引文对不上 ").append(r.citationErrors.size).append(" 条")
        }
        val s2 = s.copy(
            status = "applied",
            result = summary,
            log = s.log + "提交落盘：$summary",
        )
        ExtractReactStore.save(root, s2)
        return "《$material》已落盘：$summary"
    }
}
