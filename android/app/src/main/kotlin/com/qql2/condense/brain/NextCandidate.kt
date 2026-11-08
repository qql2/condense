package com.qql2.condense.brain

/**
 * 「下一个候选」的挑选规则（S115）。
 *
 * ## 为什么要有这个东西
 *
 * 提取会产出一堆「候选」节点，而审它们的方式是**一个个点开看图**。
 * 现在的入口是「搜索」——得先知道要搜什么，而用户恰恰不知道还有哪些没审。
 * 所以需要一个「带我去下一个」的按钮：不用想、不用找，点一下就到。
 *
 * ## 三层优先，按「离现在有多远」排
 *
 * 1. **视野内**（[Tier.VIEW]）：当前这张图上就画着的候选。跳过去几乎不改变上下文，
 *    审完一个接着审下一个，是最顺的路径。
 * 2. **同一连通团**（[Tier.COMPONENT]）：还在这张知识网里，只是当前没画出来
 *    （被层数/配额折叠了）。换一次中心就能看到，认知成本仍然很低。
 * 3. **别的团**（[Tier.ELSEWHERE]）：跳到另一片不相连的知识上。**这一跳会换掉整个语境**，
 *    所以界面上必须先确认一次（见 `BrainScreen` 的确认条）。
 *
 * ## 两条容易做错的地方
 *
 * - **不能只按标题排序**：`dist`（距中心的跳数）才是「近」的度量。同为视野内，
 *   隔一跳的候选比隔三跳的更该先去——回来的时候少走两步。
 * - **目标外的候选要单独标记**：用户设了目标就是在说「只看这些」。
 *   目标内一个候选都没有时，仍然要能跳（否则按钮变死键），但结果带上
 *   [NextCandidate.outsideGoal]，界面据此说清「这一跳出了当前目标」。
 */
enum class Tier {
    /** 当前视野里画着的候选。 */
    VIEW,

    /** 同一个连通团里、但当前没画出来的候选。 */
    COMPONENT,

    /** 另一个连通团里的候选——换语境，需要二次确认。 */
    ELSEWHERE,
}

data class NextCandidate(
    val title: String,
    val tier: Tier,
    /** 这一跳跑到了当前目标之外（目标内已经没有候选了）。 */
    val outsideGoal: Boolean = false,
) {
    /** 是否需要先确认（换连通团 / 出目标）。 */
    val needsConfirm: Boolean get() = tier == Tier.ELSEWHERE || outsideGoal
}

/**
 * 挑下一个候选。返回 null = 一个候选都没有（按钮该隐藏，而不是点了没反应）。
 *
 * @param center 当前中心节点
 * @param candidatesInGoal 目标内的候选标题
 * @param candidatesAll 全库候选标题（目标内为空时的兜底）
 * @param visible 当前视野里画出来的节点（不含中心）
 * @param component title → 连通团编号
 * @param dist title → 距中心的跳数（BFS；算不到给大数）
 * @param componentSize 团编号 → 该团节点数
 */
fun pickNextCandidate(
    center: String,
    candidatesInGoal: Set<String>,
    candidatesAll: Set<String>,
    visible: Set<String>,
    component: Map<String, Int>,
    dist: Map<String, Int>,
    componentSize: Map<Int, Int>,
): NextCandidate? {
    val mine = component[center] ?: -1

    /** 在一个候选池里按三层优先级挑一个。 */
    fun pickFrom(pool: Set<String>): Pair<String, Tier>? {
        fun near(a: String, b: String): Int =
            (dist[a] ?: Int.MAX_VALUE).compareTo(dist[b] ?: Int.MAX_VALUE)

        // ① 视野内：离得越近越先看
        pool.filter { it != center && it in visible }
            .minWithOrNull(compareBy<String>({ dist[it] ?: Int.MAX_VALUE }, { it }))
            ?.let { return it to Tier.VIEW }

        // ② 同一团、当前没画出来
        pool.filter { it != center && it !in visible && component[it] == mine }
            .minWithOrNull(compareBy<String>({ dist[it] ?: Int.MAX_VALUE }, { it }))
            ?.let { return it to Tier.COMPONENT }

        // ③ 别的团：先去**最大的那一团**（一次跳过去能审到更多），同团内按跳数
        val other = pool.filter { it != center && component[it] != mine }
        other.minWithOrNull(
            compareByDescending<String> { componentSize[component[it] ?: -1] ?: 0 }
                .thenBy { dist[it] ?: Int.MAX_VALUE }
                .thenBy { it },
        )?.let { return it to Tier.ELSEWHERE }
        return null
    }

    pickFrom(candidatesInGoal)?.let { (t, tier) ->
        return NextCandidate(t, tier, outsideGoal = false)
    }
    // 目标内一个都没有：退回全库，但要让界面知道「这一跳出了目标」
    pickFrom(candidatesAll - candidatesInGoal)?.let { (t, tier) ->
        return NextCandidate(t, tier, outsideGoal = true)
    }
    return null
}
