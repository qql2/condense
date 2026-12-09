package com.qql2.condense.chat

import com.qql2.condense.data.CondenseNode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * Agent 的工具循环（S168）：**从这里开始，只有一份实现**。
 *
 * 起因：这个循环原来长在 `AgentScreen` 的 Composable 里（一个约 350 行的闭包）。
 * 于是节点里的对话只能另写一套——单次请求、不带工具、只用 `Coach` 的教练提示词。
 * 用户的原话是「节点中的 AI 对话和 Agent Tab 应该复用，而不是分别维护两套」。
 *
 * 现在它是无 UI 的：给一个 [RunRequest]，通过 [RunSink] 把「流式片段 / 步骤 / 提案」
 * 抛给调用方。两个入口（Agent Tab、节点对话）只是**不同的 UI 和不同的会话文件**，
 * 循环、协议、工具、确认门全部同一份。
 *
 * 刻意保留的三条：
 * 1. **写操作只产提案**，执行仍走 `AgentOps.apply` + 用户确认——这条边界不因为多一个入口而变化。
 * 2. **每一轮重新起一条流**，中间轮不把上一步原文带进下一步。
 * 3. **第一轮的 user 常驻 history**（含引用块），工具观察只作为后续 user 参数。
 */
object AgentRunner {

    /**
     * 回合 id 的唯一来源。以前在 `AgentScreen` 里，现在挪到这里：
     * 两个入口都会造回合，各自发号会把 key 撞在一起（Compose 里表现为气泡错位）。
     */
    private val nextTurnId = AtomicLong(1)

    fun newTurnId(): Long = nextTurnId.incrementAndGet()

    /** 节点作用域：用户是从哪个节点里发起这次对话的。 */
    data class NodeScope(
        val title: String,
        /** 预取的节点上下文（陈述 / 关系摘要），拼在 system 后面。 */
        val block: String,
    )

    data class RunRequest(
        val cfg: ChatConfig,
        val libraryRoot: File,
        val libraryLabel: String,
        /** 用户这句话（不含引用块，引用块由 [quotes] 拼） */
        val task: String,
        /** **已包含本轮 user 回合**的完整轮次（与落盘会话一致） */
        val turns: List<AgentTurn>,
        val quotes: List<Quote> = emptyList(),
        val planOnly: Boolean = false,
        val summary: String = "",
        val summarized: Int = 0,
        /** 节点作用域；null = 全局 Agent */
        val scope: NodeScope? = null,
        /** 工具面读的那份图（快照） */
        val nodes: List<CondenseNode> = emptyList(),
        /**
         * 可读的其它知识库（S204）。由 UI 传（`LibraryRoot.libraries` 要 Context）。
         * 空 = 这一路拿不到库列表，lib.* 工具照实说拿不到。
         */
        val libraries: () -> List<AgentTools.LibRef> = { emptyList() },
        /** 用量账本的 tag（"Agent·步骤N" / "节点对话·步骤N"） */
        val usageTagPrefix: String = "Agent",
        /** 账本里的备注（任务前 24 字） */
        val usageNote: String = "",
    )

    /** UI 侧的接收端。全部在主线程调用。 */
    interface RunSink {
        /** 每一轮开始前清掉实时流 */
        fun onResetStream()

        /** 流式片段（ChatApi 解码后的帧，缓冲与节流在 ChatKit 里） */
        fun onDelta(delta: ChatDelta)

        /** 一条步骤（工具调用 / 思考 / 格式坏块） */
        fun onStep(step: AgentStep)

        /** 一张待确认（或计划态）的提案卡 */
        fun onPending(pending: AgentPending)

        /** 每次请求的记账（成功失败都记：失败的请求在网关那侧通常也计费） */
        fun onUsage(tag: String, res: ChatResult)
    }

    data class RunResult(
        /** 本轮 agent 回合（已含 steps / pendings） */
        val turn: AgentTurn,
        val summary: String,
        val summarized: Int,
        /** 非空 = 这一轮失败了（UI 显示它，不写进回合） */
        val error: String? = null,
    )

    /**
     * 跑一轮。**不抛异常**：失败折进 [RunResult.error]，因为两个入口都需要"把错误留在对话里"。
     */
    suspend fun run(req: RunRequest, sink: RunSink): RunResult = try {
        val cfg = req.cfg
        val memBlock = withContext(Dispatchers.IO) { AgentMemory.promptBlock(req.libraryRoot) }
        // 记忆全文另读一份（promptBlock 可能被截断），给提案校验做去重用
        val knownMemory = withContext(Dispatchers.IO) { AgentMemory.read(req.libraryRoot) }
        // 目标面（S199）：整轮共用一份 goals.json 快照。工具循环里会多次调目标工具，
        // 每次重读盘就会出现「同一个回合前后看到的目标不一样」。
        val goalCtx = withContext(Dispatchers.IO) {
            AgentTools.loadGoalCtx(req.libraryRoot, File(req.libraryRoot, "nodes"))
        }
        // 多库面（S204）：库列表来自 UI（闭包在 IO 线程上求值——它要列目录、问内核）
        val libCtx = withContext(Dispatchers.IO) {
            AgentTools.loadLibCtx(req.libraries(), req.libraryRoot)
        }

        val system = buildString {
            append(AgentPrompt.system(memBlock, req.libraryLabel))
            if (req.planOnly) append("\n\n").append(AgentPrompt.PLAN_ONLY)
            // 节点作用域（S168）：只多一句「你在哪」，其余与 Agent 完全一致。
            // 不另写一份提示词——两份提示词就是两套行为，那是这次要消灭的东西。
            req.scope?.let { s ->
                append("\n\n===== 当前节点 =====\n")
                append("用户是从节点《").append(s.title).append("》里发起这次对话的。")
                append("除非用户明说别的对象，默认就谈这个节点；需要看别处再用工具查。\n")
                if (s.block.isNotBlank()) append(s.block).append('\n')
            }
        }
        val api = ChatApi(cfg.endpoint, cfg.apiKey, cfg.model)

        // ── 上下文压缩（S121）──
        var working = AgentSessionFile(
            title = "",
            turns = req.turns,
            summary = req.summary,
            summarized = req.summarized,
        )
        var summary = req.summary
        var summarized = req.summarized
        if (AgentCompact.needed(working)) {
            val input = AgentCompact.toDigest(working)
            val dr = withContext(Dispatchers.IO) {
                api.complete(
                    system = AgentCompact.digestSystem(),
                    user = input,
                    maxTokens = ChatApi.MAX_OUTPUT_TOKENS,
                    timeoutMs = 60_000,
                    thinking = false,
                )
            }
            if (dr is ChatResult.Ok && dr.reply.isNotBlank()) {
                val applied = AgentCompact.applyDigest(working, dr.reply)
                summary = applied.summary
                summarized = applied.summarized
                working = applied
            }
            // 摘要失败不拦路：大不了这一轮上下文长一点
        }

        // 最新的那句用户输入由 chat(user=…) 单独传，history 里不能再有一份
        val history = AgentCompact
            .historyFor(working.copy(turns = working.turns.dropLast(1)))
            .toMutableList()

        // 引用块拼在用户那句话**前面**（S128）：先给对象，再给指令
        var pendingInput = QuoteText.withQuotes(req.quotes, req.task)
        // S139：完整用户输入定格一份，常驻 history
        val firstUserInput = pendingInput
        var step = 0
        var seenChars = 0
        var planNudge = 0
        var formatNudge = 0
        val steps = mutableListOf<AgentStep>()
        val pendings = mutableListOf<AgentPending>()
        val seenProposals = HashSet<String>()
        // 上限设 0（不限）后，模型可能反复拉同一份 audit/edges。这不是用户要的"多查几轮"，
        // 是原地打转；同一个只读调用第 3 次出现就停，避免无限烧 token。
        val seenReadCalls = HashMap<String, Int>()
        var repeatedRead = false
        var duplicateRounds = 0
        var finalText = ""
        var error: String? = null

        fun logResult(res: ChatResult) {
            sink.onUsage("${req.usageTagPrefix}·步骤$step", res)
        }

        loop@ while (true) {
            step++
            var planReady = false
            sink.onResetStream()
            var r = withContext(Dispatchers.IO) {
                api.chat(system, history.toList(), pendingInput, stream = true, onDelta = sink::onDelta)
            }
            if (r is ChatResult.Fail && AgentLoop.shouldRetryWithoutThinking(r.reason)) {
                sink.onResetStream()
                r = withContext(Dispatchers.IO) {
                    api.chat(
                        system = system,
                        history = history.toList(),
                        user = pendingInput +
                            "\n\n（上一轮只输出了思考过程、没有正文。这一轮直接给正文或工具块，不要只思考。）",
                        thinking = false,
                        stream = true,
                        onDelta = sink::onDelta,
                    )
                }
            }
            logResult(r)
            when (r) {
                is ChatResult.Fail -> {
                    error = r.reason
                    break@loop
                }

                is ChatResult.Ok -> {
                    val reply = AgentProtocol.parse(r.reply)
                    if (reply.broken.isNotEmpty()) {
                        val st = AgentStep(
                            name = "格式",
                            summary = "有 ${reply.broken.size} 个工具块格式不对（已跳过）",
                            result = reply.broken.joinToString("\n\n"),
                        )
                        steps += st
                        sink.onStep(st)
                    }
                    if (reply.visible.isNotBlank()) {
                        if (reply.calls.isEmpty()) {
                            finalText = reply.visible
                        } else {
                            val st = AgentStep(
                                name = "思考",
                                summary = "第 $step 轮的判断",
                                result = reply.visible,
                            )
                            steps += st
                            sink.onStep(st)
                        }
                    }
                    AgentLoop.pinTurn(history, firstUserInput, reply.visible, step)
                    if (reply.calls.isEmpty()) {
                        // 块写了、但格式没通过解析——不能静默收尾（S154）
                        if (reply.broken.isNotEmpty() && formatNudge < 2) {
                            formatNudge++
                            finalText = ""
                            pendingInput = AgentProtocol.repairHint()
                            continue@loop
                        }
                        if (req.planOnly && !planReady && planNudge < 2) {
                            planNudge++
                            finalText = ""
                            val st = AgentStep(
                                name = "思考",
                                summary = "第 $step 轮只给了说明",
                                result = reply.visible,
                            )
                            steps += st
                            sink.onStep(st)
                            pendingInput =
                                "（计划模式）继续：把诊断工具跑完，然后给出方案正文，" +
                                    "并为每条改动配一个 propose 块。不要只回一句话。"
                            continue@loop
                        }
                        break@loop
                    }

                    val obs = StringBuilder()
                    var addedProposal = false
                    var dupProposal = false
                    for (call in reply.calls) {
                        // 工具调用放到 IO：`goal.candidates` 要扫 nodes/，lib.* 要解析别的库，
                        // 都是在主线程上会卡住界面的活。只读工具没有 UI 状态，挪走是安全的。
                        val read = withContext(Dispatchers.IO) {
                            AgentTools.runRead(call.name, call.args, req.nodes, goalCtx, libCtx)
                        }
                        if (read != null) {
                            val callKey = call.name + "\u0000" + call.args.entries
                                .sortedBy { it.key }
                                .joinToString { "${it.key}=${it.value}" }
                            val n = (seenReadCalls[callKey] ?: 0) + 1
                            seenReadCalls[callKey] = n
                            if (n >= 3) repeatedRead = true
                            val st = AgentStep(
                                name = call.name,
                                summary = AgentTools.summarize(call.name, call.args),
                                result = read,
                            )
                            steps += st
                            sink.onStep(st)
                            seenChars += read.length
                            obs.append(AgentLoop.observe(call.name, read)).append("\n\n")
                        } else {
                            when (
                                val pr = AgentTools.proposal(
                                    call.name, call.args, call.why, req.nodes, goalCtx, knownMemory,
                                    libCtx,
                                )
                            ) {
                                is AgentTools.ProposalResult.Ok -> {
                                    val p = pr.proposal
                                    // S177：去重按**目标身份**，不按整份参数。
                                    // 原来把 text/type/note 都算进键，模型换一句措辞就成了"新提案"，
                                    // 同一条陈述上会并排两张一模一样的卡（真机复现：一轮里先重提旧版本、
                                    // 再给新版，两张卡标题都是「融合…的 1 条陈述」）。
                                    // 现在同目标 = 同一件事的更新版：**替换**旧卡，不并列。
                                    val key = AgentProposalKey.of(p)
                                    if (!seenProposals.add(key)) {
                                        val at = pendings.indexOfFirst {
                                            AgentProposalKey.of(it.proposal) == key
                                        }
                                        if (at >= 0) {
                                            val card = AgentPending(
                                                p,
                                                state = if (req.planOnly) PendingState.PLANNED
                                                else PendingState.WAITING,
                                            )
                                            pendings[at] = card
                                            sink.onPending(card)
                                            obs.append(
                                                "[同一条的提案已更新为这一版，不要再改它了] " +
                                                    "${p.headline}\n\n",
                                            )
                                        } else {
                                            obs.append("[这条已经记过了，不要重复提]\n\n")
                                        }
                                        dupProposal = true
                                    } else if (req.planOnly) {
                                        addedProposal = true
                                        val card = AgentPending(p, state = PendingState.PLANNED)
                                        pendings += card
                                        sink.onPending(card)
                                        obs.append("[计划模式] 已记为计划卡（未执行）：${p.headline}\n\n")
                                        planReady = true
                                    } else {
                                        addedProposal = true
                                        val card = AgentPending(p)
                                        pendings += card
                                        sink.onPending(card)
                                        obs.append("[已记下提案，等待用户确认] ${p.headline}\n\n")
                                    }
                                }

                                is AgentTools.ProposalResult.Bad -> {
                                    val st = AgentStep(
                                        name = call.name,
                                        summary = AgentTools.summarize(call.name, call.args),
                                        result = "参数无效：${pr.reason}",
                                    )
                                    steps += st
                                    sink.onStep(st)
                                    obs.append("[提案无效] ${pr.reason}（请修正参数后重试，或改用别的做法）\n\n")
                                }
                            }
                        }
                    }
                    // S171：连续两轮只有"重复提案"、没有新提案 → 模型在打转。
                    // 这不是步数上限，是"没有进展"就停；用户把上限设 0 也不会无限烧 token。
                    if (addedProposal) duplicateRounds = 0
                    else if (dupProposal) duplicateRounds++
                    if (duplicateRounds >= 2) {
                        finalText = "检测到连续重复提案，已停止继续调用；先按已记下的提案处理。"
                        break@loop
                    }
                    // 提案记下、这一轮也给了正文 → 收尾（S201）。
                    //
                    // 真机：模型提完 goal.batch 之后又去把目标清单和候选清单各读了两遍
                    // （11 次工具调用换一张卡），因为它不确定「卡已出、还要不要继续」。
                    // 用户此刻该做的是点卡，不是等它再跑三轮；这里给一个明确的终点。
                    if (!req.planOnly && addedProposal && reply.visible.isNotBlank()) {
                        finalText = reply.visible
                        break@loop
                    }
                    if (req.planOnly && planReady) {
                        finalText = reply.visible
                        if (steps.lastOrNull()?.name == "思考") {
                            val dropped = steps.removeAt(steps.lastIndex)
                            // 步骤条已经派发出去了：UI 侧按名字+摘要自行去重不现实，
                            // 这里补发一条"撤回"太重。计划模式的方案正文本来就等于这一步，
                            // 多一条「思考」不影响可读性——保留。
                            if (dropped.result.isBlank()) Unit
                        }
                        break@loop
                    }
                    if (repeatedRead) {
                        // 熔断别把用户扔在一句系统提示上（S201 真机就是这样：卡片好好地在，
                        // 正文却只有「检测到重复调用」）。模型这一轮已经说过判断，就在「思考」步里，
                        // 拿它当正文；真没有才退回提示。
                        val said = steps.lastOrNull { it.name == "思考" && it.result.isNotBlank() }?.result
                        finalText = said
                            ?: "检测到同一个工具用相同参数反复调用，已停止继续拉取；先基于已有结果给结论。"
                        break@loop
                    }
                    val stop = AgentLoop.stopReason(step, reply.calls.size, seenChars)
                    if (stop != null) {
                        if (stop == AgentLoop.Stop.STEP_LIMIT || stop == AgentLoop.Stop.BUDGET) {
                            obs.append(AgentPrompt.WRAP_UP)
                            sink.onResetStream()
                            val wrap = withContext(Dispatchers.IO) {
                                api.chat(
                                    system, history.toList(),
                                    obs.toString() + "\n\n" + AgentPrompt.WRAP_UP,
                                    stream = true, onDelta = sink::onDelta,
                                )
                            }
                            if (wrap is ChatResult.Ok) {
                                val w = AgentProtocol.parse(wrap.reply)
                                if (w.visible.isNotBlank()) finalText = w.visible
                            }
                        }
                        break@loop
                    }
                    pendingInput = obs.toString()
                }
            }
        }

        RunResult(
            turn = AgentTurn(
                id = newTurnId(),
                role = "agent",
                text = finalText.ifBlank { "（这一轮没有结论，可以再问一次或换个说法）" },
                steps = steps,
                pendings = pendings,
                plan = req.planOnly,
            ),
            summary = summary,
            summarized = summarized,
            error = error,
        )
    } catch (e: Exception) {
        RunResult(
            turn = AgentTurn(id = newTurnId(), role = "agent", text = ""),
            summary = req.summary,
            summarized = req.summarized,
            error = e.message ?: e.javaClass.simpleName,
        )
    }
}
