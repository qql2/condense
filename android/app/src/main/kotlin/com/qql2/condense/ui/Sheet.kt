package com.qql2.condense.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.qql2.condense.haptic.Haptics
import kotlinx.coroutines.launch

/**
 * 带输入框的对话框（S165，端口自 `fix/ime-occlusion`）。
 *
 * 不用 M3 [androidx.compose.material3.AlertDialog] 的原因：它用默认对话框窗口，
 * Android 12+ 上系统常把它当 `ADJUST_PAN`——键盘一弹，整块窗口往上推；内容一高，
 * 输入框或按钮就落到键盘下面。而 Compose 给 `decorFitsSystemWindows=false` 的窗口
 * 设的是 `ADJUST_NOTHING`（窗口不躲键盘），两者都需要内容自己处理键盘 inset。
 *
 * 这里和底部抽屉用同一套办法：窗口铺满、自己按 `safeDrawing` 底部留白（键盘与
 * 导航条取大者），内容区限高并可滚。键盘弹起时 `maxHeight` 变矮，对话框整体
 * 留在键盘上方，标题和按钮不会被顶出去。
 *
 * 只有**需要打字**的对话框用它；纯确认（删除、二次确认）继续用 `AlertDialog`——
 * 那些窗口被推一下不影响可读性，换成铺满窗口反而更重。
 */
@Composable
fun ImeSafeAlertDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    /** 内容自己管滚动（比如带 LazyColumn）时传 false */
    scrollable: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                .padding(horizontal = 24.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            // 标题 + 按钮约占 140dp；剩下的才是内容区。键盘弹起时 maxHeight 变小，
            // contentMax 跟着变小，内容滚动、按钮仍留在键盘上方。
            val contentMax = (maxHeight - 140.dp).coerceAtLeast(120.dp)
            Surface(
                shape = RoundedCornerShape(28.dp),
                // 对话框是 level-2 的浮层：M3 的 dialog 容器是 surfaceContainerHigh
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 6.dp,
                shadowElevation = 6.dp,
                modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp),
            ) {
                Column(Modifier.padding(24.dp)) {
                    title()
                    Spacer(Modifier.height(16.dp))
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = contentMax)
                            .then(
                                if (scrollable) Modifier.verticalScroll(rememberScrollState())
                                else Modifier,
                            ),
                    ) { content() }
                    Spacer(Modifier.height(16.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        dismissButton?.invoke()
                        confirmButton()
                    }
                }
            }
        }
    }
}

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
 * ## 现在是 M3 的 ModalBottomSheet
 *
 * 遮罩、返回键、进场/退场、嵌套滚动、键盘避让、命中区全部交给规范；
 * 这里只保留产品自己「有脾气」的那一条——**收起阈值**。
 *
 * ## 误触
 *
 * 用户另一条要求是「抽屉比弹窗更容易误触收起来，所以要记得保持状态」。
 * 两件事分开做：
 *  1. 收起阈值故意比 M3 默认明显高（80dp ≈ 12mm / 900 px·s⁻¹，M3 默认是 56dp / 125dp·s⁻¹），
 *     轻拖一下不会把抽屉收走；
 *  2. **状态由调用方用 [SavedSheet] 保住**——收起来只是离开组合，草稿还在。
 */
@OptIn(ExperimentalMaterial3Api::class)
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
    var closing by remember { mutableStateOf(false) }

    // 单档抽屉：不要「半展开」那一档，拖动只在 隐藏 ↔ 展开 之间判。
    //
    // 走的是**带阈值参数的那个构造器**（M3 1.5.0 已标 deprecated，换成的新构造器
    // 不给阈值）。留着它是因为产品要求：收起阈值必须比规范默认高，
    // 否则「轻拖一下抽屉就没了」，而用户明确说过抽屉比弹窗更容易误触。
    @Suppress("DEPRECATION")
    val sheetState = remember(density) {
        SheetState(
            skipPartiallyExpanded = true,
            positionalThreshold = { with(density) { 80.dp.toPx() } },
            velocityThreshold = { 900f },
            initialValue = SheetValue.Hidden,
            confirmValueChange = { true },
            skipHiddenState = false,
        )
    }

    fun dismiss() {
        if (closing) return
        closing = true
        Haptics.segmentTick(view)
        scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
    }

    LaunchedEffect(Unit) { sheetState.show() }

    ModalBottomSheet(
        onDismissRequest = { dismiss() },
        sheetState = sheetState,
        shape = BottomSheetDefaults.ExpandedShape,
        // 底色走 M3 抽屉的**容器角色**，不是页面底色（S179）。
        // 原来写 colorScheme.surface：深色下和页面背景同一个值，抽屉边缘只剩一条
        // 几乎看不见的分隔线，读起来像"页面被裁掉一块"，而不是浮起来的一层。
        // BottomSheetDefaults.ContainerColor = surfaceContainerLow，正是 M3 给 level-1 抽屉的色。
        containerColor = BottomSheetDefaults.ContainerColor,
        scrimColor = MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f),
        // 抓握条和标题行一起画：M3 默认的 dragHandle 只有一颗条，
        // 而这里标题行也是拖动把手的一部分。
        dragHandle = null,
        // **底部留白只能用一处**（S69）：safeDrawing 的底部 = max(键盘, 导航条)，
        // 取一次就正好贴着；外层再叠 navigationBarsPadding 会在键盘弹起时留一条黑缝。
        contentWindowInsets = { WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom) },
        modifier = if (fullHeight) Modifier.fillMaxHeight(0.94f) else Modifier,
    ) {
        // ── 抓握条 + 标题行 ──
        Box(
            Modifier.fillMaxWidth().height(22.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .width(38.dp)
                    .height(4.dp)
                    // 抓握条：静态分层用描边角色，不用半透明叠
                    .background(MaterialTheme.colorScheme.outlineVariant, CircleShape),
            )
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 8.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = Ty.sheetTitle())
                if (subtitle != null) {
                    Text(
                        subtitle,
                        style = Ty.caption(),
                        // 单行 + 省略：副标题是"一句话说明现在的处境"，
                        // 折成两行会顶到右侧的「收起」，节点名长的时候尤其难看
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            headerActions()
            // 「收起」是关闭，不是这个抽屉的动作（S179）。用 primary 的话它和
            // 抽屉里的真动作（如「恢复默认」）同色并列，主次就没了；M3 的收起/关闭走中性色。
            TextButton(
                onClick = { dismiss() },
                enabled = !closing,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            ) { Text("收起") }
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
                    // 底部安全区由 contentWindowInsets 统一处理，这里只留一点呼吸
                    .padding(bottom = 8.dp),
            ) { content() }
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
