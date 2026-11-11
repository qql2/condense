package com.qql2.condense.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.qql2.condense.data.Actor
import com.qql2.condense.data.BuiltEntry
import com.qql2.condense.data.CondenseNode

/**
 * S129 · 一条陈述 / 一条关系的**改动链**。
 *
 * `built` 里每条事件都带 `targets`（陈述脚注 id 或边 note_id），按它过滤就是这条对象的
 * 完整构建史。以前界面只能看陈述脚注里的版本树，关系完全没有入口，也看不出哪次是
 * AI 改的、哪次是自己手改的——数据其实一直在盘上，只是查不到。
 *
 * 只读：这里不写任何东西，也不会因为老数据缺 actor 而猜一个来源出来。
 */
@Composable
internal fun BuildChainSheet(
    node: CondenseNode,
    targetId: String,
    subtitle: String,
    onDismiss: () -> Unit,
) {
    val events = node.built.filter { targetId in it.targets }.asReversed()
    CondenseSheet(
        title = "改动历史",
        subtitle = subtitle,
        onDismiss = onDismiss,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 18.dp),
        ) {
            if (events.isEmpty()) {
                Text(
                    "这条还没有改动记录。老数据没有标记动作主体；之后的每一次改动都会记在这里。",
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                BuildEventList(events)
            }
        }
    }
}

/** 陈述的构建历史抽屉也复用这一段：脚注版本树在上，改动链在下。 */
@Composable
internal fun BuildEventList(events: List<BuiltEntry>) {
    events.forEach { b ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            ActorBadge(b.actor)
            Spacer(Modifier.width(6.dp))
            Text(
                viaLabel(b.via),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                b.at,
                style = Ty.caption(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(3.dp))
        // 改前 → 改后：删除类动作只有 before，新建类只有 after。
        if (b.before != null || b.after != null) {
            Text(
                listOfNotNull(
                    b.before?.let { "改前：$it" },
                    b.after?.let { "改后：$it" },
                ).joinToString("\n"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                    .padding(8.dp),
            )
            Spacer(Modifier.height(3.dp))
        }
        val detail = listOfNotNull(
            b.src?.takeIf { it.isNotBlank() }?.let { "来源：$it" },
            b.model?.takeIf { it.isNotBlank() }?.let { "模型：$it" },
            b.by.takeIf { it.isNotBlank() }?.let { "落款：$it" },
        ).joinToString(" · ")
        if (detail.isNotBlank()) {
            Text(detail, style = Ty.caption(), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun ActorBadge(actor: Actor?) {
    val (label, bg, fg) = when (actor?.wire) {
        "ai" -> Triple(
            "AI 发起",
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
        )
        "user" -> Triple(
            "你手动",
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
        )
        else -> Triple(
            "未标记",
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Text(
        label,
        style = Ty.caption(),
        color = fg,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/** via 是内核的动作名，界面上要说人话；新动作没映射时原样显示，不假装懂。 */
internal fun viaLabel(via: String): String = when (via) {
    "extract" -> "AI 提取陈述"
    "extract_edge" -> "AI 建立关系"
    "add_edge" -> "加关系"
    "remove_edge" -> "删关系"
    "edit_edge" -> "改关系"
    "replace" -> "改陈述"
    "merge" -> "AI 融合归并"
    "speak" -> "口述写入"
    "absorb" -> "口述归并"
    "reflow" -> "AI 重排陈述"
    "delete_stmt" -> "删陈述"
    "move_stmt" -> "挪陈述"
    "split_stmt" -> "拆陈述"
    "create_node" -> "新建节点"
    "delete_node" -> "删节点"
    "delete_node_cascade" -> "删节点联动"
    "rename" -> "改名"
    "rename_cascade" -> "改名联动"
    "approve" -> "认可"
    "revoke_source" -> "撤销材料贡献"
    "revoke_edges" -> "撤销关系"
    "import_node" -> "导入节点"
    "sync_merge" -> "冲突合并"
    else -> via.ifBlank { "未知动作" }
}
