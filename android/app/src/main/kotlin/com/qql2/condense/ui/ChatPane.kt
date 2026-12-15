package com.qql2.condense.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.qql2.condense.chat.AgentOps
import com.qql2.condense.chat.AgentPending
import com.qql2.condense.chat.AgentRunner
import com.qql2.condense.chat.AgentSessionFile
import com.qql2.condense.chat.AgentSessionStore
import com.qql2.condense.chat.AgentStep
import com.qql2.condense.chat.AgentTurn
import com.qql2.condense.chat.AiJobs
import com.qql2.condense.chat.ChatApi
import com.qql2.condense.chat.ChatConfig
import com.qql2.condense.chat.ChatDelta
import com.qql2.condense.chat.ChatMsg
import com.qql2.condense.chat.ChatResult
import com.qql2.condense.chat.CHAT_PRESETS
import com.qql2.condense.chat.ChatSettings
import com.qql2.condense.chat.Coach
import com.qql2.condense.chat.SkillUsage
import com.qql2.condense.chat.matchPreset
import com.qql2.condense.chat.presetModelFor
import com.qql2.condense.chat.PendingState
import com.qql2.condense.chat.isOnline
import com.qql2.condense.data.ChatStore
import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.KnowledgeStore
import com.qql2.condense.data.LibraryRoot
import com.qql2.condense.data.UsageEntry
import com.qql2.condense.data.UsageLog
import com.qql2.condense.haptic.Haptics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 节点对话在 [AgentRunner] 里的归属名（S212）。
 *
 * 停止按名字认人：节点里点停止只停这一炉，不会把 Agent 页那一炉误杀。
 * 与 [com.qql2.condense.chat.AgentChat.OWNER]（"Agent"）必须是两个不同的串。
 */
private const val NODE_OWNER = "节点对话"


/**
 * 节点里的对话（S4，S168 起**跑的是 Agent 引擎**）。
 *
 * 这里曾经是第二套 AI：单次请求、没有工具、提示词是费曼教练。
 * 用户要的是「节点里的 AI 和 Agent Tab 是同一个东西」——所以现在：
 *
 * - 引擎：`AgentRunner`（与 Agent Tab 同一份循环、同一套工具、同一道确认门）
 * - 提示词：`AgentPrompt` + 一段「你在哪个节点」的上下文（不另写提示词）
 * - 会话：`agent/node-sessions/<节点>.json`，与 Agent Tab 的会话列表分开存
 * - 提案：同一个 `PendingCard`，确认后同样走 `AgentOps.apply`
 *
 * 唯一保留的差异是**作用域**：默认对象是这个节点，需要看别处再用工具去查。
 * 这就是「同一套系统、两种入口」，不是两套实现。
 */
@Composable
fun ChatPane(
    node: CondenseNode,
    /** 全图快照：工具面（graph.search / node.read…）要读它 */
    nodes: List<CondenseNode> = emptyList(),
    /** 提案执行完要刷新快照，否则脑图上还是旧内容 */
    onReload: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val root = LibraryRoot.root(ctx)
    val nodesDir = KnowledgeStore.nodesDir(ctx)

    var cfg by remember { mutableStateOf(ChatSettings.load(ctx)) }
    var showSettings by remember { mutableStateOf(false) }
    var online by remember { mutableStateOf(isOnline(ctx)) }
    var draft by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val stream = rememberChatStream()
    var lastError by remember { mutableStateOf<String?>(null) }
    var copyNote by remember { mutableStateOf<String?>(null) }

    var turns by remember(node.title) { mutableStateOf(listOf<AgentTurn>()) }
    var summary by remember(node.title) { mutableStateOf("") }
    var summarized by remember(node.title) { mutableStateOf(0) }
    var storeErr by remember(node.title) { mutableStateOf<String?>(null) }
    var loaded by remember(node.title) { mutableStateOf(false) }
    /** 这一段对话第一次落盘的时间。会话列表按 updatedAt 排，必须是真的时间戳。 */
    var createdAt by remember(node.title) { mutableStateOf(0L) }

    /** 多选导出（S173）：同一个节点里换会话不会换 selection，所以 key 用节点名。 */
    val selection = rememberChatSelection(node.title)
    var selectTextId by remember(node.title) { mutableStateOf<Long?>(null) }

    /**
     * 导出勾选的几条。排版器与 Agent 页共用 [ChatExport]：两边的消息模型本来就是同一个
     * [AgentTurn]，只有气泡长得不一样。
     */
    fun exportSelected() {
        val picked = turns.filter { it.id in selection.selected }
        if (picked.isEmpty()) return
        ChatExport.share(
            ctx,
            ChatExport.fileName(node.title),
            ChatExport.markdown(node.title, "节点 · ${node.title}", picked),
        ).fold(
            onSuccess = {
                selection.exit()
                selectTextId = null
            },
            onFailure = { lastError = "导出失败：${it.message ?: it.javaClass.simpleName}" },
        )
    }

    val listState = rememberLazyListState()

    // 旧记录（ChatStore）**保留不读**：用户在 S168 选的是「旧文件留着，界面不再显示」。
    LaunchedEffect(node.title) {
        val s = withContext(Dispatchers.IO) { AgentSessionStore.loadNode(root, node.title) }
        turns = s?.turns.orEmpty()
        summary = s?.summary.orEmpty()
        summarized = s?.summarized ?: 0
        createdAt = s?.createdAt ?: 0L
        loaded = true
    }
    LaunchedEffect(Unit) { online = isOnline(ctx) }

    // 每轮变化后落盘（防抖 400ms）：一轮几十秒，攒到最后存 = 中途退出全丢
    LaunchedEffect(turns, summary, summarized) {
        if (!loaded) return@LaunchedEffect
        delay(400)
        val now = System.currentTimeMillis()
        if (createdAt == 0L) createdAt = now
        val ok = withContext(Dispatchers.IO) {
            AgentSessionStore.saveNode(
                root,
                node.title,
                AgentSessionFile(
                    title = node.title,
                    createdAt = createdAt,
                    // S173：没有时间戳的会话在「对话」Tab 里排不出先后、
                    // 显示成 1970 年——存的时候就得是真实的这一轮时间。
                    updatedAt = now,
                    turns = turns,
                    summary = summary,
                    summarized = summarized,
                ),
            )
        }
        storeErr = if (ok) null else "会话存不下来（磁盘写失败）"
    }

    LaunchedEffect(turns.size, busy) {
        if (turns.isNotEmpty()) {
            listState.animateScrollToItem(if (busy) turns.size else turns.size - 1)
        }
    }

    /** 提案确认：与 Agent Tab 同一条路（AgentOps.apply → 刷新快照）。 */
    fun applyPending(turnId: Long, index: Int, selected: List<String> = emptyList()) {
        val turn = turns.firstOrNull { it.id == turnId } ?: return
        val p = turn.pendings.getOrNull(index) ?: return
        if (p.state != PendingState.WAITING) return
        // 整批卡：只写用户在卡上勾着的（S201）
        val proposal = AgentOps.withSelection(p.proposal, selected)
        AiJobs.scope.launch {
            val applied = withContext(Dispatchers.IO) {
                runCatching { AgentOps.apply(proposal, nodesDir, root) }
            }
            val next = applied.getOrNull()
            val state = when {
                next == null -> PendingState.FAILED
                next.ok -> PendingState.DONE
                else -> PendingState.FAILED
            }
            val msg = next?.note.orEmpty().ifBlank {
                applied.exceptionOrNull()?.message ?: "执行失败"
            }
            turns = turns.map { t ->
                if (t.id != turnId) t
                else t.copy(
                    pendings = t.pendings.mapIndexed { i, q ->
                        if (i != index) q else q.copy(state = state, result = msg)
                    },
                )
            }
            if (state == PendingState.DONE) {
                onReload()
                Haptics.confirm(view)
            }
        }
    }

    fun skipPending(turnId: Long, index: Int) {
        turns = turns.map { t ->
            if (t.id != turnId) t
            else t.copy(
                pendings = t.pendings.mapIndexed { i, q ->
                    if (i != index) q else q.copy(state = PendingState.SKIPPED)
                },
            )
        }
    }

    fun send() {
        val text = draft.trim()
        if (text.isEmpty() || busy) return
        online = isOnline(ctx)
        if (!online) {
            lastError = "现在没有网络。对话需要联网（模型在远端），本机不缓存对话。"
            return
        }
        if (!cfg.configured) {
            showSettings = true
            return
        }
        draft = ""
        lastError = null
        busy = true
        Haptics.tick(ctx)
        val user = AgentTurn(AgentRunner.newTurnId(), "user", text)
        turns = turns + user
        val req = AgentRunner.RunRequest(
            cfg = cfg,
            libraryRoot = root,
            libraryLabel = node.title,
            task = text,
            turns = turns,
            planOnly = false,
            summary = summary,
            summarized = summarized,
            nodes = nodes,
            // 节点对话也能跨库（S204）：同一套 lib.*，只是作用域默认在这个节点
            libraries = {
                LibraryRoot.libraries(ctx)
                    .map { com.qql2.condense.chat.AgentTools.LibRef(it.label, it.root) }
            },
            scope = AgentRunner.NodeScope(node.title, Coach.buildContext(node)),
            usageTagPrefix = "节点对话",
            // 节点对话是另一路：停止只停它，不会把 Agent 页那一炉误杀（S212）
            owner = NODE_OWNER,
            usageNote = node.title.take(24),
        )
        val sink = object : AgentRunner.RunSink {
            override fun onResetStream() = stream.reset()
            override fun onDelta(delta: ChatDelta) = stream.onDelta(delta)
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
                        note = node.title.take(24),
                    ),
                )
            }
        }
        AiJobs.scope.launch {
            try {
                val out = AgentRunner.run(req, sink)
                summary = out.summary
                summarized = out.summarized
                out.error?.let { lastError = it }
                if (out.error == null) {
                    // 停止也留一条回合（S212）：已收到的正文接上「已停止」，不白等
                    turns = turns + if (out.stopped) {
                        out.turn.copy(text = AgentRunner.stoppedTurnText(stream.state.text))
                    } else {
                        out.turn
                    }
                }
            } finally {
                busy = false
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        if (!online) {
            NoticeBar("没有网络，对话不可用。对话本身需要联网，本地只保证读和复习。")
        } else if (!cfg.configured) {
            NoticeBar(
                "还没配置模型 Key。手机直连模型网关，不经过电脑。",
                action = "去配置",
                onAction = { showSettings = true },
            )
        }
        storeErr?.let { NoticeBar("对话存档有问题：$it") }
        copyNote?.let { NoticeBar(it) }

        Box(Modifier.weight(1f)) {
            if (turns.isEmpty()) {
                EmptyChat(node)
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    overscrollEffect = null,
                ) {
                    itemsIndexed(turns) { _, t ->
                        if (t.role == "user") {
                            Bubble(
                                m = ChatMsg("user", t.text),
                                body = t.text,
                                proposals = emptyList(),
                                onCopied = {},
                                onQuote = { text ->
                                    val plain = text.replace("**", "").replace("`", "")
                                    val q = if (plain.length > 200) plain.take(200) + "…" else plain
                                    draft = if (draft.isBlank()) {
                                        "> " + q.replace("\n", "\n> ") + "\n\n"
                                    } else {
                                        draft + "\n> " + q.replace("\n", "\n> ") + "\n\n"
                                    }
                                },
                                onApply = {},
                                selectionActive = selection.active,
                                selected = t.id in selection.selected,
                                onLongPress = { selection.start(t.id) },
                                onToggleSelect = { selection.toggle(t.id) },
                                selectText = selectTextId == t.id,
                                onSelectText = {
                                    selectTextId = if (selectTextId == t.id) null else t.id
                                },
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Bubble(
                                    m = ChatMsg("assistant", t.text),
                                    body = t.text,
                                    proposals = emptyList(),
                                    onCopied = {
                                        copyNote = "已复制"
                                    },
                                    onQuote = { text ->
                                        val plain = text.replace("**", "").replace("`", "")
                                        val q = if (plain.length > 200) plain.take(200) + "…" else plain
                                        draft = "> " + q.replace("\n", "\n> ") + "\n\n"
                                    },
                                    onApply = {},
                                    selectionActive = selection.active,
                                    selected = t.id in selection.selected,
                                    onLongPress = { selection.start(t.id) },
                                    onToggleSelect = { selection.toggle(t.id) },
                                    selectText = selectTextId == t.id,
                                    onSelectText = {
                                        selectTextId = if (selectTextId == t.id) null else t.id
                                    },
                                )
                                if (t.steps.isNotEmpty()) StepStrip(t.steps, SkillUsage.of(t))
                                t.pendings.forEachIndexed { i, p ->
                                    PendingCard(
                                        p = p,
                                        onConfirm = { sel -> applyPending(t.id, i, sel) },
                                        onSkip = { skipPending(t.id, i) },
                                        nodes = nodes,
                                    )
                                }
                            }
                        }
                    }
                    if (busy) {
                        item { LiveStreamCard(stream.state) }
                    }
                }
            }
        }

        lastError?.let { err ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    err,
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { lastError = null }) { Text("知道了") }
            }
        }

        // 多选导出条（S173）：贴输入区，和 Agent 页同一条（共用 ChatSelectionBar）。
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

        ChatComposer(
            value = draft,
            onValueChange = { draft = it },
            onSend = { send() },
            busy = busy,
            placeholder = "问这个节点，或者让它改（提案会先给你确认）…",
            // 两处对话同一套手感：等的时候那颗键就是停止键（S212）
            onStop = { AgentRunner.stop(NODE_OWNER) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { send() }),
        )
    }

    if (showSettings) {
        SettingsDialog(
            cfg = cfg,
            onDismiss = { showSettings = false },
            onSave = { c ->
                ChatSettings.save(ctx, c)
                cfg = c
                showSettings = false
            },
        )
    }
}


@Composable
private fun NoticeBar(text: String, action: String? = null, onAction: (() -> Unit)? = null) {
    // 提示条 = M3 Surface + secondaryContainer 容器角色（底色与 contentColor 一起给）。
    // 它是页面里的一行内联提示、不是浮层，所以不换成 SnackbarHost：
    // Snackbar 会自己排队、自己消失，而这里的每一条都绑着上层的状态（online / cfg / storeErr…）。
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text,
                style = Ty.caption(),
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.weight(1f),
            )
            if (action != null && onAction != null) {
                TextButton(onClick = onAction) { Text(action, style = MaterialTheme.typography.labelSmall) }
            }
        }
    }
}

@Composable
private fun EmptyChat(node: CondenseNode) {
    Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // 文案用 android-dev 的「问这个节点」（S168 起这颗对话是问答引擎，不是教练）；
        // 也不用再补 fontWeight —— Ty.section() 已经捆了 SemiBold。
        Text("问这个节点", style = Ty.section())
        // S245：删掉「它和 Agent 用的是同一个引擎：能查全库，也能改」这串写死的自夸，
        // 只留产品承诺（改动要先确认）——用户关心的是「会不会偷偷改」，不是内部实现。
        Text(
            "改动先给一张卡，确认才落盘。",
            style = Ty.body(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))

    }
}

/**
 * 「教练在想」的三个点（S28）。
 *
 * 为什么不是转圈：转圈只说明「在忙」，说不清「谁在忙」。三点从左往右依次亮、
 * 起点与气泡左边对齐，读起来就是「这段对话正在生成」。
 *
 * 这也不是纯装饰：等十几秒的时候，静止的界面会被当成卡死——
 * 一个会呼吸的东西就是「还活着」的证据。
 */
@Composable
private fun Bubble(
    m: ChatMsg,
    body: String,
    proposals: List<com.qql2.condense.chat.WriteProposal>,
    onCopied: () -> Unit,
    onQuote: (String) -> Unit,
    onApply: (com.qql2.condense.chat.WriteProposal) -> Unit,
    // ── 多选导出（S173）：与 Agent 页同一套手势与勾选框 ──
    selectionActive: Boolean = false,
    selected: Boolean = false,
    onLongPress: () -> Unit = {},
    onToggleSelect: () -> Unit = {},
    selectText: Boolean = false,
    onSelectText: () -> Unit = {},
) {
    val mine = m.role == "user"
    val ctx = LocalContext.current
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    // 点「⋯」后原地展开动作行（不用下拉菜单：弹窗锚点在这套嵌套结构里会算错）
    var actions by remember { mutableStateOf(false) }
    // 新消息淡入 + 上移 6dp。用 key 记住「这条已经进过场」，
    // 否则每次重组（比如打字导致的状态变化）都会重放一次进场动画。
    var inOnce by remember(m) { mutableStateOf(false) }
    LaunchedEffect(m) { inOnce = true }
    // 长按：不在多选态时进入多选；已经多选时切换这一条（S173）。
    // 选字改成「⋯」里的显式开关，理由见 ChatExport 顶部注释。
    val tap = Modifier.combinedClickable(
        interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
        indication = null,
        onClick = { if (selectionActive) onToggleSelect() },
        onLongClick = { if (selectionActive) onToggleSelect() else onLongPress() },
    )
    Row(
        Modifier
            .fillMaxWidth()
            .enterFrom(inOnce, distanceDp = 6f),
        horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selectionActive) SelectionSlot(selected, onToggleSelect)
        // 气泡 = M3 Surface：圆角走 Rd.inner（M3 medium），底色走容器角色——
        // 自己的话 primaryContainer，教练的话 surfaceContainerHigh（原来是 surfaceVariant）。
        Surface(
            modifier = Modifier.widthIn(max = 300.dp).then(tap),
            shape = Rd.inner,
            color = if (mine) MaterialTheme.colorScheme.primaryContainer else Surface2.inset(),
            contentColor = if (mine) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                // **长按可选、可复制**（S67）。
                //
                // 之前这段文字是「死」的：AI 讲了一段想摘一句，只能整屏截图。
                // SelectionContainer 给的是系统那套选择手柄 + 复制/全选浮条——
                // 不做自绘工具条，系统的跨 App 习惯比自造的好用。
                //
                // S173 起长按改归多选导出，选择器只在「⋯」→「选字」打开的那一条上挂：
                // 同一个像素不能让给两个手势，而多选是这个功能的入口。
                val text: @Composable () -> Unit = {
                    // 只有 AI 侧按 markdown 渲染：学生自己打的 `2 * 3`、`max_tokens` 是正常文本，
                    // 按 markdown 解释成强调是纯伤害（PC 端同一条判断）。
                    Text(
                        if (mine) AnnotatedString(body) else MiniMd.render(body),
                        style = Ty.row(),
                        color = if (mine) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                    )
                }
                if (selectText) SelectionContainer { text() } else text()
                // 写入提案（S68）：AI 已经想好怎么融合，但写盘要人点头。
                // 按钮上直接写清「会覆盖几条」——不写清楚的确认框，用户只会盲点。
                proposals.forEach { prop ->
                    // 整块可点 → M3 Card(onClick=)：命中区/涟漪/禁用态由规范给。
                    // 底色用 primaryContainer 容器角色（原来是 primary 叠 12% 半透明），
                    // 提案只出现在教练气泡里，容器角色是实色、动态取色下也站得住。
                    Card(
                        onClick = { onApply(prop) },
                        modifier = Modifier.padding(top = Sp.sm).fillMaxWidth(),
                        shape = Rd.small,
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    ) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (prop.absorbs.isEmpty()) "写入正文" else "写入正文 · 覆盖 ${prop.absorbs.size} 条",
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.weight(1f),
                            )
                            // 装饰性图标：左边的文字已经把动作说清了，读屏不重复念
                            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null)
                        }
                    }
                }

                // 整条的动作：长按选词是「挑一句」，这里是「整段拿走」。
                //
                // **不用 DropdownMenu**（S69 修）：它在这套「全屏 Dialog + 底部抽屉 +
                // LazyColumn」的组合里算错锚点，弹到了屏幕左上角——离那枚「⋯」有半屏远，
                // 手指得横跨过去点。改成**原地展开**：点 ⋯ 就在气泡里长出一行按钮，
                // 位置永远贴着它所属的那条消息，也不会有弹窗盖住正文。
                Row(
                    Modifier.fillMaxWidth().padding(top = 2.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 「收起」这类次要动作的颜色：气泡里没有第二档 on 色，用容器自己的 on 色，
                    // 不再叠 55% 半透明（静态分层走角色，不走 alpha）
                    val dim = if (mine) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    if (!actions) {
                        IconAction(
                            icon = Icons.Default.MoreHoriz,
                            contentDescription = "更多操作",
                            onClick = { actions = true },
                        )
                    } else {
                        // 三个动作都是 M3 TextButton：原来 Text + clickable 的命中区只有字那么高，
                        // 补到 48dp 的最小点击目标
                        TextButton(
                            onClick = {
                                actions = false
                                clipboard.setText(AnnotatedString(m.text))
                                Haptics.tick(ctx)
                                onCopied()
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(
                                "复制",
                                style = Ty.caption(),
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        TextButton(
                            onClick = {
                                actions = false
                                onQuote(m.text)
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(
                                "引用",
                                style = Ty.caption(),
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        TextButton(
                            onClick = {
                                actions = false
                                onSelectText()
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(
                                if (selectText) "退出选字" else "选字",
                                style = Ty.caption(),
                                color = dim,
                            )
                        }
                        TextButton(
                            onClick = { actions = false },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("收起", style = Ty.caption(), color = dim)
                        }
                    }
                }
            }
        }
    }
}

/**
 * 模型设置（S62）。**两处共用这一份**：脑图对话里的“设置”，和数据页设置卡的「模型」。
 *
 * 原来只有对话里能进——用户在数据页被提示「还没配模型：先在脑图里打开一个节点的对话」时，
 * 得先找到那条路。提取、AI 起名、对话全都依赖这个 Key，它应该待在「设置」里。
 */
@Composable
internal fun SettingsDialog(cfg: ChatConfig, onDismiss: () -> Unit, onSave: (ChatConfig) -> Unit) {
    var endpoint by remember { mutableStateOf(cfg.endpoint) }
    var key by remember { mutableStateOf(cfg.apiKey) }
    var model by remember { mutableStateOf(cfg.model) }
    // 三个输入框：走 ImeSafeAlertDialog，键盘弹起时整体留在键盘上方（S165）
    ImeSafeAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("模型设置", style = MaterialTheme.typography.headlineSmall) },
        confirmButton = {
            TextButton(onClick = { onSave(ChatConfig(endpoint, key, model)) }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "提取、对话、AI 起名都走这个 Key。只存在这台手机上，不经过任何服务器 —— " +
                    "手机直连模型网关，电脑关机也能用。",
                style = Ty.caption(),
            )
            // S232：域名不该让人手打。Packycode 换过一次域名（packyapi → api.fan），
            // 打错一个字母的后果是「网络异常」，看不出是地址写错了。
            // 点一下就把地址填好；下面的输入框仍然可以手改，不在列表里的网关照旧手填。
            Text(
                "快捷预设",
                style = Ty.caption(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val hit = matchPreset(endpoint)
                CHAT_PRESETS.forEach { preset ->
                    FilterChip(
                        selected = hit?.id == preset.id,
                        onClick = {
                            endpoint = preset.endpoint
                            model = presetModelFor(model, preset)
                        },
                        label = { Text(preset.label, style = Ty.caption()) },
                    )
                }
            }
            matchPreset(endpoint)?.let { p ->
                Text(
                    p.note,
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedTextField(
                value = endpoint,
                onValueChange = { endpoint = it },
                label = { Text("接口地址") },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall,
            )
            OutlinedTextField(
                value = key,
                onValueChange = { key = it },
                label = { Text("API Key") },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall,
            )
            OutlinedTextField(
                value = model,
                onValueChange = { model = it },
                label = { Text("模型") },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
