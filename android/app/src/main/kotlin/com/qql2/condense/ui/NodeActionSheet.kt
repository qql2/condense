package com.qql2.condense.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.qql2.condense.brain.Relation
import com.qql2.condense.data.AppPrefs
import com.qql2.condense.data.CondenseNode
import com.qql2.condense.haptic.Haptics
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 节点的「更多菜单」抽屉（S166）。
 *
 * 两个入口，同一个抽屉：
 * - **长按脑图上的节点**；
 * - 详情抽屉标题行的「⋯」。
 *
 * 为什么长按改为开这里：长按原本直接开详情，而详情是一屏很重的东西（三个标签页、
 * 操作条、可编辑陈述）。用户想要的「对这个节点做一件事」只值一屏轻量操作，
 * 不该先落进详情再找入口。详情没有丢——它是这张菜单的第一项，点中心节点也仍然直达。
 *
 * 菜单里放什么，标准只有一条：**这件事本身就是「对这个节点整体做」的**。
 * 逐条陈述的动作（改、删、引用给 AI）留在详情里，不搬到这里——
 * 搬上来就得先选是哪一条，那已经不是一个菜单了。
 */
@Composable
internal fun NodeActionSheet(
    node: CondenseNode,
    relations: List<Relation>,
    onDismiss: () -> Unit,
    onOpenDetail: () -> Unit,
    onOpenCopySettings: () -> Unit,
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val clipboard = LocalClipboardManager.current
    var flash by remember(node.title) { mutableStateOf<String?>(null) }

    // 复制成功后的那行反馈自己退场：菜单还开着，用户可能想再复制一次别的口径
    LaunchedEffect(flash) {
        if (flash != null) {
            delay(2200)
            flash = null
        }
    }

    CondenseSheet(
        title = node.title.ifBlank { "（未命名节点）" },
        subtitle = "节点操作",
        onDismiss = onDismiss,
    ) {
        Column(Modifier.padding(horizontal = 18.dp).padding(bottom = 14.dp)) {
            ActionRow(
                title = "查看详情",
                hint = "${node.statements.size} 条陈述 · ${relations.size} 条关系",
                onClick = {
                    Haptics.tick(ctx)
                    onOpenDetail()
                },
            )

            ActionRow(
                title = "复制为 Markdown",
                hint = copyHint(),
                onClick = {
                    // 口径在点击这一刻读：设置刚改过也立刻生效，不吃组合缓存的那一份
                    val text = NodeMarkdown.render(
                        node = node,
                        relations = relations,
                        options = NodeMarkdown.Options(
                            withSource = AppPrefs.copyWithSource(ctx),
                            withHistory = AppPrefs.copyWithHistory(ctx),
                        ),
                    )
                    clipboard.setText(androidx.compose.ui.text.AnnotatedString(text))
                    Haptics.confirm(view)
                    flash = "已复制"
                },
                // 齿轮贴着复制选项：改「复制成什么样」的入口就该在复制旁边，
                // 而不是让人先去知识库页翻设置再回来
                trailing = {
                    Box(
                        Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .clickable {
                                Haptics.segmentTick(view)
                                onOpenCopySettings()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        GearGlyph(MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
            )

            flash?.let {
                Text(
                    it,
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 2.dp, top = 2.dp),
                )
            }
        }
    }
}

/** 复制口径的一句话说明：菜单上就说清「复制出去有什么」，不用点开才知道。 */
private fun copyHint(): String = "陈述与关系"

/**
 * 「复制 Markdown」的设置组（S166）。
 *
 * 同一段组合出现在两处：知识库 → 设置里的一组，和菜单齿轮点开的那个小抽屉。
 * 两个入口、一份实现——否则「设置里改了、菜单里没变」这种不一致迟早发生。
 */
@Composable
internal fun CopyMarkdownGroup() {
    val ctx = LocalContext.current
    var withSource by remember { mutableStateOf(AppPrefs.copyWithSource(ctx)) }
    var withHistory by remember { mutableStateOf(AppPrefs.copyWithHistory(ctx)) }

    SwitchRow(
        title = "带上原文",
        desc = "每条陈述附它的引文原文与《材料:行》；关掉只复制陈述本身",
        checked = withSource,
        onCheckedChange = {
            withSource = it
            AppPrefs.setCopyWithSource(ctx, it)
        },
    )
    SwitchRow(
        title = "带上构建历史",
        desc = "附每次构建的时间、动作、模型与来源材料；关掉只复制知识本身",
        checked = withHistory,
        onCheckedChange = {
            withHistory = it
            AppPrefs.setCopyWithHistory(ctx, it)
        },
    )
}

/** 齿轮点开的小抽屉：只装「复制 Markdown」这一组，不再把人送到知识库页。 */
@Composable
internal fun CopySettingsSheet(onDismiss: () -> Unit) {
    CondenseSheet(
        title = "复制 Markdown",
        subtitle = "节点的更多菜单里怎么复制",
        onDismiss = onDismiss,
    ) {
        Column(Modifier.padding(horizontal = 18.dp).padding(bottom = 14.dp)) {
            CopyMarkdownGroup()
        }
    }
}

/**
 * 菜单里的一行。
 *
 * 不复用 [RowItem]：那一行是知识库/清单里的「列表项」，行高偏紧；
 * 菜单行需要更大的点击面（这里是拇指操作，不是阅读）。语义不同就分开写。
 */
@Composable
private fun ActionRow(
    title: String,
    hint: String?,
    onClick: () -> Unit,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp)
            .padding(end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Ty.row())
            if (hint != null) {
                Text(
                    hint,
                    style = Ty.caption(),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        trailing()
    }
}

/**
 * 齿轮。手绘线条（S166）：项目不引 material-icons（见 MainActivity 的 TabGlyph），
 * 一枚 18dp 的图标不值得为它多背一个依赖。
 */
@Composable
private fun GearGlyph(tint: Color, size: Dp = 18.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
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
