package com.qql2.condense.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.qql2.condense.brain.Corner
import com.qql2.condense.brain.Part
import com.qql2.condense.brain.cornerSlots
import kotlin.math.sqrt

/**
 * 未连通子图的「四角云团」（S90）。
 *
 * ## 为什么从"一块缩略图"改成四个角
 *
 * 用户原话：「不用全聚在左下角。屏幕四个角，四个角各放一个云团。」
 *
 * 缩略图把 5 团挤在 60dp 里，读起来是一张地图，但要先"看懂"才知道点哪；
 * 四个角各一朵，语义更直接——**那个方向还有一团**，点它就过去。
 *
 * ## 规矩
 *
 * - **当前团固定在左上角**：位置固定才记得住，不然每次重排都要重新找"我在哪"。
 * - 其余按大小落右上 → 左下 → 右下；>4 团时第 4 个角是「剩余」的合计（画得更淡）。
 * - 半径 ∝ √节点数：扫一眼就能比出大小，不用读数字。
 * - 常态低饱和，只有当前团用主色描一圈。它是路标，不是呼叫按钮。
 * - 只有 ≥2 团时才出现：连通图里它没有任何信息。
 */
@Composable
internal fun CornerClouds(
    parts: List<Part>,
    currentIndex: Int,
    onPick: (Part) -> Unit,
    modifier: Modifier = Modifier,
) {
    val slots = remember(parts, currentIndex) { cornerSlots(parts, currentIndex) }
    val maxCount = remember(slots) { slots.maxOfOrNull { it.count }?.coerceAtLeast(1) ?: 1 }

    Box(modifier.fillMaxSize()) {
        slots.forEach { slot ->
            val align = when (slot.corner) {
                Corner.TOP_START -> Alignment.TopStart
                Corner.TOP_END -> Alignment.TopEnd
                Corner.BOTTOM_START -> Alignment.BottomStart
                Corner.BOTTOM_END -> Alignment.BottomEnd
            }
            val isTop = slot.corner == Corner.TOP_START || slot.corner == Corner.TOP_END
            // 右下角要躲开「缩放 / 搜索 / 显示」那一排，所以比左下退得更远
            val bottomPad = if (slot.corner == Corner.BOTTOM_END) 104.dp else 64.dp
            CloudBubble(
                count = slot.count,
                maxCount = maxCount,
                current = slot.partIndex == currentIndex && !slot.rest,
                rest = slot.rest,
                modifier = Modifier
                    .align(align)
                    // 下方 64dp：躲开「还有 N 个未展开」那行字和缩放/搜索/显示那一排
                    .padding(
                        start = 8.dp,
                        end = 8.dp,
                        top = if (isTop) 4.dp else 0.dp,
                        bottom = if (isTop) 0.dp else bottomPad,
                    ),
                onClick = { parts.getOrNull(slot.partIndex)?.let(onPick) },
            )
        }
    }
}

/**
 * 一朵云：三个叠在一起的圆，低饱和。当前那团多一圈细描边。
 *
 * 命中区是 52dp 的方框（不是云本身）：最小那团半径只有 8dp，按图形判会点不中。
 */
@Composable
private fun CloudBubble(
    count: Int,
    maxCount: Int,
    current: Boolean,
    rest: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val accent = MaterialTheme.colorScheme.primary
    val base = MaterialTheme.colorScheme.onSurfaceVariant
    // 半径 9..21dp：面积编码数量，√ 让 10 倍差距只显示成 3 倍
    val r = (9f + 12f * sqrt(count.toFloat() / maxCount)).coerceIn(9f, 21f)

    Box(
        modifier
            .size(52.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val rr = r.dp.toPx()
            val a = if (rest) 0.55f else 1f
            val main = if (current) accent.copy(alpha = 0.40f) else base.copy(alpha = 0.16f * a)
            val halo = if (current) accent.copy(alpha = 0.20f) else base.copy(alpha = 0.09f * a)
            val len = size.minDimension / 2f
            val scale = (rr / len).coerceAtMost(1f)
            drawCircle(halo, rr * 0.60f, Offset(cx - rr * 0.48f, cy - rr * 0.33f))
            drawCircle(halo, rr * 0.50f, Offset(cx + rr * 0.44f, cy + rr * 0.36f))
            drawCircle(main, rr, Offset(cx, cy))
            if (current) {
                drawCircle(
                    accent.copy(alpha = 0.7f),
                    rr + 1.5.dp.toPx(),
                    Offset(cx, cy),
                    style = Stroke(width = 1.2.dp.toPx()),
                )
            }
            if (scale <= 0f) return@Canvas
        }
    }
}
