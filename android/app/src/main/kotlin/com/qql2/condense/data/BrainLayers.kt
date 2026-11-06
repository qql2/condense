package com.qql2.condense.data

/**
 * 脑图的图层开关（S20）。
 *
 * **为什么要有**：一张图上一共有五个编码通道同时在说话——状态描边（候选虚线/正式绿/你的双圈）、
 * 目标淡化 + 档位点、五种边类型配色、线上的类型文字、来路柔光。每个都有理由，
 * 但叠在一起就是「花」：用户的原话是「太花哨了，同时包含太多信息」。
 *
 * 设计取向：**默认克制**。关系和它的颜色默认关掉——那是「查证」时才需要的信息，
 * 平时看的是「我有哪些节点、哪些还没认可、哪些是这次要背的」。
 * 想看全貌，点右下角「显示」逐个打开。
 *
 * 位置：`AppPrefs`（本机偏好，不进知识库）。同一台机器上的选择不该每次重开都丢。
 */
data class BrainLayers(
    /**
     * 节点状态：候选虚线 / 正式实线 /「你的」双圈（S93 起状态只占**线型**通道）。
     * 边框颜色归「与中心的关系」，不归它管——关系是这张图的主语。
     */
    val status: Boolean = true,
    /** 目标标记：目标外淡到 45% + 核心/相关的档位点 */
    val goal: Boolean = true,
    /** 连线分色：五种边各一色，矛盾最粗、提及虚线（节点边框的关系色不受这个开关影响） */
    val edgeTypes: Boolean = false,
    /** 关系标签：连线中点那枚写着「上下级 / 使用」的白药丸 */
    val edgeLabels: Boolean = false,
    /** 来路柔光：你刚才从哪个节点过来的 */
    val trail: Boolean = true,
    /**
     * 左下角的图例文字（S21）。
     *
     * **默认关**：用户原话是「下面这个图例太多了，而且显得莫名其妙」。
     * 图例是「第一次见到这套编码时」的辅助，看熟了就是纯粹的噪音——
     * 而它占的正是列表和节点最想用的那块地方。
     */
    val legend: Boolean = false,
) {
    /** 紧凑存法：`1,1,0,0,1,0`。字段顺序变了要跟着改 [parse]，所以两边写在一起。 */
    fun encode(): String = listOf(status, goal, edgeTypes, edgeLabels, trail, legend)
        .joinToString(",") { if (it) "1" else "0" }

    companion object {
        val DEFAULT = BrainLayers()

        fun parse(s: String?): BrainLayers {
            val parts = s?.split(",")?.map { it.trim() == "1" } ?: return DEFAULT
            if (parts.size != 6) return DEFAULT
            return BrainLayers(
                status = parts[0],
                goal = parts[1],
                edgeTypes = parts[2],
                edgeLabels = parts[3],
                trail = parts[4],
                legend = parts[5],
            )
        }
    }
}
