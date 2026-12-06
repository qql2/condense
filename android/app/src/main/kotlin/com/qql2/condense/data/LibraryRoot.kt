package com.qql2.condense.data

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import com.qql2.condense.core.CoreBridge
import java.io.File

/**
 * 知识库根目录在哪 —— 一个会随「有没有公共存储权限」变的决定。
 *
 * **为什么必须搬家**：APP 私有目录 `/data/user/0/<包名>/files/` 从 Android 11 起，
 * 其他应用连看都看不到。微力同步 / Syncthing 要同步这批文件，就得放在它们能读到的地方，
 * 也就是公共目录。Obsidian 在 Android 上要求「选择文件夹授权」是同一个原因。
 *
 * **为什么带回退**：权限是用户手动去系统设置里开的（[MANAGE_EXTERNAL_STORAGE] 没有
 * 弹窗申请这一说）。没开就觉得 App 不能用，是设计错误——所以没权限时一律走旧的私有目录，
 * 行为与 S6 完全一致，零变化。给了权限才切到公共目录。
 *
 * 这个回退还承担另一件事：**迁移是可逆的**。切过去之后旧目录不删（见 [migrate]），
 * 用户随时能把权限关掉退回来，数据一份不少。
 *
 * **Android 11 以下不支持公共目录**：8.0~10 写公共目录要走另一套权限
 * （`WRITE_EXTERNAL_STORAGE` + Android 10 的 `requestLegacyExternalStorage`，
 * 而后者在 targetSdk 36 上直接失效）。为一个过渡版本维护两套 IO 不划算，
 * 所以低版本明确「同步不可用」，界面会说清楚，而不是让用户开了权限发现没反应。
 */
object LibraryRoot {

    /** 公共目录下的子目录名。微力同步那边也指向这个。 */
    const val DIR_NAME = "Condense"

    /**
     * 默认库的目录名。**这是内核常量的镜像**（`core::repo_layout::DEFAULT_REPO`）。
     *
     * 真正的规则住内核：列库、迁移、改名、名字校验都走 `condense::repo_layout`，
     * 手机端只负责「base 在哪」（公共目录还是私有目录）和「用户选了哪个库」。
     * Kotlin 这边留这两个常量只是为了拼路径时不必每次过 JNI；`ensureLayout`
     * 跑完会把真实路径写回偏好，真出现偏差也不会用错目录。
     */
    const val DEFAULT_NAME = "default"

    /** 所有库的容器目录名（镜像 `core::repo_layout::REPOS_DIR`）。 */
    const val REPOS_DIR = "repos"

    /** 旧位置（App 私有）。没权限、或还没迁移时用它。 */
    fun privateRoot(context: Context): File = File(context.filesDir, "knowledge")

    /** 公共位置：`/sdcard/Documents/Condense`。 */
    fun publicRoot(): File = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
        DIR_NAME,
    )

    /** 这个系统版本是否**支持**公共目录（Android 11+）。 */
    fun supported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    /** 是否已经拿到「所有文件访问」权限。 */
    fun hasAccess(context: Context): Boolean =
        supported() && Environment.isExternalStorageManager()

    /**
     * 当前的根目录。有权限用公共的，否则用私有的；**再叠一层用户选的库**。
     *
     * 多库的布局：`Coronense 根/repos/<库名>/nodes`。和 PC 端 `data/repos/<repo>` 同构——
     * 手机和电脑看到的是同一套约定，不是为了手机另发明一套。
     *
     * 选的库失效（被删、同步还没下来）时**静默回落到根**：宁可让人看到默认库，
     * 也不能因为一个坏路径把整个知识库打开成空白（与 Tab 恢复同一条纪律）。
     */
    /** 当前存储根（有权限走公共目录，否则私有目录）。 */
    fun base(context: Context): File = if (hasAccess(context)) publicRoot() else privateRoot(context)

    /** 所有知识库的容器：`<base>/repos`。 */
    fun reposDir(base: File): File = File(base, REPOS_DIR)

    /** 默认库：`<base>/repos/default`。 */
    fun defaultRoot(base: File): File = File(reposDir(base), DEFAULT_NAME)

    fun root(context: Context): File {
        val base = base(context)
        val picked = AppPrefs.libraryPath(context)?.let { File(it) }
        if (picked != null && picked.isDirectory && File(picked, "nodes").isDirectory) return picked
        val def = defaultRoot(base)
        if (File(def, "nodes").isDirectory) return def
        // 兜底一：还没迁移的老布局还在（迁移失败/还没跑）。宁可先用老位置，
        // 也不能让整个知识库打开成空白——这条纪律从 S6 起没变过。
        if (File(base, "nodes").isDirectory) return base
        // 兜底二：全新安装。调用方（ensureLayout）会把它建出来。
        return def
    }

    /** 一个可切换的知识库。 */
    data class Library(val label: String, val root: File)

    /**
     * 可切换的库 = 根本身（标签「默认」）+ `repos/<name>` 下带 `nodes/` 的目录。
     * 只认带 `nodes/` 的：一个空目录不是知识库，列出来只会让人点进去看到空白。
     */
    @kotlinx.serialization.Serializable
    private data class RepoDto(val name: String = "", val root: String = "", val isDefault: Boolean = false)

    @kotlinx.serialization.Serializable
    private data class ListReply(val ok: Boolean = false, val repos: List<RepoDto> = emptyList())

    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; isLenient = true }

    /**
     * 可切换的库 —— **问内核要**（`core::repo_layout::list`）。
     *
     * 什么叫「一个库」（repos 下带 nodes/ 的目录）只有一处定义；
     * 手机端不再自己 listFiles 过滤一遍。
     */
    fun libraries(context: Context): List<Library> {
        val base = base(context)
        val raw = runCatching {
            CoreBridge.op(
                base.absolutePath,
                "library_list",
                "{\"base\":\"${esc(base.absolutePath)}\"}",
            )
        }.getOrNull()
        val reply = raw?.takeIf { !it.startsWith("ERR:") }?.let {
            runCatching { json.decodeFromString<ListReply>(it) }.getOrNull()
        }
        val fromCore = reply?.repos.orEmpty().map { Library(if (it.isDefault) "默认" else it.name, File(it.root)) }
        if (fromCore.isNotEmpty()) return fromCore
        // 内核没回应/还没库：给一个可用的默认，别让切换器空着
        val def = defaultRoot(base)
        return listOf(if (File(base, "nodes").isDirectory) Library("默认", base) else Library("默认", def))
    }

    /**
     * 在 `repos/` 下新建一个知识库，返回它的根目录；名字不合法或已存在则抛。
     *
     * 与 Web 端 `/api/repos/create` 同一个落点（`<base>/repos/<name>/nodes`）——
     * 手机建出来的库，插上同步之后 PC 端的仓库列表里就能看见，反过来也一样。
     *
     * **名字必须净化**：它会拼进路径。只允许字母数字、汉字、`-`、`_`，长度 1~32；
     * `..`、`/`、`.` 一律拒绝——这是路径穿越，不是「名字不好看」。
     */
    @kotlinx.serialization.Serializable
    private data class PathReply(val ok: Boolean = false, val root: String = "")

    fun create(context: Context, rawName: String): File {
        val base = base(context)
        val args = "{\"base\":\"${esc(base.absolutePath)}\",\"name\":\"${esc(rawName)}\"}"
        val raw = CoreBridge.op(base.absolutePath, "library_create", args)
            ?: throw IllegalStateException("内核没回应（建库）")
        if (raw.startsWith("ERR:")) throw IllegalStateException(raw.removePrefix("ERR:"))
        val r = json.decodeFromString<PathReply>(raw)
        // 内核只保证 nodes/（S38）：raw / out 要在手机这一侧补齐，
        // 否则「新建库 → 收第一篇材料」会撞上 op 入口的「目录不存在」。
        Materials.ensureDirsFor(context, File(r.root))
        return File(r.root)
    }

    private fun esc(s: String): String = buildString {
        s.forEach {
            when (it) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(it)
            }
        }
    }

    /**
     * 私有目录里还有多少个节点 —— 迁移前给用户一句准确的数，而不是「正在处理」。
     *
     * **必须拼上 `nodes/` 这一级**：根目录下还躺着 `goals.json` 和 `nodes` 目录本身，
     * 拿根去数会得到 0。这个错我犯了两次（迁移的第一版和这里），所以布局只在这里
     * 拼一次（[nodesIn]），并补了 `私有根下的节点在 nodes 子目录里` 回归测试盯着。
     */
    fun privateNodeCount(context: Context): Int =
        nodesIn(privateRoot(context)).list()?.count { isNodeFileName(it) } ?: 0

    /**
     * 启动时把目录结构摆正：**规则在内核**（`condense::repo_layout::migrate_legacy`）。
     *
     * 手机端只做两件本地的事：算出 base（公共/私有目录）、把用户选的库路径写回偏好。
     * 迁移本身（幂等、全成或全退、对数、不覆盖）和 PC 端是同一份代码。
     *
     * 调用方要在 IO 线程调。返回一句可以给用户看的话，或 null。
     */
    fun ensureLayout(context: Context): String? {
        val base = base(context)
        val raw = runCatching {
            CoreBridge.op(base.absolutePath, "library_ensure", "{\"base\":\"${esc(base.absolutePath)}\"}")
        }.getOrNull()
        if (raw != null && raw.startsWith("ERR:")) {
            return "整理库结构失败：${raw.removePrefix("ERR:")}（数据仍在原处，功能不受影响）"
        }
        val reply: EnsureReply? = raw?.takeIf { it.isNotBlank() }?.let {
            runCatching { json.decodeFromString<EnsureReply>(it) }.getOrNull()
        }

        // 库里全是 .md，不是媒体：给整棵树放一个 .nomedia（S181）。
        //
        // MediaProvider 会持续扫描 Documents 下的文件，实测它常驻 100%+ CPU
        // （934 分钟累计），而它一忙，**每次 open 一个 .md 都要等几百毫秒**——
        // 71 个文件的快照读盘从 8ms 变成 23s。.nomedia 让这张子树从媒体索引里退出，
        // 文件管理器照旧能看，同步工具也不受影响（它按路径读写，不看媒体库）。
        runCatching {
            if (hasAccess(context)) {
                val marker = File(publicRoot(), ".nomedia")
                if (!marker.exists()) marker.writeText("")
            }
        }

        // 偏好里存的还是老位置（根目录本身）：改到新位置，否则每次都要走兜底
        val picked = AppPrefs.libraryPath(context)
        if (picked != null && File(picked) == base) {
            val def = defaultRoot(base)
            if (File(def, "nodes").isDirectory) AppPrefs.setLibraryPath(context, def.absolutePath)
        }

        return when {
            reply == null -> null
            reply.moved.isNotBlank() -> "已把默认库整理进 repos/default（${reply.moved.replace(",", "、")}）"
            reply.cleaned -> "已清理上一次迁移留下的旧副本"
            else -> null
        }
    }

    @kotlinx.serialization.Serializable
    private data class EnsureReply(
        val ok: Boolean = false,
        val moved: String = "",
        val skipped: Boolean = false,
        val cleaned: Boolean = false,
    )

    /**
     * 给知识库改名：**改目录名**，规则与内核对齐（合法性、重名都在内核判）。
     */
    fun rename(context: Context, library: File, rawNewName: String): File {
        val base = base(context)
        val args = "{\"base\":\"${esc(base.absolutePath)}\",\"old\":\"${esc(library.name)}\"," +
            "\"new\":\"${esc(rawNewName)}\"}"
        val raw = CoreBridge.op(base.absolutePath, "library_rename", args)
            ?: throw IllegalStateException("内核没回应（改名）")
        if (raw.startsWith("ERR:")) throw IllegalStateException(raw.removePrefix("ERR:"))
        val r = json.decodeFromString<PathReply>(raw)
        val target = File(r.root)
        if (AppPrefs.libraryPath(context) == library.absolutePath) {
            AppPrefs.setLibraryPath(context, target.absolutePath)
        }
        return target
    }

    /** 去系统设置开权限。低版本没有这个页面，返回 false 让调用方换文案。 */
    fun openSettings(context: Context): Boolean {
        if (!supported()) return false
        val intent = android.content.Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent) }.isSuccess
    }
}

/** 迁移结果。`copied == 0` 且 `skipped == false` 表示「不需要迁移」。 */
data class MigrateResult(
    /** 复制过去的节点数 */
    val copied: Int,
    /** 私有目录本来就是空的（新装机）→ 没什么可搬 */
    val nothingToMove: Boolean = false,
    /** 公共目录已经有数据 → 不覆盖（可能是上一次已迁移，或用户在电脑上放的） */
    val alreadyThere: Boolean = false,
    /** 目标目录建不出来（权限给了但目录不可写） */
    val failed: String? = null,
)

/**
 * 根下的节点目录。**布局只在这里拼一次**——「少拼一级」这个错我犯过两次
 * （迁移第一版传了根当参数、`privateNodeCount` 数了根），两次都是静默返回 0 或
 * 「没有什么可搬」，不报错。所以路径组装收敛成一个函数，谁要 nodes 就调它。
 */
fun nodesIn(root: File): File = File(root, "nodes")

/**
 * 首次搬家的纯逻辑：根 → 根（内部各自拼 `nodes/` 和 `goals.json`）。
 *
 * 四条纪律：
 *
 * 1. **只复制，不删除**。手机上没有 git，删了就没了。旧目录留在原地当退路，
 *    用户确认无误后自己删。代价是磁盘上两份，1 MB 的事。
 * 2. **目标非空就不动**。公共目录里已经有 .md，说明已经在用了（或用户在电脑上放的），
 *    这时再搬就是覆盖。
 * 3. **跳过同步残留**。`._` 元数据和冲突副本不该搬过去——冲突副本搬过去等于把
 *    「一份没合并的旧版本」当成新数据塞进新库。
 * 4. **单文件失败不中断，但要计数**。搬一半就停更难收拾；返回失败数让人知道有问题。
 */
fun migratePrivateToPublic(context: Context): MigrateResult =
    migrateRoots(
        LibraryRoot.privateRoot(context),
        // 平行布局之后，公共目录那边的落点是**默认库**，不再是根上
        LibraryRoot.defaultRoot(LibraryRoot.publicRoot()),
    )

/**
 * [migratePrivateToPublic] 的实现，不碰 Context，便于 JVM 单测用真实目录布局去验
 * （「根目录下有个 nodes 子目录，节点在它里面」+ 根目录下有 goals.json）——
 * 这正是两次踩坑的形状。
 *
 * 注：这段注释里不能写「nodes 斜杠星号 md」那种通配写法，Kotlin 的块注释可以嵌套，
 * 那个斜杠星号会开一个永远不闭合的注释，编译器报在文件最后一行（第三次踩了）。
 */
fun migrateRoots(fromRoot: File, toRoot: File): MigrateResult = migrateNodes(
    fromNodes = nodesIn(fromRoot),
    toNodes = nodesIn(toRoot),
    goalsFrom = File(fromRoot, "goals.json"),
    goalsTo = File(toRoot, "goals.json"),
)

/** [migratePrivateToPublic] 的实现，不碰 Context，便于 JVM 单测直接验。 */
fun migrateNodes(
    fromNodes: File,
    toNodes: File,
    goalsFrom: File? = null,
    goalsTo: File? = null,
): MigrateResult {
    val src = fromNodes.list()
        ?.filter { isNodeFileName(it) }
        ?.sorted()
        ?: emptyList()
    if (src.isEmpty()) return MigrateResult(copied = 0, nothingToMove = true)

    val existing = toNodes.list()?.count { isNodeFileName(it) } ?: 0
    if (existing > 0) return MigrateResult(copied = 0, alreadyThere = true)

    if (!toNodes.isDirectory && !toNodes.mkdirs()) {
        return MigrateResult(copied = 0, failed = "建不了目录：${toNodes.absolutePath}")
    }

    var ok = 0
    val failed = java.util.Collections.synchronizedList(mutableListOf<String>())
    // 并行复制。实测模拟器上写 `/sdcard` 是 **0.5 秒/文件**（私有目录 20 个只要 0.02 秒），
    // 单线程搬 537 个要四分半。FUSE 层的开销是「等待」不是「算」，所以并行能重叠——
    // 6 线程压到一分钟内。真机没这么慢，但一次性的迁移也没有理由串行。
    val threads = minOf(6, maxOf(1, src.size))
    val pool = java.util.concurrent.Executors.newFixedThreadPool(threads)
    try {
        val futures = src.map { name ->
            pool.submit(
                java.util.concurrent.Callable {
                    try {
                        File(fromNodes, name).copyTo(File(toNodes, name), overwrite = false)
                        true
                    } catch (e: Exception) {
                        // 目标已存在（overwrite=false 会抛）算成功——内容已在，目的是「那边有」
                        if (File(toNodes, name).isFile) {
                            true
                        } else {
                            failed.add("$name: ${e.message}")
                            false
                        }
                    }
                },
            )
        }
        ok = futures.count { it.get() }
    } finally {
        pool.shutdown()
    }

    // goals.json 一起搬：它是目标模式的地基，不搬过去就等于丢了目标
    if (goalsFrom != null && goalsTo != null && goalsFrom.isFile) {
        goalsTo.parentFile?.mkdirs()
        runCatching { goalsFrom.copyTo(goalsTo, overwrite = false) }
    }

    return MigrateResult(
        copied = ok,
        failed = failed.takeIf { it.isNotEmpty() }?.joinToString("；"),
    )
}
