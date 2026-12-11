package com.qql2.condense.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.material3.Icon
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

/** Agent 输入框上方的引用条：一颗一颗可以点掉的药丸。 */
@Composable
fun QuoteTray(
    items: List<Quote>,
    onRemove: (Quote) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    Column(
        modifier
            .fillMaxWidth()
            // 条状物走 M3 容器角色（surfaceContainer 实色）：原来是 surfaceVariant 叠 45% 半透明，
            // 半透明叠在输入框上、动态取色一换层次就乱
            .background(Surface2.bar())
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "已引用 ${items.size} 项",
                style = Ty.caption(),
                modifier = Modifier.weight(1f),
            )
            // 「清空」是动作：M3 TextButton（命中区/状态层/禁用态由规范给），
            // 原来是一行 Text + clickable，命中区只有字那么宽
            TextButton(
                onClick = onClear,
                shape = Rd.pill,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(
                    "清空",
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        // 竖排而不是横滑：引用一般 1~3 条，横滑列表贴着输入框很难被发现，
        // 而且那条手势区紧挨键盘，容易误触
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items.forEach { q ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .pillSurface(MaterialTheme.colorScheme.surface)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                QuoteKind.label(q.kind),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                q.label.ifBlank { q.node },
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 140.dp),
                            )
                            // 第二段说明：对象类引用放节点名，对话消息放一小截原文——
                            // 消息没有节点，「第 3 条」单看认不出是哪句（S137）。
                            val sub = when (q.kind) {
                                QuoteKind.NODE -> ""
                                QuoteKind.TURN -> q.text
                                // Skill 没有节点，第二段放它的简介（「补齐 / 移出 / 挑条目」）：
                                // 光看「目标管理」四个字，用户分不清这是面板入口还是引用
                                QuoteKind.SKILL -> q.text
                                else -> q.node
                            }
                            if (sub.isNotBlank()) {
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    sub,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 120.dp),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                    // 「移除」是动作：M3 TextButton，命中区不靠字宽
                    TextButton(
                        onClick = { onRemove(q) },
                        shape = Rd.pill,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            "移除",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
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
    onToggleQuote: () -> Unit,
    onDismiss: () -> Unit,
    onCopy: (() -> Unit)? = null,
    extra: (@Composable ColumnScope.() -> Unit)? = null,
) {
    CondenseSheet(title = title, subtitle = subtitle, onDismiss = onDismiss) {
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
            color = if (primary) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurface,
        )
    }
}
