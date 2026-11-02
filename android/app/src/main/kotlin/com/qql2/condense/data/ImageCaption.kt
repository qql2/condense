package com.qql2.condense.data

/**
 * 图片的文字替身（S36）。
 *
 * ## 问题
 *
 * 从网页全选复制，图片在纯文本里**整个消失**（浏览器只给文字），或者留下一个
 * `![说明](url)` 的空壳。而这个库只看文字：图里的信息要么没进来，要么变成一行噪声。
 *
 * ## 解法：只捞「图注」，不碰图本身
 *
 * 网页作者写在 `alt` 里的那行字，往往就是图注（"XREAL 三层渲染管线"）。
 * 那是一句**人写的、可引用的文字**——把它捞出来补进正文，图里的知识就至少有机会进库；
 * 而图片文件本身仍然不参与提取（引文要有行号，图没有）。
 *
 * ## 位置不猜
 *
 * HTML 里的 `<img>` 和纯文本里的位置对不上（纯文本里它根本不存在）。
 * 所以不猜它原本在第几段，只把图注**追加在末尾**，并标明「来自图片说明」。
 * 猜位置会让读者以为那句话在原文的那个位置——这是一种伪造。
 */
object ImageCaption {

    /** HTML 里所有 `alt` 文本，按出现顺序，去空去重（同一张图重复贴两次只留一条）。 */
    fun fromHtml(html: String?): List<String> {
        if (html.isNullOrBlank()) return emptyList()
        val out = LinkedHashSet<String>()
        Regex("""<img\b[^>]*>""", RegexOption.IGNORE_CASE).findAll(html).forEach { m ->
            val tag = m.value
            val alt = Regex("""\balt\s*=\s*("([^"]*)"|'([^']*)')""", RegexOption.IGNORE_CASE)
                .find(tag)
            // groupValues 里没参与匹配的分组是空串而不是 null：不能用 ?: 兜底，
            // 得显式判空（单引号 / 双引号两种写法各占一个分组）。
            val dq = alt?.groupValues?.getOrNull(2).orEmpty()
            val sq = alt?.groupValues?.getOrNull(3).orEmpty()
            val text = (if (dq.isNotBlank()) dq else sq)
                .trim()
                .replace(Regex("\\s+"), " ")
            // 只有标点/单个字的 alt 不是图注（很多站的 alt 就是文件名 `img_001`）
            if (text.length >= 2 && !text.matches(Regex("""(img|image|photo|pic)[_-]?\d*""", RegexOption.IGNORE_CASE))) {
                out.add(text)
            }
        }
        return out.toList()
    }

    /**
     * 把正文里 markdown 图片语法就地换成 `〔图：说明〕`。
     *
     * 这类文本是**自带的**（从 README / markdown 编辑器复制时就有），alt 也在里面，
     * 不需要 HTML，也不存在位置问题——直接原地换。
     *
     * @return (新文本, 换了几处)
     */
    fun inlineize(text: String): Pair<String, Int> {
        var n = 0
        val out = Regex("""!\[([^\]]*)]\([^)]*\)""").replace(text) { m ->
            n++
            val alt = m.groupValues[1].trim()
            if (alt.isEmpty()) "〔图〕" else "〔图：$alt〕"
        }
        return out to n
    }

    /** 末尾追加的图注段。带序号，方便用户和原文的图对上。 */
    fun appendix(captions: List<String>): String =
        if (captions.isEmpty()) "" else buildString {
            append("\n\n〔图片说明〕\n")
            captions.forEachIndexed { i, c -> append("${i + 1}. $c\n") }
        }
}
