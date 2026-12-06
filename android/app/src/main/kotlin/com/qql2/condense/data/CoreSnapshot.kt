package com.qql2.condense.data

import com.qql2.condense.core.CoreBridge
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 内核快照（S12-4）：Rust 侧一次读完整库，返回一份 JSON。
 *
 * **一条反序列化直达领域模型**：`CondenseNode` 本身就是 `@Serializable`（见 Model.kt），
 * 这里不再有 `DtoNode` 那层逐字段镜像 + `toNode` 手工抄字段。
 * 抄字段这件事真的会漏——`srsStmt` / `srsEdge` 漏过一次，复习队列里评过分的卡全消失，
 * 且不报错、只有翻复习页才看得出来。
 *
 * 只有 [Wire] 这一层壳必须存在：内核的快照除了节点列表，还带着错误、文件清单、
 * 冲突副本、重复 title —— 它们是「整库」的属性，不属于任何一个节点。
 */
object CoreSnapshot {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** 内核 `coreSnapshot` 返回的 JSON 外壳。字段名与 Rust 侧逐字对应。 */
    @Serializable
    private data class Wire(
        val nodes: List<CondenseNode> = emptyList(),
        val errors: List<LoadError> = emptyList(),
        val files: List<String> = emptyList(),
        /** 同步冲突副本的文件名，已排序。 */
        val conflicts: List<String> = emptyList(),
        /** title → 文件名列表（重复 title），正常为空。 */
        val duplicates: Map<String, List<String>> = emptyMap(),
        val skippedJunk: Int = 0,
        /** 内核自己测的耗时（read + parse，不含 JSON 序列化）。缺省 -1 = 老内核没给。 */
        val stats: Stats = Stats(),
    )

    @Serializable
    private data class Stats(val ms: Long = -1, val readMs: Long = -1, val parseMs: Long = -1)

    data class Result(
        /** 内核原样返回的 JSON。只给快照缓存用（S181）：缓存一份原文，下次直接解码。 */
        val raw: String,
        val nodes: List<CondenseNode>,
        val errors: List<LoadError>,
        val files: List<String>,
        val conflicts: List<String>,
        val duplicates: Map<String, List<String>>,
        val skippedJunk: Int,
        /** 端到端耗时（含 JNI 拷贝与 JSON 解析），对账时比的是这个。 */
        val totalMs: Long,
        /**
         * 其中花在**内核调用**上的毫秒数（S181）。
         *
         * 单独拆出来是为了能回答「慢在 Rust 还是慢在 Kotlin 解码」——
         * 2026-12-06 实测：同一份 71 节点的库，Mac 上 Rust 是 8ms / 169KB JSON，
         * 手机上端到端却要 17~24s。只有把两段分开计时，才知道该查哪边。
         */
        val nativeMs: Long = 0,
        /** ≥0 时表示内核自己测的读+解析毫秒。 */
        val coreMs: Long = -1,
        /** coreMs 里的读盘部分（判断「盘慢」还是「解析慢」）。 */
        val coreReadMs: Long = -1,
        val coreParseMs: Long = -1,
    )

    /**
     * 拉一次整库快照。内核没加载 / 目录不存在 / 内核报错时返回 null。
     *
     * **没有 Kotlin 回落**（S12-6 之后）：返回 null 就是「读不出来」，
     * 调用方必须把原因显示出来，而不是悄悄换一条慢路径继续跑。
     */
    fun load(dir: File): Result? {
        if (CoreBridge.loadError != null) return null
        val t0 = System.currentTimeMillis()
        val raw = CoreBridge.snapshot(dir.absolutePath) ?: return null
        val tNative = System.currentTimeMillis() - t0
        if (raw.startsWith("ERR:")) return null
        return decode(raw, tNative, totalMs = System.currentTimeMillis() - t0)
    }

    /**
     * 把一份内核 JSON 解成领域模型（S181）。
     *
     * 单独开这个口子是为了**磁盘快照缓存**：缓存里存的就是内核原样输出，
     * 命中时跳过 JNI 与读盘，直接走这里。解码路径只有这一份——缓存与本轮
     * 解析不可能解出两种结果。
     */
    fun decode(
        raw: String,
        nativeMs: Long = 0,
        totalMs: Long = 0,
    ): Result? {
        val w = runCatching { json.decodeFromString<Wire>(raw) }.getOrNull() ?: return null
        // 空标题节点是「图上出现一个空胶囊」的唯一来源（S47）。出现时必须留痕：
        // 界面会用「（未命名）」兜住它，但**数据坏了这件事不能只靠占位名掩盖**。
        // 「看不见的字」不一定是空串：零宽空格 U+200B、全角空格 U+3000 这些
        // `isBlank()` 有的算有的不算，但**画出来都是空的**。按"渲染是否可见"判。
        fun invisible(t: String) = t.all { it.code < 0x20 || it.isWhitespace() || it.code in 0x200B..0x200F || it.code == 0xFEFF }
        val blanks = w.nodes.filter { invisible(it.title) }
        if (blanks.isNotEmpty()) {
            Diagnostics.append(
                "快照：${blanks.size}/${w.nodes.size} 个不可见标题（errors=${w.errors.size}，" +
                    "files=${w.files.size}）首例码点=" +
                    blanks.first().title.map { it.code.toString(16) }.joinToString(","),
            )
        }
        return Result(
            raw = raw,
            nodes = w.nodes,
            errors = w.errors,
            files = w.files,
            conflicts = w.conflicts,
            duplicates = w.duplicates,
            skippedJunk = w.skippedJunk,
            totalMs = totalMs,
            nativeMs = nativeMs,
            coreMs = w.stats.ms,
            coreReadMs = w.stats.readMs,
            coreParseMs = w.stats.parseMs,
        )
    }
}
