package com.qql2.condense.chat

import com.qql2.condense.data.FsUtil
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 细粒度起草的**断点**（S159）。
 *
 * ## 为什么必须落盘
 *
 * 一次起草可能跑几十批：537 个节点的库，核心节点挑出上百个，就是二十来批、
 * 十几分钟。这期间用户会切 App、地铁会没信号、系统会杀后台——
 * 没有断点的话，第 19 批失败 = 前 18 批的钱和时间一起作废，重来还得再花一遍。
 *
 * 所以：**一批跑完就写盘**。恢复时只跑没跑完的批，已挑出的条目原样带回来。
 *
 * ## 什么时候算"同一件活"
 *
 * 比对 [title] + [cores]：粗起草的结果没变，就是同一次活；
 * 用户改了描述 → 标题或核心集变了 → 旧断点作废（不混着用，否则条目对不上节点）。
 *
 * ## 存在哪
 *
 * 库根下的 `goal_draft_checkpoint.json`（不进 nodes/，也不是 goals.json 的一部分）。
 * 删掉它只是丢断点，不影响任何已建目标。
 */
@Serializable
data class DraftCheckpoint(
    /** 粗起草产出的目标名。用来判断"这是不是同一次活的续跑"。 */
    val title: String = "",
    /**
     * 维护模式（补已有目标）的活标识：这条非空时，比对的是「补哪个目标 + 哪批节点」，
     * 而不是 [title]。[title] 这时只用来显示。S194：补目标也能细到条目，断点必须能区分
     * 「给 A 目标补的条目」和「给 B 目标补的条目」，否则会把 A 的挑选结果写进 B。
     */
    val goalId: String = "",
    /** 核心节点，顺序即分批依据（恢复时必须完全一致，否则批号对不上）。 */
    val cores: List<String> = emptyList(),
    /** 已经挑出来的条目：节点 → 条目 id。 */
    val picks: Map<String, List<String>> = emptyMap(),
    /** 已完成的批号（0 起）。 */
    val done: List<Int> = emptyList(),
    /** 最近一次写入时间，只用来显示"上次跑到什么时候"。 */
    val at: Long = 0,
) {
    /** 还剩几批没跑。 */
    fun remaining(total: Int): List<Int> = (0 until total).filter { it !in done }

    fun isSameWork(otherTitle: String, otherCores: List<String>): Boolean =
        title == otherTitle && cores == otherCores

    /**
     * 维护模式的「同一件活」：目标 + 勾选的节点清单完全一致才算。
     *
     * 只要目标变了（换了要补哪个目标）或候选节点变了（用户改了勾选），旧断点就不能用——
     * 条目 id 是挂在具体节点上的，混着用会把别人的条目写进来。
     */
    fun isSameWorkFor(otherGoalId: String, otherCores: List<String>): Boolean =
        goalId.isNotEmpty() && goalId == otherGoalId && cores == otherCores
}

object GoalDraftStore {

    private const val FILE = "goal_draft_checkpoint.json"

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = false
        encodeDefaults = true
    }

    fun file(root: File): File = File(root, FILE)

    /** 读断点。文件不在 / 坏了 / 版本不认识都返回 null——断点不是数据，丢了不影响正事。 */
    fun load(root: File): DraftCheckpoint? = runCatching {
        val f = file(root)
        if (!f.exists()) return null
        json.decodeFromString<DraftCheckpoint>(f.readText())
    }.getOrNull()

    /**
     * 写断点。先写临时文件再**原子改名**：写到一半被杀时不能留下半个 JSON。
     *
     * 早先这里是「删原文件 → rename」，那是错的：删完还没改名时进程被杀，
     * 两个文件都没有，断点直接丢。POSIX 的 rename(2) 对已存在的目标就是原子覆盖，
     * 不需要先删——`File.renameTo` 在 Android 上走的就是 rename(2)。
     */
    fun save(root: File, cp: DraftCheckpoint) {
        runCatching {
            val f = file(root)
            f.parentFile?.mkdirs()
            val body = json.encodeToString(cp)
            val tmp = File(f.parentFile, "$FILE.tmp")
            tmp.writeText(body)
            // S268：`tmp.renameTo(f)` 在 Windows 上目标已存在就返回 false（POSIX 才会覆盖），
            // 结果是每次覆盖保存都掉进退化分支、还留一个 .tmp。换成 NIO move（原子覆盖）。
            if (FsUtil.replaceAtomic(tmp, f)) return@runCatching
            // 真失败了（极少：跨挂载点/权限异常）才退化。退化也不先删原文件，
            // 宁可多留一个 tmp，也不制造"两份都没有"的窗口。
            runCatching { f.writeText(body) }
            FsUtil.deleteFile(tmp)
        }
    }

    fun clear(root: File) {
        runCatching { FsUtil.deleteFile(file(root)) }
    }
}
