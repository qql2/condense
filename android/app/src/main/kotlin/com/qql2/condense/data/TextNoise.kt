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

            when {
                DIVIDER.matches(t) -> hits += Hit(no, Rule.DIVIDER, t)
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
