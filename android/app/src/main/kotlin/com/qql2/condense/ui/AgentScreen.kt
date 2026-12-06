package com.qql2.condense.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qql2.condense.chat.AgentCompact
import com.qql2.condense.chat.AgentLoop
import com.qql2.condense.chat.AgentMemory
import com.qql2.condense.chat.AgentOps
import com.qql2.condense.chat.AgentRunner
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
    /** 「对话」Tab 里点某段节点记录 → 去脑图看那个节点（S173）。默认什么都不做。 */
    onOpenNodeChat: (String) -> Unit = {},
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val clipboard = LocalClipboardManager.current
    var turns by remember { mutableStateOf(listOf<AgentTurn>()) }
    var draft by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    // S140/S155：当前这一轮的实时数据流。只存尾部窗口 + 累计字数，不进会话文件、不落盘。
    // 缓冲与节流在 ChatKit 里，节点对话共用同一份（否则两处手感会各走各的）。
    val stream = rememberChatStream()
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

    // ── 两个 Tab（S173）──
    // 0 = 任务（现在这一轮作业），1 = 对话（所有说过的话，含节点里的）。
    // 用 Tab 而不是再加一枚「历史」药丸：历史与会话列表是同一件事，
    // 原来它藏在抽屉里，节点里的对话则根本没有入口。
    var chatTab by remember { mutableStateOf(0) }
    var nodeSessions by remember { mutableStateOf(listOf<AgentSessionFile>()) }
    /** 从「节点里的对话」点进来的那一段：只读回放，不接管当前会话。 */
    var transcript by remember { mutableStateOf<AgentSessionFile?>(null) }

    /** 多选导出（S173）：跟着会话重置——换了会话还勾着上一段的消息 id 就会串。 */
    val selection = rememberChatSelection(sessionId)
    /** 正在「选字」的那一条：显式开关，长按才还给系统选择器（见 ChatExport 的注释）。 */
    var selectTextId by remember(sessionId) { mutableStateOf<Long?>(null) }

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
        turns = s.turns.map { t -> t.copy(id = AgentRunner.newTurnId()) }
    }

    /**
     * 对话 Tab（S173）：进来才读节点会话。
     *
     * 不在启动时读：几百个节点里可能存着几十份会话，App 一开就扫盘是在为
     * 「用户可能永远不点的那一页」付启动成本。切回任务 Tab 也不清空——
     * 再来一次时列表先有内容、再有刷新，不会闪一下白屏。
     */
    LaunchedEffect(chatTab, libraryRoot) {
        if (chatTab == 1) {
            // 顺手刷新全局会话：用户在任务里聊完再切过来，列表必须是新的，
            // 而不是"下次打开历史才更新"。
            val loaded = withContext(Dispatchers.IO) {
                AgentSessionStore.list(libraryRoot) to AgentSessionStore.listNodeSessions(libraryRoot)
            }
            sessions = loaded.first
            nodeSessions = loaded.second
        }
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
        turns = s.turns.map { t -> t.copy(id = AgentRunner.newTurnId()) }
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

    // 节点对话的回放（S173）：只读，不接管当前会话——用户点开一段旧记录，
    // 不该把正在说的这件事顶掉。
    transcript?.let { s ->
        NodeTranscriptSheet(
            session = s,
            onDismiss = { transcript = null },
            onOpenNode = { title ->
                transcript = null
                onOpenNodeChat(title)
            },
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
        // 引用在这一刻**定格**：之后用户再加/减引用，不该改这一轮发出去的内容
        val quoted = QuoteBasket.items.toList()
        turns = turns + AgentTurn(AgentRunner.newTurnId(), "user", task, quotes = quoted)
        val req = AgentRunner.RunRequest(
            cfg = cfg,
            libraryRoot = libraryRoot,
            libraryLabel = libraryLabel,
            task = task,
            turns = turns,
            quotes = quoted,
            planOnly = planOnly,
            summary = summary,
            summarized = summarized,
            nodes = nodes,
        )
        AiJobs.scope.launch {
            // 循环已抽到 AgentRunner（S168）：节点里的对话跑的是同一份。
            // 这里只做「把引擎吐出来的东西接到界面状态上」。
            val sink = object : AgentRunner.RunSink {
                override fun onResetStream() = stream.reset()
                override fun onDelta(delta: ChatDelta) = stream.onDelta(delta)
                // 步骤与提案最终都装在 result.turn 里一次性上屏——
                // 与抽引擎之前的行为一模一样（当时也是先攒后放）。
                override fun onStep(step: AgentStep) = Unit
                override fun onPending(pending: AgentPending) = Unit
                override fun onUsage(tag: String, res: ChatResult) {
                    UsageLog.append(
                        ctx,
                        UsageEntry(
                            ts = System.currentTimeMillis(),
                            tag = tag,
                            model = cfg.model,
                            inTok = (res as? ChatResult.Ok)?.inTokens ?: 0,
                            outTok = (res as? ChatResult.Ok)?.outTokens ?: 0,
                            ok = res is ChatResult.Ok,
                            note = task.take(24),
                        ),
                    )
                }
            }
            try {
                val out = AgentRunner.run(req, sink)
                summary = out.summary
                summarized = out.summarized
                out.error?.let { err = it }
                if (out.error == null) turns = turns + out.turn
            } finally {
                busy = false
            }
        }
    }

    /**
     * 导出勾选的那几条（S173）。
     *
     * 走系统分享面板而不是直接落盘：Android 11 起往公共目录写 `.md` 要么绕 MediaStore
     * （没有合适的 collection），要么要整机存储权限。分享面板让用户自己决定存哪儿。
     */
    fun exportSelected() {
        val picked = turns.filter { it.id in selection.selected }
        if (picked.isEmpty()) return
        val title = sessionTitle.ifBlank { AgentSessionStore.titleOf(turns) }
        ChatExport.share(
            ctx,
            ChatExport.fileName(title),
            ChatExport.markdown(title, "Agent 会话", picked),
        ).fold(
            onSuccess = {
                selection.exit()
                actionsFor = null
            },
            onFailure = { err = "导出失败：${it.message ?: it.javaClass.simpleName}" },
        )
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
                    // 副标题只留库名。「能查也能改，改动逐条确认」是 Agent 的自我宣传——
                    // 确认这道门由提案卡本身把守，写在标题里是同一信息说两遍。
                    if (chatTab == 0) libraryLabel else "所有对话，含节点里的",
                    style = Ty.caption(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // 记忆/历史是「任务」这一侧的入口：对话 Tab 里它们本身就是内容，
            // 再并排三枚药丸会把标题挤成一截，而且点进去会看到同一个列表两次。
            if (chatTab == 0) {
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
            } else {
                ActionPill(text = "新对话", tone = PillTone.PRIMARY, onClick = {
                    newSession()
                    chatTab = 0
                })
            }
        }

        // ── 任务 / 对话 ──
        // 两档是两种**看同一份数据的方式**：任务 = 接着上次那件事说下去，
        // 对话 = 回头翻所有说过的话（包括散在节点里的那些）。
        val tabLabels = listOf("任务", "对话")
        SingleChoiceSegmentedButtonRow(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
        ) {
            tabLabels.forEachIndexed { i, label ->
                SegmentedButton(
                    selected = chatTab == i,
                    onClick = { chatTab = i },
                    shape = SegmentedButtonDefaults.itemShape(i, tabLabels.size),
                ) { Text(label, style = MaterialTheme.typography.labelLarge) }
            }
        }

        // ── 对话 Tab：只读的一页 ──
        // 提前返回而不是把下面整段包进 if：任务那一侧有二十几个变量、七个区块，
        // 包一层会让缩进把 diff 糊成整页；这里只关心「显示另一个东西」这一件事。
        if (chatTab == 1) {
            ConversationTab(
                sessions = sessions,
                nodeSessions = nodeSessions,
                currentId = sessionId,
                onNew = { newSession(); chatTab = 0 },
                onOpenSession = { s ->
                    openSession(s)
                    chatTab = 0
                },
                onOpenNode = { s -> transcript = s },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
            return@Column
        }

        if (!isOnline(ctx)) {
            NoticeLine("没有网络。Agent 需要联网：工具在本机跑，但推理在远端。")
        } else if (!cfg.configured) {
            NoticeLine("还没配置模型 Key（设置 → 模型）。配一次，Agent 和对话共用。")
        }
        err?.let { NoticeLine(it, error = true) }
        // 存档失败必须说出来：对话还在屏幕上，用户以为存住了，重开却是空的
        saveErr?.let { NoticeLine(it, error = true) }

        // 顶栏与消息区之间的分隔线：M3 HorizontalDivider（1dp + outlineVariant 实色），
        // 原来是 outlineVariant 叠 40% 半透明——静态分层走角色，不走 alpha
        Hairline()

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
                    contentPadding = PaddingValues(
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
                            // ── 多选导出（S173）──
                            // 长按进多选；多选态下单击 = 勾选/取消，不再展开操作条。
                            selectionActive = selection.active,
                            selected = t.id in selection.selected,
                            onLongPress = { actionsFor = null; selection.start(t.id) },
                            onToggleSelect = { selection.toggle(t.id) },
                            // 「选字」是显式开关：那一条才挂 SelectionContainer，长按还给系统
                            selectText = selectTextId == t.id,
                            onSelectText = {
                                selectTextId = if (selectTextId == t.id) null else t.id
                            },
                        )
                    }
                    if (busy) {
                        item { LiveStreamCard(stream.state) }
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
                    // 计划模式收尾条是一条「条状物」：走容器角色 Surface2.bar()（surfaceContainer 实色），
                    // 原来是 surfaceVariant 叠 60% 半透明——半透明叠在消息上，动态取色一换层次就乱
                    .background(Surface2.bar())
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

        // ── 多选导出条（S173）──
        // 贴着输入区：多选时不打字，这一条正好占那块位置；跟着列表滚会滑出屏幕。
        if (selection.active) {
            Column(Modifier.fillMaxWidth().background(Surface2.bar())) {
                Hairline()
                ChatSelectionBar(
                    selection = selection,
                    allIds = turns.map { it.id },
                    onExport = { exportSelected() },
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
        // 输入区是一条「条状物」：走容器角色 Surface2.bar()（surfaceContainer 实色），
        // 原来是直接铺 surface——它和上面的消息区是两层，容器角色由主题保证对比度
        Column(Modifier.fillMaxWidth().background(Surface2.bar())) {
            Hairline()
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
                    // 「关闭」是动作：M3 TextButton（48dp 最小点击目标 + 状态层），
                    // 原来是一行 Text + clickable，命中区只有字那么宽
                    TextButton(
                        onClick = { planFirst = false },
                        shape = Rd.pill,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            "关闭",
                            style = Ty.caption(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            ChatComposer(
                value = draft,
                onValueChange = { draft = it },
                onSend = {
                    val t = draft.trim()
                    draft = ""
                    actionsFor = null
                    run(t)
                },
                busy = busy,
                placeholder = "问它一件事，或让它改图…",
                onLongSend = { planFirst = !planFirst },
                sendDesc = "发送。长按切换先出方案",
                leading = {
                    // 新对话：高频动作，占常驻位，但用**纯文字**而不是胶囊——
                    // 三个同色块并排会没有主次，而且文字胶囊比文字本身多占 20dp，
                    // 正好把输入框挤到占位文案被截断（真机验收时看到的）。
                    // 不用「＋」图标：聊天输入区里的 ＋ 惯例是附件，误触代价是清空当前会话。
                    //
                    // M3 重构：自绘 Box + clickable → M3 TextButton（48dp 命中区、role、状态层由规范给）。
                    // 仍是纯文字、48dp 高、左右各 8dp（contentPadding 显式给，不吃 Button 的默认内边距，
                    // 否则又把输入框挤窄）；字色不再叠 85% 半透明——Ty.caption() 已经捆好 onSurfaceVariant。
                    TextButton(
                        onClick = { newSession() },
                        shape = Rd.inner,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        modifier = Modifier
                            .height(48.dp)
                            .semantics { contentDescription = "新对话" },
                    ) {
                        Text(
                            "新对话",
                            style = Ty.caption(),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                },
            )
        }
    }
}

/* ────────────────── 状态模型 ────────────────── */

/**
 * 只在这一个进程里用来给 LazyColumn 排 key。消息本体（[AgentTurn]）在 chat/AgentSession.kt，
 * 因为要落盘——它是"两个会话文件之间"的差别，不是界面状态。
 */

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
    // ── 多选导出（S173）──
    selectionActive: Boolean = false,
    selected: Boolean = false,
    onLongPress: () -> Unit = {},
    onToggleSelect: () -> Unit = {},
    /** 这一条是否处于「选字」模式：只有这时才把长按还给系统选择器。 */
    selectText: Boolean = false,
    onSelectText: () -> Unit = {},
) {
    // 单击展开、长按进入多选（S173）。
    //
    // 长按原来完整留给 `SelectionContainer`（选一句话）。多选必须占这个手势，
    // 所以选字改成显式开关：点「⋯」→「选字」，那一条才挂选择器，长按才选中文字。
    // 两条路各有一个明确入口，比"长按看运气"可靠。
    val tap = Modifier.combinedClickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null,
        onClick = { if (selectionActive) onToggleSelect() else onToggleExpand() },
        onLongClick = { if (selectionActive) onToggleSelect() else onLongPress() },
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
            val bubbleText: @Composable () -> Unit = {
                Text(
                    turn.text,
                    style = Ty.row(),
                    color = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                // 多选态下勾选框放在气泡**外侧**：气泡是右对齐的，放在左侧不会把
                // 气泡的右边缘推离屏边，手指扫下来勾选的位置也一直是一条竖线。
                if (selectionActive) SelectionSlot(selected, onToggleSelect)
                Box(tap) {
                    // 气泡 = M3 Surface：圆角走 Rd.inner（M3 medium），底色/字色走 primary + onPrimary，
                    // 原来是 background(primary, RoundedCornerShape(14.dp)) + 手写 onPrimary
                    Surface(
                        modifier = Modifier.widthIn(max = 300.dp),
                        shape = Rd.inner,
                        color = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ) {
                        if (selectText) SelectionContainer { bubbleText() } else bubbleText()
                    }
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
                    selectText = selectText,
                    onSelectText = onSelectText,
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (selectionActive) SelectionSlot(selected, onToggleSelect)
                Box(tap) {
                    if (selectText) {
                        SelectionContainer { Text(turn.text, style = Ty.body()) }
                    } else {
                        Text(turn.text, style = Ty.body())
                    }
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
                    selectText = selectText,
                    onSelectText = onSelectText,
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
    selectText: Boolean = false,
    onSelectText: () -> Unit = {},
) {
    Row(
        Modifier
            .clip(Rd.small)
            // 临时操作条浮在内容之上：走浮层角色 Surface2.raised()（surfaceContainerHighest 实色），
            // 原来是 surfaceVariant 叠 75% 半透明——半透明叠在消息上，动态取色一换层次就乱
            .background(Surface2.raised())
            .padding(horizontal = 10.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 三个动作都是 M3 TextButton：原来 Text + clickable 的命中区只有字那么高，
        // 现在由规范补到 48dp 的最小点击目标；文案与字色一个都没动。
        // 字号也不再手写 copy(fontSize = 11.sp)——主题里 labelSmall 就是 11sp。
        TextButton(
            onClick = onQuote,
            shape = Rd.small,
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
        ) {
            Text(
                if (quoted) "取消引用" else "引用",
                style = MaterialTheme.typography.labelSmall,
                color = if (quoted) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface,
            )
        }
        TextButton(
            onClick = onCopy,
            shape = Rd.small,
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
        ) {
            Text(
                "复制",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        // 选字（S173）：长按改归多选之后，选一句话的入口挪到这里。
        // 它是开关而不是一次性动作——开着的时候长按由系统选择器接管，
        // 关掉才恢复"长按 = 多选"。
        TextButton(
            onClick = { onSelectText(); onDismiss() },
            shape = Rd.small,
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
        ) {
            Text(
                if (selectText) "退出选字" else "选字",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(
            onClick = onDismiss,
            shape = Rd.small,
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
        ) {
            Text(
                "收起",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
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
            // M3 重构：自绘 Box + pillSurface + clickable → ChoiceChip（底层 FilterChip）。
            // 命中区由规范补到 48dp、读屏能听到「已选中」——「这条在不在引用篮里」是状态，
            // 原来只是一个换了底色的自绘块。宽度上限仍压在 180dp，长标签照样省略号。
            ChoiceChip(
                label = "${QuoteKind.label(q.kind)} · ${q.label.ifBlank { q.node }}",
                selected = on,
                onClick = { onToggle(q) },
                modifier = Modifier.padding(end = 4.dp).widthIn(max = 180.dp),
            )
        }
        if (quotes.size > 3) {
            // 「+N」本身就是展开开关，不另设按钮（S137 的原设计）——但要满足 48dp 命中区，
            // 原来 Text + clickable 只有字那么高。M3 TextButton 补齐，contentPadding 压到最小。
            TextButton(
                onClick = { expanded = !expanded },
                shape = Rd.pill,
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
            ) {
                Text(
                    if (expanded) "收起" else "+${quotes.size - 3}",
                    style = MaterialTheme.typography.labelSmall,
                    // 不再叠 70% 半透明：labelSmall 这一档的灰由主题给
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 步骤条：一行摘要，展开看每一步的输入与结果。 */
@Composable
internal fun StepStrip(steps: List<AgentStep>) {
    var open by remember(steps.size) { mutableStateOf(false) }
    // M3 重构：可点的一整块 → Surface(onClick=)（命中区/涟漪/role 由规范给）。
    // 底色从 surfaceVariant 叠 55% 半透明改成容器角色 Surface2.inset()（surfaceContainerHigh 实色）：
    // 步骤条压在消息流上，动态取色一换，半透明叠出来的层次就不成立了。
    Surface(
        onClick = { open = !open },
        modifier = Modifier.fillMaxWidth(),
        shape = Rd.inner,
        color = Surface2.inset(),
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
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
}

/** 提案卡：改什么 / 为什么 / 影响，逐条确认。 */
@Composable
internal fun PendingCard(p: AgentPending, onConfirm: () -> Unit, onSkip: () -> Unit) {
    val done = p.state != PendingState.WAITING
    val failed = p.state == PendingState.FAILED
    // M3 重构：整张提案卡 → Surface（不可点，容器角色分层）。
    // 失败态底色从 errorContainer 叠 50% 半透明改成 errorContainer 实色，
    // 正常态从 surfaceVariant 改成 Surface2.card()——半透明叠在对话流上，动态取色一换层次就乱。
    // 「失败要红」是信息不是装饰；实色 errorContainer 配 onErrorContainer，
    // 这一对由主题保证对比度（error 配 errorContainer 不是规范配对，实色底上会不够）。
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = Rd.card,
        color = if (failed) MaterialTheme.colorScheme.errorContainer else Surface2.card(),
        contentColor = if (failed) MaterialTheme.colorScheme.onErrorContainer
        else MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            Modifier.padding(12.dp),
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
                // 结果行：状态图标 + 文字。字符「✓/✗」跟着字阶走，放在句首像正文的一部分；
                // 真图标有固定视觉框，读屏也会念出状态名而不是跳过一个符号。
                val stateIcon = when (p.state) {
                    PendingState.DONE -> Icons.Default.Check
                    PendingState.FAILED -> Icons.Default.Close
                    else -> null
                }
                val stateColor = when (p.state) {
                    // 失败行在实色 errorContainer 上：配 onErrorContainer（error 配 errorContainer
                    // 不是 M3 的规范配对，实色底上对比度不够）
                    PendingState.FAILED -> MaterialTheme.colorScheme.onErrorContainer
                    PendingState.PLANNED -> MaterialTheme.colorScheme.onSurfaceVariant
                    else -> MaterialTheme.colorScheme.primary
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (stateIcon != null) {
                        Icon(
                            stateIcon,
                            contentDescription = if (p.state == PendingState.DONE) "已完成" else "失败",
                            tint = stateColor,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        when (p.state) {
                            PendingState.PLANNED -> "计划中 · 解冻方案后可确认"
                            PendingState.DONE -> p.result
                            PendingState.SKIPPED -> "已跳过"
                            PendingState.FAILED -> p.result
                            else -> ""
                        },
                        style = Ty.caption(),
                        color = stateColor,
                    )
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionPill(text = "确认执行", tone = PillTone.PRIMARY, onClick = onConfirm)
                    ActionPill(text = "跳过", onClick = onSkip)
                }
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
        Text(
            "查结构、找重复、读某个节点、提出改名与关系调整。所有改动都要你逐条确认，" +
                "确认前它碰不到磁盘。",
            style = Ty.body(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        Text("试试", style = Ty.caption(), color = MaterialTheme.colorScheme.primary)
        samples.forEach { (label, _) ->
            // M3 重构：自绘 Text + background + clickable → ListItem（RowItem 基元）。
            // 命中区由规范补到 48dp；底色走容器角色 Surface2.inset()，不再直铺 surfaceVariant。
            RowItem(
                title = label,
                onClick = { onPick(label) },
                containerColor = Surface2.inset(),
                modifier = Modifier.clip(Rd.inner),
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
            "想让它改某一条？在复习页、脑图节点抽屉里长按那一条 →「引用给 AI」。",
            style = Ty.caption(),
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
private fun NoticeLine(text: String, error: Boolean = false) {
    // M3 重构：提示条 → Surface + 容器角色实色。
    // 原来 errorContainer 叠 40% / surfaceVariant 叠 60%：半透明叠在内容上，动态取色一换层次就乱。
    // 报错要红这件事不变，只是底色改成主题保证对比度的实色角色，
    // 前景配 onErrorContainer（error 配 errorContainer 不是规范配对，深色下几乎看不见）。
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = if (error) MaterialTheme.colorScheme.errorContainer else Surface2.inset(),
        contentColor = if (error) MaterialTheme.colorScheme.onErrorContainer
        else MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Text(
            text,
            style = Ty.caption(),
            color = if (error) MaterialTheme.colorScheme.onErrorContainer
            else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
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
            ActionPill(
                text = "新对话",
                tone = PillTone.PRIMARY,
                onClick = onNew,
                leadingIcon = Icons.Default.Add,
            )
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
                    // M3 重构：改名编辑块 → Surface + 容器角色实色，不再直铺 surfaceVariant
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = Rd.inner,
                        color = Surface2.inset(),
                    ) {
                        Column(
                            Modifier.padding(10.dp),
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
                    }
                    return@forEach
                }
                // 轨迹回放（S123）：会话里存了每一步工具调用，历史列表先把它报出来，
                // 用户点进去展开步骤条就能复盘"它当时到底看了什么"
                val toolSteps = s.turns.sumOf { t ->
                    t.steps.count { it.name != "思考" && it.name != "格式" }
                }
                // M3 重构：自绘 Row + background + clickable → ListItem（RowItem 基元）。
                // 「当前这一条」原来只是底色不同，读屏听不出来；现在补上 selected 语义，
                // 底色走容器角色（Surface2.accent 选中 / 透明未选），不再 surfaceVariant 直铺。
                RowItem(
                    title = (if (current) "· " else "") + s.title,
                    hint = AgentSessionStore.humanTime(s.updatedAt) + " · ${s.turns.size} 条" +
                        (if (toolSteps > 0) " · ${toolSteps} 次工具" else "") +
                        (if (s.summary.isNotBlank()) " · 已压缩" else ""),
                    onClick = { onOpen(s) },
                    selected = current,
                    containerColor = if (current) Surface2.accent() else Color.Transparent,
                    modifier = Modifier.clip(Rd.inner),
                ) {
                    // 「改名」是动作：M3 TextButton（48dp 命中区 + 状态层），
                    // 原来 Text + clickable 的命中区只有字那么宽
                    TextButton(
                        onClick = {
                            editingId = s.id
                            editText = s.title
                        },
                        shape = Rd.pill,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                    ) {
                        Text("改名", style = Ty.caption(), color = MaterialTheme.colorScheme.primary)
                    }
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

/* ────────────────── 对话 Tab（S173） ────────────────── */

/**
 * 「对话」Tab：把这台库里**所有说过的话**收进一处。
 *
 * 两段列表，口径不同：
 * - **Agent 会话**：`agent/sessions/` 下的作业记录，点开接回任务 Tab 继续；
 * - **节点里的对话**：`agent/node-sessions/` 下的记录，一行就是"某个节点里聊过什么"，
 *   所以标题必须是**节点名**、副文案必须写「来自节点」——这正是原来手机端完全看不到的那部分
 *   （数据页的"对话记录"是 Web 那套 `sessions/`，不是 Agent 引擎的）。
 *
 * 只读：点节点会话先回放，不切换当前会话。
 */
@Composable
private fun ConversationTab(
    sessions: List<AgentSessionFile>,
    nodeSessions: List<AgentSessionFile>,
    currentId: String,
    onNew: () -> Unit,
    onOpenSession: (AgentSessionFile) -> Unit,
    onOpenNode: (AgentSessionFile) -> Unit,
    modifier: Modifier = Modifier,
) {
    var q by remember { mutableStateOf("") }
    val key = q.trim()
    val hits = remember(sessions, nodeSessions, key) {
        fun match(s: AgentSessionFile) =
            key.isEmpty() || AgentSessionStore.searchText(s).contains(key, ignoreCase = true)
        sessions.filter(::match) to nodeSessions.filter(::match)
    }

    Column(modifier) {
        Hairline()
        // 搜的是正文与工具轨迹，不只标题：用户往往只记得"那次它扫出了重复"。
        // 一条都没有时不画输入框——空列表上放一个搜索框等于让人搜空气。
        if (sessions.isNotEmpty() || nodeSessions.isNotEmpty()) {
            OutlinedTextField(
                value = q,
                onValueChange = { q = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                placeholder = { Text("搜对话内容或节点名", style = Ty.caption()) },
                singleLine = true,
                textStyle = Ty.row(),
            )
        }

        if (hits.first.isEmpty() && hits.second.isEmpty()) {
            EmptyState(
                title = if (key.isEmpty()) "还没有对话" else "没有命中「$key」",
                hint = if (key.isEmpty()) {
                    "在任务 Tab 问它一件事，或在某个节点的「对话」里聊一句，都会出现在这里。"
                } else {
                    "换个说法，或只留节点名试试。"
                },
                action = if (key.isEmpty()) {
                    { ActionPill("去问一件事", tone = PillTone.PRIMARY, onClick = onNew) }
                } else {
                    null
                },
            )
            return@Column
        }

        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 16.dp),
        ) {
            if (hits.first.isNotEmpty()) {
                item { ConversationSection("Agent 会话 ${hits.first.size} 个", "接着上次那件事说") }
                items(hits.first, key = { "s-${it.id}" }) { s ->
                    val current = s.id == currentId
                    RowItem(
                        title = s.title.ifBlank { "新会话" },
                        hint = AgentSessionStore.humanTime(s.updatedAt) + " · ${s.turns.size} 条" +
                            if (current) " · 当前" else "",
                        onClick = { onOpenSession(s) },
                        selected = current,
                        containerColor = if (current) Surface2.accent() else Color.Transparent,
                        modifier = Modifier.clip(Rd.inner),
                    )
                }
            }
            if (hits.second.isNotEmpty()) {
                item { ConversationSection("节点里的对话 ${hits.second.size} 个", "标题就是它所在的节点") }
                items(hits.second, key = { "n-${it.title}" }) { s ->
                    // 「来自节点」四个字必须留在副文案里：这一段的标题是节点名，
                    // 但用户看到一行字不会自动想到"这是那个节点里的聊天"，得说一次。
                    RowItem(
                        title = s.title.ifBlank { "（未命名节点）" },
                        hint = "来自节点 · ${s.turns.size} 条 · " +
                            AgentSessionStore.humanTime(s.updatedAt),
                        onClick = { onOpenNode(s) },
                        modifier = Modifier.clip(Rd.inner),
                    )
                }
            }
        }
    }
}

@Composable
private fun ConversationSection(title: String, hint: String) {
    Row(
        Modifier.fillMaxWidth().padding(start = 6.dp, top = 10.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.width(6.dp))
        Text(hint, style = Ty.caption())
    }
}

/**
 * 一段节点对话的回放。
 *
 * 只画「谁说了什么 + 工具用了几次 + 提案标题」：这是回看时需要的全部。
 * 思考链与工具原文留在会话文件里，不往这一屏搬——回放的目标是**想起当时聊了什么**，
 * 不是重新读一遍日志。
 */
@Composable
private fun NodeTranscriptSheet(
    session: AgentSessionFile,
    onDismiss: () -> Unit,
    onOpenNode: (String) -> Unit,
) {
    val ctx = LocalContext.current
    var note by remember { mutableStateOf<String?>(null) }
    val name = session.title.ifBlank { "节点对话" }

    CondenseSheet(
        title = name,
        subtitle = "来自节点 · ${session.turns.size} 条 · ${AgentSessionStore.humanTime(session.updatedAt)}",
        onDismiss = onDismiss,
        fullHeight = true,
        headerActions = {
            // 导出整段：复用 ChatExport，和气泡里多选导出是同一份排版器。
            TextButton(onClick = {
                ChatExport.share(
                    ctx,
                    ChatExport.fileName(name),
                    ChatExport.markdown(name, "节点 · $name", session.turns),
                ).fold(
                    onSuccess = { note = "已生成 Markdown 文件" },
                    onFailure = { note = "导出失败：${it.message ?: it.javaClass.simpleName}" },
                )
            }) { Text("导出", style = Ty.caption()) }
        },
    ) {
        note?.let {
            Text(
                it,
                style = Ty.caption(),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp),
            )
        }
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            itemsIndexed(session.turns) { _, t ->
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        if (t.role == "user") "你" else "Agent",
                        style = Ty.caption(),
                        color = if (t.role == "user") MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.primary,
                    )
                    if (t.text.isNotBlank()) Text(t.text, style = Ty.body())
                    val tools = t.steps.count { it.name != "思考" && it.name != "格式" }
                    if (tools > 0) {
                        Text("工具 $tools 次", style = Ty.caption(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    t.pendings.forEach { p ->
                        Text(
                            "提案：${p.proposal.headline}" +
                                when (p.state) {
                                    PendingState.DONE -> "（已执行）"
                                    PendingState.SKIPPED -> "（已跳过）"
                                    PendingState.FAILED -> "（失败）"
                                    PendingState.PLANNED -> "（计划中）"
                                    else -> "（待确认）"
                                },
                            style = Ty.caption(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ActionPill(
                text = "去这个节点",
                onClick = { onOpenNode(session.title) },
                enabled = session.title.isNotBlank(),
            )
            ActionPill(text = "关闭", onClick = onDismiss)
        }
    }
}
