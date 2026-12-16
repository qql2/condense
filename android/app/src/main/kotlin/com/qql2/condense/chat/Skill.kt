package com.qql2.condense.chat

/**
 * Skill：一段「这件事该怎么做」的说明 + 它要用的工具（S213 / S214）。
 *
 * ## 为什么要有它
 *
 * Agent 的系统提示词是**通用**的（怎么调工具、怎么写块、不许编 id）。但「补齐学习目标」
 * 和「查重复」这两种活的做法完全不同：前者要一次 goal.batch 写完、宁多勿缺；
 * 后者要先跑诊断、按判据判断、一次最多提 3 条。把这些全塞进 system prompt，
 * 每一轮都要读一遍用不上的那部分，还会互相干扰。
 *
 * 所以做法按**场景**切开，用户点一下才注入——这就是 Skill。
 *
 * ## 三种寿命（决定它怎么注入）
 *
 * | 寿命 | 怎么进提示词 | 例子 |
 * |---|---|---|
 * | [alwaysOn] 常驻 | 每轮都在 system 里，与是否引用无关 | 目标管理 |
 * | 被引用 | 进用户消息的 `[本轮启用的 Skill]` 段，发完即撤 | 查重复 / 结构体检 |
 * | 已下线 | 只在历史会话里留一句简介，不编做法 | — |
 *
 * 为什么「目标管理」必须常驻：用户可以直接说「把新学的补进来」而不碰这排 Tab
 * （首页的示例问题里就有这一条）。如果它的步骤只写在 Skill 里、没人引用就不出现，
 * 那就等于把 S199/S201 修好的行为又退回去——而用户只会看到「它又开始拆卡了」。
 *
 * 常驻的代价是**改它会改变全局行为**，所以 [body] 的注释里写清了它管什么。
 *
 * ## 和 [Quote] 的关系
 *
 * Quote 指的是**对象**（要改哪一条陈述），Skill 指的是**做法**。两者都装在 [QuoteBasket]，
 * 因为生命周期一样：界面上点选 → 随下一句话发出 → 发完不再挂着。区别在提示词里的段：
 * 对象段说「改谁」，Skill 段说「怎么做」。
 *
 * ## 加一个新 Skill 要守的四条
 *
 * 1. **正文只写这套工具真有的能力**。写「可以新建目标」而工具没有，模型就会假装能建，
 *    用户点完发现什么都没发生——比不写更糟。
 * 2. **写短**。常驻的那几条每轮都进上下文，一段两百字就是一次真实开销。
 * 3. **id 一旦发出去就别改**：它落在旧会话的 `quotes[].id` 里。
 * 4. **[tools] 只写真的存在的工具名**（`SkillTest` 会对 `AgentTools.READ/WRITE` 核一遍）。
 *    它是「本轮重点」不是白名单——对话里用户随时会转向，收窄工具只会让模型张口拒绝。
 */
data class Skill(
    /** 稳定 id（落盘在 `Quote.id` 里） */
    val id: String,
    /** 输入栏那颗胶囊上的字 */
    val title: String,
    /** 引用条里的第二行说明：一句话说清它干什么 */
    val hint: String,
    /** 注入提示词的正文 */
    val body: String,
    /**
     * 这一套做法要用的工具（read + write 名字）。
     *
     * 用途是**点名**：被引用时提示词里写一行「本轮重点工具：…（其它工具仍可用）」。
     * 26 个工具摊在眼前时，模型会挨个试；点名之后它直接从对的那个开始。
     * **不是白名单**：不收窄可用工具，否则用户随口一句「顺便看看重复」就会得到「我做不到」。
     */
    val tools: List<String> = emptyList(),
    /**
     * 常驻：true = 每轮都进 system，与是否被引用无关。
     *
     * 只有「用户很可能不点 Tab 也会要求做」的事才配常驻。放多了就把上下文挤回去了。
     */
    val alwaysOn: Boolean = false,
) {

    /** 把它变成一条可进引用篮的引用。 */
    fun quote(): Quote = Quote(
        kind = QuoteKind.SKILL,
        // node 留空：Skill 不属于任何节点。留成 id 会让「引用条」把 id 当节点名显示
        node = "",
        id = id,
        label = title,
        // 原文放 hint：万一哪天 Skill 被下线（代码里没了），提示词仍能靠这一句说明它想干什么，
        // 而不是只剩一个读不懂的 id
        text = hint,
    )
}

/**
 * 内置 Skill 清单。
 *
 * 顺序 = 输入栏上面的排列顺序。**按使用频率排**：目标管理几乎天天用（补目标、调条目），
 * 结构体检和跨库搬运是偶尔的活，放在后面滚一下就能找到。
 */
object Skills {

    /**
     * 目标管理：补齐 / 移出 / 调节条目。**常驻**。
     *
     * 这段正文原来写在 `AgentTools.catalog()` 里（S199/S201 两轮修出来的），S214 搬到这里，
     * 并把 catalog 里那份删掉——同一套口径只能有一份，否则要两处一起改才不打架，
     * 而人只会改一处。
     *
     * 正文里那几条不是修辞，每条都对应一次真机上被用户看见的失败：
     * - 「不要只让用户去面板」：模型以前会回「请去目标面板补齐」，等于没干；
     * - 「一次做完不要拆卡」：拆成几批 = 用户点几次确认、还得自己记住上下文；
     * - 「标题逐字复制」：带 * 或连接数会被内核整批拒掉。
     */
    val GOAL = Skill(
        id = "goal",
        title = "目标管理",
        hint = "补齐 / 移出 / 挑条目",
        alwaysOn = true,
        tools = listOf(
            "goal.list", "goal.candidates", "goal.items", "goal.create",
            "goal.batch", "goal.items.add", "goal.remove", "goal.items.drop",
        ),
        body = """
目标管理（补齐 / 移出 / 起草）：操作对象是学习目标，不是节点内容。
- 补齐**你自己做，别让用户找面板**：用户说「把新学的补进来」时，goal.list() 看边界 +
  goal.candidates(full=1) 拿候选标题，挑出该补的提一个 goal.batch。口径**宁多勿缺**：
  卡上能取消，你漏的他看不见。
- **一次做完，不要拆卡**：这一轮要补的全部节点（几十个、几百个都一样）写进**同一个**
  goal.batch / goal.items.add，一张卡只确认一次；不要「先补 10 个、等确认、再补下一批」，
  也不要按数量拆成几张卡。卡的折叠只是显示，勾选默认覆盖全部行。
- 条目级同理：各调一次 goal.items(title) 拿 id，再一个 goal.items.add 全提；别一条条提。
- 标题从候选清单**逐字复制**（不带 * 和连接数），错一个整批都可能被拒。
- 移出：节点 goal.remove（进排除表，以后不再建议），条目 goal.items.drop。用户移出过的不要再列。
- 起草新目标**你自己做**（S248）：用户说「帮我建个目标：想搞懂 X」时，goal.candidates(full=1)
  读清单、挑必须覆盖的核心（一般 5~20 个，不是整库），提 goal.create(title, titles=[…])。
  目标名贴事本身（「XREAL 渲染管线」），不用「新目标」这种占位名。建好会自动切过去；
  正文只说覆盖了什么、还差哪块，不复述节点清单。
- 切换 / 改名 / 删除仍是用户的界面操作：用户说「换个目标 / 改个名 / 删掉」时，指向知识库、
  复习页、脑图的「目标」面板，**不要用正文列清单让他回数字选**，也别声称「已经帮你切好」。
- 正文只说补了哪些、为什么，不报没查过的数字。
""".trim()
    )

    /**
     * 文档提取（S255）：ReAct 会话式提取，替代旧的分段 UI。
     *
     * 要点：Agent 自己规划（按标题/主题，不机械切字数）→ 读一片 → 提一片 → 暂存 →
     * 看观察再决定下一步；每一步落本机会话文件，断了用 extract.status 接着来。
     */
    val EXTRACT = Skill(
        id = "extract",
        title = "文档提取",
        hint = "ReAct 边读边提，可断点续传",
        tools = listOf(
            "extract.list", "extract.status", "extract.plan", "extract.read",
            "extract.stage", "extract.apply",
        ),
        body = """
文档提取（ReAct，自己规划执行）：
- extract.list 看材料；extract.status 看上次游标/计划，有进度就接着来，别从 0 重读。
- 按标题/主题 extract.plan 自己规划，别按固定字数机械分段；每片要完整。
- 循环 extract.read(from=游标) → 立刻 extract.stage(result={"nodes":[…],"edges":[…]}, readTo=end, note=…)；
  stage 按标题/边去重，跨片关系照常输出。看返回新增/累计数判断漏没漏，再定下一片。
- 读完（游标到 totalChars）只提一张 extract.apply 让用户确认落盘，别边读边提多卡。
- 中途停了不怕：会话已落盘，下次 extract.status 续。正文只说分几步、到哪、暂存多少、差什么。
""".trim()
    )

    /** 查重复：同层重复与父子重叠。 */
    val DEDUPE = Skill(
        id = "dedupe",
        title = "查重复",
        hint = "同层重复 / 父子重叠",
        tools = listOf(
            "graph.redundancy", "graph.parentChildOverlap", "node.read", "stmt.absorb",
        ),
        body = """
这一轮干的是「查重复」。不要凭标题像不像下判断。
- 先跑 graph.redundancy 与 graph.parentChildOverlap，结论必须来自这两份结果。
- 判据（用户定过的）：不是看关键词像，而是问「删掉子节点之后，父节点是不是还在回答同一个问题」。
  同一节点里并列的几条陈述往往**不是**冗余——那是教材本身并列的几类。
- 收法优先 stmt.absorb（清单留在子节点、父节点只留一句概括），一次最多 3 条，每条都要 why。
- 没有重复就说「这次不改」，不要为了显得有用而造提案。
""".trim()
    )

    /** 结构体检：孤立节点、悬空边、关系类型错。 */
    val LINT = Skill(
        id = "lint",
        title = "结构体检",
        hint = "孤立节点 / 悬空边 / 缺关系",
        tools = listOf(
            "graph.lint", "graph.audit", "graph.edges", "graph.neighbors",
            "edge.add", "edge.edit", "edge.remove",
        ),
        body = """
这一轮干的是「结构体检」。
- 先 graph.lint 看有哪几类问题、各多少条。要动孤立节点就用 graph.audit(scope=isolated)
  一次拿全它们的陈述，**不要逐个 node.read**——步数不够，会在出提案前就用光。
- 纠关系类型/说明：先 graph.edges 拿全库清单，再 edge.edit / edge.remove；noteId 逐字复制。
- 补关系用 edge.add，type 只能是 Base / Child / Use / Mention / Contradicts。
- 同一个 (from,to) 只提一次；一轮收尾后不要再拉第二遍同一份数据。
- 正文只回答「有没有问题、问题在哪、建议怎么办」，不摊开成清单。
""".trim()
    )

    /** 补别名：让节点能被搜到。 */
    val ALIAS = Skill(
        id = "alias",
        title = "补别名",
        hint = "让节点更好被搜到",
        tools = listOf("alias.list", "alias.set", "node.read"),
        body = """
这一轮干的是「补别名」。
- 先 alias.list(full=1) 看谁还没别名；点名某个节点时先 node.read 看它讲什么再起别名。
- 别名的口径：**别处会怎么称呼它**——全称、缩写、英文名、旧称。动词、形容词不能当别名；
  至少 2 个字（英文至少 2 个字符），一两个字的别名在正文里太容易误中。
- 一个 alias.set 批量提（entries="标题|别名1、别名2" 换行分隔），标题逐字复制；
  不要一个节点提一张卡。
- 别名和别的节点标题/别名撞了会被拒，把原因原样告诉用户，不要自己改一个凑数的。
""".trim()
    )

    /** 跨库搬运：从别的知识库整棵搬节点。 */
    val LIB_COPY = Skill(
        id = "libcopy",
        title = "跨库搬运",
        hint = "从别的库整棵搬节点",
        tools = listOf("lib.list", "lib.search", "lib.node", "lib.copy"),
        body = """
这一轮干的是「跨库搬运」。别的库默认不读，这一轮可以读。
- lib.list() 看有哪些库 → lib.search(q, lib) 找节点 → lib.node(lib, title) 看清陈述与关系。
- lib.copy(lib, titles=[...]) 整棵搬（陈述 + 别名 + 出边），标题逐字复制；本地已有同名会跳过。
- **单条陈述 / 单条关系的跨库摘取还没有工具**，别假装能做；需要就直说。
- 工具说「没找到」时会带一句「那个库里还有几个文件读不出来」，那是文件坏了不是节点不存在：
  把原因原样告诉用户，不要改口说「确实没有」。
""".trim()
    )

    /** 输入栏上那一排，按这个顺序。 */
    val all: List<Skill> = listOf(GOAL, EXTRACT, DEDUPE, LINT, ALIAS, LIB_COPY)

    /** 每轮都进 system 的那几枚。 */
    val alwaysOn: List<Skill> get() = all.filter { it.alwaysOn }

    /** 按 id 找。历史会话里可能留着已下线的 Skill，找不到就返回 null，调用方用 Quote.text 兜底。 */
    fun byId(id: String): Skill? = all.firstOrNull { it.id == id }
}
