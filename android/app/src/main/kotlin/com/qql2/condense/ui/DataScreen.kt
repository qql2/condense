package com.qql2.condense.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.KnowledgeSnapshot
import com.qql2.condense.data.KnowledgeStore
import com.qql2.condense.data.NodeStatus
import kotlinx.coroutines.launch

/**
 * 数据页（S1）：证明「手机能独立把本地 md 读成知识库」。
 *
 * 这一页不是给人长期用的界面（长期是脑图），它是**验收工具**：
 * - 节点数 / 陈述数要和 PC 端 `graph.json` 的 counts 对得上；
 * - 解析耗时要在可接受区间（冷启动一次几百毫秒可以，超过 1 秒就得做磁盘索引）；
 * - 解析失败必须显式列出，而不是安静少几个节点——少节点是最难发现的坏。
 */
@Composable
fun DataScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<KnowledgeSnapshot?>(null) }
    var loading by remember { mutableStateOf(true) }

    suspend fun reload() {
        loading = true
        snapshot = KnowledgeStore.load(context)
        loading = false
    }

    LaunchedEffect(Unit) { reload() }

    val s = snapshot
    Column(
        Modifier
            .fillMaxSize()
            .navigationBarsPadding(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("凝结 · 本地知识库", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    s?.root?.absolutePath ?: "读取中…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            OutlinedButton(onClick = { scope.launch { reload() } }, enabled = !loading) {
                Text(if (loading) "读取中…" else "重新读取")
            }
        }

        if (s == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("读取中…", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@Column
        }

        StatsCard(s)

        if (s.errors.isNotEmpty()) {
            ErrorCard(s)
        }

        if (s.nodes.isEmpty()) {
            EmptyHint(s)
        } else {
            HorizontalDivider()
            LazyColumn(Modifier.weight(1f)) {
                items(s.nodes, key = { it.title }) { n -> NodeRow(n) }
            }
        }
    }
}

@Composable
private fun StatsCard(s: KnowledgeSnapshot) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                Stat("节点", "${s.nodes.size}")
                Stat("陈述", "${s.statementCount}")
                Stat("边", "${s.edgeCount}")
                Stat("正式", "${s.formalCount}")
            }
            Text(
                "扫描 ${s.scanMs}ms · 解析 ${s.parseMs}ms · ${s.fileCount} 个文件" +
                    (if (s.skippedJunk > 0) " · 忽略 ${s.skippedJunk} 个系统元数据（._*）" else "") +
                    (if (s.errors.isEmpty()) "" else " · ${s.errors.size} 个失败"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // 失败率是「两份实现是否一致」的体温计：一个大于 0 就要查，不能当噪声
            if (s.errors.isNotEmpty()) {
                Text(
                    "解析失败（这些文件在手机上读不出来，PC 上可能是正常的）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Column {
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ErrorCard(s: KnowledgeSnapshot) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("${s.errors.size} 个文件解析失败", fontWeight = FontWeight.Medium)
            // 只列前 5 条：这一页是验收用的，不是日志查看器
            s.errors.take(5).forEach { e ->
                Text("· ${e.file}", style = MaterialTheme.typography.bodySmall)
                Text("  ${e.message}", style = MaterialTheme.typography.labelSmall)
            }
            if (s.errors.size > 5) {
                Text("…还有 ${s.errors.size - 5} 个", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun EmptyHint(s: KnowledgeSnapshot) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("这个目录里还没有 md", fontWeight = FontWeight.Medium)
            Text(
                "把 PC 上的节点目录推进来就行（不需要转格式，md 本身就是真相源）：",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "adb push <PC 的 nodes 目录>/. ${s.root.absolutePath}/",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
            )
            Text(
                "推完点右上角「重新读取」。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private val CANDIDATE = Color(0xFF7C5CFF)
private val FORMAL = Color(0xFF2E9E5B)
private val YOURS = Color(0xFF1F7AE0)
private val UNKNOWN = Color(0xFF8A8A94)

private fun statusColor(s: NodeStatus): Color = when (s) {
    NodeStatus.CANDIDATE -> CANDIDATE
    NodeStatus.FORMAL -> FORMAL
    NodeStatus.YOURS -> YOURS
    NodeStatus.UNKNOWN -> UNKNOWN
}

@Composable
private fun NodeRow(n: CondenseNode) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).background(statusColor(n.status), CircleShape))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                n.title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "${n.status.label} · ${n.statements.size} 条陈述" +
                    if (n.edges.isEmpty()) "" else " · ${n.edges.size} 条边",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (n.built.isNotEmpty()) {
            // 用「最近一次构建的方式」当副标记：extract / reflow / merge 一眼能看出这节点怎么来的
            Box(
                Modifier
                    .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(6.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(n.built.last().via, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
