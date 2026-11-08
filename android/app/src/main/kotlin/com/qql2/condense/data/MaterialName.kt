package com.qql2.condense.data

/**
 * 材料文件名的规则（S31）。**只有这一份**。
 *
 * 名字是材料的身份：内核按名字判重，引文靠它把每条陈述对回原文
 * （提取提示词第一行就是「原材料文件：{name}」，模型把 name 抄进每条 citation）。
 * 所以「界面的默认名」「AI 起的结果」「提交前的兜底」必须走同一套清洗——
 * 两套规则会造出两个看起来一样、其实是两份的文件，而引文只会指向其中一个。
 */
object MaterialName {

    /** 路径分隔符与通配符：文件名里出现就得换掉，否则建文件直接失败或落到别处 */
    private val ILLEGAL = Regex("""[\\/:*?"<>|\n\r\t]""")
    private val SPACES = Regex("\\s+")

    /** 行首的 markdown 记号。粘来的文章第一行常常是「## 标题」，带着井号存成文件名很脏。 */
    private val LEAD = charArrayOf('#', '>', '-', '*', '·', '　')

    /**
     * 净化。**顺序有讲究**（S110）：
     *
     * 1. 非法字符换空格 → 合并空白；
     * 2. **去掉开头的点**：以点开头的文件名是隐藏文件，而材料列表按
     *    `startsWith(".")` 过滤系统文件——于是「用户/AI 起名 .xxx」的材料
     *    会从列表里彻底消失，看起来像「没导进去」；
     * 3. 按字符截断但要**避开代理对**：emoji 占两个 char，按 char 硬截会切出
     *    孤立代理，文件名落盘时变成乱码或直接失败；
     * 4. 去掉结尾的点和空格：Windows 会吃掉它们，同步到 PC 后名字就变了。
     */
    fun clean(s: String): String {
        val t = s.replace(ILLEGAL, " ")
            .replace(SPACES, " ")
            .trim()
            .trimStart('.')
            .trim()
        return takeChars(t, 40).trim().trimEnd('.', ' ').trimStart('.').trim()
    }

    /** 按 char 截断，但不切断代理对（切了会得到非法 UTF-16）。 */
    private fun takeChars(s: String, max: Int): String {
        if (s.length <= max) return s
        var end = max
        if (s[end - 1].isHighSurrogate()) end -= 1
        return s.substring(0, end)
    }

    /**
     * 从正文首行推一个默认名。
     *
     * 只在「用户没起名、AI 也不可用」时用它——它便宜、立刻有结果，
     * 但它不懂这篇文章讲什么。粘一整篇文章时第一行几乎总是标题，够用；
     * 粘一段中间截出来的话就不够用了，那是 AI 起名存在的理由。
     */
    fun fromFirstLine(text: String, stamp: String): String {
        val first = text.lineSequence()
            .map { it.trim().trimStart(*LEAD).trim() }
            .filter { it.isNotBlank() }
            // 纯图片占位不是标题（S36）：`〔图：架构图〕`、`![](a.png)` 拿来当文件名
            // 会变成「〔图：arch〕.md」这种谁也认不出的东西。跳过它，用下面那行。
            .filterNot { it.matches(Regex("""^〔图[^〕]*〕$""")) || it.matches(Regex("""^!\[.*]\(.*\)$""")) }
            .firstOrNull()
            .orEmpty()
        return finish(first, stamp)
    }

    /** 名字过一遍：非法字符换空格、补扩展名（默认 .md）。用户/AI 给的结果都走这里。 */
    fun finish(raw: String, stamp: String): String {
        val clean = clean(raw)
        // 用户自己写了 .md/.txt 就照他的，不给他加一层 `.md.md`。
        // **大小写不敏感**：`.MD` 在 Windows/macOS 上和 `.md` 是同一个扩展名，
        // 按大小写敏感去判会得到「读书笔记.MD.md」。
        val lower = clean.lowercase()
        if (lower.endsWith(".md") || lower.endsWith(".txt")) return clean
        // 只剩扩展名的输入（`.md` / `md`）不算名字，退回带时间戳的兜底
        val bare = lower.removePrefix(".").trim()
        val stem = if (clean.isBlank() || bare == "md" || bare == "txt") "粘贴-$stamp" else clean
        return "$stem.md"
    }
}
