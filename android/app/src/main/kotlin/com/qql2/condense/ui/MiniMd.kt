package com.qql2.condense.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle

/**
 * 极小的 markdown 渲染（只做行内 + 简单列表）。
 *
 * 为什么需要：模型天然输出 markdown，不做处理的话气泡里全是 `**粗体**` 和 `- `，
 * 看起来像界面坏了。PC 端有完整的 `MiniMd.jsx`（块级 + 行内），手机端先做**行内**，
 * 因为实测回复里 90% 的噪音是粗体标记，而代码块/表格在教练对话里很少出现。
 *
 * 为什么不做块级：Compose 的 `AnnotatedString` 是"一段文本 + 若干样式区间"，
 * 表达不了 `<ul>` 这种结构。块级要拆成多个 Composable，那属于重写一遍 MiniMd，
 * 排在后面（当前取舍：列表行加个圆点、代码围栏当普通文本，够读）。
 *
 * **不认 HTML**：`<b>x</b>` 会原样显示。AI 输出是不可信文本，这里只处理自定的几种标记。
 */
object MiniMd {

    fun render(text: String): AnnotatedString = buildAnnotatedString {
        var first = true
        for (raw in text.split('\n')) {
            if (!first) append('\n')
            first = false
            // 列表行：去掉 "- " / "* "，换成圆点（保留缩进层级）
            val indent = raw.takeWhile { it == ' ' }
            val body = raw.trimStart()
            when {
                body.startsWith("- ") || body.startsWith("* ") -> {
                    append(indent)
                    append("· ")
                    appendInline(body.substring(2))
                }
                body.startsWith("#") -> {
                    // 标题就按加粗行渲染：对话里出现标题，读者只需要"这是个小标题"
                    appendInline(body.trimStart('#'))
                }
                else -> appendInline(raw)
            }
        }
    }

    private fun AnnotatedString.Builder.appendInline(s: String) {
        var i = 0
        while (i < s.length) {
            // **粗体**
            if (s.startsWith("**", i)) {
                val end = s.indexOf("**", i + 2)
                if (end > i + 2) {
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                        append(s.substring(i + 2, end))
                    }
                    i = end + 2
                    continue
                }
            }
            // `行内代码`
            if (s[i] == '`') {
                val end = s.indexOf('`', i + 1)
                if (end > i + 1) {
                    withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) {
                        append(s.substring(i + 1, end))
                    }
                    i = end + 1
                    continue
                }
            }
            // 单个 * 或 _ 原样保留：学生/模型都会打 2 * 3、max_tokens 这类东西，
            // 把它们当强调是纯伤害（PC 端 MiniMd 同一个判断）。
            append(s[i])
            i++
        }
    }
}
