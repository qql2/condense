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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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
 * 别名覆盖卡（S203）。
 *
 * 放在质检台最上面而不是塞进「更多」：它是这一页唯一一个**可以直接动手**的质量项
 * （提案只能逐条裁决）。缺得多的时候，用户第一眼该看到的是「还有 40 个节点没有被叫法」，
 * 而不是「今天没有待裁决提案」。
 */
@Composable
private fun AliasCard(
    summary: com.qql2.condense.data.AliasCoverage.Summary,
    onAskAgent: (String) -> Unit,
) {
    SectionCard(
        title = "别名覆盖",
        subtitle = "${summary.covered} / ${summary.total} 个节点有别名",
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            when {
                summary.total == 0 -> Text("这个库还没有节点", style = Ty.caption())
                summary.missing.isEmpty() -> Text("全部节点都有别名", style = Ty.caption())
                else -> {
                    // 一行铺开而不是每个节点一个 48dp 的按钮：12 个缺口会把整页顶满，
                    // 「建议补别名」的按钮反而被挤到屏幕外。要看某一个，用下面的按钮去 Agent，
                    // 那里有完整清单，也能直接在卡上确认。
                    Text(
                        "缺别名：" + summary.missing.take(10).joinToString("、") +
                            if (summary.missing.size > 10) "…" else "",
                        style = Ty.caption(),
                    )
                    Spacer(Modifier.height(6.dp))
                    ActionPill(
                        text = "让 Agent 补 ${summary.missing.size} 个别名",
                        tone = PillTone.PRIMARY,
                        onClick = { onAskAgent(com.qql2.condense.data.AliasCoverage.agentTask(summary.missing.size)) },
                    )
                }
            }
            if (summary.samples.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text("已有别名", style = Ty.caption())
                summary.samples.forEach { (title, aliases) ->
                    Text("$title · $aliases", style = Ty.caption())
                }
                if (summary.covered > summary.samples.size) {
                    Text("…共 ${summary.covered} 个", style = Ty.caption())
                }
            }
        }
    }
}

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
