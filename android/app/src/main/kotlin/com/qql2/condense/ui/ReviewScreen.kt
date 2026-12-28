package com.qql2.condense.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.rememberScrollState
import com.qql2.condense.data.AppPrefs
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.border
import com.qql2.condense.brain.edgeTypeName
import com.qql2.condense.chat.ChatSettings
import com.qql2.condense.chat.Quote
import com.qql2.condense.chat.QuoteBasket
import com.qql2.condense.data.CoreOps
import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.KnowledgeStore
import com.qql2.condense.data.Goal
import com.qql2.condense.data.GoalsFile
import com.qql2.condense.data.Rating
import com.qql2.condense.data.ReviewItem
import com.qql2.condense.data.Srs
import com.qql2.condense.data.todayShanghai
import com.qql2.condense.haptic.Haptics
import com.qql2.condense.review.PendingItem
import com.qql2.condense.review.ReviewOrder
import com.qql2.condense.review.buildQueue
import com.qql2.condense.review.pendingItems
import java.time.LocalDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
 * 四档评分的颜色走 [LocalRatingColors]（语义色调色板，不受动态取色影响）。
 * 颜色定义在 Theme.kt，和 [LocalChipColors] 放在一起——语义色只有一个入口。
 */

@Composable
private fun ratingColor(r: Rating): Color {
    val c = LocalRatingColors.current
    return when (r) {
        Rating.FORGOT -> c.forgot
        Rating.HARD -> c.hard
        Rating.GOOD -> c.good
        Rating.EASY -> c.easy
    }
}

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
    /**
     * 管理目标（S247）：胶囊行末尾那颗「新建」直接弹独立面板
     * （新建 / 改名 / 删除 / 切换都在面板里）。
     */
    onManageGoals: () -> Unit = {},
    /**
     * 复习时就地改某条的目标归属（S75）：(节点标题, 条目 id, 档位)，0 = 移出。
     * 返回内核给的人话。
     */
    onSetItemInGoal: suspend (String, String, Boolean) -> String = { _, _, _ -> "" },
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
    /* ── 考试模式（D18）：出题/判卷都走内核（core::quiz），与 Web 端同一份提示词与缓存 ── */
    var quiz by remember { mutableStateOf<QuizUi?>(null) }
    var quizDraft by remember { mutableStateOf("") }
    var quizBusy by remember { mutableStateOf(false) }
    var quizErr by remember { mutableStateOf<String?>(null) }
    val chatCfg = remember { ChatSettings.load(context) }

    val today = todayShanghai()
    val now = remember(today) { LocalDateTime.now() }
    // 目标切换（S11-4）：原来只能用 goals.json 里标着 active 的那一个，有两个目标时另一个等于看不见。
    // 选择记在本机（不改 goals.json，那是 PC 端质检台的文件，手机端只读）；
    // **状态由 MainActivity 持有**——数据页也能切，两处必须是同一个值。
    val activeGoal = remember(goalId, goals) { goals.goals.firstOrNull { it.id == goalId } }
    // 连接数（S117）：一个节点被越多条关系牵着，越是这张网的结构节点。
    // 边在节点文件里是**每节点一条出边**，所以两头各记一次；
    // 反过来存的（A→B 与 B→A）是两条真实关系，算两次是对的。
    val degree = remember(nodes) {
        // 用 HashSet 命中，别在内层循环里扫全表：库大起来（上千节点）那是几十万次比较
        val known = nodes.mapTo(HashSet()) { it.title }
        val d = HashMap<String, Int>()
        for (n in nodes) for (e in n.edges) {
            if (e.to !in known) continue   // 悬空边不算：图上根本没有它
            d[n.title] = (d[n.title] ?: 0) + 1
            d[e.to] = (d[e.to] ?: 0) + 1
        }
        d
    }
    // 排序口径记在本机（S117）。默认「到期」，与旧行为一致。
    var order by remember { mutableStateOf(ReviewOrder.of(AppPrefs.reviewOrder(context))) }
    // S75：目标模式下队列按**条目**准入（核心+相关），每个节点带一张白名单
    val dueQueue = remember(nodes, today, goalId, goals, order, degree) {
        buildQueue(nodes, today, now, activeGoal, order, degree)
    }
    // 白名单按标题索引：会话用的是 title 列表（换卡只动下标），查白名单别再扫 dueQueue
    val allowedOf = remember(dueQueue) { dueQueue.associate { it.node.title to it.allowed } }

    // 会话中改过档位的条目：`标题\u0000条目` → 档位（0 = 移出）。
    //
    // **不重扫快照**：重扫会让 dueQueue 重算，用户手里的卡可能当场消失——
    // 那是「我还在背这张卡，它自己跑了」。所以本地先记账，下一轮队列再说。
    var goalEdits by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }

    fun inGoalOf(title: String, itemId: String): Boolean {
        val k = "$title\u0000$itemId"
        goalEdits[k]?.let { return it }
        return activeGoal?.items?.get(title)?.contains(itemId) == true
    }

    fun loadCard() {
        val title = queue.getOrNull(idx) ?: return
        val n = nodes.firstOrNull { it.title == title } ?: return
        // 目标模式下这张卡只过白名单里的条目——「了解」的不进这一轮
        cardTodo = pendingItems(n, today, now, allowedOf[title])
        handled = emptySet()
        expanded = emptySet()
        results = emptyMap()
        err = null
        quiz = null
        quizDraft = ""
        quizErr = null
    }

    fun start() {
        if (dueQueue.isEmpty()) return
        queue = dueQueue.map { it.node.title }
        idx = 0
        ratedCount = 0
        skippedCount = 0
        err = null
        stage = "card"
        loadCard() // 第一张卡也要冻结条目——只有 nextCard 会调的话，第一张永远是「0 条要过」
    }

    fun nextCard() {
        // 「换页」和「做完」不该同一个触感（S28）：前者是 SEGMENT_TICK（一档一格），
        // 后者是 CONFIRM。最后一张按下去听到的和中间几张一样，会让人以为还有下一张。
        if (idx + 1 >= queue.size) {
            Haptics.confirm(view)
            stage = "done"
        } else {
            Haptics.segmentTick(view)
            idx += 1
            loadCard()
        }
    }

    /**
     * 就地改一条的目标归属（S75 / S274）。
     *
     * 卡里的待过条目在 [loadCard] 时冻结、之后不重扫（重扫会让整张卡当场消失）。
     * 但「移出目标」是用户明确说「这条这轮不背了」——卡里若还留着它，它就既不在
     * [handled] 里、又排在待过列表上，界面上读起来就是「我刚把它移出，它反而要我
     * 重新过一遍」，必须再评一次才能前进。
     *
     * 所以移出成功后立刻把它从 [cardTodo] 摘掉；摘空了就直接翻页，不留一张空卡
     * 让人去找按钮。反向（加入目标）不往当前卡里塞条目：那会让这一轮凭空多出一条
     * 要背的，与「卡内条目冻结」的初衷冲突，交给下一轮队列。
     */
    fun toggleGoal(title: String, itemId: String, next: Boolean) {
        scope.launch {
            runCatching { onSetItemInGoal(title, itemId, next) }
                .onSuccess {
                    goalEdits = goalEdits + ("$title\u0000$itemId" to next)
                    if (!next && queue.getOrNull(idx) == title) {
                        val left = removeFromCardTodo(cardTodo, itemId)
                        cardTodo = left
                        if (left.isEmpty()) nextCard()
                    }
                }
                .onFailure { err = "改目标归属失败：${it.message ?: it.javaClass.simpleName}" }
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


    /* 考试动作：状态在文件上方（loadCard 要清它），这里只放动作 */
    fun askQuiz(force: Boolean) {
        if (quizBusy) return
        val title = queue.getOrNull(idx) ?: return
        if (!chatCfg.configured) {
            quizErr = "还没有填 API Key：对话页右上角的设置里填一次，考试和对话共用同一个"
            return
        }
        quizBusy = true
        quizErr = null
        quiz = QuizUi.Asking
        // 进程级作用域（S92）：切 Tab 会 dispose 这页，rememberCoroutineScope 会连带取消；
        // 而内核那条 ureq 调用是阻塞 JNI，取消打不断它——请求照跑、结果全丢，白付一次钱。
        com.qql2.condense.chat.AiJobs.scope.launch {
            try {
                val dir = KnowledgeStore.nodesDir(context)
                val q = withContext(Dispatchers.IO) {
                    CoreOps.quizAsk(dir, title, chatCfg.apiKey, chatCfg.model, force)
                }
                quiz = QuizUi.Answer(q.question, q.cached)
                quizDraft = ""
            } catch (e: Exception) {
                quiz = null
                // 说清楚走的是哪个网关：出题/判卷在内核里（core::dialogue），
                // 用的是内核自带的地址，**不受对话页里改过的地址影响**。
                // 不说这一句的话，改过对话地址的人会以为是 key 失效。
                // S232：不再把那个地址直接印出来——域名换过一次，写死的字串迟早骗人。
                val where = if (chatCfg.endpoint.trim() != ChatSettings.DEFAULT_ENDPOINT) {
                    "（出题判卷走 App 内置的内核网关，和你填的对话地址无关）"
                } else {
                    ""
                }
                quizErr = "出题失败：${e.message ?: e.javaClass.simpleName}$where"
            } finally {
                quizBusy = false
            }
        }
    }

    fun gradeQuiz() {
        val st = quiz as? QuizUi.Answer ?: return
        if (quizBusy || quizDraft.isBlank()) return
        val title = queue.getOrNull(idx) ?: return
        quizBusy = true
        quizErr = null
        com.qql2.condense.chat.AiJobs.scope.launch {
            try {
                val dir = KnowledgeStore.nodesDir(context)
                val v = withContext(Dispatchers.IO) {
                    CoreOps.quizGrade(dir, title, chatCfg.apiKey, chatCfg.model, st.question, quizDraft.trim())
                }
                quiz = QuizUi.Graded(v.feedback, v.suggested)
                Haptics.confirm(view)
            } catch (e: Exception) {
                quizErr = "判卷失败：${e.message ?: e.javaClass.simpleName}"
                Haptics.reject(view)
            } finally {
                quizBusy = false
            }
        }
    }

    // 三态转场（S28）：队列 → 卡片 → 完成。
    //
    // 原来 `when` 是硬切：「开始复习」按下去画面直接换掉，用户得重新找自己在哪。
    // 转场按**状态序号**定方向——前进往左推、退回（完成 → 队列）往右推，
    // 于是「我现在是往前走还是往回走」不用读文字就能看出来。
    AnimatedContent(
        targetState = stage,
        transitionSpec = slideFade { s ->
            when (s) {
                "queue" -> 0
                "card" -> 1
                else -> 2
            }
        },
        label = "reviewStage",
    ) { st ->
    when (st) {
        "queue" -> QueuePage(
            queue = dueQueue,
            today = today,
            goals = goals.goals,
            activeGoal = activeGoal,
            onSelectGoal = { id -> onSwitchGoal(id) },
            onManageGoals = onManageGoals,
            order = order,
            onOrder = { o ->
                Haptics.segmentTick(view)
                order = o
                AppPrefs.setReviewOrder(context, o.wire)
            },
            onStart = ::start,
        )
        "card" -> {
            // 顶部安全区（S73）：卡片的「第几张 / 结束」那一行是固定头，自己避开状态栏。
            Column(Modifier.fillMaxSize().padding(top = topSafeInset())) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 序号也要滚：换卡时它是「第几张」这件事唯一连续的证据
                    val pos by animateIntAsState(
                        targetValue = idx + 1,
                        // 序号是计数（效果量），走 effects 档不回弹。
                        animationSpec = Motion.baseEffects(),
                        label = "cardPos",
                    )
                    Text(
                        "$pos / ${queue.size}",
                        style = Ty.num(),
                    )
                    Spacer(Modifier.weight(1f))
                    // 「结束」不再放这里（S119）：它是这一页少数几个"能离开"的动作，
                    // 而右上角正好是单手最难够的地方。现在它挪进底部推进条，
                    // 与「下一张」同排——两个都是"这一页怎么走"，放一起才对。
                }
                // 进度条（S27）：从「第几张」变成「走了多远」。
                // 用动画而不是直接跳：卡片切换是断的，进度条连续，才有「在推进」的感觉。
                //
                // S28 加了两件事：**底轨**和**圆头**。没有底轨时，2dp 的实心条只能读出
                // 「现在到哪」，读不出「还剩多少」——那正是这条进度条要回答的问题。
                //
                // M3 重构：这两件事现在是 M3 [LinearProgressIndicator] 的规范行为
                // （轨道 + 圆头 + 末端停止指示点），不再自己拿两个 Box 拼。
                val target = if (queue.isEmpty()) 0f else (idx + if (handled.isNotEmpty()) 0.5f else 0f) / queue.size
                val prog by animateFloatAsState(
                    targetValue = target,
                    // 进度条的填充是尺寸变化 → 空间量。M3 自己的 LinearProgressIndicator
                    // 用的也是 spatial 档（带一点回弹），跟它对齐。
                    animationSpec = Motion.slowSpatial(),
                    label = "sessionProgress",
                )
                LinearProgressIndicator(
                    progress = { prog.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(4.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
                HorizontalDivider()
                // 换卡：只做进场（理由见 enterFromX 的注释——退场会读到新卡的数据）
                var cardIn by remember(idx) { mutableStateOf(false) }
                LaunchedEffect(idx) { cardIn = true }
                Box(Modifier.weight(1f).enterFromX(cardIn)) {
                    val n = nodes.firstOrNull { it.title == queue.getOrNull(idx) }
                    if (n == null) {
                        // 队列里的节点不在快照里（数据被换过）：别崩，回队列。
                        // **不能在组合期改 state**——放到 effect 里，否则同一帧重组两次。
                        LaunchedEffect(idx, queue) { stage = "queue" }
                    } else {
                    CardPage(
                        node = n,
                        todo = cardTodo,
                        handled = handled,
                        expanded = expanded,
                        results = results,
                        err = err,
                        onToggle = { id ->
                            // 展开 = 「揭开答案」，轻一档的 tick 就够；
                            // 用 SEGMENT_TICK 会和「换卡」撞车，两个不同的事同一个手感。
                            Haptics.tick(context)
                            expanded = if (id in expanded) expanded - id else expanded + id
                        },
                        onRate = ::rate,
                        onSkip = ::skip,
                        allDone = handled.containsAll(cardTodo.map { it.id }) && cardTodo.isNotEmpty(),
                        onNext = ::nextCard,
                        // 结束本轮（S119 从页头挪下来）：和「下一张」同排，都是"往哪走"
                        onEndSession = {
                            Haptics.segmentTick(view)
                            onSessionEnd()
                            stage = "queue"
                        },
                        // 目标归属（S75b）：只有选了目标时才给（没目标时这一行不该出现）
                        inGoalOf = { id -> inGoalOf(n.title, id) },
                        onToggleGoal = { id, next -> n.title.let { t -> toggleGoal(t, id, next) } },
                        showGoal = activeGoal != null,
                        quizSlot = {
                            QuizPanel(
                                quiz = quiz,
                                draft = quizDraft,
                                busy = quizBusy,
                                err = quizErr,
                                onAsk = ::askQuiz,
                                onDraft = { quizDraft = it },
                                onGrade = ::gradeQuiz,
                                onCancel = {
                                    quiz = null
                                    quizDraft = ""
                                    quizErr = null
                                },
                            )
                        },
                    )
                    }
                }
            }
        }

        else -> DonePage(ratedCount, skippedCount) {
            onSessionEnd()
            stage = "queue"
        }
    }
    }
}

/**
 * 卡片页里的考试状态（D18）：出题中 / 等作答 / 已判卷。
 *
 * 为什么状态放在这一层、不放进 CardPage：换卡、结束都要清空它，
 * 而换卡的动作在 ReviewScreen 里（`loadCard`）。状态留在子组件就一定漏清一次——
 * Web 端 D24 就踩过：退出时没清 quiz，下一张卡残留上一张的题，还锁着「AI 考我」。
 */
private sealed interface QuizUi {
    data object Asking : QuizUi
    data class Answer(val question: String, val cached: Boolean) : QuizUi
    data class Graded(val feedback: String, val suggested: String?) : QuizUi
}

/* 关系词表统一走 brain/Relations.edgeTypeName()（S48），原来这里又抄了一份。 */

/**
 * AI 建议档位的标签：标准图标 + 一句话。
 *
 * M3 重构：原来是文本前缀「✓ / △ / ✗」——三档只靠字形区分，读屏念出来是「对勾 回答得不错」。
 * 现在换成 M3 标准图标（Check / Warning / Close），三档的形状差异在小字号下仍然分得开。
 * 图标是装饰性的（旁边那句话已经把结论说清了），所以 contentDescription = null，
 * 读屏不会重复念一遍。
 */
@Composable
private fun SuggestedBadge(s: String?) {
    val (icon, text) = when (s) {
        "good" -> Icons.Default.Check to "回答得不错"
        "hard" -> Icons.Default.Warning to "部分对，有遗漏"
        "forgot" -> Icons.Default.Close to "没答上"
        else -> null to "未给出"
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
        }
        Text(text, style = Ty.section(), fontWeight = FontWeight.SemiBold)
    }
}

private fun PendingItem.toReviewItem(): ReviewItem =
    if (isStatement) ReviewItem.Statement(id) else ReviewItem.Edge(id)

/**
 * 「移出目标」之后，当前这张卡里还剩哪些待过条目（S274）。
 *
 * 抽成纯函数是为了能单测。这段判断出错的两种后果用户都会直接撞上：
 * 该删的没删（移出后它仍排在待过列表上，得再评一次才能前进）、
 * 不该删的删了（把同一张卡里其它没过的条目一起抹掉）。
 */
internal fun removeFromCardTodo(todo: List<PendingItem>, removedId: String): List<PendingItem> =
    todo.filterNot { it.id == removedId }

/* ────────────────── 队列页 ────────────────── */


/**
 * 目标胶囊。选中用 primary 实底，未选中用浅底——和顶部 Tab 同一套视觉语言。
 *
 * M3 重构：底层换成 M3 [FilterChip]（自带 48dp 点击目标、role、状态层、选中态容器色）。
 * S28 那条结论「选中过渡用底色 lerp 而不是换色，两枚胶囊之间切换时中间态让人看出
 * 是同一排里换了选中项」现在是 FilterChip 自己的实现（容器色/描边/字色都走
 * `animateColorAsState`），不用再手写 lerp；视觉语言没动：选中 = primary 实底 + onPrimary。
 */
@Composable
private fun GoalChip(
    label: String,
    selected: Boolean,
    leadingIcon: ImageVector? = null,
    onClick: () -> Unit,
) {
    val ctx = LocalContext.current
    FilterChip(
        selected = selected,
        onClick = {
            Haptics.tick(ctx)
            onClick()
        },
        leadingIcon = leadingIcon?.let { icon -> { Icon(icon, contentDescription = null) } },
        label = {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                // S134：目标胶囊在窄屏上也可能被压，同样不换行。
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        },
        shape = Rd.pill,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
            selectedContainerColor = MaterialTheme.colorScheme.primary,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
        ),
        // 选中态不给描边（实底已经说明问题），未选中用 outlineVariant 压住存在感
        border = if (selected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    )
}

@Composable
private fun QueuePage(
    queue: List<com.qql2.condense.review.QueueEntry>,
    today: String,
    goals: List<Goal>,
    activeGoal: Goal?,
    onSelectGoal: (String?) -> Unit,
    onManageGoals: () -> Unit = {},
    /** 当前排序口径（S117）。 */
    order: ReviewOrder = ReviewOrder.DUE,
    onOrder: (ReviewOrder) -> Unit = {},
    onStart: () -> Unit,
) {
    // 进场窗口（S29）：这段时间内的条目按序号错开，之后划进来的一律直接出现。
    // 窗口 = 最后一条的延迟 + 一档淡入（6×20 + 120 = 240ms）。
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(Motion.STAGGER_SETTLE_MS.toLong())
        settled = true
    }
    // S119：结构从「标题 + 一排选择器 + 列表」改成「标题 + 列表 + 底部拇指区」。
    //
    // 下沉的三件东西（切目标 / 换排序 / 开始）共同点是：**点完就改变接下来看什么**，
    // 而且每天都要点。它们原来排在标题下面——阅读顺序是对的（先选再看），
    // 但手要跨过半屏才够得着；而列表本身反而不用点，点条目才展开。
    //
    // 顶部只剩只读信息：在哪个目标里、这一轮多少张。扫一眼就能往下看列表。
    Column(
        Modifier
            .fillMaxSize()
            .padding(top = topSafeInset()),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            Spacer(Modifier.height(20.dp))
            Text("复习", style = Ty.screen())
            // 当前目标里放了什么：只列前三名，完整清单在脑图和知识库里。
            // 这行是**只读**的——切目标在下面的拇指区，这里只回答"我现在在哪个目标里"。
            activeGoal?.let { g ->
                Spacer(Modifier.height(6.dp))
                Text(
                    // S75b：不再报「核心/相关」，只报规模与前三个节点
                    "${g.title} · ${g.nodes.size} 个节点 / ${g.itemTotal} 条 · " +
                        g.nodes.keys.take(3).joinToString("、"),
                    style = Ty.caption(),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                if (queue.isEmpty()) "队列是空的" else "本轮 ${queue.size} 张 · " +
                    "${queue.sumOf { com.qql2.condense.review.pendingItems(it.node, today, LocalDateTime.now(), it.allowed).size }} 条要过",
                style = Ty.row(),
            )
            // 排序口径的解释（S117 的 hint）。放只读区而不是紧贴胶囊：
            // 底部那条放不下第二行小字，而这句话是"我为什么看到这个顺序"，读一次就够。
            Spacer(Modifier.height(2.dp))
            Text(order.hint, style = Ty.caption())
        }
        Spacer(Modifier.height(Sp.sm))
        if (queue.isEmpty()) {
            // 空态占住列表那块位置（weight）：底部拇指区仍然贴在屏幕最下方，
            // 想换目标或换排序，手不用先读完这段解释再往上找按钮。
            Box(Modifier.weight(1f).padding(horizontal = 20.dp)) {
                Text(
                    if (activeGoal != null) {
                        "这个目标里没有要复习的内容。\n\n" +
                            "目标模式只排标了「核心 / 相关」的条目，且所在节点已认可、今天到期。" +
                            "想让某几句进队列，去节点抽屉里给它们点上档位。"
                    } else {
                        "还没有要复习的内容。\n\n" +
                            "复习队列只排「正式」和「你的」节点——候选还没过你的眼，不算数。" +
                            "先去脑图里把学过的节点认可，它们就会排进这里。"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            // 列表只吃中间剩余高度（weight 1f）：dock 因此永远贴底，
            // 不会因为队列长短而在屏幕中间浮动。
            LazyColumn(Modifier.weight(1f).padding(horizontal = 20.dp)) {
                itemsIndexed(queue) { i, e ->
                    val n = e.node
                    // 队列条目也做交错进场：一屏 10 来条同时出现会糊成一片。
                    // **只在进场窗口内**（S29）：窗口过了再划进来的直接出现，
                    // 否则滑快一点就是半屏空白（用户报的就是这个）。
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .staggerIn(
                                index = i,
                                key = n.title,
                                distanceDp = 6f,
                                enabled = !settled,
                            )
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "${i + 1}",
                            style = Ty.caption(),
                            modifier = Modifier.width(22.dp),
                        )
                        Text(
                            n.title,
                            style = Ty.row(),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "${com.qql2.condense.review.pendingItems(n, today, LocalDateTime.now(), e.allowed).size} 条",
                            style = Ty.num(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    // M3 重构：静态半透明（outlineVariant 0.4）不是动画浓淡，换成共享的
                    // Hairline（1dp outlineVariant 实色），分层交给容器角色而不是叠 alpha。
                    Hairline()
                }
            }
        }

        // ── 底部拇指区（S119）──────────────────────────────────────────
        //
        // 三件事全在这里：切目标 / 换排序 / 开始。前两件每天都会动，
        // 第三件是这一页的**唯一主操作**——它原来在列表上方，拇指要跨半屏。
        //
        // 布局：第一行目标胶囊（可横滑），第二行「排序 + 开始」。
        // 不把开始单独占一整行：它和排序语义不同（一个改怎么看、一个开始做），
        // 但同排才看得出主次，而多一行会白白吃掉列表的可视高度。
        val ready = queue.isNotEmpty()
        // 交互源在**外层**建一次：StartButton 会被 if/else 两处调用（按手别换边），
        // 若 remember 写在里面，切手别时两侧的 slot 会各自重建，按压态就断开了。
        val startSrc = remember { MutableInteractionSource() }

        @Composable
        fun OrderChips() {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // 三档一次看全，不用下拉：只有三个选项，展开一次多一步还藏住另外两个
                ReviewOrder.entries.forEach { o ->
                    val sel = o == order
                    // M3 重构：自绘胶囊 → ChoiceChip（底层 FilterChip）。48dp 命中区、role、
                    // 选中态容器色/描边、禁用态都由规范给，不再自己铺 surfaceVariant。
                    // `enabled = !sel` 原样保留：选中项再点不重复触发（原来是 clickable(enabled = !sel)）。
                    ChoiceChip(
                        label = o.label,
                        selected = sel,
                        onClick = { if (!sel) onOrder(o) },
                        enabled = !sel,
                    )
                }
            }
        }

        @Composable
        fun StartButton() {
            // M3 重构：主操作换成 M3 [Button]——48dp 命中区、role、状态层、禁用态的
            // 容器色/字色都由规范给，不再自己铺 primary/surfaceVariant 再手挂 clickable。
            // pressScale 仍读外层那一份交互源（startSrc），按压缩放这条反馈不能丢。
            Button(
                onClick = onStart,
                enabled = ready,
                shape = Rd.pill,
                interactionSource = startSrc,
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 9.dp),
                modifier = Modifier.pressScale(startSrc, pressedScale = 0.94f),
            ) {
                Text(
                    if (ready) "开始复习" else "队列是空的",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        ThumbDock {
            // 目标胶囊：**永远显示**（S66）。新库里一个目标都没有时，
            // 这一行仍然给出「全部 / ＋新建」——否则用户连"目标在哪儿建"都看不到。
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                GoalChip("全部", selected = activeGoal == null) { onSelectGoal(null) }
                goals.forEach { g ->
                    // 标题长，胶囊只给到 12 个字；完整标题在上面那行说明里
                    val label = if (g.title.length > 12) g.title.take(12) + "…" else g.title
                    GoalChip(label, selected = g.id == activeGoal?.id) { onSelectGoal(g.id) }
                }
                // 文案固定写「新建」，不随状态变：只有一枚「＋」时，
                // 用户得先猜它是「新建」还是「更多」——而这一枚恰恰是唯一的功能入口。
                // S247：直接弹面板——目标管理跟 AI 无关，不进对话。
                GoalChip("新建", selected = false, leadingIcon = Icons.Default.Add) { onManageGoals() }
                // S132：排序口径比「开始」次要，沿弧线抬到上面这一行；
                // 主行只留主操作，它才落得到拇指弧的最低点。
                Spacer(Modifier.width(6.dp))
                OrderChips()
            }
            // S132：主操作居中，不再贴手别那一侧——贴边=角，角是拇指最远的地方。
            // 左右手共用同一条弧，换手不重排，肌肉记忆不丢。
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                StartButton()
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
    /** 结束本轮（S119）：原来是页头右上角那枚「结束」，现在挪进底部推进条。 */
    onEndSession: () -> Unit = {},
    /** 考试面板（S19/D18）：由 ReviewScreen 提供，状态也留在那边，这里只给位置 */
    quizSlot: @Composable () -> Unit = {},
    /** 条目 → 在不在目标里（S75b）。没有目标时 showGoal=false，这一行不出现 */
    inGoalOf: (String) -> Boolean = { false },
    onToggleGoal: (String, Boolean) -> Unit = { _, _ -> },
    showGoal: Boolean = false,
) {
    // 进场窗口（S29）：一张卡有二十几条，绝大多数是划进来的。
    // 只在开卡后的第一屏做交错，之后划到第 30 条也直接出现——
    // 否则每条都要先透明再淡入（6×20 + 120 = 240ms），滑快半屏全是空的。
    var settled by remember(node.title) { mutableStateOf(false) }
    LaunchedEffect(node.title) {
        delay(Motion.STAGGER_SETTLE_MS.toLong())
        settled = true
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize().padding(bottom = 76.dp)) {
            item {
                Column(Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
                    Text(
                        node.title,
                        style = Ty.question(),
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "${node.status.label} · ${todo.size} 条要过",
                        style = Ty.caption(),
                    )
                }
                // 考试面板放在条目之前：先自己回忆（或让 AI 出题考），再逐条核对
                quizSlot()
                HorizontalDivider()
            }
            itemsIndexed(todo) { i, item ->
                ReviewItemCard(
                    node = node,
                    item = item,
                    index = i,
                    animate = !settled,
                    done = item.id in handled,
                    expanded = item.id in expanded,
                    result = results[item.id],
                    onToggle = { onToggle(item.id) },
                    onRate = { onRate(item, it) },
                    onSkip = { onSkip(item) },
                    inGoal = showGoal && inGoalOf(item.id),
                    onToggleGoal = if (showGoal) ({ next: Boolean -> onToggleGoal(item.id, next) }) else null,
                )
                // M3 重构：与队列页同一条——静态半透明换实色 Hairline
                Hairline()
            }
        }
        // 底部推进区：全部条目处理完才亮（D23：什么时候算过完一张卡，由人决定）
        //
        // S119：这一条从「一枚通栏按钮」变成「主推进 + 结束本轮」。
        // 「结束」原来在页头右上角，是全屏最难够到的一角；而它和「下一张」是同一类动作
        // （都是"这一页怎么走"），并排放在拇指区才符合操作顺序。
        // 主按钮贴手别那一侧，结束在另一侧——两个都够得着，但主次一眼分得清。
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                // M3 重构：推进区是一条「条状物」，用容器角色 Surface2.bar()（surfaceContainer）
                // 而不是直接铺 surface——它和下面的内容是两层，容器角色由主题保证对比度。
                .background(Surface2.bar())
                .padding(horizontal = 20.dp, vertical = 10.dp),
        ) {
            val ready = allDone
            // S271：「结束本轮」（回到队列的那一下）不再和主推进**等分**同一份权重。
            //
            // 原来三格是 weight(1f) / weight(2.2f) / weight(1f)：窄屏 + 大字号时左格只剩
            // ~72dp，「结束本轮」四个字 + 按钮内边距根本装不下，而 ActionPill 内部是
            // `softWrap = false` + 省略号兜底——于是整颗药丸被压成「…」，用户看到的就是
            // "返回不见了"。权重分配是**猜**得出来的固定宽度，文字宽度却是量出来的；
            // 所以这里改成：这枚药丸按文字内在宽度排（wrapContent），主推进吃掉剩下的空间。
            // 代价写清：主推进不再严格居中（它变长、文字仍在按钮里居中）——但"看得见"优先。
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Sp.sm),
            ) {
                // S133 那条"次要动作只降对比度、不改尺寸"仍在：thumbSide 只压 alpha。
                ActionPill(
                    text = "结束本轮",
                    onClick = onEndSession,
                    modifier = Modifier.thumbSide(),
                )
                CardNextButton(ready, onNext, Modifier.weight(1f))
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
                    // M3 重构：这条错误提示原来靠 surface 叠 0.95 透明度「盖在内容上」，
                    // 静态半透明换成浮层角色 Surface2.raised()（surfaceContainerHighest，实色），
                    // 圆角走 M3 形状阶 Rd.small。
                    .background(Surface2.raised(), Rd.small)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

/**
 * 卡片页的主推进按钮（S119 抽出）。
 *
 * 抽出来只为一个原因：它要在「左手 / 右手」两个分支里各出现一次
 * （贴拇指那一侧不同），而一个通栏按钮的样式细节有六七行——
 * 复制两遍，以后改文案或圆角必然只改一处。
 *
 * 文案本身就是状态：不能走的时候写清**为什么**不能走
 * （"过完这一卡再走"），而不是把「下一张」变灰了事。
 */
@Composable
private fun CardNextButton(ready: Boolean, onNext: () -> Unit, modifier: Modifier = Modifier) {
    // M3 重构：主推进换成 M3 [Button]——48dp 命中区、role、状态层、禁用态都由规范给，
    // 不再自己铺 primary/surfaceVariant + clickable。文案本身仍是状态（见上面的注释）。
    Button(
        onClick = onNext,
        enabled = ready,
        shape = Rd.pill,
        contentPadding = PaddingValues(vertical = 12.dp),
        modifier = modifier,
    ) {
        Text(
            // S134：控制在 7 个字，窄屏也不换行——换行会把底栏顶高、主按钮位置跳动。
            if (ready) "下一张" else "过完这一卡再走",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 考试面板（D18）。三态：没开始（只有一枚「AI 考我」）/ 出题中 / 作答 / 已判卷。
 *
 * 与 Web 端对齐的三条口径：
 * 1. **出题和判卷都在内核**（`core::quiz`），题缓存写在 `<库根>/quiz/<title>.json`，
 *    指纹 = 陈述文本 + 条数——内容变了旧题自动作废；同一张卡再点不重复花钱。
 * 2. **判完自动翻面**（Web 端 `setRevealed(true)`）：不看陈述和依据，反馈就是空话。
 * 3. **AI 只建议档位，不落分**（D23）：分数由学生点条目自己的四档，建议只作为文字。
 */
@Composable
private fun QuizPanel(
    quiz: QuizUi?,
    draft: String,
    busy: Boolean,
    err: String?,
    onAsk: (Boolean) -> Unit,
    onDraft: (String) -> Unit,
    onGrade: () -> Unit,
    onCancel: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
        // 三态之间用 Crossfade，而不是「换一块内容」：
        // 出题中 → 题目 → 判卷结论，是同一块面板在长内容，淡入淡出比硬切更像"同一处"
        Crossfade(
            targetState = quiz,
            // Crossfade 的 animationSpec 是透明度（效果量）→ effects 档。
            animationSpec = Motion.baseEffects(),
            label = "quizStage",
        ) { state ->
        when (val q = state) {
            null -> {
                // M3 重构：自绘胶囊 → ActionPill（底层 M3 Button）。命中区 48dp、role、
                // 禁用态都由规范给；`enabled = !busy` 原样保留。
                ActionPill(
                    text = "AI 考我",
                    onClick = { onAsk(false) },
                    tone = PillTone.PRIMARY,
                    enabled = !busy,
                )
            }

            QuizUi.Asking -> Text(
                "AI 出题中…",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            is QuizUi.Answer -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (q.cached) "上次生成的题目（省一次调用）" else "刚出的新题",
                        style = Ty.caption(),
                    )
                    Spacer(Modifier.weight(1f))
                    // M3 重构：文本 + clickable → TextButton。原来命中区只有字那么宽，
                    // 现在是 M3 的 48dp 最小点击目标；`enabled = !busy` 原样保留。
                    TextButton(
                        onClick = { onAsk(true) },
                        enabled = !busy,
                        shape = Rd.pill,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text("换一题", style = MaterialTheme.typography.labelSmall)
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(q.question, style = Ty.content())
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = draft,
                    onValueChange = onDraft,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("用你自己的话回答", style = MaterialTheme.typography.labelSmall) },
                    minLines = 3,
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // M3 重构：自绘胶囊 → ActionPill；`enabled = !busy && draft.isNotBlank()`
                    // 原样保留（空答案不能交卷）。
                    ActionPill(
                        text = if (busy) "判卷中…" else "交卷判卷",
                        onClick = { onGrade() },
                        tone = PillTone.PRIMARY,
                        enabled = !busy && draft.isNotBlank(),
                    )
                    Spacer(Modifier.width(10.dp))
                    // 取消保持灰字（onSurfaceVariant）：它和「交卷判卷」同排，
                    // 两枚都上主色会让用户每次都得重新判断哪个是主操作。
                    TextButton(
                        onClick = onCancel,
                        enabled = !busy,
                        shape = Rd.pill,
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Text("取消", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            is QuizUi.Graded -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "AI 判卷",
                        style = Ty.section(),
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.width(6.dp))
                    SuggestedBadge(q.suggested)
                }
                Spacer(Modifier.height(6.dp))
                Text(q.feedback, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(6.dp))
                // M3 重构：文本 + clickable → TextButton（48dp 命中区）
                TextButton(
                    onClick = onCancel,
                    shape = Rd.pill,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                ) {
                    Text("收起", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        err?.let {
            Spacer(Modifier.height(4.dp))
            Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
        }
        }
    }
}

@Composable
private fun ReviewItemCard(
    node: CondenseNode,
    item: PendingItem,
    /** 在列表里的序号：交错进场用（每项晚 20ms，最多叠 6 项） */
    index: Int = 0,
    /** 还在进场窗口内吗（S29）。false = 直接出现，不走淡入。 */
    animate: Boolean = true,
    done: Boolean,
    expanded: Boolean,
    result: Pair<Rating, Srs>?,
    onToggle: () -> Unit,
    onRate: (Rating) -> Unit,
    onSkip: () -> Unit,
    /** 这条在不在这次目标里 */
    inGoal: Boolean = false,
    /** 非 null = 显示「这次目标里」那一行（true = 加进来） */
    onToggleGoal: ((Boolean) -> Unit)? = null,
) {
    // 折叠态只露「考什么」，**不露答案**。
    //
    // 陈述：脚注里的问句（它本来就是照这句话出的题）。没有问句时给一句提示，
    //       绝不拿陈述原文顶上去——原文就是答案。
    // 关系：只露「→ 目标节点」，让人先自己答「这两个节点是什么关系（类型 + 说明）」；
    //       类型和说明在展开态才出现。原来的写法是 `→ 目标 · 说明`，
    //       等于把答案印在题目上，用户一眼就看到了（2026-10-31 反馈）。
    val stmt = if (item.isStatement) node.statements.firstOrNull { it.footnoteId == item.id } else null
    val edge = if (!item.isStatement) node.edges.firstOrNull { it.noteId == item.id } else null
    // 引用给 AI（S128）。复习是「发现自己写错/看不顺眼」最高频的地方，
    // 所以这里必须能长按直接指给 AI——而不是看完记在心里，回头再去抽屉里翻半天
    val quote: Quote? = when {
        stmt != null -> Quotes.statement(node, stmt, node.statements.indexOf(stmt))
        edge != null -> Quotes.edge(node, edge)
        else -> null
    }
    val quoted = quote != null && QuoteBasket.has(quote)
    var askQuote by remember(item.id) { mutableStateOf(false) }
    val view = LocalView.current
    val fn = node.statementFootnotes[item.id]
    val question = fn?.text?.lineSequence()?.firstOrNull()?.takeIf { it.isNotBlank() }
    val face = when {
        stmt != null -> question ?: "（这条没有问句，展开自己核对）"
        edge != null -> "→ ${edge.to}"
        else -> item.id
    }

    // 进场：淡入 + 上移，按序号错开。列表一次性出现会「糊」成一片，
    // 交错 24ms 就够让人看出「这是一条一条列出来的」。
    // 评完分这一条会「退到后面去」：不是瞬间变灰，而是两三百毫秒里淡下去、缩一点。
    // 瞬间变灰会让人怀疑「是不是没点上」，过渡本身是「已记录」的确认。
    val doneP by animateFloatAsState(
        targetValue = if (done) 1f else 0f,
        // 这一个值同时驱动 alpha 和 scale（见下面 graphicsLayer）：缩放是空间量，
        // 走 spatial 档；透明度跟着同一条曲线走，不单独拆一条。
        animationSpec = Motion.baseSpatial(),
        label = "itemDone",
    )
    // 评完这一下用它染一层档位色（S28）：整行变淡只说清「它退到后面去了」，
    // 说不出「你点的是哪一档」。染色 + 触感强度，两个通道一起说这句话。
    val washColor = result?.first?.let { ratingColor(it) } ?: Color.Transparent
    // 展开后把自己完整带进视野（S185）。
    //
    // 病灶：条目在屏幕下缘时，展开的内容往下长，超出视口的部分要用户自己滑——
    // 而"展开"这个动作本来就是想看全；看完还得先找滚动，等于这一下点了半个动作。
    // BringIntoView 由 LazyColumn 的滚动响应器实现：内容装得下就整体露出，
    // 装不下（比一屏还长的条目）就贴顶对齐，让用户从第一句往下读。
    val bringIntoView = remember { BringIntoViewRequester() }
    LaunchedEffect(expanded) {
        if (expanded) {
            // 等展开动画长完（AnimatedVisibility expandVertically ~300ms）再滚，
            // 早滚会按收起时的高度算，露出量不够。
            delay(360)
            bringIntoView.bringIntoView()
        }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .bringIntoViewRequester(bringIntoView)
            // 划进屏幕的条目直接出现（S29）：只在开卡第一屏做交错，
            // 否则滑到第 30 条也要先透明 120ms——用户看到的就是「半屏没加载」。
            .staggerIn(
                index = index,
                key = item.id,
                distanceDp = 8f,
                enabled = animate,
            )
            .washOn(result?.first?.name, washColor)
            .graphicsLayer {
                alpha = 1f - 0.45f * doneP
                scaleX = 1f - 0.015f * doneP
                scaleY = 1f - 0.015f * doneP
            }
            .combinedClickable(
                onClick = { onToggle() },
                // 长按 = 这一条的更多菜单。S128 起是「引用给 AI」，S271 扩成菜单：
                // 引用仍在第一行，后面多了「加入 / 移出目标」。理由很实——判"这条其实
                // 不用背"最常发生在一眼看完题面的那一刻，不该逼人先展开再去够那枚 chip。
                // 点仍是「展开核对」，两者不抢：点的语义是"现在看"，长按是"对它做点什么"。
                onLongClick = { if (quote != null || onToggleGoal != null) askQuote = true },
            )
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .let { if (done) it.padding(vertical = 6.dp) else it },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (item.isStatement) "陈述" else "关系",
                style = Ty.caption(),
                color = MaterialTheme.colorScheme.primary,
                // 宽度从 34 加到 42 且不换行（S45）：换成 caption 后字变宽，
                // 34dp 装不下「陈述」两个字，会竖着排成「陈/述」——比不显示还糟。
                // S271：定宽改**下限**（widthIn）——大字号下两个字也装不下时，定宽 + 省略号
                // 只会把它压成一个「…」，而"这是陈述还是关系"正是这一行最关键的两个字。
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.widthIn(min = 42.dp),
            )
            Text(
                face,
                style = if (expanded && !done) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                fontWeight = if (expanded && !done) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = if (expanded) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (quoted) {
                QuoteMark(quoted = true, onToggle = { quote?.let { QuoteBasket.remove(it.key) } })
                Spacer(Modifier.width(6.dp))
            }
            if (done && result != null) {
                val (rating, srs) = result
                Text(
                    "${rating.label} · ${srs.due ?: "已排"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = ratingColor(rating),
                    // 弹出来（不是淡进来）：这一下是「记下了」的收据，
                    // 用位移会读成「又出现一句新话」，用缩放才读成「盖了个章」。
                    modifier = Modifier.popIn(done),
                )
            } else {
                Text(
                    if (expanded) "收起" else "核对",
                    style = Ty.caption(),
                )
            }
        }
        // 长按弹出的更多菜单（S128 是"引用抽屉"，S271 起是一个真正的菜单）
        if (askQuote) {
            val q = quote
            QuoteSheet(
                title = if (item.isStatement) "这条陈述" else "这条关系",
                subtitle = "在《${node.title}》里",
                quoted = q != null && QuoteBasket.has(q),
                // 没有可引用的身份（入边之类）时只留「目标归属」那一行，而不是长按毫无反应：
                // 菜单是给**这一条**的动作，不是给引用的。
                onToggleQuote = q?.let {
                    {
                        QuoteBasket.toggle(it)
                        Haptics.confirm(view)
                    }
                },
                // 只有选了目标才给这一行（没目标时"加入目标"加进去也没处可加）。
                // 状态与动作都来自 ReviewScreen 那一份 inGoalOf/toggleGoal——
                // 展开态那枚 chip 走的是同一条路，不另写一份。
                goalInGoal = if (onToggleGoal != null) inGoal else null,
                onToggleGoal = onToggleGoal?.let { toggle ->
                    { next ->
                        Haptics.confirm(view)
                        toggle(next)
                    }
                },
                onDismiss = { askQuote = false },
            )
        }

        // 展开态：完整内容 + 依据 + 评分
        //
        // S28：从硬出现改成展开。原来点「核对」是「啪」地多出一块，
        // 上下内容被瞬间顶开——读者会以为点到了别的行。
        // 展开方向从**顶部**长出来（对齐题目那行），收回去也是缩回那一行。
        AnimatedVisibility(
            visible = expanded && !done,
            // 尺寸展开/收起 → spatial（有回弹）；淡入淡出 → effects（不回弹）。
            enter = expandVertically(
                animationSpec = Motion.baseSpatial(),
                expandFrom = Alignment.Top,
            ) + fadeIn(Motion.baseEffects()),
            exit = shrinkVertically(
                animationSpec = Motion.baseSpatial(),
                shrinkTowards = Alignment.Top,
            ) + fadeOut(Motion.fastEffects()),
        ) {
        Column {
            Spacer(Modifier.height(8.dp))
            stmt?.let {
                Text(it.text, style = Ty.content())
            }
            // 展开态才是答案：关系类型 + 这条关系的说明
            edge?.let { e ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "关系",
                        style = Ty.caption(),
                    )
                    Spacer(Modifier.width(6.dp))
                    // 复习卡问的就是「那条边是什么类型」，颜色必须与脑图连线一致
                    Box(Modifier.size(6.dp).background(relationColor(e.type), CircleShape))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        edgeTypeName(e.type),
                        style = MaterialTheme.typography.labelMedium,
                        color = relationColor(e.type),
                    )
                }
                if (e.noteText.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(e.noteText, style = Ty.content())
                }
            }
            val cites = fn?.citations.orEmpty()
            if (cites.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "依据 ${cites.joinToString("；") { "${it.file}:${it.line}" }}",
                    style = Ty.caption(),
                )
                cites.firstOrNull()?.quote?.takeIf { it.isNotBlank() }?.let { q ->
                    Text(
                        q,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .padding(top = 4.dp)
                            .fillMaxWidth()
                            // M3 重构：引用块是卡片里的内嵌块，用容器角色 Surface2.inset()
                            // （surfaceContainerHigh 实色）而不是 surfaceVariant 叠 0.5 透明度；
                            // 圆角走 M3 形状阶 Rd.small。
                            .background(Surface2.inset(), Rd.small)
                            .padding(10.dp),
                    )
                }
            }
            // 目标归属（S75）：**只在展开态出现**。
            //
            // 折叠态要保持「题目 → 核对」这条直线：复习时的主任务是回忆与自评，
            // 常驻一枚「相关」会在每次看题时把注意力分走一半。展开之后你已经「处理」
            // 这一条了，此刻改归属最自然——「这条其实不用背」通常就发生在看到答案的瞬间。
            if (onToggleGoal != null) {
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("这次目标里", style = Ty.caption())
                    Spacer(Modifier.width(8.dp))
                    GoalInGoalChip(inGoal = inGoal, onToggle = { onToggleGoal(!inGoal) })
                }
            }
            Spacer(Modifier.height(10.dp))
            // 四档评分：忘了 / 有点难 / 记得 / 太简单
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Rating.entries.forEach { r ->
                    val c = ratingColor(r)
                    val src = remember { MutableInteractionSource() }
                    // M3 重构：描边胶囊 → M3 [OutlinedButton]——形状裁剪、涟漪、48dp 命中区
                    // 都由规范给，不再手写 clip + border + clickable（手写漏了裁剪，
                    // 按下去是个方块的涟漪）。**档位色是语义色**（忘/难/好/易 = 红/橙/绿/蓝），
                    // 换组件不换色：描边和字色仍走 ratingColor(r)。
                    // pressScale 读同一个 src，按压缩放这条反馈保留。
                    OutlinedButton(
                        onClick = { onRate(r) },
                        shape = Rd.pill,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = c),
                        border = BorderStroke(1.dp, c),
                        interactionSource = src,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        // S133：四档同一基线，不做垂直错位——有序档位的整齐比造型重要。
                        // 主次不靠位置（四档都常用），靠颜色区分。
                        modifier = Modifier.pressScale(src),
                    ) {
                        Text(r.label, style = MaterialTheme.typography.labelMedium, color = c)
                    }
                }
                Spacer(Modifier.weight(1f))
                // 跳过保持灰字：它和四档同排，上主色会让人以为它也是一档。
                TextButton(
                    onClick = onSkip,
                    shape = Rd.pill,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Text("跳过", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        }
    }
}

/* ────────────────── 完成页 ────────────────── */

@Composable
private fun DonePage(rated: Int, skipped: Int, onFinish: () -> Unit) {
    val view = LocalView.current
    Column(
        Modifier.fillMaxSize().padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        // 数字滚上去，而不是「啪」地出现：这一页的任务就是把「做了多少」说清楚
        val ratedAnim by animateIntAsState(rated, Motion.slowEffects(), label = "rated")
        val skippedAnim by animateIntAsState(skipped, Motion.slowEffects(), label = "skipped")
        // 三段错开（S28）：标题 → 数字 → 按钮。这一页只有三个元素，
        // 一起出现像一张静态截图；错开 24ms 就有了「刚结算完」的节奏。
        Text(
            "本轮完成",
            style = Ty.screen(),
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.staggerIn(0, distanceDp = 14f),
        )
        Spacer(Modifier.height(10.dp))
        Text(
            "评了 $ratedAnim 条 · 跳过 $skippedAnim 条",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.staggerIn(1, distanceDp = 12f),
        )
        Spacer(Modifier.height(28.dp))
        val src = remember { MutableInteractionSource() }
        // M3 重构：自绘胶囊 → M3 [Button]（48dp 命中区 + role + 状态层）。
        // staggerIn 的错开进场、pressScale 的按压缩放、confirm 触感三样都保留：
        // 交互源仍是这枚 src，交给 Button 自己收集按压态。
        Button(
            onClick = {
                Haptics.confirm(view)
                onFinish()
            },
            shape = Rd.pill,
            interactionSource = src,
            contentPadding = PaddingValues(horizontal = 28.dp, vertical = 12.dp),
            modifier = Modifier
                .staggerIn(2, distanceDp = 8f)
                .pressScale(src, pressedScale = 0.94f),
        ) {
            Text(
                "完成",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}
