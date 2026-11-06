package com.qql2.condense.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import com.qql2.condense.data.Goal

/**
 * 学习目标管理：切换 / 新建 / **改名** / 删除。**只有这一份实现**。
 *
 * 为什么单独抽出来（S66）：原来这套 UI 只写在「知识库」页里，而且整块被
 * `if (goals.isNotEmpty())` 包着——**一个目标都没有的时候，连「新建」的入口都不存在**。
 * 用户换了新库（`repos/通用知识` 没有 goals.json）就完全找不到建目标的地方。
 *
 * 现在两个入口共用这一份：
 * - 知识库页的「目标」卡片（永远显示，空时直接写「新建」）
 * - 复习页目标胶囊行末尾的「＋」（目标在复习页最有用，就在那儿管）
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
    currentGoalId: String?,
    onSwitch: (String?) -> Unit,
    onCreate: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    /** 起草出目标并保存后调用方的重扫（快照里的 goals 才会更新） */
    onReload: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    var draft by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<String?>(null) }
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

    // ── AI 起草（S71）──
    //
    // 「目标」这件事最费劲的不是点选，而是**挑哪些节点**。所以给你一个说人话的入口：
    // 说一句「这个月想搞懂 XREAL 的渲染管线」，模型从全库节点里挑核心集，你确认才落盘。
    // 与 PC 的 /api/goal/draft 同一个提示词（core 里那一份），两端挑出来的应该一致。
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var ask by remember { mutableStateOf("") }
    var drafting by remember { mutableStateOf(false) }
    var aiDraft by remember { mutableStateOf<com.qql2.condense.chat.DraftGoal?>(null) }
    var draftErr by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

    fun runDraft() {
        val text = ask.trim()
        if (text.isEmpty() || drafting) return
        val cfg = com.qql2.condense.chat.ChatSettings.load(ctx)
        if (!cfg.configured) {
            draftErr = "还没配模型。先到 设置 → 模型 填一次 Key。"
            return
        }
        drafting = true
        draftErr = null
        aiDraft = null
        scope.launch {
            runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val (system, user) = com.qql2.condense.data.CoreOps.goalDraftPrompt(
                        com.qql2.condense.data.KnowledgeStore.nodesDir(ctx),
                        text,
                    )
                    com.qql2.condense.chat.ChatApi(cfg.endpoint, cfg.apiKey, cfg.model)
                        .chat(system, emptyList(), user)
                }
            }.onSuccess { r ->
                when (r) {
                    is com.qql2.condense.chat.ChatResult.Ok -> {
                        val g = com.qql2.condense.chat.GoalDraft.parse(r.reply)
                        if (g == null) {
                            draftErr = "AI 这次没给出能用的结果（可能被截断）。再试一次，或改成手动新建。"
                        } else {
                            aiDraft = g
                        }
                    }
                    is com.qql2.condense.chat.ChatResult.Fail -> draftErr = "起草失败：${r.reason}"
                }
            // 不再加「起草失败：」——`call()` 抛出的 message 已经带「起草目标：」前缀，
            // 两层拼起来会变成「起草失败：起草目标：…」，反而把真正的原因挤到后面。
            }.onFailure { draftErr = it.message ?: it.javaClass.simpleName }
            drafting = false
        }
    }

    LaunchedEffect(goals.size, pendingTitle) {
        val t = pendingTitle ?: return@LaunchedEffect
        goals.firstOrNull { it.title == t }?.let { g ->
            onSwitch(g.id)
            pendingTitle = null
            hint = "已新建并切到「$t」"
        }
    }

    CondenseSheet(
        title = "学习目标",
        subtitle = "选中就只看它的节点；删掉只删这层计划，节点和陈述不动",
        onDismiss = onDismiss,
    ) {
        Column(Modifier.padding(horizontal = 18.dp)) {
            // ── AI 起草 ──
            Text(
                "让 AI 起草",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                "说一句你想学什么，AI 从全库挑出「不掌握就做不成」的核心节点。它只出草稿，" +
                    "你点「创建」才写进 goals.json；节点权重默认「核心」，之后在脑图里能改。",
                style = Ty.caption(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp, bottom = 6.dp),
            )
            OutlinedTextField(
                value = ask,
                onValueChange = {
                    ask = it
                    draftErr = null
                },
                placeholder = {
                    Text("比如：这个月想搞懂 XREAL 的渲染管线", style = Ty.caption())
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        drafting -> "正在挑…（要等十几秒）"
                        saving -> "正在创建…"
                        else -> "AI 挑节点"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = if (ask.isBlank() || drafting || saving) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    modifier = Modifier
                        .clickable(enabled = ask.isNotBlank() && !drafting && !saving) { runDraft() }
                        .padding(vertical = 6.dp, horizontal = 2.dp),
                )
                Spacer(Modifier.weight(1f))
                if (aiDraft != null || draftErr != null) {
                    Text(
                        "清掉",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .clickable {
                                aiDraft = null
                                draftErr = null
                            }
                            .padding(vertical = 6.dp, horizontal = 2.dp),
                    )
                }
            }
            draftErr?.let {
                Text(
                    it,
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            aiDraft?.let { g ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .background(
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                            RoundedCornerShape(10.dp),
                        )
                        .padding(12.dp),
                ) {
                    Text(g.title, style = Ty.row(), fontWeight = FontWeight.Medium)
                    Text(
                        "${g.cores.size} 个核心节点",
                        style = Ty.caption(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    g.cores.take(8).forEach { c ->
                        Text("· $c", style = Ty.caption(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (g.cores.size > 8) {
                        Text(
                            "…还有 ${g.cores.size - 8} 个",
                            style = Ty.caption(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        Spacer(Modifier.weight(1f))
                        Text(
                            if (saving) "创建中…" else "创建这个目标",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (saving) MaterialTheme.colorScheme.onSurfaceVariant
                            else MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clickable(enabled = !saving) {
                                    val nodes = g.cores.associateWith { 3 }
                                    saving = true
                                    draftErr = null
                                    scope.launch {
                                        runCatching {
                                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                                com.qql2.condense.data.CoreOps.goalSave(
                                                    com.qql2.condense.data.KnowledgeStore.nodesDir(ctx),
                                                    g.title,
                                                    nodes,
                                                    "draft",
                                                )
                                            }
                                        }.onSuccess { id ->
                                            onSwitch(id)
                                            onReload()
                                            hint = "已创建「${g.title}」· ${g.cores.size} 个核心节点，已切过去"
                                            aiDraft = null
                                            ask = ""
                                        }.onFailure {
                                            draftErr = "创建失败：${it.message ?: it.javaClass.simpleName}"
                                        }
                                        saving = false
                                    }
                                }
                                .padding(8.dp),
                        )
                    }
                }
            }

            HorizontalDivider(Modifier.padding(vertical = 10.dp))

            if (goals.isEmpty()) {
                Text(
                    "还没有目标。\n\n" +
                        "目标就是一份学习计划：先建一个（比如「这个月要搞懂 XREAL 的渲染管线」），" +
                        "再去脑图里给节点标「核心 / 相关 / 了解」，复习和筛选就只看这些节点。",
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }

            GoalRow(
                label = "不限目标（全部节点）",
                detail = null,
                selected = currentGoalId == null,
                onSelect = {
                    onDismiss()
                    onSwitch(null)
                },
            )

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

            HorizontalDivider(Modifier.padding(vertical = 10.dp))

            OutlinedTextField(
                value = draft,
                onValueChange = {
                    draft = it
                    err = null
                },
                label = { Text("新建目标", style = MaterialTheme.typography.labelSmall) },
                placeholder = { Text("比如：XREAL 渲染管线", style = Ty.caption()) },
                singleLine = true,
                isError = err != null,
                modifier = Modifier.fillMaxWidth(),
            )
            err?.let {
                Text(
                    it,
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            hint?.let {
                Text(
                    it,
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 12.dp)) {
                Spacer(Modifier.weight(1f))
                Text(
                    "创建",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (draft.isBlank()) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    modifier = Modifier
                        .clickable(enabled = draft.isNotBlank()) {
                            val name = draft.trim()
                            runCatching { onCreate(name) }
                                .onSuccess {
                                    draft = ""
                                    err = null
                                    pendingTitle = name
                                }
                                .onFailure { err = it.message ?: "创建失败" }
                        }
                        .padding(8.dp),
                )
            }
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
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                    )
                    renameErr?.let {
                        Text(
                            it,
                            style = Ty.caption(),
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 4.dp),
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
 * 一行目标。整行可点 = 选中并关掉抽屉；右侧「改名」「删」是**两个独立**点击区，
 * 都不与行点击共用——尤其删是不可撤销的动作，不能落在「点一下目标」的同一条热区里。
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
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier
                .weight(1f)
                .clickable { onSelect() }
                .padding(vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (selected) "✓" else " ",
                style = Ty.row(),
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                label,
                style = Ty.row(),
                color = if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (detail != null) {
                Spacer(Modifier.width(6.dp))
                Text(
                    detail,
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (onRename != null) {
            Text(
                "改名",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .clickable { onRename() }
                    .padding(horizontal = 8.dp, vertical = 11.dp),
            )
        }
        if (onDelete != null) {
            Text(
                "删",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .clickable { onDelete() }
                    .padding(horizontal = 10.dp, vertical = 11.dp),
            )
        }
    }
    Spacer(Modifier.height(0.dp))
}
