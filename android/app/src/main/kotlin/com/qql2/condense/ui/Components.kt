package com.qql2.condense.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.border
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.sp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.ui.unit.Dp

/**
 * 组件基元（S41）。
 *
 * ## 为什么先做这几个
 *
 * 改之前：43 个 `Card` 各配各的底色、152 处 `labelSmall`、圆角 10 种。
 * 割裂感不是"设计风格不统一"，是**每一处都在重新决定一次**。
 * 这里把最常用的四种收成全系统唯一的实现，新页面直接拿来用，不再做选择题。
 */

/**
 * 卡片。**全系统只有这一种卡片**：一个标题、一句说明、一块内容。
 *
 * - 标题行永远在同一高度（哪怕没有 trailing），一排卡片扫下去标题是对齐的；
 * - 底色固定 [Surface2.card]（比背景亮一点），靠边界分层而不是阴影 —— 深色下阴影是脏的；
 * - 圆角固定 [Rd.card]，内边距固定 [Sp.cardPad]。
 */
@Composable
fun SectionCard(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit = {},
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = Sp.screen, vertical = Sp.xs),
        shape = Rd.card,
        color = Surface2.card(),
    ) {
        Column(Modifier.padding(Sp.cardPad)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = Ty.section())
                    if (subtitle != null) {
                        Text(
                            subtitle,
                            style = Ty.caption(),
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
                trailing()
            }
            if (content != null) {
                Spacer(Modifier.height(Sp.sm))
                content()
            }
        }
    }
}

/**
 * 一行。列表里的最小单位，三处统一：左边标题 + 可选说明，右边一个"动作或状态"。
 *
 * 以前这些行散在 5 个文件里，字号、行高、垂直内边距各不相同，
 * 结果同一屏里出现三种行高——滚起来像两个应用拼在一起。
 */
@Composable
fun RowItem(
    title: String,
    modifier: Modifier = Modifier,
    hint: String? = null,
    onClick: (() -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = Sp.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Ty.row(), maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (hint != null) {
                Text(hint, style = Ty.caption(), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        trailing()
    }
}

/**
 * 药丸按钮。全系统所有"小动作"都是它——不要再用裸 Text + clickable。
 *
 * 三种语气：普通（灰底）、主操作（主色底）、危险（错误色描边）。
 * 语气不是装饰：**同一个动作在所有页面里必须同一种语气**，
 * 否则用户得每次重新判断"这个红字会不会删东西"。
 */
enum class PillTone { NORMAL, PRIMARY, DANGER }

@Composable
fun ActionPill(
    text: String,
    onClick: () -> Unit,
    tone: PillTone = PillTone.NORMAL,
    enabled: Boolean = true,
) {
    // 禁用态必须**连底色一起退**（S86）。改之前只把文字降到 50%，
    // 主色底仍是满饱和——看着就是一个能点的主按钮，点了没反应。
    val bg = when {
        !enabled -> when (tone) {
            PillTone.PRIMARY -> MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
            PillTone.DANGER -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f)
            PillTone.NORMAL -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        }
        tone == PillTone.NORMAL -> MaterialTheme.colorScheme.surfaceVariant
        tone == PillTone.PRIMARY -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.errorContainer
    }
    val fg = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
        tone == PillTone.PRIMARY -> MaterialTheme.colorScheme.onPrimary
        tone == PillTone.DANGER -> MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Box(
        Modifier
            .background(bg, Rd.pill)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = fg,
            // S134：药丸按钮内部**永不换行**。底栏变窄时换行会把整条栏顶高一截，
            // 主次位置全乱；宁可用省略号。所有 ActionPill 共用这一道兜底。
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 危险动作的两下确认（S39 那套，收成基元）。
 *
 * 第一次点把文字换成"确认 X"并变红，[resetMs] 毫秒内没再点就自己撤回。
 * 不弹确认框：这类动作大多**可逆**（归档不删），弹框的代价是每次都多一次点击 + 一次打断。
 */
@Composable
fun ConfirmAction(
    label: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    resetMs: Long = 5_000,
    enabled: Boolean = true,
) {
    var armed by remember { mutableStateOf(false) }
    LaunchedEffect(armed) {
        if (armed) {
            delay(resetMs)
            armed = false
        }
    }
    val color by animateColorAsState(
        if (armed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        tween(Motion.FAST, easing = Motion.EASE),
        label = "confirmActionColor",
    )
    Text(
        if (armed) confirmLabel else label,
        style = MaterialTheme.typography.labelSmall,
        color = if (!enabled) color.copy(alpha = 0.4f) else color,
        // S134：两下确认的文案也是按钮内部，同一道不换行兜底。
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .clickable(enabled = enabled) {
                if (armed) {
                    armed = false
                    onConfirm()
                } else {
                    armed = true
                }
            }
            .padding(horizontal = Sp.sm, vertical = Sp.xs),
    )
}

/**
 * 状态条（S41）：**一屏只有一条**，放在标题下面。
 *
 * 用户的要求是「让用户感知这个系统」。散在各处的计数不算感知——
 * 得有一条**永远在同一位置**的话，扫一眼就知道：在哪个库、多少东西、有没有待办的。
 *
 * 每一段都带一个 `onClick`：状态不只是看的，点它就到了处理它的地方。
 */
@Composable
fun StatusStrip(
    segments: List<Triple<String, String, (() -> Unit)?>>,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = Sp.screen, vertical = Sp.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Sp.xs),
    ) {
        segments.forEachIndexed { i, (label, value, onClick) ->
            if (i > 0) {
                Box(
                    Modifier
                        .size(3.dp)
                        .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f), Rd.pill),
                )
            }
            Row(
                Modifier
                    .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                    .padding(vertical = 3.dp, horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, style = Ty.caption())
                Spacer(Modifier.width(3.dp))
                Text(value, style = Ty.num())
            }
        }
    }
}

/** 空状态：一句话 + 一条出路。**不要只写"空空如也"**——那等于把用户丢在原地。 */
@Composable
fun EmptyState(title: String, hint: String, action: (@Composable () -> Unit)? = null) {
    Column(
        Modifier.fillMaxWidth().padding(Sp.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = Ty.row())
        Spacer(Modifier.height(Sp.xs))
        Text(hint, style = Ty.caption())
        if (action != null) {
            Spacer(Modifier.height(Sp.md))
            action()
        }
    }
}

/** 分隔线：统一 1px、统一缩进。以前有的缩进 14、有的不缩进。 */
@Composable
fun Hairline(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)) {
    Box(modifier.fillMaxWidth().height(1.dp).background(color))
}

/**
 * 顶部安全区高度（状态栏 ∪ 挖孔），**给滚动容器当内边距用**（S73）。
 *
 * 为什么需要它：`MainActivity` 原来在内容区顶上放了一条固定 `Spacer`，内容只能走到
 * 那条线下面，滚动时被硬生生裁住——用户报的「内容滚不到挖孔那一栏」就是这个。
 * 现在留白交给各页自己，且必须是**滚动内容的一部分**：
 *
 * - `Column(Modifier.verticalScroll(s).padding(top = topSafeInset()))` ← padding 在滚动之后
 * - `LazyColumn(contentPadding = PaddingValues(top = topSafeInset()))`
 *
 * 顺序反了（padding 在滚动之前）就退回老样子：留白固定，内容照样进不去。
 */
@Composable
fun topSafeInset(): Dp = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()

/**
 * 「这条在不在这次目标里」（S75b）。**全系统唯一一枚**——抽屉的陈述行、关系行、
 * 复习卡都用它。
 *
 * ## 为什么只剩两个状态
 *
 * 原来是三档（核心/相关/了解）。粒度降到句子之后，三档的理由塌了：
 * 「了解」和「没标」在行为上完全一样（都不进复习队列），只差一枚灰色胶囊；
 * 而核心与相关都进队列，只差排序先后。**三个选项，两个真实效果。**
 * qql2 的库里 6 个月 289 条标注，「了解」一次没用过——那就是答案。
 *
 * ## 为什么长这样
 *
 * 1. **在 = 实心淡底 + ✓，不在 = 描边空心的 ＋**。两态只靠"有没有填色"就能分开，
 *    不用读字；也正好对上手上的动作：空的就是待填。
 * 2. **一个动作，不分两处**：点一下切换。二元选择再套一层菜单，等于让人为一个「是/否」
 *    点两次。
 * 3. **与「展开」隔 6dp**：点错「展开」只是多段文字，点错归属会改学习计划，
 *    代价不对称，所以要隔开。
 *
 * @param inGoal 这条现在在不在目标里
 * @param onToggle 点一下切换（写盘交给调用方，成功后再改 UI）
 */
@Composable
fun GoalInGoalChip(
    inGoal: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg = if (inGoal) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else Color.Transparent
    val fg = if (inGoal) MaterialTheme.colorScheme.primary
    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
    val stroke =
        if (inGoal) Color.Transparent else MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)
    Text(
        if (inGoal) "✓" else "＋",
        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, lineHeight = 13.sp),
        color = fg,
        modifier = modifier
            .clip(Rd.pill)
            .background(bg)
            .border(1.dp, stroke, Rd.pill)
            .clickable(onClick = onToggle)
            .padding(horizontal = 9.dp, vertical = 6.dp),
    )
}
