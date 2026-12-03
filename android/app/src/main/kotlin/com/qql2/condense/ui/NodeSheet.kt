package com.qql2.condense.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.draw.clip
import androidx.compose.animation.core.animate
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.graphics.lerp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qql2.condense.brain.Relation
import com.qql2.condense.brain.edgeTypeName
import com.qql2.condense.chat.QuoteBasket
import com.qql2.condense.data.ApproveOutcome
import com.qql2.condense.data.Backup
import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.EDGE_TYPES
import com.qql2.condense.data.EdgeOutcome
import com.qql2.condense.data.NodeStatus
import com.qql2.condense.data.SpeakResult
import com.qql2.condense.data.RenameOutcome
import com.qql2.condense.data.ReplaceOutcome
import com.qql2.condense.data.SourceKind
import com.qql2.condense.haptic.Haptics
import com.qql2.condense.sheet.SheetHeights
import com.qql2.condense.sheet.SheetMath
import com.qql2.condense.sheet.Snap
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

private val KIND_LABEL = mapOf(
    SourceKind.AI_WRITTEN to "AI 新加",
    SourceKind.AI_INFERRED to "AI 推断",
    SourceKind.USER to "已认可",
    SourceKind.FUSED to "融合",
)

/**
 * 抽屉里能做的写操作。传一个对象而不是四个 lambda：
 * NodeSheet 的参数表已经够长了，再加三个回调没人读得懂哪个是哪个。
 *
 * 全部是挂起函数——它们真的会写盘，调用方负责切到 IO 线程。
 */
data class NodeSheetActions(
    val approve: suspend (CondenseNode) -> ApproveOutcome = { ApproveOutcome.AlreadyFormal },
    /** (节点, 脚注 id, 新文本) */
    val replace: suspend (CondenseNode, String, String) -> ReplaceOutcome =
        { _, _, _ -> ReplaceOutcome.AlreadyYours },
    /** 这个节点的备份列表（最新在前） */
    val listBackups: suspend (CondenseNode) -> List<Backup> = { emptyList() },
    val restore: suspend (CondenseNode, Backup) -> Unit = { _, _ -> },
    /** (起点节点, 目标 title, 类型, 说明) */
    val addEdge: suspend (CondenseNode, String, String, String) -> EdgeOutcome =
        { _, _, _, _ -> EdgeOutcome.Edited },
    /** (节点, 边说明脚注 id) */
    val removeEdge: suspend (CondenseNode, String) -> EdgeOutcome = { _, _ -> EdgeOutcome.Removed },
    /** (节点, 脚注 id, 新类型或 null, 新说明或 null) */
    val editEdge: suspend (CondenseNode, String, String?, String?) -> EdgeOutcome =
        { _, _, _, _ -> EdgeOutcome.Edited },
    /** (节点, 新名字)。**唯一会动很多个文件的操作**，成功后用 onRenamed 把视图切过去。 */
    val rename: suspend (CondenseNode, String) -> RenameOutcome =
        { _, _ -> RenameOutcome(0, emptyList()) },
    /** 改名之后视图要跟着走：旧 title 已经不存在了，还留在旧名字上会看到空图。 */
    val onRenamed: (String) -> Unit = {},
    /** 整节点的**批量**动作：(节点, 权重)。3/2/1 把每条都设成这一档，0 整个移出。 */
    val setGoalWeight: suspend (CondenseNode, Int) -> String = { _, _ -> "" },
    /**
     * 单条目的目标归属（S75b）：(节点, 条目 id, 是否进这次目标)。
     *
     * 条目 id = 陈述的 footnoteId 或边的 noteId。这是目标粒度下沉后**主要的**标注入口。
     */
    val setGoalItem: suspend (CondenseNode, String, Boolean) -> String = { _, _, _ -> "" },
    /**
     * (节点, 这段话, 要覆盖的旧陈述 id, 复习问句)。
     * absorbs 为空 = 纯追加，不动任何旧陈述；question 为空 = 这条陈述在复习里没有题目。
     */
    val speak: suspend (CondenseNode, String, List<String>, String?) -> SpeakResult =
        { _, _, _, _ -> SpeakResult("noop", 0, 0) },
    /**
     * 写完之后刷新快照（S168）。节点对话里执行 Agent 提案走的是 `AgentOps.apply`，
     * 它只写盘、不通知界面——不刷新的话，脑图与抽屉还停在改动前。
     */
    val reload: () -> Unit = {},
)

/** 抽屉里的三屏。标签行与标题行两处手势共用，下标上界只有一处定义。 */
private val SHEET_TABS = listOf("陈述", "关系", "对话")

/**
 * 横滑切抽屉内三屏（标签行、标题行共用一份判据）。
 *
 * 为什么必须自己接：抽屉里只有内容区那个 `HorizontalPager` 收横滑，
 * 标题行和标签行在它外面。不接的话横向位移会冒泡到最外层顶部 Pager——
 * 用户看到的是「在抽屉里横滑，整个页面翻到复习/质检」（S16 修的正是这个）。
 *
 * 为什么抽成 Modifier 而不是各写一遍：同方向同位移必须得到同一个结果，
 * 这条纪律在 SheetMath 里立过一次，这里同理。
 */
private fun Modifier.swipeTabs(tab: MutableState<Int>, count: Int): Modifier =
    pointerInput(count) {
        val threshold = 40.dp.toPx()
        var total = 0f
        detectHorizontalDragGestures(
            onDragStart = { total = 0f },
            onDragEnd = {
                if (abs(total) > threshold) {
                    // 往左划 = 看下一屏（与 Pager 方向一致）
                    tab.value = (tab.value + if (total < 0f) 1 else -1).coerceIn(0, count - 1)
                }
            },
            onDragCancel = { total = 0f },
        ) { change, dx ->
            change.consume() // 吃掉，别再往上传
            total += dx
        }
    }

/**
 * 节点详情抽屉（S3）：peek / browse / focus 三档。
 *
 * 手势判据全在 `SheetMath`（纯函数，有单测），这里只负责：
 * 拖动时把位移变成高度（跟手）、松手时问一句"够不够一格"、然后做动画。
 *
 * **拖动期间不做任何判据**——这是 v0.9.23 的教训：判据写在 move 里会让抽屉
 * 瞬间跳档、手指没有反馈、想反悔时抽屉已经没了。
 *
 * 本轮没做：内容区（列表）上推/下拉接管抽屉。现在只有抓握条和标题行能拖。
 * 做这件事要接 nestedScroll（列表滚到头之后把剩余滚动换成抽屉高度），
 * 单独一轮做，免得把"列表滚不动"和"抽屉拖不动"两个 bug 混在一起。
 */
@Composable
fun NodeSheet(
    node: CondenseNode,
    relations: List<Relation>,
    viewportHeightPx: Float,
    topbarHeightPx: Float,
    onClose: () -> Unit,
    actions: NodeSheetActions = NodeSheetActions(),
    /** 全库节点：只给「加一条关系」的目标选择器用（要能搜到任何节点）。 */
    allNodes: List<CondenseNode> = emptyList(),
    /** 当前目标 id（null = 不限目标）。为空时抽屉里不显示档位 chip。 */
    goalId: String? = null,
    /** 当前目标的名字，chip 上显示用。 */
    goalTitle: String? = null,
    /**
     * 这个节点里**在目标中的条目 id**（S75b 二分）。
     * 空集合 = 这个节点一条都没进目标（或者压根没选目标）。
     */
    goalItemIds: Set<String> = emptySet(),
    /** 关系列表里「跳到那个节点」：脑图中心切过去，抽屉收起让出画面。 */
    onJumpToNode: (String) -> Unit = {},
    /**
     * 抽屉是不是展开着（S32）。
     *
     * **收起 = 只是滑下去，不是销毁**。用户的原话是「抽屉比弹窗更容易误触收起来，
     * 所以要记得保持状态」。留着组合，里面的一切（哪一屏、改到一半的名字、
     * 加关系填了一半的目标）就都还在；下次拉开直接接着来。
     *
     * 它靠 [enter] 的位移藏到屏幕外，不接受触摸（屏幕外没有命中区域），
     * 也只是在画一个静态面板——代价远小于「重新填一遍」。
     */
    visible: Boolean = true,
    /**
     * 手指正拉着抽屉时的**开启进度**（0 = 完全收起，1 = 完全展开）。null = 让抽屉自己弹。
     *
     * 上滑开抽屉要跟手（S103）：手指往上带多少，抽屉就露多少，松手才决定吸附。
     * 所以拖动期间进度**直接由手指给**，不走动画；松手把这里置回 null，
     * 动画从当前这个值接着往 1 或 0 走，不会先跳回 0 再弹。
     */
    openProgress: Float? = null,
    /** 交给 Agent（S125）：从节点对话那一屏带上下文跳到 Agent Tab。 */
    onHandoffToAgent: (String) -> Unit = {},
    /**
     * 标题行的「⋯」= 更多菜单（S166）。
     *
     * 与**长按节点**打开的是同一个抽屉。放在这里是因为「已经点进详情了，
     * 还想对这个节点整体做点什么」是真实路径：看完内容才想起来要复制走。
     * 传 null 时不画这枚按钮（抽屉之外没有入口的场景不必留个死键）。
     */
    onMore: (() -> Unit)? = null,
) {
    val density = LocalDensity.current.density
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val hs = remember(viewportHeightPx, topbarHeightPx) {
        SheetMath.heights(viewportHeightPx, topbarHeightPx)
    }

    var snap by remember { mutableStateOf(Snap.BROWSE) }
    val height = remember { Animatable(hs.browse) }
    // 拖动累计位移（向上为正，与 SheetMath 的口径一致）
    var dragDy by remember { mutableStateOf(0f) }
    /** 正在播收起动画。播完才真的通知 `onClose`（见 [dismiss]）。 */
    var closing by remember { mutableStateOf(false) }

    // 进场（S29）：**从屏幕下方弹上来**，全程不碰透明度。
    //
    // 上一版是「淡入 0.4→1 + 上移 28dp + 放大 0.985」。28dp 在 2400px 的屏上占 1%，
    // 位移几乎看不见，剩下的就只有透明度变化——用户的原话是「我看抽屉怎么是渐变展现的」。
    // 现在位移 = 抽屉自己的高度 + 24dp 余量，弹簧刚度 1200（约 190ms 到位，末尾一下回弹）。
    val enter = remember { Animatable(0f) }
    LaunchedEffect(visible, openProgress) {
        if (openProgress != null) {
            // 跟手阶段：进度就是手指，snapTo 不产生动画
            closing = false
            enter.snapTo(openProgress.coerceIn(0f, 1f))
        } else if (visible) {
            closing = false
            enter.animateTo(1f, Motion.popUp())
        } else {
            enter.animateTo(0f, tween(Motion.BASE, easing = Motion.EASE))
        }
    }

    /**
     * 当前是抽屉里的哪一屏。**状态在这里持有、DetailBody 只负责画**：
     * 标题行的横滑也要能切屏，而标题行在 DetailBody 外面。
     * 状态留在子组件里就只能靠回调传出来，多一层以后必然出现「两处各有一份」。
     */
    val tab = remember { mutableStateOf(0) }

    /**
     * 操作条 + 标签行的**收起比例**（S23）：0 = 全露，1 = 全收，中间是跟手状态。
     *
     * 上一版是「方向触发 + 160ms 动画」，也就是 0/1 两个状态。用户否了：
     * 「太突兀，我要跟手——滑多少收多少」。所以改成把滚动位移直接映射成比例：
     * 手指滑过的像素 = 两栏收起的像素，松手再按过半与否吸附到 0 或 1。
     *
     * 为什么映射到「滚过的像素」而不是「滚了多少条」：像素是连续的，
     * 手指动一毫米两栏就动一毫米，这才是「跟手」；按条数会一跳一跳。
     */
    var headerCollapse by remember { mutableStateOf(0f) }
    /** 两栏的自然高度（px）。第一次测量前是 0，那时不裁剪，避免闪一下。 */
    var headerBasePx by remember { mutableStateOf(0f) }
    // 抽屉改档时把两栏放出来：换了高度，用户多半要重新看内容结构
    LaunchedEffect(snap) { headerCollapse = 0f }

    LaunchedEffect(hs) {
        height.snapTo(hs[snap])
    }

    /**
     * 拖动期间**不动 height，只动 dragDy**，高度按它现算。
     *
     * 第一版是每帧 `height.snapTo(...)`：一次下拉会拉起几十个协程，而协程之间没有顺序，
     * 后发的可能先执行——抽屉就在几个高度之间来回跳，用户看到的正是「不停抖动」。
     * 改成纯状态派生之后，一帧只有一个确定值，抖动在原理上不可能发生。
     */
    fun shownHeight(): Float =
        if (dragDy != 0f) SheetMath.dragHeight(hs[snap], dragDy, hs) else height.value

    /**
     * 收起（S28，S29 改成对称的下落）：把抽屉**整块**送下去，再通知外面移除。
     *
     * 上一版是高度缩到 0——那会让内容一路被压扁（列表在缩的过程中不停重排），
     * 而且收起的「动作」和展开的「动作」方向不一致。现在两个方向都是位移。
     */
    fun dismiss() {
        if (closing) return
        closing = true
        Haptics.segmentTick(view)
        dragDy = 0f
        onClose() // 上层把 visible 置 false，由 [enter] 把整块送下去
    }

    // 返回键先关抽屉（S33）。不接这一下，返回键会一路落到首页的「再按一次退出」上——
    // 抽屉开着却弹出「退出应用」，是这类层级最容易出的错。
    BackHandler(enabled = visible && !closing) { dismiss() }

    fun settle(target: Snap?) {
        if (target == null) {
            dragDy = 0f
            dismiss()
            return
        }
        // 从「手指此刻拉到的位置」接着动画，而不是从上一个档位跳一下
        val from = shownHeight()
        dragDy = 0f
        // **只响一次**。S27 这里有两行一模一样的 segmentTick，换档会连震两下。
        if (target != snap) Haptics.segmentTick(view)
        snap = target
        scope.launch {
            height.snapTo(from)
            height.animateTo(hs[target], Motion.settle())
        }
    }

    /**
     * **整条抽屉的竖拖出口**（S19）。
     *
     * 为什么要有这个函数：用户的原话是「整个抽屉任何地方下滑都能收回」。
     * 原来只有抓握条、标题行、内容区三个入口能拖，操作条（正式/历史/改名/已认可）
     * 和标签行（陈述/关系/对话）落在那里滑动＝什么都没发生——手指明明在抽屉上，
     * 却像按在一块死板上。
     *
     * 为什么只抽「松手之后怎么算」而不是把 draggable 整个抽出去：
     * 每个区域都要自己 `rememberDraggableState`（拖动状态不能几处共用同一个实例），
     * 但**判据必须只有一份**——同方向同位移得到同一结果，这是 S3 立的规矩。
     */
    fun stopDrag(velocityPxPerSec: Float) {
        val dy = dragDy
        dragDy = 0f
        // Compose 的 VelocityTracker 口径与 Web 版一致（100ms 窗口），单位 px/s；
        // 除以 1000 变成 px/ms，并翻转方向口径（判据里向上为正）。
        settle(SheetMath.resolveDrag(snap, dy, -velocityPxPerSec / 1000f, hs[snap] + dy, hs))
    }

    /** 某一块区域能竖拖：拖动只跟手（记进 dragDy），松手才判档。 */
    @Composable
    fun dragArea(): Modifier = Modifier.draggable(
        orientation = Orientation.Vertical,
        state = rememberDraggableState { delta ->
            // Compose 的 delta 向下为正；判据里向上为正，所以取负
            dragDy += -delta
        },
        onDragStopped = { v -> stopDrag(v) },
    )

    /**
     * 内容区与抽屉之间的桥。
     *
     * 为什么要 `onPostScroll` 而不是 `onPreScroll`：**子列表先滚，滚不动才有剩余**。
     * 用 pre 会连「列表还能滚」的那一段也抢过来，表现为「想翻列表结果抽屉在动」。
     *
     * 为什么松手判据仍然只有一条：抓握条、标题行、内容区三个入口全部走
     * [SheetMath.resolveDrag]——同方向同位移必须得到同一个结果，这是 S3 就定下的纪律。
     *
     * 为什么抽屉里的列表都关掉了 overscroll（`overscrollEffect = null`）：
     * 拉伸回弹会把「列表滚到头之后剩下的那一段」**在列表内部就吃掉**，
     * 于是这里只能看到一个 `available = 0` 的回调——「滚到头」和「滚不动」
     * 变得无法区分。关掉之后 `available` 才是真的「谁都没要的位移」，
     * 下面这两条判据才有确定的含义。
     */
    /**
     * 抽屉里的三屏标签行（S23 从 DetailBody 搬上来）。
     *
     * 搬家的理由是折叠：它要和操作条一起按滚动比例收起，两栏必须在同一个可裁剪容器里。
     *
     * 触感挂在 `LaunchedEffect(tabState.value)` 上而不是点击回调里：
     * 这样**点击标签、在标签行横滑、在内容区横滑**三条路都只有一处触发，
     * 不会出现「点有震动、滑没震动」这种一半的反馈。
     */
    @Composable
    fun sheetTabs() {
        val v = LocalView.current
        var last by remember { mutableStateOf(tab.value) }
        LaunchedEffect(tab.value) {
            if (tab.value != last) {
                last = tab.value
                Haptics.segmentTick(v)
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                // 横滑归自己，竖拖交给抽屉（S19 定的分工）
                .swipeTabs(tab, SHEET_TABS.size)
                .then(dragArea())
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SHEET_TABS.forEachIndexed { i, label ->
                val on = tab.value == i
                // 选中过渡：颜色渐变 + 轻微放大。标签从 A 跳到 B 时，中间态能让人
                // 看清「是同一个控件换了选中项」，而不是「两段文字各闪了一下」。
                val sel by animateFloatAsState(
                    targetValue = if (on) 1f else 0f,
                    animationSpec = tween(Motion.BASE, easing = Motion.EASE),
                    label = "tabSel",
                )
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                    color = lerp(
                        MaterialTheme.colorScheme.onSurfaceVariant,
                        MaterialTheme.colorScheme.primary,
                        sel,
                    ),
                    // clickable **在 padding 之前**：内边距要算进命中区域（14sp 的字只有十几像素宽）
                    modifier = Modifier
                        .graphicsLayer {
                            scaleX = 0.96f + 0.04f * sel
                            scaleY = 0.96f + 0.04f * sel
                        }
                        .clickable { tab.value = i }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
        }
    }

    val contentNested = remember(hs, snap) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                // 手指往回（上推）且抽屉已经被拉下来过：**先抵消这次下拉**，别再让列表跟着滚。
                // 第一版是「清零 + 弹回原档」，于是每帧都可能触发一次回弹动画——
                // 这就是用户说的「滑一段抽屉又往上弹一截，非常割裂」。
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                if (available.y < 0f && dragDy != 0f) {
                    val back = minOf(-available.y, -dragDy) // 两个都是正数：可抵消量
                    dragDy += back
                    return Offset(0f, -back) // 消费掉，列表不动
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero

                // Edge 式跟手收起（S23）：**只认 consumed**，也就是「列表自己真的滚了」。
                // available 是列表吃不下、要交给抽屉的那部分，那是改高度，不是滚动。
                //
                // 映射：手指往上滑过的像素 = 两栏收起的像素，除以自然高度就是比例。
                // consumed.y < 0（内容上移）→ 比例增大；> 0 → 比例减小。中间态是真的中间态。
                if (consumed.y != 0f && headerBasePx > 0f) {
                    headerCollapse = (headerCollapse - consumed.y / headerBasePx).coerceIn(0f, 1f)
                }
                // **只认 available**。`available` 的语义是「子列表吃剩下的位移」，
                // 它本身已经减过 consumed 了。
                //
                // 第一版写成 `available.y - consumed.y`，把上滑读成了下拉：
                // 上滑时列表把位移全吃掉，回调里是 consumed=-31 / available=0，
                // 相减得到 +31 —— 于是每帧把抽屉往下压 31px。
                // 真机症状就是用户报的那条：关系列表滚到底再往上滑，抽屉矮下去，
                // 松手时按「下探深度」判成收起。实测日志（CONDENSE_G 探针）：
                //   post consumed=-31.25 avail=0.0 → left=+31.25 dur=0.0
                if (available.y <= 0f) return Offset.Zero
                dragDy -= available.y
                // 不夹到「不能比 peek 更低」：允许拉过头，由松手判据决定收不收（拖动中不提前消失）
                return Offset(0f, available.y) // 吞掉，不留下第二份回弹
            }

            /**
             * 松手吸附（S23）：滑到一半松手，两栏不能停在半截——那看着像卡住了。
             * 过半 → 收；不过半 → 露。140ms 走完，比之前的 160ms 略快：
             * 跟手位移已经把「方向」说清楚了，收尾快一点才不像在等着动画播完。
             */
            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                val target = if (headerCollapse > 0.5f) 1f else 0f
                if (headerCollapse != target) {
                    animate(headerCollapse, target, animationSpec = tween(140)) { v, _ ->
                        headerCollapse = v
                    }
                }
                return Velocity.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (dragDy == 0f) return Velocity.Zero
                val dy = dragDy
                // 内容区的行程比把手长：这里十次里有八次是想滚列表（见 SheetMath.CONTENT_*）
                settle(
                    SheetMath.resolveDrag(
                        snap, dy, -available.y / 1000f, shownHeight(), hs,
                        stepBase = SheetMath.CONTENT_STEP_BASE,
                        closeBase = SheetMath.CONTENT_CLOSE_BASE,
                    ),
                )
                return available // 惯性也吞掉：这一次手势已经用于抽屉
            }
        }
    }

    // 进场位移的行程：抽屉自身高度之外再加 24dp，保证起点**完全**在屏幕外
    val travelPx = hs[snap] + 24f * density
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height((shownHeight() / density).dp)
            .slideUpFrom({ enter.value }, { travelPx }),
        shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 3.dp,
        shadowElevation = 12.dp,
    ) {
        Column(Modifier.fillMaxSize()) {
            // ── 抓握条：唯一稳定可拖的区域（拖动期间只跟手，不判档）──
            //
            // 拖动时横向拉长 + 加深（S28）。为什么值得单独做：抽屉的「跟手」体现在
            // **高度**上，而手指正好压在把手上，高度变化被自己的手指挡住了。
            // 把手自己变形，才是这块区域内唯一看得见的反馈。
            val grab = (abs(dragDy) / density / 6f).coerceIn(0f, 16f)
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(28.dp)
                    .then(dragArea()),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .width((38f + grab).dp)
                        .height(4.dp)
                        .background(
                            MaterialTheme.colorScheme.onSurfaceVariant
                                .copy(alpha = 0.35f + 0.25f * (grab / 16f)),
                            CircleShape,
                        ),
                )
            }

            // ── 标题行：也可以拖（单行头拖动，与抓握条同一条判据）──
            Row(
                Modifier
                    .fillMaxWidth()
                    // 横滑切三屏。和下面那条竖拖共存：谁先过 touch slop 谁赢，
                    // 方向不同的手势不会同时成立（横的走这里，竖的走 draggable）。
                    .swipeTabs(tab, SHEET_TABS.size)
                    .then(dragArea())
                    // 分段进场（S28 加，S29 撤）：位移只有 8dp + 220ms 淡入，
                    // 叠在「抽屉整个弹上来」上面，读起来是「内容在渐变出现」而不是「抽屉弹上来」。
                    // 一块面板就一个动作——要么整块动，要么分块动，不能两个都动。
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 「收起」**不跟手别走**：关闭键在右上角是全系统的惯例，
                // 挪到左上会把标题挤成两行（真机试过）。跟手别的只有下面那条操作条——
                // 那里才是单手高频点击的地方。
                Box(Modifier.size(8.dp).background(nodeStatusColor(node.status), CircleShape))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    // 标题**不省略**（S19）。
                    //
                    // 原来 maxLines=1 + Ellipsis，等于「用户主动点开一个节点想看详情，
                    // 结果连它叫什么都没给全」——而且没有任何展开入口，信息就永久丢了。
                    // 这个库里最长的标题 80 字（「XREAL SDK Render Metrics 的
                    // postPrd/postPrdA（…）」），软换行大概 5 行；其余绝大多数 1–2 行。
                    //
                    // 代价说清楚：抽屉高度是固定的，标题多占的行从内容区扣。peek 档遇上
                    // 极端长标题会显得挤——但那是「少数节点 + 最矮档位」的组合，
                    // 往上拖一档就好了；把名字藏起来才是真损失。
                    // 抽屉标题（S41）：比屏幕标题小一档——标题占三行就把内容挤没了。
                    // 空标题兜底（S47）：抽屉里显示一片空白比图上更糟，那是"点开了却什么都没说"。
                    Text(node.title.ifBlank { "（未命名节点）" }, style = Ty.sheetTitle())
                    Text(
                        "${node.status.label} · ${node.statements.size} 条陈述 · ${relations.size} 条关系",
                        style = Ty.caption(),
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                // 目标规模（S75b）：这枚是**读数 + 批量动作**，不是档位。
                // 显示「3 / 12 条在目标里」，点开只两件事：整个加进来 / 整个移出去。
                //
                // 留着它的理由很实在：「这个概念整体先过一遍」是真实需求，
                // 12 句逐条点 12 下没有意义。批量动作和字段是两件事——
                // 它不存任何状态，只是替用户连点 N 次。
                if (goalId != null) {
                    GoalNodeChip(
                        marked = goalItemIds.size,
                        total = node.statements.size + node.edges.size,
                        onPick = { inGoal ->
                            scope.launch {
                                runCatching { actions.setGoalWeight(node, if (inGoal) 2 else 0) }
                                    .onFailure { }
                            }
                        },
                    )
                    Spacer(Modifier.width(4.dp))
                }
                if (onMore != null) {
                    Box(
                        Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .clickable {
                                Haptics.segmentTick(view)
                                onMore()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        // 三个点用字符而不是图形：它在这个字号下就是三个点，
                        // 画 canvas 反而要调三行位置才对齐
                        Text(
                            "⋯",
                            style = Ty.row(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                }
                // S167：图标代替「收起」二字。抽屉顶上的下箭头是通用符号，
                // 两个字在这里只是一直占着标题的横向空间（长标题会因此多折一行）。
                GlyphPill(
                    glyph = Glyph.CHEVRON_DOWN,
                    desc = "收起",
                    // 走 dismiss（不是 onClose）：收起也要有下滑动画
                    onClick = { dismiss() },
                    tone = PillTone.PRIMARY,
                )
            }

            Spacer(Modifier.height(6.dp))
            HorizontalDivider()
            // 操作条 + 标签行：**一个**可裁剪的容器，按 headerCollapse 连续收起（S23）。
            //
            // 两个细节，缺一个就看着不对：
            //  1) 外层高度按比例缩 → 列表同步变高（只是把内容往左推、空间没还回去，等于没做成）；
            //  2) 内层整体上移相同像素 + clipToBounds → 是「滑出去」，而不是被压扁。
            // 内层用 wrapContentHeight(unbounded = true) 量自己的自然高度，
            // 否则外层一缩，内层被约束跟着缩，量出来的「自然高度」也会缩，比例就乱了。
            val headerHeightMod = if (headerBasePx > 0f) {
                Modifier.height(with(LocalDensity.current) { (headerBasePx * (1f - headerCollapse)).toDp() })
            } else {
                Modifier
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .then(headerHeightMod)
                    .clipToBounds(),
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .wrapContentHeight(unbounded = true)
                        .graphicsLayer {
                            translationY = -headerBasePx * headerCollapse
                            // 跟着淡一点：只裁不淡的话，折叠到一半会留下一条被切开的文字边，
                            // 读起来像界面坏了。
                            // **必须与高度同速**（1 - collapse，不带放大系数）：淡得比高度快，
                            // 剩下的那段就是一条空带——「跟手时出现空白区域」就是这么来的。
                            alpha = (1f - headerCollapse).coerceIn(0f, 1f)
                        }
                        .onSizeChanged { if (headerBasePx <= 0f) headerBasePx = it.height.toFloat() },
                ) {
                    ApproveBar(node, actions, dragArea())
                    sheetTabs()
                    HorizontalDivider()
                }
            }
            // 内容区下拉收起（S10-3）：手指落在陈述区往下拖，也把抽屉收回去，
            // 不必先精确抓到那根 4dp 的把手（真机上基本抓不住）。
            Box(
                Modifier
                    .weight(1f)
                    .nestedScroll(contentNested),
            ) {
                DetailBody(
                    node = node,
                    relations = relations,
                    actions = actions,
                    allNodes = allNodes,
                    tabState = tab,
                    onJumpToNode = onJumpToNode,
                    onShortPage = { if (headerCollapse > 0f) headerCollapse = 0f },
                    // 目标粒度（S75）：逐条标注的入口在陈述页和关系页的行上
                    goalId = goalId,
                    goalItemIds = goalItemIds,
                    onToggleItem = { itemId, next -> actions.setGoalItem(node, itemId, next) },
                    onHandoffToAgent = onHandoffToAgent,
                )
            }
        }
    }
}

/**
 * 认可条（S5）：抽屉里的写操作总入口——认可 + 历史版本。
 *
 * 三条与 Web 端对齐的口径：
 *  1. **重复认可不算错误**。写操作返回 `AlreadyFormal` / `AlreadyYours`，这里给一句
 *     中性提示，不弹红字——用户连点两下不该看到「失败」；
 *  2. **成功提示自动消失，错误提示留着**。成功是「知道了」，错误是「得处理」，
 *     同一个 1.8s 会把错误也一起吞掉（Web 端 v0.9.38 定的同一条规则）；
 *  3. **触感只加强已经发生的事**。成功 CONFIRM、失败 REJECT，且都是「视觉上已经
 *     看到结果之后」的加强——有人关掉触感，信息也不能丢。
 */
@Composable
private fun ApproveBar(
    node: CondenseNode,
    actions: NodeSheetActions,
    /** 抽屉竖拖（S19）：整条操作条也要能下滑收抽屉 */
    dragModifier: Modifier = Modifier,
) {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    // 本地状态：认可成功后立刻显示「正式」，不等快照重新加载。
    // 这不算乐观更新——写操作已经返回成功（文件已落盘），改成正式是事实。
    // key 用 title：换节点时重置，同一个节点重组时保留（否则快照一刷新就闪回「候选」）。
    //
    // `base` 是「上一次看到的磁盘状态」：**磁盘状态变了就以磁盘为准**。
    // 没有这一步的话，改陈述把节点推成「你的」之后，标题行（读快照）说「你的」、
    // 操作条（读本地）还说「正式」——同一屏两个答案，用户不知道该信哪个。
    var base by remember(node.title) { mutableStateOf(node.status) }
    var status by remember(node.title) { mutableStateOf(node.status) }
    LaunchedEffect(node.status) {
        if (node.status != base) {
            base = node.status
            status = node.status
        }
    }
    var busy by remember(node.title) { mutableStateOf(false) }
    var msg by remember(node.title) { mutableStateOf<String?>(null) }
    var isError by remember(node.title) { mutableStateOf(false) }
    // 备份面板：点「历史」才懒加载（每次进抽屉都列目录没必要）
    var backups by remember(node.title) { mutableStateOf<List<Backup>?>(null) }
    var showHistory by remember(node.title) { mutableStateOf(false) }
    var showRename by remember(node.title) { mutableStateOf(false) }
    var renameErr by remember(node.title) { mutableStateOf<String?>(null) }

    // 成功提示自动消失；错误保留
    LaunchedEffect(msg, isError) {
        if (msg != null && !isError) {
            delay(1800)
            msg = null
        }
    }

    fun fire() {
        if (busy) return
        busy = true
        scope.launch {
            try {
                when (val r = actions.approve(node)) {
                    is ApproveOutcome.Approved -> {
                        base = NodeStatus.FORMAL
                        status = NodeStatus.FORMAL
                        Haptics.confirm(view)
                        isError = false
                        msg = if (r.edges > 0) "已认可 · 连 ${r.edges} 条关系一起" else "已认可"
                    }

                    ApproveOutcome.AlreadyFormal -> {
                        base = NodeStatus.FORMAL
                        status = NodeStatus.FORMAL
                        isError = false
                        msg = "已经是「正式」了"
                    }

                    ApproveOutcome.AlreadyYours -> {
                        base = NodeStatus.YOURS
                        status = NodeStatus.YOURS
                        isError = false
                        msg = "这是「你的」，不用再认可"
                    }
                }
            } catch (e: Exception) {
                Haptics.reject(view)
                isError = true
                // 文案带异常类型名：message 为 null 时只显示「失败」等于没报错
                msg = "认可失败：${e.message ?: e.javaClass.simpleName}"
            } finally {
                busy = false
            }
        }
    }

    Column(
        Modifier
            .fillMaxWidth()
            .then(dragModifier)
            .padding(horizontal = 18.dp, vertical = 8.dp),
    ) {
        // 认可条是**操作区**：位置跟手别走。
        //
        // 右手：`● 状态 ————— 引用 历史 改名 [认可]`（主操作在最右）
        // 左手：`[认可] 引用 历史 改名 ————— ● 状态`（主操作在最左）
        //
        // 只换位置，不换语义：按钮组内部始终是「引用 → 历史 → 改名」，
        // 主操作永远贴着拇指那一侧。换手不用重新学（同 Reach.kt 那三条约束）。
        // **标题行与三屏标签不动**——那是阅读与导航，位置本身就是语义（S126b）。
        val hand = LocalHandedness.current
        val nodeQuote = Quotes.node(node)
        val nodeQuoted = QuoteBasket.has(nodeQuote)

        val statusDot: @Composable () -> Unit = {
            Box(Modifier.size(7.dp).background(nodeStatusColor(status), CircleShape))
            Spacer(Modifier.width(8.dp))
            Text(
                status.label,
                style = MaterialTheme.typography.labelMedium,
                color = nodeStatusColor(status),
            )
        }
        val secondary: @Composable () -> Unit = {
            // 引用整个节点（S128）：脑图上长按已经是「看内容」，不再抢那个手势。
            // 引用节点传的是**身份**不是正文：8 条陈述全塞进上下文没必要，让 AI 自己 node.read 更省。
            Text(
                if (nodeQuoted) "已引用" else "引用",
                style = MaterialTheme.typography.labelMedium,
                color = if (nodeQuoted) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .clickable(enabled = !busy) {
                        val now = QuoteBasket.toggle(nodeQuote)
                        Haptics.confirm(view)
                        isError = false
                        msg = if (now) "已引用整个节点 · 去 Agent 说「把它改成…」" else "已取消引用"
                    }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            )
            Text(
                "历史${backups?.let { if (it.isEmpty()) "" else " ${it.size}" } ?: ""}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .clickable(enabled = !busy) {
                        scope.launch {
                            backups = runCatching { actions.listBackups(node) }.getOrDefault(emptyList())
                            showHistory = true
                        }
                    }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            )
            Text(
                "改名",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .clickable(enabled = !busy) {
                        renameErr = null
                        showRename = true
                    }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }
        val primary: @Composable () -> Unit = {
            if (status == NodeStatus.CANDIDATE) {
                Box(
                    Modifier
                        .pillSurface(MaterialTheme.colorScheme.primary)
                        // clickable **在 padding 之前**：内边距算进命中区
                        .clickable(enabled = !busy) { fire() }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text(
                        if (busy) "认可中…" else "认可",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                }
            } else {
                Text(
                    if (status == NodeStatus.YOURS) "你的" else "已认可",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            if (hand.isLeft) {
                primary()
                secondary()
                Spacer(Modifier.weight(1f))
                statusDot()
            } else {
                statusDot()
                Spacer(Modifier.weight(1f))
                secondary()
                primary()
            }
        }
        val m = msg
        if (m != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                m,
                style = Ty.caption(),
                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
        }
    }
    HorizontalDivider()

    if (showRename) {
        RenameDialog(
            current = node.title,
            busy = busy,
            error = renameErr,
            onConfirm = { newName ->
                if (!busy) {
                busy = true
                renameErr = null
                scope.launch {
                    try {
                        val r = actions.rename(node, newName)
                        Haptics.confirm(view)
                        showRename = false
                        actions.onRenamed(newName.trim())
                    } catch (e: Exception) {
                        Haptics.reject(view)
                        // 错误留在对话框里——对话框盖着底部的提示行，写外面等于没提示
                        renameErr = "改名失败：${e.message ?: e.javaClass.simpleName}"
                    } finally {
                        busy = false
                    }
                }
                }
            },
            onDismiss = { showRename = false },
        )
    }

    if (showHistory) {
        HistoryDialog(
            node = node,
            backups = backups.orEmpty(),
            onRestore = { b ->
                busy = true
                scope.launch {
                    try {
                        actions.restore(node, b)
                        Haptics.confirm(view)
                        isError = false
                        msg = "已恢复到 ${prettyStamp(b.stamp)}"
                        showHistory = false
                        backups = runCatching { actions.listBackups(node) }.getOrDefault(emptyList())
                    } catch (e: Exception) {
                        Haptics.reject(view)
                        isError = true
                        msg = "恢复失败：${e.message ?: e.javaClass.simpleName}"
                    } finally {
                        busy = false
                    }
                }
            },
            onDismiss = { showHistory = false },
        )
    }
}

/** `20261029-125000` → `10-29 12:50`。列表里要能一眼看出是什么时候的版本。 */
private fun prettyStamp(stamp: String): String {
    // 容忍同一秒的第二份：`20261029-125000-2`
    val core = stamp.substringBefore('-', "") + "-" + stamp.substringAfter('-').take(6)
    return if (core.length >= 13) {
        "${core.substring(4, 6)}-${core.substring(6, 8)} ${core.substring(9, 11)}:${core.substring(11, 13)}"
    } else {
        stamp
    }
}

/**
 * 改名。
 *
 * 全部动作里最需要「说清楚后果」的一个：它不只改这个节点，还会改掉**全图里指向它
 * 的那些边**（不改就是悬空引用，脑图上那些线会断）。所以对话框里三件事必须讲明：
 * 会级联、旧名进别名、每个被改动的文件都会先备份。
 */
@Composable
private fun RenameDialog(
    current: String,
    busy: Boolean,
    error: String?,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("改名") },
        text = {
            Column(Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    textStyle = TextStyle(fontSize = MaterialTheme.typography.bodyMedium.fontSize),
                    label = { Text("新名字", style = MaterialTheme.typography.labelSmall) },
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    "会级联改掉全图里指向这个名字的边——不改那些线就断了。" +
                        "旧名自动进别名，被改动的每个文件都先留一份备份（能在「历史」里退回去）。",
                    style = Ty.caption(),
                )
                error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        it,
                        style = Ty.caption(),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            val ok = name.trim().isNotEmpty() && name.trim() != current && !busy
            Text(
                if (busy) "改…" else "确认改名",
                style = MaterialTheme.typography.labelLarge,
                color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .clickable(enabled = ok) { onConfirm(name) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        },
    )
}

/**
 * 历史版本。
 *
 * 恢复是**有破坏性**的（覆盖当前内容），所以点一下不执行——先选中，再点「确认恢复」。
 * 恢复前会先把当前版本也备一份（后端做的），所以「恢复错了」还能退回来。
 */
@Composable
private fun HistoryDialog(
    node: CondenseNode,
    backups: List<Backup>,
    onRestore: (Backup) -> Unit,
    onDismiss: () -> Unit,
) {
    var picked by remember { mutableStateOf<Backup?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("历史版本") },
        text = {
            Column {
                if (backups.isEmpty()) {
                    Text(
                        "还没有历史版本。\n\n每次改动（认可、改陈述、恢复）之前都会自动留一份，" +
                            "最多留 5 份。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    Text(
                        "${node.title} · ${backups.size} 份（最新在前）",
                        style = Ty.caption(),
                    )
                    Spacer(Modifier.height(8.dp))
                    backups.forEach { b ->
                        val on = picked?.file == b.file
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .pillSurface(
                                    if (on) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                                    RoundedCornerShape(6.dp),
                                )
                                // clickable 在 padding 之前：内边距算命中区
                                .clickable { picked = if (on) null else b }
                                .padding(horizontal = 8.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                prettyStamp(b.stamp) + if (b.stamp.length > 15) " (2)" else "",
                                style = Ty.row(),
                            )
                            Spacer(Modifier.weight(1f))
                            Text(
                                "${b.size} 字节",
                                style = Ty.caption(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    val p = picked
                    if (p != null) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "恢复会用这一份覆盖当前内容（当前版本也会先备一份，能退回来）。",
                            style = Ty.caption(),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        },
        confirmButton = {
            val p = picked
            if (p != null) {
                Text(
                    "确认恢复",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .clickable { onRestore(p) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            } else {
                Text(
                    "关闭",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clickable { onDismiss() }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        },
    )
}

@Composable
private fun DetailBody(
    node: CondenseNode,
    relations: List<Relation>,
    actions: NodeSheetActions,
    allNodes: List<CondenseNode>,
    /**
     * 当前屏（0 陈述 / 1 关系 / 2 对话）。**由 NodeSheet 持有**：
     * 标题行也要能横滑切屏，而标题行在本函数外面。
     */
    tabState: MutableState<Int>,
    /**
     * 这一页内容短到不能滚时通知上层把两栏放出来（S24）。
     *
     * 没有这条，会卡在一个死角：两栏已经收起 → 手指往下滑想放出来 → 但列表根本不能滚，
     * 没有 consumed，比例永远不动。切到「关系」这种只有一条的页面就必然踩到。
     */
    onShortPage: () -> Unit = {},
    onJumpToNode: (String) -> Unit = {},
    /** 当前目标 id / 在目标里的条目 / 切换归属（S75b）。目标为空时三屏都不显示 chip */
    goalId: String? = null,
    goalItemIds: Set<String> = emptySet(),
    onToggleItem: (suspend (String, Boolean) -> String)? = null,
    onHandoffToAgent: (String) -> Unit = {},
) {
    // 三屏：陈述 / 关系 / 对话。**左右滑**与点标签是同一份状态的两个入口。
    // 抽屉本体是竖向拖的（改高度），横向留给这里，两者不打架。
    val labels = SHEET_TABS
    val tab = tabState.value
    val pager = rememberPagerState(pageCount = { labels.size })
    // 每页自己的滚动状态：用来判断「这一页到底能不能滚」
    val stmtState = androidx.compose.foundation.lazy.rememberLazyListState()
    val edgeState = androidx.compose.foundation.lazy.rememberLazyListState()
    // 切页后等两帧再判断：第一帧 LazyColumn 还没量出内容高度，canScroll 一律是 false
    LaunchedEffect(tab) {
        withFrameNanos { }
        withFrameNanos { }
        val scrollable = when (tab) {
            0 -> stmtState.canScrollForward || stmtState.canScrollBackward
            1 -> edgeState.canScrollForward || edgeState.canScrollBackward
            // 对话页的列表在 ChatPane 里，拿不到状态：按「不长」处理——
            // 宁可多露一次两栏，也不要把用户卡在「滑不出来」的死角里
            else -> false
        }
        if (!scrollable) onShortPage()
    }
    LaunchedEffect(tab) { if (pager.currentPage != tab) pager.animateScrollToPage(tab) }
    // **比的是 tabState.value，不是上面那个 val tab**。
    // val tab 是本次组合的快照值，被 collect 闭包捕获后永远是旧值：
    // 拉开抽屉（tab=0）→ 右滑到关系（tabState=1）→ 再左滑回陈述，
    // 此时 it=0、闭包里的 tab 还是 0，`it != tab` 为假 → 不回写 →
    // 内容已经是陈述，标签却还高亮「关系」。这就是用户报的那个「滑回去不高亮」。
    LaunchedEffect(pager) {
        snapshotFlow { pager.currentPage }.collect { if (it != tabState.value) tabState.value = it }
    }
    Column(Modifier.fillMaxSize()) {
        // 标签行已经搬到 NodeSheet（S23）：它要和操作条**一起**按滚动比例折叠，
        // 两栏在同一个可裁剪的容器里才好算「隐藏了百分之多少」。
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize()) { p ->
            when (p) {
                0 -> StatementList(
                    node, actions.replace, stmtState,
                    goalId = goalId, goalItemIds = goalItemIds, onToggleItem = onToggleItem,
                )
                1 -> EdgeList(
                    node, relations, allNodes, actions, edgeState, onJumpToNode,
                    goalId = goalId, goalItemIds = goalItemIds, onToggleItem = onToggleItem,
                )
                // S168：节点对话与 Agent Tab 同一套引擎——工具、提案确认都一样，
                // 只是作用域默认在这个节点。提案执行完要刷新快照，否则脑图还是旧的。
                else -> ChatPane(
                    node = node,
                    nodes = allNodes,
                    onReload = actions.reload,
                )
            }
        }
    }
}

@Composable
private fun StatementList(
    node: CondenseNode,
    onReplace: suspend (CondenseNode, String, String) -> ReplaceOutcome,
    /** 外部传入：上层要靠它判断这一页能不能滚（见 onShortPage） */
    listState: androidx.compose.foundation.lazy.LazyListState,
    onJumpToNode: (String) -> Unit = {},
    /** 当前目标 id（null = 没选目标，逐条档位 chip 不出现） */
    goalId: String? = null,
    /** 这个节点里在目标中的条目 id */
    goalItemIds: Set<String> = emptySet(),
    /** (条目 id, 是否进目标) → 内核给的人话 */
    onToggleItem: (suspend (String, Boolean) -> String)? = null,
) {
    val fn = node.statementFootnotes
    val view = LocalView.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    // 展开 / 编辑都按**脚注 id**记，不按序号：改完一条，序号会因重排而对不上
    var openId by remember(node.title) { mutableStateOf<String?>(null) }
    var editingId by remember(node.title) { mutableStateOf<String?>(null) }
    var draft by remember(node.title) { mutableStateOf("") }
    var busy by remember(node.title) { mutableStateOf(false) }
    var msg by remember(node.title) { mutableStateOf<String?>(null) }
    var isError by remember(node.title) { mutableStateOf(false) }
    // 改完的条目在快照刷新前先用本地文本显示（写盘已经成功，这是事实不是乐观更新）
    var replaced by remember(node.title) { mutableStateOf<Map<String, String>>(emptyMap()) }
    // 哪条陈述的历史面板开着（按脚注 id）
    var historyId by remember(node.title) { mutableStateOf<String?>(null) }
    // 长按弹出的「引用给 AI / 复制」抽屉（S128）。按脚注 id 记，同 openId 的理由：
    // 改完一条顺序会变，按下标记就会指到隔壁那条
    var quoteId by remember(node.title) { mutableStateOf<String?>(null) }

    LaunchedEffect(msg, isError) {
        if (msg != null && !isError) {
            delay(2200)
            msg = null
        }
    }

    fun save(footnoteId: String) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                when (val r = onReplace(node, footnoteId, draft)) {
                    is ReplaceOutcome.Replaced -> {
                        Haptics.confirm(view)
                        isError = false
                        msg = "改好了 · 旧版（${KIND_LABEL[r.oldKind] ?: "AI"}）进了历史"
                        replaced = replaced + (footnoteId to draft.trim())
                        editingId = null
                    }

                    ReplaceOutcome.AlreadyYours -> {
                        isError = false
                        msg = "和现在这句一样，没有改动"
                        editingId = null
                    }
                }
            } catch (e: Exception) {
                Haptics.reject(view)
                isError = true
                msg = "改失败：${e.message ?: e.javaClass.simpleName}"
            } finally {
                busy = false
            }
        }
    }

    // overscrollEffect = null：拉伸回弹会在列表内部吃掉「滚到头之后剩下的位移」，
    // 抽屉的 nestedScroll 就只能看到 available=0，分不清「滚到头」和「滚不动」。
    // 详见 NodeSheet 里 contentNested 的注释。
    LazyColumn(Modifier.fillMaxSize(), overscrollEffect = null) {
        itemsIndexed(node.statements) { i, st ->
            val f = fn[st.footnoteId]
            val shown = replaced[st.footnoteId] ?: st.text
            val open = openId == st.footnoteId
            val editing = editingId == st.footnoteId
            // 这一条此刻在不在引用篮里（S128）。每帧算一次很便宜，比存一份状态更安全：
            // 篮子在别的页面也会变（Agent 里点「移除」），存状态就会两边不一致
            val selfQuote = Quotes.statement(node, st, i)
            val quoted = QuoteBasket.has(selfQuote)
            Column(
                Modifier
                    .fillMaxWidth()
                    // 长按：**开抽屉**（引用给 AI / 复制原文），不是直接复制（S128）。
                    // 直接复制会把「引用」挤掉，而复制本来就是次要动作。
                    .combinedClickable(
                        enabled = !editing,
                        onClick = {
                            openId = if (open) null else st.footnoteId
                            msg = null
                        },
                        onLongClick = {
                            quoteId = st.footnoteId
                            msg = null
                        },
                    )
                    .padding(horizontal = 18.dp, vertical = 10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${i + 1}",
                        style = Ty.caption(),
                        modifier = Modifier.width(18.dp),
                    )
                    KindBadge(f?.kind)
                    Spacer(Modifier.width(8.dp))
                    // 依据存在时用「question」那行做副标题：它是「这条陈述在回答什么」，
                    // 比 kind·at·by 对人更有意义。
                    Text(
                        f?.text?.lineSequence()?.firstOrNull()?.takeIf { it.isNotBlank() } ?: "",
                        style = Ty.caption(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    // 这一句在不在这次目标里（S75b）：目标已经是条目粒度，
                    // 标注入口就在每一句上。没建目标的人不需要每行多一枚无关的按钮。
                    if (goalId != null) {
                        val inGoal = st.footnoteId in goalItemIds
                        GoalInGoalChip(
                            inGoal = inGoal,
                            onToggle = {
                                val set = onToggleItem
                                if (set != null) {
                                    val id = st.footnoteId
                                    scope.launch {
                                        runCatching { set(id, !inGoal) }
                                            .onSuccess { msg = it; isError = false }
                                            .onFailure { msg = "改目标归属失败：${it.message}"; isError = true }
                                    }
                                }
                            },
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    // 已引用的常驻标记（S128）：不标出来，"引用过"这件事只存在于另一个 Tab
                    if (quoted) {
                        QuoteMark(quoted = true, onToggle = {
                            QuoteBasket.remove(selfQuote.key)
                            isError = false
                            msg = "已取消引用"
                        })
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        if (open) "收起" else "展开",
                        style = Ty.caption(),
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(shown, style = MaterialTheme.typography.bodyMedium)
                val cites = f?.citations?.size ?: 0
                if (cites > 0 && !open) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        "依据 $cites 处 · ${f?.by.orEmpty()}",
                        style = Ty.caption(),
                    )
                }

                // 展开：依据 + 改这条
                if (open && !editing) {
                    f?.citations?.forEach { c ->
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "依据《${c.file}:${c.line}》",
                            style = Ty.caption(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (c.quote.isNotBlank()) {
                            Text(
                                c.quote,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .padding(top = 3.dp)
                                    .fillMaxWidth()
                                    .background(
                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                        RoundedCornerShape(8.dp),
                                    )
                                    .padding(10.dp),
                            )
                        }
                    }
                    if (f?.history?.isNotEmpty() == true) {
                        Spacer(Modifier.height(6.dp))
                        // 只给数字等于「说了有，却不给看」（S69）。这里直接当成入口：
                        // 点开是时间轴，能看到每一代是谁写的、什么时候、依据哪份材料。
                        Row(
                            Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { historyId = st.footnoteId }
                                .padding(vertical = 4.dp, horizontal = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "历史 ${f.history.size} 条（改过 ${f.history.count { it.depth == 0 }} 次）",
                                style = Ty.caption(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "查看",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "改成我的话",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clickable {
                                editingId = st.footnoteId
                                draft = shown
                                msg = null
                            }
                            .padding(vertical = 6.dp, horizontal = 2.dp),
                    )
                }

                // 编辑态
                if (editing) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        modifier = Modifier.fillMaxWidth(),
                        // 一段一句：换行会被 writer 切成两半，后端也会拒
                        singleLine = false,
                        maxLines = 4,
                        textStyle = TextStyle(fontSize = MaterialTheme.typography.bodyMedium.fontSize),
                        placeholder = {
                            Text("用你自己的话说这一条…", style = MaterialTheme.typography.bodySmall)
                        },
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "旧版会自动进历史（含原引文），可退回",
                            style = Ty.caption(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "取消",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .clickable { editingId = null }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                        Box(
                            Modifier
                                .background(
                                    if (draft.isNotBlank() && !busy) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.surfaceVariant,
                                    RoundedCornerShape(999.dp),
                                )
                                .clickable(enabled = draft.isNotBlank() && !busy) { save(st.footnoteId) }
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                        ) {
                            Text(
                                if (busy) "保存中…" else "保存",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (draft.isNotBlank() && !busy) MaterialTheme.colorScheme.onPrimary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        }
        val m = msg
        if (m != null) {
            item {
                Text(
                    m,
                    style = Ty.caption(),
                    color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                )
            }
        }
    }

    // 长按那句陈述弹出的抽屉（S128）。放在 LazyColumn 外面：它是 Dialog，
    // 塞进 item 里会跟着列表滚出屏幕被回收——用户看到的就是"抽屉自己消失了"
    quoteId?.let { qid ->
        val idx = node.statements.indexOfFirst { it.footnoteId == qid }
        if (idx >= 0) {
            val st = node.statements[idx]
            val q = Quotes.statement(node, st, idx)
            val raw = replaced[qid] ?: st.text
            QuoteSheet(
                title = "第 ${idx + 1} 条陈述",
                subtitle = "在《${node.title}》里",
                quoted = QuoteBasket.has(q),
                onToggleQuote = {
                    val now = QuoteBasket.toggle(q)
                    Haptics.confirm(view)
                    isError = false
                    msg = if (now) "已引用 · 去 Agent 说「把它改成…」" else "已取消引用"
                },
                onDismiss = { quoteId = null },
                onCopy = {
                    clipboard.setText(AnnotatedString(raw))
                    Haptics.confirm(view)
                    isError = false
                    msg = "已复制这句陈述"
                },
            )
        }
    }

    // 构建历史（S69）：点「历史 N 条 · 查看」打开。放在 LazyColumn 外面——
    // 它是 Dialog，塞进 item 里会跟着列表一起被回收。
    historyId?.let { id ->
        val st = node.statements.firstOrNull { it.footnoteId == id }
        if (st != null) {
            StatementHistorySheet(
                statement = replaced[id] ?: st.text,
                footnote = fn[id],
                built = node.built,
                onDismiss = { historyId = null },
            )
        }
    }
}

@Composable
internal fun KindBadge(kind: SourceKind?) {
    if (kind == null) return
    val chip = LocalChipColors.current
    // 深色下必须反过来（深底浅字）：浅色的淡底标签糊在深色卡片上就是一块白斑
    val (bg, fg) = when (kind) {
        SourceKind.AI_WRITTEN -> chip.aiWrittenBg to chip.aiWrittenFg
        SourceKind.AI_INFERRED -> chip.inferredBg to chip.inferredFg
        SourceKind.USER -> chip.userBg to chip.userFg
        SourceKind.FUSED -> chip.fusedBg to chip.fusedFg
    }
    Box(
        Modifier.background(bg, RoundedCornerShape(5.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(KIND_LABEL[kind].orEmpty(), style = Ty.caption(), color = fg)
    }
}

/**
 * 关系列表（S5-e）。出边可展开、可改、可删；**入边只读**。
 *
 * 入边只读不是偷懒：入边写在别人的文件里（`X → 我`），在本节点删它等于去改 X 的文件。
 * 让用户「在这里点删除」却报了 X 的错，比不给按钮更糟。所以入边明确标出「在『X』里」。
 */
@Composable
private fun EdgeList(
    node: CondenseNode,
    relations: List<Relation>,
    allNodes: List<CondenseNode>,
    actions: NodeSheetActions,
    /** 外部传入：上层要靠它判断这一页能不能滚（见 onShortPage） */
    listState: androidx.compose.foundation.lazy.LazyListState,
    /** 展开区「跳到那个节点」：脑图中心切过去，不是本页自己改数据。 */
    onJumpToNode: (String) -> Unit = {},
    goalId: String? = null,
    goalItemIds: Set<String> = emptySet(),
    onToggleItem: (suspend (String, Boolean) -> String)? = null,
) {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var openKey by remember(node.title) { mutableStateOf<String?>(null) }
    var editingKey by remember(node.title) { mutableStateOf<String?>(null) }
    // 长按那条关系弹出的引用抽屉（S128）
    var quoteKey by remember(node.title) { mutableStateOf<String?>(null) }
    // S129：哪条关系的改动链开着（按边 note_id）
    var buildChainId by remember(node.title) { mutableStateOf<String?>(null) }
    var draft by remember(node.title) { mutableStateOf("") }
    var draftType by remember(node.title) { mutableStateOf<String?>(null) }
    var busy by remember(node.title) { mutableStateOf(false) }
    var msg by remember(node.title) { mutableStateOf<String?>(null) }
    var isError by remember(node.title) { mutableStateOf(false) }
    var showAdd by remember(node.title) { mutableStateOf(false) }
    // 加关系失败时，错误必须显示**在对话框里**：对话框盖住了列表底部的提示，
    // 用户点了「加到图里」只看到对话框不动，等于「点了没反应」。
    var addErr by remember(node.title) { mutableStateOf<String?>(null) }

    LaunchedEffect(msg, isError) {
        if (msg != null && !isError) {
            delay(2200)
            msg = null
        }
    }

    fun run(okMsg: String, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                block()
                Haptics.confirm(view)
                isError = false
                msg = okMsg
            } catch (e: Exception) {
                Haptics.reject(view)
                isError = true
                msg = "${e.message ?: e.javaClass.simpleName}"
            } finally {
                busy = false
            }
        }
    }

    fun addRelation(to: String, type: String, note: String) {
        if (busy) return
        busy = true
        addErr = null
        scope.launch {
            try {
                actions.addEdge(node, to, type, note)
                Haptics.confirm(view)
                showAdd = false
                isError = false
                msg = "已加：${node.title} → $to"
            } catch (e: Exception) {
                Haptics.reject(view)
                addErr = "加失败：${e.message ?: e.javaClass.simpleName}"
            } finally {
                busy = false
            }
        }
    }

    // 长按那条关系弹出的抽屉（S128）。入边造不出引用（说明写在对面节点里），
    // 所以这里只给「复制」，并把原因写在下拉文案里——不给取消，是因为它本来就没被引用。
    quoteKey?.let { k ->
        val r = relations.firstOrNull { "${it.dir}:${it.noteId ?: it.target}" == k }
        if (r != null) {
            val q = Quotes.edge(node, r)
            QuoteSheet(
                title = r.label,
                subtitle = "${node.title} → ${r.target}",
                quoted = q != null && QuoteBasket.has(q),
                onToggleQuote = {
                    if (q != null) {
                        val now = QuoteBasket.toggle(q)
                        Haptics.confirm(view)
                        isError = false
                        msg = if (now) "已引用这条关系 · 去 Agent 说「把它改成…」" else "已取消引用"
                    }
                },
                onDismiss = { quoteKey = null },
                onCopy = {
                    clipboard.setText(AnnotatedString("${r.label} ${r.target}${if (r.note.isBlank()) "" else "：${r.note}"}"))
                    Haptics.confirm(view)
                    isError = false
                    msg = "已复制这条关系"
                },
            )
        }
    }

    // S129：关系的改动链。放在 LazyColumn 外面，和陈述历史同一个道理（Dialog 会被回收）。
    buildChainId?.let { id ->
        BuildChainSheet(
            node = node,
            targetId = id,
            subtitle = "${node.title} · 关系 $id",
            onDismiss = { buildChainId = null },
        )
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
        if (relations.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("这个节点没有关系", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            // overscrollEffect = null 同 StatementList：把「滚到头剩下的位移」留给抽屉判据
            // 底部留 72dp：浮动按钮会压住最后一行，不给内边距就是「最后一条永远看不全」
            LazyColumn(
                Modifier.weight(1f),
                state = listState,
                overscrollEffect = null,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 72.dp),
            ) {
                itemsIndexed(relations) { _, r ->
                    val key = "${r.dir}:${r.noteId ?: r.target}"
                    val editable = r.dir == "out" && r.noteId != null
                    val open = openKey == key
                    val editing = editingKey == key
                    // 入边没有本地 noteId → 造不出引用（Quotes.edge 返回 null），只保留复制
                    val selfQuote = Quotes.edge(node, r)
                    val quoted = selfQuote != null && QuoteBasket.has(selfQuote)
                    Column(
                        Modifier
                            .fillMaxWidth()
                    // 所有关系都能展开：入边也要能跳到对面那个节点。
                    // **点这一下只展开，不跳转** —— 用户明确要「有个确认的过程」，
                    // 一碰就飞走会把「想看看说明」变成「不知去哪了」。
                    // 长按 = 引用给 AI（S128）；入边没有本地的 noteId，只能复制，见 QuoteSheet 分支。
                    .combinedClickable(
                        enabled = !editing,
                        onClick = {
                            openKey = if (open) null else key
                            msg = null
                        },
                        onLongClick = {
                            quoteKey = key
                            msg = null
                        },
                    )
                            .padding(horizontal = 18.dp, vertical = 10.dp),
                    ) {
                        Row(verticalAlignment = Alignment.Top) {
                            // 关系类型色：与脑图那条连线、图例、复习卡同一个值。
                            // 以前这一行用主题紫，用户在抽屉里认不出脑图上那条蓝线。
                            val rc = relationColor(r.type)
                            Box(
                                Modifier
                                    .padding(top = 5.dp)
                                    .size(7.dp)
                                    .background(rc, CircleShape),
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                r.label,
                                style = Ty.caption(),
                                color = rc,
                                modifier = Modifier.width(52.dp),
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    r.target + if (r.dir == "in") "  ←" else "",
                                    style = Ty.row(),
                                )
                                if (r.note.isNotBlank()) {
                                    Text(
                                        r.note,
                                        style = Ty.caption(),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = if (open) Int.MAX_VALUE else 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                // 入边这里原来还有一句「写在「X」里，去那边改」（S66 去掉）。
                                // 理由：每条入边都挂一句同样的话，一屏里全是这行灰字，
                                // 把真正有用的「关系是什么」淹掉了；而「←」已经说明了方向，
                                // 想过去改点开这颗关系就有「跳到「X」」——该说的话在那一步说。
                            }
                            // 这条关系说明在目标里的档位（S75）。入边的说明写在对面那个节点里，
                            // 标不标它属于「那次学习」的意图，不该在这一侧凭空多一个可点控件。
                            if (goalId != null && editable && r.noteId != null) {
                                val inGoal = r.noteId in goalItemIds
                                GoalInGoalChip(
                                    inGoal = inGoal,
                                    onToggle = {
                                        val set = onToggleItem
                                        if (set != null) {
                                            val id = r.noteId
                                            scope.launch {
                                                runCatching { set(id, !inGoal) }
                                                    .onSuccess { msg = it; isError = false }
                                                    .onFailure { msg = "改目标归属失败：${it.message}"; isError = true }
                                            }
                                        }
                                    },
                                )
                                Spacer(Modifier.width(6.dp))
                            }
                            if (quoted && selfQuote != null) {
                                QuoteMark(quoted = true, onToggle = {
                                    QuoteBasket.remove(selfQuote.key)
                                    isError = false
                                    msg = "已取消引用"
                                })
                                Spacer(Modifier.width(6.dp))
                            }
                            Text(
                                r.status,
                                style = Ty.caption(),
                                color = nodeStatusColor(NodeStatus.parse(r.status)),
                            )
                        }

                        // 展开 = 第一击，只是把详情和操作亮出来，**不跳转**。
                        // 真要过去得再点下面那颗「跳到…」——两次独立的意图，误触代价为零。
                        if (open && !editing) {
                            Spacer(Modifier.height(6.dp))
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .background(
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                    )
                                    .clickable {
                                        Haptics.confirm(view)
                                        onJumpToNode(r.target)
                                    }
                                    .padding(horizontal = 10.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "跳到「${r.target}」",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    "→",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            }
                            // 出边才归本节点管：入边写在别人的文件里，这里不给改不给删
                            if (editable) {
                                Spacer(Modifier.height(2.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        "改说明",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .clickable {
                                                editingKey = key
                                                draft = r.note
                                                draftType = r.type
                                                msg = null
                                            }
                                            .padding(vertical = 6.dp, horizontal = 2.dp),
                                    )
                                    Text(
                                        "改动历史",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .clickable { buildChainId = r.noteId }
                                            .padding(vertical = 6.dp, horizontal = 2.dp),
                                    )
                                    Spacer(Modifier.weight(1f))
                                    Text(
                                        if (busy) "删除中…" else "删掉",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier
                                            .clickable(enabled = !busy) {
                                                val nid = r.noteId ?: return@clickable
                                                run("已删掉这条关系") {
                                                    actions.removeEdge(node, nid)
                                                }
                                            }
                                            .padding(vertical = 6.dp, horizontal = 2.dp),
                                    )
                                }
                            }
                        }

                        // 编辑态：类型 chips + 说明
                        if (editing) {
                            Spacer(Modifier.height(8.dp))
                            EdgeTypeChips(selected = draftType) { draftType = it }
                            Spacer(Modifier.height(6.dp))
                            OutlinedTextField(
                                value = draft,
                                onValueChange = { draft = it },
                                modifier = Modifier.fillMaxWidth(),
                                maxLines = 3,
                                textStyle = TextStyle(fontSize = MaterialTheme.typography.bodyMedium.fontSize),
                                placeholder = {
                                    Text("这两个节点是什么关系…", style = MaterialTheme.typography.bodySmall)
                                },
                            )
                            Spacer(Modifier.height(6.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "改内容是改内容，认可状态不变",
                                    style = Ty.caption(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    "取消",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .clickable { editingKey = null }
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                )
                                Box(
                                    Modifier
                                        .background(
                                            if (draft.isNotBlank() && !busy) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.surfaceVariant,
                                            RoundedCornerShape(999.dp),
                                        )
                                        .clickable(enabled = draft.isNotBlank() && !busy) {
                                            val nid = r.noteId ?: return@clickable
                                            run("改好了") {
                                                actions.editEdge(node, nid, draftType, draft)
                                                editingKey = null
                                            }
                                        }
                                        .padding(horizontal = 14.dp, vertical = 7.dp),
                                ) {
                                    Text(
                                        if (busy) "保存中…" else "保存",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (draft.isNotBlank() && !busy) MaterialTheme.colorScheme.onPrimary
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                }
            }
        }

        }
        // 浮动「加一条关系」（S23）：原来是列表下面独占一行的按钮，白占 ~48dp，
        // 而关系列表本来就不长——一条被它挤掉是实打实的损失。
        // 现在飘在右下，列表内容从它底下穿过（所以给了 72dp 的尾部内边距）。
        Column(
            Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp, bottom = 12.dp),
            horizontalAlignment = Alignment.End,
        ) {
            msg?.let {
                Text(
                    it,
                    style = Ty.caption(),
                    color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .background(
                            MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                            RoundedCornerShape(8.dp),
                        )
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
                Spacer(Modifier.height(8.dp))
            }
            val fabSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
            Box(
                Modifier
                    .pillSurface(MaterialTheme.colorScheme.primary)
                    .pressScale(fabSrc, pressedScale = 0.94f)
                    .clickable(interactionSource = fabSrc, indication = null) {
                        Haptics.segmentTick(view)
                        showAdd = true
                    }
                    .padding(horizontal = 18.dp, vertical = 12.dp),
            ) {
                Text(
                    "＋ 加一条关系",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
            }
        }
    }

    if (showAdd) {
        AddEdgeDialog(
            from = node,
            allNodes = allNodes,
            busy = busy,
            error = addErr,
            onAdd = { to, type, note -> addRelation(to, type, note) },
            onDismiss = {
                showAdd = false
                addErr = null
            },
        )
    }
}

/**
 * 边类型 chips（5 个）。**每个 chip 都带自己的关系色**：选之前也要看得出
 * 选的是哪种关系，而不是五个一模一样的灰色药丸（S48）。
 * 选中态不用实底白字——浅色主题下橙/灰底配白字读不清；改成淡底 + 实色边框。
 */
@Composable
private fun EdgeTypeChips(selected: String?, onPick: (String) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        EDGE_TYPES.forEach { t ->
            val on = t == selected
            val c = relationColor(t)
            val shape = RoundedCornerShape(999.dp)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .background(if (on) c.copy(alpha = 0.20f) else Color.Transparent, shape)
                    .border(1.dp, if (on) c else MaterialTheme.colorScheme.outlineVariant, shape)
                    .clickable { onPick(t) }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Box(Modifier.size(6.dp).background(c, CircleShape))
                Spacer(Modifier.width(5.dp))
                Text(
                    edgeTypeName(t),
                    style = Ty.caption(),
                    color = if (on) c else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 加一条关系：先选目标节点（可搜索），再选类型 + 写说明。
 *
 * 为什么要有搜索：真实语料 500+ 节点，滚列表找不到。搜索是纯字符串包含，
 * 但输入框留空时显示「最近相关的几个」——按与当前节点的度数排序，比字母序有用。
 */
@Composable
private fun AddEdgeDialog(
    from: CondenseNode,
    allNodes: List<CondenseNode>,
    busy: Boolean,
    error: String?,
    onAdd: (to: String, type: String, note: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf<String?>(null) }
    var type by remember { mutableStateOf("Child") }
    var note by remember { mutableStateOf("") }

    val candidates = remember(query, allNodes) {
        val q = query.trim()
        allNodes
            .asSequence()
            .filter { it.title != from.title }
            // 已有出边的目标不重复加（同一条边加两次是噪音）
            .filter { n -> from.edges.none { it.to == n.title } }
            .filter { q.isEmpty() || it.title.contains(q, ignoreCase = true) }
            .take(15)
            .toList()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (picked == null) "连到哪个节点" else "关系类型与说明") },
        text = {
            // **不要写死高度**：键盘弹起时 AlertDialog 会被压缩，固定 420dp 的内容区
            // 会把「加到图里」挤出屏幕——实测点了没反应，因为按钮其实在键盘底下。
            // heightIn(max) 让内容自适应，键盘来了就矮下去，按钮区始终可见。
            Column(Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
                if (picked == null) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        textStyle = TextStyle(fontSize = MaterialTheme.typography.bodyMedium.fontSize),
                        placeholder = { Text("搜节点名…", style = MaterialTheme.typography.bodySmall) },
                    )
                    Spacer(Modifier.height(6.dp))
                    if (candidates.isEmpty()) {
                        Text(
                            "没有匹配的节点（或都已经连过了）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        LazyColumn(Modifier.weight(1f)) {
                            items(candidates, key = { it.title }) { n ->
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            picked = n.title
                                            note = ""
                                        }
                                        .padding(vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        n.title,
                                        style = Ty.row(),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        n.status.label,
                                        style = Ty.caption(),
                                        color = nodeStatusColor(n.status),
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Text(picked!!, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(10.dp))
                    EdgeTypeChips(selected = type) { type = it }
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = note,
                        onValueChange = { note = it },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 3,
                        textStyle = TextStyle(fontSize = MaterialTheme.typography.bodyMedium.fontSize),
                        placeholder = {
                            Text("这两个节点是什么关系（必填，写不出关系说明说明这条边不成立）",
                                style = MaterialTheme.typography.bodySmall)
                        },
                    )
                    error?.let {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            it,
                            style = Ty.caption(),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "新边是「候选」，认可节点时会一起转正",
                        style = Ty.caption(),
                    )
                }
            }
        },
        confirmButton = {
            if (picked == null) {
                Text(
                    "关闭",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clickable { onDismiss() }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            } else {
                Text(
                    if (busy) "加…" else "加到图里",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (note.isNotBlank() && !busy) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .clickable(enabled = note.isNotBlank() && !busy) { onAdd(picked!!, type, note) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        },
    )
}


/**
 * 状态色已收进 `Theme.kt` 的 `nodeStatusColor()`（S48）。
 * 这里曾经有一份 `when`，和脑图、数据页各写各的，导致「候选」在脑图是灰、
 * 在抽屉是紫。删掉第三份来源，以后只有一处能改。
 */

@Suppress("unused")
private fun unusedHeightsGuard(h: SheetHeights) = h.peek



/**
 * 节点的目标规模摘要（S75）。标题行右侧那一枚。
 *
 * 以前它是「这个节点的档位」，能直接改。现在节点档是**派生值**（条目里的最高档），
 * 改不动了——这一枚改成读数（相关 1 / 核心 3 …），点开是四个**批量**动作。
 *
 * 批量动作不是字段：它一次改这个节点下的每一条，改完每行自己的档位都跟着变。
 * 留着它的理由很实在——「这个概念整体先背下来」是真实需求，逐条点 15 下没有意义。
 */
@Composable
private fun GoalNodeChip(
    marked: Int,
    total: Int,
    onPick: (Boolean) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val label = if (marked == 0) "＋目标" else "$marked / $total 条"
    Box {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = if (marked == 0) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(
                    if (marked == 0) MaterialTheme.colorScheme.surfaceVariant
                    else MaterialTheme.colorScheme.primaryContainer,
                )
                .clickable { if (marked == 0) onPick(true) else open = true }
                .padding(horizontal = 10.dp, vertical = 6.dp),
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                enabled = false,
                text = {
                    Text(
                        if (marked == 0) {
                            "这个节点还没有条目进目标（共 $total 条）"
                        } else {
                            "已进目标 $marked / $total 条"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                onClick = {},
            )
            DropdownMenuItem(
                text = { Text("整个节点加进来（$total 条）", style = MaterialTheme.typography.bodySmall) },
                onClick = {
                    open = false
                    onPick(true)
                },
            )
            DropdownMenuItem(
                text = {
                    Text(
                        "整个节点移出目标",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                },
                onClick = {
                    open = false
                    onPick(false)
                },
            )
        }
    }
}
