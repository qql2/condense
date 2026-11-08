package com.qql2.condense.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * 一条待确认的写提案。
 *
 * 与 [WriteProposal]（节点对话里的 add_stmt/absorb）是同一个思路的两代：
 * 那个只会写陈述，这个带**完整的影响面描述**和**可校验的参数**。
 * 不合并成一个：节点对话的确认框只勾选陈述，Agent 的确认卡要显示关系变更、改名……
 * 两者 UI 完全不同，硬合并会逼出一堆 if。
 */
data class AgentProposal(
    /** 工具名，例如 stmt.absorb / edge.add */
    val op: String,
    /** 主要作用的节点 */
    val title: String,
    /** 一行标题：「融合「适用范围」的 3 条陈述」 */
    val headline: String,
    /** 具体改什么、影响什么（多行） */
    val detail: String,
    /** 原样参数，执行时用 */
    val args: Map<String, String>,
    /** 模型给的理由 */
    val why: String,
)

/** 一次工具调用。`why` 是模型自己的说明，展示在步骤条里。 */
data class ToolCall(val name: String, val args: Map<String, String>, val why: String = "")

/** 模型一条回复拆出来的两半：给人看的正文 + 要执行的调用。 */
data class AgentReply(val visible: String, val calls: List<ToolCall>)

/**
 * Agent 的文本协议（S120）。
 *
 * ## 为什么不用 function calling
 *
 * 1. **可回放**：提案是纯文本，能进单测 fixture、能存进会话、能脱离网关复盘。
 * 2. **不绑网关**：网关不一定支持 `tools` 字段；换网关就失效的东西不能进核心链路。
 * 3. **模型已经会了**：节点对话与 PC 端跑的就是 ```condense 围栏，提示词里教了两年。
 *
 * ## 与节点对话的兼容
 *
 * 节点对话的 `add_stmt`/`absorb` 在这里**不认**——Agent 用自己的 `tool`/`propose`。
 * 理由：Agent 的写操作必须带影响面，而 add_stmt 的语义是"往正文追加一句"，
 * 两者混在一个解析器里，迟早会把"追加"当成"融合"。
 */
object AgentProtocol {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /**
     * 收尾围栏可选（同 [Proposals]）：模型被 max_tokens 掐断时 JSON 已写完、
     * 收尾反引号没写。旧实现要求闭合，于是整块匹配不上、调用丢失。
     *
     * 也认 ```json：DeepSeek 这类模型常把结构化输出写成 json 围栏。
     * 放宽不等于放松——块里仍要有 `op` + `name` 才会被当成调用，纯数据展示解析不出来，
     * 会原样留在正文里。
     */
    private val FENCE = Regex(
        "```(?:condense|json)\\s*\\n?(.*?)(?:```|\\z)",
        setOf(RegexOption.DOT_MATCHES_ALL),
    )

    /** 把回复拆成「正文」与「调用」。坏块原样留在正文里——不许静默吞。 */
    fun parse(reply: String): AgentReply {
        if (!reply.contains("```condense") && !reply.contains("```json")) {
            return AgentReply(reply.trim(), emptyList())
        }
        val calls = mutableListOf<ToolCall>()
        val visible = FENCE.replace(reply) { m ->
            val call = parseCall(m.groupValues[1].trim())
            if (call == null) {
                m.value
            } else {
                calls += call
                ""
            }
        }
        return AgentReply(visible.replace(Regex("\n{3,}"), "\n\n").trim(), calls)
    }

    /** 单块解析。认 `op=tool`（只读）与 `op=propose`（写）。 */
    fun parseCall(raw: String): ToolCall? = runCatching {
        val o = json.parseToJsonElement(raw).jsonObject
        val op = str(o["op"]).trim()
        val name = str(o["name"]).trim()
        if (name.isEmpty()) return null
        val kind = when (op) {
            "tool", "propose" -> op
            // 未知 op（例如节点对话的 add_stmt）不认：静默转成别的操作比不做更糟
            else -> return null
        }
        val args = flatMap(o["args"] as? JsonObject)
        ToolCall(name = if (kind == "propose") name else name, args = args, why = str(o["why"]).trim())
    }.getOrNull()

    /**
     * 参数拍平：值一律成字符串，数组用换行连接。
     *
     * 为什么不用嵌套 Map：工具层只需要"取一个字符串"，嵌套结构会让每个工具都写一遍
     * 类型判断；而数组在我们这里只有一种语义（一组脚注 id），换行分隔足够且不会和内容冲突
     * （脚注 id 里不会有换行）。
     */
    private fun flatMap(o: JsonObject?): Map<String, String> {
        if (o == null) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for ((k, v) in o) {
            out[k] = when (v) {
                is JsonNull -> ""
                is JsonPrimitive -> v.content
                is JsonArray -> v.mapNotNull { e ->
                    (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
                }.joinToString("\n")
                else -> v.toString()
            }
        }
        return out
    }

    /** `JsonNull` 也是 `JsonPrimitive`：不处理会得到字面量 "null"。 */
    private fun str(el: JsonElement?): String = when (el) {
        null, is JsonNull -> ""
        is JsonPrimitive -> el.content
        else -> ""
    }
}

/**
 * ReAct 循环的**策略部分**（不含 IO、不含 Compose）——这样循环本身能被单测。
 *
 * 真正的循环在 `AgentScreen` 的协程里：它按 [next] 的判断决定继续还是收尾。
 * 把判据抽出来是因为"什么时候该停"最容易写出死循环或半途而废，
 * 而这两件事在 UI 里根本测不了。
 */
object AgentLoop {

    /** 一次任务里最多几轮工具调用。6 轮足够"概览 → 搜 → 读 → 再读 → 收尾"。 */
    const val MAX_STEPS = 6

    /** 累计观察字符上限。不是模型能力限制，是上下文预算——超了就开始丢早期证据。 */
    const val MAX_OBSERVE_CHARS = 12_000

    /** 停止原因，UI 要按它给不同文案（"到步数上限"和"做完了"不能长得一样）。 */
    enum class Stop { DONE, STEP_LIMIT, BUDGET }

    /**
     * 看完这一轮的调用之后，要不要再跑一轮。
     *
     * @param step 已经跑过的轮数（从 1 开始）
     * @param calls 本轮模型给出的调用数（0 = 它选择收尾）
     * @param seenChars 累计观察字符
     */
    fun stopReason(step: Int, calls: Int, seenChars: Int): Stop? = when {
        calls == 0 -> Stop.DONE
        step >= MAX_STEPS -> Stop.STEP_LIMIT
        seenChars >= MAX_OBSERVE_CHARS -> Stop.BUDGET
        else -> null
    }

    /** 观察的包装。前缀要固定，模型才知道这是工具结果而不是用户又说了一句。 */
    fun observe(name: String, result: String): String =
        "[工具结果 $name]\n" + AgentTools.clip(result)

    /** 步数上限的收尾话术：让模型知道为什么停，它才会把已有结论收好而不是硬编。 */
    fun stopNote(reason: Stop): String = when (reason) {
        Stop.STEP_LIMIT -> "（已达到本轮工具调用上限 ${MAX_STEPS} 步，请基于已有结果直接给结论）"
        Stop.BUDGET -> "（上下文快满了，请基于已有结果直接给结论，不要再调工具）"
        Stop.DONE -> ""
    }
}
