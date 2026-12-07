package com.qql2.condense.chat

import com.qql2.condense.data.CondenseNode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/**
 * 目标起草的**细粒度**第二段（S158）：把「哪些节点」细化到「每条陈述 / 每条关系」。
 *
 * ## 为什么要分两段
 *
 * 第一段（`goalDraftPrompt` + `GoalDraft`）只给模型「标题 · 连接数」，一次请求就够，
 * 因为它只需要判断"哪些概念重要"。细粒度不行：要判断哪句话值得背，就必须把正文读进去。
 * 一次把全库正文喂进去有两个死法——上下文爆掉，或者模型被几百条陈述淹没后随手全选。
 *
 * 所以：**先定节点，再逐批读正文挑条目**。每批 [BATCH_SIZE] 个节点，
 * 请求数 = ceil(核心节点数 / 6)，单批失败不影响其它批。
 *
 * ## 成本是用户自己开的
 *
 * 默认关闭（`AppPrefs.fineGrainDraft`）。开关旁边必须写清请求数、耗时量级、token 倍数——
 * 这个操作会把一次十几秒的起草变成几分钟，用户有权在知道代价之后再决定。
 *
 * ## 稳定性的三条（S159 改：不设上限，靠分批 + 断点）
 *
 * 1. **不截断**：核心节点再多也全部跑完，只是批数跟着变多——
 *    只要时间够，总能跑完；截断等于替用户决定"后面那些概念不重要"，那是错的。
 * 2. **每批落盘**（[GoalDraftStore]）：一批跑完就写进断点文件，
 *    断网 / 切后台被杀 / 单批失败都不作废已完成的批，下次只跑剩下的。
 * 3. 挑出来的 id 必须**在清单里出现过**才算数——模型编 id 是常态，
 *    编的 id 会让内核写进去一条谁也不认识的条目。
 */
object GoalDraftItems {

    /** 每批几个节点。6 个 ≈ 一次请求 2-4k 字输入，deepseek-flash 十几秒。 */
    const val BATCH_SIZE = 6

    /** 一个节点最多挑几条。给上限，模型才不会把整个节点都选上。 */
    const val MAX_PER_NODE = 8

    /** 每条陈述 / 每条关系在提示词里最多露多少字。露多了上下文全是细节，反而挑不准。 */
    private const val STMT_PREVIEW = 90
    private const val EDGE_PREVIEW = 40

    /**
     * 这次的计划：分几批、要几次请求、大概多久。
     *
     * [seconds] 是经验值（每批 20 秒量级），用来给用户一个"要不要现在做"的判断依据，
     * 不是承诺。UI 上写「约」，别写成倒计时。
     */
    data class Plan(val batches: List<List<String>>, val requests: Int, val seconds: Int)

    fun plan(cores: List<String>): Plan {
        // 不截断：批数随节点数线性增长，用户看到的是"还要跑多久"，不是"后面不算了"
        val batches = cores.chunked(BATCH_SIZE)
        return Plan(batches = batches, requests = batches.size, seconds = batches.size * 20)
    }

    /**
     * 给用户看的代价说明（一句话）。
     *
     * 不写进提示词、只给界面：用户看到的是「多 5 次请求 / 约 2 分钟 / token 约 8 倍」，
     * 而不是"细粒度模式会消耗更多资源"这种没有量级的空话。
     */
    fun costLine(coreCount: Int): String {
        val p = plan(List(coreCount) { "" })
        if (p.requests == 0) return "先挑出核心节点，才能细到条目"
        val mins = (p.seconds + 59) / 60
        return "多 ${p.requests} 次请求 · 约 ${if (mins <= 1) "1 分钟" else "${mins} 分钟"} · token 约为普通起草的 8 倍"
    }

    /** 关系在提示词里的写法：`节点/e-1`。见 sanitize 里为什么必须带前缀。 */
    private fun edgeRef(title: String, noteId: String): String = "$title/$noteId"

    fun system(): String = """
你在给一份学习目标挑「值得背」的具体条目。只输出 JSON，不要解释。

{"items":{"节点标题":["条目id","条目id"]}}

规则：
1. id **只能原样复制**清单里给出的，不要自己拼、不要改大小写；给不出的就不给。
   关系的 id 带节点前缀（`节点/e-1`），**整段复制**——只写 `e-1` 会被当成别的节点的关系。
2. 每个节点最多挑 $MAX_PER_NODE 条；宁少勿多——进了目标的条目会进复习队列，多挑等于让用户背废话。
3. "与目标相关"指：这条内容是这个目标下必须能讲出来的事实/区别/条件；只是背景介绍的不算。
4. 一个节点如果整节都相关，就把它的条目都列上；一个都不相关就省略这个节点（不是给空数组）。
    """.trimIndent()

    /**
     * 一批节点的清单。
     *
     * 只给「id + 前几十字」：模型判"值不值得背"看的是这句话在说什么，
     * 不需要完整论证；给全文会把一批 6 个节点撑到上万字，成本和噪声一起涨。
     */
    fun user(nodes: List<CondenseNode>, goal: String): String {
        val sb = StringBuilder()
        sb.append("目标：").append(goal.trim()).append("\n\n")
        for (n in nodes) {
            sb.append("【").append(n.title).append("】\n")
            if (n.statements.isNotEmpty()) {
                sb.append("陈述：\n")
                for (s in n.statements) {
                    sb.append("- ").append(s.footnoteId).append(" | ")
                        .append(s.text.take(STMT_PREVIEW).replace('\n', ' ')).append('\n')
                }
            }
            if (n.edges.isNotEmpty()) {
                sb.append("关系：\n")
                for (e in n.edges) {
                    // 边 id 是 `e-1` 这种，**每个节点都会重号**。不限定到节点，
                    // 模型给「甲」的 e-1 会被当成「乙」的 e-1 放过去——静默错挂（Worker 审查发现）。
                    sb.append("- ").append(edgeRef(n.title, e.noteId))
                        .append(" | ").append(e.type)
                        .append(" → ").append(e.to)
                    val note = e.noteText
                    if (note.isNotBlank()) {
                        sb.append(" | ").append(note.take(EDGE_PREVIEW).replace('\n', ' '))
                    }
                    sb.append('\n')
                }
            }
            sb.append('\n')
        }
        sb.append("只输出 JSON。")
        return sb.toString()
    }

    /**
     * 解析一批的回复。
     *
     * 两种形状都认：`{"items":{…}}` 和直接 `{"节点":[…]}`——模型经常省掉外层。
     * 认不出的块直接丢，不猜（id 写错比少一条严重得多）。
     */
    fun parse(raw: String): Map<String, List<String>>? {
        val json = Json { ignoreUnknownKeys = true; isLenient = true }
        val candidates = buildList {
            add(raw.trim())
            val i = raw.indexOf('{')
            val j = raw.lastIndexOf('}')
            if (i in 0 until j) add(raw.substring(i, j + 1))
        }
        for (c in candidates) {
            val parsed = runCatching {
                val root = json.parseToJsonElement(c).jsonObject
                val inner = (root["items"] as? JsonObject) ?: root
                val out = LinkedHashMap<String, List<String>>()
                for ((k, v) in inner) {
                    val ids = (v as? kotlinx.serialization.json.JsonArray)
                        ?.mapNotNull { (it as? JsonPrimitive)?.content?.trim() }
                        ?.filter { it.isNotEmpty() }
                        ?: continue
                    if (ids.isNotEmpty()) out[k.trim()] = ids.distinct().take(MAX_PER_NODE)
                }
                out
            }.getOrNull()
            if (!parsed.isNullOrEmpty()) return parsed
        }
        return null
    }

    /**
     * 细粒度写盘时要**移出**的条目：这个节点的全部条目减去挑中的。
     *
     * [keep] 为 null = AI 一条都没挑出来（或那一批失败）→ 返回空，按整节点保留。
     * 这条「null 不等于空数组」与 [sanitize] 的口径一致，不能混：
     * 空数组会被当成「一条都不要」，那是把整个节点剔空。
     *
     * S194：起草（先建目标再剔）与补目标（先加节点再剔）共用这一份计算，
     * 保证两个入口对「该留哪几条」的判断逐字相同。
     */
    fun toDrop(node: CondenseNode, keep: List<String>?): List<String> {
        if (keep == null) return emptyList()
        val k = keep.toSet()
        return (node.statements.map { it.footnoteId } + node.edges.map { it.noteId })
            .filter { it !in k }
    }

    /**
     * 把模型挑的 id 收敛到「这个节点真实存在的条目」。
     *
     * 模型编 id 是常态（尤其 `s1` 这种短 id，它会把别的节点的 id 搬过来）。
     * 不收敛的话，内核会写进一条谁也点不到的条目——复习队列里查不到，界面上也不显示，
     * 用户只会觉得"我明明勾了"。
     */
    fun sanitize(
        picks: Map<String, List<String>>,
        nodes: List<CondenseNode>,
    ): Map<String, List<String>> {
        val byTitle = nodes.associateBy { it.title }
        val out = LinkedHashMap<String, List<String>>()
        for ((title, ids) in picks) {
            val n = byTitle[title] ?: continue
            val knownStmt = n.statements.map { it.footnoteId }.toSet()
            val knownEdge = n.edges.map { it.noteId }.toSet()
            val kept = ids.mapNotNull { raw ->
                // 关系 id 带节点前缀：`甲/e-1`。前缀不是本节点的一律丢——
                // 那说明模型把别的节点的关系搬过来了，宁少不多。
                if (raw.contains('/')) {
                    val t = raw.substringBefore('/')
                    val id = raw.substringAfter('/')
                    if (t != title || id !in knownEdge) null else id
                } else {
                    if (raw in knownStmt) raw else null
                }
            }
            if (kept.isNotEmpty()) out[title] = kept
        }
        return out
    }
}
