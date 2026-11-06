package com.qql2.condense.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * 一条「写入正文」的提案：AI 说完了，但它要改的那一步等学生点确认。
 *
 * 为什么要有这东西（S68）：提示词原来明写着「本轮是只读对话……你要改什么，就用文字说清
 * 该怎么改，让学生自己动手」。于是学生说「帮我整理并记到这个节点」，AI 规规矩矩只给了建议——
 * 它**没有违背指令，是指令本身把能力关掉了**。
 *
 * 现在给一条受控的写入通道：
 * - 模型输出 ```condense 提案块（与 PC 端同一个围栏，op 是 add_stmt / absorb）
 * - 手机端把块从正文里抹掉，在气泡下面长出一颗按钮
 * - 学生点按钮 → 走现有的「入正文」确认框（还能改勾选）→ 才真正写盘
 *
 * 为什么不让模型直接写：它会看错、会自己加料。写盘是不可撤销的知识变更，
 * **提议和执行必须分开**，这也是 PC 端动手模式一直以来的规矩。
 */
data class WriteProposal(
    /** 融合后的那一条陈述（不是原始输入照抄） */
    val text: String,
    /** 被这条新陈述取代的旧陈述脚注 id（空 = 纯追加） */
    val absorbs: List<String>,
    /**
     * 这条陈述的复习问句（S74）。
     *
     * 以前没有这个字段：写进正文的陈述只有一句话，复习时折叠态只能显示
     * 「这条没有问句，展开自己核对」——等于把答案当题目。提取流程（D22）一直是
     * 「一句话配一道题」，人工口述这条路漏了。
     */
    val question: String?,
)

object Proposals {

    /**
     * 收尾围栏是**可选**的（S80）。
     *
     * 提案放在回复最后，模型被 `max_tokens` 掐断时最常见的结果就是：JSON 已经写完了，
     * 收尾那三个反引号没来得及写。旧正则强制要求 ` ``` `，于是整块匹配不上、按钮不出现
     * ——用户看到 AI 说「我按你的说法写进去了」，却没有任何可以点的东西。
     * `\z` 让「一直写到结尾」也算一块；解析不了仍然原样留在正文里，不会静默吞掉。
     */
    private val FENCE = Regex("```condense\\s*\\n?(.*?)(?:```|\\z)", setOf(RegexOption.DOT_MATCHES_ALL))

    /**
     * 把回复拆成「给人看的正文」和「提案」。
     *
     * 坏块**直接丢掉而不是报错**：模型偶尔会多写一个逗号、或者把 absorbs 写成字符串。
     * 这种时候用户该看到的是一段正常的回答，而不是一个「解析失败」的红条 ——
     * 抓不到提案的代价只是「这一条要手动入正文」，比整段回复作废轻得多。
     */
    fun split(reply: String): Pair<String, List<WriteProposal>> {
        if (!reply.contains("```condense")) return reply to emptyList()
        val found = mutableListOf<WriteProposal>()
        val visible = FENCE.replace(reply) { m ->
            val prop = parse(m.groupValues[1].trim())
            if (prop == null) {
                // 解析不出来就**原样留着**：模型写了什么，用户有权看见。
                // 抹掉等于「它说了话，App 替你藏了」——比看到一段丑 JSON 糟。
                m.value
            } else {
                found.add(prop)
                ""
            }
        }
        // 抹掉块之后常留下连续空行，收一下
        return visible.replace(Regex("\n{3,}"), "\n\n").trim() to found
    }

    /**
     * `JsonNull` 也是 `JsonPrimitive`：直接取 `.content` 会得到字面量 `"null"`。
     * 模型写 `"text": null` 时，旧实现会真的把「null」这句话当成一条陈述给用户看；
     * `"question": null` 则会把复习问句变成 null。这里一律当「没给」。
     */
    private fun str(el: JsonElement?): String = when (el) {
        null, is JsonNull -> ""
        is JsonPrimitive -> el.content
        else -> ""
    }

    /** 单块解析。认 `add_stmt`（纯追加）与 `absorb`（覆盖 + 融合）。 */
    fun parse(raw: String): WriteProposal? = runCatching {
        val o = Json.parseToJsonElement(raw).jsonObject
        val body = str(o["text"]).trim()
        if (body.isEmpty()) return null
        // 问句缺失 / 为 null 都不算坏块：陈述本身是好的，照常给按钮，让用户在确认框里自己补。
        val question = str(o["question"]).trim().takeIf { it.isNotEmpty() }
        when (str(o["op"])) {
            "add_stmt" -> WriteProposal(body, emptyList(), question)
            "absorb" -> WriteProposal(
                body,
                (o["absorbs"] as? JsonArray)
                    ?.map { str(it).trim() }
                    ?.filter { it.isNotEmpty() }
                    .orEmpty(),
                question,
            )
            // 别的 op（rename / add_edge…）手机端没有对应写回，静默忽略：
            // 认了却做不了，等于给用户一个点了没反应的按钮。
            else -> null
        }
    }.getOrNull()
}
