package com.qql2.condense.ui

/**
 * 脑图动画速度（S97）：慢 / 标准 / 快。
 *
 * ## 为什么是"一个倍率 + 一个刚度"，而不是只改时长
 *
 * 切换节点用的是 spring（有回弹、没有固定时长），光晕/云团/对焦用的是 tween。
 * 只改 tween 会出现「节点慢慢挪、光圈已经亮完了」；只改 spring 又会反过来。
 * 所以一档同时给两个数：**刚度**管弹簧，**倍率**管所有 tween。
 *
 * 阻尼固定 0.86 不动：变的是快慢，不是"弹不弹"。改阻尼会让三档看起来像三种动效。
 *
 * 存进 AppPrefs，是「这台手机的手感」，不进知识库、不参与同步。
 */
enum class AnimSpeed(
    val label: String,
    val stiffness: Float,
    val durationScale: Float,
) {
    /** 给想看清"镜头怎么挪过去"的人 */
    SLOW("慢", 140f, 1.9f),

    /** 默认 */
    NORMAL("标准", 300f, 1f),

    /** 熟练之后，切换几乎不给等待 */
    FAST("快", 640f, 0.5f),
    ;

    /** 点一下循环换档。三档，最多点两下到任意档。 */
    fun next(): AnimSpeed = entries[(ordinal + 1) % entries.size]

    /** 把 Motion 的基准时长按档位缩放；夹住边界，免得"快"档快到看不见、"慢"档卡住。 */
    fun ms(base: Int): Int = (base * durationScale).toInt().coerceIn(60, 1200)

    companion object {
        val DEFAULT = NORMAL
        fun parse(name: String?): AnimSpeed = entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}
