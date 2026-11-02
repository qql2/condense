package com.qql2.condense.data

/**
 * 原文里的「非知识行」检测（S35）。
 *
 * ## 为什么只做检测，不做删除
 *
 * 删原文违反这个库最基本的一条：**原文一个字节都不改**（引文靠它对回原文）。
 * 真正该被过滤的是「喂给模型的那一版」——把噪声行换成空行、**行号不动**，
 * 这样模型看不到噪声，引文仍然对得上原文。那一步在内核拼提示词时做才干净
 * （`prompt_parts` 里逐行判断），App 这一侧只负责**先让用户看见**：
 * 这篇有多少行是噪声、都是些什么。
 *
 * ## 为什么规则这么保守
 *
 * 误删一句知识句的代价，远大于留几行版权声明——前者是**内容损失**且事后无从发现，
 * 后者只是让模型多读两行。所以这里只认**明确的模式**，不做任何语义判断。
 * 认不出来的宁可放过。
 *
 * ## 输出口径
 *
 * [lines] 是**行号（1 起）**，和内核喂给模型的编号对齐，用户点开能直接对上。
 */
object TextNoise {

    enum class Rule(val label: String) {
        COPYRIGHT("版权 / 许可"),
        NAVIGATION("导航 / 引导语"),
        CHROME("网页控件 / 元信息"),
        BREADCRUMB("面包屑 / 栏目路径"),
        FOOTNOTE("脚注 / 注释标记"),
        IMAGE("图片占位"),
        URL("链接"),
        LOG("日志 / 时间戳行"),
        DIVIDER("分隔线 / 纯符号"),
        REPEAT("重复的页眉页脚"),
        TOO_SHORT("过短且无标点"),
    }

    data class Hit(val line: Int, val rule: Rule, val text: String)

    data class Report(
        val totalLines: Int,
        val hits: List<Hit>,
    ) {
        /** 被标为噪声的行数。 */
        val noiseLines: Int get() = hits.size

        /** 占比。空文档算 0，不要出现 NaN。 */
        val ratio: Double get() = if (totalLines <= 0) 0.0 else noiseLines.toDouble() / totalLines

        /** 图里的内容系统读不到，要单独说出来，不能混进「噪声」一锅烩。 */
        val images: Int get() = hits.count { it.rule == Rule.IMAGE }

        fun byRule(): List<Pair<Rule, Int>> =
            hits.groupBy { it.rule }.map { (r, l) -> r to l.size }.sortedByDescending { it.second }
    }

    private val COPYRIGHT = listOf(
        "版权", "版权所有", "all rights reserved", "copyright", "©", "(c)",
        "未经许可", "不得转载", "转载请注明", "本作品采用", "cc by", "license",
    )

    private val NAVIGATION = listOf(
        "点击", "扫码", "扫一扫", "关注我们", "关注公众号", "订阅", "分享到",
        "上一篇", "下一篇", "返回顶部", "回到顶部", "目录", "导航", "首页",
        "相关阅读", "推荐阅读", "更多精彩", "阅读原文", "加星标", "点赞", "在看",
    )

    /**
     * 网页控件与元信息。**这一组全是「从一个网页全选复制」才会带进来的东西**：
     * 登录/注册、分享到、责任编辑、来源、阅读量……它们在任何页面上都长这样，
     * 而且没有一个是知识。
     */
    private val CHROME = listOf(
        "登录", "注册", "分享到", "收藏", "评论区", "发表评论", "点赞", "举报",
        "字号", "打印", "复制链接", "责任编辑", "来源：", "作者：", "发布时间",
        "浏览量", "阅读量", "转载自", "原文链接", "扫码查看", "APP内打开",
    )

    /**
     * 英文网页的控件行（`Login / Register`、`Share to WeChat`、`Sign in`）。
     *
     * 用**词边界**匹配而不是 contains：`share` 出现在正文里太常见了
     * （"the share of GPU time"），而控件行是「短、且整行就是这个动作」。
     * 所以再加两条约束：整行 < 60 字、且没有任何中文句末标点。
     */
    private val CHROME_EN = Regex(
        """\b(login|log in|sign in|sign up|register|subscribe|newsletter|cookie|privacy policy|terms of service|share to|advertisement|sponsored)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** 面包屑：`首页 > 技术 > 正文`、`首页 › 教程 › 第三章`。特征是分隔符 + 没有句末标点。 */
    private val BREADCRUMB = Regex("""^(首页|主页|首页\s*[>›»/])|(\s*[>›»]\s*\S+\s*){2,}$""")

    /** 脚注记号：`[1]` 开头的行、`注：`、`* 原文如此`。`1.` 不算——那多半是正文的有序列表。 */
    private val FOOTNOTE = Regex("""^\s*(\[\d+]|注[:：]|注释[:：]|脚注|\*\s)""")

    /** markdown 图片 / HTML 图片。**它们会被算作「图片占位」，单独计数给人看**。 */
    private val IMAGE_MD = Regex("""!\[[^\]]*]\([^)]*\)""")
    private val IMAGE_HTML = Regex("""<img\b[^>]*>""", RegexOption.IGNORE_CASE)

    private val URL = Regex("""^(https?://|www\.)|\S+\.(com|cn|net|org|io)/\S*""", RegexOption.IGNORE_CASE)

    /** `[12:30:01]`、`2026-11-02 13:41`、`13:41:02` 开头的行：多半是构建 / 运行日志。 */
    private val LOG = Regex("""^\s*(\[\d{1,2}:\d{2}(:\d{2})?]|\d{4}-\d{2}-\d{2}[ T]\d{2}:\d{2}|\d{1,2}:\d{2}:\d{2})""")

    /** 全是符号 / 分隔线的行。 */
    private val DIVIDER = Regex("""^[\s\-=_*~#·•—–+.|/\\]+$""")

    /**
     * 扫一遍。
     *
     * @param text 原文（和 `raw/<name>` 一模一样的内容）
     */
    fun scan(text: String): Report {
        val lines = text.split('\n')
        val hits = mutableListOf<Hit>()
        // 「重复行」要先知道每行出现几次：页眉页脚的特征不是内容，是**反复出现**。
        val counts = HashMap<String, Int>()
        lines.forEach { raw ->
            val key = raw.trim()
            if (key.length in 2..40) counts[key] = (counts[key] ?: 0) + 1
        }

        lines.forEachIndexed { i, raw ->
            val t = raw.trim()
            if (t.isEmpty()) return@forEachIndexed
            val no = i + 1
            val lower = t.lowercase()

            val hasImage = IMAGE_MD.containsMatchIn(t) || IMAGE_HTML.containsMatchIn(t)
            when {
                // 图片行优先单独归类：它承载的信息（图里画了什么）**系统根本读不到**，
                // 混在「版权」里会让人以为只是一行垃圾。要单独说清楚。
                hasImage && t.length < 200 -> hits += Hit(no, Rule.IMAGE, t)
                DIVIDER.matches(t) -> hits += Hit(no, Rule.DIVIDER, t)
                FOOTNOTE.containsMatchIn(t) && t.length < 200 -> hits += Hit(no, Rule.FOOTNOTE, t)
                BREADCRUMB.containsMatchIn(t) && t.length < 80 -> hits += Hit(no, Rule.BREADCRUMB, t)
                CHROME.any { t.contains(it) } && t.length < 40 -> hits += Hit(no, Rule.CHROME, t)
                CHROME_EN.containsMatchIn(t) && t.length < 60 &&
                    t.none { it in "。！？；，" } -> hits += Hit(no, Rule.CHROME, t)
                COPYRIGHT.any { lower.contains(it) } && t.length < 80 ->
                    hits += Hit(no, Rule.COPYRIGHT, t)
                NAVIGATION.any { t.contains(it) } && t.length < 30 ->
                    hits += Hit(no, Rule.NAVIGATION, t)
                URL.containsMatchIn(t) && t.length < 120 && t.count { it == ' ' } < 8 ->
                    hits += Hit(no, Rule.URL, t)
                LOG.containsMatchIn(t) && t.length < 120 -> hits += Hit(no, Rule.LOG, t)
                // 重复行：短、且出现 >= 3 次。**不算正文段落**——正文段落不会一字不差重复三遍
                (counts[t] ?: 0) >= 3 && t.length <= 40 -> hits += Hit(no, Rule.REPEAT, t)
                t.length < 4 && t.none { it in "，。！？；：、,.!?;:" } ->
                    hits += Hit(no, Rule.TOO_SHORT, t)
            }
        }
        return Report(totalLines = lines.size, hits = hits)
    }
}
