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
data class Goal(
    val id: String,
    val title: String,
    val created: String,
    val note: String?,
    /** 节点标题 → (条目 id → 3/2/1)。S75 起唯一可编辑的权重 */
    val items: Map<String, Map<String, Int>>,
    /** 旧文件的节点档（还没迁移时非空）。只在 `nodes` 的兜底里用得上 */
    val legacyNodes: Map<String, Int>,
    val logCount: Int,
) {
    /**
     * 节点档 = 派生值（该节点条目里的最高档）。
     *
     * 界面里「这个节点在目标里算第几档」的地方（脑图角标、列表排序）仍然问它——
     * 值跟以前一样，只是不能再手改。
     */
    val nodes: Map<String, Int> =
        if (items.isNotEmpty()) {
            items.mapValues { (_, m) -> m.values.max() }
        } else {
            legacyNodes
        }

    /** 还没迁移的旧目标：编辑条目之前必须先跑一次 goals_expand */
    val isLegacy: Boolean get() = items.isEmpty() && legacyNodes.isNotEmpty()

    /** 核心节点（节点档 = 3）：复习时最先该过的那批 */
    val core: List<String> get() = nodes.filterValues { it >= 3 }.keys.toList()

    fun itemWeight(node: String, item: String): Int? = items[node]?.get(item)

    /** 某节点下三档各几条：(核心, 相关, 了解) */
    fun counts(node: String): Triple<Int, Int, Int> {
        val m = items[node] ?: return Triple(0, 0, 0)
        return Triple(
            m.values.count { it >= 3 },
            m.values.count { it == 2 },
            m.values.count { it == 1 },
        )
    }

    /** 标了多少条（目标规模的真实口径） */
    val itemTotal: Int get() = items.values.sumOf { it.size }
}

data class GoalsFile(val goals: List<Goal>, val active: String?) {
    val activeGoal: Goal? get() = active?.let { id -> goals.firstOrNull { it.id == id } }

    companion object {
        val EMPTY = GoalsFile(emptyList(), null)
    }
}

/** 权重 → 人能读的档位。与 Web `LEVEL_LABEL = {3:'核心',2:'相关',1:'了解'}` 同值。 */
fun levelLabel(weight: Int): String = when {
    weight >= 3 -> "核心"
    weight == 2 -> "相关"
    weight == 1 -> "了解"
    else -> ""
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
        // 条目档（S75）：`items:{节点:{条目id:3}}`
        val items = runCatching {
            o["items"]?.jsonObject?.mapNotNull { (node, v) ->
                val m = runCatching {
                    v.jsonObject.mapNotNull { (item, w) ->
                        val weight = runCatching { w.jsonPrimitive.content.toInt() }.getOrNull()
                        // 只认 1/2/3，别的值直接丢——与内核同一条纪律
                        if (weight != null && weight in 1..3) item to weight else null
                    }.toMap()
                }.getOrNull() ?: return@mapNotNull null
                if (m.isEmpty()) null else node to m
            }?.toMap() ?: emptyMap()
        }.getOrDefault(emptyMap())
        // 旧节点档：只在没迁移时有用。两个来源同时存在时以条目为准（与内核一致）
        val legacy = runCatching {
            o["nodes"]?.jsonObject?.mapNotNull { (k, v) ->
                val w = runCatching { v.jsonPrimitive.content.toInt() }.getOrNull() ?: return@mapNotNull null
                k to w
            }?.toMap() ?: emptyMap()
        }.getOrDefault(emptyMap())
        Goal(
            id = id,
            title = title,
            created = o.strOrNull("created").orEmpty(),
            note = o.strOrNull("note"),
            items = items,
            legacyNodes = if (items.isEmpty()) legacy else emptyMap(),
            logCount = runCatching { o["log"]?.jsonArray?.size ?: 0 }.getOrDefault(0),
        )
    }
    // active 指向一个不存在的目标时按「没有激活目标」处理（不崩、不猜）
    val active = root.strOrNull("active")?.takeIf { a -> goals.any { it.id == a } }
    return GoalsFile(goals, active)
}

private fun JsonObject.strOrNull(key: String): String? =
    runCatching { this[key]?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() } }.getOrNull()
