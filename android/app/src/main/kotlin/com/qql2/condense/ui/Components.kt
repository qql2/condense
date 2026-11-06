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
    val bg = when (tone) {
        PillTone.NORMAL -> MaterialTheme.colorScheme.surfaceVariant
        PillTone.PRIMARY -> MaterialTheme.colorScheme.primary
        PillTone.DANGER -> MaterialTheme.colorScheme.errorContainer
    }
    val fg = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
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
        Text(text, style = MaterialTheme.typography.labelMedium, color = fg)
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
 * 条目的目标档位（S75）。**全系统唯一一枚**——抽屉的陈述行、关系行、复习卡都用它。
 *
 * ## 为什么做成这样
 *
 * 第一版是行尾一枚「＋」灰字：太小、太淡，我自己在真机上点两次都没点中，
 * 而它是「目标粒度下沉」之后**最常用**的控件。四个决断：
 *
 * 1. **26dp 高、字 11sp**：一行里其它东西（序号、依据、展开）都是这个小尺寸，
 *    它不能比它们更抢眼；但 26dp 的实心块足够点得中（命中区 26×44dp）。
 * 2. **四态靠底色区分，不靠文字**：核心实心主色、相关淡主色、了解中性灰、未标是**描边空心**。
 *    空心 = 还没填，这件事不用读字就知道。
 * 3. **点未标的直接设「相关」**（最常用的档，一步到位）；点已标的才弹菜单（含移出）。
 *    手机上每多一步就多一次放弃的机会。
 * 4. **和「展开」之间留 6dp**：两个都是行尾的小动作，挨太近会点错
 *    （点错「展开」只是多一段文字，点错档位会改掉学习计划——代价不对称，所以要隔开）。
 *
 * @param weight 当前档位（3/2/1），null = 这条不在目标里
 * @param onPick 3/2/1 设档，0 = 移出
 */
@Composable
fun GoalLevelChip(
    weight: Int?,
    onPick: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    val label = when (weight) {
        3 -> "核心"
        2 -> "相关"
        1 -> "了解"
        else -> "＋"
    }
    // 底色 / 字色 / 边：四态三通道一起说，弱视和强光下也分得开
    val bg = when (weight) {
        3 -> MaterialTheme.colorScheme.primaryContainer
        2 -> MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
        1 -> MaterialTheme.colorScheme.surfaceVariant
        else -> Color.Transparent
    }
    val fg = when (weight) {
        3 -> MaterialTheme.colorScheme.onPrimaryContainer
        2 -> MaterialTheme.colorScheme.primary
        1 -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
    }
    val stroke = MaterialTheme.colorScheme.outline.copy(alpha = if (weight == null) 0.7f else 0f)
    Box {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, lineHeight = 13.sp),
            color = fg,
            modifier = modifier
                .clip(Rd.pill)
                .background(bg)
                .border(1.dp, stroke, Rd.pill)
                .clickable {
                    if (weight == null) onPick(2) else open = true
                }
                .padding(horizontal = 8.dp, vertical = 6.dp),
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            listOf(3 to "核心", 2 to "相关", 1 to "了解").forEach { (w, name) ->
                DropdownMenuItem(
                    text = { Text("$name（$w）", style = MaterialTheme.typography.bodySmall) },
                    onClick = {
                        open = false
                        if (w != weight) onPick(w)
                    },
                )
            }
            DropdownMenuItem(
                text = {
                    Text(
                        "不计入这次目标",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                },
                onClick = {
                    open = false
                    onPick(0)
                },
            )
        }
    }
}
