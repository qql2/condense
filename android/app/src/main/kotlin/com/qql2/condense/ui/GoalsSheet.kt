package com.qql2.condense.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
    /**
     * 从别处带过来的打开参数（S200，见 [GoalPanel]）。null = 页面自己的入口。
     *
     * 只影响「进来时是什么样」：AI 区是否展开、输入框预填什么、要不要直接开跑。
     * 进来之后的一切交互与其它入口完全一致——面板只有这一份实现。
     */
    request: GoalPanel.Request? = null,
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
    //
    // S200：从 Agent 步骤条带请求进来时（[request]）直接展开这一区——用户点的是
    // 「补齐目标」，进来再让他找一遍折叠按钮，那一下就不叫一键了。
    // remember 的 key 是请求序号：同一个面板收到**新**请求要能重来一遍，
    // 不能沿用上一轮的输入与结果。
    val reqSeq = request?.seq ?: 0
    var aiOpen by remember(reqSeq) { mutableStateOf(request != null) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var ask by remember(reqSeq) { mutableStateOf(request?.prefill.orEmpty()) }
    var drafting by remember { mutableStateOf(false) }
    var aiDraft by remember { mutableStateOf<com.qql2.condense.chat.DraftGoal?>(null) }
    var draftErr by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

    // 当前有激活目标时默认就是「补齐它」：知识库新摄入之后，最常做的就是给手头
    // 这个目标补节点，不该让用户每次先选一遍。
    // S200：请求里明确说了哪一档就以请求为准（Agent 那条路可能想起草新目标）。
    var aiMaintain by remember(reqSeq) {
        mutableStateOf(request?.maintain ?: (currentGoalId != null && goals.isNotEmpty()))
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
    /**
     * 目标 AI 的实时流（S197）。
     *
     * 为什么复用 ChatKit 那一份而不是在这里再写一个缓冲：目标起草 / 补目标 / 细粒度
     * 都是「一次 chat，等几十秒」——和对话、提取是同一个问题（尾窗、600ms 节流、
     * 重连清屏、迟到帧作废）。抄一份 = 三套节流参数，半年后没人记得哪套对。
     *
     * [goalStage] 是卡片标题的阶段名：同一个 handle 在「起草 → 细粒度逐批」之间复用，
     * 光写「模型实时数据流」看不出现在在干哪一步（用户看到的是 20 秒一轮的静默）。
     */
    val goalStream = rememberChatStream()
    var goalStage by remember { mutableStateOf(AI_STAGE_DRAFT) }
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
     * 细粒度第二段（S158/S159/S194）：逐批把节点正文读给模型挑条目，**每批落盘**。
     *
     * 起草新目标与补齐已有目标**共用这一段**（S194 对齐）：两者都是「先定一批节点，
     * 再逐批读正文挑该背的条目」，唯一的差别只是写盘方向——起草是新建目标后剔除，
     * 补目标是加入后剔除。行为一致，用户不用学两套。
     *
     * 不设核心节点上限：批数随节点数增长，只要时间够就一定能跑完。
     * 断网 / 切后台被杀 / 单批失败都不会让已完成的批作废——
     * 下次进来只跑剩下的（[com.qql2.condense.chat.GoalDraftStore]）。
     *
     * @param cores 这次要细挑的节点标题（起草 = 核心集；补目标 = 用户勾选要补的节点）
     * @param workTitle 只用于显示与断点比对（目标名）
     * @param workGoalId 补目标的活标识；非空时断点按「目标 + 节点清单」比对
     * @param onDone 挑完回调（收敛后的 picks、失败批数）。界面据此决定能不能写盘。
     */
    fun runFineGrain(
        cores: List<String>,
        workTitle: String,
        workGoalId: String? = null,
        onDone: (Map<String, List<String>>, Int) -> Unit,
    ) {
        if (cores.isEmpty()) {
            onDone(emptyMap(), 0)
            return
        }
        val cfg = com.qql2.condense.chat.ChatSettings.load(ctx)
        val plan = com.qql2.condense.chat.GoalDraftItems.plan(cores)
        val api = com.qql2.condense.chat.ChatApi(
            cfg.endpoint, cfg.apiKey, cfg.model,
            readTimeoutMs = GOALS_READ_TIMEOUT_MS,
        )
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
            // 同一次活就接着跑，只跑没跑完的批
            val saved = com.qql2.condense.chat.GoalDraftStore.load(root)
            val resume = saved?.let { cp ->
                if (workGoalId != null) {
                    cp.takeIf { it.isSameWorkFor(workGoalId, cores) }
                } else {
                    cp.takeIf { it.isSameWork(workTitle, cores) }
                }
            }
            val collected = LinkedHashMap<String, List<String>>(resume?.picks.orEmpty())
            val done = (resume?.done.orEmpty()).toMutableSet()
            val todo = plan.batches.indices.filter { it !in done }
            var failed = 0
            if (todo.isEmpty()) {
                finePicks = com.qql2.condense.chat.GoalDraftItems.sanitize(collected, pool)
                fineFailed = 0
                fineProgress = null
                onDone(finePicks.orEmpty(), 0)
                return@launch
            }
            try {
                todo.forEachIndexed { seq, idx ->
                    fineProgress = (seq + 1) to todo.size
                    // S197：每批是**独立的请求、独立的回答**——上一批的思考尾巴不能留在
                    // 这一批的开头，标题也要跟着换（否则「第 3/7 批」只出现在结果卡里，
                    // 而用户正盯着实时流看字数在涨，却不知道涨的是哪一批）。
                    goalStage = aiStageFine(seq + 1, todo.size)
                    goalStream.reset()
                    val batch = plan.batches[idx]
                    val ns = batch.mapNotNull { t -> pool.firstOrNull { it.title == t } }
                    if (ns.isEmpty()) {
                        // 节点被删了：这一批当作完成，不然每次续跑都卡在同一批
                        done += idx
                        fineProgress = null
                        return@forEachIndexed
                    }
                    val sys = com.qql2.condense.chat.GoalDraftItems.system()
                    val usr = com.qql2.condense.chat.GoalDraftItems.user(ns, workTitle)
                    var r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        // 思考显式开到最大：挑条目最容易「思考吃满、正文为空」，
                        // 不靠网关默认（那是个会随模型/网关静默变的隐含约定）。
                        // S197：流式只改读取方式——整段照样返回完整 ChatResult，
                        // 下面的 GoalDraftItems.parse 一行不用动（半截 JSON 绝不会被 parse）。
                        api.chat(
                            sys, emptyList(), usr, thinking = true,
                            stream = true, onDelta = goalStream::onDelta,
                        )
                    }
                    if (r is com.qql2.condense.chat.ChatResult.Fail) {
                        // S197：这是调用方自己再发一次——attempt 从 0 重来，ChatStream
                        // 据 attempt 变化清屏的机制在这里不生效，不清就会出现两遍前缀。
                        goalStream.reset()
                        r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            api.chat(
                                sys, emptyList(), usr, thinking = true,
                                stream = true, onDelta = goalStream::onDelta,
                            )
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
                                    title = workTitle,
                                    goalId = workGoalId.orEmpty(),
                                    cores = cores,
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
                onDone(finePicks.orEmpty(), failed)
            } catch (e: Exception) {
                // 中断也要保住已完成的批：断点已经逐批落盘了，这里只负责说清楚
                draftErr = "细粒度挑选中断（已完成 ${done.size}/${plan.batches.size} 批，可继续）：" +
                    (e.message ?: e.javaClass.simpleName)
                finePicks = com.qql2.condense.chat.GoalDraftItems.sanitize(collected, pool)
                checkpoint = com.qql2.condense.chat.GoalDraftStore.load(root)
                onDone(finePicks.orEmpty(), failed)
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
        // S197：起草 / 补目标是一次几十秒到几分钟的长推理。改之前界面上只有一个
        // 「正在挑…」的按钮文案——用户分不清「在思考」和「卡死了」，也没法判断
        // 这一次是不是白等。接上与对话/提取同一套实时流（思考链路 + 输出文本 + 字数）。
        goalStage = if (aiMaintain) AI_STAGE_MAINTAIN else AI_STAGE_DRAFT
        goalStream.reset()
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
                    com.qql2.condense.chat.ChatApi(
                        cfg.endpoint, cfg.apiKey, cfg.model,
                        readTimeoutMs = GOALS_READ_TIMEOUT_MS,
                    )
                        // 思考显式开到最大（不靠网关默认）：挑节点/挑条目都要它。
                        // S197：流式只改读取方式，整段收齐后照样返回完整 ChatResult
                        // ——GoalDraft.parse / GoalMaintain.parse 不用改一个字。
                        .chat(
                            system, emptyList(), user, thinking = true,
                            stream = true, onDelta = goalStream::onDelta,
                        )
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
                                // S194：补目标也能细到条目——与起草走同一段，只是写盘方向相反
                                if (fineGrain && d.add.isNotEmpty()) {
                                    runFineGrain(d.add, goalName, gid) { _, _ -> }
                                }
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
                                if (fineGrain) runFineGrain(g.cores, g.title) { _, _ -> }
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

    // 一键：请求里带 autoStart 就直接开跑（S200）。
    //
    // 只有用户主动点「补齐目标」才会走到这里。放在 runDraft 之后是因为要复用同一份
    // 入口——自动开跑不该是一条绕过 UI 的第二条链路（节流、错误文案、配置检查都会分叉）。
    // 模型没配 / 没有目标时 runDraft 自己会在 draftErr 里说清楚，不静默。
    LaunchedEffect(reqSeq) {
        if (request?.autoStart == true) runDraft()
    }

    /**
     * 学生勾选之后才写盘。只增不减；跳过项的原因要说出来，不静默吞掉。
     *
     * S194：细粒度模式下先把勾选节点**整节点**加入，再把没挑中的条目逐条移出——
     * 与「起草新目标」走同一套内核写入口（`goal_apply_additions` + `goal_set_item_weight`），
     * 不发明第二套写盘逻辑。picks 为 null（没开细粒度）时行为与以前完全一致。
     */
    fun applyAdditions() {
        val gid = effectiveGoalId ?: return
        val picks = maintainDraft?.add?.filter { it in selectedAdds }.orEmpty()
        if (picks.isEmpty() || applying) return
        val fine = finePicks
        applying = true
        draftErr = null
        com.qql2.condense.chat.AiJobs.scope.launch {
            runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val dir = com.qql2.condense.data.KnowledgeStore.nodesDir(ctx)
                    val r = com.qql2.condense.data.CoreOps.goalApplyAdditions(
                        dir,
                        gid,
                        picks,
                    )
                    // 细粒度：只对**真的加进去的**节点剔条目。已在目标里的不动——
                    // 那些条目可能早就是用户自己挑过的，替他重挑等于覆盖他的判断。
                    var dropped = 0
                    if (fine != null) {
                        val pool = displayNodes.ifEmpty { nodes }
                        for (t in r.added) {
                            val n = pool.firstOrNull { it.title == t } ?: continue
                            // picks 里没有这个节点 = AI 一条都没挑出（或该批失败）→ 按整节点。
                            // 该剔哪几条由 chat/GoalDraftItems.toDrop 一份算，起草与补目标共用。
                            for (item in com.qql2.condense.chat.GoalDraftItems.toDrop(n, fine[t])) {
                                runCatching {
                                    // byAi = true：这是 AI 挑剩的，不进排除列表（S196）
                                    com.qql2.condense.data.CoreOps.goalSetItemIn(
                                        dir, gid, t, item, false, byAi = true,
                                    )
                                }
                                dropped++
                            }
                        }
                    }
                    r to dropped
                }
            }.onSuccess { (r, dropped) ->
                onReload()
                val skipped = if (r.skipped.isEmpty()) {
                    ""
                } else {
                    " · 跳过 ${r.skipped.size} 个（${r.skipped.first().why}）"
                }
                val fineNote = if (dropped > 0) " · 剔除 $dropped 条没挑中的" else ""
                hint = "已把 ${r.added.size} 个节点补进「$goalName」（${r.items} 条）$skipped$fineNote"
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

            // ── 1. 目标清单：抽屉存在的理由，放第一屏 ──
            //
            // S248：原来的「我的目标」是一行纯装饰的分区标签——抽屉本身就叫「学习目标」，
            // 标题已经说了这是什么，再挂一行小字只是噪音。直接进清单。
            Spacer(Modifier.height(Sp.md))
            GoalRow(
                label = "全部节点",
                detail = null,
                selected = currentGoalId == null,
                onSelect = {
                    onDismiss()
                    onSwitch(null)
                },
            )
            // 空状态不写「还没有目标。」：这行字在知识库页的目标卡上刚读过一遍
            // （这张表就是从那行「新建」点开的），再写一遍是同一信息说两次。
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
                Spacer(Modifier.height(2.dp))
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
                    val maintainCp = cp.goalId.isNotEmpty()
                    ListItem(
                        onClick = {
                            if (fineProgress == null) {
                                if (maintainCp) {
                                    // 补目标的断点（S194）：先把「建议清单 + 勾选」恢复出来，
                                    // 不然续跑完了没有可确认的卡片，条目无处可写。
                                    aiMaintain = true
                                    maintainGoalId = cp.goalId
                                    maintainDraft = com.qql2.condense.chat.MaintainDraft(cp.cores, null)
                                    selectedAdds = cp.cores.toSet()
                                    runFineGrain(cp.cores, cp.title, cp.goalId) { _, _ -> }
                                } else {
                                    // 起草的断点：结果卡也要恢复，否则挑完条目没有「创建」按钮
                                    aiDraft = com.qql2.condense.chat.DraftGoal(cp.title, cp.cores)
                                    runFineGrain(cp.cores, cp.title) { _, _ -> }
                                }
                            }
                        },
                        trailingContent = {
                            // 列表项尾部的「进入」指示用 M3 标准图标，不用字符箭头：
                            // 字符的粗细/基线跟着字阶走，和旁边文字挤在一起；图标有固定的 24dp 视觉框。
                            Icon(
                                Icons.Default.ChevronRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        },
                        colors = ListItemDefaults.colors(
                            containerColor = Surface2.inset(),
                            selectedContainerColor = Surface2.inset(),
                        ),
                        modifier = Modifier.padding(top = Sp.sm).clip(Rd.inner),
                    ) {
                        Text(
                            "上次${if (maintainCp) "补目标" else "起草"}「${cp.title}」跑到 $finished/$total 批 · 继续",
                            style = Ty.caption(),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                // 细粒度开关（S158/S194）：**两个模式共用**。
                // 以前只在「起草新目标」里显示，补目标时这个选项凭空消失——同一件事
                // （要不要挑到每条陈述/关系）在两个模式里只能有一个答案。放在分段控件
                // 与输入框之间：先定粒度，再写想学/想补什么。
                FineGrainToggle(
                    checked = fineGrain,
                    onChange = {
                        fineGrain = it
                        com.qql2.condense.data.AppPrefs.setFineGrainDraft(ctx, it)
                    },
                )
                if (aiMaintain) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = Sp.sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("补进", style = Ty.caption())
                        Spacer(Modifier.width(Sp.sm))
                        Box {
                            AssistChip(
                                onClick = { goalMenuOpen = true },
                                label = {
                                    Text(
                                        goalName,
                                        style = Ty.caption(),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                trailingIcon = {
                                    Icon(
                                        Icons.Default.ArrowDropDown,
                                        contentDescription = null,
                                        Modifier.size(AssistChipDefaults.IconSize),
                                    )
                                },
                                shape = Rd.pill,
                                modifier = Modifier.widthIn(max = 200.dp),
                            )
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
                        "只建议新增。",
                        style = Ty.caption(),
                        modifier = Modifier.padding(top = Sp.xs),
                    )
                }

                // 输入框和主按钮**同一行**（S86 实测修）：上下排的时候，键盘弹起来
                // 会把抽屉底顶到输入框下沿，按钮正好落在键盘后面——打完字找不到「挑节点」。
                //
                // S198：框改成**动态高度**（1~6 行）——这里会贴考纲、大纲、书目录这类长提示词，
                // 单行框里只能看见最后几个字，等于盲打。超过 6 行在框内自己滚，不再往上长，
                // 否则键盘一弹就把抽屉里的建议卡挤没了。按钮跟着改底部对齐：框变高时
                // 它贴着下沿，不会在输入过程中上下漂。
                Row(
                    Modifier.fillMaxWidth().padding(top = Sp.sm),
                    verticalAlignment = Alignment.Bottom,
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
                        // S198：minLines=1 时高度与原来的单行框一致，只是能长了
                        minLines = 1,
                        maxLines = 6,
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

                // S197：正在跑的时候把模型的实时数据流摊开——思考链路 / 输出文本 / 累计字数。
                //
                // 为什么条件是两个而不是一个 `busy`：起草（drafting）结束到细粒度第一批
                // 开始之间有个空档，`drafting` 已经变 false、`fineProgress` 已经非空。
                // 只判 drafting 的话卡片会闪一下消失再出现；两个条件或起来才是**连续**的一条线。
                // 「正在跑的时候」也要判：跑完不撤卡片，用户会以为它还在写。
                if (drafting || fineProgress != null) {
                    LiveStreamCard(goalStream.state, goalStage)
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
                                                        // byAi = true：起草后 AI 挑剩的条目，不算用户否决（S196）
                                                        com.qql2.condense.data.CoreOps.goalSetItemIn(
                                                            dir, id, t, item, false, byAi = true,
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
                        fineLine = when {
                            fineProgress != null ->
                                "细到条目：第 ${fineProgress!!.first}/${fineProgress!!.second} 批…"
                            finePicks != null -> {
                                val n = finePicks!!.values.sumOf { it.size }
                                val tail = if (fineFailed > 0) "；有 $fineFailed 批没跑成，那些节点按整节点补" else ""
                                "已细到 $n 条陈述/关系（${finePicks!!.size} 个节点）$tail"
                            }
                            else -> null
                        },
                        fineBusy = fineProgress != null,
                        picks = finePicks,
                        nodes = displayNodes,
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
                TextButton(
                    onClick = {
                        pendingDelete = null
                        onDelete(g.id)
                    },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            },
        )
    }

    // 改名（S84）：短表单，预填原名并全选，直接打字就是替换。
    // **失败不关框**——空名/重名的原因要留在输入框下面，关掉就得从头再点一次。
    pendingRename?.let { g ->
        // 短表单：走 ImeSafeAlertDialog，键盘弹起时输入框与「保存」都在键盘上方（S165）
        ImeSafeAlertDialog(
            onDismissRequest = { pendingRename = null },
            title = { Text("改目标名字", style = MaterialTheme.typography.headlineSmall) },
            confirmButton = {
                TextButton(
                    onClick = {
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
                    },
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { pendingRename = null }) { Text("取消") }
            },
        ) {
            Column {
                OutlinedTextField(
                    value = renameDraft,
                    onValueChange = {
                        renameDraft = it
                        renameErr = null
                    },
                    label = { Text("目标名字", style = MaterialTheme.typography.labelSmall) },
                    singleLine = true,
                    isError = renameErr != null,
                    modifier = Modifier.fillMaxWidth(),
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
        }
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
internal fun GoalRow(
    label: String,
    detail: String?,
    selected: Boolean,
    onSelect: () -> Unit,
    onRename: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    ListItem(
        selected = selected,
        onClick = onSelect,
        leadingContent = {
            // 选择点：圆环 / 实心点表达「现在看的是它」，不靠读字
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
        },
        trailingContent = {
            if (onRename != null || onDelete != null) {
                RowOverflowMenu(onRename = onRename, onDelete = onDelete)
            }
        },
        supportingContent = detail?.let {
            { Text(it, style = Ty.caption(), maxLines = 1, overflow = TextOverflow.Ellipsis) }
        },
        // S194 视觉修正：`selected = true` 时 M3 走 `selectedContainerColor`，
        // 只传 `containerColor` 会被忽略——于是这一行实际铺的是默认的灰紫（secondaryContainer），
        // 和「我的目标」区的底色、上面分段控件的色块混成一片。现在显式给选中态：
        // 一层很淡的主色雾（12%），「我在看哪个目标」靠左边的实心点 + 主色标题表达，
        // 不靠一整条高饱和色块。
        colors = ListItemDefaults.colors(
            containerColor = Color.Transparent,
            selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
            selectedContentColor = MaterialTheme.colorScheme.primary,
            selectedSupportingContentColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.8f),
        ),
        modifier = Modifier.clip(Rd.inner),
    ) {
        Text(
            label,
            style = Ty.row(),
            color = if (selected) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 行尾「⋯」：改名 / 删除。删除在这里是**菜单项**，不是常驻红字。 */
@Composable
private fun RowOverflowMenu(onRename: (() -> Unit)?, onDelete: (() -> Unit)?) {
    var open by remember { mutableStateOf(false) }
    Box(contentAlignment = Alignment.Center) {
        IconButton(onClick = { open = true }) {
            Icon(
                Icons.Default.MoreVert,
                contentDescription = "更多操作",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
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
    OutlinedButton(
        onClick = onClick,
        shape = Rd.inner,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(Icons.Default.Add, contentDescription = null, Modifier.size(18.dp))
        Spacer(Modifier.width(Sp.xs))
        Text("新建目标", style = Ty.row())
    }
}

/** AI 区标题行：整行可点，右侧一个箭头。 */
@Composable
private fun AiHeader(open: Boolean, onToggle: () -> Unit) {
    ListItem(
        onClick = onToggle,
        trailingContent = {
            Icon(
                if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (open) "收起" else "展开",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    ) {
        Text("让 AI 挑节点", style = Ty.section())
    }
}

/**
 * 两模式分段控件。M3 的分段按钮就是干这个的：选中态、命中区、读屏角色全由规范给，
 * 不用自己画「两枚裸文字只变颜色」。
 *
 * S194 视觉修正：以前走 M3 默认色——选中段是 secondaryContainer 的**灰紫色块**，
 * 未选段只有描边，两个半段一左一右像两块不同材质拼起来的，深色下尤其脏。
 * 现在只让**选中那一段**有颜色（一层很淡的主色雾 + 主色文字），未选段透明；
 * 两段的边框同色，所以整条仍是一枚完整的药丸，不是两块拼图。勾图标去掉——
 * 选中态已经够明确，多一个勾只会把文字挤歪。
 */
@Composable
private fun ModeSwitch(maintain: Boolean, canMaintain: Boolean, onChange: (Boolean) -> Unit) {
    val labels = listOf("起草新目标", "补齐已有目标")
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        labels.forEachIndexed { i, text ->
            val active = if (i == 0) !maintain else maintain
            SegmentedButton(
                selected = active,
                onClick = { onChange(i == 1) },
                enabled = if (i == 0) true else canMaintain,
                shape = SegmentedButtonDefaults.itemShape(i, labels.size),
                icon = {},
                colors = SegmentedButtonDefaults.colors(
                    activeContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                    activeContentColor = MaterialTheme.colorScheme.primary,
                    activeBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f),
                    inactiveContainerColor = Color.Transparent,
                    inactiveContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    inactiveBorderColor = MaterialTheme.colorScheme.outlineVariant,
                ),
            ) { Text(text, style = MaterialTheme.typography.labelMedium) }
        }
    }
}

/**
 * 细粒度开关（S194）：不用 `ListItem(checked=…)`。
 *
 * ListItem 在 checked/selected 时会自动铺一层 `selectedContainerColor`（默认偏灰紫），
 * 于是「页面底 → 灰紫块 → 勾选框」三层色叠在一起，在深色主题下就是一团糊。
 * 这里只留一个勾选框 + 两行文字，整行可点，底色始终透明。
 */
@Composable
private fun FineGrainToggle(checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = Sp.sm)
            .clip(Rd.inner)
            .clickable { onChange(!checked) }
            .padding(vertical = Sp.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Spacer(Modifier.width(Sp.xs))
        Column(Modifier.weight(1f)) {
            Text(
                "细到每条陈述 / 每条关系",
                style = Ty.caption(),
                color = MaterialTheme.colorScheme.onSurface,
            )
            // S248：只留代价，「逐节点读正文挑条目」是这个开关怎么做事的说明——用户
            // 要知道的是「花多少」，不是实现路径。
            Text(
                "约几分钟 · token 8 倍",
                style = Ty.caption(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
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
                    fineLine ?: "${cores.size} 个核心节点",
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
            ListItem(
                onClick = { openNode = if (open) null else c },
                leadingContent = {
                    Icon(
                        if (open) Icons.Default.ExpandLess else Icons.Default.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                },
                trailingContent = {
                    Text(
                        if (picked != null) "${picked.size} 条" else "整节点",
                        style = Ty.caption(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp),
            ) {
                Text(c, style = Ty.caption(), maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                } else {
                    NodeItemsBlock(n, picked, Modifier.padding(start = 20.dp))
                }
            }
        }
        if (cores.size > DRAFT_PREVIEW_CORES) {
            TextButton(
                onClick = { showAll = !showAll },
                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp),
            ) {
                Text(
                    if (showAll) "收起" else "…还有 ${cores.size - DRAFT_PREVIEW_CORES} 个 · 点开看全部",
                    style = Ty.caption(),
                )
            }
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

/**
 * 目标 AI 实时流卡片的阶段名（S197）。
 *
 * 为什么不是一个固定的「模型实时数据流」：这里一个动作会发**多次**请求
 * （起草 1 次，细粒度再来 N 批），用户看到的是「20 秒一轮、每轮都可能静默」。
 * 标题要说清现在在第几步，否则字数在涨也不知道涨的是哪一段。
 */
private const val AI_STAGE_DRAFT = "AI 正在起草目标"
private const val AI_STAGE_MAINTAIN = "AI 正在找要补的节点"

/** 细粒度逐批挑条目：批次要进标题，不然「第 3/7 批」只出现在结果卡里，起草阶段看不到。 */
private fun aiStageFine(seq: Int, total: Int) = "AI 正在读第 $seq/$total 批正文挑条目"

/**
 * 目标 AI 请求的读超时（2026-12-08）。
 *
 * `ChatApi` 默认 180s 是给「节点对话」定的：一轮问答几十秒。
 * 目标起草 / 补目标不是——它要把整库节点清单 + 材料读完再推理，
 * 真机实测 **202s 才断开**（`chat #1 等回复 202908ms SocketTimeoutException`），
 * 180s 必然踩超时、白烧一遍思考再重试。这里按「一次长推理」给到 10 分钟。
 */
private const val GOALS_READ_TIMEOUT_MS = 600_000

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
 * 抽查清单（S160 二轮 / S194 抽成共用）：这个节点里**每一条**都在这儿——
 * 细粒度下 ✓ 是挑进目标的、✗ 是被放掉的；粗模式下全部 ✓。
 *
 * 「没挑中的」也必须看得见：只给「挑了什么」不给「没挑什么」，
 * 用户没法判断 AI 是挑得准，还是把相关的漏了。
 *
 * 起草结果卡与补目标建议卡**共用这一个**——两处口径必须一致，
 * 否则同一个节点在两个入口里的「挑了 3/12 条」会对不上。
 */
@Composable
internal fun NodeItemsBlock(
    n: com.qql2.condense.data.CondenseNode,
    picked: List<String>?,
    modifier: Modifier = Modifier,
) {
    var showAllItems by remember(n.title, picked) { mutableStateOf(false) }
    val rows = nodeItemRows(n, picked)
    val inCount = rows.count { it.inGoal }
    Column(modifier.padding(top = 2.dp)) {
        Text(
            if (picked == null) {
                "${n.statements.size} 条陈述 · ${n.edges.size} 条关系"
            } else {
                "挑了 $inCount / 共 ${rows.size} 条"
            },
            style = Ty.caption(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val shownItems = if (showAllItems) rows else rows.take(DRAFT_NODE_PREVIEW_ITEMS)
        shownItems.forEach { r ->
            Row(
                Modifier.padding(top = 1.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    if (r.inGoal) Icons.Default.Check else Icons.Default.Close,
                    contentDescription = if (r.inGoal) "在目标里" else "不在目标里",
                    tint = if (r.inGoal) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                    },
                    modifier = Modifier.size(14.dp),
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
            TextButton(
                onClick = { showAllItems = true },
                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp),
            ) { Text("…还有 ${rows.size - shownItems.size} 条", style = Ty.caption()) }
        } else if (showAllItems && rows.size > DRAFT_NODE_PREVIEW_ITEMS) {
            TextButton(
                onClick = { showAllItems = false },
                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp),
            ) { Text("收起", style = Ty.caption()) }
        }
    }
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
    /** 细粒度那一段的说明（进度 / 结果）。null = 没开细粒度。 */
    fineLine: String? = null,
    /** 细粒度还在跑：这时条目还没挑完，不许写盘（写进去就是整节点）。 */
    fineBusy: Boolean = false,
    /** 细粒度挑出的条目：节点 → 条目 id。null = 没跑细粒度（整节点补）。 */
    picks: Map<String, List<String>>? = null,
    /** 全库节点：把条目 id 还原成正文给人看。 */
    nodes: List<com.qql2.condense.data.CondenseNode> = emptyList(),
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
        fineLine?.let {
            Text(
                it,
                style = Ty.caption(),
                color = if (fineBusy) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.padding(top = 2.dp),
            )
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
                AddCheckRow(
                    text = t,
                    checked = t in selected,
                    node = nodes.firstOrNull { it.title == t },
                    picked = picks?.get(t),
                    onToggle = { onToggle(t) },
                )
            }
            Row(
                Modifier.fillMaxWidth().padding(top = Sp.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = { onAll(selected.size != adds.size) },
                    shape = Rd.pill,
                ) {
                    Text(if (selected.size == adds.size) "全不选" else "全选", style = Ty.caption())
                }
                Spacer(Modifier.weight(1f))
                ActionPill(
                    when {
                        applying -> "加入中…"
                        fineBusy -> "正在挑条目…"
                        else -> "加入 ${selected.size} 个"
                    },
                    tone = PillTone.PRIMARY,
                    enabled = selected.isNotEmpty() && !applying && !fineBusy,
                    onClick = onApply,
                )
            }
        }
    }
}

/** 卡片标题行右侧的「清掉」：丢掉这次 AI 的结果，不写盘。 */
@Composable
private fun ClearChip(onClick: () -> Unit) {
    TextButton(onClick = onClick) { Text("清掉", style = Ty.caption()) }
}

/**
 * 一条可勾选的建议。整行可点（勾选），行尾箭头展开看**这个节点里挑中了哪几条**。
 *
 * S194：补目标接上细粒度之后，只勾「要不要这个节点」不够——用户得能核对
 * 「它挑的是不是我要背的那几句」。展开内容与起草结果卡共用 [NodeItemsBlock]。
 */
@Composable
private fun AddCheckRow(
    text: String,
    checked: Boolean,
    onToggle: () -> Unit,
    node: com.qql2.condense.data.CondenseNode? = null,
    picked: List<String>? = null,
) {
    var open by remember(text) { mutableStateOf(false) }
    Column {
        ListItem(
            checked = checked,
            onCheckedChange = { onToggle() },
            leadingContent = { Checkbox(checked = checked, onCheckedChange = null) },
            trailingContent = if (node == null) {
                null
            } else {
                {
                    IconButton(onClick = { open = !open }) {
                        Icon(
                            if (open) Icons.Default.ExpandLess else Icons.Default.ChevronRight,
                            contentDescription = if (open) "收起条目" else "看挑了哪些条目",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            },
            // checked 会触发 M3 的 selectedContainerColor（默认灰紫）；勾选框本身已经说清
            // 「选没选中」，整行再铺一块色只会和卡片底色叠成污渍（S194）。
            colors = ListItemDefaults.colors(
                containerColor = Color.Transparent,
                selectedContainerColor = Color.Transparent,
                selectedContentColor = MaterialTheme.colorScheme.onSurface,
            ),
        ) {
            Text(text, style = Ty.row(), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (open && node != null) {
            NodeItemsBlock(node, picked, Modifier.padding(start = 56.dp, bottom = 4.dp))
        }
    }
}
