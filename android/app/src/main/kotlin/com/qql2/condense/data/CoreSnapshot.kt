package com.qql2.condense.data

import com.qql2.condense.core.CoreBridge
import java.io.File
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 内核快照（S12-4）：Rust 侧一次读完整库，返回一份 JSON，这里解析成 App 用的模型。
 *
 * **为什么只解析一次**：边界成本很低（1KB 才 8.8µs），贵的是把同一批文件解析两遍。
 * 所以内核直接给结构化结果，Kotlin 不再碰 md 文本。
 *
 * **这一版只做「读」且默认不启用**：`KnowledgeSnapshot` 还带着冲突副本、重复 title、
 * 原文缓存（给同步基线用）这些字段，内核快照暂时不产。在补齐之前，切换开关只用于
 * 对账（同一批文件两条路径比结果），真实路径仍走 Kotlin。
 *
 * 这是迁移的纪律：**能对比之前不切换**。否则「看起来一样」会把差异藏起来。
 */
object CoreSnapshot {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Serializable
    data class Dto(
        val nodes: List<DtoNode> = emptyList(),
        val errors: List<DtoError> = emptyList(),
        val files: List<String> = emptyList(),
        val conflicts: List<String> = emptyList(),
        val duplicates: Map<String, List<String>> = emptyMap(),
        val skippedJunk: Int = 0,
        val stats: DtoStats = DtoStats(),
    )

    @Serializable
    data class DtoStats(
        val files: Int = 0,
        val nodes: Int = 0,
        val statements: Int = 0,
        val edges: Int = 0,
        val errors: Int = 0,
        val ms: Long = 0,
    )

    @Serializable
    data class DtoError(val file: String = "", val message: String = "")

    @Serializable
    data class DtoNode(
        val title: String = "",
        val status: String = "",
        val aliases: List<String> = emptyList(),
        val srs: DtoSrs = DtoSrs(),
        /** 陈述级调度（D19）。缺了它，评过分的卡片全部从复习队列里消失，且不报错。 */
        val srsStmt: Map<String, DtoSrs> = emptyMap(),
        /** 边说明级调度（D19）。 */
        val srsEdge: Map<String, DtoSrs> = emptyMap(),
        val edges: List<DtoEdge> = emptyList(),
        val built: List<DtoBuilt> = emptyList(),
        val statements: List<DtoStatement> = emptyList(),
        val footnotes: List<DtoFootnote> = emptyList(),
    )

    @Serializable
    data class DtoSrs(
        val due: String? = null,
        val snooze: String? = null,
        val interval: Double = 0.0,
        val ease: Double = 2.5,
        val reps: Double = 0.0,
    )

    @Serializable
    data class DtoEdge(
        val type: String = "",
        val to: String = "",
        val status: String = "",
        val noteId: String = "",
        val noteText: String = "",
    )

    @Serializable
    data class DtoBuilt(
        val by: String = "",
        val model: String? = null,
        val at: String = "",
        val via: String = "",
        val src: String? = null,
        val targets: List<String> = emptyList(),
    )

    @Serializable
    data class DtoStatement(val text: String = "", val footnoteId: String = "")

    @Serializable
    data class DtoFootnote(
        val id: String = "",
        val kind: String? = null,
        val at: String? = null,
        val by: String? = null,
        val text: String = "",
        val citations: List<DtoCitation> = emptyList(),
        val history: List<DtoHistory> = emptyList(),
    )

    @Serializable
    data class DtoCitation(val file: String = "", val line: Int = 0, val quote: String = "")

    @Serializable
    data class DtoHistory(
        val kind: String = "",
        val at: String = "",
        val content: String = "",
        val citation: DtoCitation? = null,
        val depth: Int = 0,
    )

    data class Result(
        val nodes: List<CondenseNode>,
        val errors: List<LoadError>,
        /** 参与解析的文件名（与 Kotlin 路径的 `files` 对齐）。 */
        val files: List<String>,
        /** 同步冲突副本的文件名，已排序。 */
        val conflicts: List<String>,
        /** title → 文件名列表（重复 title），正常为空。 */
        val duplicates: Map<String, List<String>>,
        val skippedJunk: Int,
        val stats: DtoStats,
        /** 端到端耗时（含 JNI 拷贝与 JSON 解析），对账时和 Kotlin 路径比的是这个。 */
        val totalMs: Long,
    )

    /** 拉一次整库快照。内核没加载 / 目录不存在时返回 null（调用方决定回退到 Kotlin 路径）。 */
    fun load(dir: File): Result? {
        if (CoreBridge.loadError != null) return null
        val t0 = System.currentTimeMillis()
        val raw = CoreBridge.snapshot(dir.absolutePath) ?: return null
        if (raw.startsWith("ERR:")) return null
        val dto = runCatching { json.decodeFromString<Dto>(raw) }.getOrNull() ?: return null
        val ms = System.currentTimeMillis() - t0
        return Result(
            nodes = dto.nodes.map { toNode(it) },
            errors = dto.errors.map { LoadError(it.file, it.message) },
            files = dto.files,
            conflicts = dto.conflicts,
            duplicates = dto.duplicates,
            skippedJunk = dto.skippedJunk,
            stats = dto.stats,
            totalMs = ms,
        )
    }

    /** DtoNode → 领域模型。冲突合并也用它，**节点读法只有一份**。 */
    internal fun toNode(d: DtoNode): CondenseNode = CondenseNode(
        title = d.title,
        status = NodeStatus.parse(d.status),
        aliases = d.aliases,
        srs = Srs(
            due = d.srs.due,
            snooze = d.srs.snooze,
            interval = d.srs.interval,
            ease = d.srs.ease,
            reps = d.srs.reps,
        ),
        srsStmt = d.srsStmt.mapValues { (_, v) ->
            Srs(due = v.due, snooze = v.snooze, interval = v.interval, ease = v.ease, reps = v.reps)
        },
        srsEdge = d.srsEdge.mapValues { (_, v) ->
            Srs(due = v.due, snooze = v.snooze, interval = v.interval, ease = v.ease, reps = v.reps)
        },
        edges = d.edges.map { Edge(it.type, it.to, it.status, it.noteId, it.noteText) },
        built = d.built.map { BuiltEntry(it.by, it.model, it.at, it.via, it.src, it.targets) },
        statements = d.statements.map { Statement(it.text, it.footnoteId) },
        footnotes = d.footnotes.map { f ->
            Footnote(
                id = f.id,
                kind = f.kind?.let { SourceKind.parse(it) },
                at = f.at,
                by = f.by,
                text = f.text,
                citations = f.citations.map { Citation(it.file, it.line, it.quote) },
                history = f.history.map { h ->
                    HistoryEntry(
                        kind = SourceKind.parse(h.kind) ?: SourceKind.AI_WRITTEN,
                        at = h.at,
                        content = h.content,
                        citation = h.citation?.let { Citation(it.file, it.line, it.quote) },
                        depth = h.depth,
                    )
                },
            )
        },
    )
}
