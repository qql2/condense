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
 *    唯一例外是批量补别名（S238）：用户点「一键补全」之后 `alias.set` 直接写盘，
 *    见 [RunRequest.autoAlias]。别的写操作没有这个豁免。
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

    /**
     * 批量补别名一次最多跑几批（S238）。一批最多 60 个节点，12 批 ≈ 720 个。
     *
     * 超过就停：一次跑十几分钟，界面上分不出「在动」和「卡死」；剩下的再点一次就接着补。
     * 这个上限是**刹车**，不是能力边界——千节点的库按两三次点击补完，比一次赌到底稳。
     */
    const val MAX_ALIAS_BATCHES = 12

    /* ────────────────── 运行登记（S212 → S256 并行） ────────────────── */

    /**
     * 一条正在跑（或刚跑完）的运行记录（S256）。
     *
     * ## 为什么从「三个 volatile 字段」改成登记表
     *
     * 原来只有一份 `runningApi / runningOwner / stopRequested`：同一时刻**只能跑一炉**，
     * 第二炉会把第一炉的取消通道覆盖掉——停止键因此会打错人，并行也根本无从谈起。
     * 现在每次 run 登记一条，键是 owner（每个会话一个，见 `AgentChatRuntime.owner`），
     * 停止按 owner 精确断那条 socket，互不影响。
     */
    data class RunRecord(
        val owner: String,
        val session: String,
        val startedAt: Long,
        /** 最后一次真的收到东西（流式片段 / 步骤 / 请求返回）的时刻——心跳的事实来源。 */
        val lastEventAt: Long,
        /** running / stopped / error / done */
        val state: String,
        val note: String = "",
    )

    private class Handle(
        val owner: String,
        val session: String,
        val api: ChatApi,
        val startedAt: Long,
    ) {
        @Volatile var lastEventAt: Long = startedAt
        @Volatile var stopped: Boolean = false
    }

    private val runs = java.util.concurrent.ConcurrentHashMap<String, Handle>()

    /** 刚跑完的（保留最近 8 条，给并行面板显示「停止 / 出错」）。 */
    private val finished = java.util.concurrent.ConcurrentHashMap<String, RunRecord>()

    /** 面板的观察信号：运行表有变化就自增（Compose 读它重组）。 */
    val revision = androidx.compose.runtime.mutableStateOf(0)

    private fun bump() {
        revision.value++
    }

    /** 正在跑几炉。 */
    fun runningCount(): Int = runs.size

    /** 现在的并行面板：活跃的 + 最近结束的。 */
    fun states(): List<RunRecord> {
        val now = System.currentTimeMillis()
        val live = runs.values.map {
            RunRecord(it.owner, it.session, it.startedAt, it.lastEventAt, if (it.stopped) "stopped" else "running")
        }
        return (live + finished.values.toList()).sortedByDescending { it.startedAt }
    }

    fun isRunning(owner: String): Boolean = runs.containsKey(owner)

    /**
     * 停止当前这一炉。**立刻有效**：`cancel()` 关掉 socket，
     * 卡在读响应上的线程当场返回（不是等这一轮跑完再停）。
     *
     * @param owner 只停这一路；空 = 停任何正在跑的
     * @return 真的停到了东西（false = 那一路没在跑）
     */
    fun stop(owner: String = ""): Boolean {
        val targets = if (owner.isEmpty()) runs.values.toList() else listOfNotNull(runs[owner])
        if (targets.isEmpty()) return false
        for (h in targets) {
            h.stopped = true
            h.api.cancel(ChatApi.CancelReason.USER)
            finished[h.owner] = RunRecord(
                h.owner, h.session, h.startedAt, h.lastEventAt, "stopped", "按了停止",
            )
        }
        bump()
        return true
    }

    /** 停掉某一类归属的全部运行（换库、退出页面）。 */
    fun stopPrefix(prefix: String): Int {
        var n = 0
        for (h in runs.values.toList()) {
            if (h.owner == prefix || h.owner.startsWith("$prefix:")) {
                if (stop(h.owner)) n++
            }
        }
        return n
    }

    /** 结束一条记录：清理活跃表，留一条「最近结束」给面板。 */
    private fun finish(owner: String, session: String, startedAt: Long, lastEventAt: Long, state: String, note: String) {
        runs.remove(owner)
        finished[owner] = RunRecord(owner, session, startedAt, lastEventAt, state, note)
        // 只留最近 8 条：面板是「现在在跑什么」，不是台账
        if (finished.size > 8) {
            finished.entries
                .sortedByDescending { it.value.startedAt }
                .drop(8)
                .forEach { finished.remove(it.key) }
        }
        bump()
    }

    /** 测试/换库用：清掉「最近结束」里的记录。 */
    fun clearFinished() {
        finished.clear()
        bump()
    }

    /** 停止后那一轮的开头/结尾说的话。 */
    const val STOPPED_NOTE: String = "（已停止）"

    /**
     * 停止之后这一轮怎么收尾（纯函数，有单测）。
     *
     * 已经流出来的正文是**真金白银买来的**，扔掉等于让用户白等；
     * 但它半截、可能停在工具协议中间，所以必须标明「已停止」，不能伪装成完整回答。
     */
    fun stoppedTurnText(partial: String): String =
        if (partial.isBlank()) STOPPED_NOTE else partial.trimEnd() + "\n\n" + STOPPED_NOTE

    /** 正在跑的那一路是谁（null = 没人跑）。测试与界面都靠它判断「停止键有没有用」。 */
    fun currentOwner(): String? = runs.keys.firstOrNull()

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
        /** 这一炉归属于谁（"Agent:会话id" / "节点对话"）。停止按钮按它认人（S212/S256）。 */
        val owner: String = "Agent",
        /** 会话 id（S256）：并行面板按它显示「哪一段在跑」。空 = 非会话类任务。 */
        val sessionId: String = "",
        /**
         * 批量补别名（S238）：`alias.set` 直接写盘、不挂确认卡，且一批补完接着跑下一批。
         *
         * 只有质检台「一键补全 N 个别名」会传 true——那一次点击就是用户对「整库补别名」
         * 的明确授权。别名是纯增量（写文件只往 `aliases:` 里加，不碰标题与陈述），
         * 校验（≥2 字、不撞名）仍在 [AgentTools.proposal] 里做。
         *
         * 为什么必须有这个开关才自动：其余写操作（陈述、目标、删除）都挂卡，用户点一次
         * 才落盘——那是这个产品的底线，不能因为「想少点几下」就全部放开。
         */
        val autoAlias: Boolean = false,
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

        /**
         * 图被改了（S238）。目前只有批量补别名会走到：没有确认卡，界面不知道要重读库。
         *
         * 默认空实现——节点对话那一路不需要，给它加个必须实现的方法只会让两处签名漂。
         */
        fun onWrote() {}
    }

    data class RunResult(
        /** 本轮 agent 回合（已含 steps / pendings） */
        val turn: AgentTurn,
        val summary: String,
        val summarized: Int,
        /** 非空 = 这一轮失败了（UI 显示它，不写进回合） */
        val error: String? = null,
        /**
         * 用户点了停止叫停的这一轮（S212）。
         *
         * **不是失败**：不写 [error]、不显红字、不重试。界面对它只做一件事——
         * 把已经收到的正文加上「（已停止）」留在对话里。
         */
        val stopped: Boolean = false,
    )

    /**
     * 跑一轮。**不抛异常**：失败折进 [RunResult.error]，因为两个入口都需要"把错误留在对话里"。
     */
    suspend fun run(req: RunRequest, sink: RunSink): RunResult {
    var registered: Handle? = null
    var endState: String? = null
    return try {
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
            // 批量补别名（S238）：告诉它 alias.set 不再挂卡，它的终点是「缺口为零」。
            if (req.autoAlias) append("\n\n").append(AgentPrompt.AUTO_ALIAS)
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
        // 取消通道登记（S212 → S256 并行）：每次 run 一条记录，键是 owner。
        // 两段会话可以同时跑；停止只断它自己这一条 socket。
        val handle = Handle(req.owner, req.sessionId, api, System.currentTimeMillis())
        runs[req.owner] = handle
        // 同一段会话又开始跑了：清掉它上一次的结束记录，面板不会同时显示「活跃」和「已停止」。
        finished.remove(req.owner)
        registered = handle
        bump()
        // 每次真的收到东西都刷心跳：面板上的「心跳 N 秒前」必须来自事实，而不是它自己的定时器。
        fun touch() {
            handle.lastEventAt = System.currentTimeMillis()
        }
        fun emit(delta: ChatDelta) {
            touch()
            sink.onDelta(delta)
        }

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
        // S255：文档提取面（ReAct 会话工具）读的是当前库根目录的 raw/out/nodes
        val extractCtx = AgentTools.ExtractCtx(req.libraryRoot)
        // S238：这一轮的图快照。批量补别名会边写边刷新它——否则 alias.list 读的还是开工前
        // 那份，刚补过的 60 个永远留在缺口里，模型会对着同一批原地打转。
        var nodesNow = req.nodes
        var aliasBatches = 0
        var aliasWritten = 0
        // 连续「一个都没写进去」的批次数。超过 2 就停：模型在撞名/格式上打转时，
        // 光靠步数上限拦不住（默认 0 = 不限），这里按**有没有进展**判。
        var aliasDeadRounds = 0
        // 上限设 0（不限）后，模型可能反复拉同一份 audit/edges。这不是用户要的"多查几轮"，
        // 是原地打转；同一个只读调用第 3 次出现就停，避免无限烧 token。
        val seenReadCalls = HashMap<String, Int>()
        // S265：按**工具名**计数。参数微变（limit 1→2、关键词多一个字）绕得过上面那张表，
        // 绕不过这张——现场就是这么转的：6,599 次请求全是 graph.search。
        val readCallsByName = HashMap<String, Int>()
        var repeatedRead = false
        var duplicateRounds = 0
        // S269：本轮工具台账。history 折叠时把它摆回去，模型才不会「忘了前面查过什么、
        // 于是再查一遍」——那正是 6,599 次请求的起点。收尾时也用它来合成结论。
        val toolLedger = mutableListOf<String>()
        // 查询身份 → 上一次结果 / 出现次数。换 limit 算同一个查询（AgentLoop.callKey）。
        val queryLastResult = HashMap<String, String>()
        val queryTimes = HashMap<String, Int>()
        var finalText = ""
        var error: String? = null
        /** 用户喊停（S212）。与 [error] 互斥：停止不是失败，不该显红字。 */
        var stopped = false

        fun logResult(res: ChatResult) {
            sink.onUsage("${req.usageTagPrefix}·步骤$step", res)
        }

        /**
         * 收尾轮（S269）：工具不再买了，但**结论必须交出来**。
         *
         * 三步：① 让模型自己写——它刚看过那些结果，最清楚结论是什么；
         * ② 写了就用；③ 一个字没写、或又想调工具，就用本地台账合成一段。
         *
         * 之所以要第 ③ 步，是因为用户的原话是「用户交出去就有交付结果，而不是停下了熔断」。
         * 熔断只该停掉工具，不该停掉回答——真机上的老行为就是正文只剩一句「先停在这里」。
         */
        suspend fun wrapUp(reason: String, blockedTool: String? = null, seen: String = ""): String {
            val said = steps.lastOrNull { it.name == "思考" && it.result.isNotBlank() }?.result
            sink.onResetStream()
            // 本轮观察必须一起带上：它还不在 history 里（要到下一轮才 `history += pendingInput`），
            // 只发收尾指令等于让它凭记忆答——真机上是"结论空着"的主要来源。
            val ask = listOf(seen, reason, AgentPrompt.WRAP_UP)
                .filter { it.isNotBlank() }
                .joinToString("\n\n")
            val w = withContext(Dispatchers.IO) {
                api.chat(
                    system,
                    history.toList(),
                    ask,
                    stream = true,
                    onDelta = ::emit,
                )
            }
            if (w is ChatResult.Ok) {
                val wr = AgentProtocol.parse(w.reply)
                val vis = wr.visible.trim()
                // 只有「真结论」能直接当交付物：带工具块的、或者「我先看一下」这种进度话都不算，
                // 否则熔断文案只是换了个说法，用户拿到的还是过程说明（S269 真机复测暴露）。
                if (vis.isNotBlank() && wr.calls.isEmpty() && !AgentLoop.looksLikeProgressOnly(vis)) {
                    return vis
                }
            }
            // 模型这一轮说过判断（「思考」步）也可以当底稿，但它得是结论，不是进度汇报。
            val keep = said?.takeIf { !AgentLoop.looksLikeProgressOnly(it) }
            return keep ?: AgentLoop.fallbackConclusion(
                ledger = toolLedger,
                blockedTool = blockedTool,
                totalCalls = toolLedger.size,
                scannedNodes = nodesNow.size,
            )
        }

        loop@ while (true) {
            // 喊停之后**不再发新请求**（上一条连接已经被 stop() 断掉了）。
            if (handle.stopped) {
                stopped = true
                break@loop
            }
            step++
            // S265：上下文也要有边界。每轮原地 `history +=` 下去（实测 13,198 条 / 694KB），
            // 真实网关会以 400（上下文超限）或超时收场，用户同样看不到回复。
            // 折叠时把台账一起塞回去：模型必须知道前面查过什么，否则它会「重新查」。
            AgentLoop.trimHistoryInPlace(history, ledger = toolLedger)
            var planReady = false
            sink.onResetStream()
            var r = withContext(Dispatchers.IO) {
                api.chat(system, history.toList(), pendingInput, stream = true, onDelta = ::emit)
            }
            // 关思考重试是"换个办法再买一次"，喊停之后不该再买
            if (!handle.stopped && r is ChatResult.Fail && AgentLoop.shouldRetryWithoutThinking(r.reason)) {
                sink.onResetStream()
                r = withContext(Dispatchers.IO) {
                    api.chat(
                        system = system,
                        history = history.toList(),
                        user = pendingInput +
                            "\n\n（上一轮只输出了思考过程、没有正文。这一轮直接给正文或工具块，不要只思考。）",
                        thinking = false,
                        stream = true,
                        onDelta = ::emit,
                    )
                }
            }
            logResult(r)
            touch()
            when (r) {
                is ChatResult.Fail -> {
                    // 用户喊停断出来的异常与网络断了长得一样，只有 byUserStop 分得清。
                    // 分开处置：停止 → 静默收尾；真失败 → 红字留在对话里。
                    if (r.byUserStop || handle.stopped) stopped = true else error = r.reason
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
                    if (step > 1) history += ChatMsg("user", pendingInput)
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
                        // S269：模型可以不带工具块收工，但正文必须是**结论**。
                        // 真机复测暴露：它交了「我先看一下还有哪些线索。」就结束了，用户拿到的是过程。
                        // 进度话不算交付物——先按这一轮的台账要一次结论，要不到就本地合成。
                        if (finalText.isBlank() || AgentLoop.looksLikeProgressOnly(finalText)) {
                            val st = AgentStep(
                                name = "思考",
                                summary = "第 $step 轮只给了进度，没有结论",
                                result = finalText.ifBlank { "（空）" },
                            )
                            steps += st
                            sink.onStep(st)
                            finalText = wrapUp(AgentLoop.needConclusionNote())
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
                            AgentTools.runRead(call.name, call.args, nodesNow, goalCtx, libCtx, extractCtx)
                        }
                        if (read != null) {
                            val callKey = call.name + "\u0000" + call.args.entries
                                .sortedBy { it.key }
                                .joinToString { "${it.key}=${it.value}" }
                            val n = (seenReadCalls[callKey] ?: 0) + 1
                            seenReadCalls[callKey] = n
                            if (n >= 3) repeatedRead = true
                            readCallsByName[call.name] = (readCallsByName[call.name] ?: 0) + 1
                            // S269：同一个查询（同工具同目标，换 limit 也算）第二次出现，
                            // 就把「结果没变」直接摆到它面前，不再等它数到第 3 次。
                            // 光靠熔断能停住，但停之前那两次已经白花钱了；而且提前说清
                            // 才能让它自己收口，而不是被系统掐断。
                            val qKey = AgentLoop.callKey(call.name, call.args)
                            val times = (queryTimes[qKey] ?: 0) + 1
                            queryTimes[qKey] = times
                            val prev = queryLastResult[qKey]
                            val shown = if (times >= 2 && prev != null) {
                                AgentLoop.dupQueryNote(call.name, times, prev)
                            } else {
                                read
                            }
                            queryLastResult[qKey] = read
                            toolLedger += AgentLoop.ledgerLine(call.name, call.args, read)
                            val st = AgentStep(
                                name = call.name,
                                summary = AgentTools.summarize(call.name, call.args),
                                result = shown,
                            )
                            steps += st
                            sink.onStep(st)
                            seenChars += shown.length
                            obs.append(AgentLoop.observe(call.name, shown)).append("\n\n")
                        } else {
                            when (
                                val pr = AgentTools.proposal(
                                    call.name, call.args, call.why, nodesNow, goalCtx, knownMemory,
                                    libCtx, extractCtx,
                                )
                            ) {
                                is AgentTools.ProposalResult.Ok -> {
                                    val p = pr.proposal
                                    // S238：批量补别名——alias.set 直接写盘，不挂卡。
                                    // 用户从质检台点的那一次「一键补全」就是授权；每批都等他点一次，
                                    // 219 个节点要 4 次，和「一次交给 AI」正好相反。
                                    if (req.autoAlias && p.op == AgentOps.ALIAS_SET) {
                                        val lines = p.args["entries"].orEmpty()
                                            .split('\n').map { it.trim() }.filter { it.isNotEmpty() }
                                        val res = withContext(Dispatchers.IO) {
                                            AgentOps.apply(
                                                p,
                                                File(req.libraryRoot, "nodes"),
                                                req.libraryRoot,
                                            )
                                        }
                                        aliasBatches++
                                        // 内存快照跟着写盘一起走：下一轮 alias.list 必须看见这批已补过。
                                        // 不刷新的话缺口不减，模型会对着同 60 个节点重提——钱白花，
                                        // 而且它会一直以为自己还没开始。
                                        lines.forEach { line ->
                                            val cut = line.indexOfFirst { it == '|' || it == '｜' }
                                            if (cut > 0) {
                                                val t = line.substring(0, cut).trim()
                                                val add = line.substring(cut + 1)
                                                    .split('、', ',', '，', ';', '；', '/')
                                                    .map { it.trim() }.filter { it.isNotEmpty() }
                                                nodesNow = nodesNow.map { n ->
                                                    if (n.title != t) {
                                                        n
                                                    } else {
                                                        n.copy(
                                                            aliases = n.aliases + add.filter { a ->
                                                                n.aliases.none {
                                                                    it.equals(a, ignoreCase = true)
                                                                }
                                                            },
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        if (res.ok) {
                                            aliasWritten += lines.size
                                            aliasDeadRounds = 0
                                            // S238：写完之后世界变了，**防重复读取的计数必须清零**。
                                            // 真机（2026-12-14 01:50）：每批都调一次同参数的
                                            // alias.list，第 3 次被当成「原地打转」，跑到第 2 批
                                            // （120/219）就收工，界面还写「这 60 个我一次补完」。
                                            // 这条保险丝盯的是「同一个调用、同一个世界」，写盘就是换世界。
                                            seenReadCalls.clear()
                                            readCallsByName.clear()
                                        } else {
                                            aliasDeadRounds++
                                        }
                                        val st = AgentStep(
                                            name = AgentOps.ALIAS_SET,
                                            summary = if (res.ok) {
                                                "自动补 ${lines.size} 个别名"
                                            } else {
                                                "自动补别名失败"
                                            },
                                            result = res.note,
                                        )
                                        steps += st
                                        sink.onStep(st)
                                        if (res.ok) sink.onWrote()
                                        obs.append("[已自动写入] ").append(res.note).append("\n\n")
                                        val left = nodesNow.count { n ->
                                            n.title.isNotBlank() &&
                                                n.aliases.none { it.isNotBlank() }
                                        }
                                        // 刹车一：连续两批一个都没写成 → 模型在撞名/格式里打转。
                                        // 步数上限默认 0（不限），光靠它拦不住这种原地转。
                                        if (aliasDeadRounds >= 2) {
                                            finalText = "连续两批一个都没写进去，先停。还剩 $left 个缺别名——" +
                                                "多半是别名和别的节点撞了，看一眼再点一次「一键补全」。"
                                            break@loop
                                        }
                                        // 刹车二：批数上限。一次跑太久，界面上看不出是在动还是卡住；
                                        // 剩下的再点一次就好，不必一口气跑完整个千节点库。
                                        if (aliasBatches >= MAX_ALIAS_BATCHES) {
                                            finalText = "这一轮补了 $aliasWritten 个（$aliasBatches 批），还剩 $left 个。" +
                                                "一次跑太久容易看着像卡住，剩下的再点一次「一键补全」就接着补。"
                                            break@loop
                                        }
                                        obs.append("继续：再调 alias.list(full=1) 拿下一批，直到没有要补的。\n\n")
                                    } else {
                                        // S250：同一目标的 goal.batch 合并成一张卡。
                                        // 模型即使拆成多批，用户也只看到一张卡、点一次确认。
                                        val atBatch = if (p.op == AgentOps.GOAL_BATCH) {
                                            pendings.indexOfFirst {
                                                it.proposal.op == AgentOps.GOAL_BATCH &&
                                                    it.proposal.args["goalId"] == p.args["goalId"]
                                            }
                                        } else -1
                                        if (atBatch >= 0) {
                                            val old = pendings[atBatch].proposal
                                            val merged = AgentOps.mergeGoalBatch(old, p)
                                            val oldN = AgentOps.batchRows(old.args).size
                                            val newN = merged?.let { AgentOps.batchRows(it.args).size } ?: oldN
                                            if (merged != null && newN > oldN) {
                                                addedProposal = true
                                                val card = AgentPending(
                                                    merged,
                                                    state = if (req.planOnly) PendingState.PLANNED
                                                    else PendingState.WAITING,
                                                )
                                                pendings[atBatch] = card
                                                sink.onPending(card)
                                                obs.append(
                                                    "[已并入同一张补齐卡：现在共 $newN 个节点，仍是一张卡]\n\n",
                                                )
                                            } else {
                                                dupProposal = true
                                                obs.append("[这些节点已经在这张补齐卡里了，不要重复提]\n\n")
                                            }
                                        } else {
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
                    // S265：按名字判"原地打转"。参数微变的重复调用在这里落地，
                    // 否则它会一直买到系统把它杀掉为止（现场：2 分钟 6,599 次请求）。
                    val stuckTool = AgentLoop.sameToolExceeded(readCallsByName)
                    if (repeatedRead || stuckTool != null) {
                        // S269：这里原来是直接 break 并把正文写成「先停在这里」。
                        // 熔断的意义是**别再买工具**，不是别再说话——用户要的是交付结果。
                        // 所以先向模型要一次收尾；它交了正文就用，交不出来就用本地台账合成。
                        val why = if (stuckTool != null) {
                            "（「$stuckTool」在这个库上已经连着调了 ${readCallsByName[stuckTool]} 次，" +
                                "参数换了但库里没变。工具到这里为止。）"
                        } else {
                            "（同一个调用用相同参数已经重复 3 次，库里没变。工具到这里为止。）"
                        }
                        finalText = wrapUp(why, stuckTool, obs.toString())
                        break@loop
                    }
                    val stop = AgentLoop.stopReason(
                        step,
                        reply.calls.size,
                        seenChars,
                        maxSteps = AgentLoop.stepCap(),
                        maxObserveChars = AgentLoop.observeCap(),
                    )
                    if (stop != null) {
                        if (stop == AgentLoop.Stop.STEP_LIMIT || stop == AgentLoop.Stop.BUDGET) {
                            // S269：收尾轮统一走 wrapUp——模型不写就本地合成，不留空正文。
                            finalText = wrapUp(AgentLoop.stopNote(stop, AgentLoop.stepCap()), seen = obs.toString())
                        }
                        break@loop
                    }
                    pendingInput = obs.toString()
                }
            }
        }

        // S238：批量补别名这一路，**以写盘事实为准，不采信模型的自述**。
        //
        // 真机复现（2026-12-14 01:41，RMX3357）：模型先 alias.list 拿到 60 个标题，
        // 又去 audit 整库（观察 42,368 字），然后在思考里把 219 条别名逐条写完、
        // 输出预算耗光，最后只回一段「已拆成三张卡」——一条 alias.set 都没发，
        // 库里 0 变化。用户看到的是「它说补好了」，实际什么都没发生。
        if (req.autoAlias) {
            val left = nodesNow.count { n ->
                n.title.isNotBlank() && n.aliases.none { it.isNotBlank() }
            }
            if (aliasBatches == 0 && left > 0) {
                finalText = "这一轮**没有真正写入任何别名**（0 个），库里还有 $left 个缺别名。\n" +
                    "上面那段只是它自己的说法，没有对应的 alias.set；再点一次「一键补全」。\n\n" +
                    finalText
            } else if (aliasBatches > 0) {
                // 模型的收尾话经常是「这 60 个我补完了」——它只数自己这一批。
                // 事实行必须**无条件**加，否则用户以为整库好了。
                val fact = if (left > 0) {
                    "已写入 $aliasWritten 个（$aliasBatches 批），还剩 $left 个缺别名，再点一次「一键补全」接着补。"
                } else {
                    "已写入 $aliasWritten 个（$aliasBatches 批），缺口清零。"
                }
                finalText = if (finalText.isBlank()) fact else fact + "\n\n" + finalText
            }
        }

        RunResult(
            turn = AgentTurn(
                id = newTurnId(),
                role = "agent",
                // 停止也要留一条回合：用户点停止是为了「我不要等了」，不是「把已经出来的内容抹掉」。
                // 已收正文由 UI 侧补（它手里才有流的最新快照），这里只给一句底稿。
                text = when {
                    finalText.isNotBlank() -> finalText
                    stopped -> STOPPED_NOTE
                    else -> "（这一轮没有结论，可以再问一次或换个说法）"
                },
                steps = steps,
                pendings = pendings,
                plan = req.planOnly,
                skills = SkillUsage.called(
                    req.quotes.filter { it.kind == QuoteKind.SKILL }.map { it.id },
                    steps,
                ),
            ),
            summary = summary,
            summarized = summarized,
            error = error,
            stopped = stopped,
        ).also { endState = if (stopped) "stopped" else if (error != null) "error" else "done" }
    } catch (e: Exception) {
        endState = "error"
        RunResult(
            turn = AgentTurn(id = newTurnId(), role = "agent", text = ""),
            summary = req.summary,
            summarized = req.summarized,
            error = e.message ?: e.javaClass.simpleName,
        )
    } finally {
        // 注销登记并留一条「最近结束」给并行面板。心跳用最后事件时刻，不是现在——
        // 面板上的「心跳 N 秒前」必须反映它最后一次真的产出的时间。
        registered?.let { h ->
            finish(
                h.owner, h.session, h.startedAt, h.lastEventAt,
                state = endState ?: if (h.stopped) "stopped" else "done",
                note = "",
            )
        }
    }
    }
}
