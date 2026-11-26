package com.qql2.condense.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import com.qql2.condense.data.Goal

/**
 * 学习目标管理：切换 / 新建 / **改名** / 删除 / **AI 挑节点**。**只有这一份实现**。
 *
 * ## 为什么长这样（S86 重排）
 *
 * 改之前这里是一条等宽流水线：AI 起草（重、低频）→ 切换目标（轻、高频）→ 手动新建。
 * 后果是**抽屉最该回答的那个问题——「我现在在看哪个目标」——被 AI 结果卡挤到屏幕外**。
 * 一次实测：第一屏 60% 被 primaryContainer 大色块占掉，目标列表一个都看不见。
 *
 * 现在按「用得多 → 用得少」从上到下分三层，每层只有一件事：
 *
 * 1. **我的目标**：选择点 + 标题 + 规模。「现在是谁」在第一行就能读到。
 *    行尾「⋯」收改名 / 删除——不可撤销的动作不该常驻在每一次切换的热区旁边。
 * 2. **＋ 新建目标**：一个按钮，点开才出输入框。原来常驻的输入框既占位，
 *    又和顶部 AI 区的「新建目标」撞名——两个「新建目标」做两件事。
 * 3. **让 AI 挑节点**（折叠）：AI 是重操作，默认收起，展开才显示模式切换 / 输入 / 结果。
 *
 * ## 令牌纪律
 *
 * 本文件只用 [Ty] / [Sp] / [Rd] / [Surface2] / [ActionPill] / [Hairline]。
 * 改之前这里 20+ 处直接写 `MaterialTheme.typography.labelMedium` + 手配颜色，
 * 于是「改名」「删」「清掉」「创建」「换目标」全是同一个灰——**八个文字链接同权重**，
 * 眼睛找不到该点哪个。现在动作一律有壳（药丸 / 描边按钮 / 勾选框）。
 *
 * 语义（与 Web 端 goals.json 一致）：目标只是**一层筛选**，删掉它不动任何节点和陈述。
 *
 * @param goals 全部目标（goals.json 里的）
 * @param currentGoalId 当前生效的 id，null = 不限目标
 * @param onSwitch 切换（null = 不限）
 * @param onCreate 新建，**失败时抛异常**（重名/空名），异常文案直接显示在输入框下面
 * @param onRename 改名 (目标 id, 新名字)，**失败时抛异常**（重名/空名），文案显示在对话框输入框下面。
 *                 只改 goals.json 里的 title，没有级联；调用方负责 reload。
 * @param onDelete 删除，不可撤销
 */
@Composable
internal fun GoalsSheet(
    goals: List<Goal>,
    /**
     * 全库节点（S158）。只有「细到每条陈述/关系」这一段要用：粗起草只认标题，
     * 细粒度必须把正文读给模型，才知道哪句话值得背。
     */
    nodes: List<com.qql2.condense.data.CondenseNode> = emptyList(),
    currentGoalId: String?,
    onSwitch: (String?) -> Unit,
    onCreate: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    /** 起草出目标并保存后调用方的重扫（快照里的 goals 才会更新） */
    onReload: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    // ── 新建（S86：默认收起，按钮点开）──
    var creating by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<String?>(null) }
    val newFocus = remember { FocusRequester() }

    var pendingDelete by remember { mutableStateOf<Goal?>(null) }
    // 改名（S84）：TextFieldValue 而不是 String——打开时把原名**全选**，
    // 直接打字就是替换，不用先手动删一遍。
    var pendingRename by remember { mutableStateOf<Goal?>(null) }
    var renameDraft by remember { mutableStateOf(TextFieldValue("")) }
    var renameErr by remember { mutableStateOf<String?>(null) }
    // 新建成功后自动切过去：建完还要再点一下才生效，那一步纯属多余。
    // 用标题匹配（名字唯一由内核保证），reload 之后 goals 里就会多出这一条。
    var pendingTitle by remember { mutableStateOf<String?>(null) }
    var hint by remember { mutableStateOf<String?>(null) }

    // ── AI 起草 / 维护（S71 起草，S85 扩展到已有目标，S86 收进折叠区）──
    //
    // 「目标」这件事最费劲的不是点选，而是**挑哪些节点**。所以给你一个说人话的入口：
    // 说一句想学什么，模型从全库节点里挑核心集，你确认才落盘。
    // S85：知识库会持续摄入新知识，所以同一个入口也能「补齐已有目标」——
    // AI 看目标已覆盖什么，只从没纳入的节点里挑该补的，且**只建议新增**（用户裁决）。
    // 两种模式共用同一套请求 / 解析 / 确认链路，不另长一块 UI。
    var aiOpen by remember { mutableStateOf(false) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var ask by remember { mutableStateOf("") }
    var drafting by remember { mutableStateOf(false) }
    var aiDraft by remember { mutableStateOf<com.qql2.condense.chat.DraftGoal?>(null) }
    var draftErr by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

    // 当前有激活目标时默认就是「补齐它」：知识库新摄入之后，最常做的就是给手头
    // 这个目标补节点，不该让用户每次先选一遍。
    var aiMaintain by remember {
        mutableStateOf(currentGoalId != null && goals.isNotEmpty())
    }
    var maintainGoalId by remember { mutableStateOf(currentGoalId) }
    var goalMenuOpen by remember { mutableStateOf(false) }
    var maintainDraft by remember { mutableStateOf<com.qql2.condense.chat.MaintainDraft?>(null) }
    // ── 细粒度起草（S158）──
    // 默认关：它把一次请求变成「1 + 核心数/6」次，代价是用户自己有权决定的取舍。
    var fineGrain by remember { mutableStateOf(com.qql2.condense.data.AppPrefs.fineGrainDraft(ctx)) }
    /** 模型挑出的条目（节点 → 条目 id）。null = 没跑细粒度，保存时按整节点处理。 */
    var finePicks by remember { mutableStateOf<Map<String, List<String>>?>(null) }
    /** 进度：已跑完的批 / 总批数。非空时「创建」要先等它。 */
    var fineProgress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    /** 失败批数。失败批按整节点降级，不拦住建目标。 */
    var fineFailed by remember { mutableStateOf(0) }
    /** 上次没跑完的断点（S159）。非空时面板顶部给一个「继续」入口。 */
    var checkpoint by remember { mutableStateOf<com.qql2.condense.chat.DraftCheckpoint?>(null) }
    var selectedAdds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var applying by remember { mutableStateOf(false) }

    // 目标可能被删 / 换库，用派生值兜底，不让维护模式指向一个不存在的 id
    val effectiveGoalId = maintainGoalId
        ?.takeIf { id -> goals.any { it.id == id } }
        ?: currentGoalId?.takeIf { id -> goals.any { it.id == id } }
        ?: goals.firstOrNull()?.id
    val goalName = goals.firstOrNull { it.id == effectiveGoalId }?.title.orEmpty()

    // 断点：面板一开就读一次，有就显示「继续上次」——不用用户记得自己跑过一半
    LaunchedEffect(Unit) {
        checkpoint = com.qql2.condense.chat.GoalDraftStore.load(
            com.qql2.condense.data.LibraryRoot.root(ctx),
        )
    }

    // 展开节点行要能看条目正文（S160）：三个入口里复习页不传 nodes，那里展开
    // 只会看到「找不到了」。这里兜底自己读一次盘——脑图/知识库入口照旧零开销。
    var poolNodes by remember { mutableStateOf(nodes) }
    LaunchedEffect(nodes) {
        if (nodes.isEmpty() && poolNodes.isEmpty()) {
            poolNodes = runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    com.qql2.condense.data.KnowledgeStore.load(ctx).nodes
                }
            }.getOrDefault(emptyList())
        }
    }
    val displayNodes = nodes.ifEmpty { poolNodes }

    fun clearAiDraft() {
        aiDraft = null
        maintainDraft = null
        selectedAdds = emptySet()
        draftErr = null
        finePicks = null
        fineProgress = null
        fineFailed = 0
    }

    /**
     * 细粒度第二段（S158）：逐批把节点正文读给模型，挑出该进目标的条目。
     *
     * 单批失败**重试一次**，仍失败就记一笔、按整节点降级——不能因为一批网络抖动
     * 让整个目标建不出来。进度写进 [fineProgress]，创建按钮在它非空时禁用。
     */
    /**
     * 细粒度第二段（S159）：逐批把节点正文读给模型挑条目，**每批落盘**。
     *
     * 不设核心节点上限：批数随节点数增长，只要时间够就一定能跑完。
     * 断网 / 切后台被杀 / 单批失败都不会让已完成的批作废——
     * 下次进来只跑剩下的（[com.qql2.condense.chat.GoalDraftStore]）。
     */
    fun runFineGrain(g: com.qql2.condense.chat.DraftGoal) {
        val cfg = com.qql2.condense.chat.ChatSettings.load(ctx)
        val plan = com.qql2.condense.chat.GoalDraftItems.plan(g.cores)
        val api = com.qql2.condense.chat.ChatApi(cfg.endpoint, cfg.apiKey, cfg.model)
        val root = com.qql2.condense.data.LibraryRoot.root(ctx)
        com.qql2.condense.chat.AiJobs.scope.launch {
            // 三个入口（脑图/知识库/复习）都弹这一个面板，参数传漏过一次——
            // 兜底自己读一遍盘，别让"某个入口的细粒度永远报没节点"。
            val pool = if (nodes.isNotEmpty()) {
                nodes
            } else {
                runCatching {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        com.qql2.condense.data.KnowledgeStore.load(ctx).nodes
                    }
                }.getOrDefault(emptyList())
            }
            if (pool.isEmpty()) {
                draftErr = "还没读到节点，细粒度挑不了条目；可以先按整节点建。"
                fineProgress = null
                return@launch
            }
            // 同一次活（标题 + 核心集都没变）就接着跑，只跑没跑完的批
            val saved = com.qql2.condense.chat.GoalDraftStore.load(root)
            val resume = saved?.takeIf { it.isSameWork(g.title, g.cores) }
            val collected = LinkedHashMap<String, List<String>>(resume?.picks.orEmpty())
            val done = (resume?.done.orEmpty()).toMutableSet()
            val todo = plan.batches.indices.filter { it !in done }
            var failed = 0
            if (todo.isEmpty()) {
                finePicks = com.qql2.condense.chat.GoalDraftItems.sanitize(collected, pool)
                fineFailed = 0
                fineProgress = null
                return@launch
            }
            try {
                todo.forEachIndexed { seq, idx ->
                    fineProgress = (seq + 1) to todo.size
                    val batch = plan.batches[idx]
                    val ns = batch.mapNotNull { t -> pool.firstOrNull { it.title == t } }
                    if (ns.isEmpty()) {
                        // 节点被删了：这一批当作完成，不然每次续跑都卡在同一批
                        done += idx
                        fineProgress = null
                        return@forEachIndexed
                    }
                    val sys = com.qql2.condense.chat.GoalDraftItems.system()
                    val usr = com.qql2.condense.chat.GoalDraftItems.user(ns, g.title)
                    var r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        api.chat(sys, emptyList(), usr)
                    }
                    if (r is com.qql2.condense.chat.ChatResult.Fail) {
                        r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            api.chat(sys, emptyList(), usr)
                        }
                    }
                    when (r) {
                        is com.qql2.condense.chat.ChatResult.Ok -> {
                            com.qql2.condense.chat.GoalDraftItems.parse(r.reply)?.let {
                                it.forEach { (k, v) ->
                                    // 同一节点可能出现在不同批（核心集理论上不重复，防一手）
                                    collected[k] = (collected[k].orEmpty() + v).distinct()
                                }
                            }
                            done += idx
                            // **一批一落盘**：这是断点的全部意义
                            com.qql2.condense.chat.GoalDraftStore.save(
                                root,
                                com.qql2.condense.chat.DraftCheckpoint(
                                    title = g.title,
                                    cores = g.cores,
                                    picks = collected,
                                    done = done.toList().sorted(),
                                    at = System.currentTimeMillis(),
                                ),
                            )
                        }
                        else -> failed++
                    }
                }
                finePicks = com.qql2.condense.chat.GoalDraftItems.sanitize(collected, pool)
                fineFailed = failed
                checkpoint = com.qql2.condense.chat.GoalDraftStore.load(root)
                // 全部批次都有着落 → 断点没用了，清掉（否则下次误以为还能续）
                if (done.size == plan.batches.size) {
                    com.qql2.condense.chat.GoalDraftStore.clear(root)
                    checkpoint = null
                }
            } catch (e: Exception) {
                // 中断也要保住已完成的批：断点已经逐批落盘了，这里只负责说清楚
                draftErr = "细粒度挑选中断（已完成 ${done.size}/${plan.batches.size} 批，可继续）：" +
                    (e.message ?: e.javaClass.simpleName)
                finePicks = com.qql2.condense.chat.GoalDraftItems.sanitize(collected, pool)
                checkpoint = com.qql2.condense.chat.GoalDraftStore.load(root)
            } finally {
                fineProgress = null
            }
        }
    }

    fun runDraft() {
        val text = ask.trim()
        if (drafting || saving || applying) return
        if (!aiMaintain && text.isEmpty()) return
        // 维护模式的补充说明**可以留空**：目标名 + 两段清单已经足够 AI 判断
        val gid: String? = if (aiMaintain) {
            if (effectiveGoalId == null) {
                draftErr = "先建一个目标，再让 AI 帮你补它。"
                return
            }
            effectiveGoalId
        } else {
            null
        }
        val cfg = com.qql2.condense.chat.ChatSettings.load(ctx)
        if (!cfg.configured) {
            draftErr = "还没配模型。先到 设置 → 模型 填一次 Key。"
            return
        }
        drafting = true
        clearAiDraft()
        // 进程级作用域（S92）：关掉抽屉 / 切 Tab 时抽屉会被 dispose，
        // 挂在 rememberCoroutineScope 上的请求会被连带取消——钱花了、结果没了。
        com.qql2.condense.chat.AiJobs.scope.launch {
            runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val dir = com.qql2.condense.data.KnowledgeStore.nodesDir(ctx)
                    val (system, user) = if (aiMaintain) {
                        val p = com.qql2.condense.data.CoreOps.goalMaintainPrompt(dir, gid!!, text)
                        p.system to p.user
                    } else {
                        com.qql2.condense.data.CoreOps.goalDraftPrompt(dir, text)
                    }
                    com.qql2.condense.chat.ChatApi(cfg.endpoint, cfg.apiKey, cfg.model)
                        .chat(system, emptyList(), user)
                }
            }.onSuccess { r ->
                when (r) {
                    is com.qql2.condense.chat.ChatResult.Ok -> {
                        if (aiMaintain) {
                            val d = com.qql2.condense.chat.GoalMaintain.parse(r.reply)
                            if (d == null) {
                                draftErr = if (r.truncated) {
                                    "回复被 max_tokens 掐断了（思考也会占额度）。再试一次，或先调大设置里的上限。"
                                } else {
                                    "AI 这次没给出能用的结果。再试一次。"
                                }
                            } else {
                                maintainDraft = d
                                // 默认全选，但仍要学生点「加入」才写盘
                                selectedAdds = d.add.toSet()
                            }
                        } else {
                            val g = com.qql2.condense.chat.GoalDraft.parse(r.reply)
                            if (g == null) {
                                draftErr = if (r.truncated) {
                                    "回复被 max_tokens 掐断了（思考也会占额度）。再试一次，或手动新建。"
                                } else {
                                    "AI 这次没给出能用的结果。再试一次，或手动新建。"
                                }
                            } else {
                                aiDraft = g
                                // 细粒度是第二段：先有核心节点，再逐批读正文挑条目
                                if (fineGrain) runFineGrain(g)
                            }
                        }
                    }
                    is com.qql2.condense.chat.ChatResult.Fail ->
                        draftErr = if (aiMaintain) "维护失败：${r.reason}" else "起草失败：${r.reason}"
                }
            // 不再加「失败：」——`call()` 抛出的 message 已经带前缀，
            // 两层拼起来会把真正的原因挤到后面。
            }.onFailure { draftErr = it.message ?: it.javaClass.simpleName }
            drafting = false
        }.also { job -> job.invokeOnCompletion { drafting = false } }
    }

    /** 学生勾选之后才写盘。只增不减；跳过项的原因要说出来，不静默吞掉。 */
    fun applyAdditions() {
        val gid = effectiveGoalId ?: return
        val picks = maintainDraft?.add?.filter { it in selectedAdds }.orEmpty()
        if (picks.isEmpty() || applying) return
        applying = true
        draftErr = null
        com.qql2.condense.chat.AiJobs.scope.launch {
            runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    com.qql2.condense.data.CoreOps.goalApplyAdditions(
                        com.qql2.condense.data.KnowledgeStore.nodesDir(ctx),
                        gid,
                        picks,
                    )
                }
            }.onSuccess { r ->
                onReload()
                val skipped = if (r.skipped.isEmpty()) {
                    ""
                } else {
                    " · 跳过 ${r.skipped.size} 个（${r.skipped.first().why}）"
                }
                hint = "已把 ${r.added.size} 个节点补进「$goalName」（${r.items} 条）$skipped"
                clearAiDraft()
                ask = ""
            }.onFailure { draftErr = "加入失败：${it.message ?: it.javaClass.simpleName}" }
            applying = false
        }.also { job -> job.invokeOnCompletion { applying = false } }
    }

    LaunchedEffect(goals.size, pendingTitle) {
        val t = pendingTitle ?: return@LaunchedEffect
        goals.firstOrNull { it.title == t }?.let { g ->
            onSwitch(g.id)
            pendingTitle = null
            hint = "已新建并切到「$t」"
        }
    }

    // 展开新建才要键盘：不展开的时候不抢焦点，否则一拉抽屉就弹键盘。
    LaunchedEffect(creating) {
        if (creating) runCatching { newFocus.requestFocus() }
    }

    CondenseSheet(
        title = "学习目标",
        subtitle = "选中就只看它的节点；删掉不影响节点和陈述",
        onDismiss = onDismiss,
    ) {
        Column(Modifier.padding(horizontal = Sp.screen)) {
            hint?.let {
                Text(
                    it,
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = Sp.sm),
                )
            }

            // ── 1. 我的目标：抽屉存在的理由，放第一屏 ──
            Text(
                "我的目标",
                style = Ty.caption(),
                modifier = Modifier.padding(top = Sp.md, bottom = Sp.xs),
            )
            GoalRow(
                label = "全部节点",
                detail = "不限目标，不筛选",
                selected = currentGoalId == null,
                onSelect = {
                    onDismiss()
                    onSwitch(null)
                },
            )
            if (goals.isEmpty()) {
                Text(
                    "还没有目标。目标就是一份学习计划——先建一个，再去脑图里把要学的节点标进目标。",
                    style = Ty.caption(),
                    modifier = Modifier.padding(vertical = Sp.sm),
                )
            }
            goals.forEach { g ->
                GoalRow(
                    label = g.title,
                    // S75：规模的真实口径是**条目**（句子/关系说明），不是节点。
                    // 一个节点的 12 句里可能只有 3 句要背，光说「1 个节点」看不出这件事。
                    detail = "${g.nodes.size} 个节点 · ${g.itemTotal} 条",
                    selected = currentGoalId == g.id,
                    onSelect = {
                        onDismiss()
                        onSwitch(g.id)
                    },
                    onRename = {
                        renameDraft = TextFieldValue(g.title, TextRange(0, g.title.length))
                        renameErr = null
                        pendingRename = g
                    },
                    onDelete = { pendingDelete = g },
                )
            }

            Spacer(Modifier.height(Sp.sm))
            if (!creating) {
                AddGoalButton { creating = true }
            } else {
                OutlinedTextField(
                    value = draft,
                    onValueChange = {
                        draft = it
                        err = null
                    },
                    placeholder = { Text("比如：XREAL 渲染管线", style = Ty.caption()) },
                    singleLine = true,
                    isError = err != null,
                    modifier = Modifier.fillMaxWidth().focusRequester(newFocus),
                )
                err?.let {
                    Text(
                        it,
                        style = Ty.caption(),
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = Sp.xs),
                    )
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = Sp.sm),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End,
                ) {
                    ActionPill(
                        "取消",
                        onClick = {
                            creating = false
                            draft = ""
                            err = null
                        },
                    )
                    Spacer(Modifier.width(Sp.sm))
                    ActionPill(
                        "创建",
                        tone = PillTone.PRIMARY,
                        enabled = draft.isNotBlank(),
                        onClick = {
                            val name = draft.trim()
                            runCatching { onCreate(name) }
                                .onSuccess {
                                    draft = ""
                                    err = null
                                    creating = false
                                    pendingTitle = name
                                }
                                .onFailure { err = it.message ?: "创建失败" }
                        },
                    )
                }
            }

            Hairline(Modifier.padding(vertical = Sp.md))

            // ── 2. AI（折叠）：重操作，默认收起 ──
            AiHeader(open = aiOpen, onToggle = { aiOpen = !aiOpen })
            if (!aiOpen) {
                Text(
                    "说一句想学什么，AI 从全库挑核心节点；你确认才写盘。",
                    style = Ty.caption(),
                    modifier = Modifier.padding(top = 2.dp),
                )
            } else {
                Spacer(Modifier.height(Sp.sm))
                ModeSwitch(
                    maintain = aiMaintain,
                    canMaintain = goals.isNotEmpty(),
                    onChange = {
                        aiMaintain = it
                        clearAiDraft()
                    },
                )
                // 断点续跑（S159）：上次没跑完的批次在这儿接着跑，不用重来。
                // 不设核心节点上限，所以"跑不完"是常态（几十批），这个入口必须有。
                checkpoint?.let { cp ->
                    val total = com.qql2.condense.chat.GoalDraftItems.plan(cp.cores).batches.size
                    val finished = cp.done.size
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(top = Sp.sm)
                            .clip(Rd.inner)
                            .background(Surface2.inset())
                            .clickable {
                                if (fineProgress == null) {
                                    runFineGrain(com.qql2.condense.chat.DraftGoal(cp.title, cp.cores))
                                }
                            }
                            .padding(horizontal = Sp.sm, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "上次起草「${cp.title}」跑到 $finished/$total 批 · 继续",
                            style = Ty.caption(),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        Text("→", style = Ty.caption(), color = MaterialTheme.colorScheme.primary)
                    }
                }

                // 细粒度只影响「起草新目标」：维护模式给的是增量节点建议，本来就是节点粒度。
                // 放在输入框之前：先定这次按哪个粒度挑，再写想学什么。
                if (!aiMaintain) {
                // ── 细粒度开关（S158）──
                // 放在按钮下面而不是折叠里：它改的是「这一次按哪个粒度挑」，
                // 用户点之前就该看见，点完再解释就晚了。
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = Sp.sm)
                        .clickable {
                            fineGrain = !fineGrain
                            com.qql2.condense.data.AppPrefs.setFineGrainDraft(ctx, fineGrain)
                        },
                    verticalAlignment = Alignment.Top,
                ) {
                    CheckSquare(fineGrain)
                    Spacer(Modifier.width(Sp.xs))
                    Column(Modifier.weight(1f)) {
                        Text("细到每条陈述 / 每条关系", style = Ty.caption())
                        // 代价必须写在开关**旁边**，不能藏在设置里：
                        // 打开之后一次十几秒的起草会变成几分钟，用户有权先知道。
                        Text(
                            if (fineGrain) {
                                "打开后：核心节点逐批读给模型挑条目，多几次请求、几分钟，token 约 8 倍"
                            } else {
                                "默认整节点进目标；打开后会把正文读给模型，慢且更贵"
                            },
                            style = Ty.caption(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                }
                if (aiMaintain) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = Sp.sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("补进", style = Ty.caption())
                        Spacer(Modifier.width(Sp.sm))
                        Box {
                            Row(
                                Modifier
                                    .widthIn(max = 200.dp)
                                    .clip(Rd.pill)
                                    .background(Surface2.inset())
                                    .clickable { goalMenuOpen = true }
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    goalName,
                                    style = Ty.caption().copy(color = MaterialTheme.colorScheme.onSurface),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Spacer(Modifier.width(Sp.xs))
                                Text("▾", style = Ty.caption())
                            }
                            DropdownMenu(
                                expanded = goalMenuOpen,
                                onDismissRequest = { goalMenuOpen = false },
                            ) {
                                goals.forEach { g ->
                                    DropdownMenuItem(
                                        text = { Text(g.title, style = Ty.row()) },
                                        onClick = {
                                            maintainGoalId = g.id
                                            goalMenuOpen = false
                                            clearAiDraft()
                                        },
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        "只看没纳入的节点，只建议新增；勾好再点加入。",
                        style = Ty.caption(),
                        modifier = Modifier.padding(top = Sp.xs),
                    )
                } else {
                    Text(
                        "说一句想学什么，AI 从全库挑出「不掌握就做不成」的核心节点。只出草稿，点创建才写盘。",
                        style = Ty.caption(),
                        modifier = Modifier.padding(top = Sp.xs),
                    )
                }

                // 输入框和主按钮**同一行**（S86 实测修）：上下排的时候，键盘弹起来
                // 会把抽屉底顶到输入框下沿，按钮正好落在键盘后面——打完字找不到「挑节点」。
                Row(
                    Modifier.fillMaxWidth().padding(top = Sp.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = ask,
                        onValueChange = {
                            ask = it
                            draftErr = null
                        },
                        placeholder = {
                            Text(
                                if (aiMaintain) {
                                    "可留空，或写想补哪方面"
                                } else {
                                    "比如：想搞懂 XREAL 渲染管线"
                                },
                                style = Ty.caption(),
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(Sp.sm))
                    ActionPill(
                        text = when {
                            drafting -> "正在挑…"
                            aiMaintain -> "找要补的"
                            else -> "挑节点"
                        },
                        tone = PillTone.PRIMARY,
                        enabled = (aiMaintain || ask.isNotBlank()) &&
                            !drafting && !saving && !applying,
                        onClick = { runDraft() },
                    )
                }

                draftErr?.let {
                    Text(
                        it,
                        style = Ty.caption(),
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = Sp.sm),
                    )
                }

                aiDraft?.let { g ->
                    DraftCard(
                        title = g.title,
                        cores = g.cores,
                        saving = saving,
                        fineLine = when {
                            fineProgress != null ->
                                "细到条目：第 ${fineProgress!!.first}/${fineProgress!!.second} 批…"
                            finePicks != null -> {
                                val picked = finePicks!!.values.sumOf { it.size }
                                "已细到 $picked 条陈述/关系（${finePicks!!.size} 个节点）；其余节点按整节点"
                            }
                            fineFailed > 0 -> "有 $fineFailed 批没跑成，那些节点按整节点进目标"
                            else -> null
                        },
                        canCreate = fineProgress == null,
                        // S160 关键一接：初版漏传这两个参数，展开行永远显示「整节点 /
                        // 找不到了」——细粒度挑了什么、条目正文是什么，全都被这层挡死。
                        picks = finePicks,
                        nodes = displayNodes,
                        onClear = { clearAiDraft() },
                        onCreate = {
                            val nodeWeights = g.cores.associateWith { 3 }
                            saving = true
                            draftErr = null
                            scope.launch {
                                try {
                                    val dir = com.qql2.condense.data.KnowledgeStore.nodesDir(ctx)
                                    val id = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        com.qql2.condense.data.CoreOps.goalSave(
                                            dir, g.title, nodeWeights, "draft",
                                        )
                                    }
                                    // 细粒度：新建时内核按整节点展开，这里把没挑中的条目移出。
                                    // 内核只暴露「单条」这一个写入口（goal_set_item_weight），
                                    // 一个节点几十条也就是几次毫秒级写盘，不值得为它加新 op。
                                    val picks = finePicks
                                    var dropped = 0
                                    if (picks != null) {
                                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                            for ((t, keep) in picks) {
                                                val n = nodes.firstOrNull { it.title == t } ?: continue
                                                val all = n.statements.map { it.footnoteId } +
                                                    n.edges.map { it.noteId }
                                                for (item in all) {
                                                    if (item in keep) continue
                                                    runCatching {
                                                        com.qql2.condense.data.CoreOps.goalSetItemIn(
                                                            dir, id, t, item, false,
                                                        )
                                                    }
                                                    dropped++
                                                }
                                            }
                                        }
                                    }
                                    // 目标建出来了，断点没用了——留着只会让下次误以为还有活没干
                                    com.qql2.condense.chat.GoalDraftStore.clear(
                                        com.qql2.condense.data.LibraryRoot.root(ctx),
                                    )
                                    checkpoint = null
                                    onSwitch(id)
                                    onReload()
                                    val kept = picks?.values?.sumOf { it.size }
                                    hint = if (picks != null) {
                                        "已创建「${g.title}」· ${picks.size} 个节点 / $kept 条陈述与关系" +
                                            "（从整节点里剔掉 $dropped 条）"
                                    } else {
                                        "已创建「${g.title}」· ${g.cores.size} 个核心节点，已切过去"
                                    }
                                    aiDraft = null
                                    ask = ""
                                    creating = false
                                } catch (e: Exception) {
                                    draftErr = "创建失败：${e.message ?: e.javaClass.simpleName}"
                                }
                                saving = false
                            }
                        },
                    )
                }

                maintainDraft?.let { d ->
                    AddSuggestionCard(
                        adds = d.add,
                        why = d.why,
                        selected = selectedAdds,
                        applying = applying,
                        onToggle = { t ->
                            selectedAdds = if (t in selectedAdds) selectedAdds - t else selectedAdds + t
                        },
                        onAll = { on ->
                            selectedAdds = if (on) d.add.toSet() else emptySet()
                        },
                        onApply = { applyAdditions() },
                        onClear = { clearAiDraft() },
                    )
                }
            }

            // 主按钮离抽屉底边要有呼吸：抽屉自己只留 8dp，够不到「按得到但不贴着边」。
            Spacer(Modifier.height(Sp.xl))
        }
    }

    // 删除要问一遍：不可撤销（但只删这层计划，节点和陈述不受影响）
    pendingDelete?.let { g ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除目标") },
            text = {
                Text(
                    "「${g.title}」会被删掉。节点和陈述不受影响，只删这层学习计划。这一步不可撤销。",
                    style = Ty.body(),
                )
            },
            confirmButton = {
                Text(
                    "删除",
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .clickable {
                            pendingDelete = null
                            onDelete(g.id)
                        }
                        .padding(8.dp),
                )
            },
            dismissButton = {
                Text("取消", modifier = Modifier.clickable { pendingDelete = null }.padding(8.dp))
            },
        )
    }

    // 改名（S84）：短表单，预填原名并全选，直接打字就是替换。
    // **失败不关框**——空名/重名的原因要留在输入框下面，关掉就得从头再点一次。
    pendingRename?.let { g ->
        AlertDialog(
            onDismissRequest = { pendingRename = null },
            title = { Text("改目标名字") },
            text = {
                Column {
                    Text(
                        "只改这层学习计划的名字，节点、陈述和复习进度都不受影响。",
                        style = Ty.caption(),
                    )
                    OutlinedTextField(
                        value = renameDraft,
                        onValueChange = {
                            renameDraft = it
                            renameErr = null
                        },
                        label = { Text("目标名字", style = MaterialTheme.typography.labelSmall) },
                        singleLine = true,
                        isError = renameErr != null,
                        modifier = Modifier.fillMaxWidth().padding(top = Sp.sm),
                    )
                    renameErr?.let {
                        Text(
                            it,
                            style = Ty.caption(),
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = Sp.xs),
                        )
                    }
                }
            },
            confirmButton = {
                Text(
                    "保存",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clickable {
                            val name = renameDraft.text.trim()
                            if (name == g.title) {
                                // 一个字没改：直接关框，不写盘也不弹「已改名」这种假反馈
                                pendingRename = null
                            } else {
                                runCatching { onRename(g.id, name) }
                                    .onSuccess {
                                        // 调用方的 renameGoal 已经 reload，这里不重复重扫
                                        pendingRename = null
                                        renameErr = null
                                        err = null
                                        hint = "已改名为「$name」"
                                    }
                                    .onFailure { renameErr = it.message ?: "改名失败" }
                            }
                        }
                        .padding(8.dp),
                )
            },
            dismissButton = {
                Text("取消", modifier = Modifier.clickable { pendingRename = null }.padding(8.dp))
            },
        )
    }
}

/**
 * 一行目标（S86 重排）。
 *
 * 改之前的病灶：右边挤着「5 个节点 · 31 条  改名  删」——三段文字同字号、不同颜色、
 * 热区还挨着；删是不可撤销的动作，却和「点一下选中」在同一条视觉带上。
 *
 * 现在：
 *  - 左侧选择点（圆环 / 实心点）表达「现在看的是它」，不靠读字；
 *  - 规模降到第二行小灰字，右侧只留一个「⋯」；
 *  - 改名 / 删除收进 ⋯ 菜单，误触代价从「删了」降到「点开一个菜单」。
 */
@Composable
private fun GoalRow(
    label: String,
    detail: String?,
    selected: Boolean,
    onSelect: () -> Unit,
    onRename: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(Rd.inner)
            .background(if (selected) Surface2.accent() else Color.Transparent)
            .clickable { onSelect() }
            .padding(start = Sp.md, end = Sp.xs, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(16.dp)
                .border(
                    1.5.dp,
                    if (selected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.outline.copy(alpha = 0.7f),
                    CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Box(
                    Modifier
                        .size(8.dp)
                        .background(MaterialTheme.colorScheme.primary, CircleShape),
                )
            }
        }
        Spacer(Modifier.width(Sp.md))
        Column(Modifier.weight(1f)) {
            Text(
                label,
                style = Ty.row(),
                color = if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (detail != null) {
                Text(detail, style = Ty.caption(), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (onRename != null || onDelete != null) {
            RowOverflowMenu(
                onRename = onRename,
                onDelete = onDelete,
            )
        } else {
            Spacer(Modifier.width(Sp.sm))
        }
    }
}

/** 行尾「⋯」：改名 / 删除。删除在这里是**菜单项**，不是常驻红字。 */
@Composable
private fun RowOverflowMenu(onRename: (() -> Unit)?, onDelete: (() -> Unit)?) {
    var open by remember { mutableStateOf(false) }
    Box(contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(40.dp)
                .clip(CircleShape)
                .clickable { open = true },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "⋯",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (onRename != null) {
                DropdownMenuItem(
                    text = { Text("改名", style = Ty.row()) },
                    onClick = {
                        open = false
                        onRename()
                    },
                )
            }
            if (onDelete != null) {
                DropdownMenuItem(
                    text = {
                        Text("删除", style = Ty.row(), color = MaterialTheme.colorScheme.error)
                    },
                    onClick = {
                        open = false
                        onDelete()
                    },
                )
            }
        }
    }
}

/** 「＋ 新建目标」：一个描边按钮。点开才换成输入框，不再常驻抢位。 */
@Composable
private fun AddGoalButton(onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(Rd.inner)
            .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f), Rd.inner)
            .clickable { onClick() }
            .padding(vertical = Sp.md),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("＋", style = Ty.row(), color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(Sp.xs))
        Text("新建目标", style = Ty.row(), color = MaterialTheme.colorScheme.primary)
    }
}

/** AI 区标题行：整行可点，右侧一个箭头。 */
@Composable
private fun AiHeader(open: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(Rd.inner)
            .clickable { onToggle() }
            .padding(vertical = Sp.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("让 AI 挑节点", style = Ty.section(), modifier = Modifier.weight(1f))
        Text(
            if (open) "▴" else "▾",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = Sp.xs),
        )
    }
}

/**
 * 两模式分段控件。改之前是两枚裸文字只变颜色——**看起来像说明，不像能点的控件**。
 * 现在有容器、有底色、等宽两格，切换关系一眼可见。
 */
@Composable
private fun ModeSwitch(maintain: Boolean, canMaintain: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(Rd.pill)
            .background(Surface2.inset())
            .padding(3.dp),
    ) {
        Segment("起草新目标", selected = !maintain, Modifier.weight(1f)) { onChange(false) }
        Segment("补齐已有目标", selected = maintain, Modifier.weight(1f), enabled = canMaintain) {
            onChange(true)
        }
    }
}

@Composable
private fun Segment(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .clip(Rd.pill)
            .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f) else Color.Transparent)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = when {
                !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                selected -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
            textAlign = TextAlign.Center,
        )
    }
}

/** 起草结果：标题 + 核心节点预览 + 一个主操作。**降权**——它不再是首屏主角。 */
@Composable
private fun DraftCard(
    title: String,
    cores: List<String>,
    saving: Boolean,
    /** 细粒度那一段的说明（进度/结果）。null = 没开细粒度。 */
    fineLine: String? = null,
    /** 细粒度还在跑时不许创建：那时条目还没挑完，建出来的就是整节点。 */
    canCreate: Boolean = true,
    /** 细粒度挑出的条目：节点 → 条目 id。null = 没跑细粒度（只能看节点名）。 */
    picks: Map<String, List<String>>? = null,
    /** 全库节点：把条目 id 还原成正文给人看。 */
    nodes: List<com.qql2.condense.data.CondenseNode> = emptyList(),
    onClear: () -> Unit,
    onCreate: () -> Unit,
) {
    // 一张只读的清单没人能确认自己建了什么（用户报的：只列 8 个，剩下的还展不开）。
    // 这里两件事都要能点：**节点行展开看条目**、**「还有 N 个」展开看全部**。
    var showAll by remember { mutableStateOf(false) }
    var openNode by remember { mutableStateOf<String?>(null) }

    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = Sp.sm)
            .clip(Rd.card)
            .background(Surface2.card())
            .padding(Sp.cardPad),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = Ty.section(), fontWeight = FontWeight.Medium)
                Text(
                    fineLine ?: "${cores.size} 个核心节点 · 全库挑出",
                    style = Ty.caption(),
                    color = if (fineLine != null && canCreate.not()) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            ClearChip(onClear)
        }
        Spacer(Modifier.height(Sp.sm))

        val shown = if (showAll) cores else cores.take(DRAFT_PREVIEW_CORES)
        shown.forEach { c ->
            val open = openNode == c
            val picked = picks?.get(c)
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(Rd.inner)
                    .clickable { openNode = if (open) null else c }
                    .padding(vertical = 5.dp, horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (open) "▾" else "▸",
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(Sp.xs))
                Text(
                    c,
                    style = Ty.caption(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    if (picked != null) "${picked.size} 条" else "整节点",
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (open) {
                val n = nodes.firstOrNull { it.title == c }
                if (n == null) {
                    Text(
                        "这个节点的正文不在当前库里，看不到内容",
                        style = Ty.caption(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 20.dp, top = 2.dp, bottom = 4.dp),
                    )
                } else if (picked != null && picked.isEmpty()) {
                    Text(
                        "AI 一条都没挑出来，会按整节点进目标",
                        style = Ty.caption(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 20.dp, top = 2.dp, bottom = 4.dp),
                    )
                } else {
                    // 抽查清单（S160 二轮）：这个节点里**每一条**都在这儿——
                    // 细粒度下 ✓ 是挑进目标的、✗ 是被放掉的；粗模式下全部 ✓。
                    // 「没挑中的」也必须看得见：只给「挑了什么」不给「没挑什么」，
                    // 用户没法判断 AI 是挑得准，还是把相关的漏了。
                    var showAllItems by remember(c) { mutableStateOf(false) }
                    val rows = nodeItemRows(n, picked)
                    val inCount = rows.count { it.inGoal }
                    Text(
                        if (picked == null) {
                            "整节点进目标 · ${n.statements.size} 条陈述 · ${n.edges.size} 条关系"
                        } else {
                            "挑了 $inCount / 共 ${rows.size} 条（✓ 进目标 · ✗ 没进，✗ 的不会进复习）"
                        },
                        style = Ty.caption(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 20.dp, top = 2.dp),
                    )
                    val shownItems = if (showAllItems) rows else rows.take(DRAFT_NODE_PREVIEW_ITEMS)
                    shownItems.forEach { r ->
                        Row(
                            Modifier.padding(start = 20.dp, top = 1.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Text(
                                if (r.inGoal) "✓" else "✗",
                                style = Ty.caption(),
                                color = if (r.inGoal) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                                },
                                modifier = Modifier.width(18.dp),
                            )
                            Text(
                                r.label,
                                style = Ty.caption(),
                                color = if (r.inGoal) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    if (rows.size > shownItems.size) {
                        Text(
                            "…还有 ${rows.size - shownItems.size} 条 · 点开看全部",
                            style = Ty.caption(),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clickable { showAllItems = true }
                                .padding(start = 20.dp, top = 2.dp, bottom = 4.dp),
                        )
                    } else if (showAllItems && rows.size > DRAFT_NODE_PREVIEW_ITEMS) {
                        Text(
                            "收起",
                            style = Ty.caption(),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clickable { showAllItems = false }
                                .padding(start = 20.dp, top = 2.dp, bottom = 4.dp),
                        )
                    } else {
                        Spacer(Modifier.height(4.dp))
                    }
                }
            }
        }
        if (cores.size > DRAFT_PREVIEW_CORES) {
            Text(
                if (showAll) "收起" else "…还有 ${cores.size - DRAFT_PREVIEW_CORES} 个 · 点开看全部",
                style = Ty.caption(),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clickable { showAll = !showAll }
                    .padding(vertical = 4.dp, horizontal = 2.dp),
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(top = Sp.sm),
            horizontalArrangement = Arrangement.End,
        ) {
            ActionPill(
                when {
                    saving -> "创建中…"
                    !canCreate -> "正在挑条目…"
                    else -> "创建这个目标"
                },
                tone = PillTone.PRIMARY,
                enabled = !saving && canCreate,
                onClick = onCreate,
            )
        }
    }
}

/** 结果卡默认列几个节点，剩下的折叠（但要能点开）。 */
private const val DRAFT_PREVIEW_CORES = 8

/** 展开节点行时最多预览几条（陈述+关系都算，细粒度下挑中的排前面），多了给「点开看全部」。 */
private const val DRAFT_NODE_PREVIEW_ITEMS = 5

/**
 * 把条目 id 还原成一行能读懂的话。
 *
 * 返回 null = 这条在节点里找不到了（节点被改/被删）。**必须区分「空」和「找不到」**：
 * 显示空白会让用户以为 AI 挑了一条空的。
 */
private fun itemLineOf(n: com.qql2.condense.data.CondenseNode, id: String): String? {
    n.statements.firstOrNull { it.footnoteId == id }?.let {
        return "陈述 · " + it.text.replace('\n', ' ').take(90)
    }
    n.edges.firstOrNull { it.noteId == id }?.let {
        val note = if (it.noteText.isNotBlank()) " · " + it.noteText.replace('\n', ' ').take(40) else ""
        return "关系 · ${it.type} → ${it.to}$note"
    }
    return null
}

/** 节点抽查清单里的一行：条目正文 + 它进没进这次的目标。 */
private data class DraftItemRow(val label: String, val inGoal: Boolean)

/**
 * 把一个节点的全部条目（陈述 + 关系）摊平成可抽查的清单（S160 二轮）。
 *
 * picked == null（粗模式）：整节点进目标，每行都是 inGoal，原序返回。
 * picked != null（细粒度）：挑中的排在前面、没挑中的跟在后面——抽查时先看 AI 选了
 * 什么，再看它放掉了什么；两组内部保持节点原有顺序（sortByDescending 是稳定排序）。
 */
private fun nodeItemRows(
    n: com.qql2.condense.data.CondenseNode,
    picked: List<String>?,
): List<DraftItemRow> {
    val keep = picked?.toSet()
    val rows = ArrayList<DraftItemRow>(n.statements.size + n.edges.size)
    n.statements.forEach { s ->
        rows += DraftItemRow(
            itemLineOf(n, s.footnoteId) ?: "（这条正文缺失）",
            keep == null || s.footnoteId in keep,
        )
    }
    n.edges.forEach { e ->
        rows += DraftItemRow(
            itemLineOf(n, e.noteId) ?: "（这条正文缺失）",
            keep == null || e.noteId in keep,
        )
    }
    if (keep != null) rows.sortByDescending { it.inGoal }
    return rows
}

/**
 * 维护结果：可勾选的增量建议。
 *
 * 改之前的病灶：「✓ / ＋」两个字符当勾选框、行无底色无分隔、和上面 why 的灰字连成一片，
 * 看不出哪几行能点。现在是真的方形勾选框 + 整行可点，底部「全不选 / 全选」+ 主按钮。
 */
@Composable
private fun AddSuggestionCard(
    adds: List<String>,
    why: String?,
    selected: Set<String>,
    applying: Boolean,
    onToggle: (String) -> Unit,
    onAll: (Boolean) -> Unit,
    onApply: () -> Unit,
    onClear: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = Sp.sm)
            .clip(Rd.card)
            .background(Surface2.card())
            .padding(Sp.cardPad),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (adds.isEmpty()) "这次没找到该补的节点" else "AI 建议补 ${adds.size} 个节点",
                style = Ty.section(),
                modifier = Modifier.weight(1f),
            )
            ClearChip(onClear)
        }
        why?.let {
            Text(
                it,
                style = Ty.caption(),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        if (adds.isNotEmpty()) {
            Spacer(Modifier.height(Sp.sm))
            adds.forEach { t ->
                AddCheckRow(text = t, checked = t in selected) { onToggle(t) }
            }
            Row(
                Modifier.fillMaxWidth().padding(top = Sp.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (selected.size == adds.size) "全不选" else "全选",
                    style = Ty.caption(),
                    modifier = Modifier
                        .clip(Rd.pill)
                        .clickable { onAll(selected.size != adds.size) }
                        .padding(horizontal = Sp.sm, vertical = 6.dp),
                )
                Spacer(Modifier.weight(1f))
                ActionPill(
                    if (applying) "加入中…" else "加入 ${selected.size} 个",
                    tone = PillTone.PRIMARY,
                    enabled = selected.isNotEmpty() && !applying,
                    onClick = onApply,
                )
            }
        }
    }
}

/** 卡片标题行右侧的「清掉」：丢掉这次 AI 的结果，不写盘。 */
@Composable
private fun ClearChip(onClick: () -> Unit) {
    Text(
        "清掉",
        style = Ty.caption(),
        modifier = Modifier
            .clip(Rd.pill)
            .clickable { onClick() }
            .padding(horizontal = Sp.sm, vertical = Sp.xs),
    )
}

/** 18dp 方框勾选态。抽出来是为了让「细粒度开关」和「建议行」长得一模一样。 */
@Composable
private fun CheckSquare(on: Boolean) {
    Box(
        Modifier
            .size(18.dp)
            .background(
                if (on) MaterialTheme.colorScheme.primary else Color.Transparent,
                RoundedCornerShape(5.dp),
            )
            .border(
                1.5.dp,
                if (on) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.outline.copy(alpha = 0.7f),
                RoundedCornerShape(5.dp),
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (on) {
            Text(
                "✓",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, lineHeight = 11.sp),
                color = MaterialTheme.colorScheme.onPrimary,
            )
        }
    }
}

/** 一条可勾选的建议。整行可点，勾选框是真的方框——不靠字符猜状态。 */
@Composable
private fun AddCheckRow(text: String, checked: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(Rd.inner)
            .clickable(onClick = onToggle)
            .padding(vertical = 7.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CheckSquare(checked)
        Spacer(Modifier.width(Sp.sm))
        Text(text, style = Ty.row(), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
