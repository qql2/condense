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

    /**
     * S129：一次写操作的**发起方**，默认「用户手动」。
     * 与内核的 `actor_scope` 对称：只在边界设置，20 多个写函数签名一概不动。
     * Agent 确认执行 AI 提案时用 [asAi] 包一层，finally 恢复，嵌套也不会串味。
     */
    private val opActor = ThreadLocal.withInitial { "user" }

    fun <T> asAi(block: () -> T): T {
        val prev = opActor.get()
        opActor.set("ai")
        return try {
            block()
        } finally {
            opActor.set(prev)
        }
    }

    /** 把 actor 塞进内核参数；只读 op 带上也无害（内核只是设个作用域）。 */
    private fun withActor(argsJson: String): String {
        val s = argsJson.trim()
        if (!s.endsWith("}")) return argsJson
        val actor = opActor.get() ?: "user"
        return if (s == "{}") "{\"actor\":\"$actor\"}"
        else s.removeSuffix("}") + ",\"actor\":\"$actor\"}"
    }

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
        val mine: CondenseNode = CondenseNode(),
        val theirs: CondenseNode = CondenseNode(),
        val base: CondenseNode = CondenseNode(),
        val merged: CondenseNode = CondenseNode(),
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
        val absorbed: List<String> = emptyList(),
        val remaining: Int = 0,
        val written: CondenseNode? = null,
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
            mine = d.mine,
            theirs = d.theirs,
            base = d.base,
            merge = MergeResult(
                merged = d.merged,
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
            written = written,
            archived = r.archived,
            remaining = r.remaining,
            absorbed = r.absorbed,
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
        /**
         * 本篇**真的挂到节点上**的边数（S51）。
         * 注意：它为 0 不等于模型没给边——还要看 [danglingEdges]。
         */
        val edges: Int = 0,
        /**
         * 被丢掉的悬空边（from 找不到节点）。
         *
         * 为什么必须传到界面：用户报「一条关系都没有」时，旧版本连「丢了几条」都不说，
         * 只能靠猜是模型没给还是匹配失败。现在把实物摊出来。
         */
        val danglingEdges: List<String> = emptyList(),
        /** 合并时去重掉的边（同一对概念的同类型边已存在）。 */
        val dupEdges: Int = 0,
        /**
         * 解析阶段被跳过的条目（S52）：模型给了，但缺字段 / 字段名不对。
         *
         * 实测：模型把边的 from/to 写成 source/target，30 条边全部在这里被跳过，
         * 用户看到「一条关系都没有」。现在必须把实物报到界面上。
         */
        val skipped: List<String> = emptyList(),
        /**
         * S165：被本节点**自己的关系说明**覆盖、因而没有入库的陈述。
         *
         * 这不是「模型白写了」：同一条信息已经在关系里，存两遍只是抬高冗余度。
         * 但必须报到界面——否则用户看到「模型明明写了两句，库里只有一句」，
         * 只会当成丢数据。
         */
        val redundant: List<RedundantStmt> = emptyList(),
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
        val edges: Int = 0,
        val dupEdges: Int = 0,
        val dangling: List<String> = emptyList(),
        val skipped: List<String> = emptyList(),
        /** S165：被本节点关系说明覆盖、没有入库的陈述（不是丢失，是不重复存）。 */
        val redundant: List<RedundantStmt> = emptyList(),
    )

    /** 一条「关系里已经说清」的陈述。 */
    @Serializable
    data class RedundantStmt(
        val node: String = "",
        val text: String = "",
        val coveredBy: String = "",
        val ratio: Double = 0.0,
    )

    /**
     * 提取没有 Kotlin 回落：那份实现已经删掉了（留着就是双份内核）。
     * 内核加载失败时返回错误文字，让界面说清楚「为什么提取不可用」。
     */
    fun extractPrompt(rawDir: File, nodesDir: File, name: String): Result<ExtractPrompt> {
        CoreBridge.loadError?.let { return Result.failure(IllegalStateException("内核未加载：$it")) }
        val raw = CoreBridge.extractPrompt(rawDir.absolutePath, nodesDir.absolutePath, name)
            ?: return Result.failure(IllegalStateException("内核没回应（提取提示词）"))
        return parsePromptReply(raw)
    }

    /**
     * 分段提示词（S192）：正文由调用方给（切出来的一段），其余与 [extractPrompt] 同源。
     *
     * [name] 只进「原材料文件：」那一行（用来告诉模型这是哪份材料的第几段），
     * 落盘仍按真材料名对账——见 [extractApply]。
     */
    fun extractPromptText(
        rawDir: File,
        nodesDir: File,
        name: String,
        text: String,
    ): Result<ExtractPrompt> {
        CoreBridge.loadError?.let { return Result.failure(IllegalStateException("内核未加载：$it")) }
        val raw = CoreBridge.extractPromptText(rawDir.absolutePath, nodesDir.absolutePath, name, text)
            ?: return Result.failure(IllegalStateException("内核没回应（分段提示词）"))
        return parsePromptReply(raw)
    }

    private fun parsePromptReply(raw: String): Result<ExtractPrompt> {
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
        /** true = 只入库、**不写缓存**（= 不把这篇标成「已提取」）。分段没跑完时用（S192）。 */
        noCache: Boolean = false,
    ): Result<ExtractResult> {
        CoreBridge.loadError?.let { return Result.failure(IllegalStateException("内核未加载：$it")) }
        val raw = CoreBridge.extractApply(
            rawDir.absolutePath, nodesDir.absolutePath,
            // 空串 = 内核那边不写缓存。**不能传 File("")**——它的 absolutePath 是当前目录，
            // 会把缓存写到一个谁都想不到的地方，材料列表里还是「未提取」。
            if (noCache) "" else outDir.absolutePath,
            name, content, model,
        )
            ?: return Result.failure(IllegalStateException("内核没回应（提取落盘）"))
        if (raw.startsWith("ERR:")) return Result.failure(IllegalStateException(raw.removePrefix("ERR:")))
        val r = runCatching { json.decodeFromString<ApplyReply>(raw) }.getOrElse {
            return Result.failure(IllegalStateException("落盘统计不是合法 JSON"))
        }
        if (!r.ok) return Result.failure(IllegalStateException("落盘失败"))
        return Result.success(
            ExtractResult(
                r.nodes, r.newNodes, r.statements, r.inferred, r.citationErrors,
                r.edges, r.dangling, r.dupEdges, r.skipped, r.redundant,
            ),
        )
    }

    /* ────────────────── 写操作：只有内核一份（S12-6 之后没有回落） ────────────────── */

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
     * 调一次内核写操作，返回原始 JSON。
     *
     * **没有回落**（S12-6）：内核不可用就是不可用，抛出去让界面说清楚。
     * 以前这里在失败时改调 Kotlin 实现，看起来更稳，实际是把「同一件事两份实现」
     * 永远留在仓库里——两份就会分叉，分叉之后没人说得清哪份算对。
     */
    private fun call(dir: File, op: String, argsJson: String, what: String): String {
        CoreBridge.loadError?.let { throw IllegalStateException("$what：内核未加载（$it）") }
        val raw = CoreBridge.op(dir.absolutePath, op, withActor(argsJson))
            ?: throw IllegalStateException("$what：内核没回应")
        if (raw.startsWith("ERR:")) {
            val msg = raw.removePrefix("ERR:")
            // 「未知 op」只有一种成因：装进来的 .so 比这版 Kotlin 旧——内核改动做在了
            // 另一条分支上、或 so 忘了重编（S71 就这样：op 在 kernel-unify，so 却从
            // android-dev 编出来，真机上点「让 AI 起草」只看到一句「未知 op」）。
            // 这跟用户填的内容无关，原样抛出去只会让人以为是自己操作错了，所以换成
            // 一句能照着做的话，并把 op 名留在括号里方便对日志。
            if (msg.startsWith("未知 op")) {
                throw IllegalStateException("$what：内核里没有「$op」（App 与内核不是同一版，重装一次；还报就是 .so 没重编）")
            }
            throw IllegalStateException("$what：$msg")
        }
        return raw
    }

    private inline fun <reified T> decode(raw: String, what: String): T =
        runCatching { json.decodeFromString<T>(raw) }.getOrElse {
            throw IllegalStateException("$what：内核返回的不是合法 JSON")
        }

    @Serializable
    private data class RenameReply(val ok: Boolean = false, val edgesUpdated: Int = 0)

    @Serializable
    private data class EdgeReply(val ok: Boolean = false, val kind: String = "", val noteId: String = "")

    @Serializable
    private data class SnoozeReply(val ok: Boolean = false, val until: String = "")

    @Serializable
    private data class ImportReply(val ok: Boolean = false, val kind: String = "", val title: String = "")

    @Serializable
    private data class AliasReply(val ok: Boolean = false, val aliases: List<String> = emptyList())

    @Serializable
    private data class RawReply(val ok: Boolean = false, val title: String = "", val text: String = "")

    /**
     * 替换一条陈述。内核报错时文件未被修改（writeback 是「读-改-写」，出错在写之前），
     * 所以失败可以放心抛给界面——不会出现「改了一半」。
     */
    fun replace(dir: File, title: String, footnoteId: String, text: String): ReplaceOutcome {
        val args = "{\"title\":\"${esc(title)}\",\"noteId\":\"${esc(footnoteId)}\",\"text\":\"${esc(text)}\"}"
        val r = decode<ReplaceReply>(call(dir, "replace", args, "替换陈述"), "替换陈述")
        if (!r.ok) throw IllegalStateException("替换陈述失败（${r.kind}）")
        return if (r.kind == "already_yours") {
            ReplaceOutcome.AlreadyYours
        } else {
            // 内核只回 kind；旧版本来源由快照重读补（UI 提示「旧版进了历史」不依赖它）
            ReplaceOutcome.Replaced(SourceKind.AI_WRITTEN)
        }
    }

    /** 改名：会动很多文件，是写操作里最危险的一个。 */
    fun rename(dir: File, old: String, newName: String): RenameOutcome {
        val args = "{\"title\":\"${esc(old)}\",\"newTitle\":\"${esc(newName)}\"}"
        val r = decode<RenameReply>(call(dir, "rename", args, "改名"), "改名")
        if (!r.ok) throw IllegalStateException("改名失败")
        return RenameOutcome(r.edgesUpdated, emptyList())
    }

    fun addEdge(dir: File, from: String, to: String, type: String, note: String): EdgeOutcome {
        val args = "{\"title\":\"${esc(from)}\",\"to\":\"${esc(to)}\"," +
            "\"type\":\"$type\",\"note\":\"${esc(note)}\"}"
        val r = decode<EdgeReply>(call(dir, "edge_add", args, "加边"), "加边")
        if (!r.ok) throw IllegalStateException("加边失败")
        return EdgeOutcome.Added(r.noteId)
    }

    fun removeEdge(dir: File, from: String, noteId: String): EdgeOutcome {
        val args = "{\"title\":\"${esc(from)}\",\"noteId\":\"${esc(noteId)}\"}"
        val r = decode<EdgeReply>(call(dir, "edge_remove", args, "删边"), "删边")
        if (!r.ok) throw IllegalStateException("删边失败")
        return EdgeOutcome.Removed
    }

    /* ────────────────── 删 / 挪（S122，Agent 用）────────────────── */

    @Serializable
    private data class KindReply(val ok: Boolean = false, val kind: String = "", val edges: Int = 0)

    /**
     * 删一条陈述。**不可撤销**（内容还在 git 里，但没有 App 内回收站）。
     *
     * 内核会拒绝"删到节点一条不剩"，也会拒绝删 user 陈述——除非调用方说明是用户授权。
     * 手机端只在 Agent 提案被确认后调它，所以走的是用户授权那条路（`via_ai=false`，
     * 见 platform/android/src/lib.rs 的注释）。
     */
    fun deleteStatement(dir: File, title: String, footnoteId: String): String {
        val args = "{\"title\":\"${esc(title)}\",\"footnoteId\":\"${esc(footnoteId)}\"}"
        val r = decode<KindReply>(call(dir, "delete_stmt", args, "删陈述"), "删陈述")
        if (!r.ok) throw IllegalStateException("删陈述失败")
        return r.kind
    }

    /** 挪一条陈述到另一个节点：文本、脚注 id、依据一起走。返回被挪那条的来源。 */
    fun moveStatement(dir: File, from: String, footnoteId: String, to: String): String {
        val args = "{\"from\":\"${esc(from)}\",\"footnoteId\":\"${esc(footnoteId)}\",\"to\":\"${esc(to)}\"}"
        val r = decode<KindReply>(call(dir, "move_stmt", args, "挪陈述"), "挪陈述")
        if (!r.ok) throw IllegalStateException("挪陈述失败")
        return r.kind
    }

    /** 删整个节点（连带清理指向它的边）。返回被清掉的边数。含 user 陈述时内核会拒绝。 */
    fun deleteNode(dir: File, title: String): Int {
        val args = "{\"title\":\"${esc(title)}\"}"
        val r = decode<KindReply>(call(dir, "delete_node", args, "删节点"), "删节点")
        if (!r.ok) throw IllegalStateException("删节点失败")
        return r.edges
    }

    fun editEdge(
        dir: File,
        from: String,
        noteId: String,
        type: String?,
        note: String?,
    ): EdgeOutcome {
        val t = if (type == null) "" else ",\"type\":\"$type\""
        val n = if (note == null) "" else ",\"note\":\"${esc(note)}\""
        val args = "{\"title\":\"${esc(from)}\",\"noteId\":\"${esc(noteId)}\"$t$n}"
        val r = decode<EdgeReply>(call(dir, "edge_edit", args, "改边"), "改边")
        if (!r.ok) throw IllegalStateException("改边失败")
        return EdgeOutcome.Edited
    }

    /** 埋卡：返回「到什么时候」。 */
    fun snooze(dir: File, title: String, item: ReviewItem): String {
        val args = "{\"title\":\"${esc(title)}\"}"
        val r = decode<SnoozeReply>(call(dir, "snooze", args, "埋卡"), "埋卡")
        if (!r.ok) throw IllegalStateException("埋卡失败")
        return r.until
    }

    /** 校验并落盘一份导入的节点，返回写入后的 title。解析不了 / 撞名都会抛。 */
    fun importNode(dir: File, text: String): String {
        val args = "{\"text\":\"${esc(text)}\"}"
        val r = decode<ImportReply>(call(dir, "import_node", args, "导入节点"), "导入节点")
        if (!r.ok) throw IllegalStateException("导入失败（${r.kind}）")
        return r.title
    }

    /**
     * 读节点 md 原文（S204）。**跨库复制**用：源库的节点要整份搬过来，
     * 文件名规则在内核（`title_to_filename`），这里不另拼路径。
     */
    fun nodeRaw(dir: File, title: String): String {
        val args = "{\"title\":\"${esc(title)}\"}"
        val r = decode<RawReply>(call(dir, "node_raw", args, "读节点原文"), "读节点原文")
        if (!r.ok) throw IllegalStateException("读节点原文失败")
        return r.text
    }

    /**
     * 给节点补别名（S203），返回写盘后的**完整**别名表。
     *
     * 并集语义在内核：只增不减。别名的另一个来源是改名时自动收进来的旧名（D20），
     * 覆盖语义会把那批静默删掉，所以这里不提供「设置成这几个」。
     */
    fun nodeSetAliases(dir: File, title: String, aliases: List<String>): List<String> {
        val arr = aliases.joinToString(",") { "\"${esc(it)}\"" }
        val args = "{\"title\":\"${esc(title)}\",\"aliases\":[$arr]}"
        val r = decode<AliasReply>(call(dir, "aliases_set", args, "补别名"), "补别名")
        if (!r.ok) throw IllegalStateException("补别名失败")
        return r.aliases
    }

    /** 细颗粒评分（陈述/边）。内核回完整 srs，不是只有 due。 */
    fun reviewItem(dir: File, title: String, item: ReviewItem, rating: Rating): Srs {
        val kind = if (item is ReviewItem.Edge) "edge" else "statement"
        val itemId = when (item) {
            is ReviewItem.Edge -> item.id
            is ReviewItem.Statement -> item.id
        }
        val args = "{\"title\":\"${esc(title)}\",\"itemId\":\"${esc(itemId)}\"," +
            "\"itemKind\":\"$kind\",\"rating\":\"${rating.wire}\"}"
        val r = decode<ReviewReply>(call(dir, "review", args, "评分"), "评分")
        if (!r.ok) throw IllegalStateException("评分失败")
        return Srs(due = r.due, interval = r.interval, ease = r.ease, reps = r.reps)
    }

    @Serializable
    private data class DraftPromptReply(val system: String = "", val user: String = "")

    /**
     * AI 起草目标的提示词（两段：system / user）。
     *
     * **内核只负责说什么，不负责发**：手机已有能用的网络栈（ChatApi），
     * 内核里再养一套 HTTP + TLS 只会在 NDK 上多一类坑。与 `extract_prompt` 同一个分法。
     * 提示词与节点清单拼法来自 core，PC 的 `/api/goal/draft` 用的是同一份。
     */
    fun goalDraftPrompt(dir: File, description: String): Pair<String, String> {
        val raw = call(
            dir,
            "goal_draft_prompt",
            "{\"description\":\"${esc(description)}\"}",
            "起草目标",
        )
        val r = decode<DraftPromptReply>(raw, "起草目标")
        return r.system to r.user
    }

    /**
     * AI 维护**已有目标**的提示词（S85）。补充说明可为空；候选数 / 是否截断给界面显示，
     * 免得清单被截了用户还以为 AI 看过了全库。
     */
    fun goalMaintainPrompt(dir: File, goalId: String, note: String): MaintainPrompt {
        val args = "{\"goalId\":\"${esc(goalId)}\",\"note\":\"${esc(note)}\"}"
        return decode<MaintainPrompt>(
            call(dir, "goal_maintain_prompt", args, "AI 维护目标"),
            "AI 维护目标",
        )
    }

    @Serializable
    data class MaintainPrompt(
        val system: String = "",
        val user: String = "",
        val candidates: Int = 0,
        val truncated: Boolean = false,
    )

    /**
     * 把学生**勾选过**的节点增量加进已有目标。只增不减：AI 编造的标题、
     * 已在目标里的、无可标条目的都会被跳过并带原因回来，界面不能静默吞掉。
     */
    fun goalApplyAdditions(dir: File, goalId: String, titles: List<String>): ApplyResult {
        val arr = titles.joinToString(",") { "\"${esc(it)}\"" }
        val args = "{\"goalId\":\"${esc(goalId)}\",\"nodes\":[$arr]}"
        return decode<ApplyResult>(
            call(dir, "goal_apply_additions", args, "补进目标"),
            "补进目标",
        )
    }

    @Serializable
    data class Skipped(val title: String = "", val why: String = "")

    @Serializable
    data class ApplyResult(
        val ok: Boolean = false,
        val added: List<String> = emptyList(),
        val skipped: List<Skipped> = emptyList(),
        val items: Int = 0,
    )

    /** 保存目标（AI 起草 / 手动都走这里），返回新目标 id（内核把它设为 active）。 */
    fun goalSave(dir: File, title: String, nodes: Map<String, Int>, via: String): String {
        val arr = nodes.entries.joinToString(",") { (t, w) ->
            "{\"title\":\"${esc(t)}\",\"weight\":$w}"
        }
        val args = "{\"title\":\"${esc(title)}\",\"via\":\"${esc(via)}\",\"nodes\":[$arr]}"
        val raw = call(dir, "goal_save", args, "保存目标")
        val r = decode<GoalSaved>(raw, "保存目标")
        if (!r.ok) throw IllegalStateException("保存目标失败")
        return r.id
    }

    @Serializable
    private data class GoalSaved(val ok: Boolean = false, val id: String = "", val count: Int = 0)

    /**
     * 调整某节点在目标里的权重：3 核心 / 2 相关 / 1 了解，**0 = 移出**。
     * 返回内核给的人话（「「X」设为核心」），界面直接显示。
     *
     * 实现在 core（`goals::set_weight`），Web 端 `/api/goal/adjust` 用的是同一份。
     *
     * @param byAi S196：AI 批量剔除 → true。只有**用户手动**移出才进排除列表
     *   （进列表意味着 AI 以后不再建议它），模型这一次的判断不该被永久化。
     */
    fun goalSetWeight(
        dir: File,
        goalId: String,
        title: String,
        weight: Int,
        byAi: Boolean = false,
    ): String {
        val by = if (byAi) ",\"by\":\"ai\"" else ""
        val args = "{\"goalId\":\"${esc(goalId)}\",\"title\":\"${esc(title)}\",\"weight\":$weight$by}"
        val raw = call(dir, "goal_set_weight", args, "调目标权重")
        return decode<GoalWeightReply>(raw, "调目标权重").what
    }

    @Serializable
    private data class GoalWeightReply(val ok: Boolean = false, val what: String = "")

    /**
     * 把**一条**条目放进 / 移出这次目标（S75b 二分）。
     * 返回内核给的人话，界面直接显示。
     *
     * 条目 id = 陈述的 footnoteId 或边说明的 noteId（节点文件里那两处 id）。
     * 实现在 core（`goals::set_item`）。op 名保留 `goal_set_item_weight`
     * 是为了不改内核里的路由表——参数已经换成语义化的 `in`。
     *
     * @param byAi S196：AI 细粒度挑剩后批量剔除 → true。用户手动点的移出才进
     *   排除列表（AI 不再建议它）；模型的临时判断不进，否则它漏挑一次就成了永久结论。
     */
    fun goalSetItemIn(
        dir: File,
        goalId: String,
        title: String,
        itemId: String,
        inGoal: Boolean,
        byAi: Boolean = false,
    ): String {
        val by = if (byAi) ",\"by\":\"ai\"" else ""
        val args = "{\"goalId\":\"${esc(goalId)}\",\"title\":\"${esc(title)}\"," +
            "\"itemId\":\"${esc(itemId)}\",\"in\":$inGoal$by}"
        val raw = call(dir, "goal_set_item_weight", args, "改目标归属")
        return decode<GoalWeightReply>(raw, "改目标归属").what
    }

    /**
     * S254：AI 看完某节点条目清单后的**判定留痕**。
     *
     * 只改 marks，不增删 items、不写 log；add 记 ai_in，drop 记 ai_out，
     * 其余未判定条目按当前位置记 ai_in / ai_out（看完整张清单没挑中 = 判定不要）。
     * 用户手动定过的（user_in / user_out / ai_out_user_in）和已有记录不覆盖。
     */
    fun goalAiReview(
        dir: File,
        goalId: String,
        title: String,
        add: List<String> = emptyList(),
        drop: List<String> = emptyList(),
    ): Int {
        val addArr = add.joinToString(",") { "\"${esc(it)}\"" }
        val dropArr = drop.joinToString(",") { "\"${esc(it)}\"" }
        val args = "{\"goalId\":\"${esc(goalId)}\",\"title\":\"${esc(title)}\"," +
            "\"add\":[$addArr],\"drop\":[$dropArr]}"
        val raw = call(dir, "goal_ai_review", args, "记目标判定")
        @Serializable
        data class R(val ok: Boolean = false, val marked: Int = 0)
        return decode<R>(raw, "记目标判定").marked
    }

    /**
     * 旧目标（节点档）→ 条目档（S75）。幂等；没做事返回 null。
     *
     * 幂等意味着它可以挂在每次启动上：第一次把 N 个节点展开成 M 条，之后每次都是空转。
     * **必须真的跑一次**，否则条目级界面看到一个空目标（items 为空），
     * 而复习队列还是老口径——两边对不上。
     */
    fun goalExpandLegacy(dir: File): String? {
        val raw = call(dir, "goal_expand_legacy", "{}", "迁移目标粒度")
        val r = decode<GoalExpandReply>(raw, "迁移目标粒度")
        return if (r.changed && r.msg.isNotEmpty()) r.msg else null
    }

    @Serializable
    private data class GoalExpandReply(
        val ok: Boolean = false,
        val changed: Boolean = false,
        val msg: String = "",
    )

    /**
     * 忽略一条提案：从 proposals.json 删掉它，返回剩余条数。
     *
     * 实现在 core（`compare::dismiss`），Web 端 `/api/proposals/dismiss` 用的是同一份。
     * **是删不是标记**——这份文件是「这一次比对得出的待办清单」，处理完就该减少。
     */
    fun proposalDismiss(dir: File, id: String): Int {
        val raw = call(dir, "proposal_dismiss", "{\"id\":\"${esc(id)}\"}", "忽略提案")
        return decode<OkReply>(raw, "忽略提案").remaining
    }

    /**
     * 跑一次比对流水线（S256）：新摄入的陈述 × 已有图谱 → 写 `proposals.json`。
     *
     * 这是 `compare::run_compare` 的 Android 入口。**原来没有这一环**：内核有实现、
     * Web 端在用，手机端只读 `proposals.json` 不生成——质检台永远是空的。
     *
     * 耗时：每 6 条新陈述一批调用模型；融合提案会当场自动执行（内核行为）。
     * 调用方应放在 IO 线程、并给界面一个「比对中」的状态。
     *
     * @param since 只比对比这个时间新的陈述（上海时区字符串，前缀比较）；
     *              空 = 全库
     */
    fun compareRun(
        dir: File,
        apiKey: String,
        model: String,
        since: String = "",
        user: String = "你",
    ): CompareResult {
        val args = "{\"since\":\"${esc(since)}\",\"apiKey\":\"${esc(apiKey)}\"," +
            "\"model\":\"${esc(model)}\",\"user\":\"${esc(user)}\"}"
        return decode<CompareResult>(call(dir, "compare_run", args, "比对图谱"), "比对图谱")
    }

    @Serializable
    data class CompareResult(
        val ok: Boolean = false,
        val newStatements: Int = 0,
        val proposals: Int = 0,
    )

    @Serializable
    private data class OkReply(
        val ok: Boolean = false,
        val title: String = "",
        val remaining: Int = 0,
        val old: String = "",
    )

    /**
     * 新建学习目标。只建空壳（名字 + id），节点集合在节点侧加——手机上没有
     * 「一口气挑几十个节点」的交互场景，AI 起草那条路（/api/goal/draft）也没下沉。
     */
    fun goalCreate(dir: File, title: String): String {
        val args = "{\"title\":\"${esc(title)}\"}"
        val r = decode<OkReply>(call(dir, "goal_create", args, "新建目标"), "新建目标")
        if (!r.ok) throw IllegalStateException("新建目标失败")
        return r.title
    }

    /** 删一个目标。返回剩余个数。**不可撤销**——界面要先问一遍。 */
    fun goalDelete(dir: File, id: String): Int {
        val args = "{\"id\":\"${esc(id)}\"}"
        val r = decode<OkReply>(call(dir, "goal_delete", args, "删除目标"), "删除目标")
        if (!r.ok) throw IllegalStateException("删除目标失败")
        return r.remaining
    }

    /**
     * 目标改名，返回 (旧名, 新名)。**只改名字**：`active` 按 id 引用、`items` 是节点→条目 id，
     * 目标又不进图谱，所以没有级联。校验失败（空名 / 重名 / 没有这个目标）抛异常，
     * 文案直接显示在改名输入框下面；改成同名是无操作，不写盘。
     */
    fun goalRename(dir: File, id: String, title: String): Pair<String, String> {
        val args = "{\"id\":\"${esc(id)}\",\"title\":\"${esc(title)}\"}"
        val r = decode<OkReply>(call(dir, "goal_rename", args, "目标改名"), "目标改名")
        if (!r.ok) throw IllegalStateException("目标改名失败")
        return r.old to r.title
    }

    /**
     * 切「当前目标」（S239）：`goals.json.active`，Agent 与复习/知识库页共用这一份。
     *
     * `null` = 回到「全部」。**幂等**：已经是它就不写盘。
     *
     * 以前这个字段只在新建目标时被内核改写，而界面切换只写手机本地偏好
     * （`AppPrefs.reviewGoal`）——于是用户切到 A，Agent 还在按 B 干活。
     * 对话里的目标卡要能「点哪行就是哪行」，两边必须先对齐。
     */
    fun setGoalActive(dir: File, id: String?): String? {
        val args = "{\"id\":\"${esc(id.orEmpty())}\"}"
        val raw = call(dir, "goal_set_active", args, "切换目标")
        return decode<GoalActive>(raw, "切换目标").active
    }

    @Serializable
    private data class GoalActive(val ok: Boolean = false, val active: String? = null)

    @Serializable
    private data class SessionsReply(val sessions: List<SessionMeta> = emptyList())

    /** 会话列表，最近更新的在前。`node` 非空时只列该节点的。 */
    fun sessions(dir: File, node: String? = null): List<SessionMeta> {
        val args = if (node.isNullOrBlank()) "{}" else "{\"node\":\"${esc(node)}\"}"
        val raw = call(dir, "session_list", args, "读对话记录")
        return decode<SessionsReply>(raw, "读对话记录").sessions
    }

    @Serializable
    private data class ProposalsReply(
        val generatedAt: String? = null,
        val proposals: List<Proposal> = emptyList(),
    )

    /** 质检台的数据：AI 比对报告。没有 proposals.json 时返回空列表（不是错误）。 */
    data class Proposals(val generatedAt: String?, val items: List<Proposal>)

    fun proposals(dir: File): Proposals {
        val raw = call(dir, "proposals_list", "{}", "读提案")
        val r = decode<ProposalsReply>(raw, "读提案")
        return Proposals(r.generatedAt, r.proposals)
    }

    @Serializable
    private data class SpeakReply(
        val ok: Boolean = false,
        val kind: String = "",
        val footnoteId: String = "",
        val statements: Int = 0,
        val absorbed: Int = 0,
    )

    /**
     * 口述入正文：把用户自己总结的一段话追加成 `user` 陈述，节点转「你的」。
     *
     * 与 Web 端 `/api/speak` 同一个内核实现（`writeback::speak` / `absorb`）。
     * `absorbs` 为空 = 纯追加，不动任何旧陈述；非空 = 覆盖——旧陈述离场，
     * 它们的来历与构建历史挂到新陈述下面。
     */
    fun speak(
        dir: File,
        title: String,
        text: String,
        absorbs: List<String> = emptyList(),
        question: String? = null,
    ): SpeakResult {
        val arr = if (absorbs.isEmpty()) {
            ""
        } else {
            ",\"absorbs\":[" + absorbs.joinToString(",") { "\"${esc(it)}\"" } + "]"
        }
        // 复习问句（S74）：跟陈述**一起**写进去，脚注第一行就是它。
        // 事后补是不可能的——写盘那一刻没有问句，复习卡就没有题目。
        val q = question?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { ",\"question\":\"${esc(it)}\"" } ?: ""
        val args = "{\"title\":\"${esc(title)}\",\"text\":\"${esc(text)}\"$arr$q}"
        val r = decode<SpeakReply>(call(dir, "speak", args, "入正文"), "入正文")
        if (!r.ok) throw IllegalStateException("入正文失败（${r.kind}）")
        return SpeakResult(r.kind, r.statements, r.absorbed)
    }

    /* ────────────────── 微力同步指引（S26）────────────────── */

    @Serializable
    private data class GuideStepDto(val title: String = "", val body: String = "")

    @Serializable
    private data class GuideReply(
        val ok: Boolean = false,
        val intro: String = "",
        val steps: List<GuideStepDto> = emptyList(),
        val cautions: List<String> = emptyList(),
    )

    data class SyncGuide(
        val intro: String,
        val steps: List<Pair<String, String>>,
        val cautions: List<String>,
    )

    /**
     * 微力同步的配置指引。**文案住内核**（`core::sync_guide`），这里只是取回来。
     *
     * 为什么不让手机端自己写一段：Web 端也要同一份。各写一段的典型后果是
     * 一边让人选 `data`、一边让人选 `nodes`，用户照做后第一次同步就对错层。
     */
    fun syncGuide(dir: File): SyncGuide {
        val r = decode<GuideReply>(call(dir, "sync_guide", "{}", "读同步指引"), "读同步指引")
        if (!r.ok) throw IllegalStateException("读同步指引失败")
        return SyncGuide(r.intro, r.steps.map { it.title to it.body }, r.cautions)
    }

    /* ────────────────── 考试模式（D18）────────────────── */

    @Serializable
    private data class QuizAskReply(
        val ok: Boolean = false,
        val question: String = "",
        val cached: Boolean = false,
    )

    @Serializable
    private data class QuizGradeReply(
        val ok: Boolean = false,
        val feedback: String = "",
        val suggested: String? = null,
    )

    data class QuizQuestion(val question: String, val cached: Boolean)
    data class QuizVerdict(val feedback: String, val suggested: String?)

    /**
     * 出一道复习题。与 Web 端 `/api/quiz/ask` **同一个内核实现**（`core::quiz::ask`）：
     * 同一份提示词、同一套缓存指纹（陈述文本 + 条数），题存在 `<库根>/quiz/<title>.json`。
     *
     * `force = true` 跳过缓存（用户点「换一题」，会花一次模型调用）。
     */
    fun quizAsk(
        dir: File,
        title: String,
        key: String,
        model: String,
        force: Boolean = false,
    ): QuizQuestion {
        val args = "{\"title\":\"${esc(title)}\",\"key\":\"${esc(key)}\"," +
            "\"model\":\"${esc(model)}\",\"force\":$force}"
        val r = decode<QuizAskReply>(call(dir, "quiz_ask", args, "出题"), "出题")
        if (!r.ok || r.question.isBlank()) throw IllegalStateException("出题失败：模型没给题目")
        return QuizQuestion(r.question, r.cached)
    }

    /** 判卷。返回（反馈, 建议档位?）。**建议只是建议**：落不落分由学生自己点条目评分。 */
    fun quizGrade(
        dir: File,
        title: String,
        key: String,
        model: String,
        question: String,
        answer: String,
    ): QuizVerdict {
        val args = "{\"title\":\"${esc(title)}\",\"key\":\"${esc(key)}\"," +
            "\"model\":\"${esc(model)}\",\"question\":\"${esc(question)}\"," +
            "\"answer\":\"${esc(answer)}\"}"
        val r = decode<QuizGradeReply>(call(dir, "quiz_grade", args, "判卷"), "判卷")
        if (!r.ok) throw IllegalStateException("判卷失败")
        return QuizVerdict(r.feedback, r.suggested)
    }

    /** 认可一个节点。 */
    fun approve(dir: File, title: String): ApproveOutcome {
        val r = decode<ApproveReply>(call(dir, "approve", "{\"title\":\"${esc(title)}\"}", "认可"), "认可")
        if (!r.ok) throw IllegalStateException("认可失败（${r.kind}）")
        return when (r.kind) {
            "approved" -> ApproveOutcome.Approved(r.edges)
            "already_yours" -> ApproveOutcome.AlreadyYours
            else -> ApproveOutcome.AlreadyFormal
        }
    }
}
