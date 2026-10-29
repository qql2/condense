package com.qql2.condense.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 学习目标（D27）：目标 × 节点 → 三档权重（3 核心 / 2 相关 / 1 了解）。
 *
 * 数据在 `knowledge/goals.json`，与 `nodes/` 同级——**目标不进图谱**：目标是此刻的
 * 意图，不是知识本身（混进节点会让候选/认可的语义变糊，PC 端拍板 A）。
 *
 * 手机端只读不写：新建/调整目标要 AI 起草 + 用户认可，那是 PC 端质检台的事，
 * 手机上一轮只做几次，不值得重做一遍界面。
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
    /** title → 权重（3/2/1）。展示按权重降序。 */
    val nodes: Map<String, Int>,
    val logCount: Int,
) {
    /** 核心节点（权重 3）：复习时最先该过的那批。 */
    val core: List<String> get() = nodes.filterValues { it >= 3 }.keys.toList()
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
        val nodes = runCatching {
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
            nodes = nodes,
            logCount = runCatching { o["log"]?.jsonArray?.size ?: 0 }.getOrDefault(0),
        )
    }
    // active 指向一个不存在的目标时按「没有激活目标」处理（不崩、不猜）
    val active = root.strOrNull("active")?.takeIf { a -> goals.any { it.id == a } }
    return GoalsFile(goals, active)
}

private fun JsonObject.strOrNull(key: String): String? =
    runCatching { this[key]?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() } }.getOrNull()
