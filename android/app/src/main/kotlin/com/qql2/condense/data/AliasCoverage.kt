package com.qql2.condense.data

/**
 * 别名的质量口径（S203）。
 *
 * 别名不是为了好看：它是**隐式提及**（S202）与检索的匹配源。一个节点只有标题时，
 * 正文里写「简称」「英文名」「旧称」都指不回它。所以「有没有别名」被当成一条
 * 可以数的质量指标，质检台首页直接给覆盖率和缺口清单。
 *
 * 判定很简单：**有任何一条非空别名就算覆盖**，不看条数——一条准确的别名就有用，
 * 十条近义词反而会让匹配变吵。这个口径与 Agent 的 `alias.list` 必须是同一份，
 * 否则「质检台说缺 3 个、Agent 说缺 2 个」，用户不知道该信谁。
 */
object AliasCoverage {

    /**
     * @param samples 已覆盖节点的样本（标题 → 别名串），给质检台「已有别名」那段用。
     * 只取前几条：这一栏是让人看见「别名长什么样」，不是清单。
     */
    data class Summary(
        val total: Int,
        val covered: Int,
        val missing: List<String>,
        val samples: List<Pair<String, String>>,
    ) {
        val missingCount: Int get() = missing.size
    }

    fun of(nodes: List<CondenseNode>, sampleLimit: Int = 5): Summary {
        val covered = nodes.filter { n -> n.aliases.any { it.isNotBlank() } }
        val missing = nodes
            .filter { n -> n.aliases.none { it.isNotBlank() } }
            .map { it.title }
            .filter { it.isNotBlank() }
            .sorted()
        return Summary(
            total = nodes.count { it.title.isNotBlank() },
            covered = covered.count { it.title.isNotBlank() },
            missing = missing,
            samples = covered
                .sortedBy { it.title }
                .take(sampleLimit)
                .map { it.title to it.aliases.filter { a -> a.isNotBlank() }.joinToString("、") },
        )
    }

    /**
     * 从质检台「让 Agent 补别名」带过去的任务文本。
     *
     * 写清三件事：先读清单、一次别贪多、口径是什么。不写这些，模型常见的两种走偏是
     * 「凭标题猜别名」（猜出来的近义词会把隐式提及带偏）和「一次提两百个节点」
     * （一张卡铺不下，用户也没法一条条看）。
     */
    fun agentTask(missing: Int): String = buildString {
        append("帮我给缺别名的节点补别名。先用 alias.list(full=1) 读清单，")
        append("再按「标题|别名1、别名2」提 alias.set。")
        append("这次先处理前 20 个")
        if (missing in 1..19) append("（库里一共缺 $missing 个）")
        append("。别名至少 2 个字，用别处会怎么称呼它——全称、缩写、英文名、旧称；")
        append("不要动词/形容词，也不能和其它节点的标题或别名重复。")
    }
}
