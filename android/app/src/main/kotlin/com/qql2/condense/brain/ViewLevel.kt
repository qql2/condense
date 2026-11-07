package com.qql2.condense.brain

/**
 * 「看多远」的唯一档位（S95）。
 *
 * ## 为什么要把层数和密度合成一条轴
 *
 * 之前是**两个独立状态、两个入口**：双指捏合改层数、右下胶囊改密度。
 * 用户必须先分辨"我现在是想多展开一层，还是想把字缩小"，再选对应手势——
 * 而这两件事在直觉上本来就是同一件事：**我想看得更远一点**。
 *
 * 用户原话：「多层级显示和缩放放大逻辑是不是能混合成一个交互逻辑？
 * 用户就不用在意什么双指捏合和缩放了。」
 *
 * ## 一条轴
 *
 * ```
 * 近 ←──────────────────────────────────────→ 远
 * 标准(1层/100%)  展开(2层/100%)  紧凑(2层/85%)  全图(3层/72%)
 * ```
 *
 * - **双指捏合** = 往右走一档（更远）；**双指张开** = 往左走一档（更近）
 * - 点右下胶囊 = 往右走一档，到头回到最近（循环，免得点了没反应）
 * - 屏幕放不下 3 层时由 [clamped] 退档，不报错也不假装展开
 *
 * ## 为什么不是「一档 = 一层」
 *
 * 层数和字号绑在一起时，1→2 层会同时"展开"和"缩小"。中间插一档
 * 「展开但字不变」（[EXPANDED]）就是为了让这一步只变一件事：
 * 先展开，还不够再缩字。
 */
enum class ViewLevel(val depth: Int, val zoom: BrainZoom, val label: String) {
    /** 只看一跳 */
    STANDARD(1, BrainZoom.STANDARD, "标准"),

    /** 两层，字还是原大：这一步只"展开"，不缩 */
    EXPANDED(2, BrainZoom.STANDARD, "展开"),

    /** 两层 + 缩一档：面积换数量 */
    DENSE(2, BrainZoom.DENSE, "紧凑"),

    /** 三层 + 最小字：只为"看见有哪些节点" */
    MAP(3, BrainZoom.MAP, "全图"),

    /**
     * 调试档（S106）：四层 + 微缩字。**突破屏幕层数上限与配额**，只给调试模式。
     *
     * 用途不是日常阅读，是回答「这张图完全展开到底是什么形状」——
     * 用户要的是「看一眼全貌」，所以它允许字小到读不清、允许挤。
     */
    FULL(4, BrainZoom.TINY, "全部"),
    ;

    /** 往远走一档。**到顶停住**——手势到头要能停下，不能弹回最近。 */
    fun next(debug: Boolean = false): ViewLevel {
        val l = visible(debug)
        val i = l.indexOf(this)
        return if (i < 0) l.first() else l.getOrElse(i + 1) { l.last() }
    }

    /** 往近走一档。到底停住。 */
    fun prev(debug: Boolean = false): ViewLevel {
        val l = visible(debug)
        val i = l.indexOf(this)
        return if (i < 0) l.last() else l.getOrElse(i - 1) { l.first() }
    }

    /** 胶囊用：往远走一档，到顶回到最近（否则点到"全图"之后再点毫无反应）。 */
    fun cycle(debug: Boolean = false): ViewLevel {
        val l = visible(debug)
        val i = l.indexOf(this)
        return l[((if (i < 0) -1 else i) + 1) % l.size]
    }

    /**
     * 屏幕放不下这么多层时退到这个上限。
     *
     * 调试模式**不钳制**：用户要的就是「突破屏幕限制看一眼全展开」，钳制了就没意义。
     */
    fun clamped(maxDepth: Int, debug: Boolean = false): ViewLevel =
        if (debug || depth <= maxDepth) this else entries.last { it.depth <= maxDepth }

    /** 实际生效的层数（受屏幕上限钳制；调试模式不钳制）。 */
    fun depthOn(maxDepth: Int, debug: Boolean = false): Int =
        if (debug) depth else minOf(depth, maxDepth)

    companion object {
        /** 当前能选到的档位：[FULL] 只在调试模式里出现。 */
        fun visible(debug: Boolean): List<ViewLevel> =
            if (debug) entries else entries.filter { it != FULL }

        /** 从持久化的密度反查档位：老版本只存过 zoom，升级后不能把人的选择丢掉。 */
        fun of(zoom: BrainZoom): ViewLevel = when (zoom) {
            BrainZoom.STANDARD -> STANDARD
            BrainZoom.DENSE -> DENSE
            BrainZoom.MAP -> MAP
            BrainZoom.TINY -> FULL
        }
    }
}
