package com.qql2.condense.chat

import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.CoreOps
import com.qql2.condense.data.GoalsFile
import com.qql2.condense.data.MARK_AI_OUT
import com.qql2.condense.data.MARK_USER_OUT
import com.qql2.condense.data.markLabel
import com.qql2.condense.data.parseGoals
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/**
 * Agent 的工具面（S120）。
 *
 * ## 这一层为什么是纯函数
 *
 * 工具分两类，**两类都不在这里落盘**：
 * - 只读工具：吃一个节点列表，吐一段人话（也正好是给模型看的观察）。可以单测、可以脱网跑。
 * - 写工具：只产出 [AgentProposal]，真正的执行在 `AgentOps` 里，且必须用户点确认。
 *
 * 这条边界是安全模型的地基：**工具不会自己改东西**。如果把写操作直接写进工具里，
 * "确认门"就退化成每个调用点各自记得拦一下——那种纪律迟早会漏。
 *
 * ## 观察为什么是文本而不是 JSON
 *
 * 模型下一步要读它。JSON 会把宝贵的上下文花在括号和引号上，而且模型对
 * "节点 27 · 关系 36 · 孤立 2" 这种紧凑文本的利用率比对嵌套 JSON 高。
 * 代价是解析不了——但观察**不需要**被程序解析，只有模型读。
 */
object AgentTools {

    /** 0 / 负数 = 不限。 */
    private fun <T> Iterable<T>.limitTo(n: Int): List<T> = if (n > 0) take(n) else toList()

    /** 只读工具名。加新工具要同时改这里、[runRead] 和 [catalog]。 */
    val READ = listOf(
        "graph.overview",
        "graph.search",
        "node.read",
        "graph.neighbors",
        "graph.redundancy",
        "graph.parentChildOverlap",
        "graph.lint",
        "graph.audit",
        "graph.edges",
        "goal.list",
        "goal.candidates",
        "goal.items",
        "alias.list",
        "lib.list",
        "lib.search",
        "lib.node",
        "extract.list",
        "extract.status",
        "extract.plan",
        "extract.read",
        "extract.stage",
        "system.notices",
    )

    /** 写工具名。每一个都只产提案，不执行。 */
    val WRITE = listOf(
        "stmt.absorb",
        "stmt.delete",
        "stmt.move",
        "node.rename",
        "node.delete",
        "edge.add",
        "edge.remove",
        "edge.edit",
        "memory.remember",
        "goal.add",
        "goal.remove",
        "goal.create",
        "goal.batch",
        "goal.items.add",
        "goal.items.drop",
        "alias.set",
        "lib.copy",
        "extract.apply",
    )

    /**
     * 目标面的读输入（S199）。
     *
     * 单独立一个入参而不是让工具自己读盘：一轮对话里工具会被调很多次，
     * 每次都重读 `goals.json` 就会出现「同一个回合前后看到的目标不一样」。
     * 由 [AgentRunner] 在开跑时读一次，整轮共用这一份。
     */
    data class GoalCtx(
        val goals: GoalsFile = GoalsFile.EMPTY,
        /**
         * 拉候选统计：内核算 digest（读 nodes/，不调模型）。
         * null / 抛异常 = 这条路拿不到（例如库目录不在了），工具照实说，不编数字。
         */
        val candidates: ((goalId: String) -> CandidateStat?)? = null,
    )

    /** 文档提取面（S255）：ReAct 会话的本地工作目录（库根）。 */
    data class ExtractCtx(val root: File)

    /** 候选的三个人口：总数、其中目标建立后新摄入的、以及有没有被 limit 截断。 */
    data class CandidateStat(
        val total: Int,
        val fresh: Int,
        val truncated: Boolean,
        /**
         * 候选清单本身（S201）。只有 `goal.candidates(full=1)` 会读它。
         *
         * 清单由内核 digest 排好序（新摄入优先、再按连接数），这里**原样转发**：
         * 重排一次就会出现「工具给的顺序」和「内核截断的顺序」不一致。
         */
        val lines: List<CandidateLine> = emptyList(),
    )

    /** 一行候选。`fresh` = 目标建立之后才摄入的（内核用 `* ` 标出来的那批）。 */
    data class CandidateLine(val title: String, val fresh: Boolean, val degree: Int)

    /** 一个可读的知识库（S204）。 */
    data class LibRef(val label: String, val root: File)

    /**
     * 多库面（S204）：让 Agent 能看/搬别的知识库里的东西。
     *
     * 三个闭包在 **IO 线程**上执行（`AgentRunner` 已把工具调用包进 `withContext(IO)`）：
     * - [load] 懒加载另一个库的节点并缓存——一轮对话里搜三次不该解析三遍；
     * - [count] 只数文件，用于 `lib.list`（不能为了报个数把每个库都解析一遍）；
     * - [raw] 取源文件原文，复制时交给 `import_node` 走同一条校验与留痕路径。
     *
     * 闭包为 null 或返回 null = 那一路打不开（库被删、正在同步），工具照实说，不编内容。
     *
     * [broken] 是**第四种状态**：库读得出来，但里面有个别文件解析失败。内核的快照一直是
     * 「坏的跳过、好的照给」，`errors` 里带着文件名与原因；如果工具不看这一栏，
     * 就会出现「明明有这个文件，工具却说没有这个节点」——用户以为 AI 瞎了，其实文件坏了。
     * 所以任何「没找到」的结论都必须先问一遍 broken 才能说出口。
     */
    data class LibCtx(
        val currentLabel: String,
        val currentRoot: File,
        val libs: List<LibRef>,
        val load: (label: String) -> List<CondenseNode>?,
        val count: (label: String) -> Int,
        val raw: (label: String, title: String) -> String?,
        /** 这个库里读不出来的文件，形如 `CopySource.md：edges[0].note 缺失或不是字符串`。 */
        val broken: (label: String) -> List<String> = { emptyList() },
    ) {
        fun others(): List<LibRef> = libs.filter { it.root.absolutePath != currentRoot.absolutePath }

        fun find(label: String): LibRef? =
            libs.firstOrNull { it.label == label }
                ?: libs.firstOrNull { it.label.equals(label.trim(), ignoreCase = true) }
    }

    /**
     * 给模型的工具清单。**写短**：这份文本每轮都进 system prompt，
     * 冗长的说明会挤掉真正的知识上下文。参数格式靠示例，不靠长篇定义。
     */
    fun catalog(): String = """
你可以调用工具（只读，直接执行）：${READ.joinToString(" / ")}
- graph.overview() 规模与结构问题概览
- graph.search(q) 按关键词搜标题与陈述（默认条数由设置决定）
- node.read(title) 一个节点的全部陈述（带脚注 id）与关系
- graph.neighbors(title, depth=1) 邻域
- graph.redundancy(minScore=0.45) 同层内容重复候选
- graph.parentChildOverlap(minOverlap=0.5) 父子粒度重叠（父的内容被子抄了一遍）
- graph.lint() 孤立节点 / 悬空边 / 候选积压
- graph.audit(scope=isolated|all) 一次给全孤立节点（或全部节点）的陈述 + 全库标题（补边/全量检查先用它，别逐个 node.read）
- graph.edges() 全库关系清单（from/type/to/noteId/说明），纠类型先用它
- goal.list() 当前学习目标覆盖了哪些节点（动目标之前先看边界）
- goal.items(title) / goal.items(titles=["标题1","标题2"]) 某（批）节点的条目清单：每条陈述 / 关系一行，带 id 与「在不在目标里」
- goal.candidates(full=1) 当前目标还差哪些节点没纳入。不带 full 只给数量；
  带 full=1 给**标题清单**（* = 目标建立后新摄入；标题 · 连接数）
- alias.list(full=1) 别名覆盖：多少个节点有别名、哪些还没有。不带 full 只给数量
- lib.list() 有哪些知识库（当前 / 其它），各自节点数
- lib.search(q, lib?) 在**别的库**里按标题/别名/陈述找节点（不给 lib 就搜其它全部）
- lib.node(lib, title) 读别的库里一个节点的陈述与关系（只读）
- extract.list() 有哪些原材料（是否已提取 + 已有 ReAct 会话的游标/暂存数）
- extract.status(material) 看一篇材料的 ReAct 会话：计划、游标、已暂存节点/边、最近步骤
- extract.plan(material, steps="1. 概念与边界\n2. …") 把语义步骤计划写进本机会话（断点续传带着）
- extract.read(material, from=0, limit=4000) 读原文一片（按标题/主题自己定界，不机械切）
- extract.stage(material, result={"nodes":[…],"edges":[…]}, readTo=4000, note="…")
  把这一片提成的结果暂存进本机会话（按标题/边去重、逐片落盘、可断点续传）
- system.notices() 查看系统待处理建议（缺别名节点、当前目标未判断的新陈述/关系、孤立节点）
（最终落盘是写操作：extract.apply(material) 提案，用户确认后才写出知识节点）

可以提出写操作（**不会立即执行**，要用户逐条确认）：${WRITE.joinToString(" / ")}
- stmt.absorb(title, text, absorbs=脚注id换行分隔, question?) 把几条陈述融合成一条（旧陈述进历史，不丢内容）
- stmt.delete(title, footnoteId) 删掉一条陈述（不可撤销；节点至少留一条）
- stmt.move(from, footnoteId, to) 把一条陈述挪到另一个节点（文本与依据一起走）
- node.rename(old, new)
- node.delete(title) 删整个节点并清理指向它的边（含 user 陈述的节点会被拒）
- edge.add(from, to, type, note?) / edge.remove(from, noteId) / edge.edit(from, noteId, type?, note?)
  type 只能是 Base（基础/构成）/ Child（上下级）/ Use（使用）/ Mention（提及）/ Contradicts（矛盾）
- memory.remember(text, section?) 记一条**跨会话仍然成立**的约定或术语（用户确认后写入 agent/memory.md）
- goal.add(title) 把节点加进**当前**学习目标（立即展开成条目；用户移出过的条目会跳过）
- goal.remove(title) 把节点移出当前目标（同时进排除表：以后补目标不再建议它）
- goal.create(title, titles=["标题1","标题2"]) **起草一个新目标**：把这一批节点一次建进去
  （一张卡勾选确认，确认后建好并切过去）。用户说「帮我建个目标：想搞懂 X」时用它，
  不要只让用户自己去面板新建
- goal.batch(titles=["标题1","标题2"]) 仅在用户明确要求「整节点加入」时把整批节点写进一个提案（默认请用 goal.items + goal.items.add 挑陈述与关系）
- goal.items.add(entries="标题|s1、s2") 把节点的**陈述/关系**加进当前目标（补齐目标的默认做法）；
  条目 id 先 `goal.items(title)` 或 `goal.items(titles=[...])` 读，逐字复制。一行一个节点，可以一次给多个节点
- goal.items.drop(entries="标题|e1") 把某节点的几条陈述/关系移出当前目标
- alias.set(entries="标题|别名1、别名2" 换行分隔) 一次给一批节点补别名（一张卡确认）
- lib.copy(lib, titles=["标题1","标题2"]) 把别的库的节点**整棵**复制过来（陈述 + 别名 + 出边）
- extract.apply(material) 把这篇材料的 ReAct 暂存结果落盘成知识节点（一张卡确认）

目标的补 / 移 / 挑怎么排步骤，**见本提示词末尾「常驻做法 · 目标管理」**——那几条是硬约束
（尤其「一次做完不要拆卡」和「标题逐字复制」），不是建议。
为什么这段搬走了（S214）：口径只有一份。以前它写在这里、Skill 里又写一遍，
两处一起改才不会打架，而人只会改一处。

**别名**是隐式提及与检索的匹配源：动词、形容词不能当别名，要「别处会怎么称呼这个东西」——
全称、缩写、英文名、旧称。一两个字的别名在正文里太容易误中，**至少 2 个字**（英文至少 2 个字符）。
别名不能和别的节点标题/别名撞（撞了就不知道往哪跳），撞的会被拒并说明。

**跨库**：别的知识库默认不读。用户点名某个库、或说「把 X 库的东西拿过来」时：
lib.list() 看有哪些库 → lib.search 找 → lib.node 看内容 → lib.copy 提卡。
lib.copy 是整个节点搬（陈述、别名、出边一起）；本地已有同名节点会跳过并说明。
单条陈述/单条关系的跨库摘取还没有工具，别假装能做。
工具说「没找到」时会带上「那个库里还有几个文件读不出来」——那是 frontmatter 坏了，
不是节点不存在；这种情况把原因原样告诉用户，不要改口说「确实没有」。
""".trim()

    /* ────────────────── 只读工具 ────────────────── */

    /**
     * 执行一个只读工具。
     *
     * @return null = 这个名字不是只读工具（调用方据此判定是不是写工具或未知工具）
     */
    fun runRead(
        name: String,
        args: Map<String, String>,
        nodes: List<CondenseNode>,
        /** 目标面（S199）。为空 = 这一路拿不到 goals.json，目标工具照实说拿不到。 */
        goal: GoalCtx? = null,
        /** 多库面（S204）。为空 = 这一路拿不到库列表，lib.* 照实说拿不到。 */
        lib: LibCtx? = null,
        /** 文档提取面（S255）。为空 = 这一路拿不到库目录，extract.* 照实说拿不到。 */
        extract: ExtractCtx? = null,
    ): String? =
        when (name) {
            "graph.overview" -> overview(nodes)
            "graph.search" -> search(nodes, args["q"].orEmpty(), args["limit"]?.toIntOrNull() ?: 0)
            "node.read" -> args["title"]?.let { read(nodes, it) }
            "graph.neighbors" -> args["title"]?.let {
                neighbors(nodes, it, (args["depth"]?.toIntOrNull() ?: 1).coerceIn(1, 2))
            }
            "graph.redundancy" -> redundancy(nodes, args["minScore"]?.toDoubleOrNull() ?: 0.45)
            "graph.parentChildOverlap" ->
                parentChildOverlap(nodes, args["minOverlap"]?.toDoubleOrNull() ?: 0.5)
            "graph.lint" -> lint(nodes)
            "graph.audit" -> audit(
                nodes,
                args["scope"].orEmpty().ifBlank { "isolated" },
                args["limit"]?.toIntOrNull() ?: 0,
            )
            "graph.edges" -> edges(nodes, args["limit"]?.toIntOrNull() ?: 0)
            "goal.list" -> goalList(goal)
            "goal.candidates" -> goalCandidates(
                goal,
                args["full"]?.let { it == "1" || it.equals("true", true) } == true,
                nodes,
            )
            "goal.items" -> (args["titles"] ?: args["title"])?.let { goalItemsMulti(goal, nodes, it) }
            "alias.list" -> aliasList(
                nodes,
                args["full"]?.let { it == "1" || it.equals("true", true) } == true,
            )
            "lib.list" -> libList(lib)
            "lib.search" -> libSearch(
                lib,
                args["q"].orEmpty(),
                args["lib"].orEmpty(),
                args["limit"]?.toIntOrNull() ?: 12,
            )
            "lib.node" -> libNode(lib, args["lib"].orEmpty(), args["title"].orEmpty())
            "extract.list" -> extract?.let { ExtractReact.list(it.root) }
                ?: "拿不到库目录，暂时列不了原材料。"
            "extract.status" -> extract?.let {
                ExtractReact.status(it.root, args["material"].orEmpty())
            } ?: "拿不到库目录，看不了提取会话。"
            "extract.plan" -> extract?.let {
                ExtractReact.plan(it.root, args["material"].orEmpty(), args["steps"].orEmpty())
            } ?: "拿不到库目录，写不了提取计划。"
            "extract.read" -> extract?.let { c ->
                val material = args["material"].orEmpty()
                ExtractReact.read(
                    c.root,
                    material,
                    from = args["from"]?.trim()?.toIntOrNull(),
                    limit = args["limit"]?.trim()?.toIntOrNull(),
                )
            } ?: "拿不到库目录，读不了原文。"
            "extract.stage" -> extract?.let { c ->
                ExtractReact.stage(
                    c.root,
                    args["material"].orEmpty(),
                    result = args["result"].orEmpty(),
                    readTo = args["readTo"]?.trim()?.toIntOrNull()
                        ?: args["read_to"]?.trim()?.toIntOrNull(),
                    note = args["note"],
                )
            } ?: "拿不到库目录，暂存不了提取结果。"
            "system.notices" -> systemNotices(nodes, goal)
            else -> null
        }

    /* ────────────────── 目标（S199）────────────────── */

    /**
     * 装目标面：读一次 `goals.json`，再挂一个「拉候选统计」的闭包。
     *
     * 刻意分成「读快照」与「按需算候选」两步：候选要扫一遍 `nodes/`，上千节点的库
     * 不该在每次对话开头都付这个成本——只有模型真的调 `goal.candidates` 才算。
     */
    fun loadGoalCtx(libraryRoot: File, nodesDir: File): GoalCtx {
        val goals = runCatching {
            val f = File(libraryRoot, "goals.json")
            if (f.isFile) parseGoals(f.readText()) else GoalsFile.EMPTY
        }.getOrDefault(GoalsFile.EMPTY)
        return GoalCtx(goals) { goalId ->
            runCatching {
                val p = CoreOps.goalMaintainPrompt(nodesDir, goalId, "")
                CandidateStat(
                    total = p.candidates,
                    // 内核在候选清单里给新摄入的加了「* 」前缀，数一下就知道这批新知识有多少。
                    // 这里按前缀数而不是数 parsed 的 fresh：清单被截断时也要报「这批新知识有多少」。
                    fresh = p.user.lineSequence().count { it.startsWith("* ") },
                    truncated = p.truncated,
                    lines = parseCandidateLines(p.user),
                )
            }.getOrNull()
        }
    }

    /**
     * 装多库面（S204）。库列表由 UI 传进来（`LibraryRoot.libraries` 要 Context），
     * 这里只管「按需读」与缓存——工具可能在同一个回合里被调好几次。
     */
    fun loadLibCtx(libs: List<LibRef>, libraryRoot: File): LibCtx {
        val byLabel = libs.associateBy { it.label }
        // 当前库名**按根路径认**：节点对话里的 libraryLabel 是节点标题，不能拿去当库名
        val currentLabel = libs.firstOrNull {
            it.root.absolutePath == libraryRoot.absolutePath
        }?.label ?: "当前库"
        // 缓存的是**整份快照结果**而不是节点表：`errors` 与 `nodes` 必须来自同一次读盘，
        // 否则会出现「节点说没有、错误表说有」的两套口径。
        val snaps = HashMap<String, com.qql2.condense.data.CoreSnapshot.Result?>()
        val counts = HashMap<String, Int>()
        val snapOf: (String) -> com.qql2.condense.data.CoreSnapshot.Result? = { label ->
            snaps.getOrPut(label) {
                val ref = byLabel[label] ?: return@getOrPut null
                com.qql2.condense.data.CoreSnapshot.load(File(ref.root, "nodes"))
            }
        }
        return LibCtx(
            currentLabel = currentLabel,
            currentRoot = libraryRoot,
            libs = libs,
            load = { label -> snapOf(label)?.nodes?.sortedBy { it.title } },
            count = { label ->
                counts.getOrPut(label) {
                    val ref = byLabel[label]
                    ref?.let { File(it.root, "nodes").listFiles()?.count { f -> f.isFile && f.name.endsWith(".md") } } ?: 0
                }
            },
            raw = { label, title ->
                byLabel[label]?.let { ref ->
                    runCatching { CoreOps.nodeRaw(File(ref.root, "nodes"), title) }.getOrNull()
                }
            },
            broken = { label ->
                snapOf(label)?.errors.orEmpty()
                    .map { "${it.file}：${it.message}" }
            },
        )
    }

    private fun currentGoal(goal: GoalCtx?) =
        goal?.goals?.goals?.firstOrNull { it.id == goal.goals.active }

    /**
     * 当前目标覆盖了什么。
     *
     * 节点标题**要列出来**（最多 60 个）：模型判断「这个节点该不该补进来」必须知道
     * 目标里已经有什么，否则它会重复建议、或者把强相关的节点判成不相干。
     * 60 这一个上限是给上千节点的大目标兜底，超了只报数字。
     */
    private fun goalList(goal: GoalCtx?): String {
        val ctx = goal ?: return "拿不到 goals.json（这一路读不了目标），先让用户确认库还在。"
        if (ctx.goals.goals.isEmpty()) {
            return "这个库还没有学习目标。用户要建就自己起草：goal.candidates(full=1) 读清单、" +
                "挑核心节点、提 goal.create(title, titles)，用户确认后建好并切过去。" +
                "目标名自己起（贴用户想学的那件事），不要用「新目标」「目标1」这种占位名。"
        }
        val sb = StringBuilder()
        sb.append("学习目标（共 ${ctx.goals.goals.size} 个）：\n")
        ctx.goals.goals.forEach { g ->
            sb.append("· ").append(g.title)
            if (g.id == ctx.goals.active) sb.append("（当前）")
            sb.append(" — ").append(g.items.size).append(" 个节点 / ")
                .append(g.itemTotal).append(" 条\n")
        }
        val cur = currentGoal(ctx)
        if (cur == null) {
            sb.append("\n当前没有激活的目标。要动目标得先让用户选一个。")
            return sb.toString().trimEnd()
        }
        val titles = cur.items.filterValues { it.isNotEmpty() }.keys.toList()
        sb.append("\n「").append(cur.title).append("」里已覆盖：")
        sb.append(
            if (titles.isEmpty()) "（空目标）"
            else titles.take(60).joinToString("、") +
                if (titles.size > 60) " …还有 ${titles.size - 60} 个" else "",
        )
        // 排除表（S200）：用户**手动移出**过的节点 / 条目。
        //
        // 这一段不写，模型就会把刚移出的节点当成「还差的那个候选」再建议一遍，
        // 用户得每次再点一次移出——排除列表在数据上生效、在对话里白做。
        // 只报标题不报条目 id：条目 id 对模型没有用处，只是占上下文。
        if (cur.excludedNodes.isNotEmpty() || cur.excludedItemTotal > 0) {
            sb.append("\n用户手动移出过：")
            if (cur.excludedNodes.isNotEmpty()) {
                sb.append(cur.excludedNodes.take(20).joinToString("、"))
                if (cur.excludedNodes.size > 20) {
                    sb.append(" …还有 ${cur.excludedNodes.size - 20} 个")
                }
                if (cur.excludedItemTotal > 0) {
                    sb.append("（另有 ${cur.excludedItemTotal} 条陈述/关系被单独移出）")
                }
            } else {
                sb.append("${cur.excludedItemTotal} 条陈述/关系")
            }
            sb.append("\n这些是用户明确不要的：不要建议把它们加回来，除非用户这一轮点名要加。")
        }
        return sb.toString().trimEnd()
    }

    /**
     * 还差多少没补。
     *
     * 默认**只给数量**：几百个候选标题塞进上下文，后面几轮都在背着它。
     * `full=1` 才给标题清单——那是「让 AI 自己补齐目标」（S201）这条路的入口：
     * 模型要逐字复制标题去提 `goal.batch`，拿不到清单它就只能瞎猜。
     *
     * 截断必须说出来：清单来自内核 digest，上限之外还有候选时，「补完了」这句话是假的。
     */
    private fun goalCandidates(goal: GoalCtx?, full: Boolean, nodes: List<CondenseNode> = emptyList()): String {
        val ctx = goal ?: return "拿不到 goals.json（这一路读不了目标）。"
        val cur = currentGoal(ctx) ?: return "当前没有激活的目标，谈不上补齐。"
        val stat = ctx.candidates?.invoke(cur.id)
            ?: return "「${cur.title}」的候选统计拉不到（内核没返回），别猜数字。"
        if (stat.total == 0) {
            return "「${cur.title}」没有候选了：库里的节点都已经在目标里。"
        }
        val head = buildString {
            append("「").append(cur.title).append("」还差 ").append(stat.total).append(" 个候选没纳入")
            if (stat.fresh > 0) append("，其中 ").append(stat.fresh).append(" 个是目标建立后新摄入的")
            append("。")
            append("目标内现有 ").append(cur.items.size).append(" 个节点 / ")
                .append(cur.itemTotal).append(" 条。")
            if (stat.truncated) append("（候选太多，内核只发了前一段，可能还有没进清单的。）")
        }
        if (!full) {
            return buildString {
                append(head)
                // 真机踩过：模型拿到「还差 1 个」会自己编出「这 1 个就是刚才移出的那个」，
                // 用户读到的解释是错的。数字之外的推断一律禁止——它没有清单，猜不出来。
                append("\n这一档不给清单。要自己挑就直接调 goal.candidates(full=1)，")
                append("别猜是哪些节点，也别推测这个数相对上一轮是涨还是跌。")
            }
        }
        val lines = stat.lines
        if (lines.isEmpty()) {
            return buildString {
                append(head)
                append("\n候选清单没解析出来（内核返回的格式变了？），先别动目标，也别替补了哪些。")
            }
        }
        val listed = lines.mapTo(HashSet()) { it.title }
        val extra = if (stat.truncated && nodes.isNotEmpty()) {
            nodes.filter { n ->
                n.title.isNotBlank() &&
                    n.title !in listed &&
                    !cur.isExcludedNode(n.title) &&
                    !cur.inGoal(n.title) &&
                    itemRows(n).any { r ->
                        cur.markOf(n.title, r.id) == null &&
                            !cur.excludedItems[n.title].orEmpty().contains(r.id)
                    }
            }.sortedByDescending { it.edges.size }
        } else {
            emptyList()
        }
        return buildString {
            append(head)
            append("\n候选清单（* = 目标建立后新摄入；标题 · 连接数）：\n")
            for (l in lines) {
                append(if (l.fresh) "* " else "- ").append(l.title)
                append(" · ").append(l.degree).append('\n')
            }
            for (n in extra) {
                append("- ").append(n.title).append(" · ").append(n.edges.size).append('\n')
            }
            if (stat.truncated && extra.isEmpty()) {
                append("…还有 ${stat.total - lines.size} 个没列出来（清单被截断，别声称补全了）\n")
            }
            // 口径写死在工具返回里，而不是只写在目录里：这一屏是模型真正看着写提案的地方。
            append("\n默认按「陈述与关系」条目级补齐：把上面的候选节点分批调 goal.items(titles=[\"标题1\",\"标题2\"]) ")
            append("（每批最多 60 个）**全部读完**，不要只读第一批就停；读出陈述（s 开头）和关系（e 开头）后，")
            append("挑出该进目标的条目，全部写进**同一个** goal.items.add；")
            append("不要直接用 goal.batch 整节点塞，除非用户明确要求整节点加入。")
            append("（清单这一次就够，不要重复调本工具。）\n")
            append("若用户明确要求整节点加入，才提 goal.batch：titles 写成 JSON 数组：titles=[\"标题1\",\"标题2\"]（别在字符串里塞真换行），")
            append("逐字复制上面的标题、不要带 * 和连接数，全部写进**同一个** goal.batch，不要按数量拆成几张卡。")
            append("口径是宁多勿缺——用户会在卡上取消不要的，你漏掉的他看不见；")
            append("但「用户手动移出过」的那几个别再列。")
        }
    }

    /**
     * 一个节点的条目清单：每条陈述 / 关系一行，带 id 与「在不在目标里」（S208）。
     *
     * 为什么必须有它：面板能勾到「这 3 句陈述、这 1 条关系」，而 AI 只能按节点整块加。
     * 粒度对不上，用户看到的就是「AI 补进来的比我想要的多」——多出来的那些还得手动移出，
     * 而手动移出会进排除列表（S196），越点越糊。
     *
     * id 只在这里出现：模型要逐字复制它去提 goal.items.add，拿不到就只能瞎猜。
     * 与 `alias.list` 同一套路数——**清单必须在工具返回里，不能指望模型自己编 id**。
     */
    private fun parseTitleList(raw: String): List<String> {
        val trimmed = raw.trim()
        if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            val arr = runCatching { Json.parseToJsonElement(trimmed) as? JsonArray }.getOrNull()
            if (arr != null) {
                return arr.mapNotNull { (it as? JsonPrimitive)?.content?.trim() }
                    .map { it.removePrefix("* ").trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
            }
        }
        return raw.replace("\r", "")
            .split('\n', '|', ';', '、')
            .map { it.trim().trim('"', '\'').removePrefix("* ").trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    private fun goalItemsMulti(goal: GoalCtx?, nodes: List<CondenseNode>, raw: String): String {
        val titles = parseTitleList(raw)
        if (titles.isEmpty()) return "title 为空：要看哪个节点？"
        if (titles.size == 1) return goalItems(goal, nodes, titles[0])
        val cap = 60
        val shown = titles.take(cap)
        val body = shown.joinToString("\n---\n") { goalItems(goal, nodes, it, pendingOnly = true) }
        return if (titles.size > cap) {
            "$body\n\n（本次已展开前 $cap 个节点，还有 ${titles.size - cap} 个请继续调 goal.items 读完）"
        } else {
            body
        }
    }

    private fun goalItems(
        goal: GoalCtx?,
        nodes: List<CondenseNode>,
        title: String,
        pendingOnly: Boolean = false,
    ): String {
        val t = title.trim()
        if (t.isEmpty()) return "title 为空：要看哪个节点？"
        val n = nodes.firstOrNull { it.title == t }
            ?: return "这个库里没有「$t」。先用 graph.search 找准确标题。"
        val cur = currentGoal(goal)
        val allRows = itemRows(n)
        if (allRows.isEmpty()) return "「$t」里没有可标的条目（没有陈述也没有关系）。"
        val rows = if (pendingOnly && cur != null) {
            allRows.filter { r ->
                cur.markOf(t, r.id) == null &&
                    !cur.excludedItems[t].orEmpty().contains(r.id) &&
                    !cur.hasItem(t, r.id)
            }
        } else {
            allRows
        }
        if (pendingOnly && rows.isEmpty()) {
            return "「$t」没有未判定的条目（全部已判定或已在目标里）。"
        }
        val inCount = allRows.count { cur != null && cur.hasItem(t, it.id) }
        val sb = StringBuilder()
        sb.append("「").append(t).append("」")
        if (pendingOnly) {
            sb.append("未判定 ").append(rows.size).append(" 条：\n")
        } else {
            sb.append("共 ").append(allRows.size).append(" 条条目")
            if (cur != null) {
                sb.append("（目标「").append(cur.title).append("」里已有 ").append(inCount).append(" 条）")
            }
            sb.append("：\n")
        }
        for (r in rows.take(60)) {
            if (pendingOnly) {
                sb.append("- ").append(r.id).append(" · ").append(r.label).append('\n')
            } else {
                val mark = if (cur != null && cur.hasItem(t, r.id)) "[在] " else "[不在] "
                // S254：归属来源状态一并给模型看——模型据此知道哪些是「还没判定过」的，
                // 哪些是用户亲手定的（不许碰）、哪些是 AI 已经判过的（不重复判）。
                val st = if (cur != null) " · ${markLabel(cur.markOf(t, r.id))}" else ""
                sb.append("- ").append(r.id).append(" · ").append(mark).append(r.label).append(st).append('\n')
            }
        }
        if (rows.size > 60) {
            sb.append("…还有 ").append(rows.size - 60).append(" 条没列出来（这个节点条目太多）\n")
        }
        if (!pendingOnly) {
            sb.append("\n要挑几条进目标就提 goal.items.add：entries 写成「标题|id1、id2」，一行一个节点，")
            sb.append("id 逐字复制上面的（s 开头是陈述、e 开头是关系）。整节点全要就用 goal.batch。")
            sb.append("\n只能挑状态是「还没判定过」的条目：你手动定过的、AI 已经判过的都会被拒；")
            sb.append("其余没挑中的未判定条目会记成 AI 判定排除，下次不再重复判。")
        }
        return sb.toString().trimEnd()
    }

    /** 一个节点的可标条目：陈述在前、关系在后，与正文顺序一致（与内核 item_ids_at 同一口径）。 */
    internal fun itemRows(n: CondenseNode): List<ItemRow> {
        val out = mutableListOf<ItemRow>()
        for (st in n.statements) {
            val id = st.footnoteId.trim()
            if (id.isEmpty()) continue
            out += ItemRow(id, shorten(st.text))
        }
        for (e in n.edges) {
            val id = e.noteId.trim()
            if (id.isEmpty()) continue
            val what = e.noteText.ifBlank { "${e.type} → ${e.to}" }
            out += ItemRow(id, "关系 ${e.type}→${e.to}：" + shorten(what))
        }
        return out
    }

    private fun shorten(s: String): String {
        val one = s.replace('\n', ' ').trim()
        return if (one.length <= 26) one else one.take(26) + "…"
    }

    /** 一行条目。给界面与提示词共用，避免两处各裁一次长度。 */
    data class ItemRow(val id: String, val label: String)

    /**
     * 解析条目挑选串：`标题|id1、id2`，一行一个节点（S208）。
     *
     * 与 `goal.batch` 的标题串**不共用分隔符**：那个用竖线切标题，这个用竖线切
     * 「标题 与 条目」，同一套字符在两处含义相反，是最容易写错的地方，所以拆成两个解析器。
     */
    internal fun parseItemPicks(raw: String): List<Pair<String, List<String>>> {
        val out = mutableListOf<Pair<String, List<String>>>()
        for (line in raw.replace("\r", "").lineSequence()) {
            val l = line.trim()
            if (l.isEmpty()) continue
            val bar = l.indexOf('|')
            if (bar <= 0) continue // 没有竖线 = 没给条目，交给调用方报错
            val title = l.substring(0, bar).trim().trim('"', '\'').removePrefix("* ").trim()
            val ids = l.substring(bar + 1)
                .split(',', '、', ';', ' ')
                .map { it.trim().trim('"', '\'') }
                .filter { it.isNotEmpty() }
            if (title.isNotEmpty() && ids.isNotEmpty()) out += title to ids.distinct()
        }
        return out
    }

    /**
     * 从内核的 maintain 提示词里拆出候选清单（S201）。
     *
     * 为什么解析文案而不是让内核返回结构化 JSON：候选清单本来就只有这一个消费者
     * （同一份文案既要给「面板里那次筛选」用，也要给 Agent 用）。为它加一个专用 op，
     * 等于让内核多养一份「候选」序列化口径；这里解析的是**我们自己定的格式**，
     * 且有单测钉住（`候选清单能从提示词里拆出来`）。
     *
     * 容错：格式对不上就返回空——调用方据此说「清单没解析出来」，绝不猜。
     */
    internal fun parseCandidateLines(userPrompt: String): List<CandidateLine> {
        val out = mutableListOf<CandidateLine>()
        var inBlock = false
        for (raw in userPrompt.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith("=====")) {
                inBlock = line.contains("候选")
                continue
            }
            if (!inBlock || line.isEmpty()) continue
            // 截断提示行不是候选
            if (line.startsWith("…")) continue
            val fresh = line.startsWith("* ")
            val body = if (fresh) line.removePrefix("* ").trim() else line
            val sep = body.lastIndexOf(" · ")
            if (sep <= 0) continue
            val title = body.substring(0, sep).trim()
            val degree = body.substring(sep + 3).trim().toIntOrNull() ?: continue
            if (title.isNotEmpty()) out += CandidateLine(title, fresh, degree)
        }
        return out
    }

    /**
     * 别名覆盖（S203）。质检台那块「别名覆盖」卡与 Agent 读的是同一份口径：
     * **一个节点有任何非空别名就算覆盖**，不看条数。
     *
     * 默认只给数字：上千节点的库把缺别名标题全塞进上下文，后面几轮都在背着它。
     * `full=1` 才给清单——「让 AI 补别名」这条路上，模型必须拿到准确的标题才能提别名。
     */
    private fun aliasList(nodes: List<CondenseNode>, full: Boolean): String {
        if (nodes.isEmpty()) return "这个库里还没有节点。"
        // 分母只数**有标题的节点**（S238）。以前用 nodes.size，而质检台用
        // 「非空标题」，同一个库两边可能报出不同数字，用户不知道该信谁。
        val real = nodes.filter { it.title.isNotBlank() }
        val missing = real.filter { n -> n.aliases.none { it.isNotBlank() } }.map { it.title }
        val covered = real.size - missing.size
        val head = "别名覆盖：$covered/${real.size} 个节点有别名" +
            if (missing.isEmpty()) "（全都有）。" else "（缺 ${missing.size} 个）。"
        if (!full) {
            return head + "\n要清单就 alias.list(full=1)，别猜是哪些节点。"
        }
        if (missing.isEmpty()) return head + "\n没有要补的。"
        val shown = minOf(missing.size, 60)
        val rest = missing.size - shown
        return buildString {
            append(head)
            // S270：清单上限必须写在**清单前面**。2026-12-26 真机上旧文案把
            // 「…还有 51 个没列出来」挂在 60 行标题之后，用户屏幕上只剩那一句，
            // 前面 60 个标题早滚出去了，于是读成「有 51 个节点没进入知识库」。
            // 同一句话位置不同、结论就不同，所以措辞和位置一起改：
            // 先说这是「一屏最多 60 个」的显示上限，并明确否掉「节点缺失/没进库」。
            append("\n缺别名清单（按标题，这次列 $shown 个")
            if (rest > 0) {
                append("；另有 $rest 个也缺别名，这一屏没列出来")
                append("——这是清单的条数上限（一次最多 60 个），不是节点缺失、也不是没进库")
            }
            append("）：\n")
            missing.take(60).forEach { append("- ").append(it).append('\n') }
            append("\n要补就提 alias.set：entries 一行一个节点，写成 `标题|别名1、别名2`。")
            append("别名至少 2 个字，别用动词/形容词，也别和其它节点标题撞。")
            // S238：以前这里写「清单这一次就够，不要重复调本工具」——缺口超过 60 个时，
            // 这句话等于把「整库补完」钉死在第一批上。现在补过的节点会从缺口里消失，
            // 所以同一参数再调一次，清单会**自己往前移**，不需要额外的翻页参数。
            if (missing.size > 60) {
                append("补完这 ${minOf(missing.size, 60)} 个再调一次本工具拿下一批（补过的会自动从缺口消失），")
                append("直到这里写「没有要补的」。")
            } else {
                append("这一批就是全部缺口，补完就收工。")
            }
            // S238：真机上模型拿到这 60 个标题后，又去 audit 整库（观察 42,368 字），
            // 然后在思考里把全部别名写完、输出预算耗光，一条 alias.set 都没发。
            // 标题已经在这儿了，再去读整库只会把预算烧在「看」上。
            append("清单就是全部信息：别再 audit / search / node.read 去读整库，直接写别名。")
        }
    }

    /* ────────────────── 多库（S204）────────────────── */

    private fun libMissing() =
        "拿不到知识库列表（这一路没有库信息）。让用户在「知识库」页确认库还在，再试一次。"

    /**
     * 「没找到」之前必须问一句：**是不是文件名对上了、文件本身读不出来**。
     *
     * 快照的语义是「坏的跳过、好的照给」，所以一个 frontmatter 写坏的文件在工具眼里
     * 和「不存在」长得一模一样。2026-12-09 真机上就是这么翻车的：`CopySource.md`
     * 的 edges 写成 `noteId:` 而格式要求 `note: "[^id]"`，内核正确地拒了它，
     * 而工具回了一句「「qa_src」里没有：CopySource」——用户看到的是 AI 睁眼说瞎话。
     *
     * 两类提示分开说，因为处置完全不同：
     * - 标题能对上文件名 → 「文件在，是它坏了」，请用户修文件（或换个库）；
     * - 对不上 → 「这个库另有 N 个文件读不出来」，只提醒别把「没有」当结论。
     */
    private fun brokenHint(c: LibCtx, label: String, wanted: List<String>): String {
        val broken = c.broken(label)
        if (broken.isEmpty()) return ""
        fun stemOf(s: String) = s.substringBefore('：').removeSuffix(".md").trim().lowercase()
        val asked = wanted.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val named = broken.filter { b -> asked.any { it == stemOf(b) } }
        val sb = StringBuilder()
        if (named.isNotEmpty()) {
            sb.append("\n注意：要找的「").append(wanted.joinToString("、"))
                .append("」**文件在、但读不出来**——")
            sb.append(named.take(3).joinToString("；"))
            sb.append("。这不是没这个节点，是那个文件格式坏了；")
            sb.append("让用户按别的节点的样子修 frontmatter，或先去「知识库」页看报错。")
        } else {
            sb.append("\n注意：这个库另有 ").append(broken.size).append(" 个文件读不出来（")
            sb.append(broken.take(3).joinToString("；"))
            if (broken.size > 3) sb.append("…")
            sb.append("），要找的东西可能就在里面——「没有」这个结论现在还说不准。")
        }
        return sb.toString()
    }

    /**
     * 有哪些库。**只报名字与节点数**：把别的库的节点清单全倒出来，上下文立刻被占满，
     * 而用户此刻往往只是想知道「还有哪些库」。
     */
    private fun libList(lib: LibCtx?): String {
        val c = lib ?: return libMissing()
        if (c.libs.isEmpty()) return "没有可读的知识库。"
        return buildString {
            append("知识库（当前：").append(c.currentLabel).append("）：\n")
            for (r in c.libs) {
                append("· ").append(r.label)
                if (r.root.absolutePath == c.currentRoot.absolutePath) append("（当前）")
                append(" — ").append(c.count(r.label)).append(" 个节点\n")
            }
            if (c.others().isEmpty()) {
                append("\n只有这一个库，没有别处可读。")
            } else {
                append("\n别的库默认不读：用户点名某个库、或要「把别处的东西拿过来」时才用 ")
                append("lib.search / lib.node / lib.copy。")
            }
        }.trimEnd()
    }

    /**
     * 在别的库里找。**默认搜所有其它库**：用户说「另一个库里有个讲 X 的」，
     * 往往不记得库名；让他先 lib.list 再重问一遍是白跑一趟。
     */
    private fun libSearch(lib: LibCtx?, q: String, only: String, limit: Int): String {
        val c = lib ?: return libMissing()
        val query = q.trim()
        if (query.isEmpty()) return "q 为空：给个关键词（标题、别名或陈述里的词都行）。"
        val targets: List<LibRef> = if (only.isNotBlank()) {
            val ref = c.find(only) ?: return "没有叫「$only」的库。现有：${c.libs.joinToString("、") { it.label }}"
            listOf(ref)
        } else {
            c.others()
        }
        if (targets.isEmpty()) return "只有当前这一个库（「${c.currentLabel}」），没有别处可搜。"
        val cap = limit.coerceIn(1, 30)
        val sb = StringBuilder()
        var found = 0
        var left = cap
        for (ref in targets) {
            val nodes = c.load(ref.label)
            if (nodes == null) {
                sb.append("「").append(ref.label).append("」读不出来（库可能被删或正在同步）。\n")
                continue
            }
            val hits = nodes.filter { n ->
                n.title.contains(query, ignoreCase = true) ||
                    n.aliases.any { it.contains(query, ignoreCase = true) } ||
                    n.statements.any { it.text.contains(query, ignoreCase = true) }
            }
            if (hits.isEmpty()) continue
            sb.append("「").append(ref.label).append("」命中 ").append(hits.size).append(" 个：\n")
            for (n in hits.take(left)) {
                sb.append("- ").append(n.title).append("（").append(n.statements.size)
                    .append(" 条陈述 / ").append(n.edges.size).append(" 条出边）")
                n.statements.firstOrNull()?.text?.trim()?.takeIf { it.isNotEmpty() }?.let {
                    sb.append("｜").append(it.take(40))
                }
                sb.append('\n')
            }
            found += hits.size
            left -= min(hits.size, left)
            if (left <= 0) {
                sb.append("…还有 ").append(found - cap).append(" 个没列出来（加 q 或指定 lib）。\n")
                break
            }
        }
        if (found == 0) {
            val sb2 = StringBuilder("在 ${targets.joinToString("、") { it.label }} 里没找到「$query」。")
            for (ref in targets) {
                val hint = brokenHint(c, ref.label, listOf(query))
                if (hint.isNotBlank()) sb2.append(hint)
            }
            return sb2.toString()
        }
        sb.append("\n要看某个：lib.node(lib=库名, title=标题)；要搬过来：lib.copy。")
        return sb.toString().trimEnd()
    }

    /** 读别的库里的一个节点。**只读**：要拿过来用 lib.copy（那才是写，且要确认）。 */
    private fun libNode(lib: LibCtx?, label: String, title: String): String {
        val c = lib ?: return libMissing()
        if (label.isBlank()) return "要指定库名：lib.node(lib=..., title=...)。现有：${c.libs.joinToString("、") { it.label }}"
        val ref = c.find(label) ?: return "没有叫「$label」的库。"
        if (title.isBlank()) return "要指定节点标题。"
        val nodes = c.load(ref.label) ?: return "「${ref.label}」读不出来（库可能被删或正在同步）。"
        val n = nodes.firstOrNull { it.title == title }
            ?: return "「${ref.label}」里没有节点「$title」。" + brokenHint(c, ref.label, listOf(title))
        return buildString {
            append("「").append(ref.label).append("」的《").append(n.title).append("》")
            append("（").append(n.status).append(" · ").append(n.statements.size)
                .append(" 条陈述 · ").append(n.edges.size).append(" 条出边）\n")
            if (n.aliases.isNotEmpty()) append("别名：").append(n.aliases.joinToString("、")).append('\n')
            if (n.statements.isEmpty()) {
                append("（没有陈述）\n")
            } else {
                append("陈述：\n")
                n.statements.take(40).forEachIndexed { i, st ->
                    append(i + 1).append(". ").append(st.text.trim()).append('\n')
                }
                if (n.statements.size > 40) append("…还有 ${n.statements.size - 40} 条没列\n")
            }
            if (n.edges.isNotEmpty()) {
                append("出边（写在它自己文件里；入边不在这里）：\n")
                n.edges.take(40).forEach { e ->
                    append("- ").append(e.type).append(" → ").append(e.to)
                    if (e.noteText.isNotBlank()) append("：").append(e.noteText.trim().take(60))
                    append('\n')
                }
                if (n.edges.size > 40) append("…还有 ${n.edges.size - 40} 条\n")
            }
            append("\n这是只读内容。要搬进当前库就提 lib.copy(lib=..., titles=[\"").append(n.title).append("\"])。")
        }
    }

    private fun overview(nodes: List<CondenseNode>): String {
        val known = nodes.mapTo(HashSet()) { it.title }
        val edges = nodes.sumOf { n -> n.edges.count { it.to in known } }
        val dangling = nodes.sumOf { n -> n.edges.count { it.to !in known } }
        val stmts = nodes.sumOf { it.statements.size }
        val byStatus = nodes.groupingBy { it.status.label }.eachCount()
            .entries.sortedByDescending { it.value }
            .joinToString(" / ") { "${it.key} ${it.value}" }
        val isolated = nodes.filter { n ->
            n.edges.none { it.to in known } && nodes.none { m -> m.edges.any { it.to == n.title } }
        }
        val sb = StringBuilder()
        sb.append("节点 ${nodes.size} · 关系 $edges · 陈述 $stmts\n")
        sb.append("状态：$byStatus\n")
        if (dangling > 0) sb.append("悬空边 $dangling（指向不存在的节点）\n")
        if (isolated.isNotEmpty()) {
            sb.append("孤立节点 ${isolated.size}：")
            val shown = isolated.limitTo(AgentLimits.listLimit)
            sb.append(shown.joinToString("、") { it.title })
            if (shown.size < isolated.size) sb.append(" 等")
            sb.append('\n')
        }
        if (isolated.isEmpty() && dangling == 0) sb.append("结构上没有孤立节点或悬空边。\n")
        return sb.toString().trimEnd()
    }

    private fun search(nodes: List<CondenseNode>, q: String, limit: Int): String {
        val needle = q.trim()
        if (needle.isEmpty()) return "缺少 q 参数：给我一个关键词。"
        val hitTitle = mutableListOf<String>()
        val hitStmt = mutableListOf<Pair<String, String>>()
        for (n in nodes) {
            if (n.title.contains(needle, ignoreCase = true)) hitTitle += n.title
            for (s in n.statements) {
                if (s.text.contains(needle, ignoreCase = true)) {
                    hitStmt += n.title to s.text
                    break
                }
            }
        }
        // S269：空结果不能只说"没有命中"。以前模型看到这一句会换个词再搜一遍，
        // 而 search 是逐字子串匹配——换词本来就不可能命中，它是在花用户的钱撞墙。
        // 这里把匹配语义、扫描范围、以及「还能做什么」一次说清。
        if (hitTitle.isEmpty() && hitStmt.isEmpty()) {
            return "没有命中「$needle」的节点（已扫全库 ${nodes.size} 个节点的标题与陈述）。\n" +
                "graph.search 是**逐字子串匹配**：换近义词、换词序、加空格都不会命中，" +
                "同一个意思再问一次结果也一样。\n" +
                "要么改用节点里真正出现过的词，要么换维度：alias.list 看别名、" +
                "graph.audit 看结构、graph.overview 看全貌。"
        }
        val sb = StringBuilder()
        val cap = if (limit > 0) limit else AgentLimits.listLimit
        sb.append("命中 ${hitTitle.size + hitStmt.size} 个节点${if (cap > 0) "（最多列 $cap）" else ""}\n")
        hitTitle.limitTo(cap).forEach { sb.append("- $it（标题命中）\n") }
        hitStmt.limitTo(cap).forEach { (t, s) ->
            sb.append("- $t（陈述命中）：$s\n")
        }
        return sb.toString().trimEnd()
    }

    private fun read(nodes: List<CondenseNode>, title: String): String {
        val n = nodes.firstOrNull { it.title == title }
            // S269：原来的「先用 graph.search 找准确标题」会让模型 search→read→search 来回跳。
            // node.read 只认标题逐字一致，别名和近似写法本来就进不来；把这一点写明，
            // 并给出真正能走通的两条路，它才不会再拿同一串试第二遍。
            ?: return "没有这个节点：「$title」（库里 ${nodes.size} 个节点的标题都不是它）。\n" +
                "node.read 只认**标题逐字一致**，别名、简称、加书名号都进不来，" +
                "同一串再试一次结果一样。\n" +
                "两条路：alias.list 查这个说法的别名指向哪个标题；" +
                "或用 graph.search 拿标题里真正出现过的词去找。"
        val sb = StringBuilder()
        sb.append("节点「${n.title}」（${n.status.label}）\n")
        sb.append("陈述 ${n.statements.size} 条：\n")
        for (s in n.statements) {
            val src = n.statementFootnotes[s.footnoteId]?.kind?.wire ?: "?"
            sb.append("[${s.footnoteId}] ${s.text}（$src）\n")
        }
        val out = n.edges
        if (out.isNotEmpty()) {
            sb.append("出边 ${out.size}：\n")
            out.forEach { e ->
                val note = if (e.noteText.isNotBlank()) "｜${e.noteText.take(30)}" else ""
                sb.append("→ ${e.to}（${e.type}，noteId=${e.noteId}$note）\n")
            }
        }
        val incoming = nodes.filter { m -> m.edges.any { it.to == n.title } }
        if (incoming.isNotEmpty()) {
            sb.append("入边 ${incoming.size}：\n")
            incoming.take(12).forEach { m ->
                val types = m.edges.filter { it.to == n.title }.joinToString("/") { it.type }
                sb.append("← ${m.title}（$types）\n")
            }
        }
        n.srs.due?.let { sb.append("复习：下次 $it，已复习 ${n.srs.reps.toInt()} 次\n") }
        return sb.toString().trimEnd()
    }

    private fun neighbors(nodes: List<CondenseNode>, title: String, depth: Int): String {
        val exists = nodes.any { it.title == title }
        if (!exists) return "没有这个节点：「$title」。"
        val byTitle = nodes.associateBy { it.title }
        val seen = LinkedHashSet<String>()
        var frontier = listOf(title)
        repeat(depth) {
            val next = mutableListOf<String>()
            for (t in frontier) {
                val n = byTitle[t] ?: continue
                for (e in n.edges) {
                    if (e.to in byTitle && seen.add(e.to)) next += e.to
                }
                // 入边也算邻域：只给出边会让"谁指向我"永远查不到
                for (m in nodes) {
                    if (m.edges.any { it.to == t } && seen.add(m.title)) next += m.title
                }
            }
            frontier = next
        }
        seen.remove(title)
        if (seen.isEmpty()) return "「$title」没有任何关系边。"
        val sb = StringBuilder("「$title」${depth} 跳内 ${seen.size} 个邻居：\n")
        for (t in seen.limitTo(AgentLimits.listLimit)) {
            val n = byTitle[t] ?: continue
            val outT = n.edges.filter { it.to == title }.map { it.type }
            val inT = byTitle[title]?.edges?.filter { it.to == t }?.map { it.type }.orEmpty()
            val rel = (outT + inT).distinct().joinToString("/").ifEmpty { "间接" }
            sb.append("- $t（$rel）\n")
        }
        if (AgentLimits.listLimit > 0 && seen.size > AgentLimits.listLimit) sb.append("…还有 ${seen.size - AgentLimits.listLimit} 个\n")
        return sb.toString().trimEnd()
    }

    /* ────────────────── 诊断算法（纯函数，有单测） ────────────────── */

    /**
     * 归一化：去掉空白、标点与**中文虚词**，英文小写。
     *
     * 虚词要去的理由（S120 实测）：`适用范围` 与 `适用的范围` 只差一个"的"，
     * 但 bigram 从 3 个变 4 个，Dice 掉到 0.57——差一点就被判成"不像"。
     * 人看这两个标题是同一件事，算法也该是。
     */
    internal fun norm(s: String): String {
        val sb = StringBuilder(s.length)
        for (c in s) {
            when {
                c.isWhitespace() -> {}
                c in STOP_CHARS -> {}
                c.isLetterOrDigit() -> sb.append(c.lowercaseChar())
                else -> {}
            }
        }
        return sb.toString()
    }

    /** 只去掉最没有实义的一小撮：去多了会把"上下""前后"这种真语义也削掉。 */
    private val STOP_CHARS = setOf('的', '了', '是', '在', '和', '与', '及', '之', '其', '也')

    /** 字符二元组。抽出来是为了在批量比较时**只算一次**（冗余扫描会反复用同一条陈述）。 */
    internal fun shingles(s: String): Set<String> {
        val x = norm(s)
        if (x.length < 2) return if (x.isEmpty()) emptySet() else setOf(x)
        val out = HashSet<String>(x.length)
        for (i in 0 until x.length - 1) out += x.substring(i, i + 2)
        return out
    }

    /** 两个 bigram 集合的 Dice 相似度。 */
    internal fun diceSets(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
        val inter = a.count { it in b }
        return 2.0 * inter / (a.size + b.size)
    }

    /**
     * 字符二元组 Dice 相似度（0~1）。
     *
     * 为什么不用编辑距离：标题普遍很短（4~12 字），编辑距离对"增删两个字"过于敏感，
     * 而 bigram 交集更像人判断"这俩是不是一回事"的方式。
     */
    internal fun dice(a: String, b: String): Double = diceSets(shingles(a), shingles(b))

    /** 一条陈述被另一堆陈述"覆盖"的程度：取最大相似度。 */
    internal fun coverage(stmt: String, others: List<String>): Double =
        others.maxOfOrNull { dice(stmt, it) } ?: 0.0

    /**
     * 冗余候选（同一层之间内容重复）。
     *
     * 打分 = max(标题相似, 陈述互相覆盖率)。**取 max 而不是加权**：
     * 标题几乎一样但内容不同（"适用范围" vs "适用边界"）和标题不同但陈述照抄，
     * 是两个独立的强信号，任何一个成立都值得人看一眼。
     *
     * ## 规模
     *
     * 陈述层比较是 O(n²·m²)，所以：
     * - 小库（≤300 节点）**全量比**。标题不同但内容照抄的情况必须能抓到——
     *   那正是"两个节点其实是一回事"的最强证据，用标题做前置过滤会把它漏掉（实测踩到）。
     * - 大库先比标题，只在标题相近时才下沉到陈述，并在输出里写明"这次只比了标题"，
     *   不让模型把抽样说成全量。
     */
    internal fun redundancy(nodes: List<CondenseNode>, minScore: Double): String {
        if (nodes.size < 2) return "库里的节点不足两个，没有可比的东西。"
        val full = nodes.size <= 300
        // bigram 只算一次：两两比较会反复用到同一条陈述/标题
        val titleSets = nodes.map { shingles(it.title) }
        val stmtSets = nodes.map { n -> n.statements.map { shingles(it.text) } }
        val pairs = mutableListOf<Triple<String, String, Double>>()
        for (i in nodes.indices) {
            for (j in i + 1 until nodes.size) {
                val t = diceSets(titleSets[i], titleSets[j])
                var overlap = 0.0
                val sa = stmtSets[i]
                val sb = stmtSets[j]
                if (sa.isNotEmpty() && sb.isNotEmpty() && (full || t >= minScore * 0.8)) {
                    val ca = sa.map { a -> sb.maxOf { diceSets(a, it) } }
                    val cb = sb.map { b -> sa.maxOf { diceSets(b, it) } }
                    // 两个方向的平均值取大：一个是"甲的每条能不能在乙里找到"，反之亦然。
                    // 单向才说明"乙是甲的子集"，那通常是下钻，不是重复；双向高才是同一件事。
                    overlap = min(ca.average(), cb.average())
                }
                val score = max(t, overlap)
                if (score >= minScore) pairs += Triple(nodes[i].title, nodes[j].title, score)
            }
        }
        if (pairs.isEmpty()) {
            return if (full) "没有达到 $minScore 的重复候选。"
            else "没有达到 $minScore 的重复候选（库较大，这次只比了标题相近的节点）。"
        }
        pairs.sortByDescending { it.third }
        val sb = StringBuilder("重复候选 ${pairs.size} 组（分数越高越像同一件事）：\n")
        pairs.limitTo(AgentLimits.listLimit).forEach { (a, b, s) ->
            sb.append("- %.2f  「%s」 ↔  「%s」\n".format(s, a, b))
        }
        if (AgentLimits.listLimit > 0 && pairs.size > AgentLimits.listLimit) {
            sb.append("…另有 ${pairs.size - AgentLimits.listLimit} 组，可提高 minScore 收窄\n")
        }
        if (!full) sb.append("（库较大，陈述层只比了标题相近的对，结论不要当全量）\n")
        sb.append("提示：标题像但陈述不同，往往是两个不同概念；要判断该不该合并，用 node.read 看两边陈述。")
        return sb.toString()
    }

    /**
     * 父子粒度重叠：**父节点里的内容被子节点完整重复**。
     *
     * 这是用户报过的真实问题：父的「适用范围」列了七八条具体任务，子节点又列了一遍。
     * 判据不是标题，是「父的每条陈述，能不能在子里找到近似版本」。
     */
    internal fun parentChildOverlap(nodes: List<CondenseNode>, minOverlap: Double): String {
        val byTitle = nodes.associateBy { it.title }
        val rows = mutableListOf<Triple<String, String, Double>>()
        for (p in nodes) {
            val kids = p.edges.mapNotNull { byTitle[it.to] }.distinctBy { it.title }
            if (kids.isEmpty() || p.statements.isEmpty()) continue
            val ps = p.statements.map { it.text }
            for (k in kids) {
                val ks = k.statements.map { it.text }
                if (ks.isEmpty()) continue
                val hit = ks.count { coverage(it, ps) >= 0.72 }
                val ratio = hit.toDouble() / ks.size
                if (ratio >= minOverlap) rows += Triple(p.title, k.title, ratio)
            }
        }
        if (rows.isEmpty()) {
            return "没有发现父子内容重叠（阈值 $minOverlap）。" +
                "但注意：这只说明字面不像，粒度是否失衡还要看两边的抽象层级。"
        }
        rows.sortByDescending { it.third }
        val sb = StringBuilder("父子内容重叠 ${rows.size} 处（子的陈述有多少比例能在这条父里找到）：\n")
        rows.limitTo(AgentLimits.listLimit).forEach { (p, k, r) ->
            sb.append("- %.0f%%  「%s」→「%s」\n".format(r * 100, p, k))
        }
        sb.append("收法：清单留在子节点，父节点只留一句概括，然后用 stmt.absorb 把父里那几条并成一句。")
        return sb.toString()
    }

    private fun lint(nodes: List<CondenseNode>): String {
        val known = nodes.mapTo(HashSet()) { it.title }
        val isolated = nodes.filter { n ->
            n.edges.none { it.to in known } && nodes.none { m -> m.edges.any { it.to == n.title } }
        }
        val dangling = nodes.flatMap { n -> n.edges.filter { it.to !in known }.map { n.title to it.to } }
        val candidates = nodes.filter { it.status.wire == "候选" }
        val longTitles = nodes.filter { it.title.length > 24 }
        val noStmt = nodes.filter { it.statements.isEmpty() }
        val sb = StringBuilder("结构体检：\n")
        sb.append("- 孤立节点 ${isolated.size}")
        if (isolated.isNotEmpty()) sb.append("：" + isolated.limitTo(AgentLimits.listLimit).joinToString("、") { it.title })
        sb.append('\n')
        sb.append("- 悬空边 ${dangling.size}")
        if (dangling.isNotEmpty()) sb.append("：" + dangling.limitTo(AgentLimits.listLimit).joinToString("、") { "${it.first}→${it.second}" })
        sb.append('\n')
        sb.append("- 候选积压 ${candidates.size}（还没认可）\n")
        sb.append("- 空节点 ${noStmt.size}")
        if (noStmt.isNotEmpty()) sb.append("：" + noStmt.limitTo(AgentLimits.listLimit).joinToString("、") { it.title })
        sb.append('\n')
        sb.append("- 超长标题 ${longTitles.size}")
        if (longTitles.isNotEmpty()) sb.append("（>24 字，图上会被截断）")
        sb.append('\n')
        val big = nodes.maxByOrNull { it.statements.size }
        if (big != null && big.statements.size >= 8) {
            sb.append("- 陈述最多：「${big.title}」${big.statements.size} 条——可能是粒度太粗，值得拆\n")
        }
        return sb.toString().trimEnd()
    }

    /**
     * S171：批量审计。真机实测（2026-12-04）：Agent 想给 5 个孤立节点补边，
     * 逐个 node.read 读到第 3 个就撞上 6 步上限，提案一条没出。
     * 这个工具把「孤立节点的陈述 + 全库标题」一次给全，让补边在 1~2 步内完成。
     */
    private fun audit(nodes: List<CondenseNode>, scope: String, limit: Int = 0): String {
        val known = nodes.mapTo(HashSet()) { it.title }
        val isolated = nodes.filter { n ->
            n.edges.none { it.to in known } && nodes.none { m -> m.edges.any { it.to == n.title } }
        }
        val nodeCap = if (limit > 0) limit else AgentLimits.auditNodes
        val picked = (if (scope == "all") nodes else isolated).limitTo(nodeCap)
        val stmtCap = AgentLimits.auditStatements
        val titleCap = AgentLimits.listLimit
        val sb = StringBuilder()
        sb.append("结构审计 scope=$scope：节点 ${nodes.size} · 关系 ${nodes.sumOf { it.edges.size }} · 孤立 ${isolated.size}\n")
        if (picked.isEmpty()) sb.append("没有可审计的节点。\n")
        for (n in picked) {
            sb.append("\n## ${n.title}（${n.status.label}）\n")
            n.statements.limitTo(stmtCap).forEach { s -> sb.append("[${s.footnoteId}] ${s.text}\n") }
            n.edges.limitTo(AgentLimits.listLimit).forEach { e ->
                sb.append("→ ${e.to}（${e.type}，noteId=${e.noteId}）\n")
            }
        }
        if (scope != "all" && isolated.size > picked.size) {
            sb.append("\n（还有 ${isolated.size - picked.size} 个孤立节点没列；设置里把审计节点上限调大或设 0）\n")
        }
        sb.append("\n全库标题（补边只能连这些，逐字一致）：\n")
        val shownTitles = nodes.limitTo(titleCap)
        sb.append(shownTitles.joinToString("、") { it.title })
        if (shownTitles.size < nodes.size) sb.append(" …还有 ${nodes.size - shownTitles.size} 个")
        sb.append('\n')
        return sb.toString().trimEnd()
    }

    /** S171：一次列全关系，纠类型不必逐个 node.read。 */
    private fun edges(nodes: List<CondenseNode>, limit: Int): String {
        val known = nodes.mapTo(HashSet()) { it.title }
        val all = nodes.flatMap { n -> n.edges.map { n.title to it } }
        if (all.isEmpty()) return "全库没有关系边。"
        val cap = if (limit > 0) limit else AgentLimits.listLimit
        val sb = StringBuilder("全库关系 ${all.size} 条${if (cap > 0) "（最多列 $cap）" else ""}：\n")
        all.limitTo(cap).forEach { (from, e) ->
            val dangling = if (e.to !in known) "（悬空：目标不存在）" else ""
            val note = if (e.noteText.isNotBlank()) "｜${e.noteText}" else ""
            sb.append("- $from --${e.type}--> ${e.to} · noteId=${e.noteId}$dangling$note\n")
        }
        if (cap > 0 && all.size > cap) sb.append("…还有 ${all.size - cap} 条\n")
        return sb.toString().trimEnd()
    }

    /* ────────────────── 写提案 ────────────────── */

    /** 提案构造结果。失败要带原因，模型据此改参数重试，而不是整轮作废。 */
    sealed interface ProposalResult {
        data class Ok(val proposal: AgentProposal) : ProposalResult
        data class Bad(val reason: String) : ProposalResult
    }

    /**
     * 把一个写工具调用变成**可展示、可校验**的提案。
     *
     * 校验放在这里而不是执行时：用户在点确认之前就该知道"这个节点不存在"，
     * 而不是点完看到一个失败。
     */
    fun proposal(
        name: String,
        args: Map<String, String>,
        why: String,
        nodes: List<CondenseNode>,
        /** 目标面（S199）。goal.* 用它校验目标边界；其它工具用不到。 */
        goal: GoalCtx? = null,
        /** 当前记忆全文（`agent/memory.md`）。只用于去重，不参与其它判断。 */
        knownMemory: String = "",
        /** 多库面（S204）。只有 `lib.copy` 用它。 */
        lib: LibCtx? = null,
        /** 文档提取面（S255）。只有 `extract.apply` 用它。 */
        extract: ExtractCtx? = null,
    ): ProposalResult {
        val byTitle = nodes.associateBy { it.title }
        fun node(t: String?) = t?.let { byTitle[it] }
        return when (name) {
            "extract.apply" -> {
                val c = extract ?: return ProposalResult.Bad("拿不到库目录，无法提交提取结果")
                val material = args["material"].orEmpty().trim()
                if (material.isEmpty()) return ProposalResult.Bad("material 为空：要提交哪篇材料？先 extract.list()")
                val s = ExtractReactStore.load(c.root, material)
                    ?: return ProposalResult.Bad("《$material》还没有 ReAct 会话：先 extract.read + extract.stage")
                if (s.status == "applied") {
                    return ProposalResult.Bad("《$material》已经提交落盘过了，不用重复提")
                }
                if (s.isEmpty) {
                    return ProposalResult.Bad("《$material》会话里没有暂存节点：先把原文读完并 extract.stage")
                }
                ProposalResult.Ok(
                    AgentProposal(
                        op = name,
                        title = material,
                        headline = "把《$material》的 ReAct 提取结果落盘",
                        detail = buildString {
                            append("暂存 ").append(s.nodeCount).append(" 个节点 / ")
                            append(s.edgeCount).append(" 条边")
                            append("（读完 ").append(s.cursor).append("/").append(s.totalChars).append(" 字）\n")
                            if (s.cursor < s.totalChars) {
                                append("注意：原文还有 ").append(s.totalChars - s.cursor)
                                append(" 字没读，没读的部分不会进库。\n")
                            }
                            append("确认后写入知识节点并生成提取缓存；重复概念按标题合并。")
                        },
                        args = args + ("material" to material),
                        why = why,
                    ),
                )
            }
            "stmt.absorb" -> {
                val t = args["title"].orEmpty()
                val n = node(t) ?: return ProposalResult.Bad("没有节点「$t」")
                val text = args["text"].orEmpty().trim()
                if (text.isEmpty()) return ProposalResult.Bad("text 为空：融合后的那句话是什么？")
                val ids = args["absorbs"].orEmpty().split('\n').map { it.trim() }.filter { it.isNotEmpty() }
                if (ids.isEmpty()) return ProposalResult.Bad("absorbs 为空：要融合哪几条？给脚注 id")
                val unknown = ids.filter { id -> n.statements.none { it.footnoteId == id } }
                if (unknown.isNotEmpty()) return ProposalResult.Bad("这些脚注 id 不在「$t」里：${unknown.joinToString("、")}")
                val detail = buildString {
                    append("融合成一条：$text\n")
                    append("被融合（进历史，不丢内容）：\n")
                    ids.forEach { id ->
                        val s = n.statements.first { it.footnoteId == id }
                        append("· [$id] ${s.text.take(70)}${if (s.text.length > 70) "…" else ""}\n")
                    }
                    append("影响：「$t」陈述 ${n.statements.size} → ${n.statements.size - ids.size + 1} 条")
                }
                ProposalResult.Ok(
                    AgentProposal(
                        op = name,
                        title = t,
                        headline = "融合「$t」的 ${ids.size} 条陈述",
                        detail = detail.trimEnd(),
                        args = args + ("absorbs" to ids.joinToString("\n")),
                        why = why,
                    ),
                )
            }
            "stmt.delete" -> {
                val t = args["title"].orEmpty()
                val n = node(t) ?: return ProposalResult.Bad("没有节点「$t」")
                val fid = args["footnoteId"].orEmpty()
                val s = n.statements.firstOrNull { it.footnoteId == fid }
                    ?: return ProposalResult.Bad("「$t」里没有脚注 id=$fid 的陈述")
                if (n.statements.size <= 1) {
                    return ProposalResult.Bad("「$t」只剩这一条陈述，删了节点就空了（内核会拒绝）")
                }
                val wire = n.statementFootnotes[fid]?.kind?.wire.orEmpty()
                ProposalResult.Ok(
                    AgentProposal(
                        op = name, title = t,
                        headline = "删掉「$t」的一条陈述",
                        detail = buildString {
                            append("将删除：").append(s.text).append('\n')
                            append("来源：").append(kindText(wire))
                            // 用户的话被删是不可逆的，必须在确认前说清楚——
                            // 内核对 user 陈述有额外保护，而这里走的是"用户授权"通道，拦不住
                            if (wire == "user") {
                                append("（**这是你自己的原话**。AI 默认不能删，你确认后才会删）")
                            }
                            append('\n')
                            append("影响：陈述 ${n.statements.size} → ${n.statements.size - 1}；")
                            append("这条的复习计划一并消失，内容只能从 git 历史里找")
                        },
                        args = args, why = why,
                    ),
                )
            }

            "stmt.move" -> {
                val from = args["from"].orEmpty()
                val to = args["to"].orEmpty()
                if (from == to) return ProposalResult.Bad("源节点和目标节点是同一个")
                val nf = node(from) ?: return ProposalResult.Bad("没有节点「$from」")
                val nt = node(to) ?: return ProposalResult.Bad("没有节点「$to」")
                val fid = args["footnoteId"].orEmpty()
                val s = nf.statements.firstOrNull { it.footnoteId == fid }
                    ?: return ProposalResult.Bad("「$from」里没有脚注 id=$fid 的陈述")
                if (nf.statements.size <= 1) {
                    return ProposalResult.Bad("「$from」只剩这一条，挪走就成了空节点")
                }
                ProposalResult.Ok(
                    AgentProposal(
                        op = name, title = from,
                        headline = "把一条陈述从「$from」挪到「$to」",
                        detail = buildString {
                            append("将挪走：").append(s.text).append('\n')
                            append("来源：").append(kindText(nf.statementFootnotes[fid]?.kind?.wire.orEmpty())).append('\n')
                            append("影响：「$from」陈述 ${nf.statements.size} → ${nf.statements.size - 1}；")
                            append("「$to」${nt.statements.size} → ${nt.statements.size + 1}；")
                            append("脚注 id 与依据原样带走（可核对链不断）")
                        },
                        args = args, why = why,
                    ),
                )
            }

            "node.delete" -> {
                val t = args["title"].orEmpty()
                val n = node(t) ?: return ProposalResult.Bad("没有节点「$t」")
                val mine = n.statements.count {
                    n.statementFootnotes[it.footnoteId]?.kind?.wire == "user"
                }
                if (mine > 0) {
                    // 这条不是"我们做不到"，是产品底线：AI 不能删用户自己写的东西。
                    // 提前拒绝，好过让用户点完确认再看到失败。
                    return ProposalResult.Bad(
                        "「$t」里有 $mine 条你自己的原话，内核不允许删除含你原话的节点。" +
                            "想合并的话可以先用 stmt.move 把它们挪到别的节点。",
                    )
                }
                val incoming = nodes.filter { m -> m.edges.any { it.to == t } }
                val edgeCount = incoming.sumOf { m -> m.edges.count { it.to == t } }
                ProposalResult.Ok(
                    AgentProposal(
                        op = name, title = t,
                        headline = "删掉节点「$t」",
                        detail = buildString {
                            append("影响：\n")
                            append("· 「$t」的 ${n.statements.size} 条陈述全部删除\n")
                            if (edgeCount > 0) {
                                append("· ${incoming.size} 个节点指向它的 $edgeCount 条关系会被清理（含说明脚注）\n")
                            }
                            append("· 不可撤销：App 里没有回收站，只能从 git 历史找回")
                        },
                        args = args, why = why,
                    ),
                )
            }

            "node.rename" -> {
                val old = args["old"].orEmpty()
                val new = args["new"].orEmpty().trim()
                if (node(old) == null) return ProposalResult.Bad("没有节点「$old」")
                if (new.isEmpty()) return ProposalResult.Bad("new 为空")
                if (byTitle.containsKey(new)) return ProposalResult.Bad("已经有「$new」了")
                val refs = nodes.sumOf { m -> m.edges.count { it.to == old } }
                ProposalResult.Ok(
                    AgentProposal(
                        op = name, title = old,
                        headline = "改名：「$old」→「$new」",
                        detail = "影响：$refs 条指向它的关系会一起改；文件名与历史跟着走。",
                        args = args, why = why,
                    ),
                )
            }
            "edge.add" -> {
                val from = args["from"].orEmpty()
                val to = args["to"].orEmpty()
                val type = args["type"].orEmpty().trim()
                if (node(from) == null) return ProposalResult.Bad("没有节点「$from」")
                if (node(to) == null) return ProposalResult.Bad("没有节点「$to」")
                if (type.isEmpty()) return ProposalResult.Bad("type 为空（Base / Mention / Use / Contradicts…）")
                ProposalResult.Ok(
                    AgentProposal(
                        op = name, title = from,
                        headline = "加关系：$from —$type→ $to",
                        detail = args["note"]?.takeIf { it.isNotBlank() }?.let { "说明：$it" } ?: "无说明",
                        args = args, why = why,
                    ),
                )
            }
            "edge.remove" -> {
                val from = args["from"].orEmpty()
                val noteId = args["noteId"].orEmpty()
                val n = node(from) ?: return ProposalResult.Bad("没有节点「$from」")
                val e = n.edges.firstOrNull { it.noteId == noteId }
                    ?: return ProposalResult.Bad("「$from」里没有 noteId=$noteId 的关系")
                ProposalResult.Ok(
                    AgentProposal(
                        op = name, title = from,
                        headline = "删关系：$from —${e.type}→ ${e.to}",
                        detail = if (e.noteText.isNotBlank()) "这条关系的说明：${e.noteText}" else "无说明",
                        args = args, why = why,
                    ),
                )
            }
            "edge.edit" -> {
                val from = args["from"].orEmpty()
                val noteId = args["noteId"].orEmpty()
                val n = node(from) ?: return ProposalResult.Bad("没有节点「$from」")
                val e = n.edges.firstOrNull { it.noteId == noteId }
                    ?: return ProposalResult.Bad("「$from」里没有 noteId=$noteId 的关系")
                if (args["type"].isNullOrBlank() && args["note"].isNullOrBlank()) {
                    return ProposalResult.Bad("type 和 note 至少要改一个")
                }
                ProposalResult.Ok(
                    AgentProposal(
                        op = name, title = from,
                        headline = "改关系：$from —${e.type}→ ${e.to}",
                        detail = buildString {
                            args["type"]?.takeIf { it.isNotBlank() }?.let { append("类型：${e.type} → $it\n") }
                            args["note"]?.let { append("说明：${e.noteText.ifBlank { "（空）" }} → $it") }
                        }.trimEnd(),
                        args = args, why = why,
                    ),
                )
            }
            "memory.remember" -> {
                val text = args["text"].orEmpty().trim()
                if (text.isEmpty()) return ProposalResult.Bad("text 为空：要记住什么？")
                if (text.length > 240) return ProposalResult.Bad("一条记忆别超过 240 字，拆成几条")
                // 已经记过就不给卡片：用户点开看到一张和记忆里一模一样的卡，
                // 只会怀疑"到底记没记住"。用 contains 而不是全等——模型每次的措辞会略有出入。
                if (knownMemory.isNotBlank() && knownMemory.contains(text)) {
                    return ProposalResult.Bad("这条已经在记忆里了，不用重复记")
                }
                ProposalResult.Ok(
                    AgentProposal(
                        op = name,
                        title = "记忆",
                        headline = "记住一条约定",
                        detail = buildString {
                            append("节：").append(args["section"]?.takeIf { it.isNotBlank() } ?: "这个库的约定")
                            append('\n').append("内容：").append(text)
                            append('\n').append("影响：写进 agent/memory.md，以后每次对话都会带上")
                        },
                        args = args,
                        why = why,
                    ),
                )
            }
            "goal.add", "goal.remove" -> {
                // 目标面（S199）：只做**当前目标**的加减一个节点。
                // 起草新目标 / 从候选里挑一批不在这里——那是批量确认，候选项上百个，
                // 塞进对话只会让模型替代用户做筛选，也会把上下文占满（见 goal.candidates 的注释）。
                val ctx = goal ?: return ProposalResult.Bad("拿不到 goals.json，改不了目标")
                val cur = currentGoal(ctx)
                    ?: return ProposalResult.Bad("当前没有激活的学习目标：先让用户建一个或选一个")
                val t = args["title"].orEmpty().trim()
                if (t.isEmpty()) return ProposalResult.Bad("title 为空：要哪个节点？")
                val n = node(t) ?: return ProposalResult.Bad("没有节点「$t」")
                val already = cur.inGoal(t)
                if (name == "goal.add" && already) {
                    return ProposalResult.Bad("「$t」已经在目标「${cur.title}」里了")
                }
                if (name == "goal.remove" && !already) {
                    return ProposalResult.Bad("「$t」不在目标「${cur.title}」里，不用移出")
                }
                val stmts = n.statements.size
                ProposalResult.Ok(
                    AgentProposal(
                        op = name,
                        title = t,
                        headline = if (name == "goal.add") {
                            "把「$t」加进目标「${cur.title}」"
                        } else {
                            "把「$t」移出目标「${cur.title}」"
                        },
                        detail = buildString {
                            // S249：只留这个动作的后果。「目标现在：N 个节点 / M 条」是面板里
                            // 已经有的状态；「（少于这个数说明有被你移出过的条目，会跳过）」
                            // 是口径解释——两者都只是灰字。
                            if (name == "goal.add") {
                                append("约 $stmts 条陈述进复习队列")
                            } else {
                                append("$stmts 条陈述不再进复习队列\n")
                                // 确认卡是纯文本，不认 Markdown——这里别用 ** 强调，会原样显示出来
                                append("同时进排除列表，以后不再建议")
                            }
                        },
                        // goalId 在构造时就定死：执行时不再读一次盘，
                        // 免得「确认卡上写的是一个目标、写进另一个」。
                        args = args + ("goalId" to cur.id),
                        why = why,
                    ),
                )
            }
            "goal.create" -> {
                // 起草新目标（S248）：面板里「让 AI 挑节点」那一整块搬进对话。
                //
                // 和 goal.batch 的差别只有两点：它不依赖「当前目标」（它就是来建目标的），
                // 以及**重名必须拒**——两条同名目标在切换列表里长得一模一样，用户没法选。
                //
                // 为什么这件事该由模型做：`goal.batch` 只需要判断「哪些新节点该补」，
                // 起草还要判断「这个概念重不重要、该不该覆盖」——要读标题与连接数，
                // 这是判断，不是配置。配置（改名 / 删除 / 切换）仍然只在面板里。
                val ctx = goal ?: return ProposalResult.Bad("拿不到 goals.json，建不了目标")
                val title = args["title"].orEmpty().replace("\n", " ").trim()
                if (title.isEmpty()) return ProposalResult.Bad("title 为空：新目标叫什么？")
                if (title.length > 40) return ProposalResult.Bad("目标名超过 40 字，起短一点")
                if (ctx.goals.goals.any { it.title == title }) {
                    return ProposalResult.Bad(
                        "已经有同名目标「$title」：要往里补就用 goal.batch，想建新的就换个名字",
                    )
                }
                val raw = args["titles"].orEmpty()
                    .replace("\r", "")
                    .split('\n', '|', ';', '、')
                    .map { it.trim().trim('"', '\'').removePrefix("* ").trim() }
                    .filter { it.isNotEmpty() }
                if (raw.isEmpty()) {
                    return ProposalResult.Bad(
                        "titles 为空：这个目标先收哪些节点？先 goal.candidates(full=1) 读清单，标题逐字复制",
                    )
                }
                val seen = LinkedHashSet<String>()
                val pick = mutableListOf<CondenseNode>()
                val unknown = mutableListOf<String>()
                for (t in raw) {
                    if (!seen.add(t)) continue
                    val n = node(t)
                    if (n == null) unknown += t else pick += n
                }
                if (pick.isEmpty()) {
                    return ProposalResult.Bad(
                        "这批标题一个都不在库里" +
                            (if (unknown.isNotEmpty()) "：" + unknown.joinToString("、") else "") +
                            "。先 goal.candidates(full=1) 读清单，标题要逐字复制",
                    )
                }
                val stmts = pick.sumOf { it.statements.size }
                // S256：新目标里还没有任何排除/判定，所以**整节点采用**：每条都会进目标。
                // 把这份事实写进卡里（含「0 条 ✗」），用户展开就能确认它是逐条对齐过的。
                val keepLines = pick.joinToString("\n") { n ->
                    "${n.title}\t" + itemRows(n).map { it.id }.joinToString("、")
                }
                val itemTotal = pick.sumOf { itemRows(it).size }
                ProposalResult.Ok(
                    AgentProposal(
                        op = name,
                        title = title,
                        headline = "新建目标「$title」· ${pick.size} 个节点",
                        detail = buildString {
                            append("约 ").append(stmts).append(" 条陈述进复习队列\n")
                            append("逐条核对：").append(itemTotal).append(" 条全部进新目标，0 条 ✗")
                            if (unknown.isNotEmpty()) {
                                append("\n已略过：库里没有 ").append(unknown.joinToString("、"))
                            }
                        },
                        args = args + mapOf(
                            "title" to title,
                            "titles" to pick.joinToString("\n") { it.title },
                            "counts" to pick.joinToString("\n") { "${it.title}\t${it.statements.size}" },
                            "itemPicks" to keepLines,
                        ),
                        why = why,
                    ),
                )
            }
            "goal.batch" -> {
                // 一次挑一批（S201）：这是「AI 自己补齐目标」最后一步的确认门。
                //
                // 校验分四类，前两类是**拒**，后两类是**跳过但说清**：
                // - 什么都不剩 → 拒（模型该回去重新读清单）；
                // - 标题在库里找不到 → 跳过并列出（逐字复制的硬要求，写错就得让它看见）；
                // - 已在目标里 / 用户移出过 → 跳过并列出（重读旧快照、或用户否决过的）。
                // 跳过不能静默：确认卡是用户唯一能核对的界面。
                val ctx = goal ?: return ProposalResult.Bad("拿不到 goals.json，改不了目标")
                val cur = currentGoal(ctx)
                    ?: return ProposalResult.Bad("当前没有激活的学习目标：先让用户建一个或选一个")
                val raw = args["titles"].orEmpty()
                    .replace("\r", "")
                    // 模型写参数的花样：JSON 数组（协议层已拼成换行）、真换行、竖线、分号、顿号。
                    // 拆分错了也不会写进盘：标题对不上就会被当成「库里没有」列出来。
                    .split('\n', '|', ';', '、')
                    .map { it.trim().trim('"', '\'').removePrefix("* ").trim() }
                    .filter { it.isNotEmpty() }
                if (raw.isEmpty()) {
                    return ProposalResult.Bad("titles 为空：要补哪些节点？一行一个标题")
                }
                val seen = LinkedHashSet<String>()
                val pick = mutableListOf<CondenseNode>()
                val unknown = mutableListOf<String>()
                val already = mutableListOf<String>()
                val excluded = mutableListOf<String>()
                for (t in raw) {
                    if (!seen.add(t)) continue
                    val n = node(t)
                    when {
                        n == null -> unknown += t
                        cur.isExcludedNode(t) -> excluded += t
                        cur.inGoal(t) -> already += t
                        else -> pick += n
                    }
                }
                if (pick.isEmpty()) {
                    return ProposalResult.Bad(
                        buildString {
                            append("这批节点一个都加不进去。")
                            if (unknown.isNotEmpty()) append("库里没有：").append(unknown.joinToString("、")).append("。")
                            if (already.isNotEmpty()) append("已在目标里：").append(already.joinToString("、")).append("。")
                            if (excluded.isNotEmpty()) append("用户移出过：").append(excluded.joinToString("、")).append("。")
                            append("先 goal.candidates(full=1) 重新读一遍清单，标题要逐字复制。")
                        },
                    )
                }
                val stmts = pick.sumOf { it.statements.size }
                val counts = pick.joinToString("\n") { "${it.title}\t${it.statements.size}" }
                // S256：**逐条对账**。整节点补进来也要说清「哪几条真的会进目标」。
                //
                // 用户移出过的、之前已被判定不要（ai_out / user_out）的条目不会悄悄塞回去，
                // 卡上对它们逐条打叉——否则用户展开只看到一片 ✓，分不清 AI 是「每条都判过」
                // 还是「整块塞进来」；也看不出「上次判过不要的这条不会被反复重判」。
                val keepLines = mutableListOf<String>()
                val dropLines = mutableListOf<String>()
                var keptTotal = 0
                var outTotal = 0
                for (n in pick) {
                    val excl = cur.excludedItems[n.title].orEmpty().toSet()
                    val rows = itemRows(n)
                    val keep = rows.filter {
                        val st = cur.markOf(n.title, it.id)
                        it.id !in excl && st != MARK_AI_OUT && st != MARK_USER_OUT
                    }.map { it.id }
                    val out = rows.map { it.id }.filter { it !in keep }
                    keptTotal += keep.size
                    outTotal += out.size
                    if (keep.isNotEmpty()) keepLines += "${n.title}\t${keep.joinToString("、")}"
                    if (out.isNotEmpty()) dropLines += "${n.title}\t${out.joinToString("、")}"
                }
                ProposalResult.Ok(
                    AgentProposal(
                        op = name,
                        title = cur.title,
                        headline = "把 ${pick.size} 个节点补进目标「${cur.title}」",
                        detail = buildString {
                            // S249：卡上只留「按下去会怎样」的数字。
                            // 原来还有一行「目标现在：20 个节点 / 65 条」——那是目标面板里
                            // 已经写着的那份状态，抄到卡上只是又一行灰字，说明不了这次动作。
                            // S247 删过一半（「勾上的会当场展开成条目…」），这一行是同类：
                            // 写死的前缀 + 别处已有的数字。
                            append("约 ").append(stmts).append(" 条陈述进复习队列\n")
                            // S256：粒度自证。用户最想知道的不是「加几个节点」，是
                            // 「它到底细到每一条没有」——这里把总数、采用数、打叉数一次写清。
                            append("逐条核对：").append(keptTotal + outTotal).append(" 条，采用 ")
                                .append(keptTotal).append(" 条")
                            if (outTotal > 0) {
                                append("，").append(outTotal).append(" 条 ✗ 不进目标（你移出过 / 已判定不要）")
                            } else {
                                append("，0 条 ✗")
                            }
                            val skipped = buildList {
                                if (unknown.isNotEmpty()) add("库里没有 " + unknown.joinToString("、"))
                                if (already.isNotEmpty()) add("已在目标里 " + already.joinToString("、"))
                                if (excluded.isNotEmpty()) add("你移出过 " + excluded.joinToString("、"))
                            }
                            if (skipped.isNotEmpty()) append("\n已略过：").append(skipped.joinToString("；"))
                        },
                        // goalId 在构造时定死：确认卡上写的是哪个目标，就写进哪个目标
                        args = args + mapOf(
                            "goalId" to cur.id,
                            "titles" to pick.joinToString("\n") { it.title },
                            "counts" to counts,
                            // S256：卡上展开每个节点用的「采用 / 打叉」两份清单。
                            // 随会话落盘，重开会话后照样能看；执行也按它落（打叉的不写进去）。
                            "itemPicks" to keepLines.joinToString("\n"),
                            "dropItems" to dropLines.joinToString("\n"),
                        ),
                        why = why,
                    ),
                )
            }
            "goal.items.add", "goal.items.drop" -> {
                // 条目级（S208）：面板能勾到「这 3 句陈述、这 1 条关系」，AI 也得能。
                //
                // 校验四类，与 goal.batch 同一套：找不到的 / 用户移出过的 / 本来就已经这样的
                // 一律**跳过并说清**，一条都不剩才拒。跳过不能静默——确认卡是用户唯一
                // 能核对的界面，少了一行就会以为「它漏了」。
                val ctx = goal ?: return ProposalResult.Bad("拿不到 goals.json，改不了目标")
                val cur = currentGoal(ctx)
                    ?: return ProposalResult.Bad("当前没有激活的学习目标：先让用户建一个或选一个")
                val wantIn = name == "goal.items.add"
                val picks = parseItemPicks(args["entries"].orEmpty())
                if (picks.isEmpty()) {
                    return ProposalResult.Bad(
                        "entries 为空。格式是一行一个节点：「标题|id1、id2」，id 从 goal.items 里抄。",
                    )
                }
                val take = LinkedHashMap<String, MutableList<ItemRow>>()
                val unknownNode = mutableListOf<String>()
                val unknownItem = mutableListOf<String>()
                val noop = mutableListOf<String>()
                val droppedByUser = mutableListOf<String>()
                val alreadyJudged = mutableListOf<String>()
                for ((t, ids) in picks) {
                    val n = node(t)
                    if (n == null) {
                        unknownNode += t
                        continue
                    }
                    if (wantIn && cur.isExcludedNode(t)) {
                        droppedByUser += t
                        continue
                    }
                    val rows = itemRows(n)
                    val excl = cur.excludedItems[t].orEmpty()
                    for (id in ids) {
                        val r = rows.firstOrNull { it.id == id }
                            ?: rows.singleOrNull { it.id == "$t-$id" }
                        if (r == null) {
                            unknownItem += "$t|$id"
                            continue
                        }
                        // S254：AI 只处理「未看过」（没有记录）的默认条目。
                        // AI 判过的、用户亲手定过的都不许再动——否则反反复复进出目标。
                        val prevMark = cur.markOf(t, id)
                        if (prevMark != null) {
                            alreadyJudged += "$t|$id（${markLabel(prevMark)}）"
                            continue
                        }
                        val inNow = cur.hasItem(t, id)
                        if (wantIn == inNow) {
                            noop += "$t|$id"
                            continue
                        }
                        // 用户手动移出过的条目，AI 不要悄悄塞回来（S196）
                        if (wantIn && excl.contains(id)) {
                            droppedByUser += "$t|$id"
                            continue
                        }
                        take.getOrPut(t) { mutableListOf() } += r
                    }
                }
                if (take.isEmpty()) {
                    return ProposalResult.Bad(
                        buildString {
                            append("这一批一条都改不了。")
                            if (unknownNode.isNotEmpty()) append("库里没有：").append(unknownNode.joinToString("、")).append("。")
                            if (unknownItem.isNotEmpty()) append("条目 id 对不上：").append(unknownItem.joinToString("、")).append("。")
                            if (noop.isNotEmpty()) append("本来就这样：").append(noop.joinToString("、")).append("。")
                            if (droppedByUser.isNotEmpty()) append("用户移出过：").append(droppedByUser.joinToString("、")).append("。")
                            if (alreadyJudged.isNotEmpty()) append("已判定过：").append(alreadyJudged.joinToString("、")).append("。")
                            append("先 goal.items(title) 重新读一遍条目 id，逐字复制。")
                        },
                    )
                }
                val total = take.values.sumOf { it.size }
                // S256：AI 看完的整张清单条数——执行时这些没挑中的也会落成判定（ai_out），
                // 下次不再重复判。把它的量写进卡里，用户才知道「它不会反复来回重写同一批」。
                val reviewed = take.keys.sumOf { t -> node(t)?.let { itemRows(it).size } ?: 0 }
                val perNode = take.entries.joinToString("\n") { (t, rows) ->
                    "$t\t${rows.size}\t" + rows.joinToString("、") { it.id }
                }
                ProposalResult.Ok(
                    AgentProposal(
                        op = name,
                        title = take.keys.first(),
                        headline = if (wantIn) {
                            "给 ${take.size} 个节点加 $total 条陈述/关系进目标"
                        } else {
                            "从 ${take.size} 个节点移出 $total 条陈述/关系"
                        },
                        detail = buildString {
                            append("目标现有 ").append(cur.items.size).append(" 节点 / ")
                                .append(cur.itemTotal).append(" 条")
                            val skippedCount = unknownNode.size + unknownItem.size + noop.size + droppedByUser.size + alreadyJudged.size
                            if (skippedCount > 0) append(" · 略过 ").append(skippedCount).append(" 条无效/已判")
                        },
                        args = args + mapOf(
                            "goalId" to cur.id,
                            "mode" to if (wantIn) "add" else "drop",
                            "picks" to perNode,
                        ),
                        why = why,
                    ),
                )
            }
            "alias.set" -> {
                // 别名是隐式提及（S202）的匹配源，所以校验比「改个字符串」严：
                // - 别名撞上别的节点的标题/别名 → 那个词在正文里指向谁就不确定了，拒；
                // - 一两个字 → 正文里到处都是，链上只会误伤（Mentions 也只认 ≥2 字）；
                // - 已存在/与标题相同 → 静默跳过，不算错。
                val rawLines = args["entries"].orEmpty()
                    .replace("\r", "")
                    .split('\n')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                if (rawLines.isEmpty()) {
                    return ProposalResult.Bad("entries 为空：一行一个「标题|别名1、别名2」")
                }
                // 词 → 目前占用它的节点。同批内新增的别名也要进来，防止一张卡里自己撞自己
                val claims = HashMap<String, MutableSet<String>>()
                for (n in nodes) {
                    val t = n.title.trim()
                    if (t.isEmpty()) continue
                    claims.getOrPut(t.lowercase()) { mutableSetOf() }.add(t)
                    n.aliases.forEach { a ->
                        val w = a.trim()
                        if (w.isNotEmpty()) claims.getOrPut(w.lowercase()) { mutableSetOf() }.add(t)
                    }
                }
                val picked = LinkedHashMap<String, MutableList<String>>()
                val unknown = mutableListOf<String>()
                val short = mutableListOf<String>()
                val clash = mutableListOf<String>()
                val malformed = mutableListOf<String>()
                for (line in rawLines) {
                    val cut = line.indexOfFirst { it == '|' || it == '｜' }
                    if (cut <= 0) {
                        malformed += line
                        continue
                    }
                    val title = line.substring(0, cut).trim().removePrefix("* ").trim()
                    val n = byTitle[title]
                    if (n == null) {
                        unknown += title
                        continue
                    }
                    for (part in line.substring(cut + 1).split('、', ',', '，', ';', '；', '/')) {
                        val a = part.trim().trim('"', '\'')
                        if (a.isEmpty()) continue
                        // 与标题相同、或已经是它的别名：这次不用做，但不算错误
                        if (a == n.title || n.aliases.any { it.equals(a, ignoreCase = true) }) continue
                        if (picked[n.title].orEmpty().any { it.equals(a, ignoreCase = true) }) continue
                        if (a.length < 2) {
                            short += "「$a」（$title）"
                            continue
                        }
                        val owners = claims[a.lowercase()].orEmpty()
                        if (owners.any { it != n.title }) {
                            clash += "「$a」已被 ${owners.joinToString("、")} 占用"
                            continue
                        }
                        picked.getOrPut(n.title) { mutableListOf() }.add(a)
                        claims.getOrPut(a.lowercase()) { mutableSetOf() }.add(n.title)
                    }
                }
                if (picked.isEmpty()) {
                    return ProposalResult.Bad(
                        buildString {
                            append("这批别名一个都用不上。")
                            if (malformed.isNotEmpty()) append("格式不对：").append(malformed.take(3).joinToString("；")).append("。")
                            if (unknown.isNotEmpty()) append("库里没有：").append(unknown.joinToString("、")).append("。")
                            if (short.isNotEmpty()) append("太短（至少 2 个字）：").append(short.joinToString("、")).append("。")
                            if (clash.isNotEmpty()) append(clash.joinToString("；")).append("。")
                            append("先 alias.list(full=1) 读一遍标题，再按「标题|别名」重写。")
                        },
                    )
                }
                val detail = buildString {
                    picked.forEach { (t, list) ->
                        val cur = byTitle[t]?.aliases.orEmpty().filter { it.isNotBlank() }
                        append("· ").append(t).append("：").append(list.joinToString("、"))
                        if (cur.isNotEmpty()) append("（现有：").append(cur.joinToString("、")).append("）")
                        append('\n')
                    }
                    append("别名只影响检索与文字里的隐式提及，不改节点标题。")
                    val skipped = buildList {
                        if (unknown.isNotEmpty()) add("库里没有 " + unknown.joinToString("、"))
                        if (short.isNotEmpty()) add("太短 " + short.joinToString("、"))
                        if (clash.isNotEmpty()) add(clash.joinToString("；"))
                        if (malformed.isNotEmpty()) add("格式不对 " + malformed.size + " 行")
                    }
                    if (skipped.isNotEmpty()) append("\n已略过：").append(skipped.joinToString("；"))
                }
                ProposalResult.Ok(
                    AgentProposal(
                        op = name,
                        title = "别名 · ${picked.size} 个节点",
                        headline = "给 ${picked.size} 个节点补别名",
                        detail = detail,
                        args = args + mapOf(
                            "entries" to picked.entries.joinToString("\n") { (t, l) ->
                                t + "|" + l.joinToString("、")
                            },
                        ),
                        why = why,
                    ),
                )
            }

            "lib.copy" -> {
                // 跨库复制（S204）。搬的是**整个节点文件**：陈述、别名、出边一起。
                // 不是懒：单条陈述跨库要重编脚注 id、重挂依据，那是另一条写路径；
                // 先把「整棵搬」做对，比做一个会丢引文的部分复制强。
                val c = lib ?: return ProposalResult.Bad(libMissing())
                val label = args["lib"].orEmpty().trim()
                if (label.isEmpty()) {
                    return ProposalResult.Bad("要指定从哪个库复制：lib=库名。现有：${c.libs.joinToString("、") { it.label }}")
                }
                val ref = c.find(label)
                    ?: return ProposalResult.Bad("没有叫「$label」的库。现有：${c.libs.joinToString("、") { it.label }}")
                if (ref.root.absolutePath == c.currentRoot.absolutePath) {
                    return ProposalResult.Bad("「$label」就是当前库；当前库里的节点已经在这里了。")
                }
                val src = c.load(ref.label)
                    ?: return ProposalResult.Bad("「${ref.label}」读不出来（库可能被删或正在同步）。")
                val rawTitles = args["titles"].orEmpty()
                    .replace("\r", "")
                    .split('\n', '、', ';', '；')
                    .map { it.trim().trim('"', '\'').removePrefix("* ").trim() }
                    .filter { it.isNotEmpty() }
                if (rawTitles.isEmpty()) {
                    return ProposalResult.Bad("titles 为空：要复制哪些节点？一行一个标题")
                }
                val picked = mutableListOf<CondenseNode>()
                val unknown = mutableListOf<String>()
                val dup = mutableListOf<String>()
                for (t in rawTitles.distinct()) {
                    val hit = src.firstOrNull { it.title == t }
                    when {
                        hit == null -> unknown += t
                        byTitle.containsKey(t) -> dup += t
                        else -> picked += hit
                    }
                }
                if (picked.isEmpty()) {
                    return ProposalResult.Bad(
                        buildString {
                            append("这批节点一个都搬不过来。")
                            if (unknown.isNotEmpty()) append("「${ref.label}」里没有：").append(unknown.joinToString("、")).append("。")
                            if (dup.isNotEmpty()) append("当前库已有同名节点：").append(dup.joinToString("、")).append("。")
                            if (unknown.isNotEmpty()) append(brokenHint(c, ref.label, unknown))
                            append("先 lib.search 找准确的标题。")
                        },
                    )
                }
                // 出边指向的节点如果当前库没有，复制过去就是悬空边——卡上先说出数量。
                val dangling = picked.flatMap { n -> n.edges.map { it.to } }
                    .filter { to -> to.isNotBlank() && !byTitle.containsKey(to) }
                    .distinct()
                val detail = buildString {
                    append("从「").append(ref.label).append("」搬到「").append(c.currentLabel).append("」：\n")
                    picked.forEach { n ->
                        append("· ").append(n.title).append("（").append(n.statements.size)
                            .append(" 条陈述 · ").append(n.edges.size).append(" 条出边）\n")
                    }
                    append("陈述、别名、出边一起搬；同一条陈述的依据/脚注原样保留。")
                    if (dangling.isNotEmpty()) {
                        append("\n注意：有 ").append(dangling.size).append(" 条出边指向当前库还没有的节点（")
                        append(dangling.take(5).joinToString("、"))
                        if (dangling.size > 5) append("…")
                        append("），复制后会暂时悬空——之后再把这些节点也搬过来就会接上。")
                    }
                    val skipped = buildList {
                        if (unknown.isNotEmpty()) add("「${ref.label}」里没有 " + unknown.joinToString("、"))
                        if (dup.isNotEmpty()) add("当前库已有 " + dup.joinToString("、"))
                    }
                    if (skipped.isNotEmpty()) append("\n已略过：").append(skipped.joinToString("；"))
                }
                ProposalResult.Ok(
                    AgentProposal(
                        op = name,
                        title = "跨库 · ${picked.size} 个节点",
                        headline = "从「${ref.label}」复制 ${picked.size} 个节点过来",
                        detail = detail,
                        args = args + mapOf(
                            "lib" to ref.label,
                            // 执行时不再解析库名：库可能被改名/删除，卡上写的是哪份就来哪份
                            "libRoot" to ref.root.absolutePath,
                            "titles" to picked.joinToString("\n") { it.title },
                        ),
                        why = why,
                    ),
                )
            }

            else -> ProposalResult.Bad("未知工具「$name」。可用写工具：${WRITE.joinToString(" / ")}")
        }
    }

    /** 来源的人话。确认卡上「这是你的原话」和「AI 写的」后果完全不同。 */
    private fun kindText(wire: String): String = when (wire) {
        "user" -> "你的原话"
        "ai_written" -> "AI 撰写"
        "ai_inferred" -> "AI 推断"
        "fused" -> "融合陈述"
        else -> "未知来源"
    }

    /** 一句摘要，给步骤条用（不展开全文）。 */
    fun summarize(name: String, args: Map<String, String>): String = when (name) {
        "graph.search" -> "搜「${args["q"].orEmpty()}」"
        "node.read" -> "读「${args["title"].orEmpty()}」"
        "graph.neighbors" -> "看「${args["title"].orEmpty()}」的邻居"
        "graph.redundancy" -> "扫重复（≥${args["minScore"] ?: "0.45"}）"
        "graph.parentChildOverlap" -> "查父子重叠（≥${args["minOverlap"] ?: "0.5"}）"
        "graph.lint" -> "结构体检"
        "graph.audit" -> "批量审计（${args["scope"] ?: "isolated"}）"
        "graph.edges" -> "列全库关系"
        "stmt.absorb" -> "融合「${args["title"].orEmpty()}」的陈述"
        "stmt.delete" -> "删「${args["title"].orEmpty()}」的一条陈述"
        "stmt.move" -> "挪陈述到「${args["to"].orEmpty()}」"
        "node.rename" -> "改名「${args["old"].orEmpty()}」"
        "node.delete" -> "删节点「${args["title"].orEmpty()}」"
        "edge.add" -> "加关系"
        "edge.remove" -> "删关系"
        "edge.edit" -> "改关系"
        "memory.remember" -> "记一条约定"
        "goal.list" -> "看目标覆盖了什么"
        "goal.candidates" -> if (args["full"]?.let { it == "1" || it.equals("true", true) } == true) {
            "读候选清单"
        } else {
            "数还差多少候选"
        }
        "goal.add" -> "加进目标「${args["title"].orEmpty()}」"
        "goal.remove" -> "移出目标「${args["title"].orEmpty()}」"
        "goal.batch" -> "补 ${args["titles"].orEmpty().lineSequence().count { it.isNotBlank() }} 个节点进目标"
        "goal.create" -> "新建目标「${args["title"].orEmpty()}」· ${args["titles"].orEmpty().lineSequence().count { it.isNotBlank() }} 个节点"
        "goal.items" -> {
            val raw = args["titles"] ?: args["title"].orEmpty()
            val cnt = raw.lineSequence().count { it.isNotBlank() }
            if (cnt > 1) "看 $cnt 个节点的陈述与关系" else "看「${raw.trim()}」的陈述与关系"
        }
        "extract.list" -> "看原材料清单与 ReAct 会话进度"
        "extract.status" -> "看《${args["material"].orEmpty()}》的提取会话"
        "extract.plan" -> "给《${args["material"].orEmpty()}》写提取计划"
        "extract.read" -> "读《${args["material"].orEmpty()}》原文" +
            (args["from"]?.let { " 从 $it 字起" } ?: "")
        "extract.stage" -> "暂存《${args["material"].orEmpty()}》这一片提取结果"
        "extract.apply" -> "把《${args["material"].orEmpty()}》的 ReAct 提取结果落盘"
        "goal.items.add" -> "给 ${args["entries"].orEmpty().lineSequence().count { it.isNotBlank() }} 个节点加条目进目标"
        "goal.items.drop" -> "从 ${args["entries"].orEmpty().lineSequence().count { it.isNotBlank() }} 个节点移出条目"
        "alias.list" -> if (args["full"]?.let { it == "1" || it.equals("true", true) } == true) {
            "读缺别名清单"
        } else {
            "看别名覆盖"
        }
        "alias.set" -> "给 ${args["entries"].orEmpty().lineSequence().count { it.isNotBlank() }} 个节点补别名"
        "lib.list" -> "看有哪些知识库"
        "lib.search" -> "在「${args["lib"].orEmpty().ifBlank { "其它库" }}」搜「${args["q"].orEmpty()}」"
        "lib.node" -> "读「${args["lib"].orEmpty()}」的《${args["title"].orEmpty()}》"
        "lib.copy" -> "从「${args["lib"].orEmpty()}」复制 ${args["titles"].orEmpty().lineSequence().count { it.isNotBlank() }} 个节点"
        "system.notices" -> "看系统建议"
        else -> name
    }

    /** 观察截断：单个工具结果最多这么多字符，防止一次 search 把上下文吃光。 */
    const val OBSERVE_MAX = 1600

    fun clip(s: String): String {
        val cap = AgentLimits.toolResultChars
        if (cap <= 0 || s.length <= cap) return s
        return s.take(cap) + "\n…（结果已截断，共 ${s.length} 字）"
    }

    /** 两段文本的覆盖率，给 UI 的"为什么"用。 */
    fun similarity(a: String, b: String): Double = min(1.0, dice(a, b))

    /* ────────────────── 系统建议（S259）────────────────── */

    data class NoticeSummary(
        val missingAliases: Int,
        val goalCandidates: Int,
        val isolatedNodes: Int,
    ) {
        val label: String
            get() = buildList {
                if (missingAliases > 0) add("缺别名 $missingAliases")
                if (goalCandidates > 0) add("待入目标 $goalCandidates")
                if (isolatedNodes > 0) add("孤立 $isolatedNodes")
            }.joinToString(" · ")
    }

    fun noticeSummary(nodes: List<CondenseNode>, libraryRoot: File): NoticeSummary? {
        val goals = runCatching {
            val f = File(libraryRoot, "goals.json")
            if (f.isFile) parseGoals(f.readText()) else GoalsFile.EMPTY
        }.getOrDefault(GoalsFile.EMPTY)
        return noticeSummary(nodes, GoalCtx(goals, candidates = null))
    }

    fun noticeSummary(nodes: List<CondenseNode>, goal: GoalCtx?): NoticeSummary? {
        val real = nodes.filter { it.title.isNotBlank() }
        if (real.isEmpty()) return null
        val missingAliases = real.count { n -> n.aliases.none { it.isNotBlank() } }
        val cur = goal?.let(::currentGoal)
        val goalCandidates = if (cur != null) {
            real.count { n ->
                !cur.isExcludedNode(n.title) &&
                    !cur.inGoal(n.title) &&
                    itemRows(n).any { r ->
                        cur.markOf(n.title, r.id) == null &&
                            !cur.excludedItems[n.title].orEmpty().contains(r.id)
                    }
            }
        } else {
            0
        }
        val known = real.mapTo(HashSet()) { it.title }
        val isolatedNodes = real.count { n ->
            n.edges.none { it.to in known } && real.none { m -> m.edges.any { it.to == n.title } }
        }
        if (missingAliases == 0 && goalCandidates == 0 && isolatedNodes == 0) return null
        return NoticeSummary(
            missingAliases = missingAliases,
            goalCandidates = goalCandidates,
            isolatedNodes = isolatedNodes,
        )
    }

    private fun systemNotices(nodes: List<CondenseNode>, goal: GoalCtx?): String {
        val summary = noticeSummary(nodes, goal)
            ?: return "当前没有待处理系统建议（别名、目标新条目、孤立节点均已处理）。"
        val cur = goal?.let(::currentGoal)
        return buildString {
            append("系统建议：\n")
            if (summary.missingAliases > 0) {
                append("- 缺别名 ${summary.missingAliases} 个节点：调 alias.list(full=1) 拿清单，再用 alias.set 补齐\n")
            }
            if (summary.goalCandidates > 0 && cur != null) {
                append("- 目标「${cur.title}」有 ${summary.goalCandidates} 个节点含未判断的新陈述/关系：")
                append("调 goal.candidates(full=1) 看清单，再用 goal.items + goal.items.add 挑入\n")
            }
            if (summary.isolatedNodes > 0) {
                append("- 孤立节点 ${summary.isolatedNodes} 个：调 graph.audit(scope=isolated) 看陈述，再用 edge.add 补关系\n")
            }
        }.trimEnd()
    }
}
