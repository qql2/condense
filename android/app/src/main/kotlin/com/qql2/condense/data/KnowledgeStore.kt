package com.qql2.condense.data

import android.content.Context
import com.qql2.condense.core.CoreBridge
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/**
 * 本地知识库：`<根>/nodes/` 下的 .md 是真相源，本文件只负责
 * 「扫目录 → 解析 → 建内存索引」，不写任何文件。
 *
 * 根目录由 [LibraryRoot] 决定：拿到「所有文件访问」权限时是公共目录
 * `/sdcard/Documents/Condense`（同步工具读得到），否则退回 App 私有目录
 * （行为与 S6 一致）。**扫描逻辑不关心在哪**，所以两处只差这一个函数。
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
@kotlinx.serialization.Serializable
class LoadError(val file: String = "", val message: String = "")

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
    /**
     * parseMs 里花在**内核调用**上的部分（S181）。
     *
     * 拆开记的理由：慢的时候要能一眼回答「慢在 Rust 还是慢在 Kotlin 解码」。
     * 数据页那行小字读的就是它。
     */
    val parseNativeMs: Long = 0,
    /** parseNativeMs 里内核自己测的那一段（读 + 解析，不含 JSON 序列化）。-1 = 内核没给。 */
    val parseCoreMs: Long = -1,
    /** parseCoreMs 里的读盘部分。 */
    val parseCoreReadMs: Long = -1,
    val parseCoreParseMs: Long = -1,
    /**
     * 这一次是不是**磁盘缓存命中**（S181）。
     *
     * 命中时没有读盘也没有跑内核：解析耗时只是解码一份 JSON。
     * 调用方据此跳过同步基线刷新——基线在上一次真解析时已经刷过了，
     * 再刷一遍等于把「读 1037 个文件」再付一次。
     */
    val cached: Boolean = false,
    /** 被忽略的 macOS 元数据文件数（`._X.md`）。不参与解析，只在页面上报个数。 */
    val skippedJunk: Int = 0,
    /**
     * 同步冲突副本的文件名（`.sync-conflict-…` 之类），**已排序**。
     *
     * 不参与解析，但必须报出来：它意味着「同一个文件两边都改过，其中一边的版本
     * 被同步工具另存成了一副本身」。用户不看这个就永远不知道自己的改动在哪儿。
     */
    val conflicts: List<String> = emptyList(),
    /**
     * title 重复：title → 文件名列表。**正常情况下必须为空**。
     *
     * 不为空说明有两个文件声明了同一个 title——写操作靠 title 反推路径，
     * 这时只能命中其中一个，另一个永远改不到。这是比冲突副本更早的警报，
     * 因为任何来源（同步、手抖复制、改名失败）都可能造出来。
     */
    val duplicateTitles: Map<String, List<String>> = emptyMap(),
    /** 学习目标（goals.json）。手机端只读；文件不存在就是空（不是错误）。 */
    val goals: GoalsFile = GoalsFile.EMPTY,
    /**
     * 文件名 → 原文。load 时**已经读过一遍**才能解析，所以顺手留下来，
     * 给同步基线用（[Baseline.refresh]）。再读一遍等于白花 3 秒——公共目录上
     * 537 个文件是 3.2 秒。
     */
    val texts: Map<String, String> = emptyMap(),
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
            texts = emptyMap(),
        )
    }
}

/** 一次解析的产物：文件名、原文、解析结果。原文留着给基线，不额外读一次。 */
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
    if (isConflictCopyName(name)) return false
    return true
}

/**
 * 同步工具造的**冲突副本** —— 不是节点，是「两边都改了同一个文件」的证据。
 *
 * 命名来自各家工具：
 * - Syncthing / 微力同步：`<原名>.sync-conflict-20261029-201500-ABCDEFG.md`
 * - Dropbox：`<原名> (conflicted copy 2026-10-29).md`
 * - 本地化过的工具：`<原名> (冲突副本).md`
 *
 * **为什么必须排除**：副本里的 `title:` 与原文件完全相同。放它进来就变成
 * 「两个文件、同一个 title」，后果是三处静默错误：
 *   1. 脑图上两个同名节点，人分不出哪个是哪个；
 *   2. 写操作靠 title 反推路径，永远只会写到主文件——副本改不到、也删不掉；
 *   3. 复习队列按 title 找节点且只取第一个，另一份永远复习不到。
 *
 * **只认明确标记，不猜**：像 `xxx 2.md`（浏览器重复下载会造）虽可疑，但也是合法
 * 节点名。宁可漏判也不能误伤——误判的代价是「用户的一个节点凭空消失」，
 * 比多显示一个异常文件严重得多。
 *
 * 冲突破坏性这么大，所以它不只被「跳过」，还会被单独收集进 [KnowledgeSnapshot.conflicts]，
 * 在页面上明确报出来，等人来合并（S7 冲突收件箱）。
 */
internal fun isConflictCopyName(name: String): Boolean {
    val lower = name.lowercase()
    return lower.contains(".sync-conflict-") ||
        lower.contains("(conflicted copy") ||
        lower.contains(" conflicted copy ") ||
        name.contains("(冲突副本")
}

/**
 * 同 title 的文件分组 —— **正常必须为空**。
 *
 * 为什么值得单独检测：写操作靠 title 反推路径（`titleToFilename(title)`），
 * 两个文件声明同一个 title 时，那个反推只能命中一个，另一个**永远改不到**。
 * 而冲突副本恰好就是这个形状（副本里的 `title:` 与原文件相同），
 * 所以这条检测是「冲突副本漏判」的第二道网——文件名规则变了也能抓到。
 *
 * 实测真实语料 537 个节点、537 个唯一 title，0 组重复，所以非空就是异常。
 */
internal fun groupDuplicateTitles(parsed: List<Pair<String, CondenseNode>>): Map<String, List<String>> =
    parsed.groupBy { it.second.title }
        .filterValues { it.size > 1 }
        .mapValues { (_, v) -> v.map { it.first }.sorted() }

object KnowledgeStore {

    /**
     * 节点目录。与 PC 端 `data/repos/<repo>/nodes` 同构，只是换根
     * （根由 [LibraryRoot] 决定：公共目录 or App 私有目录）。
     */
    fun nodesDir(context: Context): File = File(LibraryRoot.root(context), "nodes")

    /** `goals.json`。与 nodes 同级，`push-data.sh` 会一起推过来。 */
    fun goalsFile(context: Context): File = File(LibraryRoot.root(context), "goals.json")

    /**
     * 磁盘快照缓存（S181）。
     *
     * ## 为什么需要
     * 公共目录 `/sdcard/Documents/Condense` 上，**每个文件的 open 都可能被 MediaProvider
     * 拖住几百毫秒**。2026-12-06 实测：同一份 71 节点/296KB 的库，Mac 上内核读+解析 8ms，
     * 手机上「读 23s + 解析 7ms」——慢的全是读盘。而 MediaProvider 当时在烧 141% CPU
     * （verysync 在同步、它在扫描）。这不是 App 能修的系统问题，但 App 能**不重复付**。
     *
     * 每次进知识库页 / 回前台都会 reload，没缓存就是每次 20~30s。缓存之后：
     * 目录没变 → 读一份 169KB JSON、解码 ~100ms；变了才真解析一次。
     *
     * ## 判据为什么是「目录 mtime + 文件数」
     * 我们的写操作都是 `atomicWrite`（临时文件 + rename），同步工具也走 rename 落地，
     * 两种都会改**目录 mtime**；增删文件同样会改。只有「原地覆盖同名字节」不改 mtime，
     * 而这条路径在本项目里不存在（内核写盘只有 atomicWrite）。
     * 逐文件 stat 更严格，但 1037 次 stat 在同一个 FUSE 上本身就要几百毫秒到几秒，
     * 等于为了「更准」把要省的钱又花回去。
     */
    private fun cacheDir(context: Context): File = File(context.cacheDir, "snapshot")

    private fun cacheBase(context: Context, dir: File): File =
        File(cacheDir(context), dir.absolutePath.hashCode().toUInt().toString(16))

    /** 目录指纹：mtime + 条目数。拿不到目录就当 0（缓存必然失效，退回真解析）。 */
    private fun stampOf(dir: File): String =
        "${dir.lastModified()}:${dir.list()?.size ?: -1}"

    /** 扫描 + 解析 + 建索引。全部在 Default 线程，调用方（UI）只负责拿结果。 */
    /** goals.json 是可选输入：文件不存在不是错误。两条引擎路径共用这一份读法。 */
    private fun loadGoals(context: Context): GoalsFile = runCatching {
        val gf = goalsFile(context)
        if (gf.isFile) parseGoals(gf.readText()) else GoalsFile.EMPTY
    }.getOrDefault(GoalsFile.EMPTY)

    /**
     * 读整库。**只有内核一条路**（S12-6 之后没有 Kotlin 解析器可回落）。
     *
     * 内核读不出来时返回一份空快照 + 一条 LoadError，界面必须把它显示出来：
     * 白屏和「库里真的没有节点」长得一模一样，而这两件事的处置完全不同。
     */
    suspend fun load(context: Context): KnowledgeSnapshot = withContext(Dispatchers.Default) {
        val dir = nodesDir(context)
        val stamp = stampOf(dir)
        val base = cacheBase(context, dir)
        val cacheJson = File(base.parentFile, base.name + ".json")
        val cacheStamp = File(base.parentFile, base.name + ".stamp")

        // ── 先试缓存（S181）：目录没变就直接解码，不读盘、不过 JNI ──
        if (cacheJson.isFile && cacheStamp.isFile &&
            runCatching { cacheStamp.readText().trim() }.getOrNull() == stamp
        ) {
            val raw = runCatching { cacheJson.readText() }.getOrNull()
            if (raw != null) {
                val t0 = System.currentTimeMillis()
                CoreSnapshot.decode(raw, totalMs = 0)?.let { r ->
                    return@withContext snapshotOf(
                        dir, r, loadGoals(context), cached = true,
                        parseMs = System.currentTimeMillis() - t0,
                    )
                }
            }
            // 缓存坏了（半截 JSON / 手改过）：删掉，老老实实重解析
            runCatching { cacheJson.delete() }
            runCatching { cacheStamp.delete() }
        }

        val r = CoreSnapshot.load(dir)
            ?: return@withContext KnowledgeSnapshot.EMPTY.copy(
                root = dir,
                goals = loadGoals(context),
                errors = listOf(
                    LoadError(
                        file = "",
                        message = CoreBridge.loadError?.let { "内核未加载：$it" }
                            ?: "内核读不出这个库（目录：${dir.absolutePath}）",
                    ),
                ),
            )
        val snap = snapshotOf(dir, r, loadGoals(context), cached = false, parseMs = r.totalMs)
        // 写缓存：只写成功解析出来的整库快照。失败/空库不写，免得把一次坏读固化下来
        if (snap.errors.isEmpty() && snap.nodes.isNotEmpty()) {
            runCatching {
                cacheJson.parentFile?.mkdirs()
                val tmp = File(cacheJson.parentFile, cacheJson.name + ".tmp")
                tmp.writeText(r.raw)
                if (!tmp.renameTo(cacheJson)) {
                    cacheJson.writeText(r.raw)
                    tmp.delete()
                }
                cacheStamp.writeText(stamp)
            }
        }
        snap
    }

    private fun snapshotOf(
        dir: File,
        r: CoreSnapshot.Result,
        goals: GoalsFile,
        cached: Boolean,
        parseMs: Long,
    ): KnowledgeSnapshot = KnowledgeSnapshot(
        root = dir,
        nodes = r.nodes.sortedBy { it.title },
        errors = r.errors,
        fileCount = r.files.size,
        scanMs = 0,
        parseMs = parseMs,
        parseNativeMs = r.nativeMs,
        parseCoreMs = r.coreMs,
        parseCoreReadMs = r.coreReadMs,
        parseCoreParseMs = r.coreParseMs,
        cached = cached,
        skippedJunk = r.skippedJunk,
        conflicts = r.conflicts,
        duplicateTitles = r.duplicates,
        goals = goals,
        // 内核不返回原文（JSON 会翻倍）：同步基线改为直接读盘，见 Baseline.refreshFromDir
        texts = emptyMap(),
        files = r.files.map { File(dir, it) },
    )
}
