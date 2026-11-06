package com.qql2.condense.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.qql2.condense.brain.Part
import com.qql2.condense.brain.minimapSlots
import com.qql2.condense.brain.placeClouds
import kotlin.math.hypot

/**
 * 左下角的「整张图」缩略（S87）。
 *
 * ## 它要回答什么
 *
 * 脑图是中心 + 一圈，天然进不去不连通的子图。目标一过滤更明显：剩下的节点可能
 * 裂成好几团，你只能在起始那团里打转。这块缩略图只回答三件事——
 * **一共几团、各多大、我在哪一团**——多一个字都不写。
 *
 * ## 为什么只画前 5 团
 *
 * 实测这个库有 **30+ 个连通分量**，其中绝大多数是孤立节点。全画出来是一片
 * 碎石子，看不出结构，还显得脏。所以：前 5 团各一朵云，剩下的并成一朵
 * 「剩余」云（半径按总数算，画得更淡、无描边）。点它 = 去剩下那些团里最大的那个。
 *
 * ## 为什么是云团而不是缩小的脑图
 *
 * 60dp 里画边只会是一团噪点。云团用**面积**编码节点数：不用读数字，
 * 扫一眼就知道「那团小得像个孤岛」。位置只由大小顺序决定（[placeClouds] 是纯函数），
 * 每次重排不会跳——跳了用户会以为子图变了。
 *
 * ## 为什么不显眼
 *
 * 常态是低饱和的灰团，只有当前那一团用主色描一圈。它的职责是「告诉你还有别处」，
 * 不是「叫你点它」。只有 ≥2 团时才出现——连通图里它没有任何信息，出现就是噪音。
 *
 * @param currentIndex 当前中心所在的团（`parts` 下标）；-1 = 中心不在任何一团里（换目标后常见）
 * @param onPick 点了某一团：调用方负责飞过去（用团里的枢纽当落点）
 */
@Composable
internal fun BrainMinimap(
    parts: List<Part>,
    currentIndex: Int,
    onPick: (Part) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current.density
    val sideDp = 60f
    // 显示槽位：前 MAX + 其余合并成一个"剩余"槽。槽里存的是 parts 的下标。
    val slots = remember(parts, currentIndex) { minimapSlots(parts, currentIndex) }
    val clouds = remember(slots) { placeClouds(slots.map { it.count }, sideDp, sideDp) }
    val accent = MaterialTheme.colorScheme.primary
    val base = MaterialTheme.colorScheme.onSurfaceVariant

    Box(
        modifier
            .size(sideDp.dp)
            .clip(RoundedCornerShape(14.dp))
            // 底色比卡片还淡：它是"地图"，不该和图抢注意力
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.22f))
            .border(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.30f),
                RoundedCornerShape(14.dp),
            )
            // 无障碍：Canvas 里的云团不会进语义树，不给一句话的话读屏用户完全不知道该点哪
            .semantics {
                contentDescription = "子图缩略图，共 ${parts.size} 团，当前在第 ${currentIndex + 1} 团"
            }
            .pointerInput(slots, clouds) {
                // 命中用"离云心最近且落在云内"：云团半径差异大，按矩形判会点错团
                detectTapGestures { off ->
                    val x = off.x / density
                    val y = off.y / density
                    var best: Int = -1
                    var bestD = Float.MAX_VALUE
                    clouds.forEach { c ->
                        val d = hypot(c.x - x, c.y - y)
                        // 小云给一个下限热区（+6dp），否则 2dp 的云点不中
                        if (d <= c.r + 6f && d < bestD) {
                            bestD = d
                            best = c.index
                        }
                    }
                    if (best >= 0) {
                        val slot = slots[best]
                        parts.getOrNull(slot.partIndex)?.let(onPick)
                    }
                }
            },
    ) {
        Canvas(Modifier.size(sideDp.dp)) {
            val k = density
            clouds.forEach { c ->
                val slot = slots[c.index]
                val isCur = slot.partIndex == currentIndex
                val isRest = slot.rest
                // 剩余那朵更淡：它是"一片小岛"的合计，不是一个具体的地方
                val a = if (isRest) 0.55f else 1f
                val main = if (isCur) {
                    accent.copy(alpha = 0.42f)
                } else {
                    base.copy(alpha = 0.18f * a)
                }
                val halo = if (isCur) accent.copy(alpha = 0.22f) else base.copy(alpha = 0.10f * a)
                val cx = c.x * k
                val cy = c.y * k
                val r = c.r * k
                // 三团叠出"云"的形状：不是精确几何，是让它像一片聚集而不是一个球
                drawCircle(halo, r * 0.62f, Offset(cx - r * 0.50f, cy - r * 0.34f))
                drawCircle(halo, r * 0.52f, Offset(cx + r * 0.46f, cy + r * 0.38f))
                drawCircle(main, r, Offset(cx, cy))
                if (isCur) {
                    // 当前团一圈细描边：唯一的"你在这里"，不加任何文字
                    drawCircle(
                        accent.copy(alpha = 0.75f),
                        r + 1.5f * k,
                        Offset(cx, cy),
                        style = Stroke(width = 1.2f * k),
                    )
                }
            }
        }
    }
}
