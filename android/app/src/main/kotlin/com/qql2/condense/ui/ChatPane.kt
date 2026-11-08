package com.qql2.condense.ui

import com.qql2.condense.data.UsageLog
import com.qql2.condense.data.UsageEntry
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.qql2.condense.chat.AiJobs
import com.qql2.condense.chat.ChatApi
import com.qql2.condense.chat.ChatConfig
import com.qql2.condense.chat.ChatMsg
import com.qql2.condense.chat.ChatResult
import com.qql2.condense.chat.ChatSettings
import com.qql2.condense.chat.Coach
import com.qql2.condense.chat.isOnline
import com.qql2.condense.data.ChatStore
import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.KnowledgeStore
import com.qql2.condense.haptic.Haptics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 对话页（S4）。
 *
 * 三件事按用户定的约束落实：
 * 1. **不依赖外部服务器**：直接连模型网关（自己的 key 存在本机），不经过 PC。
 * 2. **没网就不能用**，而且要说清为什么——不做排队待发。
 *    「以为发出去了其实在等」比明确不可用更糟：用户会以为模型在思考。
 * 3. **没配 key 就引导配置**，而不是发出去再报错。
 */
@Composable
fun ChatPane(
    node: CondenseNode,
    /**
     * 口述入正文：(这段话, 要覆盖的旧陈述 id, 复习问句)。
     * 问句是**这条陈述的题目**（S74）——没有它，卡在复习里就没题可露。
     */
    onSpeak: suspend (String, List<String>, String?) -> com.qql2.condense.data.SpeakResult =
        { _, _, _ -> com.qql2.condense.data.SpeakResult("noop", 0, 0) },
    /**
     * 交给 Agent（S125）：节点对话与 Agent 的**单向交接**。
     *
     * 不替换 ChatPane，也不合并两套引擎：这里是费曼教练（要逼你自己说），
     * 那边是工具循环（要替你动手）。合并会丢掉前者。
     * 只把"从某个节点出发"这件事带过去，过去之后由 Agent 自己 node.read 取数。
     */
    onHandoff: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    var cfg by remember { mutableStateOf(ChatSettings.load(ctx)) }
    var showSettings by remember { mutableStateOf(false) }
    var online by remember { mutableStateOf(isOnline(ctx)) }
    var draft by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var lastError by remember { mutableStateOf<String?>(null) }
    // 「入正文」的结果提示。与 lastError 分开：这不是错误，是一条告知（第几条陈述是你的话）
    var speakNote by remember { mutableStateOf<String?>(null) }
    // 复制成功的短暂提示：复制是无声动作，不给反馈用户会怀疑「刚才点到了吗」
    var copyNote by remember { mutableStateOf<String?>(null) }
    // 「入正文」前先让用户决定：这段话覆盖了哪些旧陈述（Web 端 v0.9.37 的去重动作）。
    // pendingText 非空时弹选择框；absorbSel 是勾中的脚注 id。
    var pendingText by remember { mutableStateOf<String?>(null) }
    // 这条陈述的复习问句（S74）。AI 提案会自带一条；自己手打的留空，可在确认框里补。
    // **必须和陈述同一次写盘**：写进去之后脚注第一行就是它，复习卡才有题可露。
    var pendingQuestion by remember { mutableStateOf<String?>(null) }
    var absorbSel by remember { mutableStateOf<Set<String>>(emptySet()) }
    // tick 是「历史刚加载完」的重组触发器。`ChatStore.of()` 给的是普通 ArrayList，
    // 往里加元素**不会**让 Compose 重组——不清不楚地改了数据、界面没动，
    // 表现就是「存档读到了但不显示」。加一个自增版本号，最省事也最不容易误会。
    var tick by remember(node.title) { mutableStateOf(0) }
    val msgs = remember(node.title, tick) { ChatStore.of(node.title) }
    var storeErr by remember(node.title) { mutableStateOf<String?>(null) }
    // 进对话就把磁盘上的历史拉回来（IO 线程）。没聊过时读不到是正常的，不提示。
    LaunchedEffect(node.title) {
        withContext(Dispatchers.IO) {
            ChatStore.ensureLoaded(KnowledgeStore.nodesDir(ctx), node.title)
        }
        storeErr = ChatStore.lastError
        tick++
    }
    // 进来先重算一次联网状态：用户可能刚切完飞行模式
    LaunchedEffect(Unit) { online = isOnline(ctx) }

    val listState = rememberLazyListState()
    LaunchedEffect(msgs.size, busy) {
        if (msgs.isNotEmpty()) {
            // 忙碌时最后一项是「在想」气泡，要跟着它滚——否则新出现的等待提示在屏幕外，
            // 用户只看到发送键变灰，以为没发出去。
            listState.animateScrollToItem(if (busy) msgs.size else msgs.size - 1)
        }
    }

    /**
     * 把输入框这段话**直接入正文**（不经 AI）。
     *
     * Web 端是「AI 整理成陈述 → 用户确认」两步；手机端先做最短闭环：
     * 你自己总结、自己入库。整理那一步等 organize 的提示词也下沉了再补。
     */
    /** 提交入库。`absorbs` 非空 = 覆盖（旧陈述离场，历史挂到新陈述下）。 */
    fun commitSpeak(text: String, absorbs: List<String>, question: String?) {
        if (busy) return
        busy = true
        lastError = null
        speakNote = null
        AiJobs.scope.launch {
            try {
            runCatching { withContext(Dispatchers.IO) { onSpeak(text, absorbs, question) } }
                .onSuccess { r ->
                    draft = ""
                    speakNote = when {
                        r.isNoop -> "这句话已经在正文里了（无操作）"
                        r.absorbed > 0 -> "已入正文：并入 ${r.absorbed} 条旧陈述"
                        question.isNullOrBlank() ->
                            "已入正文：第 ${r.statements} 条。没写问句 —— 复习时这条只能展开自己核对"
                        else -> "已入正文：现在第 ${r.statements} 条陈述是你的话，节点 → 你的"
                    }
                    Haptics.confirm(view)
                }
                .onFailure { lastError = "入正文失败：${it.message ?: it.javaClass.simpleName}" }
            } finally {
                busy = false
            }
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
        msgs.add(ChatMsg("user", text))
        busy = true
        Haptics.tick(ctx)
        // **先把"我问了"落盘**（S92）：原来只在整个往返结束后才 save，
        // 切后台被杀 / 切页取消时，这句问话连存档都没有，回来像没问过。
        AiJobs.scope.launch {
            withContext(Dispatchers.IO) { ChatStore.save(KnowledgeStore.nodesDir(ctx), node.title) }
        }
        // 挂进程级作用域（S92）：切到别的标签页会把 ChatPane 整个 dispose，
        // 用 rememberCoroutineScope 时请求会被连带取消——用户等到一半回来什么都没有。
        AiJobs.scope.launch {
            val history = msgs.dropLast(1).takeLast(10)
            val api = ChatApi(cfg.endpoint, cfg.apiKey, cfg.model)
            val system = Coach.SYSTEM_PROMPT + "\n\n===== 上下文 =====\n" + Coach.buildContext(node)
            // **必须切到 IO**：scope.launch 默认跑在主线程上，直接发请求会抛
            // NetworkOnMainThreadException，而它的 message 是 null——界面上只会看到
            // 「请求出错：null」这种毫无信息量的提示（实测踩到）。
            val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                api.chat(system, history, text)
            }
            // 记账（S34）：成功失败都记——失败的请求在网关那侧通常也计费了
            UsageLog.append(
                ctx,
                UsageEntry(
                    ts = System.currentTimeMillis(),
                    tag = "对话",
                    model = cfg.model,
                    inTok = (r as? ChatResult.Ok)?.inTokens ?: 0,
                    outTok = (r as? ChatResult.Ok)?.outTokens ?: 0,
                    ok = r is ChatResult.Ok,
                    note = node.title,
                ),
            )
            when (r) {
                is ChatResult.Ok -> {
                    msgs.add(ChatMsg("assistant", r.reply))
                    Haptics.confirm(view)
                    // 每轮落盘：一次对话几十秒，用户随时可能切走或杀进程。
                    // 攒到最后再存 = 中途退出全丢。
                    withContext(Dispatchers.IO) {
                        ChatStore.save(KnowledgeStore.nodesDir(ctx), node.title)
                    }
                }
                is ChatResult.Fail -> {
                    // 失败不写进对话历史：那是错误，不是教练说的话。
                    // 但也绝不能静默——用户点发送后什么都没发生，是最差的体验。
                    lastError = r.reason
                    // 用户那句已经进了列表，也要存下来——否则「我问了但没答」这句会消失
                    withContext(Dispatchers.IO) {
                        ChatStore.save(KnowledgeStore.nodesDir(ctx), node.title)
                    }
                }
            }
        }.also { job ->
            // busy 必须在 finally 里复位（S92）：异常/取消时也要回到可用状态，
            // 否则整个对话面板永久卡在"正在回…"
            job.invokeOnCompletion { busy = false }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            ActionPill(text = "交给 Agent", onClick = onHandoff)
        }
        if (!online) {
            NoticeBar("没有网络，对话不可用。对话本身需要联网，本地只保证读和复习。")
        } else if (!cfg.configured) {
            NoticeBar(
                "还没配置模型 Key。手机直连模型网关，不经过电脑。",
                action = "去配置",
                onAction = { showSettings = true },
            )
        }

        // 存档读/写失败必须说出来：对话还在屏幕上，用户以为存住了，下次打开却是空的。
        storeErr?.let { NoticeBar("对话存档有问题：$it") }
        speakNote?.let { NoticeBar(it) }
        copyNote?.let { NoticeBar(it) }

        Box(Modifier.weight(1f)) {
            if (msgs.isEmpty()) {
                EmptyChat(node)
            } else {
                // overscrollEffect = null：与陈述/关系两个列表一致——
                // 回弹会把「滑到底之后剩下的位移」吃掉，抽屉就分不清「到底了」和「滑不动」
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    overscrollEffect = null,
                ) {
                    itemsIndexed(msgs) { _, m ->
                        // AI 的回复里可能带 ```condense 提案块：把它从正文里摘掉，
                        // 换成气泡下面的一颗「写入正文」按钮（S68）。
                        // 学生自己的话不解析——万一他手打了一段 JSON，也只当普通文本。
                        val split = if (m.role == "user") {
                            m.text to emptyList<com.qql2.condense.chat.WriteProposal>()
                        } else {
                            com.qql2.condense.chat.Proposals.split(m.text)
                        }
                        Bubble(
                            m,
                            body = split.first,
                            proposals = split.second,
                            onApply = { prop ->
                                // 只认这个节点里真实存在的脚注 id：模型可能编、也可能
                                // 引用了已经被覆盖掉的旧 id。多选框中不存在的那几条直接丢。
                                val known = node.statements.map { it.footnoteId }.toSet()
                                absorbSel = prop.absorbs.filter { it in known }.toSet()
                                pendingQuestion = prop.question
                                pendingText = prop.text
                            },
                            onCopied = {
                                copyNote = "已复制"
                                scope.launch {
                                    delay(1400)
                                    copyNote = null
                                }
                            },
                            onQuote = { text ->
                                // 引用整段会很长：只取前 200 字，够定位是哪一段，
                                // 剩下的交给「你指的是这里吗」这种追问
                                // 引用的是「人话」，不是 markdown 源码：`**粗体**`、`` `代码` ``
                                // 这些标记进到输入框里只是噪音，模型照样看得懂去掉后的文字
                                val plain = text.replace("**", "").replace("`", "")
                                val q = if (plain.length > 200) plain.take(200) + "…" else plain
                                draft = if (draft.isBlank()) {
                                    "> " + q.replace("\n", "\n> ") + "\n\n"
                                } else {
                                    draft + "\n> " + q.replace("\n", "\n> ") + "\n\n"
                                }
                            },
                        )
                    }
                    if (busy) {
                        item { TypingBubble() }
                    }
                }
            }
            // 角落里的小转圈去掉了（S28）：列表底部已经有「教练在想」的气泡，
            // 两处在说同一件事，而且转圈在顶右、气泡在底中——视线要跳两次。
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

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("用自己的话说一遍…", style = MaterialTheme.typography.bodySmall) },
                textStyle = TextStyle(fontSize = MaterialTheme.typography.bodyMedium.fontSize),
                maxLines = 4,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
            )
            Spacer(Modifier.width(4.dp))
            // 次要动作：把这段话写成你的陈述（不经 AI）。放在发送左边，
            // 因为它比发送少见，但比「切到设置再操作」近得多——口述是学习的主动作。
            TextButton(
                onClick = {
                    val t = draft.trim()
                    if (t.isNotEmpty()) {
                        pendingText = t
                        pendingQuestion = null
                        absorbSel = emptySet()
                    }
                },
                enabled = !busy && draft.isNotBlank(),
            ) { Text("入正文") }
            Spacer(Modifier.width(4.dp))
            Button(onClick = { send() }, enabled = !busy && draft.isNotBlank()) { Text("发送") }
        }
    }

    // 「入正文」确认框：先选这段理解覆盖了哪些旧陈述（Web 端 v0.9.37 的去重动作）。
    // 不选 = 纯追加，一个旧陈述都不动；选了 = 覆盖：它们离场，来历与构建历史挂到新陈述下。
    pendingText?.let { text ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pendingText = null },
            title = { Text("入正文") },
            text = {
                Column {
                    Text(
                        text,
                        style = Ty.body(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    // 复习问句（S74）：这张卡在复习里露的就是这一行。
                    // 空的也能写进去，但那条陈述以后只能「展开自己核对」——所以放在这里
                    // 让人看见、也让人当场补一句，而不是等到复习时才发现没题。
                    Text(
                        "复习问句（复习卡折叠时只露这一句）",
                        style = Ty.caption(),
                        modifier = Modifier.padding(top = 10.dp, bottom = 4.dp),
                    )
                    OutlinedTextField(
                        value = pendingQuestion.orEmpty(),
                        onValueChange = { pendingQuestion = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = {
                            Text(
                                "留空 = 复习时没有题目；自己写一句也行",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        },
                        textStyle = TextStyle(fontSize = MaterialTheme.typography.bodyMedium.fontSize),
                        singleLine = true,
                        maxLines = 1,
                    )
                    if (node.statements.isEmpty()) {
                        Text(
                            "这个节点还没有陈述，会直接加第一条。",
                            style = Ty.caption(),
                            modifier = Modifier.padding(top = 10.dp),
                        )
                    } else {
                        Text(
                            "这段话覆盖了哪几条旧陈述？（不选 = 只追加，一条都不动）",
                            style = Ty.caption(),
                            modifier = Modifier.padding(top = 10.dp, bottom = 4.dp),
                        )
                        node.statements.forEach { st ->
                            val on = absorbSel.contains(st.footnoteId)
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        absorbSel = if (on) absorbSel - st.footnoteId
                                        else absorbSel + st.footnoteId
                                    }
                                    .padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                androidx.compose.material3.Checkbox(
                                    checked = on,
                                    onCheckedChange = null,
                                )
                                Text(
                                    st.text.take(40) + if (st.text.length > 40) "…" else "",
                                    style = Ty.caption(),
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Text(
                    if (absorbSel.isEmpty()) "入正文" else "覆盖 ${absorbSel.size} 条并入正文",
                    modifier = Modifier
                        .clickable {
                            val t = text
                            val q = pendingQuestion
                            pendingText = null
                            pendingQuestion = null
                            draft = ""
                            commitSpeak(t, absorbSel.toList(), q)
                        }
                        .padding(8.dp),
                    color = MaterialTheme.colorScheme.primary,
                )
            },
            dismissButton = {
                Text("取消", modifier = Modifier.clickable { pendingText = null }.padding(8.dp))
            },
        )
    }

    if (showSettings) {
        SettingsDialog(
            cfg = cfg,
            onDismiss = { showSettings = false },
            onSave = {
                ChatSettings.save(ctx, it)
                cfg = ChatSettings.load(ctx)
                showSettings = false
            },
        )
    }
}

@Composable
private fun NoticeBar(text: String, action: String? = null, onAction: (() -> Unit)? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.secondaryContainer)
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

@Composable
private fun EmptyChat(node: CondenseNode) {
    Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("跟教练说说你的理解", style = Ty.section(), fontWeight = FontWeight.SemiBold)
        Text(
            "他会先判定你哪句对、哪句错，再给正确答案——不会只反问你。" +
                "他说的话不会自动写进你的知识库，要入库得你自己动手。",
            style = Ty.body(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "这个节点有 ${node.statements.size} 条陈述，教练能看到它们的依据原文。",
            style = Ty.caption(),
        )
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
private fun TypingBubble() {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val t = rememberInfiniteTransition(label = "typing")
    Row(
        Modifier
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        listOf(0, 160, 320).forEach { offset ->
            val a by t.animateFloat(
                initialValue = 0.28f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(620, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Reverse,
                    initialStartOffset = StartOffset(offset),
                ),
                label = "dot$offset",
            )
            Box(
                Modifier
                    .size(6.dp)
                    .graphicsLayer {
                        alpha = a
                        scaleX = 0.75f + 0.35f * a
                        scaleY = 0.75f + 0.35f * a
                    }
                    .background(color, CircleShape),
            )
        }
    }
}

@Composable
private fun Bubble(
    m: ChatMsg,
    body: String,
    proposals: List<com.qql2.condense.chat.WriteProposal>,
    onCopied: () -> Unit,
    onQuote: (String) -> Unit,
    onApply: (com.qql2.condense.chat.WriteProposal) -> Unit,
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
    Row(
        Modifier
            .fillMaxWidth()
            .enterFrom(inOnce, distanceDp = 6f),
        horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
    ) {
        Box(
            Modifier
                .widthIn(max = 300.dp)
                .background(
                    if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                    RoundedCornerShape(14.dp),
                )
                .padding(horizontal = 12.dp, vertical = 9.dp),
        ) {
            Column {
                // **长按可选、可复制**（S67）。
                //
                // 之前这段文字是「死」的：AI 讲了一段想摘一句，只能整屏截图。
                // SelectionContainer 给的是系统那套选择手柄 + 复制/全选浮条——
                // 不做自绘工具条，系统的跨 App 习惯比自造的好用。
                androidx.compose.foundation.text.selection.SelectionContainer {
                    // 只有 AI 侧按 markdown 渲染：学生自己打的 `2 * 3`、`max_tokens` 是正常文本，
                    // 按 markdown 解释成强调是纯伤害（PC 端同一条判断）。
                    Text(
                        if (mine) androidx.compose.ui.text.AnnotatedString(body) else MiniMd.render(body),
                        style = Ty.row(),
                        color = if (mine) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                    )
                }
                // 写入提案（S68）：AI 已经想好怎么融合，但写盘要人点头。
                // 按钮上直接写清「会覆盖几条」——不写清楚的确认框，用户只会盲点。
                proposals.forEach { prop ->
                    Row(
                        Modifier
                            .padding(top = 8.dp)
                            .fillMaxWidth()
                            .background(
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                                RoundedCornerShape(10.dp),
                            )
                            .clickable { onApply(prop) }
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            if (prop.absorbs.isEmpty()) "写入正文" else "写入正文 · 覆盖 ${prop.absorbs.size} 条",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "→",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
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
                    val dim = (if (mine) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }).copy(alpha = 0.55f)
                    if (!actions) {
                        Text(
                            "⋯",
                            style = Ty.caption(),
                            color = dim,
                            modifier = Modifier
                                .clickable { actions = true }
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    } else {
                        Text(
                            "复制",
                            style = Ty.caption(),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clickable {
                                    actions = false
                                    clipboard.setText(androidx.compose.ui.text.AnnotatedString(m.text))
                                    Haptics.tick(ctx)
                                    onCopied()
                                }
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                        Text(
                            "引用",
                            style = Ty.caption(),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clickable {
                                    actions = false
                                    onQuote(m.text)
                                }
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                        Text(
                            "收起",
                            style = Ty.caption(),
                            color = dim,
                            modifier = Modifier
                                .clickable { actions = false }
                                .padding(start = 6.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                        )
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
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("模型设置") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "提取、对话、AI 起名都走这个 Key。只存在这台手机上，不经过任何服务器 —— " +
                        "手机直连模型网关，电脑关机也能用。",
                    style = Ty.caption(),
                )
                OutlinedTextField(
                    value = endpoint,
                    onValueChange = { endpoint = it },
                    label = { Text("接口地址") },
                    singleLine = true,
                    textStyle = TextStyle(fontSize = MaterialTheme.typography.bodySmall.fontSize),
                )
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    label = { Text("API Key") },
                    singleLine = true,
                    textStyle = TextStyle(fontSize = MaterialTheme.typography.bodySmall.fontSize),
                )
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    label = { Text("模型") },
                    singleLine = true,
                    textStyle = TextStyle(fontSize = MaterialTheme.typography.bodySmall.fontSize),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(ChatConfig(endpoint, key, model)) }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
