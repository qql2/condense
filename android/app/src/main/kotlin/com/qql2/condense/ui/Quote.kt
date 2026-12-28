package com.qql2.condense.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qql2.condense.brain.Relation
import com.qql2.condense.chat.Quote
import com.qql2.condense.chat.QuoteKind
import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.Edge
import com.qql2.condense.data.Statement
import com.qql2.condense.haptic.Haptics

/**
 * 引用给 AI —— 造引用的口子 + 三枚 UI 件（S128）。
 *
 * 模型、篮子、注入文本都在 `chat/Quote.kt`（那层是协议与状态，不依赖 Compose）。
 * 这个文件只做两件事：**从本地的数据类型造出 [Quote]**，以及**画出来**。
 *
 * 所有「从节点/陈述/关系造引用」都走 [Quotes]，字段口径只有一份——
 * 三个页面各写一遍 `Quote(kind=..., id=...)` 迟早有一处把 footnoteId 和 noteId 搞反，
 * 而那种错不会崩，只会让 AI 去改一个不存在的 id。
 */

object Quotes {

    /** 单条引用文本的上限。引用是"指过去"，不是"把整段搬进上下文"。 */
    const val TEXT_MAX = 240

    private fun clip(s: String): String {
        val t = s.trim().replace(Regex("\\s+"), " ")
        return if (t.length <= TEXT_MAX) t else t.take(TEXT_MAX) + "…"
    }

    fun node(n: CondenseNode): Quote = Quote(
        kind = QuoteKind.NODE,
        node = n.title,
        label = n.title,
        text = clip("状态 ${n.status.label} · ${n.statements.size} 条陈述 · ${n.edges.size} 条关系"),
    )

    fun statement(node: CondenseNode, st: Statement, index: Int): Quote {
        val fn = node.statementFootnotes[st.footnoteId]
        // 有问句时把它放在前面：它是「这句话在回答什么」，比原文更能提示要改哪里
        val q = fn?.text?.lineSequence()?.firstOrNull()?.takeIf { it.isNotBlank() }
        return Quote(
            kind = QuoteKind.STMT,
            node = node.title,
            id = st.footnoteId,
            label = "第 ${index + 1} 条",
            text = clip(if (q != null) "$q\n${st.text}" else st.text),
        )
    }

    /**
     * 关系。**只支持出边**（`noteId != null` 且 `dir == out`）：
     * 入边的说明写在对面那个节点的文件里，拿这个节点的 noteId 去改会改错地方。
     * 返回 null 时调用方应只保留「复制」。
     */
    fun edge(node: CondenseNode, r: Relation): Quote? {
        if (r.dir != "out") return null
        val noteId = r.noteId ?: return null
        return Quote(
            kind = QuoteKind.EDGE,
            node = node.title,
            id = noteId,
            label = "→ ${r.target}",
            text = clip(r.note.ifBlank { "（这条关系没有说明）" }),
            to = r.target,
            type = r.type ?: "",
        )
    }

    /**
     * 同一条关系的另一个来源：复习页拿到的是 [Edge]（内核原样数据），不是 [Relation]（视图层）。
     *
     * 两份入口而不是一份转换：复习页没有 Relation 那层（它按脚注 id 直接查 edge），
     * 硬造一个 Relation 只为了再转回来，等于多一处可能把 dir/noteId 弄反的地方。
     */
    fun edge(node: CondenseNode, e: Edge): Quote? {
        if (e.noteId.isBlank()) return null
        return Quote(
            kind = QuoteKind.EDGE,
            node = node.title,
            id = e.noteId,
            label = "→ ${e.to}",
            text = clip(e.noteText.ifBlank { "（这条关系没有说明）" }),
            to = e.to,
            type = e.type,
        )
    }

    /**
     * 对话里已经发出的一条消息（S137）。
     *
     * 和上面三种的区别是**它没有库里那条命**：`id` 是本进程内的消息标识，只用来算去重键，
     * 不会写进注入文本给模型当脚注 id 用（见 [QuoteText.block] 的消息段）。
     *
     * 为什么要能引用自己的话：长对话里「照上面那条」「按我刚才说的」是最高频的指代，
     * 没有这枚引用，用户只能把整段再打一遍，而模型只能猜。
     */
    fun message(label: String, text: String, id: String): Quote = Quote(
        kind = QuoteKind.TURN,
        node = "",
        id = id,
        label = label,
        text = clip(text),
    )
}

/* ────────────────── UI 件 ────────────────── */

/**
 * 「已引用 / 引用」标。长在列表行里，点一下就切换——**取消不需要再长按一次**：
 * 长按是「指」的动作，取消是「收回」的动作，后者应该更轻。
 *
 * 底层换成共享的 [ChoiceChip]（M3 FilterChip）：选中态的容器色、描边、48dp 命中区、
 * 读屏的「已选中」语义都由规范给。原来的自绘胶囊只包住文字，没有最小点击目标，
 * 未选中态还是 surfaceVariant 叠 60% 半透明；现在未选中走 FilterChip 的空心描边
 * （outlineVariant），选中仍是 primaryContainer + onPrimaryContainer。
 */
@Composable
fun QuoteMark(
    quoted: Boolean,
    modifier: Modifier = Modifier,
    onToggle: () -> Unit,
) {
    val view = LocalView.current
    ChoiceChip(
        label = if (quoted) "已引用" else "引用",
        selected = quoted,
        onClick = {
            Haptics.segmentTick(view)
            onToggle()
        },
        modifier = modifier,
    )
}

/**
 * 输入框**顶部**的引用条（S128，2026-12-12 第二次改版）。
 *
 * ## 改了什么、为什么
 *
 * 第一版是一条独立 bar；第二版改成「一行一条 + 右端 ×」（把框去掉了）。
 * 这一版换了**形态**而不是只换样式：一行一条，三条引用就吃掉 144dp——
 * 而参考产品（ChatGPT 的附件、千问的引用、Kimi 的「选择项目」）都是
 * **可换行的小标签**，同样的信息占 32dp 一行、最多两行。
 *
 * 标签本身就是「移除」这一个动作（点整枚就撤掉），× 是它的视觉说明：
 * 一个 chip 一个动作，不用再对「这个 × 是删第几条」。
 *
 * ## 为什么没有「清空」
 *
 * 每枚 chip 都能点掉，「清空」是同一个动作的第二个入口；而它一旦出现就要独占一行。
 * 引用一般 1~3 条，一枚一枚点并不费事，省下的这一行留给对话——
 * 输入区的每一行都是从消息区借来的。ChatGPT / Claude 的附件区同样没有「全部移除」。
 *
 * ## 为什么用 InputChip
 *
 * M3 的 chip 自带 32dp 容器 + 48dp 命中区（不需要我们再套一层），
 * 形态上正是「已经放进来的输入项」，和「可勾选的做法」（TextToggle）区分得开。
 *
 * ## 为什么去掉 chip 自己的描边（S219，真机验收后改的）
 *
 * 它住在输入框容器**里面**，而那个容器已经有一条 1dp outlineVariant 边。
 * 第一版照着 InputChip 默认值留着 outline，真机上是「框里再套一个小框」——
 * 正是用户点名要去掉的那种东西（「功能按钮做成背景透明的，不需要放个框」）。
 * 现在 chip 只用一层比容器高一档的实色（surfaceContainerHighest）表示「装进来了」，
 * 边只留容器那一条。
 */
@Composable
fun QuoteTray(
    items: List<Quote>,
    onRemove: (Quote) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    FlowRow(
        modifier = modifier.fillMaxWidth().padding(bottom = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        items.forEach { q ->
            InputChip(
                selected = false,
                onClick = { onRemove(q) },
                // 上限 220dp：一个节点名可以很长，但不该把整行占满——
                // 后面还得看得见「还有第 2 枚」
                modifier = Modifier.widthIn(max = 220.dp),
                // 无描边：外面那条容器边已经说明了「这是输入区」，chip 再画一圈就是框里套框
                border = null,
                colors = InputChipDefaults.inputChipColors(
                    // 比容器高一档的实色：容器是 surfaceContainerHigh，chip 用 Highest，
                    // 「已经装进来的东西」用底色深浅表示，不用线条
                    containerColor = Surface2.raised(),
                    labelColor = MaterialTheme.colorScheme.onSurface,
                    trailingIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
                label = {
                    Text(
                        chipText(q),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                trailingIcon = {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = "移除这条引用",
                        modifier = Modifier.size(16.dp),
                    )
                },
            )
        }
    }
}

/**
 * 一枚引用在输入框里的写法：**类型 + 名字**，名字缺了退回节点名。
 *
 * 类型不能省（S137 的教训）：议题里「把它改成…」指代的是哪一类东西，
 * 光看一个名字分不出来——「第 3 条」是陈述、「→ 目标」是关系，两种改法完全不同。
 */
private fun chipText(q: Quote): String {
    val kind = QuoteKind.label(q.kind)
    val name = q.label.ifBlank { q.node }
    return if (name.isBlank()) kind else "$kind · $name"
}

/**
 * 长按弹出的那枚抽屉。**「引用」永远在第一行**——它是主要动作；
 * 复制原文这类原有动作垫在下面，不抢主位但也不丢。
 *
 * 「引用成功 / 已取消」这句回执由调用方说（它手里才有 `msg`）。在这里统一说，
 * 就得引入一个全局"上一次操作"的暗号——那种东西迟早会在连续点击下说反。
 */
@Composable
fun QuoteSheet(
    title: String,
    subtitle: String,
    quoted: Boolean,
    /** null = 这条没有可引用的身份（入边之类）：不出现「引用」那一行，菜单里只剩别的动作。 */
    onToggleQuote: (() -> Unit)?,
    onDismiss: () -> Unit,
    onCopy: (() -> Unit)? = null,
    /**
     * 目标归属（S271）：非 null 才出现「加入目标 / 移出目标」那一行。
     *
     * [goalInGoal] 是这一条**现在**在不在当前目标里——它决定这行写哪个字、点下去做哪件事。
     * 两个参数成对出现：只给状态不给动作（或反过来）都会画出一行点了没反应的菜单。
     */
    goalInGoal: Boolean? = null,
    onToggleGoal: ((Boolean) -> Unit)? = null,
    extra: (@Composable ColumnScope.() -> Unit)? = null,
) {
    CondenseSheet(title = title, subtitle = subtitle, onDismiss = onDismiss) {
        if (onToggleQuote != null) {
            SheetAction(
                label = if (quoted) "取消引用" else "引用给 AI",
                hint = if (quoted) "从引用篮里拿掉，AI 就不再看到它"
                else "放进 Agent 的引用条，等下可以直接说「把它改成…」",
                primary = true,
                onClick = {
                    onToggleQuote()
                    onDismiss()
                },
            )
        }
        if (goalInGoal != null && onToggleGoal != null) {
            // 与节点长按菜单里那两行是**同一个实现**：口径只有一份，
            // 两处各写一遍的结果是文案或语义迟早对不上（S271）。
            GoalSheetActions(inGoal = goalInGoal, onToggle = onToggleGoal)
        }
        if (onCopy != null) {
            SheetAction(
                label = "复制原文",
                hint = "复制到剪贴板，不经过 AI",
                onClick = {
                    onCopy()
                    onDismiss()
                },
            )
        }
        extra?.invoke(this)
        Spacer(Modifier.height(6.dp))
    }
}

/**
 * 「加入目标 / 移出目标」这一行的**纯逻辑**（S271）：文案、语气、点下去该传什么，
 * 全在这里定；界面只照着画。抽出来是为了能单测——这三个值只要错一个，
 * 用户看到的就是"点了没反应"或"点了反而加进去"，而那种错在真机上很难复现。
 */
data class GoalAction(
    val label: String,
    val hint: String,
    /** 拿掉东西的动作走危险语气。 */
    val danger: Boolean,
    /** 点下去要传给写入方的目标值（true = 进目标）。 */
    val next: Boolean,
)

/** 在目标里就只给「移出」，不在就只给「加入」；`next` 永远是当前状态的反面。 */
fun goalAction(inGoal: Boolean): GoalAction =
    if (inGoal) {
        GoalAction(
            label = "移出目标",
            hint = "这条不再排进这次目标的复习队列",
            danger = true,
            next = false,
        )
    } else {
        GoalAction(
            label = "加入目标",
            hint = "放进当前目标，下一轮复习就会排它",
            danger = false,
            next = true,
        )
    }

/**
 * 「加入目标 / 移出目标」那一行（S271）。**全系统只有这一份**。
 *
 * 用到它的两个入口：复习页长按陈述/关系的菜单（[QuoteSheet]）、节点长按的更多菜单
 * （NodeActionSheet）。两边要的是同一件事——"这一条（或这个节点）现在在不在这次目标里，
 * 让我就地改"——所以写一遍，谁也不会漏改另一处。
 *
 * 文案跟着状态变、不留两行（一行「加入」+ 一行「移出」会让用户每次先判自己在哪一边）：
 * 在目标里就只给「移出」，不在就只给「加入」，点完那一行自己会翻面（判据见 [goalAction]）。
 */
@Composable
internal fun GoalSheetActions(
    inGoal: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    val action = goalAction(inGoal)
    SheetAction(
        label = action.label,
        hint = action.hint,
        danger = action.danger,
        onClick = { onToggle(action.next) },
    )
}

/**
 * 抽屉里的一行动作。比 RowItem 重一点：有主次、有说明。
 *
 * 底层是 M3 [ListItem]：整行都是命中区（原来只有文字高），主次由
 * 「标题用 primary 还是 onSurface + 右侧有没有那枚徽标」表达。
 */
@Composable
private fun SheetAction(
    label: String,
    hint: String,
    primary: Boolean = false,
    /**
     * 危险语气（S271）：把东西**拿掉**的动作（移出目标）走 error 色。
     * 语气不是装饰——和「引用给 AI」同色并列，用户读不出这两件事的性质不同。
     */
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    // 主操作右侧那枚徽标：底色走 primaryContainer 容器角色（原来是 primary 叠 14% 半透明），
    // 文字跟着换成 onPrimaryContainer——容器角色是实色，动态取色下也站得住
    val badge: (@Composable () -> Unit)? = if (primary) {
        {
            Row(
                Modifier
                    .background(Surface2.accent(), Rd.pill)
                    .padding(start = 6.dp, end = 8.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 「发给 Agent」用图标 + 文字：徽标里那句「→ Agent」里的箭头是字符，
                // 和文字挤在一条基线上；图标有固定视觉框，一眼认出是动作而不是标签。
                Icon(
                    Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(3.dp))
                Text(
                    "Agent",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
    } else {
        null
    }
    // M3 1.5.0 新重载自带 onClick：命中区/role/状态层由规范给，不再外挂 clickable。
    // 旧重载（headlineContent 具名参数）已弃用。
    ListItem(
        onClick = onClick,
        supportingContent = { Text(hint, style = Ty.caption()) },
        trailingContent = badge,
        modifier = Modifier.fillMaxWidth(),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    ) {
        Text(
            label,
            style = Ty.row(),
            color = when {
                danger -> MaterialTheme.colorScheme.error
                primary -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.onSurface
            },
        )
    }
}
