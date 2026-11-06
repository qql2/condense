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
 * 队列里的一格：节点 + **本次要过的条目白名单**（S75）。
 *
 * `allowed == null` = 不限（「全部」模式，整个节点的待复习条目都排）；
 * 非 null = 目标模式下只过这些条目（权重 >= 2 的那些）。
 *
 * 为什么要带白名单而不是只留节点：同一张卡里「要背的 3 句」和「垫底的 8 句」
 * 以前只能一起过——目标粒度下沉后，节点的**准入**和节点的**内容**是两把尺子。
 */
data class QueueEntry(val node: CondenseNode, val allowed: Set<String>?)

/**
 * 一个节点里**待复习**的条目（队列准入与卡片计数都按这个口径）。
 *
 * 待复习 = 到期（due <= today）或**未排期**（从没评过 = 新条目）；
 * 埋卡中（snooze 未过期）的不算——跳过就是今天先不复习它。
 *
 * `allowed` 非空时只保留白名单里的条目（S75 目标模式：核心+相关）。
 * **过滤放在最后**，不放进上面的判定里：snooze/到期是「这一天该不该复习」，
 * 白名单是「这次目标里要不要背它」——两件事分开，以后改一个不会误伤另一个。
 */
fun pendingItems(
    n: CondenseNode,
    today: String,
    now: LocalDateTime,
    allowed: Set<String>? = null,
): List<PendingItem> {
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
    return if (allowed == null) out else out.filter { it.id in allowed }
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
 * ## 目标模式（S75 改口径）
 *
 * `goal == null` → 不限目标：每个节点的**全部**待复习条目都排（白名单为 null）。
 *
 * `goal != null` → 目标模式，两把尺子：
 *  1. **准入**按条目：只有被标成 核心(3) / 相关(2) 的条目才进队列；
 *     「了解(1)」不进——那是「知道有这么回事」，不是这一轮要背的。
 *  2. **排序**按节点的派生档位（条目里的最高档）降序：3 → 2。
 *
 * 这条改动之前，一个节点只要在目标里（哪怕标的是「了解」）就会整节点进队列，
 * 而且节点里没标过的句子也跟着背——目标和调度器口径不一致，目标等于白设。
 *
 * 其余排序不变：新卡（有未排期条目）最前 → 最早到期升序（逾期自然排最前）→ 标题拼音。
 */
fun buildQueue(
    nodes: List<CondenseNode>,
    today: String,
    now: LocalDateTime,
    goal: com.qql2.condense.data.Goal? = null,
): List<QueueEntry> =
    nodes
        .filter {
            it.status == com.qql2.condense.data.NodeStatus.FORMAL ||
                it.status == com.qql2.condense.data.NodeStatus.YOURS
        }
        .mapNotNull { n ->
            // 白名单：目标里这个节点被标成 3/2 的条目。没有目标 = null（不限）
            val allowed: Set<String>? = goal?.items?.get(n.title)?.let { m ->
                m.filterValues { it >= 2 }.keys
            }
            // 目标里有这个节点、但一条 3/2 都没有（全是「了解」）→ 这次不进队
            if (goal != null && allowed.isNullOrEmpty()) return@mapNotNull null
            if (pendingItems(n, today, now, allowed).isEmpty()) return@mapNotNull null
            QueueEntry(n, allowed) to earliestDue(n)
        }
        // 排序键先算一次：权重（仅目标模式）/ newest / 最早到期（null 排最前）/ title（拼音序）
        .sortedWith(
            compareBy(
                { (e, _) -> -(goal?.nodes?.get(e.node.title) ?: 0) },
                { (_, k) -> !k.first }, // 新卡（isNew=true）排前面
                { (_, k) -> k.second ?: "" }, // 最早到期升序；null（新卡）按空串排最前
                { (e, _) -> TITLE_ORDER.getCollationKey(e.node.title) },
            ),
        )
        .map { it.first }
