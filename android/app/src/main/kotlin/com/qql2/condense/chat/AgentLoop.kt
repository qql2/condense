package com.qql2.condense.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject

/**
 * 一条待确认的写提案的数据定义在 [AgentSession.kt]（会话要落盘，它得可序列化）；
 * 这里只放协议与循环判据。
 *
 * 与 [WriteProposal]（节点对话里的 add_stmt/absorb）是同一个思路的两代：
 * 那个只会写陈述，这个带**完整的影响面描述**和**可校验的参数**。
 * 不合并成一个：节点对话的确认框只勾选陈述，Agent 的确认卡要显示关系变更、改名……
 * 两者 UI 完全不同，硬合并会逼出一堆 if。
 */

/** 一次工具调用。`why` 是模型自己的说明，展示在步骤条里。 */
data class ToolCall(val name: String, val args: Map<String, String>, val why: String = "")

/** 模型一条回复拆出来的两半：给人看的正文 + 要执行的调用。 */
data class AgentReply(
    val visible: String,
    val calls: List<ToolCall>,
    /**
     * 解析失败的工具块原文。**不往正文里糊**：那是给程序看的 JSON，人读它只是噪音。
     * 调用方把它塞进步骤条——想复盘的人展开能看到，不想看的人不会被干扰。
     */
    val broken: List<String> = emptyList(),
)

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

    /**
     * DeepSeek 的**原生**工具调用标记（DSML，S154）。
     *
     * 换端点/换模型后，模型可能不再写 ```condense，而是吐这个：
     *
     * ```
     * <|DSML| calls>
     * <|DSML| invoke name="condense">
     * {"op":"tool","name":"node.read","args":{"title":"甲"}}</|DSML| parameter>
     * </|DSML| invoke>
     * </|DSML| calls>
     * ```
     *
     * 里面的 JSON 与我们的协议**完全同形**，只是外壳换了。不认的代价不是"少一次调用"，
     * 是整轮静默失败：`calls` 为空 → 直接收尾；正文里还留一坨控制标记，用户看不懂。
     * 真机上表现为「AI 说它在读，但什么都没发生，连点三次继续都一样」。
     *
     * **竖线是全角的**（U+FF5C）：真机会话原文是 `<｜｜DSML｜｜ calls>`，截图上看像 ASCII。
     * 只匹配 ASCII 等于没修——这是从落盘 JSON 里逐字节对出来的，不是照截图猜的。
     *
     * 竖线的**条数也会漂**：S154 那批是单条，2026-12-05 这一轮是两条
     * （`<` + `｜｜` + `DSML` + `｜｜` + 空格 + `calls`），而且参数不是 JSON 而是原生
     * `<parameter name="title" string="false">`。见 [DSML_BAR] 与 [nativeJson]。
     *
     * 认一条不算修完：换端点/换版本后写法还会漂，所以 [DSML_BAR] 按 1~3 条匹配，
     * 标签名前的空格也一律可选。
     */
    private const val DSML_BAR = "[|\\uFF5C]{1,3}"

    private val DSML_CALLS = Regex(
        "<$DSML_BAR\\s*DSML\\s*$DSML_BAR\\s*calls\\s*>(.*?)" +
            "(?:</$DSML_BAR\\s*DSML\\s*$DSML_BAR\\s*calls\\s*>|\\z)",
        setOf(RegexOption.DOT_MATCHES_ALL),
    )

    /** 第 1 组 = invoke 自己的属性（`name="…"`），第 2 组 = 内容。 */
    private val DSML_INVOKE = Regex(
        "<$DSML_BAR\\s*DSML\\s*$DSML_BAR\\s*invoke([^>]*)>(.*?)" +
            "(?:</$DSML_BAR\\s*DSML\\s*$DSML_BAR\\s*invoke\\s*>|\\z)",
        setOf(RegexOption.DOT_MATCHES_ALL),
    )

    /** 原生参数：`<… parameter name="title" string="false">值</… parameter>`。 */
    private val DSML_PARAM = Regex(
        "<$DSML_BAR\\s*DSML\\s*$DSML_BAR\\s*parameter([^>]*)>(.*?)" +
            "(?:</$DSML_BAR\\s*DSML\\s*$DSML_BAR\\s*parameter\\s*>|\\z)",
        setOf(RegexOption.DOT_MATCHES_ALL),
    )

    /** 任何 DSML 标签本身（开/闭、parameter/calls/invoke）。残留一律从正文抹掉。 */
    internal val DSML_TAG = Regex("</?\\s*$DSML_BAR\\s*DSML\\s*[|\\uFF5C]{0,3}\\s*[^>]*>")

    /** 是否出现过 DSML 标记。别用 contains("<|DSML|")——竖线可能是全角，也可能两条。 */
    private val DSML_HEAD = Regex("<\\s*$DSML_BAR\\s*DSML")

    /**
     * 三反引号协议块：```condense / ```json 后面紧跟 `{"op":`（S266）。
     *
     * `(?:```|$)` 让它连**没写完**的块一起吃到文末——系统回收进程时落盘的就是这种半截块。
     * 只认 op 开头，是为了不误伤模型正常贴出来的 json 示例。
     */
    private val FENCE_OP = Regex(
        "```[ \\t]*(?:condense|json)[ \\t]*\\r?\\n?[ \\t]*\\{[ \\t]*\"op\"[\\s\\S]*?(?:```|$)",
    )

    /**
     * 第三种写法：XML 风格的 `<condense>{...}</condense>`（S154 真机第二轮实测）。
     *
     * 与三反引号分开处理：收尾符不一样（`</condense>` vs ` ``` `），塞进一个正则会把
     * 两种块的边界搅在一起。不认的后果同样是整块 JSON 糊在正文里。
     */
    // S255 真机（2026-12-16）：模型把 XML 围栏写成 `<condense` 后直接换行、收尾用 ```——
    // `<condense>` 的 `>` 丢了。整段工具 JSON 被当成正文糊在对话里，两个工具一步没跑。
    // 所以 `>` 改为可选（允许 `<condense\n{…}\n``` `），收尾同时认 `</condense>` 与反引号。
    private val XML_FENCE = Regex(
        "<condense\\s*>?\\s*\\n?(.*?)(?:</condense>|```|\\z)",
        setOf(RegexOption.DOT_MATCHES_ALL),
    )

    /** 把回复拆成「正文」与「调用」。坏块折成一行提示——**不许把 JSON 糊给用户**。 */
    fun parse(reply: String): AgentReply {
        // DSML 先摘：它可能整轮单独出现，也可能与围栏混用（同一轮里漂移过）。
        val (rest, dsml) = extractDsml(reply)
        val calls = mutableListOf<ToolCall>()
        val broken = mutableListOf<String>()
        for ((raw, call) in dsml) if (call == null) broken += raw else calls += call

        fun take(raw: String): Boolean {
            val call = parseCall(raw)
            if (call == null) {
                broken += raw
                return false
            }
            calls += call
            return true
        }

        val body = XML_FENCE.replace(rest) { m ->
            if (take(m.groupValues[1].trim())) "" else "（有一次工具调用格式有误，已跳过）"
        }
        if (!body.contains("```condense") && !body.contains("```json")) {
            return AgentReply(sanitize(body), calls, broken)
        }
        val visible = FENCE.replace(body) { m ->
            if (take(m.groupValues[1].trim())) "" else "（有一次工具调用格式有误，已跳过）"
        }
        return AgentReply(sanitize(visible), calls, broken)
    }

    /**
     * 摘出 DSML 块。外层 `calls` 只是分组，真正要解析的是里面每个 `invoke`；
     * 没有外层包裹的孤立 `invoke` 也认（模型被截断时常见）。
     *
     * @return 抹掉标记后的正文 + 每块的（原文, 解析结果）。null 结果由调用方记为 broken。
     */
    internal fun extractDsml(reply: String): Pair<String, List<Pair<String, ToolCall?>>> {
        if (!DSML_HEAD.containsMatchIn(reply)) return reply to emptyList()
        val found = mutableListOf<Pair<String, ToolCall?>>()

        fun take(attrs: String, inner: String) {
            // 先按"原生 XML 参数"解释；认不出再落回"块里是 JSON"的老写法（S172）
            nativeJson(attrs, inner)?.let { js ->
                found += js to parseCall(js)
                return
            }
            val raw = DSML_TAG.replace(inner, "").trim()
            if (raw.isEmpty()) return
            found += raw to parseCall(jsonSlice(raw))
        }

        val body = DSML_CALLS.replace(reply) { m ->
            val inner = m.groupValues[1]
            val invokes = DSML_INVOKE.findAll(inner).toList()
            if (invokes.isEmpty()) {
                take("", inner)
            } else {
                invokes.forEach { take(it.groupValues[1], it.groupValues[2]) }
            }
            ""
        }
        val rest = DSML_INVOKE.replace(body) { m ->
            take(m.groupValues[1], m.groupValues[2])
            ""
        }
        return rest to found
    }

    /** `name="x"` 这类属性。只认双引号：模型写单引号的情况还没见过，不猜。 */
    private val ATTR = Regex("([A-Za-z_:][\\w:.-]*)\\s*=\\s*\"([^\"]*)\"")

    private fun attrsOf(src: String): Map<String, String> =
        ATTR.findAll(src).associate { it.groupValues[1] to it.groupValues[2] }

    /**
     * 原生 invoke → 同形 JSON（S172）。
     *
     * 模型这一轮没把参数写成 JSON，而是 DeepSeek 原生那套：
     *
     * ```
     * <｜｜DSML｜｜ invoke name="graph.neighbors">
     * <｜｜DSML｜｜ parameter name="title" string="false">三层交换机</｜｜DSML｜｜ parameter>
     * </… invoke>
     * ```
     *
     * 旧实现只认 `name="condense"` + JSON 正文。这种块即使标记认得出来，也会被当成
     * "格式不对"丢掉：工具一步都没跑，用户看到的是 AI 说"我查一下"然后什么都没发生。
     * 转成 JSON 再交给 [parseCall]，校验、工具名归一、why 提取全部复用同一条路。
     *
     * @return 同形 JSON 文本；null = 不是这种写法（交给老路解析）
     */
    internal fun nativeJson(attrs: String, inner: String): String? {
        val name = attrsOf(attrs)["name"]?.trim().orEmpty()
        // `name="condense"` 是 S154 那套"外壳名"，正文才是 JSON——不能当工具名用
        if (name.isEmpty() || name == "condense") return null
        val params = DSML_PARAM.findAll(inner).toList()
        // 没有参数标签、块里却有正文 → 那是老写法，不能按原生解释
        if (params.isEmpty() && DSML_TAG.replace(inner, "").isNotBlank()) return null

        val args = buildJsonObject {
            for (m in params) {
                val a = attrsOf(m.groupValues[1])
                val key = a["name"]?.trim().orEmpty()
                if (key.isEmpty()) continue
                val text = m.groupValues[2].trim()
                // string="false" 是模型自己标的"这不是字符串"。按字面量认（数字/布尔/null）；
                // 认不出就退回字符串——宁可让内核按类型报错，也不要丢参数。
                put(
                    key,
                    if (a["string"].equals("false", ignoreCase = true)) {
                        literal(text)
                    } else {
                        JsonPrimitive(text)
                    },
                )
            }
        }
        return buildJsonObject {
            put("op", JsonPrimitive("tool"))
            put("name", JsonPrimitive(name))
            put("args", args)
        }.toString()
    }

    /** `"0.6"` → 数字、`"true"` → 布尔、`["a","b"]` → 数组；认不出就当字符串（不抛）。 */
    private fun literal(text: String): JsonElement =
        runCatching { Json.parseToJsonElement(text) }.getOrNull()
            ?.takeIf { it !is JsonObject }
            ?: JsonPrimitive(text)

    /**
     * 从一块文本里切出 JSON 本体：模型常在前后加一句人话（"参数如下："），
     * 直接 parse 会整块失败。切"第一个 { 到最后一个 }"就够了——块内不会有多余对象。
     */
    private fun jsonSlice(raw: String): String {
        val s = raw.indexOf('{')
        val e = raw.lastIndexOf('}')
        return if (s >= 0 && e > s) raw.substring(s, e + 1) else raw
    }

    /** 正文收尾：DSML 标签即使没配成块也不能露给用户；顺手收掉多余空行。 */
    private fun sanitize(text: String): String =
        DSML_TAG.replace(text, "").replace(Regex("\n{3,}"), "\n\n").trim()

    /**
     * 已经落盘的旧正文兜底（S172）。
     *
     * 修完解析器只保证**新的一轮**不再漏标记；会话文件里那几轮是坏版本写进去的，
     * 用户重新打开同一个节点还会原样看到它。所以读盘时过一道：
     * 整块标记（连里面的参数值）一起拿掉，剩下的才是人话。
     *
     * 只抹标记不乱改文字：正文里本来有说明的，一个字不动；整轮只有标记的，
     * 换一句如实说明——空气泡会让人以为 AI 没说话。
     */
    fun historyText(raw: String): String {
        // S266：旧版只认 DSML，真机上见过另一种残留——中途被杀时把**没写完**的
        // ```condense 围栏当正文落了盘，重开会话气泡里就是半截 {"op":"tool…。
        // 这里补一道围栏清理（只清「围栏里紧跟 {"op"」的协议块，正常 json 示例不动）。
        val fenced = FENCE_OP.replace(raw, "")
        val hadMark = fenced != raw || DSML_HEAD.containsMatchIn(fenced)
        if (!hadMark) return raw
        val kept = DSML_TAG.replace(DSML_INVOKE.replace(DSML_CALLS.replace(fenced, ""), ""), "")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
        return kept.ifBlank { "（这一轮的回复只有工具标记，没有正文；标记已隐藏）" }
    }

    /**
     * 流式中的可见正文（S251，参考 ChatGPT）。
     *
     * 流到一半时 `stream.state.text` 里既有正文也有**还没收尾的工具调用围栏/DSML**。
     * 原来的调试卡把原始输出原样摊开，用户会看到半截 JSON 在回答里长出来；ChatGPT
     * 的回复流里从来没有工具协议，只有正文（工具调用由上方状态行说）。
     *
     * 口径：取第一个工具块标记**之前**的正文；整段都是工具块时返回空串（界面只显示状态行）。
     * 不改原文（落盘仍用解析后的 `reply.visible`），纯展示裁切。
     */
    fun liveVisible(raw: String): String {
        val markers = listOf("```condense", "```json", "<condense", "<|DSML", "<｜DSML")
        val cut = markers.map { raw.indexOf(it) }.filter { it >= 0 }.minOrNull() ?: raw.length
        return DSML_TAG.replace(raw.substring(0, cut), "").trim()
    }

    /**
     * 格式没通过解析时的回灌提示（S154）。
     *
     * 之前 `calls` 为空就直接收尾：模型不知道自己写错了，用户看到的是"AI 说了话，
     * 但按钮没出现"。把形状直接给它，比让它猜一轮便宜得多。
     *
     * 注意**不复述**它写错的原文模板——那会把错误形状再喂回去。
     */
    fun repairHint(): String =
        "（上一轮的工具调用没有通过解析，系统一步都没执行。" +
            "请只用一个 ```condense 围栏重发必要的那一步，形状如下：\n" +
            "{\"op\":\"tool\",\"name\":\"node.read\",\"args\":{\"title\":\"节点标题\"},\"why\":\"为什么要读\"}\n" +
            "{\"op\":\"propose\",\"name\":\"stmt.move\",\"args\":{\"from\":\"源节点\",\"footnoteId\":\"读到的脚注 id\",\"to\":\"目标节点\"},\"why\":\"为什么要挪\"}\n" +
            "工具名用点号写法（node.read / graph.search / stmt.move），不要写成别的标记格式。）"

    /** 单块解析。认 `op=tool`（只读）与 `op=propose`（写）。 */
    fun parseCall(raw: String): ToolCall? {
        // 先原样解析；模型最容易犯的格式错误是括号不配对，修一次再试。
        // 修的是标点，不改任何字段——所以不会把"删 A"读成"删 B"。
        parseOne(raw)?.let { return it }
        val fixed = balanceJson(raw) ?: return null
        return parseOne(fixed)
    }

    private fun parseOne(raw: String): ToolCall? = runCatching {
        val o = json.parseToJsonElement(raw).jsonObject
        val op = str(o["op"]).trim()
        val declared = when (op) {
            "tool", "propose" -> op
            // 未知 op：可能它把工具名写进了 op（S154 线上写法 op=node_read）。
            // 只有下面归一后确实命中工具表才算数，add_stmt 这类仍然不认。
            else -> ""
        }
        val candidates = listOf(str(o["name"]).trim(), op)
            .flatMap { listOf(it, it.replace('_', '.')) }
            .filter { it.isNotEmpty() }
        val name = candidates.firstOrNull { it in AgentTools.READ || it in AgentTools.WRITE }
            // op 明说是 tool/propose 时，未知工具名照样往下走：让下游回
            // "未知工具「x」，可用…"这条观察，比整块丢掉有用
            ?: str(o["name"]).trim().takeIf { declared.isNotEmpty() }
            ?: return null
        val args = flatMap(o["args"] as? JsonObject).toMutableMap()
        // why 落在 args 里也是见过的写法：提出来，别把它当工具参数传给内核
        val why = str(o["why"]).trim().ifEmpty { args.remove("why").orEmpty().trim() }
        ToolCall(name = name, args = args, why = why)
    }.getOrNull()

    /**
     * 括号配平（纯函数，可单测）。
     *
     * 只做两件事：丢掉多余的右括号、补齐缺的右括号。字符串字面量里的括号不动——
     * 那是内容，改了就等于改数据。
     *
     * @return 修复后的文本；引号本身不闭合时返回 null（那种情况再怎么修都是猜）
     */
    internal fun balanceJson(raw: String): String? {
        val stack = ArrayDeque<Char>()
        val out = StringBuilder(raw.length + 4)
        var inStr = false
        var esc = false
        for (c in raw) {
            if (esc) {
                out.append(c)
                esc = false
                continue
            }
            when {
                c == '\\' && inStr -> {
                    out.append(c)
                    esc = true
                }
                c == '"' -> {
                    inStr = !inStr
                    out.append(c)
                }
                inStr -> out.append(c)
                c == '{' || c == '[' -> {
                    stack.addLast(c)
                    out.append(c)
                }
                c == '}' || c == ']' -> {
                    val want = if (c == '}') '{' else '['
                    if (stack.isNotEmpty() && stack.last() == want) {
                        stack.removeLast()
                        out.append(c)
                    }
                    // 多余的右括号直接丢：它几乎总是模型多敲了一下
                }
                else -> out.append(c)
            }
        }
        if (inStr) return null
        while (stack.isNotEmpty()) {
            out.append(if (stack.removeLast() == '{') '}' else ']')
        }
        return out.toString()
    }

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

    /**
     * 旧默认值（6 轮），只留给测试与文档对照。运行时用 [AgentLimits.maxSteps]：
     * 默认 0 = 不限，设置页可改。6 轮只够"概览 → 搜 → 读 → 再读 → 收尾"，
     * 真机查 5 个孤立节点时读到第 3 个就没了。
     */
    const val MAX_STEPS = 6

    /** 旧默认观察预算；运行时用 [AgentLimits.observeChars]，0 = 不限。 */
    const val MAX_OBSERVE_CHARS = 12_000

    /**
     * S265：兜底硬上限。
     *
     * 设置页的 maxSteps / observeChars 默认 0 = 不限，本意是「别把好活儿卡死」，
     * 真机上却等于**没有边界**：RMX3357（2026-12-19）对着「按系统建议处理」，
     * 2 分钟发出 6,599 次请求、上下文涨到 69 万字、13,198 条消息，
     * 最后进程被系统回收，会话里只剩用户那一句——用户看到的是「什么都没回」。
     * 所以无论设置填什么，循环都不得超过这两条线；用户填了更小的值就按用户的来。
     */
    const val HARD_MAX_STEPS = 40
    const val HARD_OBSERVE_CHARS = 80_000

    /**
     * 同一个只读工具在一个回合里被调到第 8 次，就不该再买一次。
     *
     * 原来只拦「工具名 + 参数完全一致」的第 3 次（见 AgentRunner 的 seenReadCalls），
     * 模型只要把 limit 从 1 改成 2、关键词多一个空格，就能一直转下去。
     * 这里按**工具名**计数：参数变了也是同一个工具在同一个库上打转。
     */
    const val SAME_TOOL_LIMIT = 8

    /** 设置值 > 0 就听用户的，否则落到硬上限。 */
    fun stepCap(setting: Int = AgentLimits.maxSteps): Int =
        if (setting > 0) setting else HARD_MAX_STEPS

    fun observeCap(setting: Int = AgentLimits.observeChars): Int =
        if (setting > 0) setting else HARD_OBSERVE_CHARS

    /** 哪个工具已经转到不该再转；没有就 null。 */
    fun sameToolExceeded(counts: Map<String, Int>, limit: Int = SAME_TOOL_LIMIT): String? =
        counts.entries.firstOrNull { it.value >= limit }?.key

    /**
     * 展示型参数：只决定「看多少」，不决定「查什么」。
     *
     * 同一个查询把 `limit` 从 1 改成 2，在 [callKey] 眼里仍然是同一件事。
     * 见下面的 S269 说明——这正是旧判据漏掉的整个类别。
     */
    private val SHAPE_ARGS = setOf("limit", "from", "full", "depth")

    /**
     * 一次调用的**查询身份**：同工具 + 同目标，忽略 [SHAPE_ARGS]。
     *
     * S269：真机那个 6,599 次请求的循环里，每一步都在换 `limit`（1→2→3→…），
     * 旧判据「工具名 + 参数完全一致」因此一次都没命中，模型自己还以为在「换个参数再试试」。
     * 判「是不是同一个查询」不能看它怎么问，要看它问的是不是同一件事。
     */
    fun callKey(name: String, args: Map<String, String>): String =
        name + "\u0000" + args.entries
            .filter { it.key !in SHAPE_ARGS }
            .sortedBy { it.key }
            .joinToString { "${it.key}=${it.value.trim()}" }

    /** 结果第一行、掐短：台账里只放得下这个。 */
    private fun brief(result: String, max: Int = 60): String =
        result.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }?.take(max) ?: "（空）"

    /** 一行台账：`- graph.search(q=别名,limit=1) → 没有命中「别名」的节点。` */
    fun ledgerLine(name: String, args: Map<String, String>, result: String): String {
        val a = args.entries
            .filter { it.value.isNotBlank() }
            .sortedBy { it.key }
            .joinToString(",") { "${it.key}=${it.value.trim().take(24)}" }
        return "- $name($a) → ${brief(result)}"
    }

    /**
     * 台账文本。条数超了就只留最近 [maxLines] 行，但**总数照实写**——
     * 模型因此知道"已经查过很多次了"，而不是以为这是第一次。
     */
    fun ledgerText(log: List<String>, maxLines: Int = 24): String {
        if (log.isEmpty()) return ""
        val shown = if (log.size <= maxLines) log else {
            listOf("- 另有 ${log.size - maxLines} 次调用已省略，本轮合计 ${log.size} 次") +
                log.takeLast(maxLines)
        }
        return shown.joinToString("\n")
    }

    /**
     * history 太长就折叠：首条留着（S139 的引用块/用户原话在那里），其余只留最近 [keep] 条，
     * 被折掉的工具往返换成一段**台账**——模型知道前面查过什么、结果是什么，但不必为它付 token。
     *
     * 不折叠的话每一轮都在原地 `history +=`，实测 13,198 条消息 / 694KB，
     * 真实网关要么 400（上下文超限）要么超时，两种结果在用户眼里都是「没回复」。
     *
     * S269：占位原来写的是「需要就重新查」。折叠刚把结果拿走，紧接着又鼓励它再查一遍——
     * 真机循环的直接推手就是这一句（模型确实"忘了"，也确实"重新查"了）。
     * 现在把已做过的调用连同结果摘要一起摆回去，并明说同一查询不要再问。
     */
    fun trimHistoryInPlace(
        history: MutableList<ChatMsg>,
        keep: Int = 24,
        ledger: List<String> = emptyList(),
    ) {
        if (history.size <= keep + 1) return
        val head = history.firstOrNull()
        val tail = history.subList(history.size - keep, history.size).toList()
        val dropped = history.size - 1 - keep
        val book = ledgerText(ledger)
        val note = buildString {
            append("（前面 $dropped 条工具往返已折叠，只留结论。")
            if (book.isNotBlank()) {
                append("本轮**已经做过**的调用与结果如下，这些都已经查过了：\n")
                append(book)
                append("\n同一个查询不要再问一次——换 limit、换词序、换近义词都是同一个查询。")
            }
            append("答案够写就直接写；真差一块，明确说要查什么。）")
        }
        history.clear()
        if (head != null) history += head
        history += ChatMsg("user", note)
        history += tail
    }

    /**
     * 同一个查询第二次出现时的观察文本（S269）。
     *
     * 以前这种情况要等它自己数满 3 次（且参数一字不差）才熔断，中间全是白花的钱。
     * 现在第一次重复就把"结果没变"摆到台面上，并把出路一起给它——
     * 只说「不要重复」的提示模型会绕（换个参数就当自己没重复）。
     */
    fun dupQueryNote(name: String, times: Int, prev: String): String =
        "（这个 $name 查询本轮已经是第 $times 次了，参数只换了看多少，库里没变，结果还是：\n" +
            "${brief(prev, 80)}\n" +
            "不要再调它。要么基于已有结果直接给结论，要么换一个维度（graph.audit / alias.list 之类）。）"

    /** 某一行台账的结果是不是「空的」。收尾时要用它说清"到底是没查到，还是没查完"。 */
    private fun isBlankResult(line: String): Boolean {
        val r = line.substringAfter("→", "")
        return r.contains("没有命中") || r.contains("没有要补的") || r.contains("0 条") ||
            r.contains("拿不到") || r.contains("（空）") || r.contains("没有这个节点")
    }

    /**
     * 这句话是不是「只汇报进度、没有结论」（S269）。
     *
     * 收尾时要拿模型说过的话当底稿，但它常常说的是「我先看一下」「还在查」——
     * 那不是交付物，用它当正文等于把熔断文案换个说法。太短的一律按进度处理。
     */
    fun looksLikeProgressOnly(text: String): Boolean {
        val t = text.trim()
        if (t.length < 8) return true
        val progress = listOf("先停在这里", "我继续查", "继续查一下", "还在查", "正在查", "我先看")
        return t.length < 60 && progress.any { t.contains(it) }
    }
    /**
     * 催促正文（S269）：模型只交了进度话时追加的那一句。
     *
     * 用户的原话是「用户交出去就有交付结果，而不是停下了熔断」，
     * 所以这里不能只写「请给结论」——要把结论该包含什么说清，否则它又回一句「我看一下」。
     */
    fun needConclusionNote(): String =
        "（这一轮没有结论。用户要的是能直接拿走的结果：查到了什么、没查到什么、下一步怎么走。" +
            "现在就写答案，不要再调工具，也不要写「我继续查」「我先看一下」。）"


    /**
     * 兜底结论（S269）：模型在收尾轮里也一个字没给时，用**本地事实**拼一段能交付的话。
     *
     * 这是用户那句「用户交出去就有交付结果，而不是停下了熔断」的最后一道保险。
     * 所以它必须有实质内容：查了几次、哪几次是空手、库里多大、下一步两条路怎么走。
     * 只写「已停止」的兜底等于没写——那正是要被替换掉的老行为。
     */
    fun fallbackConclusion(
        ledger: List<String>,
        blockedTool: String?,
        totalCalls: Int,
        scannedNodes: Int,
    ): String {
        val blank = ledger.count { isBlankResult(it) }
        val tool = blockedTool
            ?: ledger.lastOrNull()?.substringAfter("- ")?.substringBefore("(")
            ?: "工具"
        return buildString {
            if (ledger.isEmpty()) {
                append("这一轮没有拿到任何工具结果，所以没有可交付的结论。\n")
                append("再跑一次，或者告诉我具体要看哪个节点，我直接读它。")
                return@buildString
            }
            append("结论先说：")
            if (blank == ledger.size) {
                append("我调了 $totalCalls 次工具，**每一次都没有命中**。")
                append("这不是「还在查」，是这个说法在库里对不上——库里有 $scannedNodes 个节点。\n")
            } else if (blockedTool != null) {
                append("「$blockedTool」在同一个库上连着调了太多次，参数换了但库里没变，")
                append("我按已经拿到的结果收尾（本轮共 $totalCalls 次调用，其中 $blank 次空手）。\n")
            } else {
                append("本轮共 $totalCalls 次调用，其中 $blank 次空手，剩下的没有推出新东西。\n")
            }
            append("\n我查过的：\n")
            append(ledgerText(ledger, 12))
            append("\n\n下一步（说一句我就按这个跑）：\n")
            append("1. 给我一个库里真正出现过的说法或节点标题，我按标题读原文；\n")
            append("2. 让我换维度扫一遍（graph.audit / alias.list），先看清库里有什么再下结论。")
        }
    }

    /** 停止原因，UI 要按它给不同文案（"到步数上限"和"做完了"不能长得一样）。 */
    enum class Stop { DONE, STEP_LIMIT, BUDGET }

    /**
     * 看完这一轮的调用之后，要不要再跑一轮。
     *
     * @param step 已经跑过的轮数（从 1 开始）
     * @param calls 本轮模型给出的调用数（0 = 它选择收尾）
     * @param seenChars 累计观察字符
     */
    fun stopReason(
        step: Int,
        calls: Int,
        seenChars: Int,
        maxSteps: Int = AgentLimits.maxSteps,
        maxObserveChars: Int = AgentLimits.observeChars,
    ): Stop? = when {
        calls == 0 -> Stop.DONE
        maxSteps > 0 && step >= maxSteps -> Stop.STEP_LIMIT
        maxObserveChars > 0 && seenChars >= maxObserveChars -> Stop.BUDGET
        else -> null
    }

    /** 观察的包装。前缀要固定，模型才知道这是工具结果而不是用户又说了一句。 */
    fun observe(name: String, result: String): String =
        "[工具结果 $name]\n" + AgentTools.clip(result)

    /**
     * 一轮结束后把 [firstUser] 与 [assistant] 按正确顺序写进 history（S139）。
     *
     * `firstUser` 是**带引用块的完整用户输入**。以前它只作为 `ChatApi.chat` 的最后一个
     * user 参数出现一次；循环一进第二轮，user 被工具观察覆盖，引用块和用户原话就一起
     * 从上下文里消失——模型最终答复时什么都指不到，只会回「你没说要删哪个」。
     *
     * 只在第一轮插一次：重试、计划催办、步数收尾轮复用同一条，不重复。
     * 抽成纯函数是为了「引用块在不在第二轮上下文里」这件事能被一条测试锁住。
     */
    fun pinTurn(
        history: MutableList<ChatMsg>,
        firstUser: String,
        assistant: String,
        step: Int,
    ) {
        if (step == 1) history += ChatMsg("user", firstUser)
        history += ChatMsg("assistant", assistant)
    }

    /**
     * 这一轮是不是"模型只输出思考、正文一个字没有"。
     *
     * 判断放在纯函数里而不是 UI 里：这个失败模式会换说法（"只返回了思考过程"、
     * "reasoning only"），改判据时要能一条测试锁住，不是靠改 UI 里的一行 contains。
     */
    fun shouldRetryWithoutThinking(reason: String): Boolean =
        reason.contains("思考") || reason.contains("thinking", ignoreCase = true)

    /** 步数上限的收尾话术：让模型知道为什么停，它才会把已有结论收好而不是硬编。 */
    fun stopNote(reason: Stop, maxSteps: Int = AgentLimits.maxSteps): String = when (reason) {
        Stop.STEP_LIMIT -> "（已达到本轮工具调用上限 ${maxSteps.coerceAtLeast(0)} 步，请基于已有结果直接给结论）"
        Stop.BUDGET -> "（上下文快满了，请基于已有结果直接给结论，不要再调工具）"
        Stop.DONE -> ""
    }
}
