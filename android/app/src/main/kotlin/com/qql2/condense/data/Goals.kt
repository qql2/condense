package com.qql2.condense.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 学习目标（D27 / S75）：目标 × **条目** → 三档权重（3 核心 / 2 相关 / 1 了解）。
 *
 * 数据在 `knowledge/goals.json`，与 `nodes/` 同级——**目标不进图谱**：目标是此刻的
 * 意图，不是知识本身（混进节点会让候选/认可的语义变糊，PC 端拍板 A）。
 *
 * S75 起权重住在**条目**上（陈述的 footnotedId / 边说明的 noteId），节点档是
 * **派生值**（该节点条目里的最高档）。原因很直白：复习调度一直是条目级的
 * （一条陈述一张卡），只有目标停在节点级，于是「想背的那 3 句」和「垫底的 8 句」
 * 被绑在同一个档位上一起进队列。
 *
 * 解析用 JsonElement 树而不是 @Serializable 数据类——与 ChatApi 一致，也避免
 * 「字段少一个就整份解析失败」：goal 文件是手写过的，容错比严格重要
 * （读不出来只是没目标，不该让整个知识库打不开）。
 */
// S254：条目归属来源状态（与内核 goals.rs 的 MARK_* 常量逐字一致）。
const val MARK_AI_IN = "ai_in"
const val MARK_AI_OUT = "ai_out"
const val MARK_AI_OUT_USER_IN = "ai_out_user_in"
const val MARK_USER_IN = "user_in"
const val MARK_USER_OUT = "user_out"
val MARK_STATES = setOf(MARK_AI_IN, MARK_AI_OUT, MARK_AI_OUT_USER_IN, MARK_USER_IN, MARK_USER_OUT)

/** 状态 → 给人看的一句话（UI「更多信息」/ 抽屉里的归属说明共用这一份）。 */
fun markLabel(state: String?): String = when (state) {
    null, "" -> "还没判定过"
    MARK_AI_IN -> "AI 判定加入"
    MARK_AI_OUT -> "AI 判定排除"
    MARK_AI_OUT_USER_IN -> "AI 排除过 · 你手动加回"
    MARK_USER_IN -> "你手动加入"
    MARK_USER_OUT -> "你手动移出"
    else -> state
}

data class Goal(
    val id: String,
    val title: String,
    val created: String,
    val note: String?,
    /** 节点标题 → **在目标里的条目 id**（S75b：二分，不再有档位） */
    val items: Map<String, List<String>>,
    /** 旧文件的节点档（还没迁移时非空）。只在 `nodes` 的兜底里用得上 */
    val legacyNodes: Map<String, Int>,
    val logCount: Int,
    /**
     * 用户**手动移出**过的节点（S196，与内核 `excluded.nodes` 同一份）。
     *
     * 为什么不只是界面上的一行小字：Agent 的 `goal.list` 要报它。模型不知道
     * 「这几个是用户明确不要的」，就会把刚移出的节点当成「还差一个候选」再建议一次——
     * 用户每次都得再点一遍移出，等于排除列表白做。
     */
    val excludedNodes: List<String> = emptyList(),
    /** 用户逐条移出过的条目（节点 → 条目 id）。AI 挑剩的不算，只有用户点的才进 */
    val excludedItems: Map<String, List<String>> = emptyMap(),
    /**
     * S254：条目归属来源状态（节点 → 条目 id → 状态字符串）。
     *
     * 缺省（没有键）= 未看过：AI 没判定过，用户也没决定过。
     * 其余值见 [MARK_AI_IN] 等；UI 在「更多信息」里直接显示，AI 只处理没记录的白纸条目。
     */
    val marks: Map<String, Map<String, String>> = emptyMap(),
) {
    /**
     * 节点级视图：这个节点在不在目标里。
     *
     * 三档降成二分之后这里只剩「在/不在」，但保留成 Map 是为了让脑图那边
     * （按标题查一次就知道要不要淡出）的代码不用改形状。
     */
    val nodes: Map<String, Int> = run {
        // S254：**两段可以同时存在**（核心 S197 起：界面「+ 目标」只给节点级信息 →
        // 先记 legacy_nodes 待展开）。老实现「有 items 就只认 items」会把刚点完加入的
        // 节点整个抹掉——抽屉里的 chip 又变回「+ 目标」，脑图淡出/候选池也不认它。
        // 现在取并集：items 里有的算在；legacy 档原样保留（档位 <2 的仍只是旧数据，
        // 供设置页/旧文件显示，inGoal 才按 ≥2 判断）。
        val out = LinkedHashMap<String, Int>()
        legacyNodes.forEach { (node, w) -> out[node] = w }
        items.filterValues { it.isNotEmpty() }.keys.forEach { out[it] = 2 }
        out
    }

    /** 还没迁移的旧目标：编辑条目之前必须先跑一次 goals_expand */
    val isLegacy: Boolean get() = items.isEmpty() && legacyNodes.isNotEmpty()

    fun inGoal(node: String): Boolean =
        items[node]?.isNotEmpty() == true || (legacyNodes[node] ?: 0) >= 2

    /** S254：这条陈述/关系的归属来源状态；null = 未看过（AI 没判过、用户没操作过）。 */
    fun markOf(node: String, item: String): String? = marks[node]?.get(item)

    fun hasItem(node: String, item: String): Boolean = items[node]?.contains(item) == true

    fun itemCount(node: String): Int = items[node]?.size ?: 0

    /** 标了多少条（目标规模的真实口径） */
    val itemTotal: Int get() = items.values.sumOf { it.size }

    /** 用户移出过多少条（节点级移出不算在内，那是 [excludedNodes]） */
    val excludedItemTotal: Int get() = excludedItems.values.sumOf { it.size }

    fun isExcludedNode(node: String): Boolean = excludedNodes.contains(node)
}

/** 目标集合 + 当前激活的 id（`active` 可以指向一个不存在的目标，解析时按「没有」处理） */
data class GoalsFile(val goals: List<Goal>, val active: String?) {
    val activeGoal: Goal? get() = active?.let { id -> goals.firstOrNull { it.id == id } }

    companion object {
        val EMPTY = GoalsFile(emptyList(), null)
    }
}

/**
 * 解析 goals.json。**坏条目单独跳过**，不因为一条坏目标让整个文件读不出来——
 * 目标是辅助信息，不该成为「打不开知识库」的理由。
 */
fun parseGoals(json: String): GoalsFile {
    val root = runCatching { Json.parseToJsonElement(json) }.getOrNull() as? JsonObject
        ?: return GoalsFile.EMPTY
    val arr = runCatching { root["goals"]?.jsonArray }.getOrNull() ?: return GoalsFile.EMPTY

    val goals = arr.mapNotNull { el ->
        val o = runCatching { el.jsonObject }.getOrNull() ?: return@mapNotNull null
        val id = o.strOrNull("id") ?: return@mapNotNull null
        val title = o.strOrNull("title") ?: return@mapNotNull null
        // 条目集合（S75b 二分）。两种写法都认：
        //   新：`"items":{"编码":["编码-s1","编码-s3"]}`
        //   S75 中途版：`"items":{"编码":{"编码-s1":3}}`（>=2 算在，1 算不在）
        val items = runCatching {
            o["items"]?.jsonObject?.mapNotNull { (node, v) ->
                val ids: List<String> = when {
                    v is kotlinx.serialization.json.JsonArray ->
                        v.mapNotNull { runCatching { it.jsonPrimitive.content }.getOrNull() }
                            .filter { it.isNotEmpty() }
                    v is JsonObject ->
                        v.mapNotNull { (item, w) ->
                            val n = runCatching { w.jsonPrimitive.content.toInt() }.getOrNull()
                            if (n != null && n >= 2) item else null
                        }
                    else -> emptyList()
                }
                if (ids.isEmpty()) null else node to ids.distinct()
            }?.toMap() ?: emptyMap()
        }.getOrDefault(emptyMap())
        // 旧节点档：只在没迁移时有用。两个来源同时存在时以条目为准（与内核一致）
        val legacy = runCatching {
            o["nodes"]?.jsonObject?.mapNotNull { (k, v) ->
                val w = runCatching { v.jsonPrimitive.content.toInt() }.getOrNull()
                if (w != null) k to w else null
            }?.toMap() ?: emptyMap()
        }.getOrDefault(emptyMap())
        // 排除表（S196）。内核只在非空时写，缺字段是常态，不是坏文件。
        // 容器本身类型不对（手改成字符串了）就当没有；里面单条坏掉只跳那一条。
        val excludedObj = runCatching { o["excluded"]?.jsonObject }.getOrNull()
        val excludedNodes = runCatching {
            excludedObj?.get("nodes")?.jsonArray
                ?.mapNotNull { runCatching { it.jsonPrimitive.content }.getOrNull() }
                ?.filter { it.isNotEmpty() }
                ?.distinct()
                ?: emptyList()
        }.getOrDefault(emptyList())
        val excludedItems = runCatching {
            excludedObj?.get("items")?.jsonObject?.mapNotNull { (node, v) ->
                // 单条坏掉只跳过这一条：excluded 是手改过的概率不比 items 低
                val ids = runCatching {
                    v.jsonArray.mapNotNull { runCatching { it.jsonPrimitive.content }.getOrNull() }
                }.getOrNull()?.filter { it.isNotEmpty() } ?: emptyList()
                if (ids.isEmpty()) null else node to ids.distinct()
            }?.toMap() ?: emptyMap()
        }.getOrDefault(emptyMap())
        // S254：legacy 不再因为 items 非空就丢（核心 S197 起两段可同时存在）。
        // 同一个标题以 items 为准（去重），其余待展开标题保留。
        val legacyPending = legacy.filterKeys { it !in items }
        val marks = runCatching {
            o["marks"]?.jsonObject?.mapNotNull { (node, v) ->
                val m = runCatching {
                    v.jsonObject.mapNotNull { (item, st) ->
                        val s = runCatching { st.jsonPrimitive.content }.getOrNull()
                        if (s != null && s in MARK_STATES) item to s else null
                    }.toMap()
                }.getOrNull().orEmpty()
                if (m.isEmpty()) null else node to m
            }?.toMap() ?: emptyMap()
        }.getOrDefault(emptyMap())
        Goal(
            id = id,
            title = title,
            created = o.strOrNull("created").orEmpty(),
            note = o.strOrNull("note"),
            items = items,
            legacyNodes = legacyPending,
            logCount = runCatching { o["log"]?.jsonArray?.size ?: 0 }.getOrDefault(0),
            excludedNodes = excludedNodes,
            excludedItems = excludedItems,
            marks = marks,
        )
    }
    // active 指向一个不存在的目标时按「没有激活目标」处理（不崩、不猜）
    val active = root.strOrNull("active")?.takeIf { a -> goals.any { it.id == a } }
    return GoalsFile(goals, active)
}

private fun JsonObject.strOrNull(key: String): String? =
    runCatching { this[key]?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() } }.getOrNull()
