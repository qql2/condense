package com.qql2.condense.data

import android.content.Context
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
private data class ParsedFile(val name: String, val text: String, val node: CondenseNode)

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

    /** 扫描 + 解析 + 建索引。全部在 Default 线程，调用方（UI）只负责拿结果。 */
    /** goals.json 是可选输入：文件不存在不是错误。两条引擎路径共用这一份读法。 */
    private fun loadGoals(context: Context): GoalsFile = runCatching {
        val gf = goalsFile(context)
        if (gf.isFile) parseGoals(gf.readText()) else GoalsFile.EMPTY
    }.getOrDefault(GoalsFile.EMPTY)

    /**
     * @param forceEngine 只为对账用：传 "kotlin" 就能在内核引擎开启时仍拿到 Kotlin 的结果。
     *   **业务代码不要传**——两条路径并存正是迁移期要付的债，别让它扩散。
     */
    suspend fun load(context: Context, forceEngine: String? = null): KnowledgeSnapshot = withContext(Dispatchers.Default) {
        val dir = nodesDir(context)

        // 引擎开关（S12-4）：rust = 走内核的整库快照；失败/未启用则落回 Kotlin。
        // **落回是静默的但可观测**：手感页的「内核」那一行会显示失败原因。
        val engine = forceEngine ?: AppPrefs.coreEngine(context)
        if (engine == "rust") {
            CoreSnapshot.load(dir)?.let { r ->
                return@withContext KnowledgeSnapshot(
                    root = dir,
                    nodes = r.nodes.sortedBy { it.title },
                    errors = r.errors,
                    fileCount = r.files.size,
                    scanMs = 0,
                    parseMs = r.totalMs,
                    skippedJunk = r.skippedJunk,
                    conflicts = r.conflicts,
                    duplicateTitles = r.duplicates,
                    goals = loadGoals(context),
                    // 内核不返回原文（JSON 会翻倍）：同步基线改为直接读盘，见 Baseline.refreshFromDir
                    texts = emptyMap(),
                    files = r.files.map { File(dir, it) },
                )
            }
        }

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
        // 冲突副本单独收集。它不是「垃圾」，是「等人合并的第二份版本」，
        // 所以既不静默丢弃，也不当节点——在页面上单独报，进收件箱处理。
        val conflicts = names
            .filter { it.endsWith(".md") && isConflictCopyName(it) }
            .sorted()
        val scanMs = System.currentTimeMillis() - scanStart

        // 目标是可选输入：没有这个文件不是错误（真机上用户可能就不建目标）
        val goals = loadGoals(context)

        if (files.isEmpty()) {
            return@withContext KnowledgeSnapshot.EMPTY.copy(
                root = dir,
                scanMs = scanMs,
                skippedJunk = skipped,
                conflicts = conflicts,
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
                    val ok = ArrayList<ParsedFile>(chunk.size)
                    val bad = ArrayList<LoadError>()
                    for (f in chunk) {
                        try {
                            // 原文留下来给基线用（已经读了，不额外付 IO）
                            val md = f.readText()
                            ok.add(ParsedFile(f.name, md, readNode(md)))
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
        val parsed = results.flatMap { it.first }
        val nodes = parsed.map { it.node }.sortedBy { it.title }
        val errors = results.flatMap { it.second }
        // title 重复：写操作靠 title 反推路径，同一个 title 两个文件时只能命中一个，
        // 另一个永远改不到。正常语料里这是 0（实测 537 个节点 0 组），所以非空即异常。
        val dupTitles = groupDuplicateTitles(parsed.map { it.name to it.node })
        val parseMs = System.currentTimeMillis() - parseStart

        KnowledgeSnapshot(
            root = dir,
            nodes = nodes,
            errors = errors,
            fileCount = files.size,
            scanMs = scanMs,
            parseMs = parseMs,
            skippedJunk = skipped,
            conflicts = conflicts,
            duplicateTitles = dupTitles,
            goals = goals,
            texts = parsed.associate { it.name to it.text },
            files = files,
        )
    }
}
