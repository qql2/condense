package com.qql2.condense.data

import android.content.Context
import com.qql2.condense.core.CoreBridge
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 写操作的门面（S12-5）：按引擎开关决定走内核还是走 Kotlin。
 *
 * **为什么要有这一层而不是到处 if**：迁移期两条路径并存，判断只能有**一个**入口。
 * 散在 UI 里的 if 会在半年后变成「有的操作走内核、有的走 Kotlin，没人说得清」——
 * 那比双份实现更难查。这里集中一处，删起来也只删一个文件。
 *
 * 现在的边界：只有「认可」走内核（第一个验通的写操作）。其余 op 仍走 Kotlin，
 * 每个都要先有对账才放开——写是改用户数据的路径，比读危险一个量级。
 */
object CoreOps {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Serializable
    private data class ApproveReply(val ok: Boolean = false, val kind: String = "", val edges: Int = 0)

    @Serializable
    private data class ReplaceReply(val ok: Boolean = false, val kind: String = "", val oldKind: String? = null)

    @Serializable
    private data class ReviewReply(
        val ok: Boolean = false,
        val kind: String = "",
        val due: String? = null,
        val interval: Double = 0.0,
        val ease: Double = 2.5,
        val reps: Double = 0.0,
        val status: String = "",
    )

    /* ────────────────── 原材料（S12-6）：清单 / 收一篇 / 归档 ────────────────── */

    /** 一篇材料。`extracted` 由内核按**提取缓存**判定，不由前端另立标记。 */
    data class Material(val name: String, val bytes: Long, val extracted: Boolean)

    @Serializable
    private data class MaterialDto(val name: String = "", val bytes: Long = 0, val extracted: Boolean = false)

    @Serializable
    private data class MaterialsReply(val materials: List<MaterialDto> = emptyList())

    fun materialList(rawDir: File, outDir: File): List<Material> {
        CoreBridge.loadError?.let { return emptyList() }
        val raw = CoreBridge.op(
            rawDir.absolutePath, "material_list",
            "{\"outDir\":\"${esc(outDir.absolutePath)}\"}",
        ) ?: return emptyList()
        if (raw.startsWith("ERR:")) return emptyList()
        return runCatching { json.decodeFromString<MaterialsReply>(raw).materials }
            .getOrDefault(emptyList())
            .map { Material(it.name, it.bytes, it.extracted) }
    }

    /** 收一篇。返回落盘用的文件名，失败抛异常（同名、超限、非 .md/.txt）。 */
    fun materialPut(rawDir: File, name: String, text: String): String {
        CoreBridge.loadError?.let { throw IllegalStateException("内核未加载：$it") }
        val raw = CoreBridge.op(
            rawDir.absolutePath, "material_put",
            "{\"name\":\"${esc(name)}\",\"text\":\"${esc(text)}\"}",
        ) ?: throw IllegalStateException("内核没回应（收材料）")
        if (raw.startsWith("ERR:")) throw IllegalStateException(raw.removePrefix("ERR:"))
        return name
    }

    fun materialArchive(rawDir: File, name: String) {
        CoreBridge.loadError?.let { throw IllegalStateException("内核未加载：$it") }
        val raw = CoreBridge.op(
            rawDir.absolutePath, "material_archive", "{\"name\":\"${esc(name)}\"}",
        ) ?: throw IllegalStateException("内核没回应（归档材料）")
        if (raw.startsWith("ERR:")) throw IllegalStateException(raw.removePrefix("ERR:"))
    }

    /* ────────────────── 冲突合并（S12-6）：算法在内核，类型在前端 ────────────────── */

    @Serializable
    private data class ConflictItem(
        val id: String = "",
        val field: String = "",
        val kind: String = "scalar",
        val key: String? = null,
        val base: String? = null,
        val mine: String? = null,
        val theirs: String? = null,
    )

    @Serializable
    private data class ConflictDto(
        val conflictName: String = "",
        val nodeName: String = "",
        val title: String = "",
        val hasBase: Boolean = false,
        val mineMissing: Boolean = false,
        val mine: CoreSnapshot.DtoNode = CoreSnapshot.DtoNode(),
        val theirs: CoreSnapshot.DtoNode = CoreSnapshot.DtoNode(),
        val base: CoreSnapshot.DtoNode = CoreSnapshot.DtoNode(),
        val merged: CoreSnapshot.DtoNode = CoreSnapshot.DtoNode(),
        val conflicts: List<ConflictItem> = emptyList(),
        val notes: List<String> = emptyList(),
    )

    @Serializable
    private data class NamesReply(val names: List<String> = emptyList())

    @Serializable
    private data class ConflictApplyReply(
        val ok: Boolean = false,
        val nodeName: String = "",
        val conflicts: Int = 0,
        val archived: String? = null,
        val remaining: Int = 0,
        val written: CoreSnapshot.DtoNode? = null,
    )

    @Serializable
    private data class MapReply(val map: Map<String, String> = emptyMap())

    /** 冲突副本 → 主文件名。规则只有内核的 `base_name_of` 一份。 */
    fun conflictMap(dir: File): Map<String, String> {
        CoreBridge.loadError?.let { return emptyMap() }
        val raw = CoreBridge.op(dir.absolutePath, "conflict_map", "{}") ?: return emptyMap()
        if (raw.startsWith("ERR:")) return emptyMap()
        return runCatching { json.decodeFromString<MapReply>(raw).map }.getOrDefault(emptyMap())
    }

    fun conflictList(dir: File): List<String> {
        CoreBridge.loadError?.let { return emptyList() }
        val raw = CoreBridge.op(dir.absolutePath, "conflict_list", "{}") ?: return emptyList()
        if (raw.startsWith("ERR:")) return emptyList()
        return runCatching { json.decodeFromString<NamesReply>(raw).names }.getOrDefault(emptyList())
    }

    /**
     * 分析一个冲突副本。失败直接抛——冲突处理是**不能猜**的路径：
     * 分析不出来就说清楚，绝不能给界面一个「看起来没有冲突」的空结果，
     * 那会让人一键合掉两份内容的差异。
     */
    fun conflictAnalyze(dir: File, baseDir: File, conflictName: String): ConflictResolver.Pending {
        CoreBridge.loadError?.let { throw IllegalStateException("内核未加载：$it") }
        val args = "{\"baseDir\":\"${esc(baseDir.absolutePath)}\",\"name\":\"${esc(conflictName)}\"}"
        val raw = CoreBridge.op(dir.absolutePath, "conflict_analyze", args)
            ?: throw IllegalStateException("内核没回应（分析冲突）")
        if (raw.startsWith("ERR:")) throw IllegalStateException(raw.removePrefix("ERR:"))
        val d = runCatching { json.decodeFromString<ConflictDto>(raw) }.getOrElse {
            throw IllegalStateException("冲突分析返回不是合法 JSON")
        }
        val conflicts = d.conflicts.map { c ->
            if (c.kind == "scalar") {
                MergeConflict.Scalar(c.field, c.base.orEmpty(), c.mine.orEmpty(), c.theirs.orEmpty())
            } else {
                MergeConflict.Item(c.field, c.key.orEmpty(), c.mine, c.theirs)
            }
        }
        return ConflictResolver.Pending(
            conflictName = d.conflictName,
            nodeName = d.nodeName,
            title = d.title,
            hasBase = d.hasBase,
            mineMissing = d.mineMissing,
            mine = CoreSnapshot.toNode(d.mine),
            theirs = CoreSnapshot.toNode(d.theirs),
            base = CoreSnapshot.toNode(d.base),
            merge = MergeResult(
                merged = CoreSnapshot.toNode(d.merged),
                conflicts = conflicts,
                notes = d.notes,
            ),
        )
    }

    fun conflictApply(
        dir: File,
        baseDir: File,
        backupDir: File,
        conflictName: String,
        decisions: Map<String, Boolean>,
    ): ConflictResolver.Outcome {
        CoreBridge.loadError?.let { throw IllegalStateException("内核未加载：$it") }
        val d = buildString {
            append('{')
            decisions.entries.forEachIndexed { i, e ->
                if (i > 0) append(',')
                append('"').append(esc(e.key)).append("\":").append(e.value)
            }
            append('}')
        }
        val args = "{\"baseDir\":\"${esc(baseDir.absolutePath)}\"," +
            "\"backupDir\":\"${esc(backupDir.absolutePath)}\"," +
            "\"name\":\"${esc(conflictName)}\",\"decisions\":$d}"
        val raw = CoreBridge.op(dir.absolutePath, "conflict_apply", args)
            ?: throw IllegalStateException("内核没回应（合并冲突）")
        if (raw.startsWith("ERR:")) throw IllegalStateException(raw.removePrefix("ERR:"))
        val r = runCatching { json.decodeFromString<ConflictApplyReply>(raw) }.getOrElse {
            throw IllegalStateException("合并返回不是合法 JSON")
        }
        if (!r.ok) throw IllegalStateException("合并失败")
        val written = r.written ?: throw IllegalStateException("合并成功但没回传节点")
        return ConflictResolver.Outcome(
            nodeName = r.nodeName,
            written = CoreSnapshot.toNode(written),
            archived = r.archived,
            remaining = r.remaining,
        )
    }

    /* ────────────────── 提取（S12-6）：提示词与落盘都在内核 ────────────────── */

    /**
     * 一次提取的提示词。手机**自己发 HTTP**（ChatApi 有代理/证书/用户自填端点），
     * 但 prompt 由内核拼——两处拼 prompt 就是两套粒度判据。
     */
    data class ExtractPrompt(val system: String, val user: String, val knownDropped: Int)

    /** 一篇提取落盘后的统计。 */
    data class ExtractResult(
        val nodes: Int,
        val newNodes: Int,
        val statements: Int,
        val inferred: Int,
        val citationErrors: List<String>,
    ) {
        val mergedNodes: Int get() = (nodes - newNodes).coerceAtLeast(0)
    }

    @Serializable
    private data class PromptReply(
        val system: String = "",
        val user: String = "",
        val knownDropped: Int = 0,
    )

    @Serializable
    private data class ApplyReply(
        val ok: Boolean = false,
        val nodes: Int = 0,
        val newNodes: Int = 0,
        val statements: Int = 0,
        val inferred: Int = 0,
        val citationErrors: List<String> = emptyList(),
    )

    /**
     * 提取没有 Kotlin 回落：那份实现已经删掉了（留着就是双份内核）。
     * 内核加载失败时返回错误文字，让界面说清楚「为什么提取不可用」。
     */
    fun extractPrompt(rawDir: File, nodesDir: File, name: String): Result<ExtractPrompt> {
        CoreBridge.loadError?.let { return Result.failure(IllegalStateException("内核未加载：$it")) }
        val raw = CoreBridge.extractPrompt(rawDir.absolutePath, nodesDir.absolutePath, name)
            ?: return Result.failure(IllegalStateException("内核没回应（提取提示词）"))
        if (raw.startsWith("ERR:")) return Result.failure(IllegalStateException(raw.removePrefix("ERR:")))
        val r = runCatching { json.decodeFromString<PromptReply>(raw) }.getOrElse {
            return Result.failure(IllegalStateException("提示词返回不是合法 JSON"))
        }
        return Result.success(ExtractPrompt(r.system, r.user, r.knownDropped))
    }

    fun extractApply(
        rawDir: File,
        nodesDir: File,
        outDir: File,
        name: String,
        content: String,
        model: String,
    ): Result<ExtractResult> {
        CoreBridge.loadError?.let { return Result.failure(IllegalStateException("内核未加载：$it")) }
        val raw = CoreBridge.extractApply(
            rawDir.absolutePath, nodesDir.absolutePath, outDir.absolutePath, name, content, model,
        )
            ?: return Result.failure(IllegalStateException("内核没回应（提取落盘）"))
        if (raw.startsWith("ERR:")) return Result.failure(IllegalStateException(raw.removePrefix("ERR:")))
        val r = runCatching { json.decodeFromString<ApplyReply>(raw) }.getOrElse {
            return Result.failure(IllegalStateException("落盘统计不是合法 JSON"))
        }
        if (!r.ok) return Result.failure(IllegalStateException("落盘失败"))
        return Result.success(
            ExtractResult(r.nodes, r.newNodes, r.statements, r.inferred, r.citationErrors),
        )
    }

    /** 通用写调用：引擎是 rust 才走内核，失败返回 null 让调用方回落。 */
    private fun run(ctx: Context, dir: File, op: String, argsJson: String): String? {
        if (!usable(ctx)) return null
        val raw = CoreBridge.op(dir.absolutePath, op, argsJson) ?: return null
        if (raw.startsWith("ERR:")) return null
        return raw
    }

    private fun esc(s: String): String =
        buildString {
            s.forEach {
                when (it) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> append(it)
                }
            }
        }

    /**
     * 替换一条陈述。内核的失败一律回落 Kotlin——**回落不能半途**：
     * 只要内核可能写了一半，就不该再让 Kotlin 写第二遍。这里靠「内核返回 ok 才算成功」保证：
     * 内核报错时文件未被修改（writeback 是「读-改-写」，出错在写之前）。
     */
    fun replace(ctx: Context, dir: File, title: String, footnoteId: String, text: String): ReplaceOutcome {
        val args = "{\"title\":\"${esc(title)}\",\"noteId\":\"${esc(footnoteId)}\",\"text\":\"${esc(text)}\"}"
        val raw = run(ctx, dir, "replace", args)
        if (raw != null) {
            val r = runCatching { json.decodeFromString<ReplaceReply>(raw) }.getOrNull()
            if (r != null && r.ok) {
                return if (r.kind == "already_yours") {
                    ReplaceOutcome.AlreadyYours
                } else {
                    // 内核只回 kind；旧版本来源由快照重读补（UI 提示「旧版进了历史」不依赖它）
                    ReplaceOutcome.Replaced(SourceKind.AI_WRITTEN)
                }
            }
        }
        return NodeWrite.replace(dir, title, footnoteId, text)
    }

    @Serializable
    private data class RenameReply(val ok: Boolean = false, val edgesUpdated: Int = 0)

    @Serializable
    private data class EdgeReply(val ok: Boolean = false, val kind: String = "", val noteId: String = "")

    @Serializable
    private data class SnoozeReply(val ok: Boolean = false, val until: String = "")

    /** 改名：会动很多文件，是写操作里最危险的一个。内核失败回落 Kotlin。 */
    fun rename(ctx: Context, dir: File, old: String, newName: String): RenameOutcome {
        val raw = run(ctx, dir, "rename", "{\"title\":\"${esc(old)}\",\"newTitle\":\"${esc(newName)}\"}")
        if (raw != null) {
            val r = runCatching { json.decodeFromString<RenameReply>(raw) }.getOrNull()
            if (r != null && r.ok) return RenameOutcome(r.edgesUpdated, emptyList())
        }
        return NodeWrite.rename(dir, old, newName)
    }

    fun addEdge(ctx: Context, dir: File, from: String, to: String, type: String, note: String): EdgeOutcome {
        val args = "{\"title\":\"${esc(from)}\",\"to\":\"${esc(to)}\"," +
            "\"type\":\"$type\",\"note\":\"${esc(note)}\"}"
        val raw = run(ctx, dir, "edge_add", args)
        if (raw != null) {
            val r = runCatching { json.decodeFromString<EdgeReply>(raw) }.getOrNull()
            if (r != null && r.ok) return EdgeOutcome.Added(r.noteId)
        }
        return NodeWrite.addEdge(dir, from, to, type, note)
    }

    fun removeEdge(ctx: Context, dir: File, from: String, noteId: String): EdgeOutcome {
        val raw = run(ctx, dir, "edge_remove", "{\"title\":\"${esc(from)}\",\"noteId\":\"${esc(noteId)}\"}")
        if (raw != null) {
            val r = runCatching { json.decodeFromString<EdgeReply>(raw) }.getOrNull()
            if (r != null && r.ok) return EdgeOutcome.Removed
        }
        return NodeWrite.removeEdge(dir, from, noteId)
    }

    fun editEdge(
        ctx: Context,
        dir: File,
        from: String,
        noteId: String,
        type: String?,
        note: String?,
    ): EdgeOutcome {
        val t = if (type == null) "" else ",\"type\":\"$type\""
        val n = if (note == null) "" else ",\"note\":\"${esc(note)}\""
        val args = "{\"title\":\"${esc(from)}\",\"noteId\":\"${esc(noteId)}\"$t$n}"
        val raw = run(ctx, dir, "edge_edit", args)
        if (raw != null) {
            val r = runCatching { json.decodeFromString<EdgeReply>(raw) }.getOrNull()
            if (r != null && r.ok) return EdgeOutcome.Edited
        }
        return NodeWrite.editEdge(dir, from, noteId, type, note)
    }

    /** 埋卡：返回「到什么时候」。内核失败回落 Kotlin。 */
    fun snooze(ctx: Context, dir: File, title: String, item: ReviewItem): String {
        val raw = run(ctx, dir, "snooze", "{\"title\":\"${esc(title)}\"}")
        if (raw != null) {
            val r = runCatching { json.decodeFromString<SnoozeReply>(raw) }.getOrNull()
            if (r != null && r.ok) return r.until
        }
        return NodeWrite.snoozeItem(dir, title, item)
    }

    @Serializable
    private data class ImportReply(val ok: Boolean = false, val kind: String = "", val title: String = "")

    /** 校验并落盘一份导入的节点。返回 (title, 错误)。内核失败回落 Kotlin 的实现由调用方决定。 */
    fun importNode(ctx: Context, dir: File, text: String): Pair<String, String?> {
        val raw = run(ctx, dir, "import_node", "{\"text\":\"${esc(text)}\"}")
        if (raw != null) {
            val r = runCatching { json.decodeFromString<ImportReply>(raw) }.getOrNull()
            if (r != null && r.ok) return r.title to null
        }
        return NodeImport.validateAndWrite(dir, text)
    }

    /** 细颗粒评分（陈述/边）。内核失败回落 Kotlin。 */
    fun reviewItem(ctx: Context, dir: File, title: String, item: ReviewItem, rating: Rating): Srs {
        val kind = if (item is ReviewItem.Edge) "edge" else "statement"
        val itemId = when (item) {
            is ReviewItem.Edge -> item.id
            is ReviewItem.Statement -> item.id
        }
        val ratingStr = rating.wire
        val args = "{\"title\":\"${esc(title)}\",\"itemId\":\"${esc(itemId)}\"," +
            "\"itemKind\":\"$kind\",\"rating\":\"$ratingStr\"}"
        val raw = run(ctx, dir, "review", args)
        if (raw != null) {
            val r = runCatching { json.decodeFromString<ReviewReply>(raw) }.getOrNull()
            if (r != null && r.ok) {
                // 内核回完整 srs（due/interval/ease/reps），不是只有 due
                return Srs(due = r.due, interval = r.interval, ease = r.ease, reps = r.reps)
            }
        }
        return NodeWrite.reviewItem(dir, title, item, rating)
    }

    /** 内核是否可用（未加载 / 引擎是 kotlin 都返回 false）。 */
    private fun usable(ctx: Context): Boolean =
        AppPrefs.coreEngine(ctx) == "rust" && CoreBridge.loadError == null

    /**
     * 认可一个节点。内核失败/未启用时自动回落到 Kotlin 实现。
     *
     * **回落不安静**：走 Kotlin 时返回值与内核一致，调用方看不出差别——
     * 这正是我们要的（同一语义），排查靠手感页那一行内核版本，不靠日志。
     */
    fun approve(ctx: Context, dir: File, title: String): ApproveOutcome {
        if (usable(ctx)) {
            val raw = CoreBridge.approve(dir.absolutePath, title)
            if (raw != null && !raw.startsWith("ERR:")) {
                val r = runCatching { json.decodeFromString<ApproveReply>(raw) }.getOrNull()
                if (r != null && r.ok) {
                    return when (r.kind) {
                        "approved" -> ApproveOutcome.Approved(r.edges)
                        "already_yours" -> ApproveOutcome.AlreadyYours
                        else -> ApproveOutcome.AlreadyFormal
                    }
                }
            }
        }
        return NodeWrite.approve(dir, title)
    }
}
