package com.qql2.condense.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * 从**被截断的 JSON** 里捞出已经完整收到的部分（S161 断点续传）。
 *
 * ## 为什么需要它
 *
 * 提取的回复是一个 JSON 对象：`{"nodes":[…],"edges":[…]}`。流式传输中途断掉时，
 * 收到的文字停在半路——可能是某个节点对象写到一半，也可能是某个字符串写到一半。
 *
 * 但**已经写完的那些节点是好的**。扔掉它们，等于把已经付过钱的推理扔掉：
 * 真机实测主力机一次提取在 272 秒后被系统掐断，那 272 秒里的几千个 token 白花，
 * 重试还从零再来一遍（这是修复前 `chat 第 2 次尝试` 把整个 body 重发一次的原因）。
 *
 * 所以要能回答两个问题：
 *
 * 1. **断在半路的 JSON 里，哪些元素是完整的？**（[salvage]）
 * 2. **把几段拼起来，怎么得到一个合法的 JSON？**（[assemble]）
 *
 * ## 为什么自己扫，不用 JSON 库
 *
 * `Json.parseToJsonElement` 遇到半截 JSON 直接抛异常——我们要的恰恰是「抛异常之前
 * 的那些完整部分」。库没有「解析到一半」的 API，只能自己扫。
 *
 * ## 扫描规则
 *
 * 模型的输出形状是固定的：`"nodes"` / `"edges"`，值是对象数组。所以：
 * 找到键 → 找到 `[` → 逐个扫顶层 `{…}`。对象内部可能还有嵌套的 `{`/`[` 和
 * 带转义的引号，所以要跟深度、跟字符串状态。
 *
 * 扫到一个元素就**当场验一次**它是不是合法 JSON 对象。
 * 不合法就**跳过它、继续看下一个**（模型写坏一个不该让后面几十个好节点陪葬）；
 * 只有扫不出闭合括号（= 真的被截断在这里）才停。
 *
 * ## 形状认不出的时候
 *
 * 模型不总按 `{"nodes":[…],"edges":[…]}` 给。它可能把整个 JSON 又包成一层字符串，
 * 或者包一层外壳（`{"result":"{…}"}`）。内核（core/src/extract.rs）认这两种，
 * 所以 [salvage] 也会把里面的东西拆出来再扫一遍。
 */
object PartialJson {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** 捞出来的结果。 */
    data class Salvaged(
        /** `"nodes"` 数组里**完整收到**的元素（每个是一个 JSON 对象原文）。 */
        val nodes: List<String> = emptyList(),
        /** `"edges"` 数组里完整收到的元素。 */
        val edges: List<String> = emptyList(),
        /** 整个回复是不是**完整**的 JSON。完整的话直接用原文，不用拼。 */
        val complete: Boolean = false,
    ) {
        val isEmpty: Boolean get() = nodes.isEmpty() && edges.isEmpty()
        val nodeCount: Int get() = nodes.size
    }

    /** 捞。`raw` 可以是完整的，也可以是被截断的。 */
    fun salvage(raw: String): Salvaged {
        if (raw.isBlank()) return Salvaged()
        val direct = scan(raw)
        if (direct.nodeCount > 0 || direct.edges.isNotEmpty()) return direct
        // 一个都没捞到：可能整段被当成**字符串**再给回来的（模型把 JSON 又包了一层引号），
        // 或者包了一层外壳（{"result":"{...}"}）。这两种内核都认，所以我们也要认。
        val inner = unwrapString(raw) ?: unwrapWrapper(raw)
        if (inner != null) {
            val s = scan(inner)
            if (s.nodeCount > 0 || s.edges.isNotEmpty()) return s
        }
        return direct
    }

    private fun scan(raw: String): Salvaged = Salvaged(
        nodes = elementsOf(raw, "nodes"),
        edges = elementsOf(raw, "edges"),
        complete = isCompleteObject(raw),
    )

    /** 整段是不是一个 JSON 字符串（`"{\"nodes\":[…]}"`）。 */
    private fun unwrapString(raw: String): String? = runCatching {
        val el = json.parseToJsonElement(raw.trim())
        if (el is JsonPrimitive && el.isString) el.content else null
    }.getOrNull()

    /** 外壳形状：找里面那个「像提取结果」的字符串值（`{"result":"{…}"}`）。 */
    private fun unwrapWrapper(raw: String): String? = runCatching {
        val el = json.parseToJsonElement(raw.trim())
        if (el !is JsonObject) return null
        el.values.filterIsInstance<JsonPrimitive>()
            .firstOrNull { it.isString && it.content.contains("\"nodes\"") }
            ?.content
    }.getOrNull()

    /**
     * 取出 `"key"` 数组里**完整**的元素。
     *
     * @param key 顶层键名（`nodes` / `edges`）
     */
    fun elementsOf(raw: String, key: String): List<String> {
        val arrStart = findArrayStart(raw, key) ?: return emptyList()
        val out = mutableListOf<String>()
        var i = arrStart + 1
        while (i < raw.length) {
            // 跳过元素之间的空白与逗号
            while (i < raw.length && (raw[i].isWhitespace() || raw[i] == ',')) i++
            if (i >= raw.length) break
            if (raw[i] == ']') break // 数组正常收尾了
            if (raw[i] != '{') break // 不是对象，形状不对，停了
            val end = scanObject(raw, i)
            if (end < 0) break // 截断在这个对象里
            val text = raw.substring(i, end)
            // 这个元素**不合法**（模型写错了字段或多了个逗号）→ **跳过它，继续看下一个**。
            // 不能停在这儿：后面还有几十个好节点，为一个写坏的就把整篇扔掉太亏。
            if (isJsonObject(text)) out.add(text)
            i = end
        }
        return out
    }

    /**
     * 拼一个合法的 JSON 对象：节点 + 边。
     *
     * 去重按**语义**而不是文本：节点按 `title`，边按 `from`+`to`+`type`。
     * 重试时模型很可能把已经给过的节点又说一遍——按文本去重挡不住（引文措辞差一个字
     * 就是另一个文本），按语义去重才挡得住。
     */
    fun assemble(nodes: List<String>, edges: List<String>): String {
        val ns = dedupeNodes(nodes)
        val es = dedupeEdges(edges)
        return buildString {
            append("{\"nodes\":[")
            ns.forEachIndexed { i, n -> if (i > 0) append(','); append(n) }
            append("],\"edges\":[")
            es.forEachIndexed { i, e -> if (i > 0) append(','); append(e) }
            append("]}")
        }
    }

    /** 节点去重：同 `title` 只留第一个。留第一个是因为**先到的更完整**（后面的可能是重说）。 */
    fun dedupeNodes(nodes: List<String>): List<String> {
        val seen = mutableSetOf<String>()
        val out = mutableListOf<String>()
        for (n in nodes) {
            val key = titleOf(n) ?: n
            if (!seen.add(key)) continue
            out.add(n)
        }
        return out
    }

    /** 边去重：同 `from`+`to`+`type` 只留一个。 */
    fun dedupeEdges(edges: List<String>): List<String> {
        val seen = mutableSetOf<String>()
        val out = mutableListOf<String>()
        for (e in edges) {
            val key = edgeKey(e) ?: e
            if (!seen.add(key)) continue
            out.add(e)
        }
        return out
    }

    /** 节点标题。拿不到就返回 null（调用方决定怎么办）。 */
    fun titleOf(element: String): String? = runCatching {
        json.parseToJsonElement(element).jsonObject["title"]?.toString()?.trim('"')
    }.getOrNull()

    /**
     * 一批节点元素的标题列表（去重、保序）。
     *
     * 续跑提示只需要**标题**：模型要知道的只是「哪些概念已经做完了」，
     * 剩下的它自己看原材料就知道。把整份 JSON（含每条陈述、每条引文）塞回提示词，
     * 实测那一下就是 11 万字符、3.7 万 token——把模型本该用来写内容的预算吃掉了。
     */
    fun titlesOf(elements: List<String>): List<String> {
        val seen = mutableSetOf<String>()
        val out = mutableListOf<String>()
        for (e in elements) {
            val t = titleOf(e) ?: continue
            if (!seen.add(t)) continue
            out.add(t)
        }
        return out
    }

    private fun edgeKey(element: String): String? = runCatching {
        val o: JsonObject = json.parseToJsonElement(element).jsonObject
        val from = o["from"]?.toString()?.trim('"').orEmpty()
        val to = o["to"]?.toString()?.trim('"').orEmpty()
        val type = o["type"]?.toString()?.trim('"').orEmpty()
        "$from $to $type"
    }.getOrNull()

    private fun isJsonObject(text: String): Boolean = runCatching {
        json.parseToJsonElement(text).jsonObject
        true
    }.getOrDefault(false)

    /** 整段是不是一个能解析的 JSON 对象。 */
    fun isCompleteObject(raw: String): Boolean = runCatching {
        json.parseToJsonElement(raw.trim()).jsonObject
        true
    }.getOrDefault(false)

    /**
     * 找 `"key"` 后面的 `[`。
     *
     * 只认「键 + 冒号 + `[`」这个组合：材料正文里也可能出现 `"nodes"` 这几个字，
     * 光找键名会找到正文里的假货。
     */
    private fun findArrayStart(raw: String, key: String): Int? {
        val needle = "\"$key\""
        var from = 0
        while (true) {
            val at = raw.indexOf(needle, from)
            if (at < 0) return null
            var i = at + needle.length
            while (i < raw.length && raw[i].isWhitespace()) i++
            if (i < raw.length && raw[i] == ':') {
                i++
                while (i < raw.length && raw[i].isWhitespace()) i++
                if (i < raw.length && raw[i] == '[') return i
            }
            from = at + needle.length
        }
    }

    /**
     * 从 `raw[start] == '{'` 开始扫一个完整对象。
     *
     * @return 对象闭合后的下标；被截断返回 -1。
     */
    private fun scanObject(raw: String, start: Int): Int {
        var depth = 0
        var inString = false
        var escaped = false
        var i = start
        while (i < raw.length) {
            val c = raw[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
            } else {
                when (c) {
                    '"' -> inString = true
                    '{', '[' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return i + 1
                    }
                    ']' -> {
                        depth--
                        if (depth <= 0) return -1 // 形状不对：对象没闭合就遇到 ]
                    }
                }
            }
            i++
        }
        return -1
    }
}
