package com.qql2.condense.data

import android.content.Context
import java.io.File

/**
 * 冲突副本的门面（S12-6）。
 *
 * 一个冲突副本 = 「同一个节点两边都改过，同步工具把其中一边另存了一份」。
 * 处理它的顺序不能反：
 *
 * 1. **先分析**（内核读三方，算出能不能自动合、哪几处要人定）；
 * 2. **人做决定**（界面逐条选；能自动合时也要人点一下确认，不是静默改他的文件）；
 * 3. **写回主文件**（内核原子写 + 写前备份）；
 * 4. **归档副本**（移到 `backup/`，不删——合错了还能找回）。
 *
 * 第 3 步和第 4 步的顺序在内核里是刻意的：**先写成功，再动副本**。反过来的话，
 * 写主文件失败时副本已经被移走，等于把对方那一版藏起来了——用户连手工合的机会都没有。
 *
 * **算法一行都不在这里**：三路合并、冲突识别、状态取高、归档命名全在
 * `core/src/merge.rs` / `sync_merge.rs`。这里只剩「界面要用的类型」和「一次调用的转接」。
 * 类型留前端、算法在内核，是因为类型是界面与数据的约定，而怎么算只该有一份。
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
        /**
         * 同一节点下内容已被这次合并覆盖、并已一并归档的其他副本文件名。
         *
         * 同步器一轮冲突常给同一节点留两份副本（新副本 = 旧副本 + 后来补的别名）。
         * 界面据此把它们从待办列表里拿掉，别让同一份修复再出现一次。
         */
        val absorbed: List<String> = emptyList(),
    )

    /** 读一个冲突副本、算出合并方案。失败抛异常——冲突处理不能猜。 */
    fun analyze(context: Context, nodesDir: File, conflictName: String): Pending =
        CoreOps.conflictAnalyze(nodesDir, Baseline.dir(context), conflictName)

    /**
     * 批量分析。**坏掉的副本单独报出来，不拖垮其他**——一批里有一个格式坏了，
     * 不该让人连能处理的也处理不了。
     */
    fun analyzeAll(
        context: Context,
        nodesDir: File,
        conflictNames: List<String>,
    ): Pair<List<Pending>, List<Pair<String, String>>> {
        val ok = mutableListOf<Pending>()
        val bad = mutableListOf<Pair<String, String>>()
        for (name in conflictNames) {
            try {
                ok += analyze(context, nodesDir, name)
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
     * 不覆盖就被内核拒绝——少一处就是替用户做了决定，而他可能正想留对方那一版。
     */
    fun resolve(
        context: Context,
        nodesDir: File,
        pending: Pending,
        decisions: Map<String, Boolean>,
    ): Outcome = CoreOps.conflictApply(
        nodesDir,
        Baseline.dir(context),
        FsUtil.backupDir(nodesDir),
        pending.conflictName,
        decisions,
    )
}
