package com.qql2.condense.data

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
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
     * 默认库的目录名（S24）。
     *
     * 从「默认库 = 根目录本身」改成「默认库 = repos/default」：**所有库都平行**。
     * 之前默认库躺在根上、其它库在 repos/ 下一层，看目录像两套东西；
     * 更实际的问题是「切库时要记得 some file 在根还是在库内」——两处都可能。
     * 现在规则只有一条：库就是 repos 下的一个目录，根只装 repos。
     */
    const val DEFAULT_NAME = "default"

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
    fun reposDir(base: File): File = File(base, "repos")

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
    fun libraries(context: Context): List<Library> {
        val base = base(context)
        val def = defaultRoot(base)
        val out = mutableListOf<Library>()
        if (File(def, "nodes").isDirectory) out += Library("默认", def)
        reposDir(base).listFiles()
            ?.filter { it.isDirectory && it.name != DEFAULT_NAME && File(it, "nodes").isDirectory }
            ?.sortedBy { it.name }
            ?.forEach { out += Library(it.name, it) }
        if (out.isEmpty()) {
            // 老布局还在（迁移没跑成）：把它当作「默认」列出来，不然切换器是空的
            out += if (File(base, "nodes").isDirectory) Library("默认", base) else Library("默认", def)
        }
        return out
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
    fun create(context: Context, rawName: String): File {
        val name = rawName.trim()
        require(name.isNotEmpty()) { "名字不能为空" }
        require(name.length <= 32) { "名字最多 32 个字" }
        require(name.all { it.isLetterOrDigit() || it == '-' || it == '_' }) {
            "名字只能用字母、数字、汉字、- 和 _"
        }
        val base = base(context)
        val root = File(reposDir(base), name)
        require(name != DEFAULT_NAME || !root.exists()) { "「$DEFAULT_NAME」是默认库的保留名字" }
        require(!root.exists()) { "已经有叫「$name」的知识库了" }
        val nodes = File(root, "nodes")
        check(nodes.mkdirs()) { "建不了目录：${nodes.absolutePath}" }
        return root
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
     * 库名校验（S24）：建库与改名共用一份。
     *
     * 名字会拼进路径，所以这不是「好不好看」的问题：`..`、`/`、`.` 一律拒绝，
     * 只允许字母数字、汉字、`-`、`_`，长度 1~32。
     */
    fun validateName(raw: String): String {
        val name = raw.trim()
        require(name.isNotEmpty()) { "名字不能为空" }
        require(name.length <= 32) { "名字最多 32 个字" }
        require(name.all { it.isLetterOrDigit() || it == '-' || it == '_' }) {
            "名字只能用字母、数字、汉字、- 和 _"
        }
        return name
    }

    /**
     * 启动时把目录结构摆正（S24）：老布局 → 平行布局，并保证默认库目录存在。
     *
     * 调用方要在 IO 线程调（搬目录是磁盘操作）。返回一句可以给用户看的话，或 null。
     */
    fun ensureLayout(context: Context): String? {
        val base = base(context)
        val migration = migrateLegacyLayout(base)
        val repos = reposDir(base)
        val def = defaultRoot(base)
        // 只有在「一个库都没有」时才建默认库：用户如果把默认库改名成别的库，
        // 这里再造一个空的「默认」出来，会凭空多出一个空库。
        val anyLibrary = repos.listFiles()?.any { it.isDirectory && File(it, "nodes").isDirectory } == true
        if (!anyLibrary && !File(def, "nodes").isDirectory) File(def, "nodes").mkdirs()

        // 偏好里存的还是老位置（根目录本身）：改到新位置，否则每次都要走兜底
        val picked = AppPrefs.libraryPath(context)
        if (picked != null && File(picked) == base && File(def, "nodes").isDirectory) {
            AppPrefs.setLibraryPath(context, def.absolutePath)
        }
        return migration.message
    }

    /**
     * 给知识库改名（S24）：**改的是目录名**，不是显示名。
     *
     * 为什么必须改目录：库的身份就是目录，显示名和目录名分家之后，
     * 同步到 PC、换台手机、手动进目录看——三处会各说各话。
     *
     * 当前库改了名，偏好里的绝对路径也跟着改，否则下次启动找不到、静默回落。
     */
    fun rename(context: Context, library: File, rawNewName: String): File {
        val name = validateName(rawNewName)
        val parent = library.parentFile ?: throw IllegalStateException("库目录异常：${library.absolutePath}")
        val target = File(parent, name)
        require(library.absolutePath != target.absolutePath) { "名字没变" }
        require(!target.exists()) { "已经有叫「$name」的知识库了" }
        require(library.renameTo(target)) { "改名失败（目录可能被占用，或者没有权限）" }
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
    migrateRoots(LibraryRoot.privateRoot(context), LibraryRoot.publicRoot())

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

/** 目录结构整理的结果。 */
data class LayoutMigration(
    /** 被搬进 `repos/default` 的条目名（nodes / raw / quiz / backup / goals.json …） */
    val moved: List<String> = emptyList(),
    /** 没有需要整理的（全新安装，或已经整理过） */
    val skipped: Boolean = false,
    val failed: String? = null,
) {
    val message: String?
        get() = when {
            failed != null -> "整理库结构失败：$failed（数据仍在原处，功能不受影响）"
            moved.isNotEmpty() -> "已把默认库整理进 repos/default（${moved.joinToString("、")}）"
            else -> null
        }
}

/**
 * 老布局 → 平行布局（S24）的纯逻辑，不碰 Context，JVM 单测直接拿临时目录验。
 *
 * 老布局：`<base>/nodes`（默认库）+ `<base>/repos/<name>/nodes`（其它库）
 * 新布局：`<base>/repos/default/nodes` + `<base>/repos/<name>/nodes`
 *
 * 四条纪律，和 S6 的迁移一致：
 * 1. **幂等**：目标已存在就跳过，不会搬第二次、不会覆盖。
 * 2. **要么全成，要么全退**：任何一个条目搬不动，把已搬的搬回去，老布局保持可用。
 * 3. **搬完要对数**：节点数前后必须相等，否则回滚——「文件少了一半」是这类操作
 *    最不可接受的失败形态，而它偏偏不会报错。
 * 4. 目标位置已有同名条目时不覆盖：那是用户/同步放进去的新数据，宁可少搬一个。
 */
fun migrateLegacyLayout(base: File): LayoutMigration {
    val legacyNodes = File(base, "nodes")
    if (!legacyNodes.isDirectory) return LayoutMigration(skipped = true)
    val target = File(File(base, "repos"), LibraryRoot.DEFAULT_NAME)
    if (File(target, "nodes").isDirectory) {
        // 上一次可能只复制没删源：/sdcard（FUSE）上目录 rename 会退化成「复制」，
        // 而 deleteRecursively 失败时不抛异常——结果是两份一模一样的数据躺着，
        // 同步会把它们都传上去。这里认「文件名集合完全一致」才删旧的那份，
        // 有任何不同就当它是有意义的旧数据，一律不动。
        // 判定用「每个老文件在新位置都有同名同大小的副本」，而不是「文件名集合完全相等」：
        // 上一次的删除可能删到一半就失败（实测 560 个删掉 42 个就停了），
        // 死守相等会把这种半吊子残留永远留在那儿。
        val legacyFiles = legacyNodes.listFiles()?.filter { isNodeFileName(it.name) }.orEmpty()
        val targetFiles = File(target, "nodes").listFiles()
            ?.filter { isNodeFileName(it.name) }
            ?.associateBy { it.name }
            .orEmpty()
        // 判定标准：老文件在新位置都有同名副本，且**副本不比老的旧**。
        // 老目录是「迁移时复制到一半」留下的残件；新位置才是 App 之后一直在写的地方
        // （实测有一个文件新位置比老的少 1 字节——那是之后被规范化写回过）。
        // 反过来，如果老文件更新（用户/同步往旧目录里放过东西），就一律不动。
        val allCovered = legacyFiles.isNotEmpty() &&
            legacyFiles.all { f ->
                val t = targetFiles[f.name]
                t != null && t.lastModified() >= f.lastModified()
            }
        if (allCovered) {
            // 先删文件再删目录：FUSE 上 deleteRecursively 遇到一个失败就整体停下了，
            // 自己循环能跳过失败项、把能删的都删掉
            legacyFiles.forEach { runCatching { it.delete() } }
            runCatching { legacyNodes.delete() }
            return LayoutMigration(moved = listOf("清理旧副本"))
        }
        return LayoutMigration(skipped = true)
    }

    val before = legacyNodes.list()?.count { isNodeFileName(it) } ?: 0
    if (!target.isDirectory && !target.mkdirs()) {
        return LayoutMigration(failed = "建不了目录 ${target.absolutePath}")
    }

    val items = listOf("nodes", "raw", "quiz", "backup", "goals.json", "proposals.json")
    val moved = mutableListOf<String>()
    for (name in items) {
        val from = File(base, name)
        if (!from.exists()) continue
        val to = File(target, name)
        if (to.exists()) continue
        // 先试 rename；FUSE 上 rename 目录会「假装成功但其实是复制」，所以统一再确认
        // 源是否真的消失。没消失就走「复制 + 删源 + 再确认」。
        var ok = from.renameTo(to) && !from.exists()
        if (!ok) {
            // copyRecursively / deleteRecursively 失败时返回 false 而不是抛异常，
            // 只包 runCatching 会把「复制失败」当成功——第一次迁移就是这么留下
            // 443 个残件的（其中还有一个 0 字节的文件）。
            val copied = runCatching {
                if (to.exists()) false else from.copyRecursively(to, overwrite = false)
            }.getOrDefault(false)
            val deleted = if (copied) {
                runCatching { from.deleteRecursively() }.getOrDefault(false)
            } else {
                false
            }
            ok = copied && deleted && !from.exists()
        }
        if (!ok) {
            rollbackLayout(target, base, moved)
            return LayoutMigration(failed = "搬不动 $name")
        }
        moved += name
    }

    val after = File(target, "nodes").list()?.count { isNodeFileName(it) } ?: 0
    if (after != before) {
        rollbackLayout(target, base, moved)
        return LayoutMigration(failed = "节点数对不上（$before → $after），已退回原处")
    }
    return LayoutMigration(moved = moved)
}

private fun rollbackLayout(target: File, base: File, moved: List<String>) {
    for (name in moved.asReversed()) {
        runCatching { File(target, name).renameTo(File(base, name)) }
    }
}
