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
    )

    data class Result(
        val nodes: List<CondenseNode>,
        val errors: List<LoadError>,
        val files: List<String>,
        val conflicts: List<String>,
        val duplicates: Map<String, List<String>>,
        val skippedJunk: Int,
        /** 端到端耗时（含 JNI 拷贝与 JSON 解析），对账时比的是这个。 */
        val totalMs: Long,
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
        if (raw.startsWith("ERR:")) return null
        val w = runCatching { json.decodeFromString<Wire>(raw) }.getOrNull() ?: return null
        return Result(
            nodes = w.nodes,
            errors = w.errors,
            files = w.files,
            conflicts = w.conflicts,
            duplicates = w.duplicates,
            skippedJunk = w.skippedJunk,
            totalMs = System.currentTimeMillis() - t0,
        )
    }
}
