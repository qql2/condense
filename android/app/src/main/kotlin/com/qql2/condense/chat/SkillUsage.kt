package com.qql2.condense.chat

/**
 * 「这一轮调用了哪些 Skill」（S251）。
 *
 * ## 为什么单独抽出来
 *
 * Skill 原来只在**发送前**看得见：输入栏那排胶囊 / 引用条上的 chip。发送那一刻
 * `QuoteBasket.dropSkills()` 把它撤掉，屏幕上就再也没有「这一轮按什么做法做」的痕迹了——
 * 对用户来说，AI 用了「目标管理」还是「结构体检」全靠猜；回看历史会话更看不出。
 *
 * 现在的口径有三份来源，按稳定性排序：
 * 1. 用户显式引用的 Skill（进 `AgentTurn.skills`）；
 * 2. 工具名反推：`Skills` 的每个 `tools` 白名单是它自己的「点名」，一个工具只属于一枚
 *    Skill（`SkillTest` 已经守着不重叠），所以跑过 `goal.*` 就是用了「目标管理」；
 * 3. 历史旧会话没有 `skills` 字段（读回来是空表）时，用第 2 条兜底——不要求用户重开会话
 *    才看得到，也不改旧文件。
 *
 * 顺序固定按 [Skills.all]（= 输入栏那排的顺序），同一轮里跑了几次同一枚 Skill 只列一次。
 */
object SkillUsage {

    /** 工具名 → 它所属的 Skill；「思考」「格式」和未登记的工具返回 null。 */
    fun skillForTool(tool: String): Skill? =
        if (tool == "思考" || tool == "格式") null
        else Skills.all.firstOrNull { tool in it.tools }

    /**
     * 本轮真正用到的 Skill id。
     *
     * @param explicit 用户这一轮引用的 Skill id（或历史里落盘的 `turn.skills`）
     * @param steps 本轮 AgentStep 列表（含「思考」「格式」时会被跳过）
     */
    fun called(explicit: List<String>, steps: List<AgentStep>): List<String> {
        val fromTools = steps.asSequence()
            .map { it.name }
            .filter { it != "思考" && it != "格式" }
            .mapNotNull { skillForTool(it)?.id }
            .toSet()
        val picked = explicit.toSet() + fromTools
        return Skills.all.map { it.id }.filter { it in picked }
    }

    /** 历史回合：优先落盘的 `skills`，没有就用 steps 兜底。 */
    fun of(turn: AgentTurn): List<String> = called(turn.skills, turn.steps)

    /** 给界面显示的中文名；旧会话里已下线的 id 原样返回，不吞掉。 */
    fun names(ids: List<String>): List<String> =
        ids.map { id -> Skills.byId(id)?.title ?: id }
}
