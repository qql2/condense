package com.qql2.condense.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 手绘图标（S167）。
 *
 * 为什么不引 material-icons：见 `MainActivity` 的 TabGlyph——这个项目的路线是
 * 「能不引就不引」，图标一笔线条的事，不值得为它跟一个依赖版本。
 *
 * 和文字按钮的关系：图标只用在**语义无歧义、且反复出现**的动作上（搜索、显示、收起、设置）。
 * 列表行、需要说清后果的动作（删除、认可、复制为 Markdown）**继续用文字**——
 * 把「删除」画成垃圾桶、把「复制为 Markdown」画成剪贴板，是在让用户猜。
 */
internal enum class Glyph {
    /** 放大镜：搜索。 */
    SEARCH,

    /**
     * 眼睛：图上显示什么。
     *
     * 一开始画的是「三层横条」，实机上读起来像汉堡菜单（三条杠），
     * 和「显示/图层」没有必然联系。眼睛是「看得见什么」的通用符号，歧义更小。
     */
    EYE,

    /** 向下箭头：收起抽屉。 */
    CHEVRON_DOWN,

    /** 齿轮：设置。 */
    GEAR,
}

/** 光画图标，不带点击。给已经自带点击区域的调用方用。 */
@Composable
internal fun GlyphIcon(
    glyph: Glyph,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    size: Dp = 18.dp,
) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.13f
        when (glyph) {
            Glyph.SEARCH -> {
                val c = Offset(w * 0.42f, h * 0.42f)
                val r = w * 0.24f
                drawCircle(tint, r, c, style = Stroke(w * 0.13f))
                drawLine(
                    tint,
                    Offset(c.x + r * 0.72f, c.y + r * 0.72f),
                    Offset(w * 0.86f, h * 0.86f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
            }

            Glyph.EYE -> {
                val lid = Path().apply {
                    moveTo(w * 0.10f, h * 0.50f)
                    cubicTo(w * 0.30f, h * 0.18f, w * 0.70f, h * 0.18f, w * 0.90f, h * 0.50f)
                    cubicTo(w * 0.70f, h * 0.82f, w * 0.30f, h * 0.82f, w * 0.10f, h * 0.50f)
                    close()
                }
                drawPath(lid, tint, style = Stroke(w * 0.11f))
                drawCircle(tint, w * 0.14f, Offset(w * 0.5f, h * 0.5f))
            }

            Glyph.CHEVRON_DOWN -> {
                drawLine(
                    tint,
                    Offset(w * 0.22f, h * 0.38f),
                    Offset(w * 0.5f, h * 0.66f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    tint,
                    Offset(w * 0.5f, h * 0.66f),
                    Offset(w * 0.78f, h * 0.38f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
            }

            Glyph.GEAR -> {
                val c = Offset(w / 2f, h / 2f)
                val r = w * 0.24f
                drawCircle(tint, r, c, style = Stroke(w * 0.15f))
                repeat(8) { i ->
                    val a = (i * 45f) * PI.toFloat() / 180f
                    drawLine(
                        tint,
                        Offset(c.x + cos(a) * r * 1.35f, c.y + sin(a) * r * 1.35f),
                        Offset(c.x + cos(a) * w * 0.45f, c.y + sin(a) * w * 0.45f),
                        strokeWidth = w * 0.13f,
                        cap = StrokeCap.Round,
                    )
                }
            }
        }
    }
}

/**
 * 图标药丸：和 [ActionPill] 同一副形状（同底色、同高度），只把文字换成一笔图形。
 *
 * 无障碍：`contentDescription` 必填——图标按钮对读屏用户等于没有标签，
 * 这一条不是可选项。
 */
@Composable
internal fun GlyphPill(
    glyph: Glyph,
    desc: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** 语气与 [ActionPill] 同一套：NORMAL = 灰底、PRIMARY = 主色底（唯一主操作）。 */
    tone: PillTone = PillTone.NORMAL,
) {
    val bg = when (tone) {
        PillTone.NORMAL -> MaterialTheme.colorScheme.surfaceVariant
        PillTone.PRIMARY -> MaterialTheme.colorScheme.primary
        PillTone.DANGER -> MaterialTheme.colorScheme.errorContainer
    }
    val fg = when (tone) {
        PillTone.NORMAL -> MaterialTheme.colorScheme.onSurfaceVariant
        PillTone.PRIMARY -> MaterialTheme.colorScheme.onPrimary
        PillTone.DANGER -> MaterialTheme.colorScheme.onErrorContainer
    }
    Box(
        modifier
            .clip(Rd.pill)
            .background(bg)
            .clickable(onClickLabel = desc, onClick = onClick)
            .semantics {
                contentDescription = desc
                role = Role.Button
            }
            // 与 ActionPill 同高（文字 16dp 行高 + 上下各 12dp ≈ 40dp），并排时不参差
            .padding(horizontal = 13.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        GlyphIcon(glyph, tint = fg)
    }
}
