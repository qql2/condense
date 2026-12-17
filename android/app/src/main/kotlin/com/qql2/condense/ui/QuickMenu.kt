package com.qql2.condense.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FactCheck
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.qql2.condense.chat.QuoteBasket
import com.qql2.condense.chat.Skill
import com.qql2.condense.chat.Skills

/**
 * 输入框左下角 ＋ 弹出的快捷操作浮层（S260）。
 *
 * ## 为什么是弹出浮层，不是框内展开（S259 → S260 用户纠正）
 *
 * S259 把 Skill 排与「先出方案」收进 ＋ 后，点开仍然是在输入框内部原地展开——
 * 输入框会被顶高一截，消息区跟着往上跳，展开后还一直占着框内空间。
 * 用户要的是「pop up」：参考 ChatGPT 输入框左下角 ＋，点开是一张**浮在输入框上方**的
 * 圆角菜单卡，选完一项就收起，输入框高度和消息区位置都不动。
 *
 * ## 形状参照 ChatGPT
 *
 * 圆角卡（M3 large 16dp）+ 最高一档容器色 + 8dp 投影，浮在输入框上沿之上 8dp；
 * 每行「图标 + 文字 + 已选对勾」，48dp 命中区，点一项切换并收起；
 * 点外部或返回键由 [Popup] 的 onDismissRequest 收起。
 */
@Composable
internal fun QuickActionMenu(
    planFirst: Boolean,
    onToggleSkill: (Skill) -> Unit,
    onTogglePlan: () -> Unit,
    onDismiss: () -> Unit,
) {
    val margin = with(LocalDensity.current) { 8.dp.roundToPx() }
    val positionProvider = remember(margin) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset {
                // 输入框正上方、与输入框左缘对齐；靠上时收进窗口内，不画出屏幕
                val x = (anchorBounds.left + margin)
                    .coerceAtMost((windowSize.width - popupContentSize.width - margin).coerceAtLeast(margin))
                val y = (anchorBounds.top - popupContentSize.height - margin).coerceAtLeast(margin)
                return IntOffset(x, y)
            }
        }
    }
    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        Surface(
            shape = Rd.card,
            color = Surface2.raised(),
            shadowElevation = 8.dp,
            modifier = Modifier.width(280.dp),
        ) {
            Column(Modifier.padding(vertical = 8.dp)) {
                Skills.all.forEach { s ->
                    QuickMenuRow(
                        icon = skillIcon(s.id),
                        title = s.title,
                        selected = QuoteBasket.has(s.quote().key),
                        onClick = { onToggleSkill(s) },
                    )
                }
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                QuickMenuRow(
                    icon = Icons.Default.Lightbulb,
                    title = "先出方案",
                    selected = planFirst,
                    onClick = onTogglePlan,
                )
            }
        }
    }
}

/** 一行快捷操作：图标 + 名称 + 已选对勾；整行 48dp 命中区、读屏可听出选中状态。 */
@Composable
private fun QuickMenuRow(
    icon: ImageVector,
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val accent = MaterialTheme.colorScheme.primary
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = selected, role = Role.Checkbox, onValueChange = { onClick() })
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            title,
            style = Ty.row(),
            color = if (selected) accent else MaterialTheme.colorScheme.onSurface,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            modifier = Modifier.weight(1f),
            maxLines = 1,
        )
        if (selected) {
            Icon(
                Icons.Default.Check,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** Skill id → 菜单行图标。只用已确认在 material-icons-extended 里的标准图标。 */
private fun skillIcon(id: String): ImageVector = when (id) {
    "goal" -> Icons.Default.AutoAwesome
    "extract" -> Icons.AutoMirrored.Filled.MenuBook
    "dedupe" -> Icons.Default.Search
    "lint" -> Icons.AutoMirrored.Filled.FactCheck
    "alias" -> Icons.Default.Edit
    else -> Icons.AutoMirrored.Filled.LibraryBooks
}

/**
 * 一枚无框的开关：只有文字，没有底色、没有描边。
 *
 * 2026-12-12 用户裁定「功能按钮做成背景透明的，不需要放个框」：
 * 五枚描边胶囊并排，视觉上等于五个并列的按钮，而它们其实只是**一句话的五个可选做法**。
 * 去掉容器之后，这一排读起来像一行说明文字，选中的那枚变主色——这才是它真实的重量。
 *
 * 选中只改颜色与字重，**不加对勾也不加底色**：
 * - 加对勾会在切换时改变宽度，整排会左右跳一下（手指还停在上面时最明显）；
 * - 加底色又变回「框」了，和这次的要求相反。
 *
 * 同一副形状也给会话列表里的「先出方案」用：它和 Skill 是同一类东西——
 * 一句话的开关，不是一次性动作。全库只留这一种写法，免得两处各画一份。
 *
 * 命中区仍是 48dp（`minimumInteractiveComponentSize`），涟漪裁在 pill 圆角里——
 * 视觉上是文字，手指上是按钮。
 */
@Composable
internal fun TextToggle(
    title: String,
    selected: Boolean,
    onToggle: () -> Unit,
) {
    val color = if (selected) MaterialTheme.colorScheme.primary
    else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier
            .minimumInteractiveComponentSize()
            // clip 只为了把涟漪收在这几个字周围，并不画任何底色
            .clip(Rd.pill)
            .toggleable(value = selected, role = Role.Checkbox, onValueChange = { onToggle() })
            // 左右 8dp 是这一排自己的节奏：无框之后不能靠容器分隔，只能靠间距
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            color = color,
            maxLines = 1,
            softWrap = false,
        )
    }
}
