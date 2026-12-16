package com.qql2.condense.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.TextButton
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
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
import com.qql2.condense.data.markLabel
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
 * 操作条收起/放出的触发距离（dp）。
 *
 * 为什么不是 0：手指一碰列表就有 1~2px 的抖动，0 阈值会让操作条在点击时闪一下。
 * 为什么这么小：用户的判据是「滑到一个像素值就执行」——这是「一滑就有反应」，
 * 不是「滑够三分之一才反应」，所以取一个刚能滤掉抖动、人又察觉不到的距离。
 */
private const val HEADER_SWITCH_DP = 8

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
private fun Modifier.swipeTabs(
    pager: PagerState,
    scope: kotlinx.coroutines.CoroutineScope,
    count: Int,
): Modifier =
    pointerInput(count) {
        val threshold = 40.dp.toPx()
        var total = 0f
        detectHorizontalDragGestures(
            onDragStart = { total = 0f },
            onDragEnd = {
                if (abs(total) > threshold) {
                    // 往左划 = 看下一屏（与 Pager 方向一致）
                    val target = (pager.currentPage + if (total < 0f) 1 else -1)
                        .coerceIn(0, count - 1)
                    scope.launch { pager.animateScrollToPage(target, animationSpec = tween(180)) }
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
    /**
     * 每个节点在目标里的条目 id（标题 → 条目集合）。入边要按**它主人**的目标归属判断（S191），
     * 拿当前节点那一份去查会永远查不到。
     */
    goalItemsByNode: Map<String, Set<String>> = emptyMap(),
    /** 整个节点是否已在目标里（S254：含待展开的 legacy 节点，不能只看条目集合） */
    goalNodeInGoal: Boolean = false,
    /**
     * 每个节点条目的**归属来源状态**（S254：节点 → 条目 id → 状态字符串）。
     * 缺记录 = 未看过；UI 在长按「更多信息」里显示 [markLabel]。
     */
    goalMarksByNode: Map<String, Map<String, String>> = emptyMap(),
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
     * 打开时停在哪一屏（S184）：0 陈述 / 1 关系 / 2 对话。
     * 从 Agent 历史点「节点里的对话」进来时是 2——用户要看的是对话，不是陈述。
     */
    initialTab: Int = 0,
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
    // 规格在组合期读好：`LaunchedEffect` 的块不是 Composable，里面读不到 MaterialTheme。
    // `enter` 驱动的是 slideUpFrom 的 translationY（整块抽屉的位移）→ 空间量，走 spatial 档。
    // 进场用 fast（"弹上来"要脆），退场用 base。
    val enterSpec = Motion.fastSpatial<Float>()
    val exitSpec = Motion.baseSpatial<Float>()
    LaunchedEffect(visible, openProgress) {
        if (openProgress != null) {
            // 跟手阶段：进度就是手指，snapTo 不产生动画
            closing = false
            enter.snapTo(openProgress.coerceIn(0f, 1f))
        } else if (visible) {
            closing = false
            enter.animateTo(1f, enterSpec)
        } else {
            enter.animateTo(0f, exitSpec)
        }
    }

    /**
     * 三屏的唯一真相（2026-12-08 重构，S195）。
     *
     * 以前是**两份状态**：`tabState`（标签/外部入口）与 pager 内部的 `currentPage`，
     * 靠两个 `LaunchedEffect` 互相回写。回写会把对方的动画取消，于是要有
     * `animatingByCode` 这个跨协程布尔锁——而锁本身有可见性竞态：点标签 → 动画刚起
     * → 回写同一帧读到旧锁值 false → 把 tab 写回旧页 → 动画被取消 → 内容到了新页、
     * 标签还停在旧页。跨节点时归位动画和用户点击更容易撞在一起，所以「第一个节点正常、
     * 切到另一个节点就失效」；离开脑图再回来整套状态重建，于是又正常。
     *
     * 现在只有 pager 一份：标签 `selected` 读 `currentPage`，点击/横滑都只是
     * `animateScrollToPage`。没有回写就没有互取消，也不可能再出现「内容切了标签没勾」。
     */
    val pager = rememberPagerState(pageCount = { SHEET_TABS.size })
    // 换节点 / 从历史点「对话」进来：**snap 到该页**，不播动画——
    // 换了一个节点还带着上一屏的过渡，读起来像「新节点从关系页慢慢滑过来」。
    LaunchedEffect(node.title, initialTab) {
        pager.scrollToPage(initialTab.coerceIn(0, SHEET_TABS.size - 1))
    }

    /**
     * 操作条 + 标签行的**收起比例**（S23；S176 改判为「过阈值立即执行」）。
     *
     * 历史两次改判都记在这里，别再改回去：
     *  1. 第一版是「方向触发 + 160ms 动画」（0/1 两态），用户当时否了：「太突兀，我要跟手」；
     *  2. 于是改成把滚动位移映射成比例，**松手再按过半与否吸附**。用户现在又否了这一条：
     *     「手指往上滑到一个像素值，它就执行收回……不要松手触发」。
     *     原因很实在：松手才收 = 手势末尾还要多一段等待，滑到一半停住时两栏卡在半截，
     *     既不是露也不是收。
     *
     * 现在的口径：
     *  - **方向 + 阈值**：上滑累计过 [HEADER_SWITCH_DP] 就收、下滑同样像素就放，全程不等抬手；
     *  - 一旦判定就**立刻播完**（fast spatial 档），不再停在中间态——中间态只存在于动画里；
     *  - 用 [headerTarget] 去重，避免同一个方向每帧重启动画。
     */
    val headerCollapse = remember { Animatable(0f) }
    /** 收起要去的目标（0/1）。判方向时比的是它，不是动画中的瞬时值。 */
    var headerTarget by remember { mutableStateOf(0f) }
    /** 这一程同方向累计滚过多少像素（换方向清零）。 */
    var headerAccum by remember { mutableStateOf(0f) }
    /** 两栏的自然高度（px）。第一次测量前是 0，那时不裁剪，避免闪一下。 */
    var headerBasePx by remember { mutableStateOf(0f) }
    // 抽屉改档时把两栏放出来：换了高度，用户多半要重新看内容结构
    LaunchedEffect(snap) {
        headerTarget = 0f
        headerAccum = 0f
        headerCollapse.snapTo(0f)
    }
    val headerSwitchPx = with(LocalDensity.current) { HEADER_SWITCH_DP.dp.toPx() }
    /**
     * 目标归属的**本地先行**（S189）：点 chip 后立刻生效，不等整库 reload。
     *
     * 放在 NodeSheet 这一层而不是每个列表各存一份：头部那枚「2 / 2 条」读的是同一个集合，
     * 两份状态必然对不上（chip 翻了、计数没变，看起来像只改了一半）。
     * 快照一刷新就以服务端为准清空——那时写盘的改动已经包含在里面了。
     */
    var goalOverride by remember(node.title) { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    LaunchedEffect(goalItemIds) { goalOverride = emptyMap() }
    // 覆盖的 key 是「节点标题\u0000条目 id」：条目的 e-3 这种编号**每个节点各自从 1 数**，
    // 只用 id 做 key 会把 A 节点的覆盖套到 B 节点上（S191）。
    val overridePrefix = node.title + "\u0000"
    val goalIdsNow = remember(goalItemIds, goalOverride, node.title) {
        val added = goalOverride.filter { it.value && it.key.startsWith(overridePrefix) }
            .keys.map { it.removePrefix(overridePrefix) }
        val removed = goalOverride.filter { !it.value && it.key.startsWith(overridePrefix) }
            .keys.map { it.removePrefix(overridePrefix) }
        (goalItemIds + added) - removed.toSet()
    }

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
     * 触感挂在 `LaunchedEffect(pager.currentPage)` 上而不是点击回调里：
     * 这样**点击标签、在标签行横滑、在内容区横滑**三条路都只有一处触发，
     * 不会出现「点有震动、滑没震动」这种一半的反馈。
     */
    @Composable
    fun sheetTabs() {
        val v = LocalView.current
        val page = pager.currentPage
        var last by remember { mutableStateOf(page) }
        LaunchedEffect(page) {
            if (page != last) {
                last = page
                Haptics.segmentTick(v)
            }
        }
        SingleChoiceSegmentedButtonRow(
            Modifier
                .fillMaxWidth()
                // 横滑归自己，竖拖交给抽屉（S19 定的分工）
                .swipeTabs(pager, scope, SHEET_TABS.size)
                .then(dragArea()),
        ) {
            SHEET_TABS.forEachIndexed { i, label ->
                SegmentedButton(
                    selected = page == i,
                    // 点标签只是「滚过去」：状态由 pager 自己产生，
                    // 不再有第二份 tabState 等着和它对齐。
                    onClick = {
                        scope.launch {
                            pager.animateScrollToPage(i, animationSpec = tween(180))
                        }
                    },
                    shape = SegmentedButtonDefaults.itemShape(i, SHEET_TABS.size),
                ) { Text(label, style = MaterialTheme.typography.labelLarge) }
            }
        }
    }

    // 松手吸附的规格在组合期读好：`onPostFling` 是 suspend 回调、不是 Composable，
    // 里面读不到 MaterialTheme。**不加进 remember 的 key**——motionScheme 的弹簧参数
    // 不随主题色变，加进去只会让这个对象每次重组都重建。
    val flingSettleSpec = Motion.fastSpatial<Float>()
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

                // 操作条收起/放出（S176）：**方向 + 阈值，不等抬手**。
                //
                // 手指往上滑（consumed.y < 0）= 想收；往下滑 = 想放。同方向累计到
                // HEADER_SWITCH_DP 就立刻判定，随后由动画把这一程播完——
                // 中间态只存在于 140ms 的动画里，不会再"卡在半截等松手"。
                //
                // 只认 consumed：`available` 是列表吃不下、要交给抽屉改高度的部分，
                // 那是拉抽屉，不是滚动（S23 踩过的坑，注释还留在下面）。
                if (consumed.y != 0f && headerBasePx > 0f) {
                    val up = -consumed.y // >0 = 上滑（收），<0 = 下滑（放）
                    val settled = (up > 0f && headerTarget >= 1f) || (up < 0f && headerTarget <= 0f)
                    if (settled) {
                        // 已经在目标态：这一程不再累计，否则反向第一帧就会被"余量"触发
                        headerAccum = 0f
                    } else {
                        // 换方向就清零：上滑 5dp 再下滑 5dp 不该凑出一次判定
                        if (headerAccum != 0f && (headerAccum > 0f) != (up > 0f)) headerAccum = 0f
                        headerAccum += up
                        val target = when {
                            headerAccum >= headerSwitchPx -> 1f
                            headerAccum <= -headerSwitchPx -> 0f
                            else -> null
                        }
                        if (target != null) {
                            headerAccum = 0f
                            headerTarget = target
                            scope.launch {
                                headerCollapse.animateTo(target, flingSettleSpec)
                            }
                        }
                    }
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
             * 收尾（S23 → S176）。
             *
             * 收起/放出现在由滚动中的阈值判定，**不再在这里按过半与否吸附**：
             * 判完那一刻动画已经在跑，抬手再判一次只会把目标算反
             * （动画走到 0.4 时抬手，过半判据会说"放"，而用户其实想收）。
             */
            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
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
                    .swipeTabs(pager, scope, SHEET_TABS.size)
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
                    // 标题下面原来还有一行「候选 · 6 条陈述 · 0 条关系」。
                    // 用户要求去掉（2026-12-07）：打开抽屉是为了看内容，不是看读数；
                    // 状态点还在标题左边，条数在下面的列表里自然能数出来。
                    Text(node.title.ifBlank { "（未命名节点）" }, style = Ty.sheetTitle())
                }
                // 目标规模（S75b）：这枚是**读数 + 批量动作**，不是档位。
                // 显示「3 / 12 条在目标里」，点开只两件事：整个加进来 / 整个移出去。
                //
                // 留着它的理由很实在：「这个概念整体先过一遍」是真实需求，
                // 12 句逐条点 12 下没有意义。批量动作和字段是两件事——
                // 它不存任何状态，只是替用户连点 N 次。
                if (goalId != null) {
                    GoalNodeChip(
                        marked = goalIdsNow.size,
                        total = node.statements.size + node.edges.size,
                        inGoalNode = goalNodeInGoal || goalIdsNow.isNotEmpty(),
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
                    // S166c 起这里是「更多」，原来画的是 30dp 的 Box + 字符「⋯」。
                    // 换成 M3 IconButton + 标准图标：48dp 命中区、role、状态层由规范给，
                    // 也不再需要 `foundation.clickable`（那是 M2 写法，本分支已全清）。
                    IconButton(onClick = {
                        Haptics.segmentTick(view)
                        onMore()
                    }) {
                        Icon(
                            Icons.Default.MoreVert,
                            contentDescription = "更多",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                }
                // S167：图标代替「收起」二字。抽屉顶上的下箭头是通用符号，
                // 两个字在这里只是一直占着标题的横向空间（长标题会因此多折一行）。
                IconPill(
                    icon = Icons.Default.KeyboardArrowDown,
                    contentDescription = "收起",
                    // 走 dismiss（不是 onClose）：收起也要有下滑动画
                    onClick = { dismiss() },
                    tone = PillTone.PRIMARY,
                )
            }

            Spacer(Modifier.height(6.dp))
            HorizontalDivider()
            // 操作条 + 标签行：**一个**可裁剪的容器，按 headerCollapse（0..1）收起（S23/S176）。
            //
            // 两个细节，缺一个就看着不对：
            //  1) 外层高度按比例缩 → 列表同步变高（只是把内容往左推、空间没还回去，等于没做成）；
            //  2) 内层整体上移相同像素 + clipToBounds → 是「滑出去」，而不是被压扁。
            // 内层用 wrapContentHeight(unbounded = true) 量自己的自然高度，
            // 否则外层一缩，内层被约束跟着缩，量出来的「自然高度」也会缩，比例就乱了。
            //
            // S176 起这个比例只在动画里出现（0↔1 之间），滚动中不再按像素跟手。
            val headerHeightMod = if (headerBasePx > 0f) {
                Modifier.height(
                    with(LocalDensity.current) {
                        (headerBasePx * (1f - headerCollapse.value)).toDp()
                    },
                )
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
                            translationY = -headerBasePx * headerCollapse.value
                            // 跟着淡一点：只裁不淡的话，折叠到一半会留下一条被切开的文字边，
                            // 读起来像界面坏了。
                            // **必须与高度同速**（1 - collapse，不带放大系数）：淡得比高度快，
                            // 剩下的那段就是一条空带——「跟手时出现空白区域」就是这么来的。
                            alpha = (1f - headerCollapse.value).coerceIn(0f, 1f)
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
                    pager = pager,
                    goalItemIds = goalIdsNow,
                    goalItemsByNode = goalItemsByNode,
                    goalMarksByNode = goalMarksByNode,
                    goalOverride = goalOverride,
                    onOptimisticGoal = { id, v -> goalOverride = goalOverride + (id to v) },
                    onJumpToNode = onJumpToNode,
                    onShortPage = {
                        // 这一屏根本滚不动（内容比一屏短）：操作条不该停在收起的位置，
                        // 否则用户没有任何办法把它弄回来。
                        if (headerTarget != 0f) {
                            headerTarget = 0f
                            headerAccum = 0f
                            scope.launch { headerCollapse.animateTo(0f, flingSettleSpec) }
                        }
                    },
                    // 目标粒度（S75）：逐条标注的入口在陈述页和关系页的行上
                    goalId = goalId,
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
 *
 * ## 提示为什么走全局 snackbar，不再内联一行（S174）
 *
 * 这条操作条在抽屉的**可折叠头块**里，而头块的高度会参与收起比例的计算
 * （见 NodeSheet 里的 `headerBasePx`）。原来提示是 Column 里多出来的一行 Text：
 * 它一出现，头块的自然高度变高、内容区被压一下；1.8 秒后消失又弹回去——
 * 用户看到的是「点认可，整页抖一下」。
 *
 * 改成 [UndoController] 的 snackbar：浮在页面之上、不占布局，成功 4 秒自己走，
 * 错误留着直到用户关掉（对应上面第 2 条，语义没变）。
 *
 * ## 这一条只留「认可」（S175）
 *
 * 原来这里有四枚文字按钮（引用 / 历史 / 改名 / 认可）。引用与改名都是**低频**动作，
 * 却一直在最显眼的一行占位——按 M3 的规矩，屏幕上只该有一个主操作，其余收进溢出菜单。
 * 两枚搬去标题行的「⋯」（`NodeActionSheet`），这里剩 `历史 + 认可`：
 * 历史贴着认可，是因为「改坏了要回滚」就发生在认可这条路附近。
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
    val undo = LocalUndo.current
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
    // 备份面板：点「历史」才懒加载（每次进抽屉都列目录没必要）
    var backups by remember(node.title) { mutableStateOf<List<Backup>?>(null) }
    var showHistory by remember(node.title) { mutableStateOf(false) }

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
                        undo.notify(
                            if (r.edges > 0) "已认可 · 连 ${r.edges} 条关系一起" else "已认可",
                        )
                    }

                    ApproveOutcome.AlreadyFormal -> {
                        base = NodeStatus.FORMAL
                        status = NodeStatus.FORMAL
                        undo.notify("已经是「正式」了")
                    }

                    ApproveOutcome.AlreadyYours -> {
                        base = NodeStatus.YOURS
                        status = NodeStatus.YOURS
                        undo.notify("这是「你的」，不用再认可")
                    }
                }
            } catch (e: Exception) {
                Haptics.reject(view)
                // 文案带异常类型名：message 为 null 时只显示「失败」等于没报错
                undo.notifyPersistent("认可失败：${e.message ?: e.javaClass.simpleName}")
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
        // 右手：`● 状态 ————— 历史 [认可]`（主操作在最右）
        // 左手：`[认可] 历史 ————— ● 状态`（主操作在最左）
        //
        // 只换位置，不换语义：主操作永远贴着拇指那一侧。换手不用重新学
        // （同 Reach.kt 那三条约束）。**标题行与三屏标签不动**——那是阅读与导航，
        // 位置本身就是语义（S126b）。
        //
        // S175：引用与改名搬去标题行「⋯」后，这里只剩一枚文字按钮（历史）。
        val hand = LocalHandedness.current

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
            TextButton(
                onClick = {
                    scope.launch {
                        backups = runCatching { actions.listBackups(node) }.getOrDefault(emptyList())
                        showHistory = true
                    }
                },
                enabled = !busy,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            ) {
                Text(
                    "历史${backups?.let { if (it.isEmpty()) "" else " ${it.size}" } ?: ""}",
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
        val primary: @Composable () -> Unit = {
            if (status == NodeStatus.CANDIDATE) {
                ActionPill(
                    text = if (busy) "认可中…" else "认可",
                    onClick = { fire() },
                    tone = PillTone.PRIMARY,
                    enabled = !busy,
                )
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
        // 提示不再画在这里（S174）：这一块的高度参与抽屉折叠，插一行会把整页压一下。
        // 反馈统一走 undo.notify / notifyPersistent，见本函数 KDoc。
    }
    HorizontalDivider()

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
                        undo.notify("已恢复到 ${prettyStamp(b.stamp)}")
                        showHistory = false
                        backups = runCatching { actions.listBackups(node) }.getOrDefault(emptyList())
                    } catch (e: Exception) {
                        Haptics.reject(view)
                        undo.notifyPersistent("恢复失败：${e.message ?: e.javaClass.simpleName}")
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
internal fun RenameDialog(
    current: String,
    busy: Boolean,
    error: String?,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(current) }
    // 带输入框：走 ImeSafeAlertDialog（S165），键盘弹起时输入框和「确认改名」都在键盘上方
    ImeSafeAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("改名", style = MaterialTheme.typography.headlineSmall) },
        confirmButton = {
            val ok = name.trim().isNotEmpty() && name.trim() != current && !busy
            TextButton(onClick = { onConfirm(name) }, enabled = ok) {
                Text(if (busy) "改…" else "确认改名")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    ) {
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
                "全图指向旧名的边会一起改；旧名进别名，改动前先备份。",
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
    }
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
                    Text("还没有历史版本", style = MaterialTheme.typography.bodySmall)
                } else {
                    Spacer(Modifier.height(4.dp))
                    backups.forEach { b ->
                        val on = picked?.file == b.file
                        ListItem(
                            selected = on,
                            onClick = { picked = if (on) null else b },
                            trailingContent = {
                                Text(
                                    "${b.size} 字节",
                                    style = Ty.caption(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            colors = ListItemDefaults.colors(
                                containerColor = if (on) MaterialTheme.colorScheme.primaryContainer
                                else Color.Transparent,
                            ),
                            modifier = Modifier.clip(Rd.inner),
                        ) {
                            Text(prettyStamp(b.stamp) + if (b.stamp.length > 15) " (2)" else "", style = Ty.row())
                        }
                    }
                    val p = picked
                    if (p != null) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "会覆盖当前内容（当前版本先备份）",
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
                TextButton(
                    onClick = { onRestore(p) },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) { Text("确认恢复") }
            } else {
                TextButton(onClick = onDismiss) { Text("关闭") }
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
     * 三屏的翻页状态。**由 NodeSheet 持有并传进来**（2026-12-08，S195）：
     * 标签行在 NodeSheet 层，要读同一份 `currentPage` 才可能永远与内容一致。
     * 这里不再自己 `rememberPagerState`——两份状态就是所有「标签没勾上」的来源。
     */
    pager: PagerState,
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
    goalItemsByNode: Map<String, Set<String>> = emptyMap(),
    /** S254：节点 → 条目 id → 归属来源状态（长按「更多信息」显示） */
    goalMarksByNode: Map<String, Map<String, String>> = emptyMap(),
    /** 本地先行覆盖（key = 节点标题\u0000条目 id），入边要按 owner 查（S191） */
    goalOverride: Map<String, Boolean> = emptyMap(),
    /** 本地先行：点 chip 时先翻 UI，再写盘（S189） */
    onOptimisticGoal: (String, Boolean) -> Unit = { _, _ -> },
    onToggleItem: (suspend (String, Boolean) -> String)? = null,
    onHandoffToAgent: (String) -> Unit = {},
) {
    // 三屏：陈述 / 关系 / 对话。**左右滑**与点标签都只是滚 pager。
    // 抽屉本体是竖向拖的（改高度），横向留给这里，两者不打架。
    val labels = SHEET_TABS
    val tab = pager.currentPage
    // 隐式提及索引（S202）：整库节点只建一次。三屏都能用，但只有陈述与关系两屏会读它。
    val mentions = remember(allNodes) {
        if (allNodes.isEmpty()) null else com.qql2.condense.data.Mentions.build(allNodes)
    }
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
    // 切页时长（S188）：默认弹簧跨两页要 600~900ms，看着像标签慢半拍。
    // 只压过渡时长，不动视觉；三页提前组合，滚动时不再付首次组合成本。
    // **S195 起这里没有任何回写逻辑**：标签读的就是 pager.currentPage，
    // 谁滚谁就是真相，不存在「两份状态谁先谁后」的问题。
    Column(Modifier.fillMaxSize()) {
        // 标签行已经搬到 NodeSheet（S23）：它要和操作条**一起**按滚动比例折叠，
        // 两栏在同一个可裁剪的容器里才好算「隐藏了百分之多少」。
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxSize(),
            // 三页都常驻组合：切页只剩滚动，不再在动画途中做第一次组合（S188）。
            beyondViewportPageCount = labels.size,
        ) { p ->
            when (p) {
                0 -> StatementList(
                    node, actions.replace, stmtState,
                    // 陈述正文里的隐式提及要能跳（S202）：这个回调原来没传给陈述页，
                    // 只有关系页的「跳到…」在用
                    onJumpToNode = onJumpToNode,
                    mentions = mentions,
                    goalId = goalId, goalItemIds = goalItemIds,
                    goalMarks = goalMarksByNode[node.title].orEmpty(),
                    onToggleItem = onToggleItem, onOptimisticGoal = onOptimisticGoal,
                )
                1 -> EdgeList(
                    node, relations, allNodes, actions, edgeState, onJumpToNode,
                    mentions = mentions,
                    goalId = goalId, goalItemIds = goalItemIds,
                    goalItemsByNode = goalItemsByNode,
                    goalMarksByNode = goalMarksByNode,
                    goalOverride = goalOverride,
                    onToggleItem = onToggleItem, onOptimisticGoal = onOptimisticGoal,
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
    /** 隐式提及索引（S202）。null = 不渲染链接，正文原样显示 */
    mentions: com.qql2.condense.data.Mentions.Index? = null,
    /** 当前目标 id（null = 没选目标，逐条档位 chip 不出现） */
    goalId: String? = null,
    /** 这个节点里在目标中的条目 id */
    goalItemIds: Set<String> = emptySet(),
    /** S254：这个节点条目的归属来源状态（条目 id → 状态；缺记录 = 未看过） */
    goalMarks: Map<String, String> = emptyMap(),
    /** (条目 id, 是否进目标) → 内核给的人话 */
    onToggleItem: (suspend (String, Boolean) -> String)? = null,
    /** 本地先行：点 chip 时先翻 UI，再写盘（S189） */
    onOptimisticGoal: (String, Boolean) -> Unit = { _, _ -> },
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
    LazyColumn(
        Modifier.fillMaxSize(),
        overscrollEffect = null,
        // 与关系页一致（S190）：展开多一行操作时，最后那行会落到导航栏底下点不到
        contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 72.dp),
    ) {
        itemsIndexed(node.statements) { i, st ->
            val f = fn[st.footnoteId]
            val shown = replaced[st.footnoteId] ?: st.text
            val open = openId == st.footnoteId
            val editing = editingId == st.footnoteId
            // 这一条此刻在不在引用篮里（S128）。每帧算一次很便宜，比存一份状态更安全：
            // 篮子在别的页面也会变（Agent 里点「移除」），存状态就会两边不一致
            val selfQuote = Quotes.statement(node, st, i)
            val quoted = QuoteBasket.has(selfQuote)
            // S254 样式区分：在目标里的条目铺 secondaryContainer 容器色（M3 tonal 层级），
            // 目标外用透明（页面本色）。不只靠一行字说明——扫一眼整列就能看出哪些在目标内。
            val inGoalRow = st.footnoteId in goalItemIds
            Surface(
                color = if (inGoalRow) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                shape = Rd.inner,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            ) {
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
                    .padding(horizontal = 10.dp, vertical = 10.dp),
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
                    // 已引用的常驻标记（S128）：不标出来，"引用过"这件事只存在于另一个 Tab
                    if (quoted) {
                        QuoteMark(quoted = true, onToggle = {
                            QuoteBasket.remove(selfQuote.key)
                            isError = false
                            msg = "已取消引用"
                        })
                        Spacer(Modifier.width(6.dp))
                    }
                    // 在目标内：M3 标准勾图标 + 容器色，与目标外一眼分得开
                    if (inGoalRow) {
                        Icon(
                            Icons.Default.CheckCircle,
                            contentDescription = "在目标内",
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        if (open) "收起" else "展开",
                        style = Ty.caption(),
                    )
                }
                Spacer(Modifier.height(4.dp))
                // 正文里的节点名/别名可点（S202）：不建边，只跳转
                MentionText(
                    text = shown,
                    mentions = mentions,
                    selfTitle = node.title,
                    onOpenNode = onJumpToNode,
                    style = MaterialTheme.typography.bodyMedium,
                )
                val cites = f?.citations?.size ?: 0
                // 「依据 N 处 · 来源」只在**展开后**显示（S175）。
                // 收起时它是每条陈述下面一行灰字：每条都挂一句，一屏十几行副标题，
                // 把真正的陈述挤成背景。依据是「要核对时才看」的信息，展开时它才该出现。
                if (cites > 0 && open) {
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
                        // 只给数字等于「说了有，却不给看」（S69）。这里直接当成入口：
                        // 点开是时间轴，能看到每一代是谁写的、什么时候、依据哪份材料。
                        TextButton(
                            onClick = { historyId = st.footnoteId },
                            contentPadding = ButtonDefaults.TextButtonContentPadding,
                        ) {
                            Text(
                                "历史 ${f.history.size} 条 · 查看",
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    // 两个动作并排一行（S190）：竖着排会多占一行，展开后最后一行
                    // 正好落到导航栏底下——看得见、点不到。
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // 长按/「更多信息」打开同一个抽屉：长按在某些机型上会被手势吞掉，
                        // 展开后给一个显式入口，归属来源状态（AI 判定 / 你手动改过）才看得到。
                        TextButton(
                            onClick = {
                                quoteId = st.footnoteId
                                msg = null
                            },
                            contentPadding = ButtonDefaults.TextButtonContentPadding,
                        ) { Text("更多信息", style = MaterialTheme.typography.labelMedium) }
                        TextButton(
                            onClick = {
                                editingId = st.footnoteId
                                draft = shown
                                msg = null
                            },
                            contentPadding = ButtonDefaults.TextButtonContentPadding,
                        ) { Text("改成我的话", style = MaterialTheme.typography.labelMedium) }
                        // 目标归属（S190）：从行头挪进来。行头那枚 chip 每行占一格、
                        // 把正文挤短；"这条算不算这次学习"是一次判断，不是随手切换的状态。
                        if (goalId != null && onToggleItem != null) {
                            val id = st.footnoteId
                            val inGoal = id in goalItemIds
                            TextButton(
                                onClick = {
                                    val set = onToggleItem
                                    val next = !inGoal
                                    onOptimisticGoal("${node.title}\u0000$id", next)
                                    scope.launch {
                                        runCatching { set(id, next) }
                                            .onSuccess { msg = it; isError = false }
                                            .onFailure {
                                                onOptimisticGoal("${node.title}\u0000$id", !next)
                                                msg = "改目标归属失败：${it.message}"; isError = true
                                            }
                                    }
                                },
                                contentPadding = ButtonDefaults.TextButtonContentPadding,
                            ) {
                                Text(
                                    if (inGoal) "移出这次目标" else "加入这次目标",
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }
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
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { editingId = null }) {
                            Text("取消", style = MaterialTheme.typography.labelMedium)
                        }
                        ActionPill(
                            text = if (busy) "保存中…" else "保存",
                            onClick = { save(st.footnoteId) },
                            tone = PillTone.PRIMARY,
                            enabled = draft.isNotBlank() && !busy,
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
                // S254：「更多信息」里显示这条陈述对当前目标的归属来源状态
                extra = {
                    MarkStateRow(
                        mark = goalMarks[qid],
                        inGoal = qid in goalItemIds,
                    )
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

/**
 * S254：长按「更多信息」里的**目标归属来源状态**。
 *
 * 状态五档（含缺省「还没判定过」）全部由 [markLabel] 转一句人话：
 * AI 没判过/用户没动过、AI 判加入、AI 判排除、AI 排过但用户手动加回、用户手动加入/移出。
 * 用户看到的不只是「在不在」，还有「这条是谁定下来的」——以后 AI 补目标时也照这个去重。
 */
@Composable
private fun MarkStateRow(mark: String?, inGoal: Boolean) {
    ListItem(
        headlineContent = {
            Text(
                "目标归属 · ${if (inGoal) "在目标内" else "在目标外"}",
                style = Ty.caption(),
            )
        },
        supportingContent = {
            Text(
                markLabel(mark),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.padding(horizontal = 8.dp),
    )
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
    /** 隐式提及索引（S202）：关系说明里的节点名也可点，与陈述页同一套规则 */
    mentions: com.qql2.condense.data.Mentions.Index? = null,
    goalId: String? = null,
    goalItemIds: Set<String> = emptySet(),
    goalItemsByNode: Map<String, Set<String>> = emptyMap(),
    /** S254：各节点条目的归属来源状态（长按「更多信息」显示） */
    goalMarksByNode: Map<String, Map<String, String>> = emptyMap(),
    goalOverride: Map<String, Boolean> = emptyMap(),
    onToggleItem: (suspend (String, Boolean) -> String)? = null,
    onOptimisticGoal: (String, Boolean) -> Unit = { _, _ -> },
) {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var openKey by remember(node.title) { mutableStateOf<String?>(null) }
    var editingKey by remember(node.title) { mutableStateOf<String?>(null) }
    // 长按那条关系弹出的引用抽屉（S128）
    var quoteKey by remember(node.title) { mutableStateOf<String?>(null) }
    // S129：哪条关系的改动链开着（按边 note_id）
    var buildChain by remember(node.title) { mutableStateOf<Pair<CondenseNode, String>?>(null) }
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
                // S254：「更多信息」里显示这条关系对当前目标的归属来源状态
                extra = {
                    val rid = r.noteId
                    if (rid != null) {
                        val ot = r.ownerTitle.ifEmpty { node.title }
                        val gk = "$ot\u0000$rid"
                        val inG = goalId != null && (
                            goalOverride[gk] ?: (
                                rid in goalItemsByNode[ot].orEmpty() ||
                                    (ot == node.title && rid in goalItemIds)
                                )
                            )
                        MarkStateRow(
                            mark = goalMarksByNode[ot]?.get(rid),
                            inGoal = inG,
                        )
                    }
                },
            )
        }
    }

    // S129：关系的改动链。放在 LazyColumn 外面，和陈述历史同一个道理（Dialog 会被回收）。
    buildChain?.let { (owner, id) ->
        BuildChainSheet(
            node = owner,
            targetId = id,
            subtitle = "${owner.title} · 关系 $id",
            onDismiss = { buildChain = null },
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
                    // 两端一样（S191）：边写在哪个节点里，owner 就是那个节点。
                    // 入边以前整行只读，同一个关系在另一端却能改——方向不同不等于权限不同。
                    val owner = allNodes.firstOrNull { it.title == r.ownerTitle } ?: node
                    val editable = r.noteId != null
                    val open = openKey == key
                    val editing = editingKey == key
                    // 入边没有本地 noteId → 造不出引用（Quotes.edge 返回 null），只保留复制
                    val selfQuote = Quotes.edge(node, r)
                    val quoted = selfQuote != null && QuoteBasket.has(selfQuote)
                    // S254：这条关系在不在目标里 + 归属来源状态。
                    // 入边按 owner 算（边写在对面节点里）；出边也查 owner 的集合，
                    // 同时兼容当前节点的乐观覆盖（goalItemIds）。旧实现只在展开后才算，
                    // 且入边没查 goalOverride 之外的状态 → 按钮经常卡在「加入这次目标」。
                    val rid = r.noteId
                    val bossTitle = owner.title
                    val goalKey = if (rid != null) "$bossTitle\u0000$rid" else null
                    val inGoalRow = goalId != null && rid != null && (
                        goalOverride[goalKey] ?: (
                            rid in goalItemsByNode[bossTitle].orEmpty() ||
                                (bossTitle == node.title && rid in goalItemIds)
                            )
                        )
                    val markState = if (rid != null) goalMarksByNode[bossTitle]?.get(rid) else null
                    Surface(
                        color = if (inGoalRow) MaterialTheme.colorScheme.secondaryContainer
                        else Color.Transparent,
                        shape = Rd.inner,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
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
                            .padding(horizontal = 10.dp, vertical = 10.dp),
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
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        r.target,
                                        style = Ty.row(),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (r.dir == "in") {
                                        Spacer(Modifier.width(4.dp))
                                        // 入边方向标：真图标而不是拼在名字后面的「←」字符——
                                        // 字符跟文件名连成一体，读起来像名字的一部分。
                                        Icon(
                                            Icons.AutoMirrored.Filled.ArrowBack,
                                            contentDescription = "入边：对方指向这里",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }
                                    // 在目标内：M3 标准勾图标 + 行容器色
                                    if (inGoalRow) {
                                        Spacer(Modifier.width(6.dp))
                                        Icon(
                                            Icons.Default.CheckCircle,
                                            contentDescription = "在目标内",
                                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                                if (r.note.isNotBlank()) {
                                    // 关系说明里的隐式提及（S202）：说明是自由文本，
                                    // 和陈述正文一样按标题/别名找可跳的地方
                                    MentionText(
                                        text = r.note,
                                        mentions = mentions,
                                        selfTitle = node.title,
                                        onOpenNode = onJumpToNode,
                                        style = Ty.caption(),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = if (open) Int.MAX_VALUE else 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                // 入边这里原来还有一句「写在「X」里，去那边改」（S66 去掉）。
                                // 理由：每条入边都挂一句同样的话，一屏里全是这行灰字，
                                // 把真正有用的「关系是什么」淹掉了；方向图标已经说明了方向，
                                // 想过去改点开这颗关系就有「跳到「X」」——该说的话在那一步说。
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
                            ListItem(
                                onClick = {
                                    Haptics.confirm(view)
                                    onJumpToNode(r.target)
                                },
                                trailingContent = {
                                    Icon(
                                        Icons.Default.ChevronRight,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    )
                                },
                                colors = ListItemDefaults.colors(
                                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                                    trailingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                ),
                                modifier = Modifier.clip(Rd.inner),
                            ) {
                                Text(
                                    "跳到「${r.target}」",
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            // 两端一致（S191）：入边写在 owner（对面那个节点）的文件里，
                            // 改/删/历史都落到 owner 上——同一个关系在哪一端看都该能改。
                            if (editable) {
                                Spacer(Modifier.height(2.dp))
                                // 第一行：信息 / 编辑类动作 + 删除。按钮一多，六个并排会把
                                // 「加入这次目标」挤成两行、把「删掉」顶出屏幕（真机踩过），
                                // 所以目标归属（在不在这次目标里）单独放第二行。
                                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    // 与陈述行同一个理由：显式「更多信息」入口，打开归属来源状态抽屉。
                                    TextButton(
                                        onClick = {
                                            quoteKey = key
                                            msg = null
                                        },
                                    ) { Text("更多信息", style = MaterialTheme.typography.labelMedium) }
                                    TextButton(
                                        onClick = {
                                            editingKey = key
                                            draft = r.note
                                            draftType = r.type
                                            msg = null
                                        },
                                    ) { Text("改说明", style = MaterialTheme.typography.labelMedium) }
                                    TextButton(onClick = { buildChain = owner to r.noteId!! }) {
                                        Text("改动历史", style = MaterialTheme.typography.labelMedium)
                                    }
                                    Spacer(Modifier.weight(1f))
                                    TextButton(
                                        onClick = {
                                            val nid = r.noteId
                                            if (nid != null) {
                                                run("已删掉这条关系") {
                                                    actions.removeEdge(owner, nid)
                                                }
                                            }
                                        },
                                        enabled = !busy,
                                        colors = ButtonDefaults.textButtonColors(
                                            contentColor = MaterialTheme.colorScheme.error,
                                        ),
                                    ) { Text(if (busy) "删除中…" else "删掉", style = MaterialTheme.typography.labelMedium) }
                                }
                                // 第二行：目标归属（S190/S191）。入边按 **owner** 的目标归属算，
                                // 写盘也写 owner；用当前节点那一份永远查不到。
                                if (goalId != null && r.noteId != null) {
                                    val id = r.noteId
                                    val boss = owner.title
                                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                        // S254：inGoalRow / goalKey 在行头已经统一算好（含乐观覆盖），
                                        // 展开后的按钮与行样式读同一份，避免「样式在目标内、按钮说加入」。
                                        TextButton(
                                            onClick = {
                                                val next = !inGoalRow
                                                onOptimisticGoal(goalKey!!, next)
                                                scope.launch {
                                                    runCatching { actions.setGoalItem(owner, id, next) }
                                                        .onSuccess { msg = it; isError = false }
                                                        .onFailure {
                                                            onOptimisticGoal(goalKey, !next)
                                                            msg = "改目标归属失败：${it.message}"; isError = true
                                                        }
                                                }
                                            },
                                        ) {
                                            Text(
                                                if (inGoalRow) "移出这次目标" else "加入这次目标",
                                                style = MaterialTheme.typography.labelMedium,
                                            )
                                        }
                                    }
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
                                TextButton(onClick = { editingKey = null }) {
                                    Text("取消", style = MaterialTheme.typography.labelMedium)
                                }
                                ActionPill(
                                    text = if (busy) "保存中…" else "保存",
                                    onClick = {
                                        val nid = r.noteId
                                        if (nid != null) {
                                            run("改好了") {
                                                actions.editEdge(owner, nid, draftType, draft)
                                                editingKey = null
                                            }
                                        }
                                    },
                                    tone = PillTone.PRIMARY,
                                    enabled = draft.isNotBlank() && !busy,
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
            ExtendedFloatingActionButton(
                onClick = {
                    Haptics.segmentTick(view)
                    showAdd = true
                },
                interactionSource = fabSrc,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.pressScale(fabSrc, pressedScale = 0.94f),
            ) {
                Icon(Icons.Default.Add, contentDescription = null)
                Spacer(Modifier.width(Sp.xs))
                Text("加一条关系", style = MaterialTheme.typography.labelLarge)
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
    // 五个 chip 一行放不下（M3 的 FilterChip 比手绘胶囊宽）：FlowRow 换行，
    // 不再出现「第五个被裁掉半截」的横向溢出。
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        EDGE_TYPES.forEach { t ->
            val on = t == selected
            val c = relationColor(t)
            FilterChip(
                selected = on,
                onClick = { onPick(t) },
                label = { Text(edgeTypeName(t), style = Ty.caption()) },
                leadingIcon = { Box(Modifier.size(6.dp).background(c, CircleShape)) },
                shape = Rd.pill,
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = Color.Transparent,
                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    iconColor = c,
                    selectedContainerColor = c.copy(alpha = 0.20f),
                    selectedLabelColor = c,
                    selectedLeadingIconColor = c,
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = on,
                    borderColor = MaterialTheme.colorScheme.outlineVariant,
                    selectedBorderColor = c,
                ),
            )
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

    ImeSafeAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (picked == null) "连到哪个节点" else "关系类型与说明",
                style = MaterialTheme.typography.headlineSmall,
            )
        },
        // 内容里有 LazyColumn，自己管滚动（S165）
        scrollable = false,
        confirmButton = {
            if (picked == null) {
                TextButton(onClick = onDismiss) { Text("关闭") }
            } else {
                TextButton(
                    onClick = { onAdd(picked!!, type, note) },
                    enabled = note.isNotBlank() && !busy,
                ) { Text(if (busy) "加…" else "加到图里") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    ) {
        // 键盘弹起时外层（ImeSafeAlertDialog）会按 safeDrawing 收矮，这里的 380dp
        // 只是设计上限；两者取小，所以按钮区永远不会掉到键盘下面。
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
                            ListItem(
                                onClick = {
                                    picked = n.title
                                    note = ""
                                },
                                trailingContent = {
                                    Text(
                                        n.status.label,
                                        style = Ty.caption(),
                                        color = nodeStatusColor(n.status),
                                    )
                                },
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            ) {
                                Text(
                                    n.title,
                                    style = Ty.row(),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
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
                        Text("这两个节点是什么关系",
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

            }
        }
    }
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
    /** S254：整个节点在不在目标里（含待展开 legacy——这时 items 可能是空的） */
    inGoalNode: Boolean = false,
    onPick: (Boolean) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    // 待展开的 legacy 节点：inGoalNode=true 但 marked=0。老实现只看 marked==0 就显示
    // 「+ 目标」且点了只能加——用户根本找不到「移出目标」入口（真机反馈的「一直是加目标按钮」）。
    val anyIn = inGoalNode || marked > 0
    Box {
        SuggestionChip(
            onClick = { if (!anyIn) onPick(true) else open = true },
            label = {
                Text(
                    when {
                        !anyIn -> "目标"
                        marked == 0 -> "在目标"
                        else -> "$marked / $total 条"
                    },
                    style = MaterialTheme.typography.labelMedium,
                )
            },
            icon = {
                if (!anyIn) {
                    Icon(
                        Icons.Default.Add,
                        contentDescription = null,
                        Modifier.size(SuggestionChipDefaults.IconSize),
                    )
                }
            },
            shape = Rd.pill,
            colors = SuggestionChipDefaults.suggestionChipColors(
                containerColor = if (!anyIn) MaterialTheme.colorScheme.surfaceVariant
                else MaterialTheme.colorScheme.primaryContainer,
                labelColor = if (!anyIn) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onPrimaryContainer,
            ),
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                enabled = false,
                text = {
                    Text(
                        if (marked == 0 && inGoalNode) "整个节点在目标里（条目待展开）"
                        else "已进目标 $marked / $total 条",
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
