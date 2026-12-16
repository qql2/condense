package com.qql2.condense.chat

import com.qql2.condense.data.CoreOps
import java.io.File

/**
 * 提案执行门面（S120）——**整个 Agent 里唯一会改磁盘的地方**。
 *
 * 为什么单独一层，而不是让 UI 直接调 CoreOps：
 * - 确认门要在这里落地：只有走到这一层的提案才是"用户已确认"的，调用点不必各自记得拦；
 * - 执行结果要变成**人话**回灌给模型（下一轮它要知道"刚才那步成不成"），
 *   而 CoreOps 抛的是内核 kind，模型读不懂；
 * - 加新工具时只改这里与 [AgentTools]，UI 一行都不用动。
 *
 * 失败**不抛异常**：一个失败的工具不该炸掉整轮对话。返回 ok=false + 原因，
 * 由调用方写回观察，让模型自己决定重试还是换路。
 */
object AgentOps {

    /**
     * 一次补一批节点进目标（S201）。
     *
     * 名字放在这里而不是各处写字面量：确认卡要按它走「勾选列表」这一支，
     * 执行要按它走 `goalApplyAdditions`。两边认的必须是同一个字符串——
     * 写歪一个字母的后果是「卡上勾了、确认后什么都没做」，而且不报错。
     */
    const val GOAL_BATCH = "goal.batch"

    /**
     * 起草一个**新**目标（S248）：原来长在独立面板的「让 AI 挑节点」里，
     * 那一整块要读正文、要判断哪些概念重要——是模型的活，所以搬进对话。
     *
     * 卡与执行认的字符串同样只能有一份（同 [GOAL_BATCH] 的理由）。
     */
    const val GOAL_CREATE = "goal.create"

    /** 一批补别名（S203）。见 [GOAL_BATCH] 同款理由：卡与执行必须认同一个字符串。 */
    const val ALIAS_SET = "alias.set"

    /** 从别的库搬节点（S204）。 */
    const val LIB_COPY = "lib.copy"

    /**
     * [goalId] 非空 = 这次执行**建出了一个新目标**（`goal.create`）。
     * 界面拿到它要把当前目标切过去（写 prefs + 刷新），否则「建好了但还停在旧目标」。
     */
    data class Applied(
        val ok: Boolean,
        val note: String,
        val needsReload: Boolean = true,
        val goalId: String? = null,
    )

    /** 条目级写盘的结果。失败明细必须能回报——只说「失败了」用户没法处理。 */
    internal data class ItemApplyResult(
        val ok: Int = 0,
        val bad: Int = 0,
        val failed: List<String> = emptyList(),
    )

    /**
     * 逐条应用 `picks`（S208 → S209 抽出）。
     *
     * 抽出来的唯一理由：这段原来嵌在 `when (proposal.op)` 的分支里直接调 `CoreOps`，
     * 于是**一条测试都写不了**——而它恰好是改用户 goals.json 的地方。注入 `write` 之后，
     * 「三十条里十条失败怎么办」这类问题才第一次能被断言。
     *
     * 结构坏行**计入失败而不是跳过**：静默 `continue` 会把「30 条里 5 条没执行」
     * 变成用户永远看不见的空白，而卡面上写的是「已加 30 条」。
     */
    internal fun applyItemPicks(
        picks: String,
        wantIn: Boolean,
        write: (title: String, id: String, wantIn: Boolean) -> Result<Unit>,
    ): ItemApplyResult {
        var ok = 0
        var bad = 0
        val failed = mutableListOf<String>()
        for (line in picks.replace("\r", "").split('\n')) {
            val l = line.trim()
            if (l.isEmpty()) continue
            val cols = l.split('\t')
            val title = cols.getOrNull(0)?.trim().orEmpty()
            val ids = cols.getOrNull(2)
                ?.split('、')?.map { it.trim() }?.filter { it.isNotEmpty() }
                .orEmpty()
            if (title.isEmpty() || ids.isEmpty()) {
                bad += 1
                failed += l.take(40)
                continue
            }
            for (id in ids) {
                if (write(title, id, wantIn).isSuccess) ok++ else {
                    bad += 1
                    failed += "$title|$id"
                }
            }
        }
        return ItemApplyResult(ok, bad, failed)
    }

    // S129：走到这一层的提案都是「用户已确认的 AI 提案」。内核把这些改动记成 actor=ai，
    // 与用户自己手改的 actor=user 区分开；`by` 仍是用户落款（执行权在人手里）。
    fun apply(proposal: AgentProposal, nodesDir: File, libraryRoot: File): Applied =
        CoreOps.asAi {
            try {
                when (proposal.op) {
            "stmt.absorb" -> {
                val absorbs = proposal.args["absorbs"].orEmpty()
                    .split('\n').map { it.trim() }.filter { it.isNotEmpty() }
                val r = CoreOps.speak(
                    dir = nodesDir,
                    title = proposal.args["title"].orEmpty(),
                    text = proposal.args["text"].orEmpty(),
                    absorbs = absorbs,
                    question = proposal.args["question"]?.takeIf { it.isNotBlank() },
                )
                val note = when {
                    r.isNoop -> "无操作（这几条已经不在正文里，或正文已有同样的话）"
                    r.absorbed > 0 -> "已融合 ${r.absorbed} 条，节点现有 ${r.statements} 条陈述"
                    else -> "已写入第 ${r.statements} 条陈述"
                }
                Applied(true, note)
            }

            "stmt.delete" -> {
                val kind = CoreOps.deleteStatement(
                    nodesDir,
                    proposal.args["title"].orEmpty(),
                    proposal.args["footnoteId"].orEmpty(),
                )
                Applied(true, "已删除一条陈述（来源：${sourceText(kind)}）")
            }

            "stmt.move" -> {
                val kind = CoreOps.moveStatement(
                    nodesDir,
                    proposal.args["from"].orEmpty(),
                    proposal.args["footnoteId"].orEmpty(),
                    proposal.args["to"].orEmpty(),
                )
                Applied(true, "已挪走一条陈述（来源：${sourceText(kind)}），依据与脚注 id 一起过去")
            }

            "node.delete" -> {
                val edges = CoreOps.deleteNode(nodesDir, proposal.args["title"].orEmpty())
                Applied(true, "已删节点，并清理了 $edges 条指向它的关系")
            }

            "node.rename" -> {
                val r = CoreOps.rename(
                    nodesDir,
                    proposal.args["old"].orEmpty(),
                    proposal.args["new"].orEmpty(),
                )
                Applied(true, "已改名，${r.edgesUpdated} 条指向它的关系一起改了")
            }

            "edge.add" -> {
                val r = CoreOps.addEdge(
                    nodesDir,
                    proposal.args["from"].orEmpty(),
                    proposal.args["to"].orEmpty(),
                    proposal.args["type"].orEmpty(),
                    proposal.args["note"].orEmpty(),
                )
                val id = (r as? com.qql2.condense.data.EdgeOutcome.Added)?.noteId.orEmpty()
                Applied(true, "已加关系" + if (id.isNotEmpty()) "（noteId=$id）" else "")
            }

            "edge.remove" -> {
                CoreOps.removeEdge(
                    nodesDir,
                    proposal.args["from"].orEmpty(),
                    proposal.args["noteId"].orEmpty(),
                )
                Applied(true, "已删掉这条关系")
            }

            "edge.edit" -> {
                CoreOps.editEdge(
                    nodesDir,
                    proposal.args["from"].orEmpty(),
                    proposal.args["noteId"].orEmpty(),
                    proposal.args["type"]?.takeIf { it.isNotBlank() },
                    proposal.args["note"],
                )
                Applied(true, "已改这条关系")
            }

            "memory.remember" -> {
                val text = proposal.args["text"].orEmpty()
                if (text.isBlank()) {
                    Applied(false, "要记的内容是空的", needsReload = false)
                } else {
                    AgentMemory.append(libraryRoot, text, proposal.args["section"])
                    // ok=true：记忆写成功了。needsReload=false 才是"不用刷图谱"——
                    // 这两个字段管的是两件事，混用会让成功的操作显示成红色失败（踩过）。
                    Applied(true, "已记住：$text", needsReload = false)
                }
            }

            "goal.add" -> {
                // 走 goalApplyAdditions 而不是 goalSetWeight：后者在「节点还不在目标里」时
                // 只记一条待展开的 legacy，要等下次启动才生效（S197 的坑就在这）。
                // apply 这条路当场展开成条目，而且会跳过用户逐条移出过的条目。
                val goalId = proposal.args["goalId"].orEmpty()
                val title = proposal.args["title"].orEmpty()
                val r = CoreOps.goalApplyAdditions(nodesDir, goalId, listOf(title))
                val why = r.skipped.firstOrNull { it.title == title }?.why
                if (r.added.contains(title)) {
                    Applied(true, "已加进目标（$title · ${r.items} 条陈述进队列）")
                } else {
                    Applied(false, "没加进去：${why ?: "内核没说明原因"}")
                }
            }

            GOAL_BATCH -> {
                val goalId = proposal.args["goalId"].orEmpty()
                val titles = proposal.args["titles"].orEmpty()
                    .replace("\r", "")
                    .split('\n')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                if (titles.isEmpty()) {
                    Applied(false, "没有选中的节点", needsReload = false)
                } else {
                    val r = CoreOps.goalApplyAdditions(nodesDir, goalId, titles)
                    // S256：卡上逐条打过叉的条目（用户移出过 / 上次已判定不要）不能跟着
                    // 整节点补进来——否则卡面写着 ✗、目标里却进去了，等于又骗一次用户。
                    // 整节点落盘之后再按 `dropItems` 精确拿出去；条数很少，逐条调用不会慢。
                    val keptOut = dropItems(nodesDir, goalId, proposal.args["dropItems"].orEmpty())
                    if (r.added.isEmpty()) {
                        // 全被跳过不是异常：AI 读的是旧快照、或者标题写错了。把原因原样交回去，
                        // 模型下一轮自己会重读清单（静默成功会让它以为已经补完了）。
                        Applied(false, "一个都没加进去：" + r.skipped.joinToString("；") {
                            "${it.title}（${it.why}）"
                        })
                    } else {
                        Applied(
                            true,
                            buildString {
                                append("已补进 ").append(r.added.size).append(" 个节点（")
                                append(r.items).append(" 条陈述/关系进队列）")
                                // S256：去重状态自证——每条落盘都记了 ai_in，下次不再重判。
                                append(" · 更新 ").append(r.items).append(" 条归属状态")
                                if (keptOut > 0) append("，").append(keptOut).append(" 条按卡面 ✗ 没写进去")
                                if (r.skipped.isNotEmpty()) {
                                    append(" · 跳过 ").append(r.skipped.size).append(" 个：")
                                    append(r.skipped.joinToString("；") { "${it.title}（${it.why}）" })
                                }
                            },
                        )
                    }
                }
            }

            GOAL_CREATE -> {
                // 起草一个新目标（S248）：面板那套「AI 挑节点」搬进对话后的落盘处。
                // 只建目标 + 整节点展开；条目级（哪几句陈述）留给人之后用 goal.items.* 调，
                // 一次请求里同时猜「哪些节点」和「哪几句」会把两件事都做糊。
                val title = proposal.args["title"].orEmpty().trim()
                val titles = proposal.args["titles"].orEmpty()
                    .replace("\r", "")
                    .split('\n')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                when {
                    title.isEmpty() -> Applied(false, "目标名是空的", needsReload = false)
                    titles.isEmpty() -> Applied(false, "没有选中的节点", needsReload = false)
                    else -> {
                        // 权重统一 3（核心）：起草阶段模型已经筛过一轮，
                        // 剩下的都是它认为该进的；档位细分留给用户之后调。
                        val id = CoreOps.goalSave(
                            nodesDir, title, titles.associateWith { 3 }, "draft",
                        )
                        // S256：卡上写了「逐条核对 N 条」，结果行也要给同一个口径——
                        // 用户核对的是条目，不是节点数。
                        val items = parseItemLists(proposal.args["itemPicks"].orEmpty())
                            .values.sumOf { it.size }
                        Applied(
                            true,
                            "已建「$title」· ${titles.size} 个节点 / $items 条条目，已切过去",
                            goalId = id,
                        )
                    }
                }
            }

            ALIAS_SET -> {
                val entries = proposal.args["entries"].orEmpty()
                    .replace("\r", "")
                    .split('\n')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .mapNotNull { line ->
                        val cut = line.indexOfFirst { it == '|' || it == '｜' }
                        if (cut <= 0) null else line.substring(0, cut).trim() to
                            line.substring(cut + 1).split('、', ',', '，', ';', '；', '/')
                                .map { it.trim() }
                                .filter { it.isNotEmpty() }
                    }
                    .filter { it.second.isNotEmpty() }
                if (entries.isEmpty()) {
                    Applied(false, "没有可写的别名", needsReload = false)
                } else {
                    val done = mutableListOf<String>()
                    val bad = mutableListOf<String>()
                    for ((title, aliases) in entries) {
                        runCatching { CoreOps.nodeSetAliases(nodesDir, title, aliases) }
                            .onSuccess { done += "$title（${aliases.joinToString("、")}）" }
                            .onFailure { bad += "$title：${it.message ?: "写入失败"}" }
                    }
                    if (done.isEmpty()) {
                        Applied(false, "一个都没写成：" + bad.joinToString("；"))
                    } else {
                        Applied(
                            true,
                            buildString {
                                append("已补别名：").append(done.joinToString("；"))
                                if (bad.isNotEmpty()) append(" · 失败：").append(bad.joinToString("；"))
                            },
                        )
                    }
                }
            }

            LIB_COPY -> {
                val titles = proposal.args["titles"].orEmpty()
                    .replace("\r", "")
                    .split('\n')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                val srcNodes = File(proposal.args["libRoot"].orEmpty(), "nodes")
                when {
                    titles.isEmpty() -> Applied(false, "没有要复制的节点", needsReload = false)
                    !srcNodes.isDirectory -> Applied(false, "源库不在了：${srcNodes.parentFile?.absolutePath ?: "?"}（可能被删或正在同步）")
                    else -> {
                        val done = mutableListOf<String>()
                        val bad = mutableListOf<String>()
                        for (t in titles) {
                            runCatching {
                                // 读原文 → 交给 import_node：解析、撞名、留痕都在内核，
                                // 复制与手动导入走的是同一条写路径（不是另一套裸写文件）
                                val md = CoreOps.nodeRaw(srcNodes, t)
                                CoreOps.importNode(nodesDir, md)
                            }.onSuccess { done += t }
                                .onFailure { bad += "$t：${it.message ?: "复制失败"}" }
                        }
                        if (done.isEmpty()) {
                            Applied(false, "一个都没复制过来：" + bad.joinToString("；"))
                        } else {
                            Applied(
                                true,
                                buildString {
                                    append("已从「").append(proposal.args["lib"].orEmpty()).append("」复制 ")
                                    append(done.size).append(" 个节点：").append(done.joinToString("、"))
                                    if (bad.isNotEmpty()) append(" · 失败：").append(bad.joinToString("；"))
                                },
                            )
                        }
                    }
                }
            }

            "goal.items.add", "goal.items.drop" -> {
                // 条目级（S208）：一条一条写 goals.json。
                //
                // 为什么不做成一次内核调用：内核已有的 op 就是单条（`goal_set_item_weight`），
                // 它对「一次改三十条」没意见，只是要调用三十次。十条以内是几十毫秒，
                // 犯不上为此在 FFI 上再加一个只给手机用的批量协议。
                val goalId = proposal.args["goalId"].orEmpty()
                val wantIn = proposal.args["mode"] == "add"
                val picksRaw = proposal.args["picks"].orEmpty()
                val r = applyItemPicks(picksRaw, wantIn) { title, id, into ->
                    runCatching {
                        // S254：这是 AI 的判定 → byAi=true，记 ai_in / ai_out（不冒充用户操作）。
                        CoreOps.goalSetItemIn(nodesDir, goalId, title, id, into, byAi = true)
                    }.map { }
                }
                // S254：AI 看完的整张清单落判定留痕——挑中的是 ai_in / ai_out，
                // 没挑中的未判定条目也记成 AI 判定（下次不再重复判）。失败不挡主流程。
                var marked = 0
                if (r.ok > 0) {
                    val byTitle = LinkedHashMap<String, MutableList<String>>()
                    for (line in picksRaw.replace("\r", "").split('\n')) {
                        val cols = line.trim().split('\t')
                        val t = cols.getOrNull(0)?.trim().orEmpty()
                        val ids = cols.getOrNull(2)?.split('、')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
                        if (t.isNotEmpty() && ids.isNotEmpty()) byTitle.getOrPut(t) { mutableListOf() } += ids
                    }
                    for ((t, ids) in byTitle) {
                        marked += runCatching {
                            CoreOps.goalAiReview(
                                nodesDir, goalId, t,
                                add = if (wantIn) ids else emptyList(),
                                drop = if (wantIn) emptyList() else ids,
                            )
                        }.getOrDefault(0)
                    }
                }
                when {
                    r.ok == 0 -> Applied(
                        false,
                        "一条也没改成：" + (r.failed.take(3).joinToString("；").ifBlank { "内核没返回原因" }),
                    )
                    else -> Applied(
                        true,
                        buildString {
                            append(if (wantIn) "已加 " else "已移出 ").append(r.ok).append(" 条陈述/关系")
                            // S256：把「去重状态更新」显式说出来——这批判定落盘之后，
                            // 下一次 AI 不会再对同一批条目重新来回决定。
                            append(" · 更新 ").append(marked).append(" 条判定状态（下次不再重复判）")
                            if (r.bad > 0) append(" · ").append(r.bad).append(" 条失败：").append(
                                r.failed.take(3).joinToString("；"),
                            )
                        },
                    )
                }
            }

            "extract.apply" -> {
                // S255：ReAct 提取的最终落盘。暂存状态在 <库根>/.react_extract 里，
                // 这里调内核 extractApply（与旧 UI 提取同一条落盘路径），成功后会话标 applied。
                val material = proposal.args["material"].orEmpty()
                if (material.isBlank()) {
                    Applied(false, "material 为空，无法落盘")
                } else {
                    runCatching { ExtractReact.apply(libraryRoot, material) }
                        .fold(
                            onSuccess = { Applied(true, it) },
                            onFailure = { Applied(false, it.message ?: "落盘失败") },
                        )
                }
            }

            "goal.remove" -> {
                // by_user = true：这是**用户点过确认**的移出，按 S196 进排除列表，
                // AI 以后补目标不再建议它。与「AI 自己批量剔除」不是一回事。
                val what = CoreOps.goalSetWeight(
                    nodesDir,
                    proposal.args["goalId"].orEmpty(),
                    proposal.args["title"].orEmpty(),
                    0,
                )
                Applied(true, what)
            }

                else -> Applied(false, "这个操作手机端还没有实现：${proposal.op}", needsReload = false)
                }
            } catch (e: Exception) {
                Applied(false, "失败：${e.message ?: e.javaClass.simpleName}")
            }
        }

    /**
     * 确认卡上的行（S201）：标题 + 该节点的陈述数。
     *
     * `counts` 是提议时写进去的 `标题\t条数`。为什么把它塞进 args 而不是让卡片现算：
     * 卡片要能在**重开会话之后**照样显示「加进去会有多少条」——那时内存里的节点快照
     * 可能已经不是同一份了，而 args 是随会话一起落盘的。
     */
    /**
     * 整批卡的默认勾选集合（S242）：**全部行**，不是「看得见的前 30 行」。
     *
     * 卡片为了别把对话流顶到看不见底，默认只铺 30 行（`CARD_MAX_ROWS`）；
     * 如果默认勾选也只取那 30 行，用户点「加入选中」就真的只加 30 个——
     * 真机 2026-12-14：一张 109 个节点的 goal.batch，按钮写「加入选中的 30 个」，
     * 还剩 79 个被标成「这次不列」，用户得反复点「继续补」。折叠只是显示，不该决定加多少。
     */
    fun batchDefaultSelection(args: Map<String, String>): Set<String> =
        batchRows(args).mapTo(LinkedHashSet()) { it.first }

    fun batchRows(args: Map<String, String>): List<Pair<String, Int>> {
        val counts = args["counts"].orEmpty().lineSequence().mapNotNull { line ->
            val i = line.lastIndexOf('\t')
            if (i <= 0) null else line.substring(0, i) to (line.substring(i + 1).toIntOrNull() ?: 0)
        }.toMap()
        return args["titles"].orEmpty().lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { it to (counts[it] ?: 0) }
            .toList()
    }

    /**
     * 整批卡里每个节点**真的会进目标**的条目 id（S256）。
     *
     * 卡面展开时把它交给 `NodeItemsBlock`：picked 非空 → 没挑中的会显式打叉。
     * 数据随提案 args 落盘，重开会话后还能对上（那时内存里的节点快照可能已经变了）。
     */
    fun batchItemPicks(args: Map<String, String>): Map<String, List<String>> =
        parseItemLists(args["itemPicks"].orEmpty())

    /**
     * 条目级提案（`goal.items.add/drop`）的「采用 / 移出」清单。
     *
     * 它的格式比整批卡多一列计数：`标题\t条数\tid1、id2`，这里只取首尾两列。
     */
    fun itemPicksOf(args: Map<String, String>): Map<String, List<String>> {
        val out = LinkedHashMap<String, List<String>>()
        for (line in args["picks"].orEmpty().replace("\r", "").lineSequence()) {
            val cols = line.trim().split('\t')
            val t = cols.getOrNull(0)?.trim().orEmpty()
            val ids = cols.getOrNull(2)
                ?.split('、')?.map { it.trim() }?.filter { it.isNotEmpty() }
                .orEmpty()
            if (t.isNotEmpty() && ids.isNotEmpty()) out[t] = ids
        }
        return out
    }

    private fun parseItemLists(raw: String): Map<String, List<String>> {
        val out = LinkedHashMap<String, List<String>>()
        for (line in raw.replace("\r", "").lineSequence()) {
            val l = line.trim()
            if (l.isEmpty()) continue
            val tab = l.indexOf('\t')
            if (tab <= 0) continue
            val t = l.substring(0, tab).trim()
            val ids = l.substring(tab + 1)
                .split('、', ',', ';')
                .map { it.trim() }.filter { it.isNotEmpty() }
            if (t.isNotEmpty() && ids.isNotEmpty()) out[t] = ids
        }
        return out
    }

    /**
     * 按 `dropItems`（标题\tid…）把条目从目标里拿出去（S256）。
     *
     * 整节点补进来之后调用：卡上打叉的条目不跟着进目标。`byAi=true` 不冒充用户操作，
     * 已有用户态（user_out）也不会被覆盖——只是这一批不写进去。
     *
     * @return 成功处理的条目数（界面用它写「N 条按卡面 ✗ 没写进去」）
     */
    private fun dropItems(nodesDir: File, goalId: String, raw: String): Int {
        val map = parseItemLists(raw)
        if (map.isEmpty() || goalId.isEmpty()) return 0
        var n = 0
        for ((title, ids) in map) {
            for (id in ids) {
                runCatching {
                    CoreOps.goalSetItemIn(nodesDir, goalId, title, id, false, byAi = true)
                }.onSuccess { n++ }
            }
        }
        return n
    }

    /**
     * 同一目标的多个 `goal.batch` 并成一张卡（S250）。
     *
     * 真机（2026-12-15 22:17）：用户说「对当前目标进行补齐。」，模型把 224 个候选拆成
     * 3 个 `goal.batch`（75/75/74），对话里出现 3 张待确认卡、「3 项待确认 / 全部执行」。
     * 三张卡里的节点互不重复（600 条里 0 重叠），不是重复提案；但同一个目标连着确认
     * 3 次，用户看到的就是同一件事被拆成三份——提示词曾写「几十个以上才分卡」是根因。
     * 提示词改成「全部写进同一个、不分卡」是主修；这里再兜一道：
     * 无论模型怎么拆，同一目标、同一轮内的 `goal.batch` 一律合并成一张卡。
     *
     * 纯函数（可单测）：只合标题集合、counts 与「已略过」；不同 goalId 返回 null。
     * 标题按首次出现顺序去重；detail 的条数按合并后的 counts 重算。
     */
    fun mergeGoalBatch(existing: AgentProposal, incoming: AgentProposal): AgentProposal? {
        if (existing.op != GOAL_BATCH || incoming.op != GOAL_BATCH) return null
        val gid = existing.args["goalId"].orEmpty()
        if (gid.isEmpty() || gid != incoming.args["goalId"].orEmpty()) return null
        val titles = LinkedHashSet<String>()
        titles += splitTitles(existing.args["titles"])
        titles += splitTitles(incoming.args["titles"])
        val counts = LinkedHashMap<String, Int>()
        for (src in listOf(existing, incoming)) {
            src.args["counts"].orEmpty().lineSequence().forEach { line ->
                val i = line.lastIndexOf('\t')
                if (i > 0) counts.getOrPut(line.substring(0, i)) {
                    line.substring(i + 1).toIntOrNull() ?: 0
                }
            }
        }
        val stmts = titles.sumOf { counts[it] ?: 0 }
        val skipped = listOf(existing.detail, incoming.detail)
            .flatMap { d ->
                d.lineSequence().drop(1)
                    .map { it.trim().removePrefix("已略过：").trim() }
                    .filter { it.isNotEmpty() }
            }
            .distinct()
        val detail = buildString {
            append("约 ").append(stmts).append(" 条陈述进复习队列")
            if (skipped.isNotEmpty()) append("\n已略过：").append(skipped.joinToString("；"))
        }
        return existing.copy(
            headline = "把 ${titles.size} 个节点补进目标「${existing.title}」",
            detail = detail,
            args = existing.args + mapOf(
                "titles" to titles.joinToString("\n"),
                "counts" to titles.joinToString("\n") { "$it\t${counts[it] ?: 0}" },
            ),
            why = existing.why.ifBlank { incoming.why },
        )
    }

    private fun splitTitles(raw: String?): List<String> =
        raw.orEmpty().replace("\r", "").split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    /**
     * 把用户在卡上勾的标题写回提案（S201）。
     *
     * 勾空就写空：执行层会回「没有选中的节点」。**不能**在空的时候回退到原提案——
     * 那等于「全部取消」被理解成「全部加入」，是最坏的一种静默。
     */
    fun withSelection(proposal: AgentProposal, selected: List<String>): AgentProposal {
        // S248：`goal.create` 的卡也是勾选列表（起草出来的节点，用户可以逐个去掉），
        // 两种 op 的 args 形状相同（titles / counts），所以走同一段回写。
        if (proposal.op != GOAL_BATCH && proposal.op != GOAL_CREATE) return proposal
        val keep = selected.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        return proposal.copy(args = proposal.args + ("titles" to keep.joinToString("\n")))
    }

    /** 记忆提案不碰图谱，走这条判断来决定要不要刷新快照。 */
    fun touchesGraph(op: String): Boolean = op != "memory.remember"

    private fun sourceText(wire: String): String = when (wire) {
        "user" -> "你的原话"
        "ai_written" -> "AI 撰写"
        "ai_inferred" -> "AI 推断"
        "fused" -> "融合陈述"
        else -> wire.ifBlank { "未知" }
    }
}
