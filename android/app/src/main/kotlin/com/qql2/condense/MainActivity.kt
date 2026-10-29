package com.qql2.condense

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import com.qql2.condense.data.KnowledgeSnapshot
import com.qql2.condense.data.KnowledgeStore
import com.qql2.condense.data.NodeWrite
import com.qql2.condense.data.ReviewItem
import com.qql2.condense.ui.BrainScreen
import com.qql2.condense.ui.DataScreen
import com.qql2.condense.ui.HapticsLab
import com.qql2.condense.ui.NodeSheetActions
import com.qql2.condense.ui.ReviewScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 入口。三屏，顶部分段切换：
 *
 * - **脑图**（S2）：主视图。一圈邻居 + 点节点飞过去 + 触感。
 * - **知识库**（S1）：验收工具。节点数 / 陈述数 / 解析耗时 / 失败清单。
 * - **手感**（S0）：触感与跟手的基准台。调手势时回来对照。
 *
 * 知识库只加载一次，脑图和数据页共享同一份解析结果——两边各读一遍既慢，
 * 又会出现「数据页说 537、脑图里只有 500」这种一眼看不出原因的分歧。
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme {
                Surface(color = MaterialTheme.colorScheme.background) {
                    AppRoot()
                }
            }
        }
    }
}

private enum class Screen(val label: String) {
    BRAIN("脑图"),
    REVIEW("复习"),
    DATA("知识库"),
    HAPTICS("手感"),
}

@Composable
private fun AppRoot() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var screen by remember { mutableStateOf(Screen.BRAIN) }
    var snapshot by remember { mutableStateOf<KnowledgeSnapshot?>(null) }
    var loading by remember { mutableStateOf(true) }

    fun reload() {
        scope.launch {
            loading = true
            snapshot = KnowledgeStore.load(context)
            loading = false
        }
    }

    LaunchedEffect(Unit) { reload() }

    Column(Modifier.fillMaxSize()) {
        // 状态栏 inset 由这个顶栏负责；各屏只处理导航栏——两处都加会变成双倍留白
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Screen.entries.forEach { s ->
                val on = s == screen
                Box(
                    Modifier
                        .background(
                            if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                            RoundedCornerShape(999.dp),
                        )
                        .clickable { screen = s }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                ) {
                    Text(
                        s.label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Box(Modifier.weight(1f)) {
            when (screen) {
                Screen.BRAIN -> {
                    val s = snapshot
                    if (s == null) Loading() else if (s.nodes.isEmpty()) Empty() else {
                        val dir = KnowledgeStore.nodesDir(context)
                        BrainScreen(
                            nodes = s.nodes,
                            // 写盘一律切到 IO：主线程做文件 IO 会卡帧，而抽屉正开着动画。
                            // actions 每次重组都重建，代价是几个 lambda 对象——可以忽略。
                            actions = NodeSheetActions(
                                approve = { node ->
                                    val outcome = withContext(Dispatchers.IO) {
                                        NodeWrite.approve(dir, node.title)
                                    }
                                    reload()
                                    outcome
                                },
                                replace = { node, footnoteId, text ->
                                    val outcome = withContext(Dispatchers.IO) {
                                        NodeWrite.replace(dir, node.title, footnoteId, text)
                                    }
                                    // 改陈述会动 status（→「你的」）和历史，必须刷新快照，
                                    // 否则脑图上这个节点还是旧颜色
                                    reload()
                                    outcome
                                },
                                listBackups = { node ->
                                    withContext(Dispatchers.IO) { NodeWrite.listBackups(dir, node.title) }
                                },
                                restore = { node, b ->
                                    withContext(Dispatchers.IO) { NodeWrite.restoreBackup(dir, node.title, b) }
                                    reload()
                                },
                                addEdge = { node, to, type, note ->
                                    val r = withContext(Dispatchers.IO) {
                                        NodeWrite.addEdge(dir, node.title, to, type, note)
                                    }
                                    // 加边会改变脑图的连线 → 必须刷新
                                    reload()
                                    r
                                },
                                removeEdge = { node, noteId ->
                                    val r = withContext(Dispatchers.IO) {
                                        NodeWrite.removeEdge(dir, node.title, noteId)
                                    }
                                    reload()
                                    r
                                },
                                editEdge = { node, noteId, type, note ->
                                    val r = withContext(Dispatchers.IO) {
                                        NodeWrite.editEdge(dir, node.title, noteId, type, note)
                                    }
                                    reload()
                                    r
                                },
                                rename = { node, newName ->
                                    val r = withContext(Dispatchers.IO) {
                                        NodeWrite.rename(dir, node.title, newName)
                                    }
                                    // 改名会动很多文件（新文件 + 所有指向它的节点），必须重读
                                    reload()
                                    r
                                },
                            ),
                        )
                    }
                }
                Screen.REVIEW -> {
                    val s = snapshot
                    if (s == null) Loading() else ReviewScreen(
                        nodes = s.nodes,
                        onReview = { title, item, rating ->
                            val dir = KnowledgeStore.nodesDir(context)
                            withContext(Dispatchers.IO) { NodeWrite.reviewItem(dir, title, item, rating) }
                        },
                        onSnooze = { title, item ->
                            val dir = KnowledgeStore.nodesDir(context)
                            withContext(Dispatchers.IO) { NodeWrite.snoozeItem(dir, title, item) }
                        },
                        // 会话结束（完成/中途退出）刷一次：评分写的 srs 要反映到快照。
                        // 会话中途不刷——逐条评分记在本地，磁盘是真相源，中途杀掉也不丢一致性。
                        onSessionEnd = ::reload,
                        goals = s.goals,
                    )
                }
                Screen.DATA -> DataScreen(snapshot, loading, ::reload)
                Screen.HAPTICS -> HapticsLab()
            }
        }
    }
}

@Composable
private fun Loading() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator()
            Text(
                "读取本地知识库…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
    }
}

@Composable
private fun Empty() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            "还没有数据，去「知识库」页看看怎么推进来",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(24.dp),
        )
    }
}
