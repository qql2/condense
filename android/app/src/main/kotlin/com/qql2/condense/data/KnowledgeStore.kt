package com.qql2.condense.data

import android.content.Context
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/**
 * 本地知识库：`filesDir/knowledge/nodes/` 下的 .md 是真相源，本文件只负责
 * 「扫目录 → 解析 → 建内存索引」，不写任何文件。
 *
 * 分层与 PC 端保持一致：
 *
 * | 层 | 位置 | 能否删 |
 * |---|---|---|
 * | 真相源 | `knowledge/nodes/` 下的 .md | 不能（用户的知识） |
 * | 索引 | 本类产出的内存快照 + 指纹 | 能，重建即可 |
 * | 内存模型 | `CondenseNode` 列表 | — |
 *
 * **为什么现在还不落盘索引**：537 个文件全量解析在本机是几百毫秒（PC 端 Rust 是 0.4s），
 * 冷启动一次性做掉比维护「索引文件与 md 不一致」这个故障面划算。等节点规模上千、
 * 或者实测冷启动超过 1 秒，再加磁盘索引——先量，再设计。
 */
class LoadError(val file: String, val message: String)

/** `(文件名, mtime, 大小)` 指纹。判据是「输入变了没」，不是「上次成功没」。 */
data class Fingerprint(val entries: List<Entry>) {
    data class Entry(val name: String, val mtime: Long, val size: Long)
}

data class KnowledgeSnapshot(
    val root: File,
    val nodes: List<CondenseNode>,
    val errors: List<LoadError>,
    val fileCount: Int,
    val scanMs: Long,
    val parseMs: Long,
    /** 被忽略的 macOS 元数据文件数（`._X.md`）。不参与解析，只在页面上报个数。 */
    val skippedJunk: Int = 0,
    /** 学习目标（goals.json）。手机端只读；文件不存在就是空（不是错误）。 */
    val goals: GoalsFile = GoalsFile.EMPTY,
    private val files: List<File> = emptyList(),
) {
    /**
     * (文件名, mtime, 大小) 指纹，**惰性**。
     *
     * 每个文件要两次 stat（mtime + size），实测 537 个文件在模拟器上 **~600ms**——
     * 而它这一轮**没有任何消费者**（「知道文件变了」是下一轮接缓存时才用得上）。
     * 未使用的开销不该进冷启动路径：页面加载的体感是拿这个换不来的。
     * 真接上变更检测时，by lazy 会算一次并复用，不会重复付这个钱。
     */
    val fingerprint: Fingerprint by lazy {
        Fingerprint(files.map { Fingerprint.Entry(it.name, it.lastModified(), it.length()) })
    }

    val byTitle: Map<String, CondenseNode> by lazy { nodes.associateBy { it.title } }
    val statementCount: Int by lazy { nodes.sumOf { it.statements.size } }
    val edgeCount: Int by lazy { nodes.sumOf { it.edges.size } }
    val formalCount: Int by lazy { nodes.count { it.status == NodeStatus.FORMAL || it.status == NodeStatus.YOURS } }

    companion object {
        val EMPTY = KnowledgeSnapshot(
            root = File("/"),
            nodes = emptyList(),
            errors = emptyList(),
            fileCount = 0,
            scanMs = 0,
            parseMs = 0,
            skippedJunk = 0,
            goals = GoalsFile.EMPTY,
        )
    }
}

/**
 * 这个文件名是不是一个节点。
 *
 * 排除 `._X.md`（macOS 的 AppleDouble）：它同样以 `.md` 结尾，但内容是二进制元数据。
 * 从 macOS 打包、rsync、拷到 U 盘、解压 zip 都会带上它们——实测一次 `tar` 就把
 * 537 个节点带成了 1074 个「文件」，一半解析失败。
 *
 * 这类文件必须**当成传输残留忽略**，而不是当成「坏节点」报错：用户看到 537 条
 * 解析失败会以为知识库坏了，实际只是打包方式的问题。但也不能完全无声——
 * 数量在页面上单独显示，让人知道「有东西被跳过了」。
 *
 * 抽成顶层纯函数是为了能在 JVM 单元测试里直接验（不用 Android 运行时）。
 */
internal fun isNodeFileName(name: String): Boolean {
    if (!name.endsWith(".md")) return false
    if (name.startsWith("._")) return false
    return true
}

object KnowledgeStore {

    /** 相对 filesDir 的节点目录。与 PC 端 `data/repos/<repo>/nodes` 同构，只是换根。 */
    private const val NODES_REL = "knowledge/nodes"

    fun nodesDir(context: Context): File = File(context.filesDir, NODES_REL)

    /** `knowledge/goals.json`。与 nodes 同级，PC 端 `push-data.sh` 会一起推过来。 */
    fun goalsFile(context: Context): File = File(context.filesDir, "knowledge/goals.json")

    /** 扫描 + 解析 + 建索引。全部在 Default 线程，调用方（UI）只负责拿结果。 */
    suspend fun load(context: Context): KnowledgeSnapshot = withContext(Dispatchers.Default) {
        val dir = nodesDir(context)

        val scanStart = System.currentTimeMillis()
        // 用 `list()` 只拿文件名，**不做任何 stat**。
        // 一开始写的是 listFiles() + filter { it.isFile }，等于每个条目一次 stat；
        // 又为了统计被忽略的数量再 stat 一遍 —— 537 个节点带 537 个元数据文件时
        // 就是 ~2000 次 stat，实测光"扫描"就 371ms。名字判断是纯字符串，够用了：
        // 真有人放一个叫 `x.md` 的目录，读它会在解析阶段报成一条可见的错误，不会静默。
        val names = dir.list() ?: emptyArray()
        val files = names.filter { isNodeFileName(it) }.sorted().map { File(dir, it) }
        // 被跳过的「像 md 但不是节点」的条目：只为可见性，不参与解析
        val skipped = names.count { it.endsWith(".md") && it.startsWith("._") }
        val scanMs = System.currentTimeMillis() - scanStart

        // 目标是可选输入：没有这个文件不是错误（真机上用户可能就不建目标）
        val goals = runCatching {
            val gf = goalsFile(context)
            if (gf.isFile) parseGoals(gf.readText()) else GoalsFile.EMPTY
        }.getOrDefault(GoalsFile.EMPTY)

        if (files.isEmpty()) {
            return@withContext KnowledgeSnapshot.EMPTY.copy(
                root = dir,
                scanMs = scanMs,
                skippedJunk = skipped,
                goals = goals,
            )
        }

        val parseStart = System.currentTimeMillis()
        // 分块并行：单文件解析是纯 CPU + 小字符串，512KB 级别的总量。
        // 8 块足够吃满中核，又不会因为线程太多反而在低端机上抢不到 CPU。
        val chunks = files.chunked((files.size + 7) / 8)
        val results = coroutineScope {
            chunks.map { chunk ->
                async(Dispatchers.Default) {
                    val ok = ArrayList<CondenseNode>(chunk.size)
                    val bad = ArrayList<LoadError>()
                    for (f in chunk) {
                        try {
                            ok.add(readNode(f.readText()))
                        } catch (e: NodeFileException) {
                            bad.add(LoadError(f.name, e.message.orEmpty()))
                        } catch (e: Exception) {
                            // 读文件本身失败（权限/编码）也要变成一条可见的错误，
                            // 不能让一个坏文件把整个知识库搞成白屏
                            bad.add(LoadError(f.name, "${e.javaClass.simpleName}: ${e.message}"))
                        }
                    }
                    ok to bad
                }
            }.awaitAll()
        }
        val nodes = results.flatMap { it.first }.sortedBy { it.title }
        val errors = results.flatMap { it.second }
        val parseMs = System.currentTimeMillis() - parseStart

        KnowledgeSnapshot(
            root = dir,
            nodes = nodes,
            errors = errors,
            fileCount = files.size,
            scanMs = scanMs,
            parseMs = parseMs,
            skippedJunk = skipped,
            goals = goals,
            files = files,
        )
    }
}
