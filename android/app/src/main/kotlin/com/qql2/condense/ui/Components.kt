package com.qql2.condense.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * 组件基元（M3 重构）。
 *
 * ## 为什么这些是 M3 组件而不是「长得像 M3 的自绘」
 *
 * 以前这里是自己排的 `Surface` + `Row` + 手写 `clickable`：外观能对齐，
 * 但**行为和语义对不齐**——没有 M3 的最小点击目标、没有 role、没有 M3 的状态层
 * （hover / focus / pressed / dragged 各自的透明度），读屏用户听到的是一串无名按钮。
 *
 * 现在每个基元都换成 material3 1.5.0 的真实组件（[Card] / [ListItem] / [Button] /
 * [FilledTonalButton] / [OutlinedButton] / [FilterChip] / [HorizontalDivider]），
 * 语义、点击目标、涟漪、禁用态都由规范保证。
 *
 * 调用点签名**没变**：17k 行界面不需要为了换底层而改一遍。
 */

/**
 * 卡片。**全系统只有这一种卡片**：一个标题、一句说明、一块内容。
 *
 * - 底色固定 [Surface2.card]（M3 surfaceContainerLow），靠容器角色分层而不是阴影；
 * - 圆角走 M3 形状阶，内边距固定 [Sp.cardPad]；
 * - 标题行永远在同一高度（哪怕没有 trailing），一排卡片扫下去标题是对齐的。
 */
@Composable
fun SectionCard(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit = {},
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    Card(
        modifier = modifier.fillMaxWidth().padding(horizontal = Sp.screen, vertical = Sp.xs),
        shape = Rd.card,
        colors = CardDefaults.cardColors(containerColor = Surface2.card()),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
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
 * 底层是 M3 [ListItem]：它自带 56dp 最小高度、headline/supportingText 的字阶和
 * 容器色——以前这些是每个文件各写一遍的，结果同一屏里出现三种行高。
 */
@Composable
fun RowItem(
    title: String,
    modifier: Modifier = Modifier,
    hint: String? = null,
    onClick: (() -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    ListItem(
        headlineContent = {
            Text(title, style = Ty.row(), maxLines = 2, overflow = TextOverflow.Ellipsis)
        },
        supportingContent = hint?.let {
            { Text(it, style = Ty.caption(), maxLines = 2, overflow = TextOverflow.Ellipsis) }
        },
        trailingContent = { Row(verticalAlignment = Alignment.CenterVertically) { trailing() } },
        // 可点行 = ListItem + clickable：M3 规范里点击语义由 clickable 给，容器自己不带
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

/**
 * 药丸按钮。全系统所有"小动作"都是它——不要再用裸 Text + clickable。
 *
 * 三种语气：普通（tonal）、主操作（filled）、危险（error outlined）。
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
    // S134：药丸按钮内部**永不换行**。底栏变窄时换行会把整条栏顶高一截，
    // 主次位置全乱；宁可用省略号。所有 ActionPill 共用这一道兜底。
    val label: @Composable () -> Unit = {
        Text(
            text,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
    when (tone) {
        PillTone.NORMAL -> FilledTonalButton(
            onClick = onClick,
            enabled = enabled,
            shape = Rd.pill,
            contentPadding = ButtonDefaults.ContentPadding,
            modifier = Modifier.height(36.dp),
        ) { label() }

        PillTone.PRIMARY -> Button(
            onClick = onClick,
            enabled = enabled,
            shape = Rd.pill,
            modifier = Modifier.height(36.dp),
        ) { label() }

        PillTone.DANGER -> OutlinedButton(
            onClick = onClick,
            enabled = enabled,
            shape = Rd.pill,
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = MaterialTheme.colorScheme.error,
            ),
            modifier = Modifier.height(36.dp),
        ) { label() }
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
    TextButton(
        onClick = {
            if (armed) {
                armed = false
                onConfirm()
            } else {
                armed = true
            }
        },
        enabled = enabled,
        shape = Rd.pill,
    ) {
        Text(
            if (armed) confirmLabel else label,
            color = color,
            // S134：两下确认的文案也是按钮内部，同一道不换行兜底。
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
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
                        .pillSurface(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)),
                )
            }
            // 没点击的段不包按钮：M3 的禁用态会把字降到 38% 透明度，
            // 而这里的数字是「状态」不是「不可用的动作」，不该看着像坏了
            if (onClick == null) {
                Row(
                    Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(label, style = Ty.caption())
                    Spacer(Modifier.width(3.dp))
                    Text(value, style = Ty.num())
                }
            } else {
                TextButton(
                    onClick = onClick,
                    shape = Rd.pill,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                ) {
                    Text(label, style = Ty.caption())
                    Spacer(Modifier.width(3.dp))
                    Text(value, style = Ty.num())
                }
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

/** 分隔线：M3 [HorizontalDivider]，1dp、outlineVariant。 */
@Composable
fun Hairline(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.outlineVariant,
) {
    HorizontalDivider(modifier = modifier, thickness = 1.dp, color = color)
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
 *
 * 底层是 M3 [FilterChip]：选中态的容器色、描边、状态层都由规范给。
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
    FilterChip(
        selected = inGoal,
        onClick = onToggle,
        label = { Text(if (inGoal) "✓" else "＋") },
        modifier = modifier,
        shape = Rd.pill,
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
        // 在 = 实心淡底无描边；不在 = 空心描边。M3 的 FilterChip 选中态默认就换容器色，
        // 这里只把未选中的描边压到 outlineVariant，别抢内容的注意力
        border = if (inGoal) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    )
}
