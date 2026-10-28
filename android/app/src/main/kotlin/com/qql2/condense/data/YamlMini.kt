package com.qql2.condense.data

import java.util.TreeMap

/**
 * yaml_mini —— 节点文件 frontmatter 的 YAML 子集解析器（Kotlin 版）
 *
 * 从 Rust `src/yaml_mini.rs` 逐条平移（该项目又从 `lib/yaml_mini.ts` 平移而来）。
 * 支持的范围就是节点文件真实用到的那些：
 *
 *   key: 标量                      （字符串 / 数字 / 布尔 / null）
 *   key: {a: 1, b: "x"}           （流式映射，一层）
 *   key:                          （后接列表）
 *   - {a: 1, b: 2}                （流式映射列表项）
 *   - 标量                         （字符串列表项）
 *   - a: 1                        （块式映射列表项，可多行缩进续键——容忍手改）
 *   注释：整行 # 开头；行内 " #" 之后视为注释
 *
 * **刻意不做**：多级嵌套、锚点引用、多行字面量、tag。碰到就抛错——
 * 让格式漂移在第一时间暴露，而不是被静默吞掉。这条纪律比"容错"重要：
 * 一个静默吞掉字段的解析器，比一个报错的解析器难查一百倍。
 *
 * 为什么不用 SnakeYAML / kaml：
 * 1. 它们接受完整 YAML，于是「格式漂移」不会被发现（比如误写成嵌套列表也能读）；
 * 2. 语义上必须和 Rust 版**逐字节一致**，第三方库的边角行为（null 判定、数字解析、
 *    引号剥离）不保证一致，而两份实现一旦分歧，同一个 md 在手机和 PC 上会显示成两样。
 */
sealed interface YamlValue {
    data class Str(val v: String) : YamlValue
    data class Num(val v: Double) : YamlValue
    data class Bool(val v: Boolean) : YamlValue
    data object Null : YamlValue
    data class Seq(val items: List<YamlValue>) : YamlValue

    /** 映射。用 TreeMap 保持键序，和 Rust 的 BTreeMap 一致（写回时输出稳定）。 */
    data class Mapping(val entries: TreeMap<String, YamlValue>) : YamlValue
}

class YamlException(message: String) : Exception(message)

private fun newMap(): TreeMap<String, YamlValue> = TreeMap<String, YamlValue>()

/** 找 " #"（前面必须有空白）；引号内的 # 不算 */
private fun stripComment(s: String): String {
    var inS = false
    var inD = false
    var prev: Char? = null
    for (i in s.indices) {
        val c = s[i]
        val p = prev
        prev = c
        if (c == '\'' && !inD) {
            inS = !inS
        } else if (c == '"' && !inS) {
            inD = !inD
        } else if (c == '#' && !inS && !inD && p != null && p.isWhitespace()) {
            return s.substring(0, i)
        }
    }
    return s
}

/** 按顶层逗号切分（尊重引号与花括号） */
private fun splitTop(s: String): List<String> {
    val out = mutableListOf<String>()
    var depth = 0
    var inS = false
    var inD = false
    val cur = StringBuilder()
    for (c in s) {
        if (c == '\'' && !inD) inS = !inS
        if (c == '"' && !inS) inD = !inD
        if (!inS && !inD) {
            if (c == '{' || c == '[') depth++
            if (c == '}' || c == ']') depth--
            if (c == ',' && depth == 0) {
                out.add(cur.toString().trim())
                cur.clear()
                continue
            }
        }
        cur.append(c)
    }
    if (cur.toString().trim().isNotEmpty()) out.add(cur.toString().trim())
    return out
}

/** 数字：^-?\d+(\.\d+)?$（\d 只认 ASCII，与 JS / Rust 一致） */
private fun isNumber(s: String): Boolean {
    var i = 0
    if (i < s.length && s[i] == '-') i++
    val intStart = i
    while (i < s.length && s[i] in '0'..'9') i++
    if (i == intStart) return false
    if (i < s.length && s[i] == '.') {
        i++
        val fracStart = i
        while (i < s.length && s[i] in '0'..'9') i++
        if (i == fracStart) return false
    }
    return i == s.length
}

/** 单趟反转义：`\'` `\"` `\\` → 对应字符 */
private fun unescape(s: String): String {
    val out = StringBuilder()
    var i = 0
    while (i < s.length) {
        if (s[i] == '\\' && i + 1 < s.length && (s[i + 1] == '\'' || s[i + 1] == '"' || s[i + 1] == '\\')) {
            out.append(s[i + 1])
            i += 2
        } else {
            out.append(s[i])
            i++
        }
    }
    return out.toString()
}

fun parseScalar(raw: String): YamlValue {
    val s = raw.trim()
    if (s.isEmpty()) return YamlValue.Null
    if (s == "null" || s == "~") return YamlValue.Null
    if (s == "true") return YamlValue.Bool(true)
    if (s == "false") return YamlValue.Bool(false)
    if (isNumber(s)) return YamlValue.Num(s.toDoubleOrNull() ?: 0.0)
    if (s.length >= 2 && ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'")))) {
        return YamlValue.Str(unescape(s.substring(1, s.length - 1)))
    }
    return YamlValue.Str(s)
}

/** 是否形如 `{...}` */
fun isFlowMap(s: String): Boolean {
    val t = s.trim()
    return t.startsWith("{") && t.endsWith("}")
}

fun parseFlowMap(raw: String): TreeMap<String, YamlValue> {
    val t = raw.trim()
    if (!(t.startsWith("{") && t.endsWith("}"))) throw YamlException("不是流式映射: $raw")
    val inner = t.substring(1, t.length - 1)
    val out = newMap()
    for (part in splitTop(inner)) {
        if (part.isEmpty()) continue
        val i = part.indexOf(':')
        if (i < 0) throw YamlException("流式映射项缺少冒号: $part")
        val k = part.substring(0, i).trim().trim('"', '\'')
        out[k] = parseScalar(part.substring(i + 1))
    }
    return out
}

private class Line(val indent: Int, val content: String, val lineNo: Int)

private fun toLines(text: String): List<Line> {
    val out = mutableListOf<Line>()
    text.split('\n').forEachIndexed { i, raw ->
        val noComment = stripComment(raw)
        val trimmed = noComment.trimStart()
        val indent = noComment.length - trimmed.length
        if (trimmed.isNotEmpty()) out.add(Line(indent, trimmed, i + 1))
    }
    return out
}

/** 顶层键值切分：`^([^:]+):(.*)$` */
private fun splitKv(s: String): Pair<String, String>? {
    val i = s.indexOf(':')
    if (i <= 0) return null
    return s.substring(0, i).trim() to s.substring(i + 1).trim()
}

/** 解析 frontmatter 文本（不含首尾 --- 行） */
fun parseYaml(text: String): TreeMap<String, YamlValue> {
    val lines = toLines(text)
    val out = newMap()
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val kv = splitKv(line.content)
        if (kv == null || line.indent != 0) {
            throw YamlException("第 ${line.lineNo} 行不是顶层键值: ${line.content}")
        }
        val (key, rest) = kv
        if (rest.isNotEmpty()) {
            when {
                rest == "[]" -> out[key] = YamlValue.Seq(emptyList())
                rest.startsWith("[") ->
                    throw YamlException("第 ${line.lineNo} 行：暂不支持非空流式列表，请用 - 逐行写")
                isFlowMap(rest) -> out[key] = YamlValue.Mapping(parseFlowMap(rest))
                else -> out[key] = parseScalar(rest)
            }
            i++
            continue
        }
        // 行内无值：必须跟列表（列表项 - 可顶格也可缩进，规范输出为顶格）
        i++
        val items = mutableListOf<YamlValue>()
        while (i < lines.size && lines[i].content.startsWith("-")) {
            val item = lines[i]
            val body = item.content.substring(1).trim()
            if (body.isEmpty()) throw YamlException("第 ${item.lineNo} 行：暂不支持列表项换行")
            if (isFlowMap(body)) {
                items.add(YamlValue.Mapping(parseFlowMap(body)))
                i++
            } else {
                val inner = splitKv(body)
                if (inner != null) {
                    // 块式映射列表项：- key: v，后续键以相同缩进续行
                    val map = newMap()
                    map[inner.first] = parseScalar(inner.second)
                    val base = item.indent
                    i++
                    while (i < lines.size && lines[i].indent > base && !lines[i].content.startsWith("-")) {
                        val kv2 = splitKv(lines[i].content)
                            ?: throw YamlException("第 ${lines[i].lineNo} 行无法解析: ${lines[i].content}")
                        map[kv2.first] = parseScalar(kv2.second)
                        i++
                    }
                    items.add(YamlValue.Mapping(map))
                } else {
                    items.add(parseScalar(body))
                    i++
                }
            }
        }
        out[key] = YamlValue.Seq(items)
    }
    return out
}

/* ── 便利取值（对应 Rust 里的 as_str / num_field / fm_to_edges 等） ── */

fun YamlValue.asStrOrNull(): String? = (this as? YamlValue.Str)?.v

fun YamlValue.asMapOrNull(): TreeMap<String, YamlValue>? = (this as? YamlValue.Mapping)?.entries

fun YamlValue.asSeqOrNull(): List<YamlValue>? = (this as? YamlValue.Seq)?.items
