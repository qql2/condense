package com.qql2.condense.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qql2.condense.data.CompareStatus
import com.qql2.condense.data.CoreOps
import com.qql2.condense.data.KnowledgeStore
import com.qql2.condense.data.Proposal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 质检台（S14）：AI 比对报告的落点。
 *
 * 提取完新材料之后，`compare` 会写一份 `proposals.json`——哪里跟已有图谱矛盾、
 * 哪两条其实是一回事、该连哪条边、哪个新词该进边类型词表。**手机端原来完全看不到它**：
 * 内核算了、文件在盘上，但界面上没有任何入口。等于「AI 提了建议，没人知道」。
 *
 * 只读展示 + 跳到相关节点。忽略/确认还没有内核接口（Web 端的 dismiss 写
 * `proposals.json` 的 ignored 字段），等接口下沉后再补——**不做假按钮**：
 * 点了没反应比没有更糟，这是 S4 就定下的纪律。
 */
@Composable
fun QualityScreen(
    nodesDir: java.io.File,
    /** 整库节点（S203）：别名覆盖要从这里数，缺别名清单也来自这里 */
    nodes: List<com.qql2.condense.data.CondenseNode> = emptyList(),
    onOpenNode: (String) -> Unit,
    /** 「让 Agent 补别名」：带去 Agent 页并当场开跑（S203） */
    onAskAgent: (String) -> Unit = {},
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<Proposal>?>(null) }
    var generatedAt by remember { mutableStateOf<String?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableStateOf(0) }
    // S256：比对流水线的状态。这是「为什么这里是空的」的唯一答案来源——
    // 没有它，用户分不清「AI 看过了没问题」和「这条流水线从来没跑过」。
    val root = nodesDir.parentFile ?: nodesDir
    var cmp by remember { mutableStateOf(CompareStatus.read(root)) }
    var comparing by remember { mutableStateOf(false) }
    val alias = remember(nodes) { com.qql2.condense.data.AliasCoverage.of(nodes) }
    // 进场窗口（S29）：和复习列表同一条规矩——只给第一屏，划进来的一律直接出现。
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(Motion.STAGGER_SETTLE_MS.toLong())
        settled = true
    }

    LaunchedEffect(nodesDir, tick) {
        withContext(Dispatchers.IO) {
            runCatching { CoreOps.proposals(KnowledgeStore.nodesDir(ctx)) }
                .onSuccess {
                    items = it.items
                    generatedAt = it.generatedAt
                    err = null
                }
                .onFailure { err = it.message ?: "读提案失败" }
        }
        // 状态文件与提案一起重读：比对刚跑完时两者必须同时更新，
        // 否则会出现「提案 3 条 · 状态说没跑过」这种自相矛盾的界面。
        cmp = withContext(Dispatchers.IO) { CompareStatus.read(root) }
    }

    // **fillMaxSize 不能省**（S44）：只写 fillMaxWidth 时，这一列会被分页容器居中，
    // 整页内容浮在屏幕中间（标题在 55% 高度处），看起来像加载失败。
    //
    // 顶部安全区（S73）：MainActivity 不再统一留白，这一页是「固定标题 + 列表滚动」，
    // 标题必须自己避开状态栏/挖孔。它不是滚动内容，所以用固定 padding 是对的——
    // 这一页的标题本来就不该滚走（列表滚动时它要一直在）。
    Column(
        Modifier
            .fillMaxSize()
            .padding(top = topSafeInset()),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Sp.screen)) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("质检台", style = Ty.screen())
                // 「重新读取」在 S119 挪到底部拇指区：这一页只有这一枚动作，
                // 而它原来待在右上角——全屏最难够到的地方，却要每次比对完点一次。
            }

            err?.let {
                Text(
                    "读不出提案：$it",
                    style = Ty.body(),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = Sp.screen)) {
        val list = items
        // 别名是这一页的**常驻**内容（S203），不跟着提案的加载/空态消失：
        // 「这个库有没有别名的习惯」跟「今天有没有待裁决提案」是两件独立的事。
        LazyColumn(verticalArrangement = Arrangement.spacedBy(Sp.sm)) {
            // S256：比对流水线状态放最上面——这一页空着的时候，用户第一眼要读到
            // 「为什么空」，而不是一句「没有待裁决的提案」。
            item {
                CompareCard(
                    state = cmp,
                    comparing = comparing,
                    onRun = { all ->
                        if (comparing) return@CompareCard
                        comparing = true
                        scope.launch {
                            runCatching {
                                // 默认只比最新一批（几分钟内能回来）；全库由用户明确点
                                CompareStatus.run(ctx, root, nodes, if (all) "" else null)
                            }.onSuccess {
                                cmp = it
                                tick++
                            }.onFailure {
                                err = it.message ?: "比对失败"
                                cmp = withContext(Dispatchers.IO) { CompareStatus.read(root) }
                            }
                            comparing = false
                        }
                    },
                )
            }
            item {
                AliasCard(
                    summary = alias,
                    onAskAgent = onAskAgent,
                )
            }
            when {
                list == null -> item { Text("读取中…", style = Ty.caption()) }
                list.isEmpty() -> item { EmptyProposals() }
                else -> {
                    item {
                        Text(
                            "${list.size} 条待裁决" + (generatedAt?.let { " · 比对于 $it" } ?: ""),
                            style = Ty.caption(),
                        )
                    }
                    itemsIndexed(list, key = { _, p -> p.id }) { i, p ->
                    ProposalCard(
                        p = p,
                        onOpenNode = onOpenNode,
                        // 交错进场 + 让位动画（S28）：忽略掉一条之后它是「消失」，
                        // 默认实现让剩下的卡片瞬移补位，看着像列表抖了一下。
                        modifier = Modifier
                            .staggerIn(i, key = p.id, enabled = !settled)
                            .animateItem(),
                        onDismiss = { id ->
                            scope.launch {
                                runCatching {
                                    withContext(Dispatchers.IO) {
                                        CoreOps.proposalDismiss(KnowledgeStore.nodesDir(ctx), id)
                                    }
                                }.onSuccess { tick++ }
                                    .onFailure { err = it.message ?: "忽略失败" }
                            }
                        },
                    )
                    }
                    item { Spacer(Modifier.height(Sp.xl)) }
                }
            }
        }
        }

        // ── 底部拇指区（S119）────────────────────────────────────
        // 只有一枚动作也放这里：单手时"有按钮"和"够得着"是两件事。
        // 右手贴右、左手贴左，与其它页的 dock 同一条规矩。
        ThumbDock {
            val hand = LocalHandedness.current
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = if (hand.isLeft) Arrangement.Start else Arrangement.End,
            ) {
                ActionPill(text = "重新读取", onClick = { tick++ })
            }
        }
    }
}

/**
 * 比对流水线状态卡（S256）。
 *
 * 这一页空着的真正原因，用户没有任何办法从别处知道。三种空态必须分开说：
 * 1. 从没跑过（老版本 / 新库）——**这是流程失效**，不是没问题；
 * 2. 跑了，但没有新陈述（范围写清）；
 * 3. 看了 N 条，没有值得裁决的问题——**这才是真的没问题**。
 */
@Composable
private fun CompareCard(
    state: com.qql2.condense.data.CompareStatus.State?,
    comparing: Boolean,
    onRun: (all: Boolean) -> Unit,
) {
    SectionCard(
        title = "比对流水线",
        subtitle = if (comparing) "正在比对…" else (state?.at?.let { "上次 $it" } ?: "从没跑过"),
    ) {
        when {
            comparing -> {
                Text(
                    "正在把新陈述和已有图谱逐条比。每 6 条一批问模型；融合提案当场自动执行。" +
                        "第一次跑要几分钟，跑完这里会写结论。",
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            state == null -> {
                Text(
                    "这里空着不是「没有问题」：这台机器从来没跑过比对（旧版没有这一环）。",
                    style = Ty.body(),
                    color = MaterialTheme.colorScheme.error,
                )
                Text(
                    "点「比对最新一批」跑一次，跑完会把「看了多少条、得几条提案」写在这里。",
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            else -> {
                Text(
                    state.verdict,
                    style = Ty.body(),
                    color = if (state.error != null) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    "范围：${state.sinceLabel}" +
                        (if (state.ms > 0) " · 用时 ${state.ms / 1000}s" else ""),
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "提取落盘后会自己跑一次；换库/大改之后想手动核对就点下面。",
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Sp.sm)) {
            ActionPill(
                text = "比对最新一批",
                tone = PillTone.PRIMARY,
                enabled = !comparing,
                onClick = { onRun(false) },
            )
            ActionPill(
                text = "全库比对",
                enabled = !comparing,
                onClick = { onRun(true) },
            )
        }
    }
}

/**
 * 别名覆盖卡（S203）。
 *
 * 放在质检台最上面而不是塞进「更多」：它是这一页唯一一个**可以直接动手**的质量项
 * （提案只能逐条裁决）。缺得多的时候，用户第一眼该看到的是「还有 40 个节点没有被叫法」，
 * 而不是「今天没有待裁决提案」。
 *
 * ## 为什么缺口是**列表**而不是「缺别名：甲、乙、丙…」一句话（S205b）
 *
 * 上一版把最多 10 个节点名用顿号串成一句 `Ty.caption()`（M3 bodySmall + onSurfaceVariant）。
 * 三处都不合 M3：
 *  1. **字阶用错**——bodySmall 是「说明文字」的角色，节点名在这张卡上就是**内容本身**，
 *     该走列表项的行标题（M3 里是 bodyLarge）；
 *  2. **一行里塞多个实体**——M3 里「一组条目」的载体是 List（每行一项），不是句子；
 *     顿号串在一起，读屏用户听到的是一整段谁也记不住的话；
 *  3. **没有展开机制**——第 11 个以后只剩「…」，用户既看不到是谁，也没法让它出现。
 * 现在每项一行 M3 [ListItem]（56dp 最小高度、contentPadding 归零与卡标题对齐），
 * 先列 [MISSING_PREVIEW] 个，「还有 N 个」是一枚可点的展开开关——和起草卡同一个规矩。
 *
 * **已有别名的节点不出现**（S204）：这页是待办，不是台账。
 */
@Composable
private fun AliasCard(
    summary: com.qql2.condense.data.AliasCoverage.Summary,
    onAskAgent: (String) -> Unit,
) {
    var showAll by remember { mutableStateOf(false) }
    SectionCard(
        title = "别名覆盖",
        subtitle = "${summary.covered} / ${summary.total} 个节点有别名",
    ) {
        when {
            summary.total == 0 -> Text("这个库还没有节点", style = Ty.caption())
            summary.missing.isEmpty() -> Text("全部节点都有别名", style = Ty.caption())
            else -> {
                val shown =
                    if (showAll) summary.missing else summary.missing.take(MISSING_PREVIEW)
                shown.forEach { name ->
                    // 只读行不挂 onClick：这不是待办列表，点它没有下一步（S4 不做假按钮）。
                    // 文字**不传 style**：M3 的 ListItem 自己给行标题的 bodyLarge + onSurface
                    // （见 ListItemDefaults 的 LocalTextStyle）；手写 `Ty.caption()` 会把
                    // 正文降成"说明文字"那一档——这正是上一版不符规范的地方。
                    ListItem(
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp),
                    ) {
                        Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (summary.missing.size > MISSING_PREVIEW) {
                    TextButton(
                        onClick = { showAll = !showAll },
                        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp),
                    ) {
                        Text(
                            if (showAll) {
                                "收起"
                            } else {
                                "还有 ${summary.missing.size - MISSING_PREVIEW} 个 · 点开看全部"
                            },
                            style = Ty.caption(),
                        )
                    }
                }
                Spacer(Modifier.height(Sp.sm))
                ActionPill(
                    text = "一键补全 ${summary.missing.size} 个别名",
                    tone = PillTone.PRIMARY,
                    onClick = {
                        onAskAgent(
                            com.qql2.condense.data.AliasCoverage.agentTask(
                                summary.missing.size,
                                // S238：这条路进来就是「自动写」——用户点这一下授权整库补完，
                                // 后面每一批 60 个不再逐张确认。
                                auto = true,
                            ),
                        )
                    },
                )
                Text(
                    "AI 会自己分批补完并直接写入，跑的过程中不用确认；" +
                        "想停就按 Agent 页的停止键。",
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 2.dp, top = 2.dp),
                )
            }
        }
    }
}

/** 缺口预览条数：3 行 = 168dp，再往后整页就没地方放提案卡了。 */
private const val MISSING_PREVIEW = 3

@Composable
private fun EmptyProposals() {
    // 只留一句状态。括注那句「AI 在提取新材料时会跟现有图谱比对；没有问题就没有提案」
    // 是在解释流水线怎么工作、预支「没提案很正常」的辩解——与上一轮删掉的
    // 「这是常态，不是功能没生效」同族，开发者的担心不是用户的信息。
    Text("没有待裁决的提案", style = Ty.row(), modifier = Modifier.padding(top = 40.dp))
}

@Composable
private fun ProposalCard(
    p: Proposal,
    onOpenNode: (String) -> Unit,
    modifier: Modifier = Modifier,
    onDismiss: (String) -> Unit,
) {
    // 提案卡（S44）：统一到 SectionCard。标题是提案类型，副标题把「新材料侧 ↔ 图谱那侧」
    // 这一对关系说在一行里——它原来是散在卡片右上角的一枚小字，读起来像注解。
    SectionCard(
        title = p.kindLabel,
        subtitle = "${p.newTitle}  ↔  ${p.oldTitle.ifBlank { "（图谱里还没有）" }}",
        modifier = modifier,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Sp.xs)) {
            if (p.rationale.isNotBlank()) {
                Text(p.rationale, style = Ty.body())
            }
            if (p.suggestion.isNotBlank()) {
                Text("建议：${p.suggestion}", style = Ty.caption())
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Sp.sm)) {
                ActionPill(
                    text = "新材料侧",
                    onClick = { onOpenNode(p.newTitle) },
                    enabled = p.newTitle.isNotBlank(),
                )
                if (p.oldTitle.isNotBlank()) {
                    ActionPill(text = "图谱那侧", onClick = { onOpenNode(p.oldTitle) })
                }
                // 忽略：从 proposals.json 删掉这条（与 Web 端的「忽略」同一个内核实现）。
                // 语义是「这条我看过了，不用改」——不是「这条不存在」。
                ActionPill(
                    text = "忽略",
                    onClick = { onDismiss(p.id) },
                    enabled = p.id.isNotBlank(),
                )
            }
        }
    }
}
