package com.qql2.condense.data

/**
 * 节点搜索（S40）。
 *
 * ## 为什么必须有
 *
 * 脑图是**固定视口、单圈**的（这是它立住的设计，不是偷懒）：屏幕上永远只有
 * 「中心 + 一跳邻居」。于是两类节点在手机上**根本走不到**：
 *  - 孤立节点（没有任何连线）——它谁都不是谁的邻居；
 *  - 离得远的节点——要一跳一跳地跳过去，而中间那跳可能根本没画出来。
 *
 * 搜索是这两个洞的直接补丁：**按名字或正文内容直接落到那个节点**。
 *
 * ## 为什么搜正文，不只搜标题
 *
 * 「我记得有句话说过 X，但那个节点叫什么我忘了」——这是查证时最常见的状态。
 * 标题搜索只能解决「我记得标题」，解决不了这个。所以陈述也进索引，
 * 命中时把**那一句**带出来，用户一眼就知道是不是要找的那条。
 *
 * ## 排序原则
 *
 * 标题命中永远排在正文命中前面：用户打的那几个字更像标题。
 * 同档内按位置，靠前的优先——中文没有词边界，`contains` 是对的，
 * 但「在开头出现」确实比「在结尾出现」更像你要找的。
 */
object NodeSearch {

    data class Hit(
        val title: String,
        /** 命中的是标题（否则是某条陈述） */
        val inTitle: Boolean,
        /** 正文命中时的那一句；标题命中为 null */
        val snippet: String?,
        /** 越大越靠前。只用于同一次查询内部排序，不保证跨版本稳定 */
        val score: Int,
        /** 标题里命中的起始下标（-1 = 标题没命中），高亮用 */
        val titleAt: Int = -1,
    )

    private const val TITLE_EXACT = 1000
    private const val TITLE_PREFIX = 800
    private const val TITLE_CONTAINS = 600
    private const val ALIAS_CONTAINS = 500
    private const val BODY = 200

    /**
     * 搜。
     *
     * @param q 空串返回空列表（调用方自己决定空查询显示什么——这里是「什么都没有」，
     *          因为「孤立节点」那种列表是另一件事，不该混进搜索结果里冒充命中）
     */
    fun search(nodes: List<CondenseNode>, q: String, limit: Int = 30): List<Hit> {
        val needle = q.trim()
        if (needle.isEmpty()) return emptyList()
        val lower = needle.lowercase()
        val out = ArrayList<Hit>()

        for (n in nodes) {
            val title = n.title
            val tl = title.lowercase()
            val at = tl.indexOf(lower)
            when {
                tl == lower -> out += Hit(title, true, null, TITLE_EXACT, at)
                tl.startsWith(lower) -> out += Hit(title, true, null, TITLE_PREFIX, at)
                at >= 0 -> out += Hit(title, true, null, TITLE_CONTAINS - at, at)
                n.aliases.any { it.lowercase().contains(lower) } ->
                    out += Hit(title, true, null, ALIAS_CONTAINS, -1)
                else -> {
                    // 正文：取**第一句**命中的，后面的不要——一条节点列十行同样的话没有信息量
                    val st = n.statements.firstOrNull { it.text.lowercase().contains(lower) }
                    if (st != null) {
                        out += Hit(title, false, st.text, BODY, -1)
                    }
                }
            }
            if (out.size >= limit * 4) break
        }
        return out.sortedWith(compareByDescending<Hit> { it.score }.thenBy { it.title })
            .take(limit)
    }

    /**
     * 孤立节点：既没有出边，也没人指向它。
     *
     * 判据要**两边都看**：只看自己的 edges 会把「别人指向我、我不指向别人」的节点算成孤立，
     * 而那种节点在图上其实画得出来（它是某个中心的邻居）。
     */
    fun isolated(nodes: List<CondenseNode>): List<String> {
        val linked = HashSet<String>()
        for (n in nodes) {
            for (e in n.edges) {
                linked += n.title
                linked += e.to
            }
        }
        return nodes.map { it.title }.filter { it.isNotBlank() && it !in linked }.sorted()
    }
}
