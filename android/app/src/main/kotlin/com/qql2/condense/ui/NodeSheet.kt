package com.qql2.condense.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qql2.condense.brain.Relation
import com.qql2.condense.data.ApproveOutcome
import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.NodeStatus
import com.qql2.condense.data.SourceKind
import com.qql2.condense.haptic.Haptics
import com.qql2.condense.sheet.SheetHeights
import com.qql2.condense.sheet.SheetMath
import com.qql2.condense.sheet.Snap
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val KIND_LABEL = mapOf(
    SourceKind.AI_WRITTEN to "AI 新加",
    SourceKind.AI_INFERRED to "AI 推断",
    SourceKind.USER to "已认可",
    SourceKind.FUSED to "融合",
)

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
    /**
     * 认可。挂起函数是因为它真的会写盘——放到主线程上做文件 IO 会卡帧，
     * 而「点了没反应」比「卡一下」更糟，所以调用方负责切到 IO 线程。
     */
    onApprove: suspend (CondenseNode) -> ApproveOutcome = { ApproveOutcome.AlreadyFormal },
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

    LaunchedEffect(hs) {
        height.snapTo(hs[snap])
    }

    fun settle(target: Snap?) {
        if (target == null) {
            onClose()
            return
        }
        if (target != snap) Haptics.segmentTick(view)
        snap = target
        scope.launch {
            height.animateTo(
                hs[target],
                spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow),
            )
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height((height.value / density).dp),
        shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 3.dp,
        shadowElevation = 12.dp,
    ) {
        Column(Modifier.fillMaxSize()) {
            // ── 抓握条：唯一稳定可拖的区域（拖动期间只跟手，不判档）──
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(28.dp)
                    .draggable(
                        orientation = Orientation.Vertical,
                        state = rememberDraggableState { delta ->
                            // Compose 的 delta 向下为正；判据里向上为正，所以取负
                            dragDy += -delta
                            scope.launch {
                                height.snapTo(SheetMath.dragHeight(hs[snap], dragDy, hs))
                            }
                        },
                        onDragStopped = { velocityPxPerSec ->
                            val dy = dragDy
                            dragDy = 0f
                            // Compose 的 VelocityTracker 口径与 Web 版一致（100ms 窗口），
                            // 只是单位是 px/s。除以 1000 变成 px/ms，并翻转方向口径。
                            settle(SheetMath.resolveDrag(snap, dy, -velocityPxPerSec / 1000f, height.value, hs))
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .width(38.dp)
                        .height(4.dp)
                        .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f), CircleShape),
                )
            }

            // ── 标题行：也可以拖（单行头拖动，与抓握条同一条判据）──
            Row(
                Modifier
                    .fillMaxWidth()
                    .draggable(
                        orientation = Orientation.Vertical,
                        state = rememberDraggableState { delta ->
                            dragDy += -delta
                            scope.launch {
                                height.snapTo(SheetMath.dragHeight(hs[snap], dragDy, hs))
                            }
                        },
                        onDragStopped = { v ->
                            val dy = dragDy
                            dragDy = 0f
                            settle(SheetMath.resolveDrag(snap, dy, -v / 1000f, height.value, hs))
                        },
                    )
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(8.dp).background(statusColor(node.status), CircleShape))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        node.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${node.status.label} · ${node.statements.size} 条陈述 · ${relations.size} 条关系",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    "收起",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clickable { onClose() }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }

            Spacer(Modifier.height(6.dp))
            HorizontalDivider()
            ApproveBar(node, onApprove)
            DetailBody(node, relations)
        }
    }
}

/**
 * 认可条（S5）：抽屉里唯一会**改用户文件**的地方。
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
private fun ApproveBar(node: CondenseNode, onApprove: suspend (CondenseNode) -> ApproveOutcome) {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    // 本地状态：认可成功后立刻显示「正式」，不等快照重新加载。
    // 这不算乐观更新——写操作已经返回成功（文件已落盘），改成正式是事实。
    // key 用 title：换节点时重置，同一个节点重组时保留（否则快照一刷新就闪回「候选」）。
    var status by remember(node.title) { mutableStateOf(node.status) }
    var busy by remember(node.title) { mutableStateOf(false) }
    var msg by remember(node.title) { mutableStateOf<String?>(null) }
    var isError by remember(node.title) { mutableStateOf(false) }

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
                when (val r = onApprove(node)) {
                    is ApproveOutcome.Approved -> {
                        status = NodeStatus.FORMAL
                        Haptics.confirm(view)
                        isError = false
                        msg = if (r.edges > 0) "已认可 · 连 ${r.edges} 条关系一起" else "已认可"
                    }

                    ApproveOutcome.AlreadyFormal -> {
                        status = NodeStatus.FORMAL
                        isError = false
                        msg = "已经是「正式」了"
                    }

                    ApproveOutcome.AlreadyYours -> {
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

    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(7.dp).background(statusColor(status), CircleShape))
            Spacer(Modifier.width(8.dp))
            Text(status.label, style = MaterialTheme.typography.labelMedium, color = statusColor(status))
            Spacer(Modifier.weight(1f))
            if (status == NodeStatus.CANDIDATE) {
                Box(
                    Modifier
                        .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(999.dp))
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
        val m = msg
        if (m != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                m,
                style = MaterialTheme.typography.labelSmall,
                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
        }
    }
    HorizontalDivider()
}

@Composable
private fun DetailBody(node: CondenseNode, relations: List<Relation>) {
    // 三屏：陈述 / 关系 / 对话。复习卡（S5）之后接在这里。
    var tab by remember { mutableStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("陈述", "关系", "对话").forEachIndexed { i, label ->
                val on = tab == i
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    // clickable **在 padding 之前**：这样内边距算进命中区域。
                    // 反过来写的话，命中的只有文字本身的十几个像素——14sp 的「关系」
                    // 大概 40×18px ≈ 15×7dp，手指根本点不中（一次性点不中会以为是 bug）。
                    modifier = Modifier
                        .clickable { tab = i }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
        }
        HorizontalDivider()
        when (tab) {
            0 -> StatementList(node)
            1 -> EdgeList(relations)
            else -> ChatPane(node)
        }
    }
}

@Composable
private fun StatementList(node: CondenseNode) {
    val fn = node.statementFootnotes
    LazyColumn(Modifier.fillMaxSize()) {
        itemsIndexed(node.statements) { i, st ->
            val f = fn[st.footnoteId]
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${i + 1}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.width(18.dp),
                    )
                    KindBadge(f?.kind)
                    Spacer(Modifier.width(8.dp))
                    // 依据存在时用「question」那行做副标题：它是「这条陈述在回答什么」，
                    // 比 kind·at·by 对人更有意义。
                    Text(
                        f?.text?.lineSequence()?.firstOrNull()?.takeIf { it.isNotBlank() } ?: "",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(st.text, style = MaterialTheme.typography.bodyMedium)
                val cites = f?.citations?.size ?: 0
                if (cites > 0) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        "依据 $cites 处 · ${f?.by.orEmpty()}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        }
    }
}

@Composable
private fun KindBadge(kind: SourceKind?) {
    if (kind == null) return
    val (bg, fg) = when (kind) {
        SourceKind.AI_WRITTEN -> Color(0xFFEFEBFF) to Color(0xFF6A4BE0)
        SourceKind.AI_INFERRED -> Color(0xFFFFF3E0) to Color(0xFFB26A00)
        SourceKind.USER -> Color(0xFFE6F6EC) to Color(0xFF1F7A46)
        SourceKind.FUSED -> Color(0xFFE8F0FE) to Color(0xFF1F5FC0)
    }
    Box(
        Modifier.background(bg, RoundedCornerShape(5.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(KIND_LABEL[kind].orEmpty(), style = MaterialTheme.typography.labelSmall, color = fg)
    }
}

@Composable
private fun EdgeList(relations: List<Relation>) {
    if (relations.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("这个节点没有关系", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        itemsIndexed(relations) { _, r ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    r.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.width(56.dp),
                )
                Column(Modifier.weight(1f)) {
                    Text(r.target, style = MaterialTheme.typography.bodyMedium)
                    if (r.note.isNotBlank()) {
                        Text(
                            r.note,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text(
                    r.status,
                    style = MaterialTheme.typography.labelSmall,
                    color = statusColor(NodeStatus.parse(r.status)),
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        }
    }
}


private fun statusColor(s: NodeStatus): Color = when (s) {
    NodeStatus.CANDIDATE -> Color(0xFF7C5CFF)
    NodeStatus.FORMAL -> Color(0xFF2E9E5B)
    NodeStatus.YOURS -> Color(0xFF1F7AE0)
    else -> Color(0xFF8A8A94)
}

/** 供外部复用：状态 → 颜色（脑图与抽屉必须同一套，否则同一个节点两处颜色不同）。 */
internal fun statusColorOf(s: NodeStatus): Color = statusColor(s)

@Suppress("unused")
private fun unusedHeightsGuard(h: SheetHeights) = h.peek
