package com.qql2.condense.data

/**
 * 最近访问过的节点（S173）：纯编解码，存储由 [AppPrefs] 持有。
 *
 * ## 为什么单独存一份
 *
 * 脑图是「固定视口 + 一跳邻居」，用户离开一个节点之后想回去，只能靠记忆或搜索。
 * 搜索面板空着的时候只有「孤立节点」和「全部节点」两个列表——前者是补洞，后者是索引，
 * 都不是「我刚才在看哪儿」的答案。最近访问补的就是这一格。
 *
 * ## 口径
 *
 * - **只记中心节点**：脑图的「中心」就是用户当前所在的节点（点邻居 = 飞过去，也算到达）；
 * - 去重置顶：同一个节点再次访问只移动位置，不会在列表里出现两次；
 * - 最多 5 条：手机上一屏能扫完，再多就变回「索引」，那件事交给「全部节点」。
 *
 * 纯函数放这里是为了能单测：Context 那半边只有 [AppPrefs.recentNodes] / [AppPrefs.recordVisit]。
 */
object RecentNodes {

    /** 列表上限。UI 也按这个数显示，不要再另写一个 5。 */
    const val LIMIT = 5

    /** 分隔符：标题是人写的，可能带逗号/换行；用 U+0001 保证不撞。 */
    private const val SEP = "\u0001"

    fun decode(raw: String?): List<String> {
        if (raw.isNullOrEmpty()) return emptyList()
        return raw.split(SEP).map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(LIMIT)
    }

    fun encode(list: List<String>): String = list.filter { it.isNotBlank() }.joinToString(SEP)

    /** 把 [title] 置顶，去重后截到 [limit] 条。空白标题返回原列表。 */
    fun push(current: List<String>, title: String, limit: Int = LIMIT): List<String> {
        val t = title.trim()
        if (t.isEmpty()) return current
        return (listOf(t) + current.filter { it != t }).take(limit)
    }
}
