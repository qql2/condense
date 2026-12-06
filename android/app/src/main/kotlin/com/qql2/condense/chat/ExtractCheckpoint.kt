package com.qql2.condense.chat

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/**
 * 提取的**断点**（S161）。
 *
 * ## 断的是什么
 *
 * 一篇材料的模型回复是流式吐出来的。断网、切后台被系统掐断、进程被杀——
 * 这些都会让流停在半路。已经收到的东西**不能扔**：扔了等于把已经付过钱的
 * 推理扔掉（真机实测：主力机一次提取跑了 272 秒后被 abort，那 272 秒白花）。
 *
 * 所以断点里存两样：
 * - [nodes] / [edges]：**已经完整收到**的节点与边（见 [PartialJson]）。
 * - [attempt]：已经重试过几轮（只用来显示，不参与判据）。
 *
 * ## 为什么按材料分文件
 *
 * 一批里有多篇材料，每篇各断各的。一篇断了不该把别的篇也拖下水。
 *
 * ## 文件名为什么是哈希
 *
 * 材料名是用户给的文件名：可能有中文、可能有空格、可能有 `/`。
 * 直接拿它当文件名要么编码出问题，要么撞目录。哈希成 hex 最省事，
 * 材料原名存在 JSON 里（要显示"是哪篇断了"）。
 *
 * ## 写盘规矩
 *
 * 先写临时文件再**原子改名**（和 [GoalDraftStore] 同一条纪律）：
 * 写到一半被杀不能留下半个 JSON。**不要先删原文件**——删完还没改名时进程被杀，
 * 两个文件都没有，断点直接丢。
 */
@Serializable
data class ExtractCheckpoint(
    /** 材料名（只是显示用）。 */
    val material: String = "",
    /** 材料正文的指纹。材料改过了 → 旧断点作废（见 [ExtractCheckpointStore.load]）。 */
    val srcHash: String = "",
    /** 已完整收到的节点（JSON 对象原文）。 */
    val nodes: List<String> = emptyList(),
    /** 已完整收到的边（JSON 对象原文）。 */
    val edges: List<String> = emptyList(),
    /** 已经重试过几轮。 */
    val attempt: Int = 0,
    /** 最近一次写入时间。 */
    val at: Long = 0,
    /**
     * 用户主动停止 / 切库中断过的断点不许被通知栏自动续跑（S169）。
     * 后台被系统掐断、进程被杀留下的断点这里仍是 false——那种才该自动接上。
     */
    val paused: Boolean = false,
    /** 冷启动自动续跑已经试过几次。到 3 次就标 paused，避免每次开 App 都扣一次钱。 */
    val autoTries: Int = 0,
) {
    val nodeCount: Int get() = nodes.size
    val isEmpty: Boolean get() = nodes.isEmpty() && edges.isEmpty()
}

object ExtractCheckpointStore {

    /** 放在 App 私有目录下的子目录名。 */
    private const val DIR = "extract_ckpt"

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = false
        encodeDefaults = true
    }

    fun dir(filesDir: File): File = File(filesDir, DIR)

    fun file(filesDir: File, material: String): File =
        File(dir(filesDir), keyOf(material) + ".json")

    /** 材料名 → 稳定文件名。 */
    fun keyOf(material: String): String {
        val md = MessageDigest.getInstance("SHA-1")
        val bytes = md.digest(material.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /**
     * 读断点。文件不在 / 坏了都返回 null——断点不是数据，丢了不影响正事。
     *
     * [srcHash] 是材料正文的指纹：**材料改过了，旧断点就作废**。
     * 拿旧断点去续一篇改过的材料，等于把上一版的内容混进来——
     * 那种「续跑」比从头重跑更糟（出来的节点对不上原文）。
     */
    fun load(filesDir: File, material: String, srcHash: String): ExtractCheckpoint? = runCatching {
        val f = file(filesDir, material)
        if (!f.isFile) return null
        val cp = json.decodeFromString<ExtractCheckpoint>(f.readText())
        if (cp.srcHash.isNotEmpty() && cp.srcHash != srcHash) {
            // 材料变了，旧断点作废（顺手删掉，免得它一直占着）
            runCatching { f.delete() }
            return null
        }
        cp
    }.getOrNull()

    /** 材料正文的指纹。断点判「是不是同一件活」用。 */
    fun hashOf(text: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    /** 写断点。原子覆盖写。 */
    fun save(filesDir: File, cp: ExtractCheckpoint) {
        runCatching {
            val d = dir(filesDir)
            d.mkdirs()
            val f = file(filesDir, cp.material)
            val body = json.encodeToString(cp)
            val tmp = File(d, f.name + ".tmp")
            tmp.writeText(body)
            if (tmp.renameTo(f)) return@runCatching
            // rename 真失败了才退化；退化也不先删原文件（宁可多留一个 tmp）
            runCatching { f.writeText(body) }
            tmp.delete()
        }
    }

    /**
     * 可被通知栏恢复的断点（S169）。
     *
     * 只要「有内容、不是用户喊停的」就算。srcHash 空的老断点也收——那是升级前的
     * 格式，自动续跑前还会用当前正文重新算 hash 对不上就作废，不会串库。
     */
    fun pending(filesDir: File): List<ExtractCheckpoint> = runCatching {
        (dir(filesDir).listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.endsWith(".json") }
            .mapNotNull { f -> runCatching { json.decodeFromString<ExtractCheckpoint>(f.readText()) }.getOrNull() }
            // 只认 24h 内的断点：几天前的半截活不该在用户正常打开 App 时突然扣钱续跑。
            .filter { !it.isEmpty && !it.paused && it.at >= System.currentTimeMillis() - 24 * 3600_000L }
            .sortedByDescending { it.at }
    }.getOrDefault(emptyList())

    /** 用户主动停止：留下断点但当次不再自动续跑（手动点提取仍然会接着跑）。 */
    fun markPaused(filesDir: File, material: String) {
        runCatching {
            val f = file(filesDir, material)
            if (!f.isFile) return@runCatching
            val cp = json.decodeFromString<ExtractCheckpoint>(f.readText())
            save(filesDir, cp.copy(paused = true))
        }
    }

    /** 清断点。这篇提取成功了，断点就没用了。 */
    fun clear(filesDir: File, material: String) {
        runCatching { file(filesDir, material).delete() }
    }
}
