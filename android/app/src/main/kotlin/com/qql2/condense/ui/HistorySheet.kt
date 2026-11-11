package com.qql2.condense.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.qql2.condense.data.BuiltEntry
import com.qql2.condense.data.Footnote
import com.qql2.condense.data.SourceKind

/**
 * 一条陈述的构建历史（S69）。
 *
 * 之前只有一行「历史 2 条（改过 0 次）」——**数字给了，东西看不到**。
 * 而这一条恰恰是融合之后的：旧的两条被 `absorb` 取代、内容留在 history 里，
 * 用户想问「我原来是怎么说的、它凭什么被换掉」，界面上没有任何入口。
 *
 * 呈现成一条竖线的时间轴，而不是表格：
 * - 右上角是「现在」，往下越来越旧（`depth` 越大越早）
 * - 每一代都带来源（AI 写的 / 你自己说的 / 融合）与时间
 * - 有依据的带一句引文——「凭什么这么说」比「什么时候说的」更重要
 */
@Composable
internal fun StatementHistorySheet(
    statement: String,
    footnote: Footnote?,
    built: List<BuiltEntry> = emptyList(),
    onDismiss: () -> Unit,
) {
    // 由新到旧：depth 小的更靠近现在
    val entries = footnote?.history.orEmpty().sortedBy { it.depth }
    // S129：版本树讲「内容变成什么样」，构建链讲「哪一次是谁发起的」。
    // 两者是同一份 built 数据的两个视角，不是两套账本。
    val events = footnote?.id?.let { id -> built.filter { id in it.targets }.asReversed() }.orEmpty()

    CondenseSheet(
        title = "构建历史",
        subtitle = "这条陈述是怎么变成现在这样的",
        onDismiss = onDismiss,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 18.dp),
        ) {
            // **不要再套 verticalScroll**：CondenseSheet 的非 fullHeight 分支
            // 已经给 content 加了 verticalScroll，嵌套会让内层拿到无限高约束直接崩
            // （实测：点「查看」当场 FATAL EXCEPTION: Vertically scrollable component
            //  was measured with an infinity maximum height constraints）。
            // 抽屉自己会滚，这里只负责排版。
            // ── 现在 ──
            HistoryNode(
                label = "现在",
                kind = footnote?.kind,
                at = footnote?.at,
                text = statement,
                quote = null,
                accent = true,
            )

            if (entries.isEmpty()) {
                Text(
                    "没有更早的版本。这条从写进来就没被改过、也没被融合取代过。",
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 22.dp, top = 6.dp),
                )
            } else {
                entries.forEach { h ->
                    HistoryNode(
                        label = when (h.depth) {
                            0 -> "被这一次取代"
                            else -> "更早"
                        },
                        kind = h.kind,
                        at = h.at,
                        text = h.content,
                        quote = h.citation?.let { "《${it.file}:${it.line}》${it.quote}" },
                        accent = false,
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
            Text(
                "改动链 · ${events.size} 次",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(6.dp))
            if (events.isEmpty()) {
                Text(
                    "还没有构建事件。老数据没有标记动作主体，之后的每次改动都会记在这里。",
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                BuildEventList(events)
            }
        }
    }
}

/**
 * 时间轴上的一代。
 *
 * 左边是导轨（点 + 竖线），右边是内容——不用缩进表达层级：
 * 陈述的历史是**一条链**（一次覆盖接一次覆盖），缩进只会让人以为有分支。
 */
@Composable
private fun HistoryNode(
    label: String,
    kind: SourceKind?,
    at: String?,
    text: String,
    quote: String?,
    accent: Boolean,
) {
    Row(Modifier.fillMaxWidth()) {
        Column(
            Modifier.width(22.dp).padding(top = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier
                    .padding(top = 3.dp)
                    .clip(CircleShape)
                    .background(
                        if (accent) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.outline.copy(alpha = 0.55f),
                    )
                    .padding(4.dp),
            )
            // 竖线：最后一代也画，视觉上收住
            Box(
                Modifier
                    .padding(top = 3.dp)
                    .width(1.dp)
                    .height(if (accent) 26.dp else 20.dp)
                    .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
            )
        }
        Column(Modifier.weight(1f).padding(bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (accent) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(6.dp))
                KindBadge(kind)
                at?.takeIf { it.isNotBlank() }?.let {
                    Spacer(Modifier.width(6.dp))
                    Text(it, style = Ty.caption(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                color = if (accent) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    // 旧版本压淡一档：它们是「曾经这么说」，不是当前事实
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            quote?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(4.dp))
                Text(
                    it,
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            RoundedCornerShape(8.dp),
                        )
                        .padding(8.dp),
                )
            }
        }
    }
}
