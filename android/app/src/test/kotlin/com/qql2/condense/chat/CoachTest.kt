package com.qql2.condense.chat

import com.qql2.condense.data.Citation
import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.Edge
import com.qql2.condense.data.Footnote
import com.qql2.condense.data.NodeStatus
import com.qql2.condense.data.SourceKind
import com.qql2.condense.data.Srs
import com.qql2.condense.data.Statement
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 上下文构建与提示词的测试。
 *
 * 上下文是"模型能看到什么"的唯一来源：**它漏了什么，模型就答不出什么**。
 * 而提示词里那几条纪律（先判定、追问最多一个、不许输出提案块）都是用户抱怨过
 * 或能力边界决定的，写成断言防止以后被"顺手优化"掉。
 */
class CoachTest {

    private fun node(
        statements: List<Statement>,
        footnotes: List<Footnote>,
        edges: List<Edge> = emptyList(),
    ) = CondenseNode(
        title = "XREAL 1S",
        status = NodeStatus.CANDIDATE,
        aliases = listOf("1S"),
        srs = Srs(),
        srsStmt = emptyMap(),
        srsEdge = emptyMap(),
        edges = edges,
        built = emptyList(),
        statements = statements,
        footnotes = footnotes,
    )

    private fun stmt(id: String, text: String) = Statement(text, id)

    private fun fn(
        id: String,
        kind: SourceKind?,
        text: String = "",
        citations: List<Citation> = emptyList(),
    ) = Footnote(id, kind, "2026-10-22T21:32", "deepseek-flash", text, citations, emptyList())

    @Test
    fun `上下文包含标题、状态、陈述、来源与依据`() {
        val n = node(
            statements = listOf(stmt("s1", "它是 AR 眼镜。"), stmt("s2", "主打影院体验。")),
            footnotes = listOf(
                fn("s1", SourceKind.AI_WRITTEN, "问「属于哪类产品」", listOf(Citation("产品页.md", 9, "AR 眼镜"))),
                fn("s2", SourceKind.USER, "原话「看电影很爽」"),
            ),
        )
        val c = Coach.buildContext(n)
        assertTrue(c.contains("节点：XREAL 1S"))
        assertTrue(c.contains("状态：候选"))
        assertTrue(c.contains("别名：1S"))
        // 每条陈述都要带来源标记——模型得知道哪句是 AI 写的、哪句是学生自己说的
        assertTrue(c.contains("1. [AI 写的/deepseek-flash] 它是 AR 眼镜。"))
        assertTrue(c.contains("2. [学生自己说的/deepseek-flash] 主打影院体验。"))
        // 依据必须带文件名与行号，否则教练没法"引材料"
        assertTrue(c.contains("依据《产品页.md:9》"))
        assertTrue(c.contains("«AR 眼镜»"))
        assertTrue(c.contains("追记：问「属于哪类产品」"))
    }

    @Test
    fun `长引文截断到 200 字，保住能引而不是全引`() {
        val long = "甲".repeat(500)
        val n = node(
            statements = listOf(stmt("s1", "一句话。")),
            footnotes = listOf(fn("s1", SourceKind.AI_WRITTEN, citations = listOf(Citation("a.md", 1, long)))),
        )
        val c = Coach.buildContext(n)
        assertTrue("引文没有被截断", !c.contains(long))
        assertTrue("截断后应带省略号", c.contains("…"))
        // 200 字 + 省略号
        assertTrue(c.contains("甲".repeat(200) + "…"))
    }

    @Test
    fun `多行引文压成一行`() {
        val n = node(
            statements = listOf(stmt("s1", "一句话。")),
            footnotes = listOf(fn("s1", SourceKind.AI_WRITTEN, citations = listOf(Citation("a.md", 1, "第一行\n第二行")))),
        )
        val c = Coach.buildContext(n)
        assertTrue(c.contains("«第一行 第二行»"))
    }

    @Test
    fun `关系用目标视角的词，与详情页一致`() {
        val n = node(
            statements = listOf(stmt("s1", "一句话。")),
            footnotes = listOf(fn("s1", SourceKind.AI_WRITTEN)),
            edges = listOf(Edge("Child", "XREAL SDK", "正式", "e-1", "它是 SDK 的文档节点")),
        )
        val c = Coach.buildContext(n)
        // 我 -Child-> XREAL SDK：对面是父话题（用原表会写成"子话题"，方向反）
        assertTrue(c.contains("- 父话题 XREAL SDK —— 它是 SDK 的文档节点"))
    }

    @Test
    fun `提示词钉住三条纪律`() {
        val p = Coach.SYSTEM_PROMPT
        // 费曼档：先判定 + 直接给答案 + 追问最多一个（用户 2026-10-26 抱怨"老在反问"）
        assertTrue(p.contains("先判定，逐句对照"))
        assertTrue(p.contains("错了就直接给正确答案"))
        assertTrue(p.contains("追问最多一个"))
        // 不许只说"你理解得有点问题"——没有落点的评价
        assertTrue(p.contains("没有落点"))
        // 能力边界：手机端还不能改数据，必须明确告诉模型别输出提案块
        assertTrue(p.contains("不要输出 ```condense 提案块"))
        // 讲解档是默认，不许反问
        assertTrue(p.contains("直接给答案，不许反问他"))
        assertFalse("提示词里不该出现「用提问引导」这种把反问当默认的旧纪律", p.contains("用提问引导"))
    }
}
