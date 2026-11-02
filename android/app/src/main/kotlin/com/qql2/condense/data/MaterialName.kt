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

    fun clean(s: String): String =
        s.replace(ILLEGAL, " ")
            .replace(SPACES, " ")
            .trim()
            .take(40)
            .trim()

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
        // 用户自己写了 .md/.txt 就照他的，不给他加一层 `.md.md`
        if (clean.endsWith(".md") || clean.endsWith(".txt")) return clean
        val stem = clean.ifBlank { "粘贴-$stamp" }
        return "$stem.md"
    }
}
