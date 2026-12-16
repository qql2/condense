package com.qql2.condense.data

import android.content.Context
import com.qql2.condense.chat.ChatSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 比对流水线的运行状态（S256）。
 *
 * ## 为什么需要这个文件
 *
 * 质检台（裁决台）只读 `proposals.json`。那份文件为空时，界面只能写「没有待裁决的提案」——
 * 用户没法分辨这是**AI 看过了、确实没问题**，还是**流水线根本没跑**。
 * 真机上一直是后者：core 有 `compare::run_compare`，Android 一次都没调过。
 *
 * 所以每次跑完（成功、0 提案、失败）都把事实写在这里，界面照着它说人话：
 * 「上次比对于 X · 新陈述 N 条 · 提案 M 条」或「上次比对失败：…」。
 * 状态文件与 `proposals.json` 同目录（库根），换库时自然跟着走。
 */
object CompareStatus {

    /** 一次运行的结论。`error` 非空 = 这次没跑成，不是「没问题」。 */
    data class State(
        val at: String,
        /** 实际使用的起点（空 = 全库）。界面据此说明「比的是哪一段」。 */
        val since: String,
        val newStatements: Int,
        val proposals: Int,
        val error: String? = null,
        /** 花了多久（毫秒）。比对可能要几分钟，用户要知道它跑过。 */
        val ms: Long = 0L,
    ) {
        /** 一句话结论：空态到底为什么空。 */
        val verdict: String
            get() = when {
                error != null -> "上次比对失败：$error"
                newStatements == 0 -> "上次比对没有新陈述可看（$sinceLabel），所以没有提案"
                proposals == 0 -> "看了 $newStatements 条新陈述，没有值得裁决的问题"
                else -> "看了 $newStatements 条新陈述，得 $proposals 条待裁决"
            }

        val sinceLabel: String
            get() = if (since.isBlank()) "全库" else since
    }

    fun file(root: File): File = File(root, "compare_status.json")

    /** 没有状态文件 = 从来没跑过（老库、新装都可能）。 */
    fun read(root: File): State? {
        val f = file(root)
        if (!f.isFile) return null
        val o = runCatching {
            Json.parseToJsonElement(f.readText()) as? JsonObject
        }.getOrNull() ?: return null
        fun str(k: String): String =
            runCatching { o[k]?.jsonPrimitive?.content }.getOrNull().orEmpty()
        fun num(k: String): Int =
            runCatching { o[k]?.jsonPrimitive?.content?.toInt() }.getOrNull() ?: 0
        fun lng(k: String): Long =
            runCatching { o[k]?.jsonPrimitive?.content?.toLong() }.getOrNull() ?: 0L
        val at = str("at")
        if (at.isEmpty()) return null
        return State(
            at = at,
            since = str("since"),
            newStatements = num("newStatements"),
            proposals = num("proposals"),
            error = str("error").takeIf { it.isNotEmpty() },
            ms = lng("ms"),
        )
    }

    fun write(root: File, s: State) {
        runCatching {
            val o = buildJsonObject {
                put("at", s.at)
                put("since", s.since)
                put("newStatements", s.newStatements)
                put("proposals", s.proposals)
                s.error?.let { put("error", it) }
                put("ms", s.ms)
            }
            file(root).writeText(o.toString())
        }
    }

    /**
     * 最新一批摄入的起点：全库陈述脚注里最大的 `at`，截到分钟。
     *
     * 用途：手动/自动比对默认只比「刚进来的那批」。全库比对要对着几百条陈述
     * 一条条问模型，几分钟起步——点一下按钮等十分钟，用户会以为它卡死。
     * 返回 null = 这个库还没有带时间的陈述（那就只能全库）。
     */
    fun latestBatchSince(nodes: List<CondenseNode>): String {
        var max = ""
        for (n in nodes) {
            val atById = n.footnotes.associate { it.id to (it.at.orEmpty()) }
            for (st in n.statements) {
                val at = atById[st.footnoteId].orEmpty()
                if (at.length >= 10 && at > max) max = at
            }
        }
        return if (max.isEmpty()) "" else max.take(16).trim()
    }

    /**
     * 跑一次比对并落状态。**不抛异常**：失败折进 [State.error]，
     * 界面要能把「跑失败了」和「跑完没问题」分开说。
     */
    suspend fun run(
        ctx: Context,
        root: File,
        nodes: List<CondenseNode>,
        /** null = 用最新一批；"" = 全库 */
        since: String? = null,
    ): State = withContext(Dispatchers.IO) {
        val cfg = ChatSettings.load(ctx)
        val useSince = since ?: latestBatchSince(nodes)
        val at = stamp()
        val started = System.currentTimeMillis()
        val st = try {
            if (!cfg.configured) {
                State(at, useSince, 0, 0, "还没配置模型 Key（设置 → 模型）", 0)
            } else {
                val r = CoreOps.compareRun(
                    dir = File(root, "nodes"),
                    apiKey = cfg.apiKey,
                    model = cfg.model,
                    since = useSince,
                )
                State(
                    at = at,
                    since = useSince,
                    newStatements = r.newStatements,
                    proposals = r.proposals,
                    error = if (r.ok) null else "内核返回 ok=false",
                    ms = System.currentTimeMillis() - started,
                )
            }
        } catch (e: Exception) {
            State(
                at = at,
                since = useSince,
                newStatements = 0,
                proposals = 0,
                error = e.message ?: e.javaClass.simpleName,
                ms = System.currentTimeMillis() - started,
            )
        }
        write(root, st)
        st
    }

    fun stamp(now: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date(now))
}
