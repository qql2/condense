package com.qql2.condense.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qql2.condense.chat.AgentCompact
import com.qql2.condense.chat.AgentLoop
import com.qql2.condense.chat.AgentMemory
import com.qql2.condense.chat.AgentOps
import com.qql2.condense.chat.AgentPending
import com.qql2.condense.chat.AgentPrompt
import com.qql2.condense.chat.AgentProposal
import com.qql2.condense.chat.AgentProtocol
import com.qql2.condense.chat.AgentSessionFile
import com.qql2.condense.chat.AgentSessionStore
import com.qql2.condense.chat.AgentStep
import com.qql2.condense.chat.AgentTools
import com.qql2.condense.chat.AgentTurn
import com.qql2.condense.chat.AgentBatch
import com.qql2.condense.chat.PendingState
import com.qql2.condense.chat.Quote
import com.qql2.condense.chat.QuoteBasket
import com.qql2.condense.chat.QuoteKind
import com.qql2.condense.chat.QuoteText
import com.qql2.condense.chat.AiJobs
import com.qql2.condense.chat.ChatApi
import com.qql2.condense.chat.ChatDelta
import com.qql2.condense.chat.ChatMsg
import com.qql2.condense.chat.ChatResult
import com.qql2.condense.chat.ChatSettings
import com.qql2.condense.chat.isOnline
import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.UsageEntry
import com.qql2.condense.data.UsageLog
import com.qql2.condense.haptic.Haptics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * Agent 工作台（S120）。
 *
 * ## 和节点对话的区别
 *
 * 节点对话是「围绕一个节点」的问答，它的上下文是那个节点；
 * 这里是「围绕整张图」的作业，上下文要靠工具现场取。
 * 所以这一页的主视觉不是气泡，是**步骤条**——用户要能看见它查了什么、改了什么。
 *
 * ## 三条产品纪律
 *
 * 1. **过程可见**：每个工具调用都是一行「做了什么 → 得到什么」，可展开看细节。
 *    黑箱 Agent 最吓人的地方是"它说它改好了"。
 * 2. **写操作必须逐条确认**：卡片上写清改什么、为什么、影响多少，点确认才落盘。
 * 3. **失败不吞**：工具参数错、网络断、内核拒绝，都原样显示，并且把错误回灌给模型，
 *    让它自己改参数重试——而不是整轮作废。
 */
@Composable
fun AgentScreen(
    nodes: List<CondenseNode>,
    libraryRoot: File,
    nodesDir: File,
    libraryLabel: String = "默认",
    onReload: () -> Unit = {},
    /** 从节点对话交接过来的预填任务（S125）。只填输入框，不自动发送。 */
    prefill: String? = null,
    /** 每次交接自增：同一个节点连点两次也能触发（值没变就不会重组）。 */
    prefillSeq: Int = 0,
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val clipboard = LocalClipboardManager.current
    var turns by remember { mutableStateOf(listOf<AgentTurn>()) }
    var draft by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    // S140：当前这一轮的实时数据流。只存尾部窗口 + 累计字数，不进会话文件、不落盘。
    var liveThinking by remember { mutableStateOf("") }
    var liveText by remember { mutableStateOf("") }
    var liveThinkingChars by remember { mutableStateOf(0) }
    var liveTextChars by remember { mutableStateOf(0) }
    var livePhase by remember { mutableStateOf(StreamPhase.IDLE) }
    var liveHasThinking by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    var showMemory by remember { mutableStateOf(false) }
    var memoryText by remember { mutableStateOf("") }
    var cfg by remember { mutableStateOf(ChatSettings.load(ctx)) }
    val listState = rememberLazyListState()

    // ── 会话（S121）──
    var sessionId by remember { mutableStateOf("") }
    var createdAt by remember { mutableStateOf(0L) }
    /**
     * 会话标题（S125）。用户改过就一直用改过的；
     * 否则自动保存时 `titleOf(turns)` 会在下一次写入把名字覆盖回去。
     */
    var sessionTitle by remember { mutableStateOf("") }
    /** 已摘要覆盖的轮数 + 摘要正文。跟着会话落盘，决定了发给模型的 history 有多长。 */
    var summarized by remember { mutableStateOf(0) }
    var summary by remember { mutableStateOf("") }
    var sessions by remember { mutableStateOf(listOf<AgentSessionFile>()) }
    var showHistory by remember { mutableStateOf(false) }
    var saveErr by remember { mutableStateOf<String?>(null) }
    /** S138：当前展开了操作条的那条消息；null = 全收起。同时只许开一条。 */
    var actionsFor by remember { mutableStateOf<Long?>(null) }
    /**
     * 计划模式（S122）：先出方案，不动手。
     *
     * 默认关。理由：日常小改动已经有"提案逐条确认"这道门，再叠一层"先做计划"
     * 就是两次确认——用户会开始盲点。它真正有用的场景是**批量重构前**：
     * 那时候需要先看全貌，而不是边查边改。
     */
    var planFirst by remember { mutableStateOf(false) }

    /** 把界面状态打包成一个可落盘的会话。 */
    fun snapshot(): AgentSessionFile = AgentSessionFile(
        id = sessionId,
        title = sessionTitle.ifBlank { AgentSessionStore.titleOf(turns) },
        createdAt = if (createdAt > 0) createdAt else System.currentTimeMillis(),
        updatedAt = System.currentTimeMillis(),
        summarized = summarized,
        summary = summary,
        turns = turns,
    )

    // 进入这一页：恢复最近一个会话。**恢复的是会话，不是"上一次的界面"**——
    // 用户关掉 App 再打开，要接着上次那件事说下去。
    LaunchedEffect(libraryRoot) {
        // 只在这个库跟篮子的主人不一样时才清（S128 修正）：进来就清会把
        // 「在复习页引用完 → 切到 Agent 问」这条主路径毁掉（真机实测踩到）
        QuoteBasket.bind(libraryRoot.absolutePath)
        val list = withContext(Dispatchers.IO) { AgentSessionStore.list(libraryRoot) }
        sessions = list
        val latest = list.firstOrNull() ?: return@LaunchedEffect
        val s = withContext(Dispatchers.IO) { AgentSessionStore.load(libraryRoot, latest.id) } ?: latest
        sessionId = s.id
        createdAt = s.createdAt
        sessionTitle = s.title
        summarized = s.summarized
        summary = s.summary
        turns = s.turns.map { t -> t.copy(id = nextTurnId.incrementAndGet()) }
    }

    // 自动保存：turns / 提案状态变化后落盘。防抖 400ms——一轮循环里 turns 只变两次，
    // 但提案状态可能连续变（确认三张卡），没必要每次都写文件。
    LaunchedEffect(turns, sessionId, summarized, summary, sessionTitle) {
        if (sessionId.isEmpty() || turns.isEmpty()) return@LaunchedEffect
        delay(400)
        val s = snapshot()
        val ok = withContext(Dispatchers.IO) { AgentSessionStore.save(libraryRoot, s) }
        saveErr = if (ok) null else "会话没存下来（库目录不可写？）"
    }

    fun newSession() {
        // 先把当前会话存一次：用户点「新对话」不代表要丢掉刚才那段
        if (sessionId.isNotEmpty() && turns.isNotEmpty()) {
            val s = snapshot()
            AiJobs.scope.launch { withContext(Dispatchers.IO) { AgentSessionStore.save(libraryRoot, s) } }
        }
        sessionId = AgentSessionStore.newId()
        createdAt = System.currentTimeMillis()
        sessionTitle = ""
        summarized = 0
        summary = ""
        turns = emptyList()
        err = null
        showHistory = false
        actionsFor = null
    }

    fun openSession(s: AgentSessionFile) {
        sessionId = s.id
        createdAt = s.createdAt
        sessionTitle = s.title
        summarized = s.summarized
        summary = s.summary
        turns = s.turns.map { t -> t.copy(id = nextTurnId.incrementAndGet()) }
        err = null
        showHistory = false
        actionsFor = null
    }

    fun deleteSession(id: String) {
        // 删的正好是当前会话：**先把界面从它上面摘下来再删**。
        // 否则 newSession() 里那句"顺手把当前会话存一次"会在文件删掉之后把它重建出来
        // ——用户看到列表里少了、重启又回来了（实测踩到）。
        if (id == sessionId) {
            sessionId = ""
            createdAt = 0
            sessionTitle = ""
            summarized = 0
            summary = ""
            turns = emptyList()
            err = null
        }
        AiJobs.scope.launch {
            withContext(Dispatchers.IO) { AgentSessionStore.delete(libraryRoot, id) }
            sessions = withContext(Dispatchers.IO) { AgentSessionStore.list(libraryRoot) }
        }
    }

    /** 改名（S125）。同步更新内存标题，否则下一次自动保存会用首条消息把它覆盖回去。 */
    fun renameSession(id: String, title: String) {
        val t = title.trim()
        if (t.isEmpty()) return
        AiJobs.scope.launch {
            withContext(Dispatchers.IO) { AgentSessionStore.rename(libraryRoot, id, t) }
            if (id == sessionId) sessionTitle = t
            sessions = withContext(Dispatchers.IO) { AgentSessionStore.list(libraryRoot) }
        }
    }

    if (showHistory) {
        AgentHistorySheet(
            sessions = sessions,
            currentId = sessionId,
            planFirst = planFirst,
            onTogglePlan = { planFirst = it },
            onNew = { newSession() },
            onOpen = ::openSession,
            onDelete = ::deleteSession,
            onRename = ::renameSession,
            onDismiss = { showHistory = false },
        )
    }

    if (showMemory) {
        AgentMemorySheet(
            root = libraryRoot,
            onDismiss = { showMemory = false },
            onChanged = { memoryText = it },
        )
    }

    LaunchedEffect(prefillSeq) {
        if (prefillSeq > 0 && !prefill.isNullOrBlank()) draft = prefill
    }

    LaunchedEffect(turns.size, busy) {
        if (turns.isNotEmpty()) {
            listState.animateScrollToItem(if (busy) turns.size - 1 else turns.lastIndex)
        }
    }

    fun updateTurn(id: Long, block: (AgentTurn) -> AgentTurn) {
        turns = turns.map { if (it.id == id) block(it) else it }
    }

    fun updatePending(turnId: Long, index: Int, block: (AgentPending) -> AgentPending) {
        updateTurn(turnId) { t ->
            t.copy(pendings = t.pendings.mapIndexed { i, p -> if (i == index) block(p) else p })
        }
    }

    /** 确认一条提案：**只有这里会真的写盘**，而且只写用户点过的那一条。 */
    fun confirm(turnId: Long, index: Int) {
        val turn = turns.firstOrNull { it.id == turnId } ?: return
        val p = turn.pendings.getOrNull(index) ?: return
        if (p.state != PendingState.WAITING) return
        AiJobs.scope.launch {
            val r = withContext(Dispatchers.IO) {
                AgentOps.apply(p.proposal, nodesDir, libraryRoot)
            }
            updatePending(turnId, index) {
                it.copy(
                    state = if (r.ok) PendingState.DONE else PendingState.FAILED,
                    result = r.note,
                )
            }
            if (r.ok) {
                Haptics.confirm(view)
                if (AgentOps.touchesGraph(p.proposal.op)) onReload()
            } else {
                Haptics.reject(view)
            }
        }
    }

    fun skip(turnId: Long, index: Int) {
        updatePending(turnId, index) { it.copy(state = PendingState.SKIPPED, result = "已跳过") }
    }

    /**
     * 一次性执行这一轮所有待确认提案（S123）。
     *
     * **严格顺序执行**：写盘走同一把内核写锁，并发提交只会互相覆盖。
     * 每条结果单独落状态，一条失败不挡后面的——用户能看见"第 2 条失败了，其余 3 条成功"，
     * 而不是整批回滚后重来。
     */
    fun confirmAll(turnId: Long) {
        AiJobs.scope.launch {
            var touched = false
            var done = 0
            while (true) {
                val turn = turns.firstOrNull { it.id == turnId } ?: break
                val idx = AgentBatch.nextWaiting(turn.pendings)
                if (idx < 0) break
                val p = turn.pendings[idx]
                val r = withContext(Dispatchers.IO) {
                    AgentOps.apply(p.proposal, nodesDir, libraryRoot)
                }
                updatePending(turnId, idx) {
                    it.copy(
                        state = if (r.ok) PendingState.DONE else PendingState.FAILED,
                        result = r.note,
                    )
                }
                if (r.ok) {
                    done++
                    if (AgentOps.touchesGraph(p.proposal.op)) touched = true
                }
            }
            if (touched) onReload()
            if (done > 0) Haptics.confirm(view)
        }
    }

    /**
     * 跑一次任务：只读工具在循环里连续执行，写操作只收集成提案。
     *
     * 循环为什么写在这里而不是 `AgentLoop`：它需要协程与网络。判据在
     * [AgentLoop.stopReason] 里（纯函数、有单测），这里只负责"按判据停下来"。
     */
    fun run(task: String, planOnly: Boolean = planFirst) {
        if (task.isBlank() || busy) return
        if (!cfg.configured) {
            err = "还没配置模型 Key。设置 → 模型，填一次；Agent 和对话共用同一个。"
            return
        }
        err = null
        busy = true
        Haptics.tick(ctx)
        if (sessionId.isEmpty()) {
            sessionId = AgentSessionStore.newId()
            createdAt = System.currentTimeMillis()
        }
        val id = nextTurnId.incrementAndGet()
        // 引用在这一刻**定格**：之后用户再加/减引用，不该改这一轮发出去的内容。
        val quoted = QuoteBasket.items.toList()
        turns = turns + AgentTurn(id, "user", task, quotes = quoted)

        // S140：流式只换「怎么读」，整段收齐后仍由 AgentProtocol.parse 解析。
        // 这里只把逐帧原文搬到主线程 state 给用户看：半截 ```condense 围栏
        // 绝不能提前送进协议解析（task_plan.md:1635 的旧提醒）。
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        val thinkBuf = StringBuilder()
        val textBuf = StringBuilder()
        var lastPush = 0L
        var lastAttempt = 0
        /** 最后一帧的累计字数：整轮收齐后强制 flush，补上节流吃掉的尾部。 */
        var lastDeltaSeen: ChatDelta? = null
        /** 每轮递增：让迟到的主线程 post 旧快照失效。 */
        val liveGen = java.util.concurrent.atomic.AtomicInteger(0)
        fun clearLive() {
            thinkBuf.clear()
            textBuf.clear()
            lastAttempt = 0
            lastPush = 0L
            lastDeltaSeen = null
            liveGen.incrementAndGet()
            liveThinking = ""
            liveText = ""
            liveThinkingChars = 0
            liveTextChars = 0
            livePhase = StreamPhase.IDLE
            liveHasThinking = false
        }
        fun onStream(d: ChatDelta) {
            lastDeltaSeen = d
            if (d.attempt != lastAttempt) {
                lastAttempt = d.attempt
                thinkBuf.clear()
                textBuf.clear()
                lastPush = 0L
                // 重连后模型从头重发：UI 也要立刻清，不然会看到重复前缀。
                mainHandler.post {
                    liveThinking = ""
                    liveText = ""
                    liveThinkingChars = 0
                    liveTextChars = 0
                    liveHasThinking = false
                    livePhase = StreamPhase.IDLE
                }
            }
            val isThink = d.kind == ChatDelta.Kind.THINK
            val buf = if (isThink) thinkBuf else textBuf
            buf.append(d.chunk)
            if (buf.length > AGENT_LIVE_TAIL_CHARS) {
                buf.delete(0, buf.length - AGENT_LIVE_TAIL_CHARS)
            }
            val nowMs = System.currentTimeMillis()
            if (nowMs - lastPush >= 600) {
                lastPush = nowMs
                val th = thinkBuf.toString()
                val tx = textBuf.toString()
                val phase = if (isThink) StreamPhase.THINKING else StreamPhase.WRITING
                val hChars = d.thinkingChars
                val tChars = d.textChars
                val gen = liveGen.get()
                mainHandler.post {
                    if (gen == liveGen.get()) {
                        liveThinking = th
                        liveText = tx
                        liveThinkingChars = hChars
                        liveTextChars = tChars
                        livePhase = phase
                        liveHasThinking = hChars > 0
                    }
                }
            }
        }
        /** S140 QA：节流会吃掉最后一帧，整轮收齐后强制写最终快照。 */
        fun flushLive() {
            liveGen.incrementAndGet()
            val d = lastDeltaSeen ?: return
            liveThinking = thinkBuf.toString()
            liveText = textBuf.toString()
            liveThinkingChars = d.thinkingChars
            liveTextChars = d.textChars
            liveHasThinking = d.thinkingChars > 0
            livePhase = StreamPhase.WRITING
        }
        clearLive()

        AiJobs.scope.launch {
            try {
                val memBlock = withContext(Dispatchers.IO) { AgentMemory.promptBlock(libraryRoot) }
                // 记忆全文另读一份（promptBlock 可能被截断），给提案校验做去重用
                val knownMemory = withContext(Dispatchers.IO) { AgentMemory.read(libraryRoot) }
                val system = AgentPrompt.system(memBlock, libraryLabel) +
                    if (planOnly) "\n\n" + AgentPrompt.PLAN_ONLY else ""
                val api = ChatApi(cfg.endpoint, cfg.apiKey, cfg.model)

                // ── 上下文压缩（S121）──
                // 会话长了先压成摘要再拼 history。不压的后果不是"慢"，是用户最早说的
                // 那条约束悄悄从上下文里掉出去，后面全在错误前提下推理。
                var working = snapshot()
                if (AgentCompact.needed(working)) {
                    val input = AgentCompact.toDigest(working)
                    val dr = withContext(Dispatchers.IO) {
                        api.complete(
                            system = AgentCompact.digestSystem(),
                            user = input,
                            maxTokens = 700,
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
                    // 摘要失败不拦路：大不了这一轮上下文长一点，对话照常
                }
                // 最新的那句用户输入由 chat(user = …) 单独传，history 里不能再有一份
                val history = AgentCompact
                    .historyFor(working.copy(turns = working.turns.dropLast(1)))
                    .toMutableList()

                // 引用块拼在用户那句话**前面**（S128）：先给对象，再给指令。
                // 反过来（先指令后附对象）实测模型更容易把"它"当成上文里的别的东西。
                var pendingInput = QuoteText.withQuotes(quoted, task)
                // S139：完整用户输入（含引用块）定格一份。循环里 pendingInput 会被
                // 工具观察覆盖，但这条 user 必须常驻 history——否则模型调一次工具后，
                // 「删哪个节点」和「删除这个节点」这句指令会一起从上下文里消失。
                val firstUserInput = pendingInput
                var step = 0
                var seenChars = 0
                /** 计划模式里"只说了一句、什么都没给"的轮数。最多催两次，防死循环。 */
                var planNudge = 0
                /** 工具块格式没通过解析的轮数（S154）。同样最多催两次。 */
                var formatNudge = 0
                val steps = mutableListOf<AgentStep>()
                val pendings = mutableListOf<AgentPending>()
                // 去重表：模型会在连续几轮里反复提同一条（"上一轮没真的出块，现在补上"），
                // 累计下来屏幕上会出现三张一模一样的卡。**不能靠模型自觉**——
                // 它看不见自己上一轮已经提过什么（history 里只有正文，没有 pending 列表）。
                val seenProposals = HashSet<String>()
                var finalText = ""

                /** 成功失败都记账（S34）：失败的请求在网关那侧通常也计费了。 */
                fun logResult(res: ChatResult) {
                    UsageLog.append(
                        ctx,
                        UsageEntry(
                            ts = System.currentTimeMillis(),
                            tag = "Agent·步骤$step",
                            model = cfg.model,
                            inTok = (res as? ChatResult.Ok)?.inTokens ?: 0,
                            outTok = (res as? ChatResult.Ok)?.outTokens ?: 0,
                            ok = res is ChatResult.Ok,
                            note = task.take(24),
                        ),
                    )
                }

                while (true) {
                    step++
                    var planReady = false
                    // 每一轮重新起一条流：中间轮上一步的原文不能留到下一步。
                    clearLive()
                    var r = withContext(Dispatchers.IO) {
                        api.chat(
                            system, history.toList(), pendingInput,
                            stream = true, onDelta = { d -> onStream(d) },
                        )
                    }
                    flushLive()
                    logResult(r)
                    // 有些推理模型会把整轮预算用在"思考"上，正文一个字都没有。
                    // 对工具循环来说那是死信：不能直接当作整轮失败丢掉（用户会看到
                    // 一条错误然后什么都没发生）。关掉思考重试一次，并在输入里说清要什么。
                    if (r is ChatResult.Fail && AgentLoop.shouldRetryWithoutThinking(r.reason)) {
                        clearLive()
                        r = withContext(Dispatchers.IO) {
                            api.chat(
                                system = system,
                                history = history.toList(),
                                user = pendingInput +
                                    "\n\n（上一轮只输出了思考过程、没有正文。这一轮直接给正文或工具块，不要只思考。）",
                                thinking = false,
                                stream = true, onDelta = { d -> onStream(d) },
                            )
                        }
                        flushLive()
                        logResult(r)
                    }
                    when (r) {
                        is ChatResult.Fail -> {
                            err = r.reason
                            return@launch
                        }
                        is ChatResult.Ok -> {
                            val reply = AgentProtocol.parse(r.reply)
                            // 格式坏掉的工具块进步骤条，不糊进正文：人看不懂 JSON，
                            // 但"它想调一个工具却没调成"这件事必须留痕
                            if (reply.broken.isNotEmpty()) {
                                steps += AgentStep(
                                    name = "格式",
                                    summary = "有 ${reply.broken.size} 个工具块格式不对（已跳过）",
                                    result = reply.broken.joinToString("\n\n"),
                                )
                            }
                            if (reply.visible.isNotBlank()) {
                                if (reply.calls.isEmpty()) {
                                    // 最后一轮：这是答案
                                    finalText = reply.visible
                                } else {
                                    // 中间轮：模型常在这里"边想边说"（"我再看一眼…""撤回上一条…"）。
                                    // 全部塞进正文会变成五段独白；但也不能丢——收进步骤条，
                                    // 想复盘的人展开就看得到。
                                    steps += AgentStep(
                                        name = "思考",
                                        summary = "第 $step 轮的判断",
                                        result = reply.visible,
                                    )
                                }
                            }
                            // S139：第一轮把完整 user（含 [用户引用的对象] 块）放进 history，
                            // 且必须在 assistant 之前。之后每轮的 user 参数仍是工具观察，
                            // 但 messages 里永远留着「用户指了什么、要做什么」这一段。
                            AgentLoop.pinTurn(history, firstUserInput, reply.visible, step)
                            if (reply.calls.isEmpty()) {
                                // S154：块写了、但格式没通过解析——**不能静默收尾**。
                                // 之前直接 break：用户看到"AI 说它要读/要挪"，屏幕上却没有任何
                                // 按钮；他点「继续」也只是让模型把同样的坏块重发一遍。
                                // 把正确形状回灌，最多催两次；再不行才当答案收掉。
                                if (reply.broken.isNotEmpty() && formatNudge < 2) {
                                    formatNudge++
                                    finalText = ""
                                    pendingInput = AgentProtocol.repairHint()
                                    continue
                                }
                                // 计划模式里模型常先回一句"我先跑诊断"，然后什么工具都没调。
                                // 直接收尾会给出一份空方案；催它继续，但最多两次。
                                if (planOnly && !planReady && planNudge < 2) {
                                    planNudge++
                                    finalText = ""
                                    steps += AgentStep(
                                        name = "思考",
                                        summary = "第 $step 轮只给了说明",
                                        result = reply.visible,
                                    )
                                    pendingInput =
                                        "（计划模式）继续：把诊断工具跑完，然后给出方案正文，" +
                                            "并为每条改动配一个 propose 块。不要只回一句话。"
                                    continue
                                }
                                break
                            }

                            val obs = StringBuilder()
                            // 计划模式：一旦它把方案（正文 + propose 块）交出来了就收尾。
                            for (call in reply.calls) {
                                val read = AgentTools.runRead(call.name, call.args, nodes)
                                if (read != null) {
                                    steps += AgentStep(
                                        name = call.name,
                                        summary = AgentTools.summarize(call.name, call.args),
                                        result = read,
                                    )
                                    seenChars += read.length
                                    obs.append(AgentLoop.observe(call.name, read)).append("\n\n")
                                } else {
                                    when (
                                        val pr = AgentTools.proposal(
                                            call.name, call.args, call.why, nodes, knownMemory,
                                        )
                                    ) {
                                        is AgentTools.ProposalResult.Ok -> {
                                            val p = pr.proposal
                                            // 去重 key 用排序后的参数：JSON 里键序变了也算同一条。
                                            // 计划模式和正常模式共用一张表，避免一轮里同一改动出两张卡。
                                            val key = p.op + "\u0000" + p.title + "\u0000" +
                                                p.args.entries.sortedBy { it.key }
                                                    .joinToString { "${it.key}=${it.value}" }
                                            if (!seenProposals.add(key)) {
                                                obs.append("[这条已经记过了，不要重复提]\n\n")
                                            } else if (planOnly) {
                                                // S124：计划里的每一步都是一张**已校验**的卡，
                                                // 只是状态为 PLANNED（不可确认、不写盘）。
                                                // 之前把它塞进步骤条，用户点"执行计划"后还得等 Agent
                                                // 重新跑一轮把文字方案再翻成提案——既慢又可能翻走样。
                                                pendings += AgentPending(p, state = PendingState.PLANNED)
                                                obs.append("[计划模式] 已记为计划卡（未执行）：${p.headline}\n\n")
                                                planReady = true
                                            } else {
                                                pendings += AgentPending(p)
                                                obs.append("[已记下提案，等待用户确认] ${p.headline}\n\n")
                                            }
                                        }
                                        is AgentTools.ProposalResult.Bad -> {
                                            steps += AgentStep(
                                                name = call.name,
                                                summary = AgentTools.summarize(call.name, call.args),
                                                result = "参数无效：${pr.reason}",
                                            )
                                            obs.append("[提案无效] ${pr.reason}（请修正参数后重试，或改用别的做法）\n\n")
                                        }
                                    }
                                }
                            }
                            if (planOnly && planReady) {
                                // 这一轮的正文就是方案本身，不该被当成"中间思考"塞进步条
                                finalText = reply.visible
                                if (steps.lastOrNull()?.name == "思考") {
                                    steps.removeAt(steps.lastIndex)
                                }
                                break
                            }
                            val stop = AgentLoop.stopReason(step, reply.calls.size, seenChars)
                            if (stop != null) {
                                if (stop == AgentLoop.Stop.STEP_LIMIT || stop == AgentLoop.Stop.BUDGET) {
                                    obs.append(AgentPrompt.WRAP_UP)
                                    // 给模型最后一次说话的机会：不再执行它的工具，只要结论
                                    clearLive()
                                    val wrap = withContext(Dispatchers.IO) {
                                        api.chat(
                                            system, history.toList(),
                                            obs.toString() + "\n\n" + AgentPrompt.WRAP_UP,
                                            stream = true, onDelta = { d -> onStream(d) },
                                        )
                                    }
                                    flushLive()
                                    if (wrap is ChatResult.Ok) {
                                        val w = AgentProtocol.parse(wrap.reply)
                                        if (w.visible.isNotBlank()) finalText = w.visible
                                    }
                                }
                                break
                            }
                            pendingInput = obs.toString()
                        }
                    }
                }

                turns = turns + AgentTurn(
                    id = nextTurnId.incrementAndGet(),
                    role = "agent",
                    text = finalText.ifBlank { "（这一轮没有结论，可以再问一次或换个说法）" },
                    steps = steps,
                    pendings = pendings,
                    plan = planOnly,
                )
            } catch (e: Exception) {
                err = "Agent 出错：${e.message ?: e.javaClass.simpleName}"
            } finally {
                busy = false
                livePhase = StreamPhase.DONE
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(top = topSafeInset())) {
        // ── 顶栏 ──
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Agent", style = Ty.screen())
                Text(
                    "$libraryLabel · 能查也能改，改动逐条确认",
                    style = Ty.caption(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            ActionPill(text = "记忆", onClick = {
                memoryText = AgentMemory.read(libraryRoot)
                showMemory = true
            })
            Spacer(Modifier.width(6.dp))
            // 历史里带「新对话」：会话管理是一件事，不该在顶栏占两个位置。
            // 顶栏三个 pill 会把标题挤成一截，而标题是这一页唯一的方向感。
            ActionPill(text = "历史", onClick = {
                AiJobs.scope.launch {
                    sessions = withContext(Dispatchers.IO) { AgentSessionStore.list(libraryRoot) }
                }
                showHistory = true
            })
        }

        if (!isOnline(ctx)) {
            NoticeLine("没有网络。Agent 需要联网：工具在本机跑，但推理在远端。")
        } else if (!cfg.configured) {
            NoticeLine("还没配置模型 Key（设置 → 模型）。配一次，Agent 和对话共用。")
        }
        err?.let { NoticeLine(it, error = true) }
        // 存档失败必须说出来：对话还在屏幕上，用户以为存住了，重开却是空的
        saveErr?.let { NoticeLine(it, error = true) }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

        // ── 消息 ──
        // 「第几条用户消息」一次算好：引用标签要它，逐个 item 回扫列表是白花力气
        val userOrdinal = remember(turns) {
            val m = HashMap<Long, Int>()
            var n = 0
            turns.forEach { if (it.role == "user") m[it.id] = ++n }
            m
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (turns.isEmpty()) {
                AgentIntro(
                    onPick = { run(it) },
                    onMemory = {
                        memoryText = AgentMemory.read(libraryRoot)
                        showMemory = true
                    },
                )
            } else {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    itemsIndexed(turns, key = { _, t -> t.id }) { slot, t ->
                        AgentBubble(
                            turn = t,
                            // 引用标识用**回合序号**：它在一次会话里唯一，且在
                            // 「存盘 → 重新读回」后仍然对应同一条（顺序不变）。
                            // 不用内存 id（读回时会重编）；也不用文本哈希
                            // （这段对话里三句一模一样的「删除这个节点。」会串成一条）。
                            slot = slot,
                            // 「第几条」按用户消息编号（不含 AI 回合）：引用标签要能对上
                            // 人话里的「我第三条说的」，而不是数组下标。
                            ordinal = userOrdinal[t.id] ?: 0,
                            onConfirm = { idx -> confirm(t.id, idx) },
                            onSkip = { idx -> skip(t.id, idx) },
                            onConfirmAll = { confirmAll(t.id) },
                            onToggleQuote = { q ->
                                QuoteBasket.toggle(q)
                                Haptics.segmentTick(view)
                                // 不额外弹提示：引用条就在输入框上方，
                                // 它出现/消失本身就是回执，再说一句只会挡住输入。
                            },
                            onCopy = { text ->
                                clipboard.setText(AnnotatedString(text))
                                Haptics.confirm(view)
                            },
                            expanded = actionsFor == t.id,
                            onToggleExpand = {
                                actionsFor = if (actionsFor == t.id) null else t.id
                            },
                            onDone = { actionsFor = null },
                        )
                    }
                    if (busy) {
                        item {
                            LiveStreamCard(
                                thinking = liveThinking,
                                text = liveText,
                                thinkingChars = liveThinkingChars,
                                textChars = liveTextChars,
                                phase = livePhase,
                                hasThinking = liveHasThinking,
                            )
                        }
                    }
                }
            }
        }

        // ── 计划模式收尾条 ──
        // 放在输入区上方而不是气泡里：方案往往很长，按钮排在正文末尾时
        // 它就落在屏幕外，用户以为"没有执行入口"。
        val planTurn = turns.lastOrNull()?.takeIf { it.role == "agent" && it.plan }
        if (planTurn != null && !busy) {
            val planned = AgentBatch.countPlanned(planTurn.pendings)
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (planned > 0) "方案含 $planned 项改动 · 确认后才写盘"
                    else "以上是方案，还没动任何东西",
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                ActionPill(
                    text = if (planned > 0) "解冻方案（$planned 项）" else "按这个计划执行",
                    tone = PillTone.PRIMARY,
                    onClick = {
                        planFirst = false
                        if (planned > 0) {
                            // S124：方案里的每一步在生成时就已经校验过参数、算过影响面。
                            // 直接解冻成可确认的卡——不必再花一轮模型调用把文字翻回提案（会翻走样）。
                            updateTurn(planTurn.id) { t ->
                                t.copy(pendings = AgentBatch.unfreeze(t.pendings), plan = false)
                            }
                        } else {
                            // 模型没给 propose 块的旧路径：让它重新跑一轮把方案落成提案
                            run(
                                "按上面的计划执行。动手前先用一句话复述要做什么，" +
                                    "然后逐步执行；有提案仍然逐条给我确认。",
                                planOnly = false,
                            )
                        }
                    },
                )
            }
        }

        // ── 引用条（S128）──
        // 放在输入框**正上方**：它和"这句话指的是什么"是同一个动作的两半。
        // 收到抽屉里就等于让人先把对象放进去、再回来输入——那一步必然被忘掉。
        QuoteTray(
            items = QuoteBasket.items,
            onRemove = { q -> QuoteBasket.remove(q.key) },
            onClear = { QuoteBasket.clear() },
        )

        // ── 输入（S136）──
        //
        // 一条基线，三个圆角件：新对话（＋）/ 输入框 / 发送（↑）。
        // 不放第四件：方案折叠到「长按发送」，开启时才在输入框上方出现一行提示。
        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
            Hairline(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            if (planFirst) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "先出方案 · 只给计划，不动手",
                        style = Ty.caption(),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        "关闭",
                        style = Ty.caption(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .clickable { planFirst = false }
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                // 新对话：高频动作，占常驻位，但用**纯文字**而不是胶囊——
                // 三个同色块并排会没有主次，而且文字胶囊比文字本身多占 20dp，
                // 正好把输入框挤到占位文案被截断（真机验收时看到的）。
                // 不用「＋」图标：聊天输入区里的 ＋ 惯例是附件，误触代价是清空当前会话。
                Box(
                    Modifier
                        .height(48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { newSession() }
                        .padding(horizontal = 8.dp)
                        .semantics { contentDescription = "新对话" },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "新对话",
                        style = Ty.caption(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = 14.dp, vertical = 13.dp),
                ) {
                    if (draft.isEmpty()) {
                        Text(
                            "问它一件事，或让它改图…",
                            style = Ty.caption(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        textStyle = Ty.row().copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.width(8.dp))
                val canSend = !busy && draft.isNotBlank()
                Box(
                    Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(
                            if (canSend) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant
                        )
                        .combinedClickable(
                            // 长按始终可用：输入为空时也能切方案模式，不被禁用态挡住
                            onClick = {
                                if (canSend) {
                                    val t = draft.trim()
                                    draft = ""
                                    actionsFor = null
                                    run(t)
                                }
                            },
                            onLongClick = { planFirst = !planFirst },
                        )
                        .semantics { contentDescription = "发送。长按切换先出方案" },
                    contentAlignment = Alignment.Center,
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        ArrowUpGlyph(
                            color = if (canSend) MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                        )
                    }
                }
            }
        }
    }
}

/* 输入区图形（S136）：不引入图标库，线条图形与全系统的手绘风格一致。 */

@Composable
private fun ArrowUpGlyph(color: Color, size: Dp = 18.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = 1.9.dp.toPx()
        drawLine(color, Offset(w * 0.5f, h * 0.92f), Offset(w * 0.5f, h * 0.12f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.5f, h * 0.12f), Offset(w * 0.2f, h * 0.42f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.5f, h * 0.12f), Offset(w * 0.8f, h * 0.42f), sw, StrokeCap.Round)
    }
}

/* ────────────────── 状态模型 ────────────────── */

/**
 * 只在这一个进程里用来给 LazyColumn 排 key。消息本体（[AgentTurn]）在 chat/AgentSession.kt，
 * 因为要落盘——它是"两个会话文件之间"的差别，不是界面状态。
 */
private val nextTurnId = AtomicLong(1)

/* ────────────────── 组件 ────────────────── */

@Composable
private fun AgentBubble(
    turn: AgentTurn,
    /** 这一轮在会话里的序号：引用标识的一部分（见调用处注释） */
    slot: Int,
    /** 第几条用户消息（只对 role=user 有意义，给「引用」的标签用） */
    ordinal: Int,
    onConfirm: (Int) -> Unit,
    onSkip: (Int) -> Unit,
    onConfirmAll: () -> Unit,
    onToggleQuote: (Quote) -> Unit,
    onCopy: (String) -> Unit,
    /** S138：这一条的操作条是否展开。状态提到列表层，同时只许开一条。 */
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onDone: () -> Unit,
) {
    // 单击展开、长按选字。用 **indication = null** 的纯 clickable：不带涟漪，
    // 也不注册 onLongClick——长按要完整留给内层 SelectionContainer。
    val tap = Modifier.clickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null,
        onClick = onToggleExpand,
    )
    if (turn.role == "user") {
        Column(
            Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // 引用过的对象留在气泡上方（S128）：事后回看时，
            // 「改好了」这一句必须能对上"改的是哪一条"，否则整段对话不可核对。
            // S137：这些芯片本身就**可以再点一次**——同一句话要再问一遍时，
            // 不必回原来的页面重新长按找那一条。
            if (turn.quotes.isNotEmpty()) {
                QuoteChips(
                    quotes = turn.quotes,
                    alignEnd = true,
                    onToggle = onToggleQuote,
                )
            }
            Box(tap) {
                SelectionContainer {
                    Text(
                        turn.text,
                        style = Ty.row(),
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier
                            .widthIn(max = 300.dp)
                            .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(14.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
            if (expanded) {
                BubbleActions(
                    quoted = QuoteBasket.has(Quotes.message("", turn.text, "t$slot").key),
                    onQuote = {
                        onToggleQuote(Quotes.message("第 $ordinal 条", turn.text, "t$slot"))
                        onDone()
                    },
                    onCopy = { onCopy(turn.text); onDone() },
                    onDismiss = onDone,
                )
            }
        }
        return
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (turn.steps.isNotEmpty()) StepStrip(turn.steps)
        // S137：AI 的回答必须能选中——要拿它去核对、去粘到别处、去当下一轮的引用原文。
        // 单独包一层（而不是整列）：下面的提案卡里全是按钮，选中手势会和它们打架。
        if (turn.text.isNotBlank()) {
            Box(tap) {
                SelectionContainer {
                    Text(turn.text, style = Ty.body())
                }
            }
            if (expanded) {
                BubbleActions(
                    // 「引用 AI 的回答」= 把这个回合的结论指给下一轮，比复述省事
                    quoted = QuoteBasket.has(Quotes.message("", turn.text, "a$slot").key),
                    onQuote = {
                        onToggleQuote(Quotes.message("AI 的回答", turn.text, "a$slot"))
                        onDone()
                    },
                    onCopy = { onCopy(turn.text); onDone() },
                    onDismiss = onDone,
                )
            }
        }
        // 批量执行：一轮 3~4 条同类改动时，逐条点是纯粹的机械劳动。
        // 但它是"一次性放开 N 道确认门"，所以必须两下确认，且按钮上写清数量。
        val waiting = turn.pendings.count { it.state == PendingState.WAITING }
        if (waiting >= 2) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "$waiting 项待确认",
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                ConfirmAction(
                    label = "全部执行",
                    confirmLabel = "确认执行 $waiting 项",
                    onConfirm = onConfirmAll,
                )
            }
        }
        turn.pendings.forEachIndexed { i, p ->
            PendingCard(p, onConfirm = { onConfirm(i) }, onSkip = { onSkip(i) })
        }
        // 计划轮的「执行」入口不在这里：方案往往很长，按钮排在正文末尾就落到屏幕外了。
        // 它固定在输入区上方那条，见 AgentScreen 里的 planTurn。
    }
}

/**
 * 点气泡后**临时浮出**的一行操作（S138）。
 *
 * S137 把「引用 / 复制」常驻在每条消息下面，九条消息就是九行重复注脚——
 * 界面被低频动作占满了。现在静止时零操作行：单击气泡展开一条，用完即收。
 *
 * 手势分工：父层 `clickable`（只有 onClick、无涟漪）接单击；内层
 * `SelectionContainer` 接长按选字。长按不被父层消费，选字照常工作。
 *
 * 样式上和常驻注脚相反：既然只出现一次、且是主动呼出的，就给它一块浅底和一枚
 * 明确的「收起」，让人知道这是临时菜单，不是消息的一部分。
 */
@Composable
private fun BubbleActions(
    quoted: Boolean,
    onQuote: () -> Unit,
    onCopy: () -> Unit,
    onDismiss: () -> Unit,
) {
    Row(
        Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.75f))
            .padding(horizontal = 10.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (quoted) "取消引用" else "引用",
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
            color = if (quoted) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable(onClick = onQuote)
                .padding(horizontal = 6.dp, vertical = 8.dp),
        )
        Text(
            "复制",
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable(onClick = onCopy)
                .padding(horizontal = 6.dp, vertical = 8.dp),
        )
        Text(
            "收起",
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable(onClick = onDismiss)
                .padding(horizontal = 6.dp, vertical = 8.dp),
        )
    }
}

/**
 * 一条消息引用过的对象（S128 留下的展示，S137 打开「再点一次」）。
 *
 * 超过 3 条折起：引用一多，气泡上方的芯片会抢走正文的位置感；
 * 但「+N」本身就是展开开关，不另设按钮。
 */
@Composable
private fun QuoteChips(
    quotes: List<Quote>,
    alignEnd: Boolean,
    onToggle: (Quote) -> Unit,
) {
    var expanded by remember(quotes) { mutableStateOf(false) }
    val shown = if (expanded) quotes else quotes.take(3)
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (alignEnd) Arrangement.End else Arrangement.Start,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        shown.forEach { q ->
            val on = QuoteBasket.has(q.key)
            Box(
                Modifier
                    .padding(end = 4.dp)
                    .pillSurface(
                        if (on) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceVariant
                    )
                    .clickable { onToggle(q) }
                    .padding(horizontal = 7.dp, vertical = 3.dp),
            ) {
                Text(
                    "${QuoteKind.label(q.kind)} · ${q.label.ifBlank { q.node }}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (on) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 180.dp),
                )
            }
        }
        if (quotes.size > 3) {
            Text(
                if (expanded) "收起" else "+${quotes.size - 3}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 4.dp, vertical = 3.dp),
            )
        }
    }
}

/** 步骤条：一行摘要，展开看每一步的输入与结果。 */
@Composable
private fun StepStrip(steps: List<AgentStep>) {
    var open by remember(steps.size) { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f), Rd.inner)
            .clickable { open = !open }
            .padding(horizontal = 10.dp, vertical = 7.dp),
    ) {
        Text(
            "工具 ${steps.size} 次 · ${if (open) "收起" else "展开看过程"}",
            style = Ty.caption(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (open) {
            Spacer(Modifier.height(6.dp))
            steps.forEach { s ->
                Text(
                    "· ${s.summary}",
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    s.result.lineSequence().take(6).joinToString("\n"),
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 8.dp, bottom = 6.dp),
                )
            }
        }
    }
}

/** 提案卡：改什么 / 为什么 / 影响，逐条确认。 */
@Composable
private fun PendingCard(p: AgentPending, onConfirm: () -> Unit, onSkip: () -> Unit) {
    val done = p.state != PendingState.WAITING
    Column(
        Modifier
            .fillMaxWidth()
            .background(
                if (p.state == PendingState.FAILED) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f)
                else MaterialTheme.colorScheme.surfaceVariant,
                Rd.card,
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            p.proposal.headline,
            style = Ty.row(),
            fontWeight = FontWeight.Medium,
        )
        if (p.proposal.why.isNotBlank()) {
            Text("为什么：" + p.proposal.why, style = Ty.caption())
        }
        Text(p.proposal.detail, style = Ty.caption(), color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (done) {
            Text(
                when (p.state) {
                    PendingState.PLANNED -> "计划中 · 解冻方案后可确认"
                    PendingState.DONE -> "✓ ${p.result}"
                    PendingState.SKIPPED -> "已跳过"
                    PendingState.FAILED -> "✗ ${p.result}"
                    else -> ""
                },
                style = Ty.caption(),
                color = when (p.state) {
                    PendingState.FAILED -> MaterialTheme.colorScheme.error
                    PendingState.PLANNED -> MaterialTheme.colorScheme.onSurfaceVariant
                    else -> MaterialTheme.colorScheme.primary
                },
            )
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionPill(text = "确认执行", tone = PillTone.PRIMARY, onClick = onConfirm)
                ActionPill(text = "跳过", onClick = onSkip)
            }
        }
    }
}

@Composable
private fun AgentIntro(onPick: (String) -> Unit, onMemory: () -> Unit) {
    val samples = listOf(
        "给这个库做一次结构体检，先说结论" to "graph.lint",
        "找出内容重复的节点，按可疑程度排序，别急着改" to "redundancy",
        "检查父子节点有没有内容重复，该收的收" to "overlap",
    )
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Spacer(Modifier.height(18.dp))
        Text("它能替你管这张图", style = Ty.section())
        Text(
            "查结构、找重复、读某个节点、提出改名与关系调整。所有改动都要你逐条确认，" +
                "确认前它碰不到磁盘。",
            style = Ty.body(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        Text("试试", style = Ty.caption(), color = MaterialTheme.colorScheme.primary)
        samples.forEach { (label, _) ->
            Text(
                label,
                style = Ty.row(),
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant, Rd.inner)
                    .clickable { onPick(label) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "它记得这个库的约定（在右上角「记忆」里，你能改也能删）。",
            style = Ty.caption(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // 引用给 AI 的发现入口（S128）。这句话必须在这里说一次：
        // 功能长在别的页面的长按上，不主动讲，用户永远不知道「把它改成…」到底在改哪个它。
        Spacer(Modifier.height(10.dp))
        Text(
            "想让它改某一条？在复习页、脑图节点抽屉里长按那一条 →「引用给 AI」。" +
                "引用过的会显示「已引用」，再点一下就能取消。",
            style = Ty.caption(),
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

/** S140：只留最近一段原文。工具协议块本身可能很长，不把整轮输出搬进 Compose state。 */
private const val AGENT_LIVE_TAIL_CHARS = 1_200

/**
 * 运行时的「模型实时数据流」（S140）：替代原来那句静态的「Agent 在想…」。
 *
 * 两块都是**已经收到的原文**：思考链路来自 reasoning 帧，输出文本来自 content 帧。
 * 网关不给思考帧时明说没给，不拿正文冒充思考，也不编一句「正在分析」。
 * 半截的工具协议在输出块里原样可见，但只有整段收齐才会被解析执行。
 */
@Composable
private fun LiveStreamCard(
    thinking: String,
    text: String,
    thinkingChars: Int,
    textChars: Int,
    phase: StreamPhase,
    hasThinking: Boolean,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 6.dp)
            .background(
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                RoundedCornerShape(10.dp),
            )
            .padding(12.dp),
    ) {
        Text("模型实时数据流 · ${phase.label}", style = Ty.body(), fontWeight = FontWeight.Medium)
        Text(
            "思考 $thinkingChars 字 / 输出 $textChars 字",
            style = Ty.caption(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // S142：一帧都还没收到时不能断言「网关没给思考帧」——那是在替还不知道的事下结论。
        // 只有确实收到过帧、且其中没有思考帧，才如实说明。
        val anyFrame = thinkingChars + textChars > 0
        if (!hasThinking && anyFrame) {
            Text(
                "这个网关这次没返回思考帧；下面是模型的原始输出（含工具协议），收齐后才解析。",
                style = Ty.caption(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        } else if (!anyFrame) {
            Text(
                "还没收到第一帧；模型开始返回后，思考链路与输出文本会分别出现在这里。",
                style = Ty.caption(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        if (thinking.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text("思考链路（最近一段）", style = Ty.caption(), fontWeight = FontWeight.Medium)
            LiveScroll(thinking)
        }
        if (text.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text("输出文本（最近一段）", style = Ty.caption(), fontWeight = FontWeight.Medium)
            LiveScroll(text)
        }
    }
}

/** 流式文本贴底、可选中：与提取面板的 LiveBlock 同一套语义。 */
@Composable
private fun LiveScroll(text: String) {
    val scroll = rememberScrollState()
    LaunchedEffect(text) { scroll.scrollTo(scroll.maxValue) }
    SelectionContainer {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                lineHeight = 16.sp,
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 150.dp)
                .verticalScroll(scroll)
                .padding(8.dp),
        )
    }
}

@Composable
private fun NoticeLine(text: String, error: Boolean = false) {
    Text(
        text,
        style = Ty.caption(),
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .background(
                if (error) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f)
                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
            )
            .padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

/**
 * 会话历史（S121）。
 *
 * 只有一个动作是新的：**打开**。其余（新建、删除）都是这个列表的附属动作。
 * 不做重命名：标题取首条用户消息，改标题的收益远低于"多一步、还要想叫啥"。
 */
@Composable
private fun AgentHistorySheet(
    sessions: List<AgentSessionFile>,
    currentId: String,
    planFirst: Boolean,
    onTogglePlan: (Boolean) -> Unit,
    onNew: () -> Unit,
    onOpen: (AgentSessionFile) -> Unit,
    onDelete: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    // 跨会话检索（S125）：搜的是标题 + 正文 + 工具结果，不是只搜标题。
    // 用户往往只记得"那次它扫出了重复"，不记得给会话起了什么名。
    var query by remember { mutableStateOf("") }
    var editingId by remember { mutableStateOf<String?>(null) }
    var editText by remember { mutableStateOf("") }
    val shown = remember(sessions, query) {
        val q = query.trim()
        if (q.isEmpty()) sessions
        else sessions.filter { AgentSessionStore.searchText(it).contains(q, ignoreCase = true) }
    }

    CondenseSheet(
        title = "会话",
        subtitle = "跟着这个库走；换库就换一批（存在 agent/sessions/）",
        onDismiss = onDismiss,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 420.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(Sp.sm),
        ) {
            ActionPill(text = "＋ 新对话", tone = PillTone.PRIMARY, onClick = onNew)
            // 方案模式的可发现入口（S136）：输入区保持干净，开关放这里。
            // 长按发送是快捷方式，但长按不可发现，得有这个明面入口。
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "输入模式",
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.weight(1f))
                ActionPill(
                    text = if (planFirst) "先出方案 · 已开启" else "先出方案",
                    tone = if (planFirst) PillTone.PRIMARY else PillTone.NORMAL,
                    onClick = { onTogglePlan(!planFirst) },
                )
            }
            if (sessions.isNotEmpty()) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("搜标题 / 正文 / 工具轨迹", style = Ty.caption()) },
                    singleLine = true,
                    textStyle = Ty.row(),
                )
            }
            if (shown.isEmpty()) {
                Text(
                    if (sessions.isEmpty()) "还没有存下来的会话。直接问它一件事，这一轮结束就会存下来。"
                    else "没有命中「$query」的会话。",
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                return@Column
            }
            shown.forEach { s ->
                val current = s.id == currentId
                if (editingId == s.id) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant, Rd.inner)
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(Sp.sm),
                    ) {
                        OutlinedTextField(
                            value = editText,
                            onValueChange = { editText = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            textStyle = Ty.row(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(Sp.sm)) {
                            ActionPill("保存", tone = PillTone.PRIMARY, onClick = {
                                onRename(s.id, editText)
                                editingId = null
                            })
                            ActionPill("取消", onClick = { editingId = null })
                        }
                    }
                    return@forEach
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(
                            if (current) MaterialTheme.colorScheme.surfaceVariant
                            else MaterialTheme.colorScheme.surface,
                            Rd.inner,
                        )
                        .clickable { onOpen(s) }
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            (if (current) "· " else "") + s.title,
                            style = Ty.row(),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        // 轨迹回放（S123）：会话里存了每一步工具调用，历史列表先把它报出来，
                        // 用户点进去展开步骤条就能复盘"它当时到底看了什么"
                        val toolSteps = s.turns.sumOf { t ->
                            t.steps.count { it.name != "思考" && it.name != "格式" }
                        }
                        Text(
                            AgentSessionStore.humanTime(s.updatedAt) + " · ${s.turns.size} 条" +
                                (if (toolSteps > 0) " · ${toolSteps} 次工具" else "") +
                                (if (s.summary.isNotBlank()) " · 已压缩" else ""),
                            style = Ty.caption(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        "改名",
                        style = Ty.caption(),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clickable {
                                editingId = s.id
                                editText = s.title
                            }
                            .padding(4.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    // 删除用两下确认：会话是用户和 Agent 的对话记录，删了没有回收站
                    ConfirmAction(
                        label = "删除",
                        confirmLabel = "确认删",
                        onConfirm = { onDelete(s.id) },
                    )
                }
            }
        }
    }
}

/** 记忆抽屉：能看、能改、能清空。记忆是用户的资产，不是模型的私有状态。 */
@Composable
private fun AgentMemorySheet(root: File, onDismiss: () -> Unit, onChanged: (String) -> Unit) {
    var text by remember { mutableStateOf(AgentMemory.read(root)) }
    var note by remember { mutableStateOf<String?>(null) }
    CondenseSheet(
        title = "Agent 记忆",
        subtitle = "这个库的约定与术语，每次对话都会带上（存在 agent/memory.md）",
        onDismiss = onDismiss,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 420.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp),
                textStyle = Ty.caption(),
                placeholder = {
                    Text(
                        "## 这个库的约定\n- 父子粒度：清单留在子节点，父节点只留一句概括",
                        style = Ty.caption(),
                    )
                },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionPill("保存", tone = PillTone.PRIMARY, onClick = {
                    note = if (AgentMemory.write(root, text)) "已保存" else "保存失败（目录不可写？）"
                    onChanged(text)
                })
                ActionPill("清空", onClick = {
                    AgentMemory.clear(root)
                    text = ""
                    onChanged("")
                    note = "已清空"
                })
            }
            note?.let { Text(it, style = Ty.caption(), color = MaterialTheme.colorScheme.primary) }
            Text(
                "只记「跨会话仍然成立」的事：约定、术语、裁决。节点数这类会过期的东西不该写进来。",
                style = Ty.caption(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
