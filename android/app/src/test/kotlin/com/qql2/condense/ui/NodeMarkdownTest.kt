package com.qql2.condense.ui

import com.qql2.condense.brain.Relation
import com.qql2.condense.data.BuiltEntry
import com.qql2.condense.data.Citation
import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.Footnote
import com.qql2.condense.data.NodeStatus
import com.qql2.condense.data.SourceKind
import com.qql2.condense.data.Statement
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S166：复制出去的 Markdown 长什么样，由 [NodeMarkdown] 一处决定——这里把它钉住。
 *
 * 守的是三件事：
 * 1. 陈述带编号、带原文（引文逐字 + 《文件:行》）；
 * 2. 关系分方向（→ 出边 / ← 入边），说明跟在后面；
 * 3. 两个开关真的生效——关掉原文就不该有引文，关掉历史就不该有账本。
 */
class NodeMarkdownTest {

    private fun node() = CondenseNode(
        title = "USB线",
        status = NodeStatus.FORMAL,
        statements = listOf(
            Statement(text = "USB 线是通用数据线。", footnoteId = "usb线-s1"),
            Statement(text = "可以用 USB 转串口线接 Console 口。", footnoteId = "usb线-s2"),
        ),
        footnotes = listOf(
            Footnote(
                id = "usb线-s1",
                kind = SourceKind.AI_WRITTEN,
                at = "2026-12-01 10:00",
                by = "ai",
                text = "USB 线是什么",
                citations = listOf(
                    Citation(file = "网络工程.md", line = 12, quote = "USB线是通用数据线，不能直接配置交换机。"),
                ),
            ),
            // 第二条没有引文：脚注里那行「依据」是它唯一能追溯的东西
            Footnote(
                id = "usb线-s2",
                kind = SourceKind.AI_WRITTEN,
                at = "2026-12-01 10:00",
                by = "ai",
                text = "怎么接 Console 口",
                citations = emptyList(),
            ),
        ),
        built = listOf(
            BuiltEntry(
                by = "ai",
                model = "deepseek-flash",
                at = "2026-12-01T10:00",
                via = "extract",
                src = "网络工程.md",
            ),
        ),
    )

    private fun relations() = listOf(
        Relation(
            label = "提及",
            target = "串口线（Console线）",
            note = "USB 线本身不能配置交换机，需经 USB 转串口转换线才能实现带外管理。",
            status = "正式",
            dir = "out",
            noteId = "e-1",
            type = "Mention",
        ),
        Relation(
            label = "子概念",
            target = "交换机",
            note = "",
            status = "正式",
            dir = "in",
            noteId = null,
            type = "Child",
        ),
    )

    private fun has(md: String, part: String) =
        assertTrue("缺少「$part」，实际输出：\n$md", md.contains(part))

    private fun lacks(md: String, part: String) =
        assertFalse("不该出现「$part」，实际输出：\n$md", md.contains(part))

    @Test
    fun 默认带原文不带构建历史() {
        val md = NodeMarkdown.render(node(), relations())
        has(md, "# USB线")
        has(md, "1. USB 线是通用数据线。")
        has(md, "> 原文《网络工程.md:12》：USB线是通用数据线")
        // 没有引文的那条退回「依据」行，不编造原文
        has(md, "> 依据：怎么接 Console 口")
        has(md, "→ 串口线（Console线）（提及）：")
        has(md, "← 交换机（子概念）")
        lacks(md, "## 构建历史")
    }

    @Test
    fun 关掉原文只留陈述() {
        val md = NodeMarkdown.render(node(), relations(), NodeMarkdown.Options(withSource = false))
        has(md, "1. USB 线是通用数据线。")
        lacks(md, "原文《")
        lacks(md, "> 依据：")
    }

    @Test
    fun 打开历史带上账本() {
        val md = NodeMarkdown.render(node(), relations(), NodeMarkdown.Options(withHistory = true))
        has(md, "## 构建历史")
        has(md, "2026-12-01 10:00")
        lacks(md, "2026-12-01T10:00")   // ISO 的 T 换成空格，给人读的不是给机器解析的
        // via 要说人话（与构建链抽屉同一套映射），不许把内核动作名直接贴给人
        has(md, "AI 提取陈述")
        has(md, "《网络工程.md》")
    }

    @Test
    fun 没有关系和陈述时不写空节() {
        val md = NodeMarkdown.render(CondenseNode(title = "空节点"), emptyList())
        assertTrue("实际输出：$md", md.trim() == "# 空节点")
        lacks(md, "## 陈述")
        lacks(md, "## 关系")
    }
}
