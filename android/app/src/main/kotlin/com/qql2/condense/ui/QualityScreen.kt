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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
    onOpenNode: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<Proposal>?>(null) }
    var generatedAt by remember { mutableStateOf<String?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableStateOf(0) }
    // 进场窗口（S29）：和复习列表同一条规矩——只给第一屏，划进来的一律直接出现。
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay((Motion.STAGGER_MAX * Motion.STAGGER + Motion.FAST).toLong())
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
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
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

        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp)) {
        val list = items
        when {
            list == null -> Text("读取中…", style = Ty.caption())
            list.isEmpty() -> EmptyProposals()
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                            .staggerIn(i, key = p.id, enabled = !settled, durationMs = Motion.FAST)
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
                item { Spacer(Modifier.height(24.dp)) }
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

@Composable
private fun EmptyProposals() {
    Column(Modifier.padding(top = 40.dp)) {
        Text("没有待裁决的提案", style = Ty.row())
        Spacer(Modifier.height(Sp.xs))
        Text(
            "AI 在提取新材料时会跟现有图谱比对。没有问题就没有提案——" +
                "这是常态，不是「功能没生效」。",
            style = Ty.caption(),
        )
    }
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
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
