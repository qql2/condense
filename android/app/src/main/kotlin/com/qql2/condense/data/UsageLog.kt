package com.qql2.condense.data

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 一次模型调用的用量（S34）。
 *
 * 只记**事实**：什么时候、什么用途、哪个模型、多少 token、成没成。
 * 不记 prompt 正文——那是知识库内容，用量账本不该成为第二份副本。
 */
@Serializable
data class UsageEntry(
    /** epoch 毫秒 */
    val ts: Long,
    /** 用途：提取 / 起名 / 对话 / 判卷 */
    val tag: String,
    val model: String = "",
    /** 输入 token（`usage.prompt_tokens`）。网关不回 usage 时是 0 */
    val inTok: Int = 0,
    /** 输出 token（`usage.completion_tokens`） */
    val outTok: Int = 0,
    /** 这次有没有成功。失败的调用也可能已经计费，所以要记 */
    val ok: Boolean = true,
    /** 备注（哪篇材料 / 哪个节点），只给人看 */
    val note: String = "",
)

/**
 * 用量账本（S34）。
 *
 * ## 为什么记在 `filesDir` 而不是知识库
 *
 * 成本是**这台设备 + 这个 Key** 的事。跟着知识库同步过去，两台机器会把同一笔钱
 * 记两遍（或者更糟：A 的账盖掉 B 的）。它也不该进 git。
 *
 * ## 为什么是 JSONL 追加
 *
 * 一次一行、只追加不改写：写的时候不用读整个文件，崩在半路最多坏最后一行
 * （[read] 会跳过解析不了的行）。几百上千条的量级，读的时候全量扫一遍足够快。
 *
 * ## 为什么金额不算在这里
 *
 * 单价是会变的东西（网关、模型、缓存命中打折）。账本只存 token 这个**事实**，
 * 金额在界面上按当前单价现算——改了单价，历史记录的金额会跟着变，
 * 这是对的：同一次调用按新价算是多少就是多少，不该被当时的估计冻住。
 */
object UsageLog {

    private const val FILE = "usage.jsonl"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun file(ctx: Context): File = File(ctx.filesDir, FILE)

    /** 追加一条。写盘失败就算了——用量记录不该让主流程失败。 */
    fun append(ctx: Context, e: UsageEntry) {
        runCatching {
            file(ctx).appendText(json.encodeToString(e) + "\n", Charsets.UTF_8)
        }
    }

    /**
     * 读最近的记录（新→旧）。
     *
     * 解析不了的行直接跳过：崩溃可能留下半行，为了半行让整页打不开不值得。
     */
    fun read(ctx: Context, limit: Int = 2000): List<UsageEntry> {
        val f = file(ctx)
        if (!f.exists()) return emptyList()
        val lines = runCatching { f.readLines(Charsets.UTF_8) }.getOrDefault(emptyList())
        val out = ArrayList<UsageEntry>(minOf(limit, lines.size))
        for (i in lines.indices.reversed()) {
            if (out.size >= limit) break
            val line = lines[i].trim()
            if (line.isEmpty()) continue
            runCatching { json.decodeFromString<UsageEntry>(line) }.getOrNull()?.let { out.add(it) }
        }
        // 按时间倒序再排一次：正常追加是按时间走的，但**账本被手工改过、或者两台机器的
        // 时钟不一致**时，文件顺序就不等于时间顺序。明细一乱，用户第一眼看到的就是
        // 「怎么今天下面还有上周的」。
        return out.sortedByDescending { it.ts }
    }

    fun clear(ctx: Context) {
        runCatching { file(ctx).delete() }
    }

    /* ── 下面是纯函数，单测直接打这里 ── */

    /** 从 [fromMs] 起（含）。 */
    fun since(entries: List<UsageEntry>, fromMs: Long): List<UsageEntry> = entries.filter { it.ts >= fromMs }

    /** (输入, 输出) 两个 token 总数。 */
    fun tokens(entries: List<UsageEntry>): Pair<Long, Long> =
        entries.fold(0L to 0L) { acc, e -> (acc.first + e.inTok) to (acc.second + e.outTok) }

    /**
     * 按单价折算成钱（元）。
     *
     * 单价单位是「元 / 百万 token」——国内网关都是这么标的，直接照抄省得换算。
     */
    fun cost(entries: List<UsageEntry>, priceIn: Double, priceOut: Double): Double {
        val (i, o) = tokens(entries)
        return i / 1_000_000.0 * priceIn + o / 1_000_000.0 * priceOut
    }

    /** 按用途汇总，次数多的排前面。 */
    fun byTag(entries: List<UsageEntry>): List<Triple<String, Int, Pair<Long, Long>>> =
        entries.groupBy { it.tag }
            .map { (tag, list) -> Triple(tag, list.size, tokens(list)) }
            .sortedByDescending { it.second }

    /** 今天 0 点（本地时区）的 epoch 毫秒。 */
    fun dayStart(now: Long, tz: java.util.TimeZone = java.util.TimeZone.getDefault()): Long {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
        fmt.timeZone = tz
        val today = fmt.format(Date(now))
        return fmt.parse(today)?.time ?: (now - now % 86_400_000L)
    }

    /** 本月 1 号 0 点。 */
    fun monthStart(now: Long, tz: java.util.TimeZone = java.util.TimeZone.getDefault()): Long {
        val fmt = SimpleDateFormat("yyyy-MM", Locale.CHINA)
        fmt.timeZone = tz
        val month = fmt.format(Date(now))
        return fmt.parse(month)?.time ?: dayStart(now, tz)
    }

    /** 页面上的时间：`MM-dd HH:mm`。 */
    fun stamp(ts: Long): String =
        SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(ts))
}
