package com.qql2.condense.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import com.qql2.condense.data.AppPrefs
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.Goal
import com.qql2.condense.data.GoalsFile
import com.qql2.condense.data.Rating
import com.qql2.condense.data.ReviewItem
import com.qql2.condense.data.Srs
import com.qql2.condense.data.levelLabel
import com.qql2.condense.data.todayShanghai
import com.qql2.condense.haptic.Haptics
import com.qql2.condense.review.PendingItem
import com.qql2.condense.review.buildQueue
import com.qql2.condense.review.pendingItems
import java.time.LocalDateTime
import kotlinx.coroutines.launch

/**
 * 复习（S5-c）：逐条自测 + 四档评分，全离线。
 *
 * 交互语义照抄 Web 端 D23 的结论（那边迭代过 23 个决策才站住，不重新发明）：
 *  - **队列只排「正式/你的」**：候选没过你的眼，不算数。所以「认可」是复习的前置——
 *    队列空的时候引导去认可，不是bug，是流程；
 *  - **逐条折叠自测**：每条陈述/边默认收起（只露「问什么」），点开核对后再评分。
 *    一屏摊开全部答案等于没复习；
 *  - **进卡时冻结待处理条目**：评一条会把它排到未来、从「待复习」里消失——
 *    不冻结的话，进度会被自己的评分抹平（D23 的原话）；
 *  - **跳过 = 埋卡 4 小时**，不动排期，到点自然回来；
 *  - **什么时候翻下一张由人决定**，不自动跳页（确认门纪律）。
 *
 * 与 Web 的差异（刻意的）：
 *  - 只显示待复习条目，已排期未到期的条目不占屏幕——手机屏小，聚焦「今天要过」的；
 *  - 评分期间不刷新快照（会话开始/结束各刷一次），状态记在本地。中途杀掉 App
 *    也不会丢一致性：磁盘是真相源，下次进队列自然反映。
 */
/**
 * 四档评分的颜色：**语义固定**（忘/难/好/易 = 红/橙/绿/蓝），只调明度不换色相。
 * 深色下必须提亮——`0xFFD64545` 那种深红放在 `0xFF121016` 上像块污渍，
 * 而不是「你又忘了」这个信号。
 */
private val RATING_LIGHT = mapOf(
    Rating.FORGOT to Color(0xFFD64545),
    Rating.HARD to Color(0xFFD98A1F),
    Rating.GOOD to Color(0xFF2E9E5B),
    Rating.EASY to Color(0xFF1F7AE0),
)

private val RATING_DARK = mapOf(
    Rating.FORGOT to Color(0xFFFF9A93),
    Rating.HARD to Color(0xFFE8B364),
    Rating.GOOD to Color(0xFF6FD39A),
    Rating.EASY to Color(0xFF6DB3FF),
)

@Composable
private fun ratingColor(r: Rating): Color =
    (if (LocalIsDark.current) RATING_DARK else RATING_LIGHT)[r] ?: MaterialTheme.colorScheme.primary

@Composable
fun ReviewScreen(
    nodes: List<CondenseNode>,
    onReview: suspend (String, ReviewItem, Rating) -> Srs,
    onSnooze: suspend (String, ReviewItem) -> String,
    onSessionEnd: () -> Unit,
    goals: GoalsFile = GoalsFile.EMPTY,
    /** 当前目标 id（null = 全部）。**由上层持有**：数据页也能切，两处必须是同一份状态。 */
    goalId: String? = null,
    onSwitchGoal: (String?) -> Unit = {},
) {
    val view = LocalView.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var stage by remember { mutableStateOf("queue") } // queue | card | done
    var queue by remember { mutableStateOf<List<String>>(emptyList()) }
    var idx by remember { mutableStateOf(0) }
    // 进卡那一刻冻结的待处理条目（D23：评分会让条目从待复习里消失）
    var cardTodo by remember { mutableStateOf<List<PendingItem>>(emptyList()) }
    var handled by remember { mutableStateOf<Set<String>>(emptySet()) }
    var expanded by remember { mutableStateOf<Set<String>>(emptySet()) }
    // 本地评分结果：id → (档位, 新 srs)。不刷新快照也能显示「明天 · 记得」
    var results by remember { mutableStateOf<Map<String, Pair<Rating, Srs>>>(emptyMap()) }
    var ratedCount by remember { mutableStateOf(0) }
    var skippedCount by remember { mutableStateOf(0) }
    var err by remember { mutableStateOf<String?>(null) }

    val today = todayShanghai()
    val now = remember(today) { LocalDateTime.now() }
    // 目标切换（S11-4）：原来只能用 goals.json 里标着 active 的那一个，有两个目标时另一个等于看不见。
    // 选择记在本机（不改 goals.json，那是 PC 端质检台的文件，手机端只读）；
    // **状态由 MainActivity 持有**——数据页也能切，两处必须是同一个值。
    val activeGoal = remember(goalId, goals) { goals.goals.firstOrNull { it.id == goalId } }
    val dueQueue = remember(nodes, today, goalId, goals) {
        buildQueue(nodes, today, now, activeGoal?.nodes)
    }

    fun loadCard() {
        val title = queue.getOrNull(idx) ?: return
        val n = nodes.firstOrNull { it.title == title } ?: return
        cardTodo = pendingItems(n, today, now)
        handled = emptySet()
        expanded = emptySet()
        results = emptyMap()
        err = null
    }

    fun start() {
        if (dueQueue.isEmpty()) return
        queue = dueQueue.map { it.title }
        idx = 0
        ratedCount = 0
        skippedCount = 0
        err = null
        stage = "card"
        loadCard() // 第一张卡也要冻结条目——只有 nextCard 会调的话，第一张永远是「0 条要过」
    }

    fun nextCard() {
        if (idx + 1 >= queue.size) {
            stage = "done"
        } else {
            idx += 1
            loadCard()
        }
    }

    fun rate(item: PendingItem, rating: Rating) {
        if (handled.contains(item.id)) return
        scope.launch {
            try {
                val srs = onReview(queue[idx], item.toReviewItem(), rating)
                Haptics.ratingTick(context, rating.ordinal)
                results = results + (item.id to (rating to srs))
                handled = handled + item.id
                ratedCount += 1
                err = null
            } catch (e: Exception) {
                Haptics.reject(view)
                err = "评分失败：${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun skip(item: PendingItem) {
        if (handled.contains(item.id)) return
        scope.launch {
            try {
                onSnooze(queue[idx], item.toReviewItem())
                Haptics.segmentTick(view)
                handled = handled + item.id
                skippedCount += 1
                err = null
            } catch (e: Exception) {
                Haptics.reject(view)
                err = "跳过失败：${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    when (stage) {
        "queue" -> QueuePage(
            queue = dueQueue,
            today = today,
            goals = goals.goals,
            activeGoal = activeGoal,
            onSelectGoal = { id -> onSwitchGoal(id) },
            onStart = ::start,
        )
        "card" -> {
            val n = nodes.firstOrNull { it.title == queue.getOrNull(idx) }
            if (n == null) {
                // 队列里的节点不在快照里（数据被换过）：别崩，回队列
                stage = "queue"
                return
            }
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "${idx + 1} / ${queue.size}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        "结束",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clickable {
                                onSessionEnd()
                                stage = "queue"
                            }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                }
                HorizontalDivider()
                CardPage(
                    node = n,
                    todo = cardTodo,
                    handled = handled,
                    expanded = expanded,
                    results = results,
                    err = err,
                    onToggle = { id ->
                        expanded = if (id in expanded) expanded - id else expanded + id
                    },
                    onRate = ::rate,
                    onSkip = ::skip,
                    allDone = handled.containsAll(cardTodo.map { it.id }) && cardTodo.isNotEmpty(),
                    onNext = ::nextCard,
                )
            }
        }

        else -> DonePage(ratedCount, skippedCount) {
            onSessionEnd()
            stage = "queue"
        }
    }
}

private fun PendingItem.toReviewItem(): ReviewItem =
    if (isStatement) ReviewItem.Statement(id) else ReviewItem.Edge(id)

/* ────────────────── 队列页 ────────────────── */


/** 目标胶囊。选中用 primary 实底，未选中用浅底——和顶部 Tab 同一套视觉语言。 */
@Composable
private fun GoalChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .pillSurface(
                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
            )
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 7.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun QueuePage(
    queue: List<CondenseNode>,
    today: String,
    goals: List<Goal>,
    activeGoal: Goal?,
    onSelectGoal: (String?) -> Unit,
    onStart: () -> Unit,
) {
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Spacer(Modifier.height(20.dp))
        Text("复习", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        // 学习目标：一行胶囊选择器。**选中就按它过滤**，不需要再配一个开关。
        // 原来是「展示 active 目标 + 只看目标/全部」——两个控件说的是同一件事，
        // 而且只能看到 goals.json 里标着 active 的那一个。
        if (goals.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                GoalChip("全部", selected = activeGoal == null) { onSelectGoal(null) }
                goals.forEach { g ->
                    // 标题长，胶囊只给到 12 个字；完整标题在下面那行说明里
                    val label = if (g.title.length > 12) g.title.take(12) + "…" else g.title
                    GoalChip(label, selected = g.id == activeGoal?.id) { onSelectGoal(g.id) }
                }
            }
            activeGoal?.let { g ->
                Spacer(Modifier.height(6.dp))
                Text(
                    "${g.title} · ${g.nodes.size} 个节点 · " +
                        g.nodes.entries.sortedByDescending { it.value }
                            .take(3)
                            .joinToString("、") { "${it.key}(${levelLabel(it.value)})" },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            if (queue.isEmpty()) "队列是空的" else "本轮 ${queue.size} 张 · ${queue.sumOf { com.qql2.condense.review.pendingItems(it, today, LocalDateTime.now()).size }} 条要过",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
        if (queue.isEmpty()) {
            Text(
                if (activeGoal != null) {
                    "这个目标里没有要复习的内容。\n\n" +
                        "目标只包含 goals.json 里显式列出的节点，而且它们还得是「正式/你的」" +
                        "并且有到期的条目。切回「全部」看整个库。"
                } else {
                    "还没有要复习的内容。\n\n" +
                        "复习队列只排「正式」和「你的」节点——候选还没过你的眼，不算数。" +
                        "先去脑图里把学过的节点认可，它们就会排进这里。"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Box(
                Modifier
                    .pillSurface(MaterialTheme.colorScheme.primary)
                    .clickable { onStart() }
                    .padding(horizontal = 28.dp, vertical = 12.dp),
            ) {
                Text(
                    "开始复习",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
            }
            Spacer(Modifier.height(20.dp))
            Text(
                "顺序：没复习过的新卡在前，其余按最早到期升序。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            LazyColumn {
                itemsIndexed(queue) { i, n ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "${i + 1}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(20.dp),
                        )
                        Text(
                            n.title,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "${com.qql2.condense.review.pendingItems(n, today, LocalDateTime.now()).size} 条",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                }
            }
        }
    }
}

/* ────────────────── 卡片页 ────────────────── */

@Composable
private fun CardPage(
    node: CondenseNode,
    todo: List<PendingItem>,
    handled: Set<String>,
    expanded: Set<String>,
    results: Map<String, Pair<Rating, Srs>>,
    err: String?,
    onToggle: (String) -> Unit,
    onRate: (PendingItem, Rating) -> Unit,
    onSkip: (PendingItem) -> Unit,
    allDone: Boolean,
    onNext: () -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize().padding(bottom = 76.dp)) {
            item {
                Column(Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
                    Text(
                        node.title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "${node.status.label} · ${todo.size} 条要过",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                HorizontalDivider()
            }
            itemsIndexed(todo) { _, item ->
                ReviewItemCard(
                    node = node,
                    item = item,
                    done = item.id in handled,
                    expanded = item.id in expanded,
                    result = results[item.id],
                    onToggle = { onToggle(item.id) },
                    onRate = { onRate(item, it) },
                    onSkip = { onSkip(item) },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            }
        }
        // 底部推进区：全部条目处理完才亮（D23：什么时候算过完一张卡，由人决定）
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 20.dp, vertical = 10.dp),
        ) {
            val ready = allDone
            Box(
                Modifier
                    .fillMaxWidth()
                    .pillSurface(
                        if (ready) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                    )
                    .clickable(enabled = ready) { onNext() }
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (ready) "下一张" else "把这一卡的条目过完再走",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (ready) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        err?.let { m ->
            Text(
                m,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 70.dp)
                    .background(
                        MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
                        RoundedCornerShape(8.dp),
                    )
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun ReviewItemCard(
    node: CondenseNode,
    item: PendingItem,
    done: Boolean,
    expanded: Boolean,
    result: Pair<Rating, Srs>?,
    onToggle: () -> Unit,
    onRate: (Rating) -> Unit,
    onSkip: () -> Unit,
) {
    // 折叠态露「问什么」：陈述用脚注的问题行（比陈述本身更像考题），
    // 边说明只有人话说明，露边目标 + 说明
    val stmt = if (item.isStatement) node.statements.firstOrNull { it.footnoteId == item.id } else null
    val edge = if (!item.isStatement) node.edges.firstOrNull { it.noteId == item.id } else null
    val fn = node.statementFootnotes[item.id]
    val question = fn?.text?.lineSequence()?.firstOrNull()?.takeIf { it.isNotBlank() }
    val face = when {
        stmt != null -> question ?: stmt.text
        edge != null -> "→ ${edge.to}" + if (edge.noteText.isNotBlank()) " · ${edge.noteText}" else ""
        else -> item.id
    }

    Column(
        Modifier
            .fillMaxWidth()
            .clickable { onToggle() }
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .let { if (done) it.padding(vertical = 6.dp) else it },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (item.isStatement) "陈述" else "关系",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.width(34.dp),
            )
            Text(
                face,
                style = if (expanded && !done) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                fontWeight = if (expanded && !done) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = if (expanded) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (done && result != null) {
                val (rating, srs) = result
                Text(
                    "${rating.label} · ${srs.due ?: "已排"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = ratingColor(rating),
                )
            } else {
                Text(
                    if (expanded) "收起" else "核对",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        // 展开态：完整内容 + 依据 + 评分
        if (expanded && !done) {
            Spacer(Modifier.height(8.dp))
            stmt?.let {
                Text(it.text, style = MaterialTheme.typography.bodyLarge)
            }
            edge?.noteText?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodyLarge)
            }
            val cites = fn?.citations.orEmpty()
            if (cites.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "依据 ${cites.joinToString("；") { "${it.file}:${it.line}" }}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                cites.firstOrNull()?.quote?.takeIf { it.isNotBlank() }?.let { q ->
                    Text(
                        q,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .padding(top = 4.dp)
                            .fillMaxWidth()
                            .background(
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                RoundedCornerShape(8.dp),
                            )
                            .padding(10.dp),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            // 四档评分：忘了 / 有点难 / 记得 / 太简单
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Rating.entries.forEach { r ->
                    val c = ratingColor(r)
                    Box(
                        Modifier
                            // 描边胶囊也要裁：不裁的话按下去是个方块的涟漪
                            .clip(RoundedCornerShape(999.dp))
                            .border(1.dp, c, RoundedCornerShape(999.dp))
                            .clickable { onRate(r) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text(r.label, style = MaterialTheme.typography.labelMedium, color = c)
                    }
                }
                Spacer(Modifier.weight(1f))
                Text(
                    "跳过",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .clickable { onSkip() }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/* ────────────────── 完成页 ────────────────── */

@Composable
private fun DonePage(rated: Int, skipped: Int, onFinish: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("本轮完成", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(10.dp))
        Text(
            "评了 $rated 条 · 跳过 $skipped 条",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(28.dp))
        Box(
            Modifier
                .pillSurface(MaterialTheme.colorScheme.primary)
                .clickable { onFinish() }
                .padding(horizontal = 28.dp, vertical = 12.dp),
        ) {
            Text(
                "完成",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onPrimary,
            )
        }
    }
}
