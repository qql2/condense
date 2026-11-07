package com.qql2.condense.brain

/**
 * 脑图的缩放档位（S21）。
 *
 * **为什么是档位而不是连续缩放**：这个布局不是「一张图缩小」，而是「同一批邻居，
 * 按新的尺寸重新排一遍」——节点小一档，一行就能多放一个，上下半带也能多塞几个，
 * 于是**真的多出几个节点**。连续缩放只能把已经排好的 9 个缩成 9 个更小的，
 * 对「想看更多节点」是零收益，还多出一堆边界情况（文字小到读不出、命中区域重叠）。
 *
 * 三档而不是十档：档位多了用户不会去调，只会觉得「怎么又变了」。
 *
 * 字号下限：13sp × 0.72 ≈ 9.4sp。再小就只能看见字的形状，看不清字了。
 */
enum class BrainZoom(val scale: Float, val label: String) {
    /** 默认：能读清每个标题 */
    STANDARD(1f, "标准"),

    /** 折中：字号 ≈11sp，一行多放一个 */
    DENSE(0.85f, "紧凑"),

    /** 概览：字号 ≈9.4sp，只为「看见有哪些节点」 */
    MAP(0.72f, "全图"),

    /**
     * 调试档（S106）：字号 ≈7sp，只回答一个问题——「这张图全展开是什么样」。
     *
     * **只在调试模式里可选**（见 [ViewLevel.visible]）。它突破了「再小就读不出」的
     * 那条线，所以不能给普通用户；但只有它能把 4 层、几十个节点一次摆出来。
     */
    TINY(0.55f, "微缩"),
    ;

    /** 放大一档（字更大、节点更少）。已经在最大档时原地不动。 */
    fun zoomIn(): BrainZoom = entries.getOrElse(ordinal - 1) { this }

    /** 缩小一档（字更小、节点更多）。已经在最小档时原地不动。 */
    fun zoomOut(): BrainZoom = entries.getOrElse(ordinal + 1) { this }

    /**
     * 循环到下一档（S93）：标准 → 紧凑 → 全图 → 标准。
     *
     * 为什么是"循环"而不是"放大/缩小两个方向"：屏幕上只留**一个**入口之后，
     * 一个按钮只能表达一个方向的动作。三档循环最多点两下就能到任意档，
     * 而「两个按钮 + 一个数字」那是三个物件在讲同一件事——用户的原话是"太繁杂"。
     */
    fun next(): BrainZoom = entries[(ordinal + 1) % entries.size]

    /** 当前档在三档里的序号（0 起），给刻度点用。 */
    val step: Int get() = ordinal

    /** 百分比文案：给按钮上的数字用。 */
    val percent: String get() = "${(scale * 100).toInt()}%"

    companion object {
        val DEFAULT = STANDARD

        fun parse(name: String?): BrainZoom =
            entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}
