package com.qql2.condense.review

import com.qql2.condense.data.CondenseNode
import java.time.LocalDateTime

/**
 * 复习队列（纯函数，照抄 Web `Recall.jsx` 的口径，只做 due 模式）。
 *
 * 为什么口径必须照抄而不是重新设计：用户在电脑上复习到一半，手机上的队列
 * 必须是同一批卡、同一个顺序。两边口径一岔（比如手机把「埋卡中」也算进去），
 * 同一张卡就会出现「电脑说复习过了、手机又排出来」——这种不一致比功能缺失更伤。
 *
 * 手机第一版刻意不做的：degree 排序模式（D17 的另一种排序偏好，Web 端可切换）。
 * 先把一条路走通，偏好开关等真用起来再加。
 */

/** 一条待复习的条目。`due == null` = 从没评过 = 新卡。 */
data class PendingItem(val id: String, val due: String?, val isStatement: Boolean)

/**
 * 一个节点里**待复习**的条目（队列准入与卡片计数都按这个口径）。
 *
 * 待复习 = 到期（due <= today）或**未排期**（从没评过 = 新条目）；
 * 埋卡中（snooze 未过期）的不算——跳过就是今天先不复习它。
 */
fun pendingItems(n: CondenseNode, today: String, now: LocalDateTime): List<PendingItem> {
    val out = mutableListOf<PendingItem>()
    fun push(id: String, srs: com.qql2.condense.data.Srs?, isStatement: Boolean) {
        // 埋卡中：snooze 记的是到期时间点，没到就跳过
        val snooze = srs?.snooze
        if (snooze != null && runCatching { LocalDateTime.parse(snooze) }.getOrNull()?.isAfter(now) == true) return
        if (srs?.due == null || srs.due <= today) {
            out.add(PendingItem(id, srs?.due, isStatement))
        }
    }
    for (s in n.statements) push(s.footnoteId, n.srsStmt[s.footnoteId], true)
    for (e in n.edges) push(e.noteId, n.srsEdge[e.noteId], false)
    return out
}

/**
 * 排序用的最早到期日——**只看条目**，节点级 srs.due 不参与（D19：细颗粒是唯一调度）。
 *
 * 「新卡」的判定口径照 Web `earliestDue`：**有 due 的条目数 < 总条目数** = 还有没排过期的。
 * 不是「待复习里有 due 为空的」——一条从未评分的卡，它的待复习列表里只有未排期条目，
 * 按后者判就永远不是新卡，新卡会沉底（这正是第一版实现犯的错，测试抓出来的）。
 */
private fun earliestDue(n: CondenseNode): Pair<Boolean, String?> {
    val dues = n.statements.mapNotNull { n.srsStmt[it.footnoteId]?.due } +
        n.edges.mapNotNull { n.srsEdge[it.noteId]?.due }
    val total = n.statements.size + n.edges.size
    if (dues.size < total) return true to null // 还有没排过期的条目
    if (dues.isEmpty()) return false to null
    return false to dues.minOrNull()
}

/**
 * title 的末位排序键。**不能直接用 `String.compareTo`**：那是 UTF-16 码点序，
 * 「乙」(U+4E59) 会排在「甲」(U+7532) 前面；Web 用的 `localeCompare` 是拼音序，
 * 甲在乙前。两边口径差这一处，同一批卡在电脑和手机上的顺序就不一样。
 * Collator 取拼音序（zh），`getCollationKey` 预计算排序键，比逐次 compare 快。
 */
private val TITLE_ORDER = java.text.Collator.getInstance(java.util.Locale.CHINESE)

/**
 * 复习队列：只排「正式/你的」（候选没过你的眼，不算数，core-design ③），
 * 且有待复习条目的节点。
 *
 * `goalWeights`：
 *  - `null`（默认）→ **不按目标过滤**，全部待复习节点入队；
 *  - 非 null → **只排目标内的节点**，且按权重降序（3 核心 → 2 相关 → 1 了解）优先。
 *
 * 为什么做成参数而不是直接按目标过滤：目标只是「此刻的意图」，用户可能就想通读一遍
 * 全部待复习内容。默认不过滤 = 不改变已有行为，要不要收敛由用户在队列页上决定。
 *
 * 排序：新卡（有未排期条目）最前 → 最早到期升序（逾期的自然排最前面）→ title。
 * 目标模式下权重插在最前面——「先背核心」是建目标的目的。
 */
fun buildQueue(
    nodes: List<CondenseNode>,
    today: String,
    now: LocalDateTime,
    goalWeights: Map<String, Int>? = null,
): List<CondenseNode> =
    nodes
        .filter {
            (it.status == com.qql2.condense.data.NodeStatus.FORMAL ||
                it.status == com.qql2.condense.data.NodeStatus.YOURS) &&
                pendingItems(it, today, now).isNotEmpty() &&
                (goalWeights == null || it.title in goalWeights)
        }
        // 排序键先算一次：权重（仅目标模式）/ newest / 最早到期（null 排最前）/ title（拼音序）
        .map { it to earliestDue(it) }
        .sortedWith(
            compareBy(
                { (n, _) -> -(goalWeights?.get(n.title) ?: 0) },
                { (_, k) -> !k.first }, // 新卡（isNew=true）排前面
                { (_, k) -> k.second ?: "" }, // 最早到期升序；null（新卡）按空串排最前
                { (n, _) -> TITLE_ORDER.getCollationKey(n.title) },
            ),
        )
        .map { it.first }
