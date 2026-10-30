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
