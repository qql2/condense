package com.qql2.condense.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * AI 对**已有目标**的维护建议（S85）：只给「该补哪些节点」+ 一句判断依据。
 *
 * 与新建起草的 [DraftGoal] 分开：那边要 AI 起目标名 + 挑核心集，这边目标已经存在，
 * 而且用户裁决**只建议新增**，不许出现删除/移出。
 *
 * `add` 为空是**合法结果**（AI 认为这次不用补），不是解析失败——这两件事必须分开，
 * 否则「没有该补的」会被当成「AI 输出坏了，重试一次」。
 */
data class MaintainDraft(
    val add: List<String>,
    val why: String?,
)

object GoalMaintain {

    private val FENCE = Regex("```(?:json)?\\s*\\n?(.*?)(?:```|\\z)", setOf(RegexOption.DOT_MATCHES_ALL))

    /** `JsonNull` 也是 `JsonPrimitive`：直接取 `.content` 会拿到字面量 "null"（S80 的教训）。 */
    private fun str(el: JsonElement?): String = when (el) {
        null, is JsonNull -> ""
        is JsonPrimitive -> el.content
        else -> ""
    }

    /** 解析不出来返回 null，由界面提示重试；不猜、不替 AI 补内容。 */
    fun parse(raw: String): MaintainDraft? {
        val candidates = buildList {
            add(raw.trim())
            FENCE.find(raw)?.let { add(it.groupValues[1].trim()) }
            val i = raw.indexOf('{')
            val j = raw.lastIndexOf('}')
            if (i in 0 until j) add(raw.substring(i, j + 1))
        }
        for (c in candidates) {
            val d = runCatching {
                val o = Json.parseToJsonElement(c).jsonObject
                // 必须真的有 add 数组：缺字段不算「空建议」，算坏输出
                val arr = o["add"] as? JsonArray ?: return@runCatching null
                val add = arr.map { str(it).trim() }.filter { it.isNotEmpty() }.distinct()
                val why = str(o["why"]).trim().takeIf { it.isNotEmpty() }
                MaintainDraft(add, why)
            }.getOrNull()
            if (d != null) return d
        }
        return null
    }
}
