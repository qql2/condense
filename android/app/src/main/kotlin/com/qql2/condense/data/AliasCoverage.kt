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
     * `covered` 只用来算覆盖率那一行（"12 / 40 个节点有别名"）。
     *
     * **不列已覆盖的节点**（S204）：质检台是待办清单，不是台账。已经有别名的节点
     * 在这页上没有下一步动作可做，列出来只会把真正的缺口挤下去——用户扫这页时
     * 要的是「还差谁」，不是「谁已经好了」。
     */
    data class Summary(
        val total: Int,
        val covered: Int,
        val missing: List<String>,
    ) {
        val missingCount: Int get() = missing.size
    }

    fun of(nodes: List<CondenseNode>): Summary {
        val covered = nodes.count { n -> n.title.isNotBlank() && n.aliases.any { it.isNotBlank() } }
        val missing = nodes
            .filter { n -> n.aliases.none { it.isNotBlank() } }
            .map { it.title }
            .filter { it.isNotBlank() }
            .sorted()
        return Summary(
            total = nodes.count { it.title.isNotBlank() },
            covered = covered,
            missing = missing,
        )
    }

    /**
     * 从质检台「让 Agent 补别名」带过去的任务文本。
     *
     * 写清三件事：先读清单、全部补完、口径是什么。不写这些，模型常见的两种走偏是
     * 「凭标题猜别名」（猜出来的近义词会把隐式提及带偏）和「只挑了清单开头几个就收工」
     * （缺口 40 个、实际补了 5 个，用户还得再点一次按钮）。
     *
     * **不分批**（S204）：以前这里写死「这次先处理前 20 个」，把「一次能做多少」的
     * 判断权钉在了手机上。Agent 自己有 REACT 循环，缺口一百个它也会按轮次拆开做，
     * 中途卡住会自己续——批次由它决定，不是由这句提示词决定。
     */
    fun agentTask(missing: Int, auto: Boolean = false): String = buildString {
        append("帮我给缺别名的节点补别名。先用 alias.list(full=1) 读清单，")
        append("再按「标题|别名1、别名2」提 alias.set。")
        if (missing > 0) append("清单里 $missing 个全部补完，")
        append("按你自己的节奏分批做，一批最多 60 个；")
        // S238：缺口超过一批时，必须写清「补完再读一次」——以前这句是反的
        // （清单这一次就够、别重复调），于是整库缺口永远只补到第一批就收工。
        append("补完一批立刻再调一次 alias.list(full=1) 拿下一批——补过的会自动从缺口消失，")
        append("直到它写「没有要补的」，不要只挑前面几个。")
        if (auto) append("这一轮 alias.set 会自动写入，不用等我确认，也不要停在第一批。")
        append("别名至少 2 个字，用别处会怎么称呼它——全称、缩写、英文名、旧称；")
        append("不要动词/形容词，也不能和其它节点的标题或别名重复。")
    }
}
