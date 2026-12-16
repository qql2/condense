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

    val ctx = androidx.compose.ui.platform.LocalContext.current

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
 * picked != null（细粒度）：**没采用的排在前面**、采用的跟在后面——抽查时先看 AI
 * 放掉了什么（那是用户唯一没法从别处知道的信息），再看它选了什么；
 * 两组内部保持节点原有顺序（稳定排序）。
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
    // S256：✗（没采用）排前面。预览只铺 5 行，原来 adopted 在前时界面上永远只有 ✓，
    // 打叉的那几条被「…还有 N 条」折在下面——用户说的「看不出哪些没采用」就是这个。
    if (keep != null) rows.sortBy { it.inGoal }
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
            // S256：把「不采用」的条数写在标题上。原来只写「挑了 3 / 共 12 条」，
            // 扫一眼分不出剩下的 9 条是「打叉了」还是「没显示」——用户的原话是
            // 「每个节点展开都是打勾，看不出哪些陈述/关系是没采用、没进入目标的」。
            if (picked == null) {
                "${n.statements.size} 条陈述 · ${n.edges.size} 条关系"
            } else {
                "挑了 $inCount / 共 ${rows.size} 条 · ${rows.size - inCount} 条 ✗ 不进目标"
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
