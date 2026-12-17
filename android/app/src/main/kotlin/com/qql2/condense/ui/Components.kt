package com.qql2.condense.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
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
import androidx.compose.ui.graphics.vector.ImageVector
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
    /** 整张卡可点时传它：底层换成 M3 的 `Card(onClick=)`，点击目标/涟漪/禁用态由规范给。 */
    onClick: (() -> Unit)? = null,
    containerColor: Color = Surface2.card(),
    // content 必须留在最后：全系统的调用点都是「具名参数 + 尾随 lambda」
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val cardModifier = modifier.fillMaxWidth().padding(horizontal = Sp.screen, vertical = Sp.xs)
    val cardColors = CardDefaults.cardColors(containerColor = containerColor)
    val cardElevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    val cardContent: @Composable ColumnScope.() -> Unit = {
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
    if (onClick != null) {
        Card(
            onClick = onClick,
            modifier = cardModifier,
            shape = Rd.card,
            colors = cardColors,
            elevation = cardElevation,
            content = cardContent,
        )
    } else {
        Card(
            modifier = cardModifier,
            shape = Rd.card,
            colors = cardColors,
            elevation = cardElevation,
            content = cardContent,
        )
    }
}

/**
 * 一行。列表里的最小单位，三处统一：左边标题 + 可选说明，右边一个"动作或状态"。
 *
 * 底层是 M3 [ListItem] **1.5.0 的新重载**（旧重载已弃用）：它自带 56dp 最小高度、
 * headline/supportingText 的字阶和容器色——以前这些是每个文件各写一遍的，
 * 结果同一屏里出现三种行高。
 *
 * 新重载还把点击语义收进了组件自己：`onClick` / `onLongClick` / `selected` 都是它的参数，
 * 命中区、role、状态层、长按的读屏标签全部由规范给。所以**不再外挂 `clickable`**——
 * 外挂的 clickable 抢走状态层，却给不出 M3 的 role。
 */
@Composable
fun RowItem(
    title: String,
    modifier: Modifier = Modifier,
    hint: String? = null,
    /**
     * 自定义副标题内容（需要状态点/状态色时用，例如会话列表的运行状态）。
     * 给了它就替代 [hint] 的纯文本行。
     */
    supportingContent: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    /** 行首的图标/头像。ListItem 的 leadingContent 槽位，别再自己往 Row 里塞。 */
    leadingContent: (@Composable () -> Unit)? = null,
    /**
     * 可选列表里的「这条被选中了」。新重载的 `selected` 参数直接给读屏语义；
     * 选中底色由调用方通过 [containerColor] 给（推荐 [Surface2.accent]）。
     */
    selected: Boolean = false,
    /** 不可点的行（依赖未就绪之类）传 false，M3 的禁用态由 ListItem 自己给。 */
    enabled: Boolean = true,
    containerColor: Color = Color.Transparent,
    /** 长按动作。新重载自带 onLongClick + onLongClickLabel（读屏能听到「双击并按住」）。 */
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    // trailing 必须留在最后：调用点有用「具名参数 + 尾随 lambda」写 trailing 的
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val content: @Composable () -> Unit = {
        Text(title, style = Ty.row(), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    val supporting: (@Composable () -> Unit)? = supportingContent ?: hint?.let {
        { Text(it, style = Ty.caption(), maxLines = 2, overflow = TextOverflow.Ellipsis) }
    }
    val trailingSlot: (@Composable () -> Unit)? =
        if (trailing === {}) null else { { Row(verticalAlignment = Alignment.CenterVertically) { trailing() } } }
    val colors = ListItemDefaults.colors(containerColor = containerColor)
    val m = modifier.fillMaxWidth()
    // M3 1.5.0 的重载分布：**selected 只存在于带 onClick 的变体**（静态变体没有这个参数）。
    // 所以「不可点但要读屏知道选中」这一档只能走交互变体 + enabled=false。
    // 这不是绕路：M3 的语义就是「选中是可选列表里的一个状态」，而可选列表的项本来就该可点。
    when {
        onClick != null || onLongClick != null -> ListItem(
            selected = selected,
            onClick = onClick ?: {},
            modifier = m,
            enabled = enabled,
            leadingContent = leadingContent,
            trailingContent = trailingSlot,
            supportingContent = supporting,
            onLongClick = onLongClick,
            onLongClickLabel = onLongClickLabel,
            colors = colors,
            content = content,
        )
        // 不可点且不需要 selected → 静态变体
        !selected -> ListItem(
            modifier = m,
            enabled = enabled,
            leadingContent = leadingContent,
            trailingContent = trailingSlot,
            supportingContent = supporting,
            colors = colors,
            content = content,
        )
        // 不可点但要读屏知道「选中了」→ 交互变体 + enabled=false（禁用态由规范给）
        else -> ListItem(
            selected = true,
            onClick = {},
            modifier = m,
            enabled = false,
            leadingContent = leadingContent,
            trailingContent = trailingSlot,
            supportingContent = supporting,
            colors = colors,
            content = content,
        )
    }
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
    /** 图标。**不要**把「＋」写进 [text]——字符图标读屏念不出来，也没有 M3 的尺寸规范。 */
    leadingIcon: ImageVector? = null,
    /** 挂 `pressScale` / `staggerIn` 这类动效修饰符用；药丸自己的高度在它之后叠加。 */
    modifier: Modifier = Modifier,
) {
    // S134：药丸按钮内部**永不换行**。底栏变窄时换行会把整条栏顶高一截，
    // 主次位置全乱；宁可用省略号。所有 ActionPill 共用这一道兜底。
    val label: @Composable () -> Unit = {
        if (leadingIcon != null) {
            Icon(leadingIcon, contentDescription = null, Modifier.size(18.dp))
            Spacer(Modifier.width(Sp.xs))
        }
        Text(
            text,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
    // 高度**不再压到 36dp**（2026-12-06 用户裁定）：原来为了省底栏空间把 M3 Button 的
    // 默认 40dp 压到 36dp，命中区靠 `minimumInteractiveComponentSize()` 仍是 48dp 所以合规，
    // 但整排按钮看起来比规范小一号——「组件是 M3 的、尺度是自己的」就是从这种地方来的。
    // 现在交回 M3 Button 自己决定高度；底栏要压高度时改的是那一处容器的间距，不是全局按钮。
    when (tone) {
        PillTone.NORMAL -> FilledTonalButton(
            onClick = onClick,
            enabled = enabled,
            shape = Rd.pill,
            contentPadding = ButtonDefaults.ContentPadding,
            modifier = modifier,
        ) { label() }

        PillTone.PRIMARY -> Button(
            onClick = onClick,
            enabled = enabled,
            shape = Rd.pill,
            modifier = modifier,
        ) { label() }

        PillTone.DANGER -> OutlinedButton(
            onClick = onClick,
            enabled = enabled,
            shape = Rd.pill,
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = MaterialTheme.colorScheme.error,
            ),
            modifier = modifier,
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
        // 颜色 = 效果量，走 effects 档（不回弹）。原来的 tween(120ms) 是「瞬间回应」，
        // 对应 motionScheme 的 fast 一档。
        Motion.fastEffects(),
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
                        // 分隔圆点：静态分层用容器/描边角色，不用半透明叠
                        .pillSurface(MaterialTheme.colorScheme.outlineVariant),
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
        // 空 label 的 FilterChip 在 M3 里是「只有图标的开关」，看起来像一个来路不明的圆点，
        // 点完也不知道自己改了什么（S189）。补上「目标」两个字：
        // 图标说状态（✓/＋），文字说对象（它管的是"这条在不在目标里"）。
        label = { Text("目标", style = Ty.caption()) },
        leadingIcon = {
            Icon(
                if (inGoal) Icons.Default.Check else Icons.Default.Add,
                contentDescription = if (inGoal) "已在目标里，点一下移出" else "加进目标",
                modifier = Modifier.size(FilterChipDefaults.IconSize),
            )
        },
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

/**
 * 单选/多选胶囊（排序、筛选、档位、类型）。
 *
 * ## 为什么不再自绘
 *
 * 原来每个文件各画一遍 `Box(background(if (sel) primary else surfaceVariant, Rd.pill).clickable)`：
 * 外观能对齐，但没有 M3 的最小点击目标、没有状态层、读屏听不到「已选中」。
 * 底层是 [FilterChip]，选中态的容器色/描边/禁用态都由规范给。
 *
 * 与 [GoalInGoalChip] 的分工：那一枚是**二元开关**且全系统只有一枚（文案是 ✓/＋）；
 * 这里是**一组里挑一个**的通用胶囊。
 *
 * @param selected 这一枚现在是不是选中的
 * @param enabled 选中项再点不该重复触发时传 `false`（调用方自己判），别在 onClick 里吞
 */
@Composable
fun ChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        label = {
            // S134 的同一条兜底：胶囊内部永不换行，底栏变窄时省略号而不是把整条栏顶高
            Text(label, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        },
        leadingIcon = leadingIcon?.let { icon -> { Icon(icon, contentDescription = null) } },
        modifier = modifier,
        shape = Rd.pill,
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
        // 选中 = 实心淡底无描边；未选中 = 空心描边。描边压到 outlineVariant，别抢内容的注意力
        border = if (selected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    )
}

/**
 * 无框文字动作：只有文字（可带一枚小图标）+ 48dp 命中区 + 涟漪，**没有底色、没有描边**。
 *
 * 存在理由（2026-12-12 用户裁定「功能按钮做成背景透明的，不需要放个框」）：
 * 顶栏的「记忆/历史」、输入框上方那一排 Skill，都是「常驻在旁边、但每轮只偶尔点一次」的动作。
 * 给它们各套一个实心药丸，等于把六个不重要的东西抬到和内容一样的重量——
 * 成熟 Agent 应用（ChatGPT / Claude / WorkBuddy）在这类位置一律只放文字或图标，靠位置和层级区分，
 * 不靠容器。
 *
 * 与 [ActionPill] 的分工：**ActionPill 是这一屏要你去做的事**（主次明确、要看得见）；
 * 这个是不该抢注意力的常驻动作。不要用它做主要按钮。
 *
 * 仍是 M3 [TextButton]：48dp 命中区、禁用态、读屏 role 由规范给，自绘会漏。
 */
@Composable
fun TextAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** 默认次级文字色；要强调时传 primary。 */
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    leadingIcon: ImageVector? = null,
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = Rd.pill,
        // 左右 8dp：字本身已经很窄，再给内边距这几个字就会互相挤压、看着像一块死区
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
        colors = ButtonDefaults.textButtonColors(
            contentColor = color,
            // 禁用态不要变成「看不见」：这几个字仍有信息价值（比如离线时的「记忆」）
            disabledContentColor = color.copy(alpha = 0.38f),
        ),
    ) {
        if (leadingIcon != null) {
            Icon(leadingIcon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(text, style = Ty.caption(), maxLines = 1, softWrap = false)
    }
}

/**
 * 图标按钮。**全系统唯一的图标动作出口**——不要再写 `Text("×").clickable` 或裸 `IconButton`。
 *
 * [contentDescription] 是必填参数不是可选：M3 硬规则里图标按钮必须给读屏一个名字，
 * 把它做成可空的默认值，等于把「忘了写」变成编译期看不见的事。
 * [IconButton] 自带 48dp 最小点击目标与 M3 状态层。
 */
@Composable
fun IconAction(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    IconButton(onClick = onClick, enabled = enabled, modifier = modifier) {
        Icon(icon, contentDescription = contentDescription)
    }
}

/**
 * 图标药丸：和 [ActionPill] 同一副形状、同一套语气，只把文字换成一个图标。
 *
 * 2026-12-06 统一图标体系时新建：原来这套是 `Glyphs.kt` 里手绘 Canvas 的 `GlyphPill`
 * （S167 引入，理由是「能不引图标库就不引」）。那条理由在本分支已经失效——
 * `MainActivity` 的 tab 图标早就换成了 `Icons`，项目也已依赖 `material-icons-extended`。
 * 两套图标语言并排出现，笔画粗细和光学尺寸都对不上。
 *
 * 现在只做一件事：把 M3 的 [FilledTonalIconButton] / [FilledIconButton] 套上 [Rd.pill]，
 * 让"图标按钮"和 [ActionPill] 并排时不参差。命中区、role、状态层由 M3 组件给。
 *
 * [contentDescription] 必填——图标按钮对读屏用户等于没有标签，这条不是可选项。
 */
@Composable
fun IconPill(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tone: PillTone = PillTone.NORMAL,
) {
    when (tone) {
        PillTone.NORMAL -> FilledTonalIconButton(
            onClick = onClick,
            modifier = modifier,
            shape = Rd.pill,
        ) {
            Icon(icon, contentDescription = contentDescription)
        }

        PillTone.PRIMARY, PillTone.DANGER -> FilledIconButton(
            onClick = onClick,
            modifier = modifier,
            shape = Rd.pill,
            colors = if (tone == PillTone.DANGER) {
                IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                )
            } else {
                IconButtonDefaults.filledIconButtonColors()
            },
        ) {
            Icon(icon, contentDescription = contentDescription)
        }
    }
}

/**
 * 整屏/整块加载中：M3 Expressive 的 [LoadingIndicator] + 一句「现在在做什么」。
 *
 * 为什么不只给一个转圈：迁移、扫描这类等待可能持续几分钟（模拟器上写 /sdcard 极慢），
 * 光转圈等于「卡死」；把当前在做什么写出来，人就知道该等而不是该杀进程。
 *
 * [hint] 传 null 时用默认那句「读取本地知识库…」——这是首屏加载的原文案。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LoadingBlock(hint: String? = null, modifier: Modifier = Modifier) {
    Column(
        modifier,
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LoadingIndicator()
        Text(
            hint ?: "读取本地知识库…",
            style = Ty.caption(),
            modifier = Modifier.padding(top = Sp.md, start = Sp.xxl, end = Sp.xxl),
        )
    }
}
