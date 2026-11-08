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
 * `goal != null` → 目标模式：**只有被标进目标的条目才进队列**，
 * 节点里其它句子这一轮不过。（S75b 之前还有三档，核心/相关进、了解不进；
 * 现在只有「在/不在」，准入不变，排序不再分级。）
 *
 * 这条改动之前，一个节点只要在目标里就会整节点进队列，节点里没标过的句子也跟着背
 * ——目标和调度器口径不一致，目标等于白设。
 *
 * 其余排序不变：新卡（有未排期条目）最前 → 最早到期升序（逾期自然排最前）→ 标题拼音。
 */
/**
 * 复习队列的排序口径（S117）。
 *
 * 三种，对应三种「今天该先过什么」：
 * - [DUE]：**时间驱动**。逾期最久的先过，这是间隔重复的默认语义；
 * - [CORE]：**重要性驱动**。连接数（度数）越多越靠前——一个节点被越多条关系指着，
 *   它越是这张知识网的结构性节点，忘了它塌的是一整片；
 * - [QUICK]：**清空驱动**。待过条目少的节点先过，适合「先扫一遍，把零碎的清掉」。
 *
 * 为什么不是「按名称」：排序对复习没有意义，名字只在同分时做稳定兜底。
 */
enum class ReviewOrder(val wire: String, val label: String, val hint: String) {
    DUE("due", "到期", "逾期最久的先过"),
    CORE("core", "核心", "连接数越多越靠前"),
    QUICK("quick", "快清", "待过条目少的先过"),
    ;

    companion object {
        fun of(wire: String?): ReviewOrder = entries.firstOrNull { it.wire == wire } ?: DUE
    }
}

/**
 * 队列的一行排序键。**预先算好**再排：这三档共用同一批键，避免在比较器里反复查表。
 *
 * `titleKey` 用 [java.text.CollationKey] 而不是 String：中文按拼音排，不是按码点。
 */
data class QueueRank(
    /** 有新条目（从没评过）的节点排前面——新知识比复习更急。 */
    val isNew: Boolean,
    /** 最早到期日；null = 全是新条目。 */
    val due: String?,
    /** 连接数（入边 + 出边）。 */
    val degree: Int,
    /** 今天要过的条目数。 */
    val pending: Int,
    val titleKey: java.text.CollationKey,
)

/** 按给定口径排。同分时的兜底顺序固定：新 → 到期 → 标题，保证结果稳定可复现。 */
fun <T> orderByReviewRule(items: List<T>, order: ReviewOrder, rank: (T) -> QueueRank): List<T> {
    val tail: Comparator<T> = compareBy(
        { rank(it).isNew.not() },
        { rank(it).due ?: "" },
        { rank(it).titleKey },
    )
    val head: Comparator<T> = when (order) {
        ReviewOrder.DUE -> tail
        ReviewOrder.CORE -> compareByDescending<T> { rank(it).degree }.then(tail)
        ReviewOrder.QUICK -> compareBy<T> { rank(it).pending }.then(tail)
    }
    return items.sortedWith(head)
}

fun buildQueue(
    nodes: List<CondenseNode>,
    today: String,
    now: LocalDateTime,
    goal: com.qql2.condense.data.Goal? = null,
    /** 排序口径（S117）。默认仍是「到期」，与旧行为一致。 */
    order: ReviewOrder = ReviewOrder.DUE,
    /** title → 连接数。调用方算一次，别在这里 O(n²)。 */
    degree: Map<String, Int> = emptyMap(),
): List<QueueEntry> {
    val rows = nodes
        .filter {
            it.status == com.qql2.condense.data.NodeStatus.FORMAL ||
                it.status == com.qql2.condense.data.NodeStatus.YOURS
        }
        .mapNotNull { n ->
            // 白名单：目标里这个节点被标进来的条目（S75b 二分，不再看档位）。
            // 没有目标 = null（不限，整节点全过）
            val allowed: Set<String>? = goal?.items?.get(n.title)?.toSet()
            if (goal != null && allowed.isNullOrEmpty()) return@mapNotNull null
            val pending = pendingItems(n, today, now, allowed)
            if (pending.isEmpty()) return@mapNotNull null
            val k = earliestDue(n)
            QueueEntry(n, allowed) to QueueRank(
                isNew = k.first,
                due = k.second,
                degree = degree[n.title] ?: 0,
                pending = pending.size,
                titleKey = TITLE_ORDER.getCollationKey(n.title),
            )
        }
    // 排序键：newest / 最早到期（null 排最前）/ title（拼音序）。
    // 默认口径下**没有权重键**（S75b）：二分之后节点之间没有轻重之分，
    // 硬留一个恒为 2 的键只会让人以为还能调优先级。要按重要性排，走 ReviewOrder.CORE
    // ——那用的是真实的连接数，不是随手给的档位。
    return orderByReviewRule(rows, order) { it.second }.map { it.first }
}
