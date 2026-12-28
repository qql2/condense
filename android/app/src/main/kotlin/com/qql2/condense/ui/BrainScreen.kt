package com.qql2.condense.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Offset.Companion.Zero as _ZeroUnused
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import com.qql2.condense.data.Goal
import androidx.compose.ui.graphics.Brush
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qql2.condense.brain.BrainConst
import com.qql2.condense.brain.BrainEdge
import com.qql2.condense.brain.BrainLayout
import com.qql2.condense.brain.Pt
import com.qql2.condense.brain.ViewLevel
import com.qql2.condense.brain.TextWidth
import com.qql2.condense.brain.NextCandidate
import com.qql2.condense.brain.buildNeighbors
import com.qql2.condense.brain.pickNextCandidate
import com.qql2.condense.brain.CloudSlot
import com.qql2.condense.brain.cloudAnchors
import com.qql2.condense.brain.cloudHit
import com.qql2.condense.brain.cloudSlots
import com.qql2.condense.brain.connectedParts
import com.qql2.condense.brain.expandLayered
import com.qql2.condense.brain.LayerCaps
import com.qql2.condense.brain.Link
import com.qql2.condense.brain.layoutVertical
import com.qql2.condense.brain.maxDepthFor
import com.qql2.condense.brain.edgeLabel
import com.qql2.condense.brain.placeEdgeLabels
import com.qql2.condense.brain.edgeTypeName
import com.qql2.condense.brain.relationsOf
import com.qql2.condense.brain.BrainZoom
import com.qql2.condense.data.BrainLayers
import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.EDGE_TYPES
import com.qql2.condense.data.NodeStatus
import com.qql2.condense.haptic.Haptics
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 脑图（S2）。
 *
 * ── 与 Web 版：三处一致，一处不同 ──
 *
 * 一致：
 * 1. **固定视口、单圈、宁裁不压**。没有缩放平移——这不是偷懒，是 Web 版立住的设计：
 *    一圈邻居 + 装不下就裁，比自由画布更适合手机（拇指够得到的范围就那么大）。
 *    裁掉几个也**必须说出来**（底部那行「还有 N 个未展开」），否则用户会以为节点是孤立的。
 * 2. **点节点飞过去**：所有节点一起从旧位置滑到新位置，460ms、`cubic-bezier(.22,.9,.34,1)`；
 *    同时线层压到 0.12，否则「线还连着旧位置」一眼就看得出来。
 * 3. **来路有寿命**：上一站戴实心光晕环 + 一条虚线连到中心，3.6s 后淡出。
 *    常驻标记是噪音（v0.9.35 用户明确否过）。
 *
 * 不同：触感。点击给 `SEGMENT_TICK`，这是原生才有的反馈通道。
 */

/**
 * 脑图动画的基准时长（毫秒）。
 *
 * **这一组故意不套 `MaterialTheme.motionScheme`**（2026-12-06 裁定）。
 * 脑图有用户可调的「慢 / 标准 / 快」三档（[AnimSpeed]），它同时缩放**弹簧刚度**和
 * **tween 时长**——「只改 tween 会出现节点慢慢挪、光圈已经亮完了；只改 spring 又会反过来」，
 * 这是 [AnimSpeed] 自己的文档里写死的理由。motionScheme 是弹簧规格、没有「倍率」这个概念，
 * 套上去等于把那个设置删掉。
 *
 * 所以这里保留 tween + [Motion.EASE]（M3 标准缓动），数值与原来 Motion 的三档一致。
 * 全库其它 30 处已经改走 motionScheme，只有脑图这 7 处留着。
 */
private const val MAP_FAST = 120
private const val MAP_BASE = 220
private const val MAP_SLOW = 320

@Composable
fun BrainScreen(
    nodes: List<CondenseNode>,
    startCenter: String? = null,
    onCenterChange: (String) -> Unit = {},
    /**
     * 从别处「点某个节点」进来（知识库列表点一行）。**和 startCenter 分开**：
     * startCenter 是初值（只认第一次），这个是「有人要求跳过去」的事件。
     * 混成一个参数的话，跳过一次之后再点同一节点就没反应了（值没变）。
     */
    focus: String? = null,
    onFocusConsumed: () -> Unit = {},
    /**
     * 从 Agent 历史点了一段**节点里的对话**（S184）：定位到该节点并直接把抽屉开到「对话」屏。
     * 只 focus 不够——用户点的是对话，落到脑图上看见一个选中的节点会以为点错了。
     */
    focusOpenChat: String? = null,
    onFocusChatConsumed: () -> Unit = {},
    actions: NodeSheetActions = NodeSheetActions(),
    /**
     * 调试模式（S106）：解锁「全部」档——4 层 + 微缩字，**不受屏幕层数上限与配额钳制**。
     * 它只回答一个问题：「这张图完全展开到底长什么样」。
     */
    debug: Boolean = false,
    /** 当前目标 id（null = 看全库）。目标对象自己从下面那份 [goals] 里查——
     *  同一个事实只传一次，免得「id 变了名字没变」这种对不上的状态出现。 */
    goalId: String? = null,
    /**
     * 全部目标（S77）：左上角那枚胶囊要就地列出来。**不再是"到别的 tab 才能切"**——
     * 目标模式改的就是这张图的画法，切换它的入口必须在图上。
     */
    goals: List<Goal> = emptyList(),
    /** 切换目标；null = 不限目标（退回到看全库） */
    onSelectGoal: (String?) -> Unit = {},
    /** 新建 / 删除 / AI 起草：复用知识库页与复习页同一份 GoalsSheet，不重写第二套 */
    onManageGoals: () -> Unit = {},
    /**
     * 抽屉开/合的对外通知。给顶部分页用：抽屉开着的时候横向滑动应该只属于抽屉自己
     * （切它内部的三屏），不能连带把整个页面横着翻走。
     */
    onSheetOpenChange: (Boolean) -> Unit = {},
    /** 这一页现在是不是屏幕上的那一页。切走时把抽屉收起来（理由见下面的 LaunchedEffect）。 */
    active: Boolean = true,
    /**
     * 图层开关（S20）。默认是「克制」那一套：状态描边 + 目标标记 + 来路，
     * 关系配色与线上文字默认关——它们是查证时才要的信息，平时只会让图变花。
     */
    layers: BrainLayers = BrainLayers(),
    onLayersChange: (BrainLayers) -> Unit = {},
    /** 缩放档位（S21）：不是把图缩小，而是换一套尺寸重排，于是能多放几个节点 */
    zoom: BrainZoom = BrainZoom.DEFAULT,
    onZoom: (BrainZoom) -> Unit = {},
    /** 动画速度（S97）：慢 / 标准 / 快，由外层持久化 */
    animSpeed: AnimSpeed = AnimSpeed.DEFAULT,
    onAnimSpeedChange: (AnimSpeed) -> Unit = {},
    /** 交给 Agent（S125）：节点抽屉的对话屏带上下文跳到 Agent Tab。 */
    onHandoffToAgent: (String) -> Unit = {},
) {
    // 当前目标对象与**派生节点档**（S75：节点档 = 该节点条目里的最高档）。
    // 以前这两个是外部传进来的参数，现在从 goals + goalId 自己算：少一个可能对不上的来源。
    val activeGoal = remember(goals, goalId) { goals.firstOrNull { it.id == goalId } }
    val goalTitle = activeGoal?.title
    val goalWeights = activeGoal?.nodes ?: emptyMap()
    // 主题调色板：脑图的颜色是「关系的语义」，深浅两套都要能分清（见 Theme.kt）
    val bc = LocalBrainColors.current
    // 标签药丸的底色：必须在组合期取，DrawScope 里不能读 MaterialTheme
    val labelBg = MaterialTheme.colorScheme.surface
    val view = LocalView.current
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current.density

    // 全部布局在 **dp 空间** 里算，只在绘制时乘回物理像素。
    //
    // 这不是洁癖，是一个踩过的坑：Web 版的布局常数（胶囊 118、字号 13、边距 48…）
    // 单位都是 CSS 像素，在 390 宽的手机上 ≈ dp。而 Android 的 Canvas 是物理像素
    // （这台模拟器 1080 宽）。把 1080 直接喂进布局，`capNFor(1080)` 会算出 165——
    // 那是 165 物理像素 ≈ 63dp，13sp 的字根本装不下，于是字溢出框、节点互相压。
    // 所以：measure 除以 density、视口除以 density，绘制时再乘回来。

    // 字号是「缩放」真正要缩的东西：胶囊宽高都从文字量出来，字不缩盒子就缩不下去。
    // 下限 13 × 0.72 ≈ 9.4sp（见 BrainZoom），再小就只剩字的形状了。
    // 「看多远」只有一条轴（S95）：层数与密度不再是两个状态、两个入口。
    // 初值从持久化的密度反查（老版本只存过 zoom），之后一次手势/一次点击都只动这一个变量。
    var level by remember { mutableStateOf(ViewLevel.of(zoom)) }
    // 档位变了通知外部持久化（prefs 里仍存 zoom 那三个值，schema 不动）
    LaunchedEffect(level) { if (level.zoom != zoom) onZoom(level.zoom) }
    val zoomNow = level.zoom
    val scale = zoomNow.scale
    val nodeStyle = remember(bc, scale) { TextStyle(fontSize = (13f * scale).sp, color = bc.text) }
    val centerStyle = remember(bc, scale) {
        TextStyle(
            fontSize = (15f * scale).sp,
            fontWeight = FontWeight.SemiBold,
            color = bc.textStrong,
        )
    }
    // 深层/关联节点的字号（S89）。绘制时必须和布局用同一个档位——
    // 之前布局按 0.82 缩了盒子，绘制却还按全号字量，文字比框宽 20%，
    // 于是深层节点的字直接捅出胶囊、跑到屏幕外（真机截图看到的就是这个）。
    val deepStyle = remember(bc, scale) {
        TextStyle(fontSize = (13f * scale * 0.82f).sp, color = bc.text)
    }

    // 文字宽度缓存：一次布局要量几百次（逐 token 试折行），而标题在同一个中心下不变。
    // 没有缓存的话每次重组都重量一遍——这是布局里唯一明显吃 CPU 的地方。
    // 缓存键带 scale：换了档位，同一段文字的宽度就变了，旧缓存必须作废
    val widthCache = remember(scale) { HashMap<String, Float>() }
    val measure = remember(measurer, scale) {
        TextWidth { text, center ->
            widthCache.getOrPut((if (center) "c:" else "n:") + text) {
                measurer.measure(AnnotatedString(text), style = if (center) centerStyle else nodeStyle)
                    .size.width.toFloat() / density
            }
        }
    }

    // 默认中心：度数最高的枢纽（与 Web 同一规则），没有边就取第一个节点
    val defaultCenter = remember(nodes) { nodes.maxByOrNull { it.edges.size }?.title }
    var center by remember { mutableStateOf(startCenter ?: defaultCenter ?: "") }
    // 记住「上次看到哪个节点」：关掉 App 再打开应该回到同一张图，
    // 而不是回到度数最高的那个枢纽（用户会以为自己的浏览被清空了）。
    LaunchedEffect(center) {
        if (center.isNotEmpty()) onCenterChange(center)
    }
    var from by remember { mutableStateOf<String?>(null) }
    /**
     * 上一个中心。**穿梭动画的另一半**：新中心从它原来的位置飞进来，旧中心从正中飞出去。
     *
     * 必须在这里单独记：中心从来不进 `layout.positions`（那张表只装邻居），
     * 所以渲染层没法从 prevLayout 里反查「上一个中心是谁」。
     * 不记的话，旧中心会直接消失、新中心会凭空出现在正中——用户说的「不穿梭」就是这个。
     */
    var prevCenter by remember { mutableStateOf<String?>(null) }
    // 外部要求聚焦某节点：飞过去，然后通知调用方「用掉了」。
    // 用掉之后置 null，下次再点同一节点还能再触发（否则第二次点没反应）。
    LaunchedEffect(focus) {
        val t = focus ?: return@LaunchedEffect
        if (nodes.any { it.title == t }) {
            if (t != center) {
                from = center
                prevCenter = center
            }
            center = t
        }
        onFocusConsumed()
    }
    // 详情抽屉：点**中心**打开。为什么不是点邻居——点邻居的语义已经是「飞过去」，
    // 一个手势不能既飞又开抽屉（用户会分不清自己触发了哪个）。
    var sheetNode by remember { mutableStateOf<CondenseNode?>(null) }
    /** 下一次拉开抽屉停在哪一屏；普通打开是 0（陈述）。 */
    var sheetInitialTab by remember { mutableStateOf(0) }
    // 「收起」和「销毁」分开（S32）：收起只把抽屉滑到屏幕外，内容和状态都还在。
    var sheetVisible by remember { mutableStateOf(false) }
    /**
     * 上滑拉抽屉时的**跟手进度**（S103）：null = 抽屉自己弹；0..1 = 手指正拉着它。
     * 拖动期间进度直接由手指给（见手势段），松手置回 null 让动画接着走。
     */
    var sheetPull by remember { mutableStateOf<Float?>(null) }
    /**
     * 「更多菜单」抽屉的节点（S166）。
     *
     * 与详情抽屉并存：从详情里点「⋯」时，详情留在下面不动——菜单是盖在它上面的一层，
     * 关掉就回到刚才那一屏。所以这里是**独立的一份状态**，不借用 `sheetNode`。
     */
    var actionNode by remember { mutableStateOf<CondenseNode?>(null) }
    /** 齿轮点开的「复制 Markdown」设置小抽屉（S166）。 */
    var showCopySettings by remember { mutableStateOf(false) }
    /**
     * 长按的「计时器」状态（S166e）。
     *
     * 为什么不能只在手势循环里算时间：**人按住不动时系统可能一个事件都不发**，
     * 循环里那行 `held >= longMs` 要等到抬手才有机会执行——于是震动总是在松手时出现
     * （用户两次都报这一条）。时间不能靠事件驱动，得靠真正的定时器。
     *
     * 三个状态分工：
     * - [holdTitle]：当前按住的是哪个节点（null = 没有候选，定时器自动作废）；
     * - [holdArmed]：到点了、震过了；
     * - [holdToken]：每次按下自增，让 LaunchedEffect 重启一次计时。
     */
    var holdTitle by remember { mutableStateOf<String?>(null) }
    var holdArmed by remember { mutableStateOf(false) }
    var holdToken by remember { mutableStateOf(0) }
    /** 搜索面板（S40）：孤立节点在图上永远画不出来，只能靠它落到 */
    var showSearch by remember { mutableStateOf(false) }
    // 改名后要打开的节点名。改名那一刻快照里还没有新名字，只能记下来等 reload 完成。
    var pendingOpen by remember { mutableStateOf<String?>(null) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    // 点了背景云团但还没确认的那一团（S94）。null = 没有待确认的跳转。
    var cloudPick by remember { mutableStateOf<CloudSlot?>(null) }
    // 首屏给一次「双指可以展开」的提示：没有提示的话这个手势永远不存在。
    // 只在真的能展开时才提（小屏/窄屏 maxDepth 可能就是 1）。
    var depthHintSeen by remember { mutableStateOf(false) }
    // 「图上显示什么」面板（S20）
    var showLayers by remember { mutableStateOf(false) }
    // 手指正压在哪个节点上（S28）。按下就亮一圈，抬手/滑走熄掉——
    // 这一下比「跳过去」早，是「我按到的是这个」的唯一即时证据。
    var pressTitle by remember { mutableStateOf<String?>(null) }
    val pressGlow = remember { Animatable(0f) }
    // 触感：只给「用户做了一个决定」的瞬间，不给滚动/动画（那会震到手麻）
    val hapticView = LocalView.current
    val hapticCtx = LocalContext.current

    // 长按计时器（S166e）：到点就震，不等抬手，也不等下一个触摸事件。
    // 令牌变了就重启一次；`holdTitle` 被手势清空（动了/捏合/抬手）时这次计时作废。
    LaunchedEffect(holdToken) {
        if (holdToken == 0) return@LaunchedEffect
        delay(LONG_PRESS_MS)
        if (holdTitle != null && !holdArmed) {
            holdArmed = true
            Haptics.armReady(hapticView)
        }
    }

    // 抽屉开着时把地图「推后」一点（S28）。
    // 不用遮罩（scrim）：遮罩的语义是「下面点不动了」，可这里地图还能点（点邻居换中心）。
    // 用「缩小 + 压暗」表达「它退到后面去了」，不撒谎。
    val pushBackAnim by animateFloatAsState(
        targetValue = if (sheetVisible) 1f else 0f,
        animationSpec = tween(animSpeed.ms(MAP_SLOW), easing = Motion.EASE),
        label = "mapPushBack",
    )
    // 手指拉着的时候，地图的退后也跟着手指——否则「抽屉才露一寸，图已经缩到底」，
    // 两件事的因果就断了（S103）。
    val pushBack = sheetPull ?: pushBackAnim
    // 换缩放档 = 换一套尺寸重排，位置有 FLIP 兜着，但**字号和盒子是瞬变的**。
    // 用一次「对焦」把瞬变盖住：整张图暗一下再回来，像镜头重新对了一次。
    val zoomFocus = remember { Animatable(1f) }
    var lastZoom by remember { mutableStateOf(zoom) }
    LaunchedEffect(zoom) {
        if (lastZoom == zoom) return@LaunchedEffect
        lastZoom = zoom
        zoomFocus.snapTo(0f)
        zoomFocus.animateTo(1f, tween(animSpeed.ms(MAP_BASE), easing = Motion.EASE))
    }
    // 按压光晕：按下快亮、松开慢熄。慢熄是留给「按下即导航」那条路——
    // 节点已经飞走了，光圈还跟着它走一段，才看得出「飞的是我刚点的那个」。
    LaunchedEffect(pressTitle) {
        if (pressTitle != null) pressGlow.snapTo(1f)
        else pressGlow.animateTo(0f, tween(animSpeed.ms(MAP_BASE), easing = Motion.EASE))
    }

    // 抽屉合上时必须通知外面放开顶部分页——不然「开着抽屉翻到复习页、再想滑回脑图」
    // 会滑不动（那一刻分页还锁着，而 BrainScreen 在后台看不到抽屉已经没人管了）。
    //
    // S32 起「收起」和「销毁」分开了：`sheetVisible` 管展开/收起，`sheetNode` 只管
    // **给谁看**。收起来时抽屉仍然在组合里（滑到屏幕外），所以里面改到一半的东西都还在。
    val sheetOpen = sheetVisible && sheetNode != null
    LaunchedEffect(sheetOpen) { onSheetOpenChange(sheetOpen) }
    // 抽屉收起时放掉输入焦点（S155）。
    //
    // 抽屉是「收起不销毁」：它的对话输入框仍留在组合里，input connection 一直连着输入法。
    // 不收焦点的话，从别的 App 切回来会在脑图上弹键盘——屏幕上根本看不到那个输入框。
    val focusManager = LocalFocusManager.current
    LaunchedEffect(sheetOpen) { if (!sheetOpen) focusManager.clearFocus() }
    fun openSheet(n: CondenseNode?) {
        if (n == null) return
        sheetInitialTab = 0
        sheetNode = n
        sheetVisible = true
    }

    // 必须等这一页真的在前台（active）再开抽屉：
    // 切页那一刻 BrainScreen 已经在组合里但还没被激活，而 `LaunchedEffect(active)` 会在
    // active=false 时把抽屉收起来——两个 effect 撞在一起，抽屉刚开就被收掉。
    LaunchedEffect(focusOpenChat, active) {
        val t = focusOpenChat ?: return@LaunchedEffect
        if (!active) return@LaunchedEffect
        val n = nodes.firstOrNull { it.title == t }
        if (n != null) {
            sheetInitialTab = 2
            sheetNode = n
            sheetVisible = true
            if (center != t) {
                from = center
                prevCenter = center
                center = t
            }
        }
        onFocusChatConsumed()
    }
    // 这个页面被滑走/切走时把抽屉收起来：抽屉属于这张图，图不在屏幕上了再挂着没意义，
    // 而且不收起的话，切回来时顶部分页仍处于「锁住」状态。
    LaunchedEffect(active) {
        if (!active) sheetVisible = false
    }

    // 快照刷新后，抽屉里挂着的是**旧对象**（status 还写着「候选」、边还没转正）。
    // 按 title 重新绑一次；不绑的话认可是真的成功了，抽屉上却还显示「候选」——
    // 用户会以为没生效，再点一次（幸好写操作幂等，但那是一次假失败体验）。
    LaunchedEffect(nodes) {
        val want = pendingOpen
        if (want != null) {
            openSheet(nodes.firstOrNull { it.title == want })
            pendingOpen = null
        }
        sheetNode = sheetNode?.let { old -> nodes.firstOrNull { it.title == old.title } }
        // 菜单里挂着的那一份也要换绑：否则认可/改名之后，「复制为 Markdown」
        // 复制出去还是改之前的旧内容
        actionNode = actionNode?.let { old -> nodes.firstOrNull { it.title == old.title } }
        // 中心节点没了（改名、或数据被换过）→ 退回枢纽节点。
        // 不兜这一下的话，改名后 center 还指着旧名字，画面上是一个空图。
        if (nodes.isNotEmpty() && nodes.none { it.title == center }) {
            // 改名/换库后旧中心不在了：来路和旧中心都要记下来，
            // 否则这次切换会缺"从哪来"，视窗平移也退化成逐节点插值（审查发现）
            from = center
            prevCenter = center
            center = defaultCenter ?: nodes.first().title
        }
    }

    // 邻接表：节点文件里只有出边，入边要靠反向索引补齐
    val adjacency = remember(nodes) {
        val idx = nodes.mapTo(HashSet()) { it.title }
        val out = HashMap<String, MutableList<Triple<String, String, String>>>()
        for (n in nodes) {
            for (e in n.edges) {
                if (e.to !in idx) continue
                out.getOrPut(n.title) { mutableListOf() }.add(Triple(e.to, e.type, "out"))
                out.getOrPut(e.to) { mutableListOf() }.add(Triple(n.title, e.type, "in"))
            }
        }
        out
    }
    val known = remember(nodes) { nodes.mapTo(HashSet()) { it.title } }

    /**
     * 连通分量（S87）：左下角那块缩略图的数据源。
     *
     * **口径**：有目标就只在目标节点里切，没有目标就用全库。用户要的就是
     * 「按现在的目标过滤一遍，看剩下的是不是一张连通图」——所以过滤发生在切之前，
     * 不是在图上淡掉。空目标不生效（新库常见），退化成全库。
     *
     * `remember` 的键带上 goalId：换目标必须重切，否则缩略图还画着上一个目标的团。
     */
    val scope = remember(nodes, goalId, goalWeights) {
        if (goalId != null && goalWeights.isNotEmpty()) {
            goalWeights.keys.filter { it in known }
        } else {
            known.toList()
        }
    }
    val parts = remember(nodes, scope) {
        val inside = scope.toHashSet()
        connectedParts(scope) { t -> adjacency[t].orEmpty().map { it.first }.filter { it in inside } }
    }
    // 中心落在哪一团（换目标后可能落空 → -1，此时缩略图不标"你在这")
    val currentPart = remember(parts, center) { parts.indexOfFirst { center in it.titles } }

    // 背景云团（S94）：其余几团画成背景里的雾。
    // 只在 ≥2 团时才有意义（连通图里"别处还有东西"是假信息），
    // 而且**不画当前团**——你就站在那团里，画一朵"你在的云"只会误导。
    val cloudList = remember(parts, currentPart) { cloudSlots(parts, currentPart) }
    val cloudAnchorList = remember(cloudList, size, density) {
        if (size.width == 0 || cloudList.isEmpty()) {
            emptyList()
        } else {
            cloudAnchors(size.width / density, size.height / density, cloudList.map { it.count })
        }
    }
    // 淡入而不是硬出现：它是背景，突然多一块雾比慢慢渗进来更像"脏"
    val cloudFade by animateFloatAsState(
        targetValue = if (cloudAnchorList.isEmpty()) 0f else 1f,
        animationSpec = tween(animSpeed.ms(700), easing = Motion.EASE),
        label = "cloudFade",
    )

    // 邻居表**与来路无关**（S103）。
    //
    // 旧版把来路节点提到同 bucket 的首位（「免疫裁剪」）。副作用是：同一个中心，
    // 从 A 走进来和从 C 走进来，排出来的顺序不一样 —— 同一张图会「变」。
    // 用户实测到 S1 ≠ S2，问这是不是刚需。
    //
    // 结论：稳定性是刚需，来路不该用**改顺序**来保护，只需要「别被裁掉」。
    // 所以顺序完全交给数据（buildNeighbors 的 bucket + 度数 + 标题），
    // 来路交给 expandLayered 的 keep 参数，只在配额真装不下时插队。
    val neighbors = remember(center, adjacency) {
        buildNeighbors(center, adjacency[center].orEmpty(), known)
    }

    // 这块屏幕最多能展开几层（S87）：短边的一半能容下几个层间距，就几层。
    val maxDepth = remember(size, scale, debug) {
        if (size.width == 0) {
            1
        } else if (debug) {
            // 调试模式不按屏幕算：要的就是「突破限制看全展开」
            ViewLevel.FULL.depth
        } else {
            maxDepthFor(size.width / density, size.height / density, scale)
        }
    }
    // 实际生效的层数：屏幕放不下时自动退档，但**不改档位本身**——
    // 换到大屏（横屏/平板）时该展开的层会自己回来。
    val depth = level.depthOn(maxDepth, debug)

    // 深层的字号再小一档（用户裁决：逐层缩小标签，而不是少放几个）
    val deepScale = scale * 0.82f
    val deepCache = remember(scale) { HashMap<String, Float>() }
    val measureDeep = remember(measurer, scale) {
        TextWidth { text, _ ->
            deepCache.getOrPut(text) {
                measurer.measure(
                    AnnotatedString(text),
                    style = TextStyle(fontSize = (13f * scale * 0.82f).sp, color = bc.text),
                ).size.width.toFloat() / density
            }
        }
    }

    // 展开（S89）：**一层也走这套**。
    //
    // S87 曾让 depth=1 走旧的带式布局（父在左）、depth≥2 走极坐标——结果是
    // 捏一下就换了一套坐标系，父从"左"跳到"上"。那本身就是"乱"的一部分。
    // 现在所有层统一：父永远在上、子永远在下、关联永远在左右两列。
    val layered = remember(center, neighbors, depth, level, debug) {
        expandLayered(
            center = center,
            ring1 = neighbors,
            linksOf = { t -> adjacency[t].orEmpty().map { Link(it.first, it.second, it.third) } },
            depth = depth,
            caps = if (debug) {
                // 调试档（S106）：配额形同取消，让「全展开」真的全展开
                List(4) { LayerCaps(perParent = 60, perLayer = 80) }
            } else {
                listOf(
                    // 第一圈的配额：标准档沿用"宁裁不压"的 24；缩小档放开，让面积说话
                    LayerCaps(perParent = 40, perLayer = if (zoomNow == BrainZoom.STANDARD) 24 else 40),
                    LayerCaps(perParent = 4, perLayer = 10),
                    LayerCaps(perParent = 3, perLayer = 8),
                )
            },
            keep = setOfNotNull(from),
        )
    }

    val layout = remember(neighbors, size, center, scale, depth, layered, layers.edgeLabels, debug) {
        if (size.width == 0 || size.height == 0) {
            null
        } else {
            // 关系标签要占多大地方？布局按这个尺寸留缝——
            // 不留的话标签必然压到节点，然后被判"放不下"而静默消失（用户报的"只有颜色没有文字"）。
            val lbl = if (layers.edgeLabels) {
                val tl = measurer.measure(
                    AnnotatedString("父话题"),
                    style = TextStyle(fontSize = 9.sp, color = bc.text),
                )
                (tl.size.width / density + 6f) to (tl.size.height / density + 4f)
            } else {
                0f to 0f
            }
            val r = layoutVertical(
                layered = layered,
                vw = size.width / density,
                vh = size.height / density,
                measure = measure,
                measureDeep = measureDeep,
                capN = BrainConst.capNFor(size.width / density) * scale,
                deepScale = deepScale,
                scale = scale,
                labelW = lbl.first,
                labelH = lbl.second,
                // 调试模式的「全部」档：不裁交叉，把整张图原样摆出来（S106）
                strictCrossings = !(debug && level == ViewLevel.FULL),
            )
            BrainLayout(
                positions = r.positions,
                boxes = r.boxes,
                centerBox = r.centerBox,
                cx = r.cx,
                cy = r.cy,
                hidden = r.hidden,
                edges = r.edges,
                depths = r.depths,
            )
        }
    }

    // 动效（S10-4）：**spring 不是 tween**。
    // tween 是「匀速走完再停」，眼睛读得出「机器在插值」；spring 有加速与收尾的微回弹，
    // 那是原生控件的体感。FLIP_MS 只作为「大概多久」的锚，真时长交给弹簧。
    var prevLayout by remember { mutableStateOf<BrainLayout?>(null) }
    val prog = remember { Animatable(1f) }

    // 视窗平移向量（S96）：**起点 = 目标节点在旧布局里的位置，终点 = 新布局的中心**。
    //
    // 基准必须用新布局的 (cx, cy)，不能用旧布局的：layoutVertical 会按两侧行数动态算 cy，
    // 两张图的中心根本不是同一个点。用旧中心做基准时，中心节点终点在 (l.cx,l.cy)，
    // 而其余元素的终点按 (pl.cx,pl.cy) 推，整幅图会"散开"而不是平移（审查抓到）。
    // 统一之后：中心、未知节点、标签、离场内容的位移全都等于 -panDelta，才是同一个视窗在动。
    val panDelta = remember(prevLayout, prevCenter, center, layout, density) pan@{
        val pl = prevLayout ?: return@pan null
        val l = layout ?: return@pan null
        val t = pl.positions[center] ?: return@pan null
        Offset((t.x - l.cx) * density, (t.y - l.cy) * density)
    }
    // 新中心「落定」的一下：一圈光扩出去，比缩放整张图安静，也比什么都不做明确
    val pulse = remember { Animatable(1f) }
    // 来路的淡出要连续：之前是 3.6s 后硬切 null，视觉上「啪」地消失
    val trailAlpha = remember { Animatable(0f) }

    LaunchedEffect(layout) {
        val l = layout ?: return@LaunchedEffect
        val prev = prevLayout
        if (prev == null) {
            prevLayout = l
            return@LaunchedEffect
        }
        prog.snapTo(0f)
        try {
            prog.animateTo(
                1f,
                spring(
                    dampingRatio = 0.86f,
                    stiffness = animSpeed.stiffness,
                    visibilityThreshold = 0.0005f,
                ),
            )
        } finally {
            // 连点两次时上一次 animateTo 会被 CancellationException 打断；
            // 不落盘的话 prevLayout 停在"上上次"，panDelta 拿旧图算 → 整幅图跳一下
            prevLayout = l
        }
    }

    // 中心变了才放光晕；首帧不放（不然一进页面就闪一下）
    var pulseReady by remember { mutableStateOf(false) }
    LaunchedEffect(center) {
        if (!pulseReady) {
            pulseReady = true
            return@LaunchedEffect
        }
        pulse.snapTo(0f)
        pulse.animateTo(1f, tween(animSpeed.ms(480), easing = FastOutSlowInEasing))
    }

    // 来路寿命：亮起 → 停 2.8s → 淡出 0.9s。常驻标记是噪音（v0.9.35 用户否过），
    // 但「亮着然后突然消失」也难看，所以寿命必须是一条曲线而不是一个开关。
    LaunchedEffect(from) {
        if (from == null) {
            trailAlpha.snapTo(0f)
            return@LaunchedEffect
        }
        trailAlpha.snapTo(1f)
        delay(2800)
        trailAlpha.animateTo(0f, tween(animSpeed.ms(900), easing = FastOutSlowInEasing))
    }

    val lineLayouts = remember(layout, deepStyle, nodeStyle) {
        val out = HashMap<String, List<TextLayoutResult>>()
        layout?.boxes?.forEach { (t, b) ->
            val st = if ((layout.depths[t] ?: 1) >= 2) deepStyle else nodeStyle
            out[t] = b.lines.map { measurer.measure(AnnotatedString(it), style = st) }
        }
        out
    }
    // 关系标签（S11）：线中点标出**边类型**，并避让节点与已放置的标签。
    //
    // 三件事决定了它必须算在布局层而不是绘制层：
    //  1. 位置要在 dp 空间避让（绘制层只有像素，碰撞判断会跟着屏幕密度飘）；
    //  2. 文字宽度要真的量一次（「父话题」3 字和「被提及」3 字宽度不同，估常数必然压字）；
    //  3. 放不下就不放——宁可没有标签，也不能压在节点文字上。
    //
    // 第 3 条曾经被实现成"只朝中心退"（S79 修）：那条路径撞的恰恰是中心胶囊本身，
    // 于是短边上标签会**静默消失**（用户报的「提取与迁移 → 巩固 这条线没有字」）。
    // 现在搜索是双向的、并且会退到线外，算法本体在 brain/EdgeLabels.kt（纯函数、有单测）。
    val labelStyle = remember { TextStyle(fontSize = 9.sp, color = bc.text) }
    val labelLayouts = remember(layout, neighbors, bc, layers.edgeLabels) {
        // 关掉时不测量也不放置：这一步是布局期最贵的（每条边都要试位置避让）
        if (!layers.edgeLabels) return@remember LinkedHashMap<String, Triple<Pt, TextLayoutResult, Float>>()
        val l = layout ?: return@remember LinkedHashMap<String, Triple<Pt, TextLayoutResult, Float>>()
        // 一条边一个排版结果：宽高要真量（「父话题」3 字和「被提及」3 字宽度不同）。
        //
        // S89：从「只标第一圈」改成**每条可见边都标**。原来多层之后第二代的线一根字都没有，
        // 用户根本看不出那是"子话题"还是"提及"——关系类型读不出来，这张图就只剩颜色噪音。
        val edgeList = l.edges.ifEmpty {
            neighbors.map { BrainEdge(center, it.title, it.edgeType, it.dir) }
        }
        // 一个节点只标一条边：同一 to 有多条边时，绘制层取 `firstOrNull { it.to == title }`
        // 定颜色，这里也必须取同一条，否则标签写的是另一条边的关系，字和线对不上。
        val seen = HashSet<String>()
        val labelEdges = edgeList.filter { l.positions.containsKey(it.to) && seen.add(it.to) }
        val laid = labelEdges.associate { e ->
            val tl = measurer.measure(AnnotatedString(edgeLabel(e.type, e.dir)), style = labelStyle)
            e.to to (tl to (tl.size.width / density + 6f))
        }
        // 位置算法在 brain/EdgeLabels.kt（纯函数、有单测）。这里只喂尺寸、收落点。
        //
        // S118：喂的是**边**而不是「邻居列表」——标签必须按这条边自己的两端去算。
        // 旧签名把所有边都当「中心 → 目标」的射线，多层图的标签就全挤到中心脚下了。
        val spots = placeEdgeLabels(
            edges = labelEdges,
            center = center,
            cx = l.cx,
            cy = l.cy,
            centerBox = l.centerBox,
            positions = l.positions,
            boxes = l.boxes,
            sizeOf = { t ->
                val (tl, w) = laid[t] ?: (null to 0f)
                w to (tl?.size?.height?.div(density)?.plus(4f) ?: 0f)
            },
        )
        LinkedHashMap<String, Triple<Pt, TextLayoutResult, Float>>().apply {
            for ((title, s) in spots) {
                val (tl, w) = laid[title] ?: continue
                put(title, Triple(Pt(s.x, s.y), tl, w))
            }
        }
    }

    // 离场节点要用**旧布局**的文字排版（它们已经不在新布局里了）
    val prevLineLayouts = remember(prevLayout, deepStyle, nodeStyle) {
        val pl = prevLayout
        val out = HashMap<String, List<TextLayoutResult>>()
        pl?.boxes?.forEach { (t, b) ->
            val st = if ((pl.depths[t] ?: 1) >= 2) deepStyle else nodeStyle
            out[t] = b.lines.map { measurer.measure(AnnotatedString(it), style = st) }
        }
        out
    }
    val prevCenterLines = remember(prevLayout) {
        prevLayout?.centerBox?.lines?.map { measurer.measure(AnnotatedString(it), style = centerStyle) }
    }
    val centerLines = remember(layout) {
        layout?.centerBox?.lines?.map { measurer.measure(AnnotatedString(it), style = centerStyle) }
            ?: emptyList()
    }
    // 命中目标：**中心也算一个**。
    // 第一版漏了它——布局的 positions 只含邻居（中心是单独画在最上层的），
    // 于是点中心什么都不发生。中心的框在 layout.centerBox 里，单独拼进来。
    val entries = remember(layout, center) {
        buildList {
            val l = layout ?: return@buildList
            add(Triple(center, Pt(l.cx, l.cy), l.centerBox))
            l.positions.forEach { (t, p) -> add(Triple(t, p, l.boxes.getValue(t))) }
        }
    }

    // 页面骨架（S78）：目标导轨在**画布之外**，画布里只剩图和它自己的操作件。
    //
    // 这修的是一个结构性问题，不是一处遮挡：导轨以前是浮在画布上的一枚胶囊（展开后是一块
    // 面板），而脑图的换行带是从画布顶端开始铺的（BrainLayout 的 EDGE_T 只有 48dp）。
    // 邻居一多，最上面那一行必然钻进胶囊底下——不是「偶尔撞上」，是「迟早撞上」，
    // 而且节点越多撞得越狠。挪出画布之后画布缩到导轨以下，「压住节点」在结构上不可能发生。
    //
    // 代价是这一页顶上多了约 44dp 的常驻高度。它不是白花的：以前那枚胶囊虽然"只占图上一角"，
    // 但为了让开它，用户得反复移动视角；而它的展开面板盖住的是半张图。
    Column(Modifier.fillMaxSize()) {
        // 一个目标都没有时不出现：没建目标的人不需要一行「只有全部」的导航，
        // 画布拿走这一条的高度更划算（建目标的入口在知识库/复习页，S77 之前本来也在那儿）
        if (goals.isNotEmpty()) {
            GoalRail(
                goals = goals,
                goalId = goalId,
                onSelect = onSelectGoal,
                onManage = onManageGoals,
            )
        }
        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .onSizeChanged { size = it },
        ) {
            Canvas(
                Modifier
                    .fillMaxSize()
                    // 「推后」+「对焦」都只作用在图上，不作用在图例、缩放条：
                    // 那些是操作件，跟着一起缩会让人以为按钮也变小了。
                    .graphicsLayer {
                        val k = 1f - 0.035f * pushBack + 0.02f * (1f - zoomFocus.value)
                        scaleX = k
                        scaleY = k
                        transformOrigin = TransformOrigin(0.5f, 0f)
                        alpha = (1f - 0.12f * pushBack) * (0.68f + 0.32f * zoomFocus.value)
                    }
                    .pointerInput(entries, center, nodes, maxDepth, cloudAnchorList, cloudList) {
                        // **不用 `detectTapGestures`**：它在「没有任何组件消费这次拖动」时
                        // 不会取消，抬手就照发一次点击。脑图是整块 Canvas，手指滑过去没有任何
                        // 东西消费，于是「随便滑一下、抬手正好压在某个节点上」= 跳过去了。
                        // 用户实测踩到，而且很容易误触——滑动的落点完全不由人控制。
                        //
                        // 判据回到手指本身：按下到抬起，**位移不超过 touchSlop（8dp）**才算点击。
                        val slop = viewConfiguration.touchSlop
                        // 长按阈值在文件级的 LONG_PRESS_MS：定时器和手势两处必须用同一个数
                        // 长按容忍的漂移（S166b）。**不能用 touchSlop（8dp）**：
                        // 人手按住半秒几乎不可能不动，8dp 的门槛意味着「长按」要靠运气。
                        // 也不能给太大：30dp 往上就可能是真的在拉抽屉，那时该让拉抽屉赢。
                        // 20dp ≈ 一根手指压出来的晃动上限。
                        val holdSlop = 20.dp.toPx()
                        // 上膛后「改主意」的门槛（S166c）：比 holdSlop 大一档。
                        // 两者相等的话，手指在抖动边缘来回晃会不停 上膛/取消，
                        // 触感一下一下地抖；32dp 之后才算「他确实在往别处走」。
                        val cancelSlop = 32.dp.toPx()
                        // 命中查询：**倒序**（后画的在上层）。命中用目标位置：
                        // 动画中点到的概率极低，而按目标位置判断更「跟手」——
                        // 手指落点与心里想的那块更一致。
                        fun hitAt(off: Offset): String? = entries.lastOrNull { (_, p, b) ->
                            val x = p.x * density
                            val y = p.y * density
                            val w = b.w * density / 2
                            val h = b.h * density / 2
                            off.x >= x - w && off.x <= x + w && off.y >= y - h && off.y <= y + h
                        }?.first
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            // 按下就亮（S28）：不等抬手。抬手才反馈的话，手指按住不动的那几百
                            // 毫秒里界面是死的——「到底按上了没有」全靠猜。
                            // 同时把「按的是哪个节点」记死：后面手指漂移会清掉高亮，
                            // 但长按要开的仍然是最初按下的那个。
                            val downTitle = hitAt(down.position)
                            pressTitle = downTitle
                            // 交给定时器（S166e）：到点就震，不看有没有后续触摸事件
                            holdTitle = downTitle
                            holdArmed = false
                            holdToken += 1
                            var last = down
                            var moved = false
                            /** 已上膛后又动大了：这次不许弹。 */
                            var holdCancelled = false
                            // 上滑拉抽屉（S103）：**跟手**——手指带多少，抽屉露多少。
                            // 它不需要瞄准中心（中心在哪由布局决定，可能偏上偏下），
                            // 这是它比「点中心」好的地方；松手才按过半与否吸附。
                            var pulling = false
                            // 手势方向锁（S154）：**一次手势只定性一次**。
                            //
                            // 之前这里是每帧重算的：右滑刚起步那几帧 dx 还小，手指只要带一点
                            // 上移，`up > slop` 就先成立——于是本次手势被判成「拉抽屉」，
                            // 立刻 consume，外层 HorizontalPager 再也拿不到这一程。
                            // 真机表现就是「右滑到一半停住，抽屉反而弹出来」。
                            //
                            // 定性之后不改判：横向整程让给分页，纵向整程归抽屉。
                            var axis: DragAxis? = null
                            val pullRangePx = 200.dp.toPx()
                            // 双指捏合（S87）：捏合 = 展开一层，外搓 = 收起一层。
                            //
                            // 为什么放在这个循环里而不是再挂一个 detectTransformGestures：
                            // 两个 pointerInput 会抢同一次触摸（先挂的拿到、后挂的收不到），
                            // 而这里已经有一套"点/长按"的判据，合在一起才能保证
                            // **一次手势只触发一件事**：一旦出现第二根手指，这次就不算点击。
                            var span0 = -1f
                            var pinchFired = false
                            var pinching = false
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                val pressedNow = event.changes.filter { it.pressed }
                                if (pressedNow.size >= 2) {
                                    pinching = true
                                    pressTitle = null
                                    val s0 = pressedNow[0].position
                                    val s1 = pressedNow[1].position
                                    val span = (s0 - s1).getDistance()
                                    if (span0 < 0f) {
                                        span0 = span
                                    } else if (!pinchFired && span0 > 1f) {
                                        val ratio = span / span0
                                        val step = when {
                                            ratio <= 0.78f -> 1
                                            ratio >= 1.28f -> -1
                                            else -> 0
                                        }
                                        if (step != 0) {
                                            pinchFired = true
                                            // 捏合 = 往远走，张开 = 往近走；到顶/到底停住
                                            val target = (if (step > 0) level.next(debug) else level.prev(debug))
                                                .clamped(maxDepth, debug)
                                            if (target != level) {
                                                Haptics.segmentTick(view)
                                                level = target
                                                depthHintSeen = true
                                            } else if (step > 0) {
                                                // 已经到这块屏幕的极限：用一声轻响说明"到头了"，
                                                // 而不是让手势静默失败
                                                Haptics.tick(hapticCtx)
                                            }
                                        }
                                    }
                                    // 抢过来：不抢的话外层分页会跟着横滑，一次捏合变成"翻页+展开"
                                    event.changes.forEach { it.consume() }
                                    last = change ?: last
                                    continue
                                }
                                if (change == null) break
                                if (change.isConsumed && !pinching) break // 被别的组件接管

                                val dx = change.position.x - down.position.x
                                val dy = change.position.y - down.position.y
                                val adx = kotlin.math.abs(dx)
                                // 长按的判定主体已经挪到上面的定时器（S166e）：它负责「到点就震」。
                                // 这里只剩两件事：
                                // 1. 手指动出容忍范围 → 把候选清掉（定时器随即作废）；
                                // 2. 上膛之后动大了 → 取消这次弹出。
                                //
                                // 为什么判定不能只放在这里：**人按住不动时一个事件都不发**，
                                // 这行代码要等到抬手才执行——用户两次反馈「震动在松手那一刻才出现」
                                // 就是这个原因。事件只能用来判「动没动」，不能用来计时。
                                val drift = (change.position - down.position).getDistance()
                                if (holdArmed) {
                                    // 上膛后大幅移动 = 改主意了（想翻页/拉抽屉）。
                                    if (drift > cancelSlop || pinching) {
                                        holdArmed = false
                                        holdCancelled = true
                                        holdTitle = null
                                    }
                                    // 已上膛这一程不再交给别人：吞到抬手为止。
                                    // 取消后也继续吞——手已经动大了，再让分页接管会变成
                                    // 「按着按着突然翻页」，比「什么都不发生」更难理解。
                                    change.consume()
                                    last = change
                                    if (!change.pressed) break
                                    continue
                                }
                                // 还没上膛就已经挪出容忍范围：这次不算长按（定时器作废）
                                if (drift > holdSlop) {
                                    holdTitle = null
                                }
                                // 越过 slop 的第一帧定性，之后不再改
                                if (axis == null) {
                                    axis = lockDragAxis(dx, dy, slop)
                                    if (axis == DragAxis.HORIZONTAL) {
                                        // 明确是横向：这一程一个字都别碰，让分页走完
                                        moved = true
                                        pressTitle = null
                                    }
                                }
                                if (axis == DragAxis.HORIZONTAL) {
                                    last = change
                                    if (!change.pressed) break
                                    continue
                                }
                                // 只有"向上且纵向占优"才由「拉抽屉」接管；
                                // 斜着往上但横向更多的情况已经在上面被锁成 HORIZONTAL 了。
                                //
                                // 起点用 holdSlop（20dp）而不是 touchSlop（8dp）（S166c）：
                                // 8dp 就开始拉抽屉，等于把「按着不动但手抖了一下」截胡成拉抽屉——
                                // 长按永远等不到上膛那一步（用户实测：按住上漂 13dp 就没菜单了）。
                                // 20dp 之后才动抽屉，真拉的人几乎察觉不到这 12dp 的延后。
                                if (!pulling && !pinching && axis == DragAxis.PULL) {
                                    val up = -dy
                                    if (up > holdSlop && up > adx * 1.5f) {
                                        pulling = true
                                        moved = true
                                        pressTitle = null
                                        if (sheetNode?.title != center) {
                                            sheetNode = nodes.firstOrNull { it.title == center }
                                        }
                                        sheetVisible = true
                                        sheetPull = 0f
                                    }
                                }
                                if (pulling) {
                                    val up = down.position.y - change.position.y
                                    sheetPull = ((up - holdSlop) / pullRangePx).coerceIn(0f, 1f)
                                    change.consume()   // 拉抽屉这一下不交给别人
                                } else if ((change.position - down.position).getDistance() > slop) {
                                    moved = true
                                    pressTitle = null // 变成滑动了：这一下不再是「按某个节点」
                                }
                                last = change
                                if (!change.pressed) break
                            }
                            pressTitle = null
                            // **先收状态再分支**：每一条出口都要把定时器熄掉，
                            // 否则短按那条路会漏掉 holdTitle——抬手 450ms 后凭空震一下。
                            val armedNow = holdArmed
                            holdArmed = false
                            holdTitle = null
                            if (pinching) return@awaitEachGesture
                            // 上膛后动大了 = 取消：这次什么都不弹（也不翻页/拉抽屉，见上面的注释）
                            if (holdCancelled) return@awaitEachGesture
                            // 上膛了（震动过了）、手指抬了 → 现在才弹菜单（S166c）
                            if (armedNow && downTitle != null) {
                                actionNode = nodes.firstOrNull { it.title == downTitle }
                                return@awaitEachGesture
                            }
                            if (pulling) {
                                // 松手：过了三成就算「要」，弹到全开；否则滑回去。
                                // 阈值偏低（0.35）是因为「拉出来一点就算数」比「必须拉一半」
                                // 更接近人对抽屉的预期。
                                val p = sheetPull ?: 0f
                                sheetPull = null
                                if (p >= 0.35f) {
                                    Haptics.confirm(view)
                                    sheetVisible = true
                                } else {
                                    sheetVisible = false
                                }
                                return@awaitEachGesture
                            }
                            if (moved || last.pressed || last.isConsumed) return@awaitEachGesture
                            val title = hitAt(last.position)
                            if (title == null) {
                                // 没点中节点 → 看看是不是落在背景云团那片雾上（S94）。
                                // 云团不抢节点：节点优先，只有点空处才轮到它。
                                val hit = cloudHit(
                                    last.position.x / density,
                                    last.position.y / density,
                                    cloudAnchorList,
                                    cloudList,
                                )
                                if (hit >= 0) {
                                    Haptics.tick(hapticCtx)
                                    cloudPick = cloudList[hit]
                                }
                                return@awaitEachGesture
                            }
                            // 走到这里 = 短按：长按那条路要么没上膛（定时器还差一点，或中途动过），
                            // 要么已经在上面 return 了。S166e 之后不再有「抬手补震」——
                            // 计时交给定时器，抬手只负责决定「弹还是不弹」。
                            if (title == center) {
                                // 中心已被点中：它是「当前在读的那个」，点它看详情
                                Haptics.confirm(view)
                                openSheet(nodes.firstOrNull { it.title == center })
                                return@awaitEachGesture
                            }
                            Haptics.segmentTick(view)
                            from = center
                            prevCenter = center
                            center = title
                        }
                    },
            ) {
                val l = layout ?: return@Canvas
                // 布局是 dp，绘制是物理像素——只在这一层换算
                fun px(v: Float) = v * density

                // 背景雾团（S94）：画在**最底层**，连线和节点都压在它上面。
                // 一旦画在节点之上，它就从"图外面还有东西"变成"图上有几块脏"。
                drawClouds(cloudAnchorList, bc.jump, density, cloudFade * bc.cloudAlpha)
                val pl = prevLayout
                val p = prog.value.coerceIn(0f, 1f)
                fun at(t: String): Offset {
                    val to = l.positions[t] ?: return Offset.Zero
                    val target = Offset(px(to.x), px(to.y))
                    // 旧中心成了新邻居：从**画面正中**飞出去。
                    // 它不在 prevLayout.positions 里（那张表只装邻居），不特判就会在终点
                    // 凭空出现——「退场」变成「闪现」，这是「不穿梭」的来源之一。
                    if (t == prevCenter) {
                        // 从"刚才那个中心"飞出去，起点得用旧布局的 cx/cy；
                        // 用新布局的会让旧中心在按下那一帧先瞬移一次
                        val ox = pl?.cx ?: l.cx
                        val oy = pl?.cy ?: l.cy
                        return Offset(px(ox + (to.x - ox) * p), px(oy + (to.y - oy) * p))
                    }
                    val f = pl?.positions?.get(t)
                    if (f == null) {
                        // 新出现的节点：起点 = 自己在目标方向上的偏移位置。
                        // 全场用同一个位移向量，才读得出"整幅图在平移"。
                        return target + (panDelta ?: Offset.Zero) * (1f - p)
                    }
                    return Offset(px(f.x + (to.x - f.x) * p), px(f.y + (to.y - f.y) * p))
                }

                // 目标模式（S77 起**只看有没有选目标**）：
                //
                // 以前还要同时满足 `layers.goal`——于是「角标点为什么不出现」有两个可能的原因，
                // 界面上没有任何地方能把它们区分开（用户只会觉得"坏了"）。现在选目标就是开，
                // 选「不看目标」就是关，一个真相源。
                // 空目标仍然不生效：它不该把整张图变灰（新库常见）。
                val goalActive = goalId != null && goalWeights.isNotEmpty()
                val lineAlpha = if (prog.isRunning) 0.12f else 1f
                // 新中心从**它原来的屏幕位置**飞进来：你点的那个节点从手指按住的地方滑到正中。
                // 这是「从哪来」的另一半。之前中心是直接画在 (cx, cy) 的，所以点下去像换了一张图。
                val centerPt = run {
                    val f = pl?.positions?.get(center)
                    if (f != null && p < 1f) {
                        Offset(px(f.x + (l.cx - f.x) * p), px(f.y + (l.cy - f.y) * p))
                    } else {
                        Offset(px(l.cx), px(l.cy))
                    }
                }

                // 0) 离场的邻居：淡出 + 微缩。**不许瞬间消失**——那一下最像网页。
                //    画在最底层，所以新邻居会盖在它们上面。
                if (pl != null && p < 1f) {
                    val fade = 1f - p
                    // 旧内容朝**反方向**滑出：和新内容从目标侧滑入合起来，就是一次整体平移
                    val slideOut = (panDelta ?: Offset.Zero) * (-p)
                    // 旧中心没变成新邻居（边太弱被裁、或者方向不对）：它也得走。
                    // 从正中缩小淡出，而不是凭空消失——它是「你刚才在读的那个」。
                    val pc = prevCenter
                    if (pc != null && !l.positions.containsKey(pc)) {
                        val cb0 = pl.centerBox
                        val sc0 = 0.94f + 0.06f * fade
                        val c0 = Offset(px(pl.cx), px(pl.cy)) + slideOut
                        drawNode(
                            bc = bc,
                            center = c0,
                            w = px(cb0.w) * sc0,
                            h = px(cb0.h) * sc0,
                            // 它在离场路上，但仍是「刚才那个中心」——沿用专属色最连贯
                            relColor = bc.centerRing,
                            candidate = false,
                            yours = false,
                            alpha = fade,
                            showStatus = layers.status,
                        )
                        drawLines(
                            prevCenterLines.orEmpty(),
                            c0,
                            px(cb0.lineHeight) * sc0,
                            bc.textStrong.copy(alpha = fade),
                        )
                    }
                    for ((t, pp) in pl.positions) {
                        if (l.positions.containsKey(t) || t == center) continue
                        val b = pl.boxes[t] ?: continue
                        val sc = 0.94f + 0.06f * fade
                        val c = Offset(px(pp.x), px(pp.y)) + slideOut
                        drawLine(
                            color = bc.jump.copy(alpha = fade * 0.45f * lineAlpha),
                            start = centerPt,
                            end = c,
                            strokeWidth = 1.2f.dp.toPx(),
                        )
                        drawNode(
                            bc = bc,
                            center = c,
                            w = px(b.w) * sc,
                            h = px(b.h) * sc,
                            relColor = pl.edges.firstOrNull { it.to == t }?.type
                                ?.let { bc.relation(it) } ?: bc.jump,
                            candidate = nodes.firstOrNull { it.title == t }?.status == NodeStatus.CANDIDATE,
                            yours = nodes.firstOrNull { it.title == t }?.status == NodeStatus.YOURS,
                            alpha = fade,
                            showStatus = layers.status,
                        )
                        drawLines(
                            prevLineLayouts[t].orEmpty(),
                            c,
                            px(b.lineHeight) * sc,
                            bc.text.copy(alpha = fade),
                        )
                    }
                }

                // 1) 连线：**按边类型着色**（S11）。以前只按「三桶」（父/子/跳）上色，
                //    Base/Use/Mention 全被压成同一种灰——强类型系统在界面上等于不存在。
                // 边的两端由布局给出（S87）：depth=1 时全是「中心 → 邻居」，与旧行为一致；
                // 多层时是树形（子接父），所以这里不能再写死从 centerPt 起。
                for (e in l.edges) {
                    if (!l.positions.containsKey(e.to)) continue
                    val startPt = if (e.from == center) centerPt else l.positions[e.from]?.let { at(e.from) }
                        ?: centerPt
                    // 深层的线细一点：它们不是"你现在读的这一圈"，视觉后退一格
                    val deepLine = (l.depths[e.to] ?: 1) >= 2
                    // 图层「关系类型」关掉时：五色、粗细、虚线全部收成一条统一的淡灰线。
                    // 只关颜色不关粗细的话，矛盾仍是 2.4dp —— 图上还在用另一种语言说同一件事。
                    drawLine(
                        color = (if (layers.edgeTypes) bc.relation(e.type) else bc.jump)
                            .copy(alpha = lineAlpha * if (layers.edgeTypes) 1f else 0.55f)
                            .let { if (deepLine) it.copy(alpha = it.alpha * 0.7f) else it },
                        start = startPt,
                        end = at(e.to),
                        strokeWidth = (when {
                            !layers.edgeTypes -> 1.5f
                            // 矛盾最粗（要看得出冲突），Mention 最细且虚线（它是弱关系）
                            e.type == "Contradicts" -> 2.4f
                            e.type == "Mention" -> 1.2f
                            else -> 1.8f
                        }).let { if (deepLine) it * 0.8f else it }.dp.toPx(),
                        pathEffect = if (layers.edgeTypes && e.type == "Mention") {
                            PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))
                        } else {
                            null
                        },
                    )
                }

                // 2) 来路：**柔光，不是描边框**（S10-5）。
                //    原来是 2dp 紫描边 + 一条虚线连到中心，读起来像「多了一个选中态」外加一根辐条；
                //    现在改成三层同心柔光，没有描边、没有虚线——它只负责说「你从这儿过来的」。
                val fromTitle = from
                val ta = trailAlpha.value
                if (layers.trail && fromTitle != null && ta > 0.01f && l.positions.containsKey(fromTitle)) {
                    val fp = at(fromTitle)
                    val b = l.boxes.getValue(fromTitle)
                    val hw = px(b.w) / 2
                    val hh = px(b.h) / 2
                    // 外层最大最淡，内层贴着节点——叠起来才有「光」的层次
                    val layers = listOf(13f to 0.09f, 7f to 0.13f, 2f to 0.20f)
                    for ((padDp, a) in layers) {
                        val pad = padDp.dp.toPx()
                        drawRoundRect(
                            color = bc.trail.copy(alpha = a * ta),
                            topLeft = Offset(fp.x - hw - pad, fp.y - hh - pad),
                            size = Size((hw + pad) * 2, (hh + pad) * 2),
                            cornerRadius = CornerRadius(hh + pad),
                        )
                    }
                }

                // 3) 邻居节点（新冒出来的放大淡入，不是「啪」地出现）
                // 多层（S87）：遍历布局里的全部节点，不再只看 neighbors（那只有环 1）
                for (title in l.positions.keys) {
                    val c = at(title)
                    val b = l.boxes.getValue(title)
                    val node = nodes.firstOrNull { it.title == title }
                    val known = pl?.positions?.containsKey(title) == true
                    // 新邻居晚 15% 出场：先让老邻居开始动，视线才跟得上落点
                    val t = if (known) 1f else (((p - 0.15f) / 0.85f).coerceIn(0f, 1f))
                    val sc = 0.90f + 0.10f * t
                    // 目标模式（D27）：目标内的照常，目标外淡到 45%——**不是删掉**。
                    // 删掉会让人误判「这个节点是孤立的」；淡掉是「它在，但这次不背」。
                    // 目标模式只剩「淡出」这一种表达（S75b）：节点右上角不再画点。
                    // 二分之后一个点只能表示「这个节点里有句子在目标里」——那件事
                    // 标题下的「N 条」说得更清楚，而满图的点只会让人以为还有轻重之分。
                    val dim = if (goalActive && !goalWeights.containsKey(title)) 0.45f else 1f
                    // 诊断（S47）：空框/极窄框必须留痕，否则只能靠眼睛猜是哪个节点
                    if (b.lines.isEmpty() || b.lines.all { it.isBlank() } || b.w < 30f) {
                        com.qql2.condense.data.Diagnostics.append(
                            "脑图可疑空框 title=[$title] w=${b.w} lines=${b.lines.size} " +
                                "codes=${title.map { it.code }}",
                        )
                    }
                    val relType = l.edges.firstOrNull { it.to == title }?.type
                    val st = node?.status ?: NodeStatus.UNKNOWN
                    drawNode(
                        bc = bc,
                        center = c,
                        w = px(b.w) * sc,
                        h = px(b.h) * sc,
                        // 关系色取自这个节点的**入边类型**：环 1 是它与中心那条边，
                        // 深层是它与父那条边——正是决定它位置的那个关系。
                        relColor = bc.relation(relType),
                        candidate = st == NodeStatus.CANDIDATE,
                        yours = st == NodeStatus.YOURS,
                        alpha = t * dim,
                        showStatus = layers.status,
                    )
                    drawLines(
                        lineLayouts[title].orEmpty(),
                        c,
                        px(b.lineHeight) * sc,
                        bc.text.copy(alpha = t * dim),
                    )
                }

                // 3.5) 关系标签：白色药丸 + 类型文字。压在节点之上、中心之下。
                // 标签落点是静态布局算出来的，动画中端点在平移 → 它会悬在线旁边。
                // 解法不是"干脆不画"（那就丢了"其他元素照常动画"这一条），
                // 而是把**这条边中点的实时位移**补给它，让字跟着线走。
                if (layers.edgeLabels && p >= 0.35f) {
                    for ((title, lp) in labelLayouts) {
                        val (pos, tl, w) = lp
                        var c = Offset(px(pos.x), px(pos.y))
                        if (p < 1f) {
                            val e = l.edges.firstOrNull { it.to == title }
                            val fromTitle = e?.from
                            val nowFrom = if (fromTitle == null || fromTitle == center) {
                                centerPt
                            } else {
                                l.positions[fromTitle]?.let { at(fromTitle) } ?: centerPt
                            }
                            val nowTo = at(title)
                            val staticFrom = if (fromTitle == null || fromTitle == center) {
                                Offset(px(l.cx), px(l.cy))
                            } else {
                                l.positions[fromTitle]
                                    ?.let { Offset(px(it.x), px(it.y)) } ?: Offset(px(l.cx), px(l.cy))
                            }
                            val staticTo = l.positions[title]
                                ?.let { Offset(px(it.x), px(it.y)) } ?: nowTo
                            // 边中点的实时位移 = 两端位移的平均
                            c += ((nowFrom + nowTo) - (staticFrom + staticTo)) * 0.5f
                        }
                        val bw = px(w) / 2
                        val bh = tl.size.height / 2 + px(2f)
                        drawRoundRect(
                            color = labelBg.copy(alpha = 0.82f * p),
                            topLeft = Offset(c.x - bw, c.y - bh),
                            size = Size(bw * 2, bh * 2),
                            cornerRadius = CornerRadius(px(4f)),
                        )
                        drawText(
                            textLayoutResult = tl,
                            topLeft = Offset(c.x - tl.size.width / 2f, c.y - tl.size.height / 2f),
                            color = bc.relation(
                                l.edges.firstOrNull { it.to == title }?.type
                                    ?: neighbors.firstOrNull { it.title == title }?.edgeType,
                            ).copy(alpha = p),
                        )
                    }
                }

                // 4) 中心（最后画，压在最上层）
                val cb = l.centerBox
                // 落定光晕：一圈从中心扩出去、同时淡掉的光。切换中心时「像换了个地方」的
                // 突兀感主要来自「没有任何过渡证据」，这一圈就是那个证据。
                val pv = pulse.value
                if (pv < 1f) {
                    val grow = 1f + pv * 0.20f
                    val a = (1f - pv) * 0.28f
                    drawRoundRect(
                        color = bc.accent.copy(alpha = a),
                        topLeft = Offset(centerPt.x - px(cb.w) * grow / 2, centerPt.y - px(cb.h) * grow / 2),
                        size = Size(px(cb.w) * grow, px(cb.h) * grow),
                        cornerRadius = CornerRadius(17.dp.toPx()),
                        style = Stroke(width = 3.dp.toPx()),
                    )
                }
                // 中心自己也从 0.97 回弹到 1：和光晕同一个节拍，才像「落定」而不是「换了一张图」
                val cs = 1f - 0.03f * (1f - pv)
                val cw = px(cb.w) * cs
                val ch = px(cb.h) * cs
                val tl = Offset(centerPt.x - cw / 2, centerPt.y - ch / 2)
                val sz = Size(cw, ch)
                // 中心**不淡化**：它是你正在读的那个节点，压暗到 45% 就直接看不清了
                // （第一版这么干过，中心标题变成一团暗紫）。目标外这件事在中心上不表达——
                // 你正在读它，它当然在这次目标里（S75b 连点都不画了）。
                val cDim = 1f
                drawRoundRect(bc.centerBg.copy(alpha = cDim), tl, sz, CornerRadius(15.dp.toPx() * cs))
                // 中心用**专属描边色**（S93）：它不是「与谁的关系」，它是「你正在读的那一个」。
                // 五个关系色相全占满之后，唯一还能一眼认出来的做法是不玩色相、玩对比——
                // 浅色主题近黑、深色主题近白。
                // 状态仍由线型说：候选虚线、正式实线（和邻居同一套语法）。
                val cStatus = nodes.firstOrNull { it.title == center }?.status ?: NodeStatus.UNKNOWN
                val cStroke = bc.centerRing
                val cDashed = layers.status && cStatus == NodeStatus.CANDIDATE
                drawRoundRect(
                    cStroke.copy(alpha = cDim), tl, sz, CornerRadius(15.dp.toPx() * cs),
                    style = Stroke(
                        width = 2.5f.dp.toPx(),
                        pathEffect = if (cDashed) {
                            PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 5.dp.toPx()))
                        } else {
                            null
                        },
                    ),
                )
                // 「你的」在中心保留第二道内圈：双圈是这个状态的形状语言，不该因为「在中心」而丢
                if (layers.status && cStatus == NodeStatus.YOURS) {
                    val inset = 3.dp.toPx()
                    drawRoundRect(
                        cStroke.copy(alpha = 0.5f),
                        Offset(tl.x + inset, tl.y + inset),
                        Size(sz.width - inset * 2, sz.height - inset * 2),
                        CornerRadius(13.dp.toPx()),
                        style = Stroke(width = 1f.dp.toPx()),
                    )
                }
                drawLines(centerLines, centerPt, px(cb.lineHeight) * cs, bc.centerText.copy(alpha = cDim))

                // 5) 按压光晕（S28）：最后画 = 压在最上层，连中心也压得过。
                //    用户按的可能是任何一个节点，这一圈必须出现在**他按下的那一个**上。
                val pt = pressTitle
                val glow = pressGlow.value
                if (pt != null && glow > 0.01f) {
                    val pb = if (pt == center) l.centerBox else l.boxes[pt]
                    if (pb != null && (pt == center || l.positions.containsKey(pt))) {
                        val pc2 = if (pt == center) centerPt else at(pt)
                        val grow = 1f + 0.06f * glow
                        val w = px(pb.w) * grow
                        val h = px(pb.h) * grow
                        drawRoundRect(
                            color = bc.accent.copy(alpha = 0.55f * glow),
                            topLeft = Offset(pc2.x - w / 2, pc2.y - h / 2),
                            size = Size(w, h),
                            cornerRadius = CornerRadius(17.dp.toPx()),
                            style = Stroke(width = 2f.dp.toPx()),
                        )
                    }
                }
            }

            // 二次确认（S94）。云团只是背景，点它不该直接把视图搬走——
            // 那是一次「毫无预警的空间跳跃」，用户会失去"我刚才在哪"。
            // 所以点云 → 先说清楚那是哪一团、多大、从谁进去 → 再走。
            val pick = cloudPick
            if (pick != null) {
                val target = parts.getOrNull(pick.partIndex)
                AlertDialog(
                    onDismissRequest = { cloudPick = null },
                    title = {
                        Text(
                            if (pick.rest) "还有几小团节点" else "另一团节点",
                            style = MaterialTheme.typography.titleMedium,
                        )
                    },
                    text = {
                        Text(
                            if (pick.rest) {
                                "另外 ${pick.count} 个节点分散在几个小团里，和你现在读的这团不相连。" +
                                    "从最大的那团里的「${target?.hub.orEmpty()}」进去。"
                            } else {
                                "这团有 ${pick.count} 个节点，和你现在读的这团不相连。" +
                                    "从「${target?.hub.orEmpty()}」进去，能看见它的结构。"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                cloudPick = null
                                // 落点用团里的枢纽：它是这一团里最像"中心"的那个，
                                // 一进去就能看见这团的大部分结构，而不是掉在一个只有一条边的末端。
                                if (target != null && target.hub != center) {
                                    Haptics.segmentTick(hapticView)
                                    from = center
                                    prevCenter = center
                                    center = target.hub
                                }
                            },
                        ) { Text("过去") }
                    },
                    dismissButton = {
                        TextButton(onClick = { cloudPick = null }) { Text("留在这") }
                    },
                )
            }

            // 目标模式（S77）的入口在**画布外面**（见上面 Column 的 GoalRail）。
            // 第一版是浮在左上角的一枚胶囊：那里是脑图布局里"最空的一块"——这个假设只在
            // 邻居少的时候成立。邻居一多，换行带从画布顶端铺下来，左上角立刻被填满，
            // 胶囊就和节点叠在一起了。入口从这个 Box 里搬出去之后，这条约束彻底消失。

    // ── 下一个候选（S115）的派生数据 ──
    //
    // 放在这里而不是最上面：它要用 `layout`（视野里到底画了哪些节点），
    // 而 layout 是管线后面才算出来的。
    val centerStatus = nodes.firstOrNull { it.title == center }?.status
    /** 已认可 = 不是候选。中心还在审的时候不催人跳走。 */
    val centerApproved = centerStatus != null && centerStatus != NodeStatus.CANDIDATE
    val componentOf = remember(parts) {
        HashMap<String, Int>().also { m ->
            parts.forEachIndexed { i, pt -> pt.titles.forEach { m[it] = i } }
        }
    }
    val componentSizes = remember(parts) { parts.mapIndexed { i, pt -> i to pt.titles.size }.toMap() }
    /** 距中心的跳数：三层里同层之间靠它定「先看哪个」，标题只是最后的兜底。 */
    val distFromCenter = remember(center, adjacency) {
        val d = HashMap<String, Int>()
        d[center] = 0
        val q = ArrayDeque(listOf(center))
        while (q.isNotEmpty()) {
            val t = q.removeFirst()
            val step = d.getValue(t) + 1
            for (n in adjacency[t].orEmpty()) {
                val to = n.first
                if (to !in d) { d[to] = step; q.add(to) }
            }
        }
        d
    }
    val candidatesAll = remember(nodes) {
        nodes.filter { it.status == NodeStatus.CANDIDATE }.mapTo(HashSet()) { it.title }
    }
    val candidatesInGoal = remember(nodes, scope) { scope.filter { it in candidatesAll }.toHashSet() }
    var confirmPick by remember { mutableStateOf<NextCandidate?>(null) }
    val nextPick = remember(center, candidatesAll, candidatesInGoal, layout, componentOf, distFromCenter) {
        pickNextCandidate(
            center = center,
            candidatesInGoal = candidatesInGoal,
            candidatesAll = candidatesAll,
            visible = layout?.positions?.keys.orEmpty() - center,
            component = componentOf,
            dist = distFromCenter,
            componentSize = componentSizes,
        )
    }

            // ── 下一个候选（S115）────────────────────────────────────────────
            //
            // 提取会产出一堆「候选」节点，而审它们的方式是一个个点开看图。
            // 原来的入口是「搜索」——可用户恰恰不知道还有哪些没审。这个按钮就是
            // 「不用想、不用找，点一下到下一个」。
            //
            // 三条设计约束：
            // 1. **只在当前中心已认可时出现**：认可是「这张图我读完了」的动作，
            //    还没认可就催你走，只会打断；
            // 2. 三层优先（视野内 → 同一连通团 → 别的团），跳得越远代价越大，
            //    见 brain/NextCandidate.kt；
            // 3. **只有第三层要确认**：前两层还在同一片知识里，换一次中心而已。
            if (centerApproved) {
                val pool = if (candidatesInGoal.isNotEmpty()) candidatesInGoal else candidatesAll
                if (nextPick != null && pool.isNotEmpty()) {
                    // S132：主引导按钮落在拇指弧最低点（屏幕下方中间），不再贴角——
                    // 贴角是拇指要伸直才够得到的地方，而这是脑图页唯一的「下一步」。
                    // 确认气泡跟着居中，文字不会顶着屏幕边。
                    Column(
                        Modifier
                            .align(Alignment.BottomCenter)
                            // 抬到底部那排胶囊之上：它是独立动作，不和「全图/搜索/显示」混
                            .navigationBarsPadding()
                            .padding(bottom = 54.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        // 换连通团 / 出目标：先说清「要去哪、为什么」，再让用户决定。
                        // 不用遮罩弹窗——图还看得见，才好判断要不要离开它。
                        confirmPick?.let { c ->
                            Column(
                                Modifier
                                    .padding(bottom = 8.dp)
                                    .widthIn(max = 268.dp)
                                    .background(Surface2.card(), Rd.card)
                                    .padding(12.dp),
                            ) {
                                // 标题与节点名合成一句（少字原则）：原来「目标内已经没有待审候选了」
                                // +「「X」（不在当前目标内）」是同一件事说两遍。
                                Text(
                                    if (c.outsideGoal) "「${c.title}」不在当前目标内"
                                    else "「${c.title}」与这张图不相连",
                                    style = Ty.caption(),
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 2,
                                )
                                Spacer(Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    TextButton(
                                        onClick = {
                                            Haptics.tick(hapticCtx)
                                            confirmPick = null
                                            from = center
                                            prevCenter = center
                                            center = c.title
                                        },
                                        contentPadding = ButtonDefaults.TextButtonContentPadding,
                                    ) { Text("跳过去", style = Ty.caption(), fontWeight = FontWeight.Medium) }
                                    TextButton(
                                        onClick = { confirmPick = null },
                                        contentPadding = ButtonDefaults.TextButtonContentPadding,
                                        colors = ButtonDefaults.textButtonColors(
                                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        ),
                                    ) { Text("留在这", style = Ty.caption()) }
                                }
                            }
                        }
                        ActionPill(
                            // 带上「还剩几个」：一个只写「下一个」的按钮，点完不知道还有多远
                            text = "下一个候选 · ${pool.size}",
                            tone = PillTone.PRIMARY,
                            onClick = {
                                val t = nextPick ?: return@ActionPill
                                if (t.needsConfirm) {
                                    Haptics.tick(hapticCtx)
                                    confirmPick = t
                                } else {
                                    Haptics.confirm(hapticView)
                                    confirmPick = null
                                    from = center
                                    prevCenter = center
                                    center = t.title
                                }
                            },
                        )
                    }
                }
            }

            // 底部信息区：图例 + 「还有 N 个未展开」，**竖着排**。
            // 第一版图例在 BottomStart、未展开文字在 BottomCenter，两者在同一行上撞成一团。
            // 底部这一行**只有一个容器**（S103）。
            // 以前左列（图例/未展开计数）和右下那排胶囊是 Box 里的两个兄弟，
            // 各自 wrap content、互不知道对方多宽，右边后画就直接盖在左边的字上——
            // 真机上是「3 层 · 双指张开看近一点」被「全图」胶囊压掉半行。
            // 现在左列 weight(1f)、右列 wrap，谁也不会压谁。
            Row(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
            Column(
                Modifier.weight(1f),
            ) {
            // 图例（S11/S21）：
            // 1) 整块由 `layers.legend` 控制，**默认关**——用户原话「下面这个图例太多了，
            //    而且显得莫名其妙」。图例是第一次见到这套编码时的辅助，熟了就是噪音。
            // 2) 打开时也不再是「五个色点 + 五个词」裸着摆：
            //    每行前面先写清它在讲什么（「线色 = 关系类型」），否则用户只能猜。
            // 3) 开关现在有进出场（S28）：图例是从左下「长」出来的一行字，
            //    硬出现会让人以为点错了什么东西。
            AnimatedVisibility(
                // S93：颜色现在也是**节点描边**的语义，所以它是常驻编码，不再跟着线色开关走
                visible = layers.legend,
                enter = fadeIn(tween(animSpeed.ms(MAP_BASE), easing = Motion.EASE)) +
                    expandVertically(tween(animSpeed.ms(MAP_BASE), easing = Motion.EASE)),
                exit = fadeOut(tween(animSpeed.ms(MAP_FAST), easing = Motion.EASE)) +
                    shrinkVertically(tween(animSpeed.ms(MAP_BASE), easing = Motion.EASE)),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 只列色点 + 名字，不写「边框与线色 = 与中心的关系」：
                    // 图上就那么几种颜色，图例摆出来本身就说明了对应关系。
                    EDGE_TYPES.map { it to edgeTypeName(it) }.forEach { (type, name) ->
                        Box(
                            Modifier
                                .size(6.dp)
                                .background(bc.relation(type), CircleShape),
                        )
                        Text(
                            name,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // 目标模式图例（D27 / S75b）：二分之后只有一条编码——「淡色 = 不在这次目标里」。
            // 点早就不画了，图例也就不该再提颜色。
            if (layers.legend && goalId != null && goalWeights.isNotEmpty()) {
                Text(
                    "淡色的节点 = 不在这次目标里",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }

            // 「还有 N 个未展开」删掉（少字原则）：它和右下角密度药丸挤在同一块，
            // 实际被压住大半；真要问「图上为什么少了节点」，密度药丸上的档位名
            // （标准/密/疏）已经回答了。裁剪是密度档的直接结果，不是独立信息。
            }

            // 右下角：一组图上的操作（S41 重排）。
            //
            // 改法：**缩放三格装进一个药丸**，它是一件事（「看多少」），
            // 不是"一个减号 + 一个数字 + 一个加号"三个独立物件；
            // 「搜索」「显示」用统一的 ActionPill，和知识库页那几个动作同一种形状。
            // 以前这里是 5 个松散的胶囊并排，右边缘参差不齐，扫一眼不知道哪些是一组。
            Row(
                Modifier.padding(start = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // 密度胶囊（S93）：一个控件表达「看多少」。
                // 以前这里是「− / 100% / +」三格——其中百分比还是个第三个按钮（点了回标准）。
                // 现在三颗刻度点就是那三档，点整枚胶囊循环。双指捏合改的是**同一个状态**，
                // 所以手势和这里从来不是两个功能，只是一件事的两个入口。
                LevelPill(
                    level = if (debug) level else level.clamped(maxDepth),
                    debug = debug,
                    onClick = {
                        Haptics.segmentTick(hapticView)
                        level = level.cycle(debug)
                    },
                )
                // 搜索（S40）：孤立节点在图上永远画不出来，这是它们唯一的入口。
                // S167：改成图标——放大的玻璃杯是系统级的通用符号，比两个字更省地方，
                // 也不会在窄屏上把左边那枚密度胶囊挤扁。
                IconPill(
                    icon = Icons.Default.Search,
                    contentDescription = "搜索节点",
                    onClick = {
                        Haptics.tick(hapticCtx)
                        showSearch = true
                    },
                )
                IconPill(
                    icon = Icons.Default.Visibility,
                    contentDescription = "图上显示什么",
                    onClick = {
                        Haptics.tick(hapticCtx)
                        showLayers = true
                    },
                )
            }
            }

            // 搜索面板（S40 写好了实现，S50 才接上）。
            // 之前点「搜索」只把 `showSearch` 置 true，而这个状态**没有任何地方读**——
            // `BrainSearchSheet` 一行调用点都没有，所以按钮看起来完全没反应。
            if (showSearch) {
                BrainSearchSheet(
                    nodes = nodes,
                    current = center,
                    goalTitle = goalTitle,
                    goalNodeTitles = goalWeights.keys,
                    onPick = { title ->
                        showSearch = false
                        if (title != center) {
                            // 与点邻居走同一条路：先记来路再换中心，
                            // 否则穿梭动画会退化成「旧节点消失、新节点凭空出现」。
                            Haptics.segmentTick(hapticView)
                            from = center
                            prevCenter = center
                            center = title
                        }
                    },
                    onDismiss = { showSearch = false },
                )
            }
            if (showLayers) {
                LayersDialog(
                    layers = layers,
                    onChange = onLayersChange,
                    animSpeed = animSpeed,
                    onAnimSpeed = onAnimSpeedChange,
                    onDismiss = { showLayers = false },
                )
            }

            // 详情抽屉必须是 Box 的**最后一个**子节点。
            // 第一版把它放在「还有 N 个未展开」之前，结果那行字画在抽屉上面——
            // Compose 没有 z-index 的概念，后组合的就是在上面。
            val sn = sheetNode
            if (sn != null) {
                // S82：收起后的抽屉**必须裁在内容区里**。
                //
                // `NodeSheet` 按 S32 的设计「收起不销毁」——`sheetNode` 还在、状态还在，
                // `slideUpFrom` 只把整块往下平移 `自身高度 + 24dp`，既不裁剪也不隐藏。
                // 那 24dp 余量正好落在底部导航栏那一带；Compose 不裁溢出子节点的绘制，
                // 于是抽屉表面从**半透明导航栏**（surfaceVariant @0.7）底下透出来，
                // 用户看到的就是「收回抽屉后导航栏多了一条淡白横条」。
                //
                // 这里做结构性保证：内容区之外的东西一律不画。抽屉仍在组合里、
                // 草稿和档位都不丢，S32 的语义一点没动；展开时抽屉本来就在边界内，
                // 只有它向下溢出的阴影被裁掉——那阴影本来也不该压到导航栏上。
                Box(
                    Modifier.fillMaxSize().clipToBounds(),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    NodeSheet(
                        node = sn,
                        relations = relationsOf(sn, nodes),
                        // 视口高度用本组件的（已经在顶栏之下），所以 topbarH 传 0：
                        // focus 档正好铺满这块区域，不会盖住顶部的分段切换。
                        viewportHeightPx = size.height.toFloat(),
                        topbarHeightPx = 0f,
                        onClose = { sheetVisible = false },
                        visible = sheetVisible,
                        initialTab = sheetInitialTab,
                        openProgress = sheetPull,
                        goalId = goalId,
                        goalTitle = goalTitle,
                        goalItemIds = activeGoal?.items?.get(sn.title)?.toSet().orEmpty(),
                        goalItemsByNode = activeGoal?.items?.mapValues { it.value.toSet() }.orEmpty(),
                        // S254：整节点在不在目标里（含 legacy 待展开）+ 各条目的归属来源状态
                        goalNodeInGoal = activeGoal?.inGoal(sn.title) == true,
                        goalMarksByNode = activeGoal?.marks.orEmpty(),
                        actions = actions.copy(
                            // 改名后中心切到新名字、抽屉跟过去：旧 title 已经不存在了
                            onRenamed = { newTitle ->
                                center = newTitle
                                pendingOpen = newTitle // 快照刷新后再打开
                            },
                        ),
                        allNodes = nodes,
                        onHandoffToAgent = onHandoffToAgent,
                        // 详情里的「⋯」与长按节点打开同一个菜单（S166）
                        onMore = { actionNode = sn },
                        onJumpToNode = { title ->
                            // 只有全库里真有这个节点才跳：关系可能指向一个还没生成的占位名。
                            if (nodes.any { it.title == title }) {
                                if (title != center) {
                                    from = center
                                    prevCenter = center
                                    center = title
                                }
                                // 抽屉换绑到新节点并收起：收起是为了让出画面看穿梭动画，
                                // 换绑是为了下次拉开看到的是「刚跳过去的那个」，不是旧的。
                                sheetNode = nodes.firstOrNull { it.title == title }
                                sheetVisible = false
                            }
                        },
                    )
                }
            }

            // 更多菜单（S166）。它是 Dialog 宿主（见 CondenseSheet），
            // 所以放在详情抽屉之后就能盖在它上面——关掉一层回到上一层，层级自然。
            val an = actionNode
            if (an != null) {
                NodeActionSheet(
                    node = an,
                    relations = relationsOf(an, nodes),
                    onDismiss = { actionNode = null },
                    onOpenDetail = {
                        actionNode = null
                        // 优先用快照里的那一个：菜单可能开着很久，节点已经被改过
                        openSheet(nodes.firstOrNull { it.title == an.title } ?: an)
                    },
                    onOpenCopySettings = { showCopySettings = true },
                    // 目标归属（S271）：与抽屉里那枚规模胶囊**同一份写入**
                    // （actions.setGoalWeight：整节点 2 = 进来、0 = 移出，写完 reload）。
                    // 状态用 Goal.inGoal 那一处口径（items 非空或 legacy ≥ 2），
                    // 不在这里再判一遍"算不算在目标里"。
                    inGoal = activeGoal?.inGoal(an.title),
                    onToggleGoal = { next ->
                        actions.setGoalWeight(an, if (next) 2 else 0)
                    },
                    // 改名（S175）：与详情抽屉同一个实现。视图跟不跟走取决于这个节点
                    // 是不是用户当前看的那一个——长按邻居改名，不该把画面抢过去。
                    onRename = actions.rename,
                    onRenamed = { newTitle ->
                        actionNode = null
                        if (center == an.title) center = newTitle
                        // 抽屉正开在这个节点上：换绑到新名字（旧文件已经不存在）
                        if (sheetNode?.title == an.title) {
                            pendingOpen = newTitle
                        }
                    },
                )
            }
            if (showCopySettings) {
                CopySettingsSheet(onDismiss = { showCopySettings = false })
            }
        }
    }
}


/**
 * 节点框：填充 + 描边。描边只讲**状态**，不讲别的——
 * v0.9.39 定下的纪律：一个视觉通道只承载一个维度。
 * 候选虚线 / 正式实线 / 你的双圈；颜色一律取 [BrainColors.status]（S48），
 * 与抽屉、数据页的圆点是同一个值。
 */

/* 边类型 → 颜色已收进 Theme.kt 的 BrainColors.relation()（S48）。
 * 原来这份 private when 只活在脑图一个文件里，抽屉和复习卡根本取不到，
 * 于是同一条 Base 关系在脑图是蓝线、在抽屉是主题紫。 */

private fun DrawScope.drawNode(
    bc: BrainColors,
    center: Offset,
    w: Float,
    h: Float,
    /**
     * **与中心的关系色**（S93）。这是节点描边颜色的唯一语义。
     *
     * 换掉原来的状态色：位置已经在说「父上 / 子下 / 关联左右」，颜色再说一遍同一件事
     * 是重复；而「这条边是父话题还是只是被提及」恰恰是位置说不出来的。状态让位给线型。
     */
    relColor: Color,
    /** 候选 = 虚线。**状态的唯一编码是线型**，不再占颜色通道。 */
    candidate: Boolean,
    /** 「你的」= 双圈（形状通道，与颜色无关）。 */
    yours: Boolean,
    alpha: Float,
    /**
     * 图层「节点状态」关掉时传 false：不再用虚线/双圈讲状态。
     * 颜色仍跟关系走——关系是这个图的主语，不该被状态开关连坐。
     */
    showStatus: Boolean = true,
) {
    val capR = h / 2f
    val r = CornerRadius(if (capR > 18.dp.toPx()) 13.dp.toPx() else 17.dp.toPx())
    val topLeft = Offset(center.x - w / 2, center.y - h / 2)
    val size = Size(w, h)
    drawRoundRect(bc.nodeBg.copy(alpha = alpha), topLeft, size, r)

    val stroke = if (showStatus) relColor else bc.jump.copy(alpha = 0.35f)
    val dashed = showStatus && candidate
    drawRoundRect(
        color = stroke.copy(alpha = alpha),
        topLeft = topLeft,
        size = size,
        cornerRadius = r,
        style = Stroke(
            width = 1.5f.dp.toPx(),
            pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())) else null,
        ),
    )
    if (showStatus && yours) {
        // 「你的」= 双圈：内缩一道淡一点的线。颜色跟随关系色，否则又变成第二个色相通道
        val inset = 3.dp.toPx()
        drawRoundRect(
            color = relColor.copy(alpha = alpha * 0.55f),
            topLeft = Offset(topLeft.x + inset, topLeft.y + inset),
            size = Size(size.width - inset * 2, size.height - inset * 2),
            cornerRadius = r,
            style = Stroke(width = 1.dp.toPx()),
        )
    }
}

/** 多行标题居中：行高由布局给（16/19），不能靠字形高度堆——那会让两行标题错位。 */
private fun DrawScope.drawLines(
    lines: List<TextLayoutResult>,
    center: Offset,
    lineHeight: Float,
    color: Color,
) {
    if (lines.isEmpty()) return
    val total = lineHeight * lines.size
    lines.forEachIndexed { i, tl ->
        val ly = center.y - total / 2 + lineHeight * (i + 0.5f)
        drawText(
            textLayoutResult = tl,
            topLeft = Offset(center.x - tl.size.width / 2f, ly - tl.size.height / 2f),
            color = color,
        )
    }
}

/**
 * 脑图的**目标导轨**（S78）。画布之上、常驻一行。
 *
 * ## 为什么从「角落一枚胶囊」改到这里
 *
 * 第一版是浮在画布左上角的胶囊，理由是「左上角是脑图布局里最空的一块」。
 * 那个假设只在邻居少的时候成立：`BrainLayout` 是**换行带**布局，从画布顶端
 * （`EDGE_T` = 48dp）开始一行行铺下来，邻居一多，左上角立刻被填满——
 * 于是胶囊和节点叠在一起。这不是某一次的回退，是结构必然。
 *
 * 把入口移到画布之外后：**画布只剩图和它自己的操作件**，
 * 「压在节点上」在结构上不可能发生，而不再是"调个位置碰运气"。
 *
 * ## 三个设计决定
 *
 * **1. 不再有展开态。** 以前是「点胶囊 → 长出一条横排 → 再点目标」，两步；
 * 现在目标自己就是一行 chip，一步。顺带解决了最丑的那一幕：展开面板是一块
 * 盖住半张图的实色板（不实就读不清底下的线），点开的那一瞬间图就瞎了。
 *
 * **2. 前面加一个「目标」标签。** 单独一枚「全部」说不清是"全部什么"——
 * 全部节点？全部目标？标签是三个字成本，换掉一次误解。
 *
 * **3. 「管理…」钉在最右。** 它不是目标，是一件动作。跟着列表横向滚出去之后，
 * 想新建目标就得先滑一下找它——这个成本在每次建目标时都要付。
 *
 * 选中态即模式态：选中的那枚是主色淡底 + 主色字，一眼看得出「现在在看哪个目标」，
 * 不用点开确认（这正是以前最缺的一条：角标不出现时，说不清是没选目标还是图层被关）。
 */
@Composable
private fun GoalRail(
    goals: List<Goal>,
    goalId: String?,
    onSelect: (String?) -> Unit,
    onManage: () -> Unit,
) {
    val scroll = rememberScrollState()
    // 右端渐隐：目标名比一行宽是常态（标题动辄十几个字），
    // 直接裁会在半个汉字上断开，看着像界面坏了。渐隐同时告诉人「右边还有」。
    val more = remember { derivedStateOf { scroll.value < scroll.maxValue } }
    val bg = MaterialTheme.colorScheme.background
    val view = LocalView.current
    val ctx = LocalContext.current
    // 切目标是「换了一整张图的画法」，不是点了个按钮：给一段分段切换的触感，
    // 和顶部分页、脑图切中心同一档（S26 的语义分级）
    fun pick(id: String?) {
        if (id == goalId) return
        Haptics.segmentTick(view)
        onSelect(id)
    }
    Row(
        Modifier
            .fillMaxWidth()
            // 顶部安全区（状态栏 ∪ 挖孔）：这一行现在是页面的第一条内容，
            // 不自己避让就会顶进摄像头里
            .padding(top = topSafeInset())
            .padding(start = 12.dp, end = 12.dp, top = 7.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "目标",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f)) {
            Row(
                Modifier.horizontalScroll(scroll),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GoalPickChip("全部", selected = goalId == null) { pick(null) }
                goals.forEach { g ->
                    GoalPickChip(
                        g.title.let { if (it.length > 10) it.take(10) + "…" else it },
                        selected = g.id == goalId,
                    ) { pick(g.id) }
                }            }
            if (more.value) {
                // 外层 matchParentSize：**不参与父盒子的测量**。
                // 直接给渐变块写 fillMaxHeight 会被当成"无限高"，把整行撑成一屏（真踩到）。
                Box(Modifier.matchParentSize()) {
                    Box(
                        Modifier
                            .align(Alignment.CenterEnd)
                            .width(22.dp)
                            .fillMaxHeight()
                            .background(
                                Brush.horizontalGradient(listOf(Color.Transparent, bg)),
                            ),
                    )
                }
            }
        }
        Spacer(Modifier.width(6.dp))
        // 文案固定写「管理…」：新建/删除/AI 起草都在那儿，
        // 只写「＋」用户得先猜它是新建还是更多
        GoalPickChip("管理…", selected = false, tone = MaterialTheme.colorScheme.primary) {
            Haptics.tick(ctx)
            onManage()
        }
    }
}

@Composable
private fun GoalPickChip(
    label: String,
    selected: Boolean,
    tone: Color? = null,
    onClick: () -> Unit,
) {
    // 未选中不再用实心 surfaceVariant：一整行实心块会把这一条横带压得很重，
    // 像工具栏。描边在这个位置更准——它是「可选项」，不是「按钮」。
    //
    // 边色用 onSurfaceVariant 而不是 outline：outline 在两套主题里差得太远
    // （深色 #3B3648 / 浅色 #D8D4E4），浅色下那圈边几乎看不见。
    val stroke = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.30f)
    if (tone != null) {
        // 「管理…」是一枚按钮（会弹出抽屉），不是筛选项：一排 chip 里保持同一个骨架，
        // 只靠字色（主色）区分「这是动作，不是目标」。
        AssistChip(
            onClick = onClick,
            label = { Text(label, style = MaterialTheme.typography.labelMedium) },
            shape = Rd.pill,
            colors = AssistChipDefaults.assistChipColors(labelColor = tone),
            border = AssistChipDefaults.assistChipBorder(enabled = true, borderColor = stroke),
        )
    } else {
        FilterChip(
            selected = selected,
            onClick = onClick,
            label = { Text(label, style = MaterialTheme.typography.labelMedium) },
            shape = Rd.pill,
            colors = FilterChipDefaults.filterChipColors(
                containerColor = Color.Transparent,
                labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ),
            border = FilterChipDefaults.filterChipBorder(
                enabled = true,
                selected = selected,
                borderColor = stroke,
                selectedBorderColor = Color.Transparent,
            ),
        )
    }
}

/**
 * 「图上显示什么」（S20）。
 *
 * 五个开关对应图上五个编码通道。**不是开关一堆装饰**：每一条都对应一类信息，
 * 关掉之后图的读法会变（例如关掉「关系类型」，边就只剩「有没有连着」）。
 * 所以每一行都给一句人话说明，而不是光一个 Switch。
 */
@Composable
private fun LayersDialog(
    layers: BrainLayers,
    onChange: (BrainLayers) -> Unit,
    animSpeed: AnimSpeed,
    onAnimSpeed: (AnimSpeed) -> Unit,
    onDismiss: () -> Unit,
) {
    // 弹窗 → 抽屉（S32）：开关一拨就要看图上变化，弹窗正好把图盖住了一半。
    CondenseSheet(
        title = "图上显示什么",
        onDismiss = onDismiss,
        headerActions = {
            TextButton(onClick = {
                onChange(BrainLayers.DEFAULT)
                onAnimSpeed(AnimSpeed.DEFAULT)
            }) { Text("恢复默认") }
        },
    ) {
            Column(Modifier.padding(horizontal = 18.dp)) {
                // 这句已经写在抽屉副标题里了，正文不再重复一遍
                LayerRow(
                    "节点状态",
                    "候选虚线 / 正式实线 / 你的双圈。颜色不归它管——边框颜色跟关系走",
                    layers.status,
                ) { onChange(layers.copy(status = it)) }
                // 「目标标记」这一行删掉了（S77）。
                // 它和左上角那枚目标胶囊是同一个东西的两个开关：胶囊负责"看哪个目标"，
                // 这里负责"要不要画目标信息"。结果就是角标点不见了的时候，
                // 用户得同时检查两处——而界面上没有任何提示告诉他还有第二处。
                // 现在是：**选了目标就画，选「全部」就不画**，一个真相源。
                LayerRow(
                    "连线分色",
                    "连线也按关系上色，矛盾最粗、提及虚线（节点边框始终带关系色）",
                    layers.edgeTypes,
                ) { onChange(layers.copy(edgeTypes = it)) }
                LayerRow(
                    "关系标签",
                    "连线中点的「上下级 / 使用」文字",
                    layers.edgeLabels,
                ) { onChange(layers.copy(edgeLabels = it)) }
                LayerRow(
                    "来路",
                    "你刚才从哪个节点过来的柔光",
                    layers.trail,
                ) { onChange(layers.copy(trail = it)) }
                LayerRow(
                    "图例",
                    "左下角那两行说明",
                    layers.legend,
                ) { onChange(layers.copy(legend = it)) }
                Hairline()
                SpeedRow(speed = animSpeed, onNext = { onAnimSpeed(animSpeed.next()) })
            }
    }
}

/**
 * 动画速度（S97）：三颗刻度点 + 当前档名，点整行循环换档。
 * 和「视野胶囊」同一个视觉语法，不额外发明一种控件。
 */
@Composable
private fun SpeedRow(speed: AnimSpeed, onNext: () -> Unit) {
    val ctx = LocalContext.current
    ListItem(
        onClick = {
            Haptics.tick(ctx)
            onNext()
        },
        trailingContent = {
            Row(
                Modifier
                    .clip(Rd.pill)
                    .background(Surface2.inset())
                    .padding(horizontal = 11.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                AnimSpeed.entries.forEach { s ->
                    Box(
                        Modifier
                            .size(4.dp)
                            .clip(CircleShape)
                            .background(
                                if (s == speed) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)
                                },
                            ),
                    )
                }
                Spacer(Modifier.width(6.dp))
                Text(speed.label, style = Ty.caption())
            }
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    ) {
        Text("动画速度", style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun LayerRow(
    title: String,
    desc: String,
    on: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    val ctx = LocalContext.current
    // 用 toggleable + 静态 ListItem，而不是 ListItem 的 checkable 重载（S179）。
    //
    // 那个重载会给"打开"的行铺一层**整行底色**（深色下是一块发灰的圆角板），
    // 抽屉背景本来就和页面同色，于是整页读起来是"黑底上几块灰砖"，不是 M3 的列表。
    // M3 的带开关列表项本来也不需要换底色：状态由 Switch 表达，行只负责命中区与读屏语义。
    // toggleable(value, role = Switch) 把「这一行是个开关」的语义补齐，
    // Switch 自己 onCheckedChange = null（不抢点击），整行只有一个目标。
    ListItem(
        modifier = Modifier.toggleable(
            value = on,
            role = Role.Switch,
            onValueChange = {
                Haptics.tick(ctx)
                onToggle(it)
            },
        ),
        trailingContent = { Switch(checked = on, onCheckedChange = null) },
        supportingContent = {
            Text(
                desc,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    ) {
        Text(title, style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * 视野胶囊（S95）：一枚控件表达「看多远」。
 *
 * 四颗刻度点 = 四档（标准 / 展开 / 紧凑 / 全图），当前档是一道短横。
 * 点整枚胶囊往远走一档，到头回到最近。
 *
 * S93 曾把「− / 百分比 / +」三个物件并成一枚胶囊，但那时**层数**仍是另一套
 * （双指捏合单独控制）。用户的原话是「用户就不用在意什么双指捏合和缩放了」——
 * 所以 S95 把层数和密度也并进同一条轴：手势和这枚胶囊动的是**同一个变量**。
 */
@Composable
private fun LevelPill(level: ViewLevel, debug: Boolean = false, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = Rd.pill,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Row(
            // 高度给到 40dp：它现在是一个人扛下整个「看多远」，热区要够
            Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            ViewLevel.visible(debug).forEach { l ->
                val on = l == level
                Box(
                    Modifier
                        .width(if (on) 12.dp else 4.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(
                            MaterialTheme.colorScheme.onSurfaceVariant
                                .copy(alpha = if (on) 0.85f else 0.28f),
                        ),
                )
            }
            Spacer(Modifier.width(7.dp))
            Text(
                level.label,
                style = Ty.caption(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/* ────────────────── 手势方向锁（S154） ────────────────── */

/**
 * 长按阈值（ms）。
 *
 * 比系统默认 500ms 略短：脑图上的长按只有一件事（开菜单），不需要和「选择文字」
 * 那种精细操作对齐。
 *
 * **必须是文件级常量**：定时器（LaunchedEffect）和手势循环两处都读它。
 * 两处各写一个字面量，迟早出现「震了但没上膛」或反过来。
 */
private const val LONG_PRESS_MS = 450L

/** 一次拖动在越过 touchSlop 时的定性结果。锁定之后本次手势不再改判。 */
internal enum class DragAxis {
    /** 横向为主：整程交给外层分页，脑图一个字都不碰。 */
    HORIZONTAL,

    /** 向上且纵向为主：拉抽屉。 */
    PULL,

    /** 纵向但朝下：既不是翻页方向也不是拉抽屉，交给别人。 */
    OTHER,
}

/**
 * 第一次越过 touchSlop 时的方向判定（纯函数，可单测）。
 *
 * 为什么不能每帧重算：右滑起步那几帧 dx 天然很小，手指只要带一点上移，
 * "up > slop" 就成立——于是这一程被判成拉抽屉并 consume，分页再也拿不到。
 * 一次手势只能有一种意图，判早了错、判晚了抢，所以只在**第一次**超阈值时判。
 *
 * @return null = 还没超过 slop，方向未定（继续看下一帧）
 */
internal fun lockDragAxis(dx: Float, dy: Float, slop: Float): DragAxis? {
    if (maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) <= slop) return null
    return when {
        kotlin.math.abs(dx) > kotlin.math.abs(dy) -> DragAxis.HORIZONTAL
        dy < 0f -> DragAxis.PULL
        else -> DragAxis.OTHER
    }
}
