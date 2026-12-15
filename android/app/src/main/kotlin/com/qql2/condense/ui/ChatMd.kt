package com.qql2.condense.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 聊天回复的 Markdown 排版（S251，参考 ChatGPT）。
 *
 * 原来 Agent 的回复是整段单 `Text`：`#` 标题、`-` 列表、表格竖线都原样露出来；
 * S249 只是把 `**` 抹掉（[com.qql2.condense.chat.Plain]）。ChatGPT 的对话样式里，
 * 结构本身就是可读性：标题大一号加粗、列表有圆点悬挂缩进、表格只留横线。
 *
 * 这里只解析**模型实际会写的**那几种块：标题、段落、无序/有序列表、引用、
 * 表格、分隔线；行内处理粗体 / 行内代码 / 链接文字。不认 HTML——不可信文本不执行结构。
 * 解析是纯函数（[parse] / [inline]），单独有单测，不靠截图验收。
 */
sealed interface ChatMdBlock {
    data class Heading(val level: Int, val text: String) : ChatMdBlock
    data class Paragraph(val text: String) : ChatMdBlock
    data class Bullets(val items: List<String>) : ChatMdBlock
    data class Numbered(val items: List<Pair<String, String>>) : ChatMdBlock
    data class Quote(val text: String) : ChatMdBlock
    data class Table(val rows: List<List<String>>) : ChatMdBlock
    data object Divider : ChatMdBlock
}

object ChatMd {

    private val heading = Regex("^(#{1,6})\\s+(.+?)\\s*#*$")
    private val bullet = Regex("^\\s*[-*+•]\\s+(.+)$")
    private val numbered = Regex("^\\s*(\\d+)[.)]\\s+(.+)$")
    private val link = Regex("\\[([^\\]]+)]\\(([^)]+)\\)")

    fun parse(text: String): List<ChatMdBlock> {
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val out = mutableListOf<ChatMdBlock>()
        var i = 0
        while (i < lines.size) {
            val raw = lines[i]
            val t = raw.trim()
            if (t.isEmpty()) {
                i++
                continue
            }
            heading.matchEntire(t)?.let { m ->
                out += ChatMdBlock.Heading(m.groupValues[1].length, m.groupValues[2].trim())
                i++
                continue
            }
            if (t == "---" || t == "***" || t == "___") {
                out += ChatMdBlock.Divider
                i++
                continue
            }
            if (isTableStart(lines, i)) {
                val rows = mutableListOf<List<String>>()
                while (i < lines.size && lines[i].trim().startsWith("|")) {
                    val row = lines[i].trim()
                    i++
                    if (isTableSep(row)) continue
                    rows += splitCells(row)
                }
                if (rows.isNotEmpty()) out += ChatMdBlock.Table(rows)
                continue
            }
            if (bullet.matches(raw)) {
                val items = mutableListOf<String>()
                while (i < lines.size) {
                    val m = bullet.matchEntire(lines[i]) ?: break
                    items += m.groupValues[1].trim()
                    i++
                }
                out += ChatMdBlock.Bullets(items)
                continue
            }
            if (numbered.matches(raw)) {
                val items = mutableListOf<Pair<String, String>>()
                while (i < lines.size) {
                    val m = numbered.matchEntire(lines[i]) ?: break
                    items += m.groupValues[1] to m.groupValues[2].trim()
                    i++
                }
                out += ChatMdBlock.Numbered(items)
                continue
            }
            if (t.startsWith(">")) {
                val quoted = mutableListOf<String>()
                while (i < lines.size && lines[i].trim().startsWith(">")) {
                    quoted += lines[i].trim().removePrefix(">").trim()
                    i++
                }
                out += ChatMdBlock.Quote(quoted.joinToString("\n"))
                continue
            }
            // 段落：连续的非空、非块首行合并成一段。
            val para = mutableListOf(t)
            i++
            while (i < lines.size) {
                val next = lines[i].trim()
                if (next.isEmpty() || startsBlock(lines, i)) break
                para += next
                i++
            }
            out += ChatMdBlock.Paragraph(para.joinToString(" "))
        }
        return out
    }

    private fun startsBlock(lines: List<String>, i: Int): Boolean {
        val line = lines[i]
        val t = line.trim()
        return heading.matches(t) || t == "---" || t == "***" || t == "___" ||
            bullet.matches(line) || numbered.matches(line) || t.startsWith(">") ||
            isTableStart(lines, i)
    }

    private fun isTableStart(lines: List<String>, i: Int): Boolean =
        lines[i].trim().startsWith("|") && lines[i].trim().endsWith("|") &&
            lines.getOrNull(i + 1)?.trim()?.let { it.startsWith("|") && isTableSep(it) } == true

    private fun isTableSep(line: String): Boolean {
        val cells = splitCells(line)
        return cells.isNotEmpty() && cells.all { it.matches(Regex("^:?-{2,}:?$")) }
    }

    private fun splitCells(line: String): List<String> =
        line.trim().trim('|').split('|').map { it.trim() }

    /** 行内：`**粗体**` / `` `代码` `` / `[文字](链接)`。不成对的 `**` 直接藏掉，不把星号摆给人看。 */
    fun inline(raw: String): AnnotatedString = buildAnnotatedString {
        var i = 0
        while (i < raw.length) {
            if (raw.startsWith("**", i)) {
                val end = raw.indexOf("**", i + 2)
                if (end > i + 2) {
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                        append(stripLinks(raw.substring(i + 2, end)))
                    }
                    i = end + 2
                    continue
                }
                // 未闭合的 **（流式输出/模型写漏）：不显示标记本身
                i += 2
                continue
            }
            // 单个 *斜体*：只认成对、内部两端不是空白、且不是 ** 的一部分。
            // 「2 * 3 = 6」里的 * 两侧有空格，不会被误吃（沿用 Plain 对数学式的保护口径）。
            if (raw[i] == '*') {
                val end = raw.indexOf('*', i + 1)
                if (end > i + 1 && end + 1 < raw.length && raw[end + 1] != '*' &&
                    !raw[i + 1].isWhitespace() && !raw[end - 1].isWhitespace()
                ) {
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                        append(stripLinks(raw.substring(i + 1, end)))
                    }
                    i = end + 1
                    continue
                }
            }
            if (raw[i] == '`') {
                val end = raw.indexOf('`', i + 1)
                if (end > i + 1) {
                    withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) {
                        append(raw.substring(i + 1, end))
                    }
                    i = end + 1
                    continue
                }
            }
            if (raw[i] == '[') {
                val m = link.matchAt(raw, i)
                if (m != null) {
                    withStyle(SpanStyle(textDecoration = TextDecoration.Underline)) {
                        append(m.groupValues[1])
                    }
                    i += m.value.length
                    continue
                }
            }
            append(raw[i])
            i++
        }
    }

    /** 粗体/标题里的链接也压成文字，避免 `[模型](url)` 露在字里。 */
    private fun stripLinks(s: String): String = link.replace(s) { it.groupValues[1] }

    /** 链接在表格单元格里只保留文字。 */
    fun plain(raw: String): String = link.replace(raw) { it.groupValues[1] }
        .replace("**", "").replace("`", "")
}

/**
 * 把一个块级解析结果显示成聊天正文。调用方负责外层 `SelectionContainer`（若需要选字）。
 */
@Composable
fun ChatMarkdown(text: String, modifier: Modifier = Modifier) {
    val blocks = remember(text) { ChatMd.parse(text) }
    val body = Ty.chatBody()
    Column(
        modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        blocks.forEach { b ->
            when (b) {
                is ChatMdBlock.Heading -> Text(
                    ChatMd.inline(b.text),
                    style = if (b.level <= 2) {
                        MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.Bold,
                            lineHeight = 30.sp,
                        )
                    } else {
                        MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                            lineHeight = 26.sp,
                        )
                    },
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(top = 2.dp),
                )

                is ChatMdBlock.Paragraph -> Text(
                    ChatMd.inline(b.text),
                    style = body,
                )

                is ChatMdBlock.Bullets -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    b.items.forEach { item ->
                        Row(Modifier.fillMaxWidth()) {
                            Text(
                                "•",
                                style = body,
                                modifier = Modifier.width(16.dp),
                            )
                            Text(
                                ChatMd.inline(item),
                                style = body,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                is ChatMdBlock.Numbered -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    b.items.forEach { (n, item) ->
                        Row(Modifier.fillMaxWidth()) {
                            Text(
                                "$n.",
                                style = body,
                                modifier = Modifier.width(24.dp),
                            )
                            Text(
                                ChatMd.inline(item),
                                style = body,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                is ChatMdBlock.Quote -> Row(
                    Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min)
                        .padding(start = 2.dp),
                ) {
                    Box(
                        Modifier
                            .width(2.dp)
                            .fillMaxHeight()
                            .background(MaterialTheme.colorScheme.outlineVariant),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        ChatMd.inline(b.text),
                        style = body,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                }

                is ChatMdBlock.Table -> Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp),
                ) {
                    b.rows.forEachIndexed { rowIdx, row ->
                        val cols = b.rows.maxOf { it.size }.coerceAtLeast(1)
                        Row(Modifier.fillMaxWidth()) {
                            for (c in 0 until cols) {
                                Text(
                                    ChatMd.inline(row.getOrElse(c) { "" }),
                                    style = if (rowIdx == 0) {
                                        MaterialTheme.typography.bodyMedium.copy(
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                    } else {
                                        MaterialTheme.typography.bodyMedium.copy(
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(horizontal = 6.dp, vertical = 6.dp),
                                )
                            }
                        }
                        if (rowIdx < b.rows.lastIndex) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }

                ChatMdBlock.Divider -> HorizontalDivider(
                    Modifier.padding(vertical = 2.dp),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
            }
        }
    }
}
