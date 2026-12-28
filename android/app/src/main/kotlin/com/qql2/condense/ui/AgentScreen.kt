package com.qql2.condense.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qql2.condense.chat.AgentCompact
import com.qql2.condense.chat.AgentLoop
import com.qql2.condense.chat.AgentMemory
import com.qql2.condense.chat.AgentOps
import com.qql2.condense.chat.AgentChat
import com.qql2.condense.chat.AgentChatRuntime
import com.qql2.condense.chat.AgentRunner
import com.qql2.condense.chat.AgentPending
import com.qql2.condense.chat.AgentPrompt
import com.qql2.condense.chat.AgentProposal
import com.qql2.condense.chat.AgentProtocol
import com.qql2.condense.chat.AgentSessionFile
import com.qql2.condense.chat.AgentSessionStore
import com.qql2.condense.chat.Coach
import com.qql2.condense.chat.AgentStep
import com.qql2.condense.chat.AgentTools
import com.qql2.condense.chat.AgentTurn
import com.qql2.condense.chat.AgentBatch
import com.qql2.condense.chat.PendingState
import com.qql2.condense.chat.Plain
import com.qql2.condense.chat.Quote
import com.qql2.condense.chat.QuoteBasket
import com.qql2.condense.chat.QuoteKind
import com.qql2.condense.chat.QuoteText
import com.qql2.condense.chat.SkillUsage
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
    /**
     * 交接后是否**当场开跑**（S203）。默认 false = 只预填。
     * 质检台「让 Agent 补别名」是一次点击，停成「输入框里有字，请再按发送」就白点了。
     */
    prefillSend: Boolean = false,
    /**
     * 这次交接是「一键补全别名」（S238）：`alias.set` 直接写盘、不挂确认卡。
     *
     * 和 [prefillSend] 一样是**一次性**的：开跑之后由持有方清掉。只有质检台那颗
     * 「一键补全」会传 true——从节点对话或输入框发起的任务仍然是逐张卡确认。
     */
    prefillAutoAlias: Boolean = false,
    /**
     * 「这次交接我已经用掉了」（S204 补）。
     *
     * **必须有这一步**：自动开跑只 key 了 `prefillSeq`，而界面重新进组合时（切页、进程重启后
     * 恢复、`remember` 被回收）`LaunchedEffect` 会再跑一遍——用户看到的是**同一件事被重跑第二遍**。
     * 2026-12-09 真机就是这么翻的：补别名的任务在重装后被重放，还因为重复调用同一个工具被
     * 防死循环拦下来，留了一页看不懂的记录。所以「开跑」这个动作要回传给持有方清掉标记。
     */
    onPrefillSent: () -> Unit = {},
    /** 「对话」Tab 里点某段节点记录 → 去脑图看那个节点（S173）。默认什么都不做。 */
    onOpenNodeChat: (String) -> Unit = {},
    /**
     * 一张 `goal.create` 卡被确认、目标建出来了（S248）。
     *
     * 必须回传持有方：内核建目标时会把它设成 active，但手机侧的偏好（`reviewGoal`）
     * 与我们这份快照还停在旧目标——不切过来，用户点完确认看到的还是「之前那个目标」。
     */
    onGoalCreated: (String) -> Unit = {},
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val clipboard = LocalClipboardManager.current
    // S207：这一炉对话的状态在**进程里**（[AgentChat]），不在组合里。
    // Agent 页住在 Pager 的一页，切 Tab 就会被回收，`remember` 全部归零——而协程还在跑，
    // 结果就是「切回来对话自己结束了」。状态搬出去之后，切页只是换了个观察者。
    var turns by AgentChat.turns
    var draft by AgentChat.draft
    var busy by AgentChat.busy
    // S140/S155：当前这一轮的实时数据流。只存尾部窗口 + 累计字数，不进会话文件、不落盘。
    // 缓冲与节流在 ChatKit 里，节点对话共用同一份（否则两处手感会各走各的）。
    // stream 也搬进 AgentChat：`rememberChatStream()` 会在 onDispose 里 reset，
    // 切页回来正好把还在写的流清空。
    val stream = AgentChat.stream
    var err by AgentChat.err
    /**
     * 输入框左下角 ＋ 的快捷操作浮层是不是开着（S259 折进 ＋；S260 改弹出浮层）。
     *
     * 默认关：底部只有一颗 ＋（左）与发送（右）。点 ＋ 在**输入框上方**弹出圆角菜单卡
     * （Skill 列表 + 先出方案，参照 ChatGPT 的 ＋ 菜单），不顶高输入框、不推消息区；
     * 选一项切换并收起，点外部 / 返回键也收起。发出任意一条消息后同样自动收起。
     */
    var railOpen by remember { mutableStateOf(false) }
    var showMemory by remember { mutableStateOf(false) }
    var memoryText by remember { mutableStateOf("") }
    var cfg by remember { mutableStateOf(ChatSettings.load(ctx)) }
    val listState = rememberLazyListState()

    // ── 自动跟随（S256）──
    //
    // 原来的两条 LaunchedEffect 是**无条件**把列表拽到底：模型生成比人读得快，
    // 用户往上看历史，每一帧流式推送都把他拽回底部——GPT-4 / Claude 的做法相反：
    // 你一动手就交还控制权，只有本来就在底部时才跟随；想跟回来点一下「回到底部」。
    var followBottom by remember { mutableStateOf(true) }
    val dragging by listState.interactionSource.collectIsDraggedAsState()
    val atBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()
            info.totalItemsCount == 0 || (last != null && last.index >= info.totalItemsCount - 1)
        }
    }
    LaunchedEffect(dragging, atBottom) {
        if (dragging) followBottom = false
        else if (atBottom) followBottom = true
    }

    // 并行/保活状态的心跳时钟（S256）：只驱动显示，不驱动任务。
    // 3 秒一跳足够看出「心跳停了」，又不会让整页每帧重组。
    var nowTick by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(3000)
            nowTick = System.currentTimeMillis()
        }
    }

    // S258：并行状态从顶栏条搬进「会话」列表。
    // 顶栏的会话按钮、会话列表的每行状态与保活行都读这两份运行登记表；
    // 订阅 AgentRunner / AgentChat 的 revision，进程里任一在跑/切换都会触发重组。
    val runRev = AgentRunner.revision.value
    val sessionRev = AgentChat.revision.value
    val records = remember(runRev) { AgentRunner.states() }
    val runtimes = remember(sessionRev) { AgentChat.all() }

    // ── 会话（S121）──
    var sessionId by AgentChat.sessionId
    var createdAt by AgentChat.createdAt
    /**
     * 会话标题（S125）。用户改过就一直用改过的；
     * 否则自动保存时 `titleOf(turns)` 会在下一次写入把名字覆盖回去。
     */
    var sessionTitle by AgentChat.sessionTitle
    /** 已摘要覆盖的轮数 + 摘要正文。跟着会话落盘，决定了发给模型的 history 有多长。 */
    var summarized by AgentChat.summarized
    var summary by AgentChat.summary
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

    // S184：不再分「任务 / 对话」两个 Tab。
    //
    // 节点里的对话就是**带节点引用的 Agent 会话**——同一份存储、同一个历史列表。
    // 原来它另存 `agent/node-sessions/`，历史里看不见，只好加一个 Tab 补入口；
    // 统一之后，「历史」一处就能看到全部，节点那段标一行「节点 · 名字」。

    /**
     * 这段会话绑在哪个节点上（S184）。空 = 普通 Agent 会话。
     * 从「节点里的对话」打开时设上，之后每一轮都带 NodeScope 发出去——
     * 和节点抽屉里的对话是**同一份会话、同一个作用域**。
     */
    var scopeNode by AgentChat.scopeNode

    /** 多选导出（S173）：跟着会话重置——换了会话还勾着上一段的消息 id 就会串。 */
    val selection = rememberChatSelection(sessionId)
    /** 正在「选字」的那一条：显式开关，长按才还给系统选择器（见 ChatExport 的注释）。 */
    var selectTextId by remember(sessionId) { mutableStateOf<Long?>(null) }

    /**
     * 把界面状态打包成一个可落盘的会话。
     *
     * 实现在 [AgentChat] 里（S207）：状态已经搬出组合，打包也只能跟着搬——
     * 否则「界面看不见的时候跑完的那一轮」打包出来还是旧的。
     */
    fun snapshot(): AgentSessionFile = AgentChat.snapshot()

    // 进入这一页：恢复最近一个会话。**恢复的是会话，不是"上一次的界面"**——
    // 用户关掉 App 再打开，要接着上次那件事说下去。
    LaunchedEffect(libraryRoot) {
        // 只在这个库跟篮子的主人不一样时才清（S128 修正）：进来就清会把
        // 「在复习页引用完 → 切到 Agent 问」这条主路径毁掉（真机实测踩到）
        QuoteBasket.bind(libraryRoot.absolutePath)
        // S207：换库才重置；同一个库切页回来，内存里那份就是最新的，别动它。
        AgentChat.bind(libraryRoot.absolutePath)
        val list = withContext(Dispatchers.IO) { AgentSessionStore.list(libraryRoot) }
        sessions = list
        // S207：**两条早退，专治「切页回来对话自己结束了」**。
        // 1. 正在跑：磁盘上还没有这一轮，读回来等于把它从屏幕上抹掉；
        // 2. 内存里已经有会话（含用户刚点的「新对话」这种空会话）：以内存为准。
        // 冷启动时这两个条件都不成立，才去读最近一个会话——那是原来唯一想覆盖的情况。
        //
        // 判定挪进 AgentChat（S209）：写在组合里就没有任何测试能碰到它，
        // 修了也证明不了。现在这是纯函数，单测能断言三条分支。
        if (!AgentChat.shouldLoadFromDisk(hasSession = sessionId.isNotEmpty(), running = busy)) {
            return@LaunchedEffect
        }
        val latest = list.firstOrNull() ?: return@LaunchedEffect
        val s = withContext(Dispatchers.IO) { AgentSessionStore.load(libraryRoot, latest.id) } ?: latest
        sessionId = s.id
        createdAt = s.createdAt
        sessionTitle = s.title
        summarized = s.summarized
        summary = s.summary
        scopeNode = s.nodeTitle.ifBlank { null }
        turns = s.turns.map { t -> t.copy(id = AgentRunner.newTurnId()) }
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
        // S256：开的是**另一段运行时**——上一段的忙/错/流/回合全部留在它自己身上，
        // 两段可以同时跑（并行面板里各占一行），切回来内容还在。
        AgentChat.newSession()
        followBottom = true
        showHistory = false
        actionsFor = null
    }

    fun openSession(s: AgentSessionFile) {
        val existed = AgentChat.all().any { it.id == s.id }
        val rt = AgentChat.runtime(s.id)
        AgentChat.activate(s.id)
        // 内存里已经有的那一段是**更新**的（可能正在跑）：不拿磁盘覆盖它。
        if (!existed || rt.turns.value.isEmpty()) {
            rt.createdAtState.value = s.createdAt
            rt.sessionTitle.value = s.title
            rt.summarized.value = s.summarized
            rt.summary.value = s.summary
            rt.scopeNode.value = s.nodeTitle.ifBlank { null }
            rt.turns.value = s.turns.map { t -> t.copy(id = AgentRunner.newTurnId()) }
            rt.err.value = null
        }
        followBottom = true
        showHistory = false
        actionsFor = null
    }

    fun deleteSession(id: String) {
        // 删的正好是当前会话：**先把界面从它上面摘下来再删**。
        // 否则 newSession() 里那句"顺手把当前会话存一次"会在文件删掉之后把它重建出来
        // ——用户看到列表里少了、重启又回来了（实测踩到）。
        //
        // S240：摘下来之后要落到一个**新的空会话 id**，不能是空串——空串等于
        // 「还没有会话」，切页回来 LaunchedEffect 会从磁盘读最近一条，屏幕上又冒出
        // 一段旧对话（用户报的「删了切页回来又出现」）。判定挪进 AgentChat 可单测。
        if (id == AgentChat.sessionId.value) {
            AgentChat.clearCurrentSession(AgentSessionStore.newId())
        } else {
            AgentChat.forget(id)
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
            runtimes = runtimes,
            records = records,
            currentId = sessionId,
            now = nowTick,
            planFirst = planFirst,
            onTogglePlan = { planFirst = it },
            onNew = { newSession() },
            onOpen = { s ->
                // 节点里的那段：回到**那个节点的对话**（同一份会话，接着聊）；
                // 普通会话就地打开。
                openSession(s)
            },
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


    LaunchedEffect(turns.size, busy) {
        if (turns.isNotEmpty() && followBottom) {
            // S251：忙时列表末尾多一条实时回复（index = turns.size，见下方 if (busy) item），
            // 原来滚到 turns.size - 1 = 最后一条旧消息，流式正文恰恰在屏幕外。
            val target = if (busy) turns.size else turns.lastIndex
            listState.animateScrollToItem(target)
        }
    }

    // 流式正文每 600ms 推一帧（ChatKit 节流），滚动跟着它贴底——ChatGPT 的回复是
    // 在眼前长出来的，不是停在半截要人往下扒。用 scrollToItem 不用 animate：
    // 高频动画会和手指滚动打架。
    // S256：只在用户没往上翻（followBottom）时才贴；否则他读到哪儿就停在哪儿。
    LaunchedEffect(turns.size, busy, stream.state.textChars, stream.state.thinkingChars, AgentChat.liveStep.value) {
        if (followBottom && busy && turns.isNotEmpty() && listState.layoutInfo.totalItemsCount > 0) {
            val target = turns.size.coerceAtMost(listState.layoutInfo.totalItemsCount - 1)
            listState.scrollToItem(target)
        }
    }

    // 发出一条就把快捷操作浮层收起来（S220；S260 改成弹出层后同样成立）。
    //
    // 用 turns.size 当钥匙：每发出一条（或被别人塞进一条）就收一次。
    // 避免「开着菜单直接长按发送 / 语音输入」把浮层带进下一轮（Skill 已在发送瞬间快照）。
    LaunchedEffect(turns.size) {
        if (turns.isNotEmpty()) railOpen = false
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
    fun confirm(turnId: Long, index: Int, selected: List<String> = emptyList()) {
        val turn = turns.firstOrNull { it.id == turnId } ?: return
        val p = turn.pendings.getOrNull(index) ?: return
        if (p.state != PendingState.WAITING) return
        // 勾选只对整批卡有意义（S201）：用户在卡上取消了几个，写盘就只写勾上的
        val proposal = AgentOps.withSelection(p.proposal, selected)
        AiJobs.scope.launch {
            val r = withContext(Dispatchers.IO) {
                AgentOps.apply(proposal, nodesDir, libraryRoot)
            }
            updatePending(turnId, index) {
                it.copy(
                    state = if (r.ok) PendingState.DONE else PendingState.FAILED,
                    result = r.note,
                )
            }
            if (r.ok) {
                Haptics.confirm(view)
                r.goalId?.let(onGoalCreated)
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
                    r.goalId?.let(onGoalCreated)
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
    fun run(task: String, planOnly: Boolean = planFirst, autoAlias: Boolean = false) {
        // S256：**这一炉绑在发起它的那段会话上**。原来所有写入都走全局委托，
        // 用户跑到一半切去另一段会话，回合一回来就写进了别人那段（丢消息 + 串台）。
        if (AgentChat.sessionId.value.isEmpty()) AgentChat.newSession()
        val rt = AgentChat.active
        if (task.isBlank() || rt.busy.value) return
        if (!cfg.configured) {
            rt.err.value = "还没配置模型 Key。设置 → 模型，填一次；Agent 和对话共用同一个。"
            return
        }
        rt.err.value = null
        rt.busy.value = true
        // S256：并行面板（通知栏）。切走之后用户还能看见「几个在跑 + 各自心跳」。
        com.qql2.condense.AgentPanelService.start(ctx)
        // S256：用户自己发的话一定是要看回复的——重新跟随到底部。
        followBottom = true
        // S238：上一轮的进度提示不能带进这一轮
        rt.liveStep.value = null
        // S251：这一轮引用的 Skill 在发送瞬间就记到实时状态上——引用条已被清掉，
        // 这是「正在调用 Skill · …」唯一还能认人的地方。
        rt.liveSkills.value = QuoteBasket.items
            .filter { it.kind == QuoteKind.SKILL }
            .map { it.id }
        Haptics.tick(ctx)
        // 引用在这一刻**定格**：之后用户再加/减引用，不该改这一轮发出去的内容
        val quoted = QuoteBasket.items.toList()
        // Skill 是「这一轮怎么做」，用完即弃（S213）：对象引用继续留着，Skill 撤下来。
        // 撤在这里而不是 onSend 里：预填自动开跑（S203）走的是同一个 run，一条路径就够了。
        QuoteBasket.dropSkills()
        rt.turns.value = rt.turns.value + AgentTurn(AgentRunner.newTurnId(), "user", task, quotes = quoted)
        val req = AgentRunner.RunRequest(
            cfg = cfg,
            libraryRoot = libraryRoot,
            libraryLabel = libraryLabel,
            task = task,
            turns = rt.turns.value,
            quotes = quoted,
            planOnly = planOnly,
            autoAlias = autoAlias,
            summary = rt.summary.value,
            summarized = rt.summarized.value,
            nodes = nodes,
            libraries = {
                com.qql2.condense.data.LibraryRoot.libraries(ctx)
                    .map { com.qql2.condense.chat.AgentTools.LibRef(it.label, it.root) }
            },
            scope = scopeNode?.let { t ->
                nodes.firstOrNull { it.title == t }?.let {
                    AgentRunner.NodeScope(t, Coach.buildContext(it))
                }
            },
            usageTagPrefix = if (scopeNode != null) "节点对话" else "Agent",
            // S256：归属名跟着**会话**走（"Agent:<会话id>"）。原来固定 "Agent"，
            // 并行两段时停止键会打到同一条记录上；现在一段一条，互不误杀。
            owner = rt.owner,
            sessionId = rt.id,
            usageNote = (scopeNode ?: task).take(24),
        )
        AiJobs.scope.launch {
            // S265：**先把「进行中」这条落盘**。系统回收进程时 RunResult 永远回不来，
            // 原来会话里就只剩用户那一句——用户看到的就是"什么都没回复"。
            // 有了这条草稿，重开至少能看见它跑到哪一步、以及已经流出来的正文。
            // 顺序要注意：必须放在 req 构造**之后**，req.turns 里不能带它（引擎按
            // 「最后一条 = 这一轮用户输入」裁上下文，多一条会算错）。
            val draftTurn = AgentTurn(AgentRunner.newTurnId(), "agent", "", status = AgentTurn.STATUS_RUNNING)
            rt.turns.value = rt.turns.value + draftTurn
            runCatching { AgentChat.persist(libraryRoot, rt) }
            val liveSteps = mutableListOf<AgentStep>()
            var draftSavedAt = 0L
            // 限频 1.2 秒写一次：每个 token 都落盘会把主线程卡住，而我们要的只是
            // "被杀之前的最后一段"。force=true 用于关键节点（步骤、收尾）。
            fun refreshDraft(force: Boolean = false) {
                val now = System.currentTimeMillis()
                if (!force && now - draftSavedAt < 1200) return
                draftSavedAt = now
                val d = AgentTurn(
                    id = draftTurn.id,
                    role = "agent",
                    // S266：存**可见正文**，不是原始流。真机复现过：中途被杀后重开，
                    // 气泡里摊着半截 condense 围栏和 op 协议。口径与在线显示一致，
                    // 整段都是工具块时为空——空白正好让 healInterrupted 补「断了」那句。
                    text = AgentProtocol.liveVisible(rt.stream.state.text),
                    steps = liveSteps.toList(),
                    quotes = quoted,
                    status = AgentTurn.STATUS_RUNNING,
                )
                rt.turns.value = rt.turns.value.map { if (it.id == draftTurn.id) d else it }
                // 落盘放到协程里：onDelta/onStep 是普通回调，不是 suspend 上下文。
                AiJobs.scope.launch { runCatching { AgentChat.persist(libraryRoot, rt) } }
            }
            // 循环已抽到 AgentRunner（S168）：节点里的对话跑的是同一份。
            // 这里只做「把引擎吐出来的东西接到界面状态上」。
            val sink = object : AgentRunner.RunSink {
                override fun onResetStream() = rt.stream.reset()
                override fun onDelta(delta: ChatDelta) {
                    rt.stream.onDelta(delta)
                    // S265：正文流到哪儿就存到哪儿（限频）。
                    refreshDraft()
                }
                // 步骤与提案最终都装在 result.turn 里一次性上屏——
                // 与抽引擎之前的行为一模一样（当时也是先攒后放）。
                override fun onStep(step: AgentStep) {
                    // S265：步骤也进草稿，被杀之后能看见它转到哪一步、查到了什么。
                    liveSteps += step
                    refreshDraft(force = true)
                    // S238：只留最近一条。批量补别名里这是「自动补 60 个别名」这类进度，
                    // 比「思考 N 字」更能说明它在动。
                    rt.liveStep.value = step.summary
                    // S251：跑过哪个工具，就知道这一轮在按哪枚 Skill 的做法做。
                    // 走 SkillUsage.called 而不是直接 append：和最终摘要行同一个排序（Skills.all）。
                    SkillUsage.skillForTool(step.name)?.let { hit ->
                        val cur = rt.liveSkills.value
                        if (hit.id !in cur) {
                            rt.liveSkills.value = SkillUsage.called(cur + hit.id, emptyList())
                        }
                    }
                }
                override fun onPending(pending: AgentPending) = Unit
                // S238：批量补别名没有确认卡，写盘发生在循环里。重读一次库，
                // 否则用户切回脑图/质检台看到的还是补之前的数字。
                override fun onWrote() = onReload()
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
                rt.summary.value = out.summary
                rt.summarized.value = out.summarized
                out.error?.let { rt.err.value = it }
                // S265：草稿一律换成收尾回合（报错也换）——留着 status=running 会在
                // 下次打开时被当成"被系统杀掉"。只有「报错 + 一个字都没有」才整条撤掉，
                // 那种情况界面上已经有错误提示，再挂一条空回合只是噪音。
                val done = if (out.stopped) {
                    out.turn.copy(text = AgentRunner.stoppedTurnText(rt.stream.state.text))
                } else {
                    out.turn
                }
                val rest = rt.turns.value.filterNot { it.id == draftTurn.id }
                rt.turns.value = if (out.error == null || done.text.isNotBlank() || done.steps.isNotEmpty()) {
                    rest + done
                } else {
                    rest
                }
            } finally {
                rt.busy.value = false
                rt.liveStep.value = null
                rt.liveSkills.value = emptyList()
                // S207：人可能已经不在这一页（切了 Tab），界面里那条防抖保存是停的。
                // 这一轮必须现在落盘——否则用户不回来，刚跑完的回合就只活在内存里。
                runCatching { AgentChat.persist(libraryRoot, rt) }
            }
        }
    }

    // 预填 + 自动开跑（S203）。放在 run 定义**之后**：复用同一个入口，
    // 另写一条「自动发送」的链路会分叉（引用条、计划模式、会话建档都会漏）。
    // 先清输入框再跑，和点发送按钮的动作完全一致。
    //
    // S241：**交接必须一次性消费**。原来这里是两条 effect：一条填输入框（key 只有
    // prefillSeq）、一条自动发送。填输入框那条没有任何「已经用过」的标记，而 Agent 页
    // 住在 Pager 里、切页就被回收——回来时 prefillSeq 没变、prefill 还在，LaunchedEffect
    // 重放，把用户刚删掉的输入框文字又填回去（用户 2026-12-14 报的 bug，真机复现：
    // 自动发送后切走再切回，输入框里又出现上一次的预填文案）。
    // 现在合成一条：消费完就 onPrefillSent()，持有方把 prefill 清成 null，重放时无事可做。
    LaunchedEffect(prefillSeq) {
        val text = prefill
        if (prefillSeq <= 0 || text.isNullOrBlank()) return@LaunchedEffect
        if (prefillSend && !busy) {
            draft = ""
            // 先记账再开跑：run 里会挂起几十秒，等它回来再清标记就可能被又一次重组抢跑。
            onPrefillSent()
            run(text, planOnly = false, autoAlias = prefillAutoAlias)
        } else {
            // 只预填不发送（节点对话交接过来那种）：填完就算消费掉，
            // 之后用户怎么改、怎么删，都不会在切页回来时被覆盖回原文。
            draft = text
            onPrefillSent()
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
                // S251：参考 ChatGPT 顶栏——对话开始后标题位写的是**这段对话叫什么**，
                // 不是固定的页面名。空会话仍叫 Agent（这一页的身份），有会话就用首句标题。
                Text(
                    sessionTitle.ifBlank { "Agent" },
                    style = Ty.screen(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    // 普通会话：副标题只留库名。节点会话：写明它绑在哪个节点上——
                    // 这是它和节点抽屉里那段「同一份」的唯一可见证据。
                    if (scopeNode != null) "节点 · $scopeNode" else libraryLabel,
                    style = Ty.caption(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // 记忆 / 历史：历史里已经是全部会话（含节点里的），不再有第二个入口。
            //
            // 无框文字而不是实心药丸（2026-12-12 用户裁定）：这两枚是常驻的次要入口，
            // 套上药丸之后它们和内容一样重，而这一页真正要看的只有一件事——对话。
            // 无框之后标题那一行也宽了一点（标题是这一页唯一的方向感，值得完整）。
            run {
                TextAction(text = "记忆", onClick = {
                    memoryText = AgentMemory.read(libraryRoot)
                    showMemory = true
                })
                Spacer(Modifier.width(2.dp))
                // S258：用户要的「会话列表」按钮（替代原来的「历史」）：
                // 列表里带每段会话的运行状态，像 ChatGPT 侧边栏一样管理并行会话；
                // 顶栏不再另放并行会话条/「＋ 并行会话」。
                TextAction(text = "会话", onClick = {
                    AiJobs.scope.launch {
                        sessions = withContext(Dispatchers.IO) { AgentSessionStore.list(libraryRoot) }
                    }
                    showHistory = true
                })
                // 「新对话」= 图标，且从输入框左边搬到顶栏（S218）。
                //
                // 参考产品（ChatGPT / 千问）都把「新建会话」放在会话级的位置（顶栏 / 侧栏），
                // 输入框里那点空间只留给「这一句话」。它原来占着输入框左侧 48dp，
                // 真机上看就是输入框比应有的窄了一截。
                //
                // 仍然是 AddComment（气泡带＋）而不是裸「＋」：聊天输入区里的 ＋ 惯例是附件，
                // 而误触这颗的代价是清空当前会话——图标本身要把「新的一句话」这层意思带上。
                Spacer(Modifier.width(4.dp))
                IconAction(
                    icon = Icons.Default.AddComment,
                    contentDescription = "新对话",
                    onClick = { newSession() },
                )
            }
        }

        if (!isOnline(ctx)) {
            NoticeLine("没有网络。Agent 需要联网：工具在本机跑，但推理在远端。")
        } else if (!cfg.configured) {
            NoticeLine("还没配置模型 Key（设置 → 模型）。配一次，Agent 和对话共用。")
        }
        err?.let { NoticeLine(it, error = true) }
        // 存档失败必须说出来：对话还在屏幕上，用户以为存住了，重开却是空的
        saveErr?.let { NoticeLine(it, error = true) }

        // ── 保活状态（S256；S258 去掉顶栏并行会话条）──
        // 「几个会话在跑、各自什么状态」已经搬进顶栏「会话」列表里；
        // 这里只剩切后台还活不活的事实行。
        KeepAliveLine(now = nowTick, states = records)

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
                var notice by remember { mutableStateOf<AgentTools.NoticeSummary?>(null) }
                LaunchedEffect(nodes, libraryRoot) {
                    notice = withContext(Dispatchers.IO) {
                        AgentTools.noticeSummary(nodes, libraryRoot)
                    }
                }
                AgentIntro(
                    notice = notice,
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
                        Column(Modifier.fillMaxWidth()) {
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
                                onConfirm = { idx, sel -> confirm(t.id, idx, sel) },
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
                                nodes = nodes,
                            )
                        }
                    }
                    if (busy) {
                        item {
                            LiveStreamCard(
                                stream.state,
                                note = AgentChat.liveStep.value,
                                skills = AgentChat.liveSkills.value,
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

        // 引用条（S128）现在长在下面那条「输入区」里面（见下方 Column），
        // 和 Skill 一排、输入框同一容器——它说的都是「这一句话」的事。

        // ── 输入（S136 / S218）──
        //
        // 一个容器：框里是「带着什么 → 写什么 → 发不发」。新对话在顶栏，发送键在框内右下角。
        // 输入区是一条「条状物」：走容器角色 Surface2.bar()（surfaceContainer 实色），
        // 原来是直接铺 surface——它和上面的消息区是两层，容器角色由主题保证对比度
        Column(Modifier.fillMaxWidth().background(Surface2.bar())) {
            Hairline()
            // 输入框：**一个容器装全部**（S218）。
            //
            // 框内从上到下：引用 / Skill（header）→ 文字 → 动作行（先出方案 … 发送 / 停止）。
            // 之前这里是「计划条 + 引用条 + Skill 排 + 输入框 + 框外发送键」五层各占一行，
            // 而参考产品（千问 / 文心 / ChatGPT）只给一个圆角框，把这些全收在框里。
            // S220：动作行左侧那一格。
            //
            // 忙时整格交出去（null），不是为了省事——ChatComposer 据此判断「动作行空了」，
            // 把停止键并进文字那一行（inlineStop），输入区从「文字行 + 动作行」收成「一行 + 一颗键」。
            // 参考产品在生成中都是这个形态：一次只有一件事在发生。
            val leadingSlot: @Composable () -> Unit = {
                // S259：Skill 与「先出方案」全部折进这一颗 ＋（参考 ChatGPT 输入框左下角）。
                // S260：点 ＋ 不再原地展开 header，而是在输入框上方弹出浮层菜单（QuickActionMenu），
                // 输入框高度与消息区位置保持不动；先出方案开着时 ＋ 用主色提示有开关生效。
                IconPill(
                    icon = Icons.Default.Add,
                    contentDescription = "快捷操作",
                    onClick = { railOpen = !railOpen },
                    tone = if (railOpen || planFirst) PillTone.PRIMARY else PillTone.NORMAL,
                )
            }
            // Popup 的锚点 = 整个输入框容器：菜单底边贴在输入框上沿之上 8dp，
            // 左缘与输入框对齐；不参与布局，所以输入框和消息区不会被顶动。
            Box(Modifier.fillMaxWidth()) {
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
                    header = {
                        // 引用条（S128）：它和「这句话指的是什么」是同一个动作的两半。
                        // 现在是一排可换行的小 chip（点一枚即移除），不再一行一条占三行。
                        QuoteTray(
                            items = QuoteBasket.items,
                            onRemove = { q -> QuoteBasket.remove(q.key) },
                        )
                    },
                    onLongSend = { planFirst = !planFirst },
                    // 忙时发送键 = 停止（S212）：断掉正在等的那条连接，当场回到可输入状态
                    onStop = { AgentChat.stop() },
                    sendDesc = "发送。长按切换先出方案",
                    leading = if (busy) null else leadingSlot,
                )
                if (railOpen && !busy) {
                    QuickActionMenu(
                        planFirst = planFirst,
                        onToggleSkill = { s ->
                            Haptics.tick(ctx)
                            QuoteBasket.toggle(s.quote())
                            railOpen = false
                        },
                        onTogglePlan = {
                            planFirst = !planFirst
                            railOpen = false
                        },
                        onDismiss = { railOpen = false },
                    )
                }
            }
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
    onConfirm: (Int, List<String>) -> Unit,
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
    /** 全库节点（S243）：整批勾选卡里展开某一行时，要把这条节点的陈述与关系摊开给人看。 */
    nodes: List<CondenseNode> = emptyList(),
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
                    style = Ty.chatBody(),
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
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
                        modifier = Modifier.widthIn(max = 320.dp),
                        shape = Rd.card,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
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
        val calledSkills = SkillUsage.of(turn)
        if (turn.steps.isNotEmpty() || calledSkills.isNotEmpty()) {
            StepStrip(turn.steps, calledSkills, interrupted = turn.status == AgentTurn.STATUS_INTERRUPTED)
        }
        // S137：AI 的回答必须能选中——要拿它去核对、去粘到别处、去当下一轮的引用原文。
        // 单独包一层（而不是整列）：下面的提案卡里全是按钮，选中手势会和它们打架。
        if (turn.text.isNotBlank()) {
            // S251：正文改走 [ChatMd]（标题 / 粗体 / 列表 / 表格），对齐 ChatGPT 的
            // 阅读排版；复制和引用仍用去掉 `**` 的纯文本（S249 的口径不变）。
            val copyText = Plain.of(turn.text)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (selectionActive) SelectionSlot(selected, onToggleSelect)
                Box(tap) {
                    if (selectText) {
                        SelectionContainer { ChatMarkdown(turn.text) }
                    } else {
                        ChatMarkdown(turn.text)
                    }
                }
            }
            if (expanded) {
                BubbleActions(
                    // 「引用 AI 的回答」= 把这个回合的结论指给下一轮，比复述省事
                    quoted = QuoteBasket.has(Quotes.message("", copyText, "a$slot").key),
                    onQuote = {
                        onToggleQuote(Quotes.message("AI 的回答", copyText, "a$slot"))
                        onDone()
                    },
                    onCopy = { onCopy(copyText); onDone() },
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
            PendingCard(
                p,
                onConfirm = { sel -> onConfirm(i, sel) },
                onSkip = { onSkip(i) },
                nodes = nodes,
            )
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
        // S251：参考 ChatGPT 回复下方那排动作——没有浮层底色、没有圆角卡片，
        // 只是正文下的一行低对比度小字。以前那块 Surface2.raised 底在深色对话里像张浮条，
        // 每条展开都像弹出一个菜单；动作本来就是消息的注脚，不是浮层。
        Modifier.padding(horizontal = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 三个动作都是 M3 TextButton，命中区仍由规范补到 48dp；底色拿掉之后靠
        // onSurfaceVariant 收轻，和 ChatGPT 的灰色图标行同一个重量。
        BubbleAction(if (quoted) "取消引用" else "引用", quoted) { onQuote() }
        BubbleAction("复制", onClick = onCopy)
        BubbleAction(if (selectText) "退出选字" else "选字", selectText) {
            onSelectText()
            onDismiss()
        }
        BubbleAction("收起", onClick = onDismiss)
    }
}

@Composable
private fun BubbleAction(text: String, emphasized: Boolean = false, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        shape = Rd.small,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = if (emphasized) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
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

/**
 * 回复上方的执行摘要（折叠态 S251 参考 ChatGPT，展开态 S252 参考智谱清言）。
 *
 * 折叠态：一行灰色小字（「已调用 Skill · 查重复、结构体检 · 6 个工具 ›」），无底色无卡片——
 * ChatGPT 的「用时 1 秒 ›」就是这个重量。
 * 展开态：照搬智谱清言「思考结束」展开块的层次——整段过程由左侧一条 1dp 竖线统一框住，
 * 每个工具占一行摘要（主色圆点 + 摘要），结果作为摘要下方的灰色次级文本；
 * 结果超过 6 行时折叠成「展开其余 N 行」，不再把摘要和结果混在同一列裸文本里刷屏。
 *
 * @param calledSkills 这一轮用到的 Skill id（落盘的 `turn.skills` 或 [SkillUsage.of] 推断）
 */
@Composable
internal fun StepStrip(
    steps: List<AgentStep>,
    calledSkills: List<String> = emptyList(),
    // S266：这一轮是被系统杀掉/进程回收的，摘要不能说「已完成」。
    interrupted: Boolean = false,
) {
    var open by remember(steps.size, calledSkills) { mutableStateOf(false) }
    val tools = remember(steps) {
        steps.filter { it.name != "思考" && it.name != "格式" }
    }
    // 只有「思考」、没有一次工具调用、也没带 Skill 时不画摘要行（那就只是普通回答）。
    if (tools.isEmpty() && calledSkills.isEmpty() && !interrupted) return
    val names = SkillUsage.names(calledSkills)
    val head = buildString {
        if (names.isNotEmpty()) {
            append("已调用 Skill · ").append(names.joinToString("、"))
            if (tools.isNotEmpty()) append(" · ${tools.size} 个工具")
        } else if (interrupted) {
            append("中断 · ${tools.size} 个工具后被打断")
        } else {
            append("已完成 · ${tools.size} 个工具")
        }
    }
    val rail = MaterialTheme.colorScheme.outlineVariant
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(Rd.small)
                .clickable(role = Role.Button) { open = !open }
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Default.AutoAwesome,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                head,
                style = Ty.caption(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(2.dp))
            Icon(
                if (open) Icons.Default.ExpandLess else Icons.Default.ChevronRight,
                contentDescription = if (open) "收起执行过程" else "展开执行过程",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
        }
        if (open) {
            Column(
                Modifier
                    .padding(start = 7.dp, top = 2.dp, bottom = 6.dp)
                    .drawBehind {
                        val w = 1.dp.toPx()
                        drawLine(
                            color = rail,
                            start = Offset(w / 2f, 0f),
                            end = Offset(w / 2f, size.height),
                            strokeWidth = w,
                        )
                    }
                    .padding(start = 16.dp, end = 4.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                tools.forEach { StepRow(it) }
            }
        }
    }
}

/**
 * 展开块里的一个工具步骤（S252）：一行摘要在上，结果灰色次级文本在下。
 *
 * 结果行数不再无声截断（S238 的教训）：超过 6 行时给出「展开其余 N 行 / 收起」。
 */
@Composable
private fun StepRow(step: AgentStep) {
    val lines = remember(step) { step.result.trim().lines().filter { it.isNotBlank() } }
    var full by remember(step) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            Box(
                Modifier
                    .padding(top = 7.dp)
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
            )
            Spacer(Modifier.width(9.dp))
            Text(
                step.summary,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                modifier = Modifier.weight(1f),
            )
        }
        if (lines.isNotEmpty()) {
            val shown = if (full) lines else lines.take(6)
            Text(
                shown.joinToString("\n"),
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
                modifier = Modifier.padding(start = 14.dp),
            )
            if (lines.size > 6) {
                TextButton(
                    onClick = { full = !full },
                    shape = Rd.pill,
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                    modifier = Modifier.padding(start = 10.dp),
                ) {
                    Text(
                        if (full) "收起" else "展开其余 ${lines.size - 6} 行",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

/**
 * 提案卡：改什么 / 为什么 / 影响，逐条确认。
 *
 * 两种形态（S201）：
 * - **单条**（其它所有写操作）：确认执行 / 跳过，`onConfirm` 收到空列表；
 * - **整批补目标**（`goal.batch`）：每个节点一个勾选框，默认全勾，确认后只加勾上的。
 *   为什么要勾选而不是「全加」：AI 的口径是宁多勿缺，多列出来的是它宁可错的判断，
 *   勾选框就是用户纠正它的那一处——漏掉的他根本看不见。
 */
@Composable
internal fun PendingCard(
    p: AgentPending,
    onConfirm: (List<String>) -> Unit,
    onSkip: () -> Unit,
    /** 全库节点（S243）：整批卡里点一行箭头展开时，要读它的陈述与关系。缺省空表 = 展开只给一行提示。 */
    nodes: List<CondenseNode> = emptyList(),
) {
    val done = p.state != PendingState.WAITING
    val failed = p.state == PendingState.FAILED
    // S248：`goal.create` 的卡与整批补节点同形（一行一个节点、默认全勾、可展开看陈述），
    // 只有按钮语义不同——一个是「加入已有目标」，一个是「建目标并加进去」。
    val create = p.proposal.op == AgentOps.GOAL_CREATE
    val batch = p.proposal.op == AgentOps.GOAL_BATCH || create
    // S242：卡默认只铺 30 行（防一屏塞不下），但**勾选集合是全部行**——
    // 以前 `picked` 只装 shown（前 30 个），超出部分被「…还有 N 个这次不列」直接丢掉，
    // 用户点「加入选中的 30 个」就真的只加 30 个：109 个节点要分 4 次点。
    // 现在默认全选，要挑就点「展开全部」逐行取消。
    val rows = remember(p.proposal.args) {
        if (batch) AgentOps.batchRows(p.proposal.args) else emptyList()
    }
    // S256：每个节点**真的会进目标**的条目 id。展开时交给 NodeItemsBlock：
    // picked 非空 → 没采用的逐条打叉。args 里没有这份清单（旧会话）时为 null = 粗模式全 ✓。
    val itemPicks = remember(p.proposal.args) {
        if (batch) AgentOps.batchItemPicks(p.proposal.args) else AgentOps.itemPicksOf(p.proposal.args)
    }
    var expanded by remember(rows) { mutableStateOf(false) }
    // S243：点行尾箭头展开的是**哪一个节点**（同时只开一个，跟「展开全部节点行」不是一回事）
    var openNode by remember(rows) { mutableStateOf<String?>(null) }
    val shown = remember(rows, expanded) {
        if (!batch || expanded || rows.size <= CARD_MAX_ROWS) rows else rows.take(CARD_MAX_ROWS)
    }
    var picked by remember(rows) {
        mutableStateOf(if (batch) AgentOps.batchDefaultSelection(p.proposal.args) else emptySet())
    }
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
            // S249：卡上的标题 / 理由 / 数据行同样过一遍 Plain——模型给的理由里带 `**`
            // 时，卡上也会原样出现星号（它和正文是同一份模型输出）。
            Text(
                Plain.of(p.proposal.headline),
                style = Ty.row(),
                fontWeight = FontWeight.Medium,
            )
            if (p.proposal.why.isNotBlank()) {
                Text("为什么：" + Plain.of(p.proposal.why), style = Ty.caption())
            }
            if (batch && !done && shown.isNotEmpty()) {
                shown.forEach { (title, count) ->
                    val on = title in picked
                    val open = openNode == title
                    Row(
                        Modifier
                            .fillMaxWidth()
                            // 整行可点：勾选框本身只有 20dp 的视觉，命中区交给行
                            .clickable {
                                picked = if (on) picked - title else picked + title
                            }
                            .padding(vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = on, onCheckedChange = null)
                        Text(
                            title,
                            style = Ty.row(),
                            modifier = Modifier.weight(1f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        // S243：展开这个节点看陈述/关系（复用 GoalsSheet 的 NodeItemsBlock，
                        // 就是原来面板里「点节点看下面有什么」那一套）——光看「3 条」没法判断
                        // 该不该勾它。
                        //
                        // S244：**「N 条」文字 + 箭头合成一整块可点区域**（用户以为点「4 条」
                        // 也该展开）；箭头从 18dp 放大到 24dp——原来只有 30dp 的小圆点，
                        // 手指点不中。上下各留 10dp，命中区约 44dp 高。
                        Row(
                            Modifier
                                .clickable { openNode = if (open) null else title }
                                .padding(horizontal = 6.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (count > 0) {
                                Text(
                                    "$count 条",
                                    style = Ty.caption(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.width(3.dp))
                            }
                            Icon(
                                if (open) Icons.Default.ExpandLess else Icons.Default.ChevronRight,
                                contentDescription = if (open) "收起这个节点的陈述与关系" else "展开看陈述与关系",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                    if (open) {
                        val n = nodes.firstOrNull { it.title == title }
                        if (n == null) {
                            Text(
                                "这个节点的正文不在当前库里，看不到内容",
                                style = Ty.caption(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 28.dp, bottom = 4.dp),
                            )
                        } else {
                            // S256：传「真会进目标的条目」而不是 null——没采用的那几条会显式打叉。
                            NodeItemsBlock(
                                n,
                                itemPicks[title],
                                Modifier.padding(start = 28.dp, bottom = 4.dp),
                            )
                        }
                    }
                }
                if (rows.size > CARD_MAX_ROWS) {
                    // S242：折叠只是「先不铺出来」，**没勾掉的都会被加进去**。
                    // 想挑某几个就展开逐行取消；按钮上的数量永远是 picked.size（全部）。
                    TextButton(
                        onClick = { expanded = !expanded },
                        contentPadding = PaddingValues(0.dp),
                    ) {
                        // S245：只留动作 + 数量。「（已全选，可逐行取消）」「只显示前 30 个」
                        // 是写死的操作说明——按钮文字已经说了展开/收起，解释只是小字噪音。
                        Text(
                            if (expanded) "收起" else "展开全部 ${rows.size} 个",
                            style = Ty.caption(),
                        )
                    }
                }
            }
            Text(
                Plain.of(p.proposal.detail),
                style = Ty.caption(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // S256：条目级提案（goal.items.add/drop）也要能逐条核对——
            // 原来只有一段灰字「· 节点：3 条 …」，看不到同一个节点里**没采用**的是哪几条。
            // 这里给每个涉及的节点一行开关，展开就是 ✓/✗ 清单（与整批卡同一份 NodeItemsBlock）。
            if (!batch && !done && itemPicks.isNotEmpty()) {
                val pickList = itemPicks.entries.toList()
                val shownPicks = if (expanded || pickList.size <= 10) pickList else pickList.take(10)
                shownPicks.forEach { (title, ids) ->
                    val n = nodes.firstOrNull { it.title == title }
                    if (n != null) {
                        val open = openNode == title
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { openNode = if (open) null else title }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "$title · ${ids.size} 条",
                                style = Ty.caption(),
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                if (open) Icons.Default.ExpandLess else Icons.Default.ChevronRight,
                                contentDescription = if (open) "收起" else "展开",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        if (open) {
                            NodeItemsBlock(n, ids, Modifier.padding(start = 8.dp, bottom = 4.dp))
                        }
                    }
                }
                if (pickList.size > 10) {
                    TextButton(
                        onClick = { expanded = !expanded },
                        contentPadding = PaddingValues(0.dp),
                    ) {
                        Text(
                            if (expanded) "收起" else "展开全部 ${pickList.size} 个",
                            style = Ty.caption(),
                        )
                    }
                }
            }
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
                            PendingState.PLANNED -> "计划中"
                            PendingState.DONE -> Plain.of(p.result)
                            PendingState.SKIPPED -> "已跳过"
                            PendingState.FAILED -> Plain.of(p.result)
                            else -> ""
                        },
                        style = Ty.caption(),
                        color = stateColor,
                    )
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (batch) {
                        ActionPill(
                            text = if (create) "创建并加入选中的 ${picked.size} 个"
                            else "加入选中的 ${picked.size} 个",
                            tone = PillTone.PRIMARY,
                            enabled = picked.isNotEmpty(),
                            onClick = { onConfirm(picked.toList()) },
                        )
                    } else {
                        ActionPill(
                            text = "确认执行",
                            tone = PillTone.PRIMARY,
                            onClick = { onConfirm(emptyList()) },
                        )
                    }
                    ActionPill(text = "跳过", onClick = onSkip)
                }
                // S245：删掉「要细到每条陈述？补一句…」——这是写死的用法教学，
                // 想细到条目时直接跟 AI 说就会走到那条工具链，卡上不必先教一遍。
            }
        }
    }
}

/**
 * 整批卡默认铺几行（S201）。**只决定默认显示多少行，不决定加入多少**（S242）：
 * 勾选集合是全部行，折叠的那些也在里面——要排除就点「展开全部」逐行取消。
 */
private const val CARD_MAX_ROWS = 30

@Composable
private fun AgentIntro(
    notice: AgentTools.NoticeSummary? = null,
    onPick: (String) -> Unit,
    onMemory: () -> Unit,
) {
    val samples = listOf(
        "给这个库做一次结构体检，先说结论" to "graph.lint",
        "找出内容重复的节点，按可疑程度排序，别急着改" to "redundancy",
        "检查父子节点有没有内容重复，该收的收" to "overlap",
        // S201：目标补齐现在由 AI 自己调工具 → 批卡确认，这条要能被发现，
        // 否则用户还是只会去面板里手挑。
        "把新摄入的知识补进当前目标，缺的都列出来让我确认" to "goal.batch",
    )
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Spacer(Modifier.height(18.dp))
        // S245：空态只留一句「它不会偷偷改」。原来那句「查结构、找重复、读某个节点、
        // 提出改名与关系调整」是把能力清单写死在界面上，下面的「试试」已经各举了一条。
        Text(
            "所有改动先给你确认，确认前它碰不到磁盘。",
            style = Ty.body(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (notice != null) {
            RowItem(
                title = "系统建议：${notice.label}",
                onClick = { onPick("请调用 system.notices 查看系统建议，并依次帮我处理。") },
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.clip(Rd.inner),
            )
        }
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
        // S245：「它记得这个库的约定（在右上角「记忆」里…）」是写死的入口说明——
        // 右上角本来就写着「记忆」，再教一遍只是小字。删。
        // 下面「引用给 AI」那句保留：入口长在别的页面的长按上，不主动讲用户找不到（S128 的判定）。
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
 * 把磁盘会话列表与进程里的会话合并成要显示的列表（S258）。
 *
 * 为什么不能只显示磁盘列表：刚点「新对话」或第一轮还在跑的会话可能还没落盘
 * （落盘有 400ms 防抖 / 跑完才写），只读磁盘会让正在跑的那段从列表里消失。
 * 已经在内存里的会话则以内存为准——标题、回合数比磁盘新，磁盘只补时间/摘要元信息。
 */
internal fun effectiveSessions(
    disk: List<AgentSessionFile>,
    runtimes: List<AgentChatRuntime>,
    activeId: String,
): List<AgentSessionFile> {
    val byId = runtimes.associateBy { it.id }
    val diskIds = disk.map { it.id }.toSet()
    // 只在内存里的那段（当前新会话 / 还没存过盘）：排最上面
    val fresh = runtimes.filter { rt ->
        rt.id.isNotEmpty() && rt.id !in diskIds &&
            (rt.id == activeId || rt.turns.value.isNotEmpty() || rt.busy.value)
    }.map { rt ->
        AgentSessionFile(
            id = rt.id,
            title = rt.label,
            nodeTitle = rt.scopeNode.value.orEmpty(),
            createdAt = rt.createdAtState.value,
            updatedAt = rt.createdAtState.value,
            summarized = rt.summarized.value,
            summary = rt.summary.value,
            turns = rt.turns.value,
        )
    }
    val merged = disk.map { d ->
        val rt = byId[d.id] ?: return@map d
        if (rt.turns.value.isEmpty()) d
        else d.copy(
            title = rt.sessionTitle.value.ifBlank { AgentSessionStore.titleOf(rt.turns.value) },
            nodeTitle = rt.scopeNode.value.orEmpty(),
            summarized = rt.summarized.value,
            summary = rt.summary.value,
            turns = rt.turns.value,
        )
    }
    return fresh + merged
}

/**
 * 会话列表（S121；S258 接替「历史」按钮，成为顶栏唯一会话入口，像 ChatGPT 侧边栏）。
 *
 * 每行除了标题、时间、条数，还显示这段会话的**运行状态**：
 * 活跃 · Ns / 心跳停 Ns / 已完成 / 已停止 / 出错。
 * 状态来自 [AgentRunner.states] 的真实登记表，与时间心跳，不靠界面猜；
 * 并行跑的几段各自一行，点一行就切过去。
 *
 * 只有一个动作是新的：**打开**。其余（新建、删除）都是这个列表的附属动作。
 * 不做重命名之外的花样：标题取首条用户消息，改标题的收益远低于"多一步、还要想叫啥"。
 */
@Composable
private fun AgentHistorySheet(
    sessions: List<AgentSessionFile>,
    runtimes: List<AgentChatRuntime>,
    records: List<AgentRunner.RunRecord>,
    currentId: String,
    now: Long,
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
    // 磁盘 + 内存合并：正在跑/刚新建还没落盘的那段也在列表里（S258）
    val rows = effectiveSessions(sessions, runtimes, currentId)
    val shown = rows.filter { s ->
        val q = query.trim()
        q.isEmpty() || AgentSessionStore.searchText(s).contains(q, ignoreCase = true)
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
            if (rows.isNotEmpty()) {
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
                    if (rows.isEmpty()) "还没有存下来的会话。直接问它一件事，这一轮结束就会存下来。"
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
                // 轨迹回放（S123）：会话里存了每一步工具调用，列表先把它报出来，
                // 用户点进去展开步骤条就能复盘"它当时到底看了什么"
                val toolSteps = s.turns.sumOf { t ->
                    t.steps.count { it.name != "思考" && it.name != "格式" }
                }
                // 并行状态（S258）：运行登记表里有记录才显示，普通历史会话不硬加状态。
                // 极端时 busy=true 但登记表还没写进来，兜底显示「运行中」而不是空白。
                val rt = runtimes.firstOrNull { it.id == s.id }
                val badge = sessionBadge(records.firstOrNull { it.session == s.id }, now)
                    ?: if (rt?.busy?.value == true) RunBadge("运行中", RunTone.LIVE) else null
                val meta = (if (s.nodeTitle.isNotBlank()) "节点里的对话 · " else "") +
                    AgentSessionStore.humanTime(s.updatedAt) + " · ${s.turns.size} 条" +
                    (if (toolSteps > 0) " · ${toolSteps} 次工具" else "") +
                    (if (s.summary.isNotBlank()) " · 已压缩" else "")
                // M3 重构：自绘 Row + background + clickable → ListItem（RowItem 基元）。
                // 「当前这一条」原来只是底色不同，读屏听不出来；现在补上 selected 语义，
                // 底色走容器角色（Surface2.accent 选中 / 透明未选），不再 surfaceVariant 直铺。
                RowItem(
                    title = (if (current) "· " else "") + s.title.ifBlank { "新会话" },
                    supportingContent = {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            if (badge != null) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(badge.tone.color()),
                                    )
                                    Spacer(Modifier.width(5.dp))
                                    Text(
                                        badge.label,
                                        style = Ty.caption(),
                                        color = badge.tone.color(),
                                        fontWeight = badge.tone.weight(),
                                        maxLines = 1,
                                    )
                                }
                            }
                            Text(
                                meta,
                                style = Ty.caption(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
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
