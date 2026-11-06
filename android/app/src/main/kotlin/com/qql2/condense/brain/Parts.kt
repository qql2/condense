package com.qql2.condense.brain

/**
 * 连通分量（S87）。
 *
 * ## 为什么需要它
 *
 * 脑图是「中心 + 一圈邻居」，这个模型有个天然盲区：**不连通的子图永远进不去**。
 * 目标一过滤就更明显——按目标筛完，剩下的节点可能裂成好几团，而你只能在
 * 起始那一团里打转，另外几团既看不见也点不到（除非知道确切标题去搜索）。
 *
 * 这里只做一件事：把一组标题按**无向**关系切成若干连通块。方向不参与——
 * 邻居在脑图里是不分方向的（出边入边都算邻居），切分量也必须用同一条口径，
 * 否则「图上明明连着」的两点会被算成两团。
 *
 * 纯函数、无 Android 依赖：切分量算错的表现是「云团数量和图上对不上」，
 * 靠肉眼几乎查不出来，只能靠断言。
 */

/**
 * 一团连通节点。
 *
 * @param titles 这一团的全部标题（顺序 = 输入顺序，稳定可测）
 * @param hub 这一团的枢纽（团内度数最高的那个），点云团切过去时用它当落点。
 *            度数相同取标题序最小——不能让「点同一朵云两次去不同地方」。
 */
data class Part(
    val titles: List<String>,
    val hub: String,
) {
    val size: Int get() = titles.size
}

/**
 * 按无向邻接切连通分量，**按大小降序**（同大小按首个标题的字典序，保证稳定）。
 *
 * @param scope 参与计算的节点集合。目标模式下就是目标里的节点——
 *              不在这张名单里的节点即使跟团内连着，也不该把团拉大。
 * @param neighborsOf 某个节点的全部邻居（出边 + 入边）。返回的邻居会被 [scope] 过滤，
 *                    所以调用方不必先过滤一遍。
 */
fun connectedParts(
    scope: Collection<String>,
    neighborsOf: (String) -> Collection<String>,
): List<Part> {
    val universe = LinkedHashSet(scope)
    val seen = HashSet<String>(universe.size)
    val parts = ArrayList<Part>(4)
    // 度数只在本团内算：枢纽是「这团里最像中心的那一个」，跨团度数没有意义
    for (start in universe) {
        if (start in seen) continue
        val comp = ArrayList<String>()
        val queue = ArrayDeque<String>()
        queue.add(start)
        seen.add(start)
        while (queue.isNotEmpty()) {
            val t = queue.removeFirst()
            comp.add(t)
            for (m in neighborsOf(t)) {
                if (m in universe && seen.add(m)) queue.add(m)
            }
        }
        parts.add(Part(comp, hubOf(comp, neighborsOf)))
    }
    // 大团在前：角落那块缩略图里，越大的云放得越显眼
    return parts.sortedWith(compareByDescending<Part> { it.size }.thenBy { it.titles.first() })
}

/** 团内度数最高的节点；同分取标题序最小。 */
private fun hubOf(
    comp: List<String>,
    neighborsOf: (String) -> Collection<String>,
): String {
    val members = comp.toHashSet()
    var best = comp.first()
    var bestDeg = -1
    for (t in comp) {
        val deg = neighborsOf(t).count { it in members }
        if (deg > bestDeg || (deg == bestDeg && t < best)) {
            best = t
            bestDeg = deg
        }
    }
    return best
}

/** 某个节点落在哪一团；不在任何一团里返回 null。 */
fun partOf(parts: List<Part>, title: String): Part? = parts.firstOrNull { title in it.titles }

/** 屏幕四角之一（S90）：云团不再是"一块缩略图"，而是四个角各一团。 */
enum class Corner { TOP_START, TOP_END, BOTTOM_START, BOTTOM_END }

/** 一个角上的云团：代表哪一团、多少节点、是不是"剩余合计"。 */
data class CornerSlot(
    val corner: Corner,
    val count: Int,
    val partIndex: Int,
    val rest: Boolean,
)

/**
 * 挑哪四团上角（S90）。
 *
 * 用户原话：「未联通子图云团，不用全聚在左下角。屏幕四个角，四个角各放一个云团。」
 *
 * 规则：
 * - ≤4 团：一团一角，按大小降序；
 * - >4 团：**当前团固定在左上角**（位置固定才记得住），再补最大的两团，
 *   剩下的合成第 4 个角的「剩余」团——点了去剩下那些里最大的那个；
 * - 当前团永远在场：它要是小而挤不进前 3，就顶掉第 3 个。
 */
fun cornerSlots(parts: List<Part>, currentIndex: Int): List<CornerSlot> {
    if (parts.isEmpty()) return emptyList()
    val corners = Corner.entries
    // 当前团永远排第一 → 永远落在左上角。团少的时候也要这样：
    // 位置会随团大小变的话，用户每次都得重新找"我在哪"。
    val ordered = ArrayList<Int>(parts.size)
    if (currentIndex in parts.indices) ordered.add(currentIndex)
    parts.indices.forEach { if (it !in ordered) ordered.add(it) }

    if (parts.size <= corners.size) {
        return ordered.mapIndexed { k, idx -> CornerSlot(corners[k], parts[idx].size, idx, false) }
    }
    val chosen = ordered.take(corners.size - 1).toMutableList()
    val out = chosen.mapIndexed { k, idx -> CornerSlot(corners[k], parts[idx].size, idx, false) }
        .toMutableList()
    // 第 4 个角：其余所有团的合计
    val rest = parts.indices.filter { it !in chosen }
    if (rest.isNotEmpty()) {
        out.add(
            CornerSlot(
                corners[out.size.coerceAtMost(corners.lastIndex)],
                rest.sumOf { parts[it].size },
                rest.first(),
                rest = true,
            ),
        )
    }
    return out
}
