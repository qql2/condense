package com.qql2.condense.data

/**
 * 隐式提及（S202）：在陈述正文、关系说明里，按**节点名 + 别名**找出提到别的节点的地方。
 *
 * 与显式关系的分工：
 * - 显式关系（`edges`）是用户/AI 明确连的边，**画在脑图上**；
 * - 隐式提及不产边、不动数据，只在文字上把命中的词染成可点的链接。
 *
 * 为什么不在提取时自动建边：句子里提到一个词，不等于这句话跟那个节点是哪种关系
 * （构成？上下级？提及？）。猜错方向会污染脑图，而「点一下跳过去」没有任何代价。
 *
 * ## 匹配口径（全部是可测的硬规则，不是启发式）
 *
 * 1. **节点名与别名同等对待**；同名/同别名指向多个节点时**不匹配**——宁可少一个链接，
 *    也不能把用户送到错的节点上。
 * 2. **最长优先**：`知识图谱` 与 `知识` 都命中时取长的。
 * 3. **ASCII 词边界**：`AI` 不能命中 `MAIN` 里的 `AI`（中文不设边界，中文没有分词空格）。
 * 4. **单字不匹配**：一个字的标题（「熵」）在正文里出现太频繁，全染成链接等于把正文毁掉。
 * 5. **排除当前节点自己**：在《知识图谱》的陈述里把「知识图谱」链回自己，点了没有信息增量。
 *
 * 这个对象是纯函数：不读盘、不看偏好，能被单测钉死。渲染在 `ui/MentionText.kt`。
 */
object Mentions {

    /** 一处命中：在原文里的 [start, end) 区间，点击跳到 [target]。 */
    data class Hit(val start: Int, val end: Int, val target: String)

    /**
     * 建好的索引。**按首字符分桶**：正文里每个字符只查一次桶，
     * 而不是对上千个节点各扫一遍正文（那个写法在千节点库上会让抽屉卡住）。
     */
    class Index internal constructor(
        private val buckets: Map<Char, List<Pattern>>,
        /** 索引里有多少个可用词（标题 + 别名，已去重）。给诊断/测试看。 */
        val size: Int,
    ) {
        /**
         * 在 [text] 里找提及。[exclude] 传当前节点标题（不链回自己）。
         *
         * 返回的区间互不重叠、按出现顺序排列。
         */
        fun find(text: String, exclude: String? = null): List<Hit> {
            if (text.isEmpty() || buckets.isEmpty()) return emptyList()
            val out = ArrayList<Hit>()
            var i = 0
            while (i < text.length) {
                val bucket = buckets[text[i].lowercaseChar()]
                if (bucket != null) {
                    var picked: Pattern? = null
                    for (p in bucket) {
                        if (i + p.text.length > text.length) continue
                        if (p.target == exclude) continue
                        if (!text.regionMatches(i, p.text, 0, p.text.length, ignoreCase = true)) continue
                        if (!boundaryOk(text, i, p)) continue
                        // 桶按长度降序，第一个通过的即最长
                        picked = p
                        break
                    }
                    if (picked != null) {
                        out += Hit(i, i + picked.text.length, picked.target)
                        i += picked.text.length
                        continue
                    }
                }
                i++
            }
            return out
        }
    }

    internal class Pattern(
        val text: String,
        val target: String,
        /** 首/尾是不是 ASCII 词字符：是的话要检查边界 */
        val headAscii: Boolean,
        val tailAscii: Boolean,
    )

    fun build(nodes: List<CondenseNode>): Index {
        // 同一个词指向多个节点 = 歧义。收齐之后再决定丢不丢，不能边加边覆盖
        // （那样最后一个节点会静默赢，链接指向谁取决于节点的遍历顺序）。
        val owners = LinkedHashMap<String, MutableSet<String>>()
        // 同一个词的大小写变体（`AI` / `ai`）只留第一次出现的写法做展示与匹配源
        val originals = LinkedHashMap<String, String>()
        for (n in nodes) {
            val title = n.title.trim()
            if (title.isEmpty()) continue
            for (raw in listOf(title) + n.aliases) {
                val word = raw.trim()
                // 单字不匹配：见类注释第 4 条
                if (word.length < 2) continue
                val key = word.lowercase()
                originals.getOrPut(key) { word }
                owners.getOrPut(key) { LinkedHashSet() }.add(title)
            }
        }
        val buckets = HashMap<Char, MutableList<Pattern>>()
        var size = 0
        for ((lower, targets) in owners) {
            if (targets.size != 1) continue
            val target = targets.first()
            // **存原词、不存 lower**：`lowercase()` 可能改变字符数（个别 Unicode），
            // 用 lower 去比原文会让命中区间的长度和正文对不上，链接就错位。
            val word = originals.getValue(lower)
            val p = Pattern(
                text = word,
                target = target,
                headAscii = isWordChar(word[0]),
                tailAscii = isWordChar(word[word.length - 1]),
            )
            buckets.getOrPut(word[0].lowercaseChar()) { ArrayList() }.add(p)
            size++
        }
        // 长度降序：find 里「第一个通过的即最长」。长的先试，短的兜底。
        buckets.values.forEach { list ->
            list.sortWith(compareByDescending<Pattern> { it.text.length }.thenBy { it.text })
        }
        return Index(buckets, size)
    }

    private fun boundaryOk(text: String, start: Int, p: Pattern): Boolean {
        if (p.headAscii && start > 0 && isWordChar(text[start - 1])) return false
        val end = start + p.text.length
        if (p.tailAscii && end < text.length && isWordChar(text[end])) return false
        return true
    }

    /** 与正则 `\w` 的 ASCII 部分同义：字母、数字、下划线。中文不算边界字符。 */
    private fun isWordChar(c: Char): Boolean =
        c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_'
}
