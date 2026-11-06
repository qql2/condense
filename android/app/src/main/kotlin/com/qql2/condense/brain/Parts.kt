package com.qql2.condense.brain

import kotlin.math.sqrt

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

/** 背景里的一朵云：代表哪一团、多少节点、是不是"剩余合计"（S94）。 */
data class CloudSlot(
    val count: Int,
    val partIndex: Int,
    val rest: Boolean,
)

/**
 * 挑哪几团画成背景里的云（S94）。
 *
 * 用户原话：「做成一个类似于存在于背景的云团图案，点击时二次确认跳转，
 * 而不是像现在这样子弄几个浮动的云团，非常难看。」
 *
 * ## 和上一版（四角各一朵）的区别
 *
 * 上一版把云当**控件**：四角各占一格、当前团固定左上、还描边。于是它必须跟
 * 目标导轨、缩放胶囊、未展开文字抢四角的四块地，看起来就是"浮在上面的图标"。
 * 这一版把云当**背景**：贴边、大而弥散、极低对比，不同意也不描边。
 *
 * ## 规则
 * - **不画当前团**：你就站在那团里，再画一朵"你在的云"没有意义，
 *   还会让人以为点了能走。（上一版为了标示"我在哪"反而画了它。）
 * - 最多 [max] 朵；超过时取最大的 `max-1` 团 + 一朵"剩余"（点了去剩下里最大的）。
 * - 按大小降序 → 位置固定 → 同一朵云每次都在同一个方向。
 */
fun cloudSlots(parts: List<Part>, currentIndex: Int, max: Int = 4): List<CloudSlot> {
    val others = parts.indices.filter { it != currentIndex }
    if (others.isEmpty()) return emptyList()
    if (others.size <= max) {
        return others.map { CloudSlot(parts[it].size, it, false) }
    }
    val keep = others.take(max - 1)
    val restIdx = others.drop(max - 1)
    val out = keep.map { CloudSlot(parts[it].size, it, false) }.toMutableList()
    // 「剩余」指向剩下那些里最大的那个（parts 已按大小降序，取第一个即可）
    out.add(CloudSlot(restIdx.sumOf { parts[it].size }, restIdx.first(), rest = true))
    return out
}

/**
 * 一朵云在画布上的位置与大小（dp）。
 *
 * 中心点**贴着屏幕边**而不是缩在角里：这样它像"从外面渗进来的一角雾"，
 * 而不是"摆在角上的一个东西"。半径按 √节点数 缩放——面积编码数量，
 * 10 倍差距只显示成 3 倍，扫一眼比得出大小，不用读数字。
 */
data class CloudAnchor(val x: Float, val y: Float, val r: Float)

/** 四个固定落点（视口比例）。右下角抬高让开「缩放 / 搜索 / 显示」那一排。 */
private val CLOUD_SPOTS = listOf(
    0.90f to 0.12f,
    0.09f to 0.82f,
    0.10f to 0.14f,
    0.91f to 0.56f,
)

/**
 * 按节点数算出每朵云的位置与半径（dp 空间，绘制时乘 density）。
 *
 * @param counts 每朵云代表多少节点，顺序与 [cloudSlots] 一致
 */
fun cloudAnchors(vw: Float, vh: Float, counts: List<Int>): List<CloudAnchor> {
    if (counts.isEmpty()) return emptyList()
    val base = (minOf(vw, vh) * 0.19f).coerceIn(58f, 116f)
    val maxC = counts.max().coerceAtLeast(1).toFloat()
    return counts.mapIndexed { i, c ->
        val spot = CLOUD_SPOTS[i % CLOUD_SPOTS.size]
        val k = 0.78f + 0.42f * sqrt(c / maxC)
        CloudAnchor(spot.first * vw, spot.second * vh, base * k)
    }
}

/**
 * 点击落在哪朵云上（返回下标，没命中返回 -1）。坐标为 dp。
 *
 * 阈值取 `r × 0.95` 而不是云的实际可见轮廓：云是弥散的，没有边，
 * 用户按的是"那片区域"。取最近的一朵，避免两朵重叠时随机。
 */
fun cloudHit(x: Float, y: Float, anchors: List<CloudAnchor>, slots: List<CloudSlot>): Int {
    var best = -1
    var bestD = Float.MAX_VALUE
    anchors.forEachIndexed { i, a ->
        val dx = a.x - x
        val dy = a.y - y
        val d = sqrt(dx * dx + dy * dy)
        if (d <= a.r * 0.95f && d < bestD && i < slots.size) {
            bestD = d
            best = i
        }
    }
    return best
}
