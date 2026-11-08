package com.qql2.condense.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qql2.condense.chat.AgentLoop
import com.qql2.condense.chat.AgentMemory
import com.qql2.condense.chat.AgentOps
import com.qql2.condense.chat.AgentPrompt
import com.qql2.condense.chat.AgentProposal
import com.qql2.condense.chat.AgentProtocol
import com.qql2.condense.chat.AgentTools
import com.qql2.condense.chat.AiJobs
import com.qql2.condense.chat.ChatApi
import com.qql2.condense.chat.ChatMsg
import com.qql2.condense.chat.ChatResult
import com.qql2.condense.chat.ChatSettings
import com.qql2.condense.chat.isOnline
import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.UsageEntry
import com.qql2.condense.data.UsageLog
import com.qql2.condense.haptic.Haptics
import kotlinx.coroutines.Dispatchers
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
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    var turns by remember { mutableStateOf(listOf<AgentTurn>()) }
    var draft by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    var showMemory by remember { mutableStateOf(false) }
    var memoryText by remember { mutableStateOf("") }
    var cfg by remember { mutableStateOf(ChatSettings.load(ctx)) }
    val listState = rememberLazyListState()

    if (showMemory) {
        AgentMemorySheet(
            root = libraryRoot,
            onDismiss = { showMemory = false },
            onChanged = { memoryText = it },
        )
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
     * 跑一次任务：只读工具在循环里连续执行，写操作只收集成提案。
     *
     * 循环为什么写在这里而不是 `AgentLoop`：它需要协程与网络。判据在
     * [AgentLoop.stopReason] 里（纯函数、有单测），这里只负责"按判据停下来"。
     */
    fun run(task: String) {
        if (task.isBlank() || busy) return
        if (!cfg.configured) {
            err = "还没配置模型 Key。设置 → 模型，填一次；Agent 和对话共用同一个。"
            return
        }
        err = null
        busy = true
        Haptics.tick(ctx)
        val id = nextTurnId.incrementAndGet()
        turns = turns + AgentTurn(id, "user", task)
        val history = turns
            .filter { it.text.isNotBlank() }
            .takeLast(10)
            .map { ChatMsg(if (it.role == "user") "user" else "assistant", it.text) }
            .toMutableList()

        AiJobs.scope.launch {
            try {
                val memBlock = withContext(Dispatchers.IO) { AgentMemory.promptBlock(libraryRoot) }
                // 记忆全文另读一份（promptBlock 可能被截断），给提案校验做去重用
                val knownMemory = withContext(Dispatchers.IO) { AgentMemory.read(libraryRoot) }
                val system = AgentPrompt.system(memBlock, libraryLabel)
                val api = ChatApi(cfg.endpoint, cfg.apiKey, cfg.model)
                var pendingInput = task
                var step = 0
                var seenChars = 0
                val steps = mutableListOf<AgentStep>()
                val pendings = mutableListOf<AgentPending>()
                // 去重表：模型会在连续几轮里反复提同一条（"上一轮没真的出块，现在补上"），
                // 累计下来屏幕上会出现三张一模一样的卡。**不能靠模型自觉**——
                // 它看不见自己上一轮已经提过什么（history 里只有正文，没有 pending 列表）。
                val seenProposals = HashSet<String>()
                var finalText = ""

                while (true) {
                    step++
                    val r = withContext(Dispatchers.IO) {
                        api.chat(system, history.toList(), pendingInput)
                    }
                    UsageLog.append(
                        ctx,
                        UsageEntry(
                            ts = System.currentTimeMillis(),
                            tag = "Agent·步骤$step",
                            model = cfg.model,
                            inTok = (r as? ChatResult.Ok)?.inTokens ?: 0,
                            outTok = (r as? ChatResult.Ok)?.outTokens ?: 0,
                            ok = r is ChatResult.Ok,
                            note = task.take(24),
                        ),
                    )
                    when (r) {
                        is ChatResult.Fail -> {
                            err = r.reason
                            return@launch
                        }
                        is ChatResult.Ok -> {
                            val reply = AgentProtocol.parse(r.reply)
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
                            history += ChatMsg("assistant", reply.visible)
                            if (reply.calls.isEmpty()) break

                            val obs = StringBuilder()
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
                                            // key 用排序后的参数：JSON 里键序变了也算同一条
                                            val key = p.op + "\u0000" + p.title + "\u0000" +
                                                p.args.entries.sortedBy { it.key }
                                                    .joinToString { "${it.key}=${it.value}" }
                                            if (seenProposals.add(key)) {
                                                pendings += AgentPending(p)
                                                obs.append("[已记下提案，等待用户确认] ${p.headline}\n\n")
                                            } else {
                                                obs.append("[这条提案已经提过了，用户那边已有卡片，不要重复提]\n\n")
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
                            val stop = AgentLoop.stopReason(step, reply.calls.size, seenChars)
                            if (stop != null) {
                                if (stop == AgentLoop.Stop.STEP_LIMIT || stop == AgentLoop.Stop.BUDGET) {
                                    obs.append(AgentPrompt.WRAP_UP)
                                    // 给模型最后一次说话的机会：不再执行它的工具，只要结论
                                    val wrap = withContext(Dispatchers.IO) {
                                        api.chat(system, history.toList(), obs.toString() + "\n\n" + AgentPrompt.WRAP_UP)
                                    }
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
                )
            } catch (e: Exception) {
                err = "Agent 出错：${e.message ?: e.javaClass.simpleName}"
            } finally {
                busy = false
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
            if (turns.isNotEmpty()) {
                Spacer(Modifier.width(6.dp))
                ActionPill(text = "新对话", onClick = {
                    turns = emptyList()
                    err = null
                })
            }
        }

        if (!isOnline(ctx)) {
            NoticeLine("没有网络。Agent 需要联网：工具在本机跑，但推理在远端。")
        } else if (!cfg.configured) {
            NoticeLine("还没配置模型 Key（设置 → 模型）。配一次，Agent 和对话共用。")
        }
        err?.let { NoticeLine(it, error = true) }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

        // ── 消息 ──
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
                    items(turns, key = { it.id }) { t ->
                        AgentBubble(
                            turn = t,
                            onConfirm = { i -> confirm(t.id, i) },
                            onSkip = { i -> skip(t.id, i) },
                        )
                    }
                    if (busy) {
                        item { ThinkingLine() }
                    }
                }
            }
        }

        // ── 输入 ──
        Row(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("让 Agent 查、整理或改这张图…", style = Ty.caption()) },
                maxLines = 4,
                textStyle = Ty.row(),
            )
            Spacer(Modifier.width(8.dp))
            ActionPill(
                text = if (busy) "运行中…" else "发送",
                tone = PillTone.PRIMARY,
                enabled = !busy && draft.isNotBlank(),
                onClick = {
                    val t = draft.trim()
                    draft = ""
                    run(t)
                },
            )
        }
    }
}

/* ────────────────── 状态模型 ────────────────── */

private val nextTurnId = AtomicLong(1)

private data class AgentTurn(
    val id: Long,
    val role: String,
    val text: String,
    val steps: List<AgentStep> = emptyList(),
    val pendings: List<AgentPending> = emptyList(),
)

private data class AgentStep(val name: String, val summary: String, val result: String)

private data class AgentPending(
    val proposal: AgentProposal,
    val state: PendingState = PendingState.WAITING,
    val result: String = "",
)

private enum class PendingState { WAITING, DONE, SKIPPED, FAILED }

/* ────────────────── 组件 ────────────────── */

@Composable
private fun AgentBubble(
    turn: AgentTurn,
    onConfirm: (Int) -> Unit,
    onSkip: (Int) -> Unit,
) {
    if (turn.role == "user") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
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
        return
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (turn.steps.isNotEmpty()) StepStrip(turn.steps)
        Text(turn.text, style = Ty.body())
        turn.pendings.forEachIndexed { i, p ->
            PendingCard(p, onConfirm = { onConfirm(i) }, onSkip = { onSkip(i) })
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
                    PendingState.DONE -> "✓ ${p.result}"
                    PendingState.SKIPPED -> "已跳过"
                    PendingState.FAILED -> "✗ ${p.result}"
                    PendingState.WAITING -> ""
                },
                style = Ty.caption(),
                color = if (p.state == PendingState.FAILED) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.primary,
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
    }
}

@Composable
private fun ThinkingLine() {
    Text(
        "Agent 在想…",
        style = Ty.caption(),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 4.dp),
    )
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
