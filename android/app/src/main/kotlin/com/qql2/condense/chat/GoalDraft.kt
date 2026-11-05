package com.qql2.condense.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * AI 起草的学习目标：一个短名 + 一批核心节点标题。
 *
 * 与 PC 端 `/api/goal/draft` 的输出格式一致（`{"title":…,"cores":[…]}`），
 * 提示词与节点清单拼法也来自 core，所以同一句话在两端挑出的核心集应该一致。
 */
data class DraftGoal(
    val title: String,
    val cores: List<String>,
)

object GoalDraft {

    private val FENCE = Regex("```(?:json)?\\s*\\n?(.*?)```", setOf(RegexOption.DOT_MATCHES_ALL))

    /**
     * 解析模型输出。**容错与 PC 一致**：模型经常把 JSON 裹进 ```json 围栏，
     * 也偶尔在前后写两句解释——剥掉围栏、从第一个 `{` 截到最后一个 `}` 再试一次。
     *
     * 解析不出来返回 null，由界面提示「重试一次」，不猜。
     */
    fun parse(raw: String): DraftGoal? {
        val candidates = buildList {
            add(raw.trim())
            FENCE.find(raw)?.let { add(it.groupValues[1].trim()) }
            val i = raw.indexOf('{')
            val j = raw.lastIndexOf('}')
            if (i in 0 until j) add(raw.substring(i, j + 1))
        }
        for (c in candidates) {
            val g = runCatching {
                val o = Json.parseToJsonElement(c).jsonObject
                val title = o["title"]?.jsonPrimitive?.content?.trim().orEmpty()
                val cores = o["cores"]?.jsonArray
                    ?.mapNotNull { runCatching { it.jsonPrimitive.content.trim() }.getOrNull() }
                    ?.filter { it.isNotEmpty() }
                    .orEmpty()
                if (title.isEmpty() || cores.isEmpty()) null else DraftGoal(title, cores)
            }.getOrNull()
            if (g != null) return g
        }
        return null
    }
}
