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
import com.qql2.condense.data.ChangeSet
import com.qql2.condense.data.NodeStatus
import com.qql2.condense.data.Sync
import com.qql2.condense.data.SyncBaseline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 数据页（S1）：证明「手机能独立把本地 md 读成知识库」。
 *
 * 这一页不是给人长期用的界面（长期是脑图），它是**验收工具**：
 * - 节点数 / 陈述数要和 PC 端 `graph.json` 的 counts 对得上；
 * - 解析耗时要在可接受区间（冷启动一次几百毫秒可以，超过 1 秒就得做磁盘索引）；
 * - 解析失败必须显式列出，而不是安静少几个节点——少节点是最难发现的坏。
 */
@Composable
fun DataScreen(
    snapshot: KnowledgeSnapshot?,
    loading: Boolean,
    onReload: () -> Unit,
) {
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
            OutlinedButton(onClick = onReload, enabled = !loading) {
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

        SyncCard()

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

/**
 * 同步卡片（回传的前半截）：相对「上次同步」改了什么，能不能导出成包。
 *
 * 手机没有 git，PC 也没法主动连手机（用户的硬约束是手机不依赖外部服务器）。
 * 所以回传只能这样：**手机上攒改动 → 导出成包 → 人拿到 PC → PC 端 git status 看一眼再提交**。
 * 这一页只负责「攒」和「导出」，合并留给 PC 上的人——文件级冲突机械覆盖会丢东西。
 *
 * 为什么不自动同步：同步要 PC 在线，那就违反了「手机独立可用」；而且自动合并 md
 * 一旦合出非法结构，代价是打不开节点。
 */
@Composable
private fun SyncCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val nodesDir = remember(context) { KnowledgeStore.nodesDir(context) }
    var baseline by remember { mutableStateOf<SyncBaseline?>(null) }
    var changes by remember { mutableStateOf<ChangeSet?>(null) }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String?>(null) }
    var isErr by remember { mutableStateOf(false) }

    fun refresh() {
        scope.launch {
            busy = true
            val r = withContext(Dispatchers.IO) {
                val b = Sync.readBaseline(context)
                b to Sync.diff(b, Sync.fingerprint(nodesDir))
            }
            baseline = r.first
            changes = r.second
            busy = false
        }
    }

    LaunchedEffect(nodesDir) { refresh() }

    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)),
    ) {
        Column(Modifier.padding(14.dp)) {
            Text("回传到电脑", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))

            val b = baseline
            val c = changes
            if (b == null || c == null) {
                Text("读取中…", style = MaterialTheme.typography.bodySmall)
            } else if (b.files.isEmpty()) {
                Text(
                    "还没建立过同步基线。先点「标记已同步」——它把现在这份当成「和电脑一致」的起点，" +
                        "之后改了哪些才数得清。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    if (c.isEmpty) "和上次同步一致（基线 ${b.at}）"
                    else "相对上次同步（${b.at}）：新增 ${c.added.size} · 修改 ${c.modified.size} · 删除 ${c.deleted.size}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (c.isEmpty) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.primary,
                )
                if (!c.isEmpty) {
                    Spacer(Modifier.height(6.dp))
                    // 只列前 6 个：手机屏小，剩下的是「还有 N 个」
                    val preview = (c.added.map { "＋ $it" } + c.modified.map { "～ $it" } + c.deleted.map { "－ $it" })
                    preview.take(6).forEach {
                        Text(
                            it,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (preview.size > 6) {
                        Text(
                            "…还有 ${preview.size - 6} 个",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            msg?.let {
                Spacer(Modifier.height(6.dp))
                Text(
                    it,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isErr) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }

            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            busy = true
                            val r = withContext(Dispatchers.IO) {
                                runCatching { Sync.writeBaseline(context, nodesDir) }
                            }
                            // 失败必须看得见：静默等于「点了没反应」
                            r.onSuccess {
                                isErr = false
                                msg = "已把当前状态记为同步基线（${it.at}）"
                            }.onFailure {
                                isErr = true
                                msg = "标记失败：${it.message ?: it.javaClass.simpleName}"
                            }
                            refresh()
                        }
                    },
                    enabled = !busy,
                ) { Text("标记已同步") }

                val c2 = changes
                val canExport = !busy && c2 != null && !c2.isEmpty
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            busy = true
                            isErr = false
                            val r = withContext(Dispatchers.IO) {
                                runCatching { Sync.exportChanges(context, nodesDir, c2!!) }
                            }
                            r.onSuccess { msg = "已导出：${it.absolutePath}" }
                                .onFailure {
                                    isErr = true
                                    msg = "导出失败：${it.message ?: it.javaClass.simpleName}"
                                }
                            busy = false
                        }
                    },
                    enabled = canExport,
                ) { Text(if (busy) "处理中…" else "导出改动包") }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "包里是 nodes/ 下改动过的文件 + 一份 CHANGES.md。拿到电脑后先 git status 看一眼，" +
                    "再决定怎么合——同一个文件两边都改过的情况要人来判断，机械覆盖会丢东西。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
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
    // NodeStatus 是「包着原文的值类」，不认识的状态会走到这里（灰点），不会炸
    else -> UNKNOWN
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
