package com.qql2.condense.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.qql2.condense.haptic.Haptics
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * 通用底部抽屉（S32）。
 *
 * ## 为什么从「弹窗」换成抽屉
 *
 * 用户的原话是「所有的弹窗都少用弹窗这种形式，还是多用抽屉」。
 * 真正的理由不是好看：**弹窗会把人钉在原地**——它盖住上下文、逼你先处理它，
 * 而改名时要看节点叫什么、切库时要看当前是哪个库，这些都在弹窗后面。
 * 抽屉从底部升起，上面那份上下文仍然露着。
 *
 * ## 为什么不是从头写
 *
 * 手势判据、档位、跟手这些「有脾气」的部分全在 [com.qql2.condense.sheet.SheetMath] 里，
 * 是三轮调参调出来的。这个组件只做**单档**抽屉（内容多高就多高，封顶 92% 屏高），
 * 用不到那套多档逻辑，但**收起的判据沿用同一条**：拖够 80dp 或甩得够快才收。
 *
 * ## 误触
 *
 * 用户另一条要求是「抽屉比弹窗更容易误触收起来，所以要记得保持状态」。
 * 两件事分开做：
 *  1. 这里的收起阈值故意比系统的明显高（80dp ≈ 12mm，且要真的拖动手柄/头部才计数），
 *     内容区的滚动不会带动抽屉；
 *  2. **状态由调用方用 [SavedSheet] 保住**——收起来只是离开组合，草稿还在。
 */
@Composable
fun CondenseSheet(
    title: String,
    onDismiss: () -> Unit,
    subtitle: String? = null,
    /** 内容很高的抽屉（粘贴导入这类）：撑到 94% 屏高，内容自己管滚动 */
    fullHeight: Boolean = false,
    /** 标题行右侧的额外动作（取消/关闭之外的东西） */
    headerActions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    var dragDy by remember { mutableStateOf(0f) }
    var sheetPx by remember { mutableStateOf(0f) }
    var closing by remember { mutableStateOf(false) }
    val enter = remember { Animatable(0f) }

    fun dismiss() {
        if (closing) return
        closing = true
        Haptics.segmentTick(view)
        scope.launch {
            dragDy = 0f
            enter.animateTo(0f, tween(Motion.BASE, easing = Motion.EASE))
            onDismiss()
        }
    }

    LaunchedEffect(Unit) { enter.animateTo(1f, Motion.popUp()) }
    // 返回键 = 收起，而不是退出 App。**不是"关掉"**：状态还在，再拉开就是刚才那一步。
    BackHandler(enabled = !closing) { dismiss() }

    // 宿主用 Dialog 的窗口，而不是在调用方的位置铺一层 Box（S32 修）。
    //
    // 为什么：抽屉经常是从**可滚动的页面内部**打开的（数据页整页 verticalScroll），
    // 那里的子节点拿到的高度约束是**无限**——自己铺 Box 会直接崩
    // （"Vertically scrollable component was measured with an infinity maximum height"）。
    // Dialog 给的是一个有边界的全屏窗口，遮罩、拖拽、返回键、键盘都正常；
    // 用户看到的是从底部升起的抽屉，不是居中的方框。
    Dialog(
        onDismissRequest = { dismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
    // **底部留白只能用 safeDrawing 一处**（S69）。原来外层 imePadding、
    // 内层再 navigationBarsPadding：键盘弹起时两者叠加，抽屉底和键盘之间
    // 空出一条导航条高的缝，缝里是 Dialog 的遮罩——用户看到的就是「一条黑边」。
    // safeDrawing 的底部 = max(键盘, 导航条)，取一次就正好贴着。
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)),
    ) {
        val maxH = maxHeight * 0.92f
        val dragState = rememberDraggableState { d ->
            dragDy = (dragDy + d).coerceIn(0f, if (sheetPx > 0f) sheetPx else Float.MAX_VALUE)
        }

        // 遮罩：跟着抽屉一起淡。点它就是收起——这也是「误触」的主要来源，
        // 所以下面所有草稿都必须活得比它久。
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = enter.value }
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { dismiss() },
        )

        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (fullHeight) Modifier.fillMaxHeight(0.94f) else Modifier.heightIn(max = maxH))
                    .onSizeChanged { sheetPx = it.height.toFloat() }
                    // 进场：从屏幕外弹上来（和节点抽屉同一套物理，不再用透明度冒充）
                    .slideUpFrom({ enter.value }, { sheetPx })
                    .offset { IntOffset(0, dragDy.roundToInt()) },
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 3.dp,
                shadowElevation = 12.dp,
            ) {
                // **不能 fillMaxSize**：非 fullHeight 的抽屉靠内容撑高，
                // 一 fill 就会顶到 92% 屏高，短表单变成一块大空板。
                Column(
                    Modifier
                        .fillMaxWidth()
                        .then(if (fullHeight) Modifier.fillMaxHeight() else Modifier),
                ) {
                    // ── 抓握条 + 标题行：这两块是「拖动把手」 ──
                    // 内容区不接竖拖：它自己要滚动，抢过来就变成「想翻页结果抽屉跑了」。
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .draggable(
                                state = dragState,
                                orientation = Orientation.Vertical,
                                onDragStopped = { v ->
                                    val farEnough = dragDy > with(density) { 80.dp.toPx() }
                                    if (farEnough || v > 900f) {
                                        dismiss()
                                    } else {
                                        scope.launch {
                                            animate(dragDy, 0f, animationSpec = Motion.settle()) { x, _ ->
                                                dragDy = x
                                            }
                                        }
                                    }
                                },
                            ),
                    ) {
                        Box(
                            Modifier.fillMaxWidth().height(22.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                Modifier
                                    .width(38.dp)
                                    .height(4.dp)
                                    .background(
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                                        CircleShape,
                                    ),
                            )
                        }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(start = 18.dp, end = 8.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    title,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                if (subtitle != null) {
                                    Text(
                                        subtitle,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        // 单行 + 省略：副标题是"一句话说明现在的处境"，
                                        // 折成两行会顶到右侧的「收起」，节点名长的时候尤其难看
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            headerActions()
                            TextButton(onClick = { dismiss() }, enabled = !closing) { Text("收起") }
                        }
                    }
                    HorizontalDivider()
                    if (fullHeight) {
                        Column(Modifier.weight(1f).fillMaxWidth()) { content() }
                    } else {
                        // 内容高过屏幕时自己滚：短表单不需要，但「同步指引」那种长文必须能滚。
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                // 底部安全区由外层 safeDrawing 统一处理，这里只留一点呼吸
                                .padding(bottom = 8.dp),
                        ) { content() }
                    }
                }
            }
        }
    }
    }
}

/**
 * 让抽屉「收起不丢状态」的那一步（S32）。
 *
 * 用户的原话：「抽屉比弹窗更容易误触收起来，所以要记得所有的抽屉都要保持状态，
 * 让用户就算意外收起来了，还能展开，还有上一次的操作状态。」
 *
 * 做法不是把抽屉留在组合里（那样它还在跑副作用、还可能抢焦点），而是
 * [SaveableStateHolder]：子树离开组合时它把 `rememberSaveable` 的值存下来，
 * 下次同一个 [key] 再挂上去就原样还回来。所以要保的东西必须写成 `rememberSaveable`。
 *
 * [key] 必须**稳定且唯一**（用「页面.用途」，比如 `data.renameLibrary`）。
 * 用随机数或当前内容当 key，等于每次都开一个新的抽屉。
 */
@Composable
fun SavedSheet(
    holder: SaveableStateHolder,
    key: String,
    visible: Boolean,
    content: @Composable () -> Unit,
) {
    if (visible) holder.SaveableStateProvider(key) { content() }
}
