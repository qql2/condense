package com.qql2.condense.data

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 冲突副本的处理：分析、合并、写回、归档。
 *
 * 一个冲突副本 = 「同一个节点两边都改过，同步工具把其中一边另存了一份」。
 * 处理它的顺序不能反：
 *
 * 1. **先分析**（读三方，算出能不能自动合、哪几处要人定）；
 * 2. **人做决定**（界面逐条选；能自动合时也要人点一下确认，不是静默改他的文件）；
 * 3. **写回主文件**（原子写 + 写前备份，复用 S5 的地基）；
 * 4. **归档副本**（移到 `backup/`，不删——合错了还能找回）。
 *
 * 第 3 步和第 4 步的顺序是刻意的：**先写成功，再动副本**。反过来的话，写主文件
 * 失败时副本已经被移走，等于把对方那一版藏起来了——用户连手工合的机会都没有。
 */
object ConflictResolver {

    /**
     * 一个冲突副本的分析结果。界面拿它渲染，人做完选择后再交给 [resolve]。
     */
    data class Pending(
        /** 冲突副本的文件名 */
        val conflictName: String,
        /** 对应的主文件（通常是 `<原名>`，去掉同步工具加的后缀） */
        val nodeName: String,
        val title: String,
        /** 有没有基线。没有就退化成两路合并（拿主文件当基线），宁可多留不丢 */
        val hasBase: Boolean,
        /** 主文件不存在（对方新增、本机还没有这个节点） */
        val mineMissing: Boolean,
        val mine: CondenseNode,
        val theirs: CondenseNode,
        val base: CondenseNode,
        val merge: MergeResult,
    ) {
        val conflicts: List<MergeConflict> get() = merge.conflicts
        val merged: CondenseNode get() = merge.merged
        /** 能不能一键合（没有需要人裁决的地方） */
        val clean: Boolean get() = merge.clean
    }

    /** 处理结果。 */
    data class Outcome(
        val nodeName: String,
        /** 写进去的节点（界面上可以直接打开它） */
        val written: CondenseNode,
        /** 归档后的副本路径（null = 没有副本可归档） */
        val archived: String?,
        /** 处理完后，这个节点还剩几个冲突副本 */
        val remaining: Int,
    )

    /**
     * 从冲突副本名反推主文件名。
     *
     * 三种命名都见过：
     * - Syncthing / 微力：`原名.md.sync-conflict-<日期>-<时间>-<设备ID>.md`
     *   （注意原名本身已经带 `.md`，截断后不用再补）
     * - Dropbox：`原名 (conflicted copy 2026-10-29).md`
     * - 本地化：`原名 (冲突副本).md`
     */
    fun baseNameOf(conflictName: String): String {
        val cut = when {
            conflictName.contains(".sync-conflict-") ->
                conflictName.substringBefore(".sync-conflict-")
            conflictName.contains("(conflicted copy") ->
                conflictName.substringBefore("(conflicted copy").trimEnd()
            conflictName.contains("(冲突副本") ->
                conflictName.substringBefore("(冲突副本").trimEnd()
            else -> conflictName.removeSuffix(".md")
        }
        return if (cut.endsWith(".md")) cut else "$cut.md"
    }

    /** 读一个冲突副本，算出合并方案。单个副本坏掉不抛——由 [analyzeAll] 过滤。 */
    fun analyze(context: Context, nodesDir: File, conflictName: String): Pending =
        analyze(nodesDir, Baseline.dir(context), conflictName)

    /** 同上，基线目录直接给 —— 便于 JVM 单测不依赖 Context。 */
    fun analyze(nodesDir: File, baselineDir: File, conflictName: String): Pending {
        val nodeName = baseNameOf(conflictName)
        val theirs = readNode(File(nodesDir, conflictName).readText())
        val mineFile = File(nodesDir, nodeName)
        val mineMissing = !mineFile.isFile
        val mine = if (mineMissing) emptyLike(theirs) else readNode(mineFile.readText())

        val baseText = Baseline.read(baselineDir, nodeName)
        val base = baseText?.let { runCatching { readNode(it) }.getOrNull() } ?: mine

        return Pending(
            conflictName = conflictName,
            nodeName = nodeName,
            title = theirs.title.ifBlank { mine.title },
            hasBase = baseText != null,
            mineMissing = mineMissing,
            mine = mine,
            theirs = theirs,
            base = base,
            merge = ThreeWayMerge.merge(base, mine, theirs),
        )
    }

    /**
     * 批量分析。**坏掉的副本单独报出来，不拖垮其他**——一批里有一个格式坏了，
     * 不该让人连能处理的也处理不了。
     */
    fun analyzeAll(
        context: Context,
        nodesDir: File,
        conflictNames: List<String>,
    ): Pair<List<Pending>, List<Pair<String, String>>> =
        analyzeAll(nodesDir, Baseline.dir(context), conflictNames)

    fun analyzeAll(
        nodesDir: File,
        baselineDir: File,
        conflictNames: List<String>,
    ): Pair<List<Pending>, List<Pair<String, String>>> {
        val ok = mutableListOf<Pending>()
        val bad = mutableListOf<Pair<String, String>>()
        for (name in conflictNames) {
            try {
                ok += analyze(nodesDir, baselineDir, name)
            } catch (e: Exception) {
                bad += name to (e.message ?: e.javaClass.simpleName)
            }
        }
        return ok to bad
    }

    /**
     * 按人的裁决合并并写回。
     *
     * [decisions] 必须覆盖 [Pending.conflicts] 里**每一处**（`id()` → 是否用对方那版）。
     * 不覆盖就直接拒绝——少一处就是替用户做了决定，而他可能正想留对方那一版。
     */
    fun resolve(
        context: Context,
        nodesDir: File,
        pending: Pending,
        decisions: Map<String, Boolean>,
    ): Outcome = resolve(nodesDir, Baseline.dir(context), pending, decisions)

    fun resolve(
        nodesDir: File,
        baselineDir: File,
        pending: Pending,
        decisions: Map<String, Boolean>,
    ): Outcome {
        val missing = pending.conflicts.filter { it.id() !in decisions }
        if (missing.isNotEmpty()) {
            throw NodeFileException(
                "还有 ${missing.size} 处没选（${missing.joinToString("、") { it.field }}）",
            )
        }

        return NodeWrite.locked {
            // 重新读一次主文件：分析到点「合并」之间可能隔了很久（人在看差异），
            // 期间同步工具可能又写了一版。用新的那版当 mine，裁决仍然有效
            // （裁决是按 field+key 记的，不依赖内容）。
            val mineFile = File(nodesDir, pending.nodeName)
            val mine = if (mineFile.isFile) {
                runCatching { readNode(mineFile.readText()) }.getOrDefault(pending.mine)
            } else {
                pending.mine
            }
            val result = ThreeWayMerge.merge(pending.base, mine, pending.theirs) { decisions[it.id()] == true }

            val text = writeNode(result.merged) // 先序列化：写坏了在落盘前抛
            if (mineFile.isFile) NodeWrite.backupFile(mineFile)
            NodeWrite.atomicWrite(mineFile, text, "conflict-merge")
            // 基线跟着走到新内容——否则下次冲突会拿一个过期的基线去合
            Baseline.put(baselineDir, pending.nodeName, text)

            val archived = archive(nodesDir, pending.conflictName)
            val remaining = (nodesDir.list() ?: emptyArray())
                .count { isConflictCopyName(it) && baseNameOf(it) == pending.nodeName }

            Outcome(
                nodeName = pending.nodeName,
                written = result.merged,
                archived = archived,
                remaining = remaining,
            )
        }
    }

    /**
     * 把冲突副本移进 `backup/`，**不删**。
     *
     * 为什么不留一份「已合并的副本」在 nodes/：它会一直被当成冲突报出来。
     * 为什么不直接删：合并是有损的（两边改了同一条陈述时只能留一个），
     * 而被丢掉的那一版只存在于这个副本里。手机没有 git，删了就真没了。
     */
    private fun archive(nodesDir: File, conflictName: String): String? {
        val src = File(nodesDir, conflictName)
        if (!src.isFile) return null
        val dir = NodeWrite.backupDir(nodesDir)
        if (!dir.isDirectory && !dir.mkdirs()) return null
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        var dst = File(dir, "$conflictName.$stamp.conflict")
        var n = 2
        while (dst.exists()) {
            dst = File(dir, "$conflictName.$stamp-$n.conflict")
            n++
        }
        return if (runCatching { src.renameTo(dst) }.getOrDefault(false) || runCatching {
                src.copyTo(dst, overwrite = false)
                src.delete()
                dst.exists()
            }.getOrDefault(false)
        ) {
            dst.absolutePath
        } else {
            null
        }
    }

    /** 主文件不存在时，造一个「什么都没有」的基线：合并结果就等于对方那一版。 */
    private fun emptyLike(theirs: CondenseNode): CondenseNode = CondenseNode(
        title = theirs.title,
        status = NodeStatus.parse("候选"),
        aliases = emptyList(),
        srs = Srs(),
        srsStmt = emptyMap(),
        srsEdge = emptyMap(),
        edges = emptyList(),
        built = emptyList(),
        statements = emptyList(),
        footnotes = emptyList(),
    )
}
