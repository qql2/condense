package com.qql2.condense.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("质检台", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = { tick++ }) { Text("重新读取") }
        }

        err?.let {
            Text(
                "读不出提案：$it",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }

        val list = items
        when {
            list == null -> Text("读取中…", style = MaterialTheme.typography.bodySmall)
            list.isEmpty() -> EmptyProposals()
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Text(
                        "${list.size} 条待裁决" + (generatedAt?.let { " · 比对于 $it" } ?: ""),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
}

@Composable
private fun EmptyProposals() {
    Column(Modifier.padding(top = 40.dp)) {
        Text("没有待裁决的提案", style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            "AI 在提取新材料时会跟现有图谱比对。没有问题就没有提案——" +
                "这是常态，不是「功能没生效」。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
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
    Card(
        modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
        ),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    p.kindLabel,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.weight(1f))
                Text("新材料侧", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                "${p.newTitle}  ↔  ${p.oldTitle.ifBlank { "（图谱里还没有）" }}",
                style = MaterialTheme.typography.bodySmall,
            )
            if (p.rationale.isNotBlank()) {
                Text(p.rationale, style = MaterialTheme.typography.bodySmall)
            }
            if (p.suggestion.isNotBlank()) {
                Text(
                    "建议：${p.suggestion}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { onOpenNode(p.newTitle) },
                    enabled = p.newTitle.isNotBlank(),
                ) { Text("看新材料那侧") }
                if (p.oldTitle.isNotBlank()) {
                    OutlinedButton(onClick = { onOpenNode(p.oldTitle) }) { Text("看图谱那侧") }
                }
                // 忽略：从 proposals.json 删掉这条（与 Web 端的「忽略」同一个内核实现）。
                // 语义是「这条我看过了，不用改」——不是「这条不存在」。
                OutlinedButton(
                    onClick = { onDismiss(p.id) },
                    enabled = p.id.isNotBlank(),
                ) { Text("忽略") }
            }
        }
    }
}
