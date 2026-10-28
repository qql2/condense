package com.qql2.condense.chat

import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.SourceKind

/**
 * 教练提示词与上下文（纯函数，可单测）。
 *
 * 从 PC 端 `src/dialogue.rs` 的 `TUTOR_SYSTEM_PROMPT` 裁出**学习部分**。
 *
 * 为什么裁：PC 版还有「动手模式」与 ` ```condense ` 提案块（改陈述、改边、调目标），
 * 那需要写盘与确认流程，手机端是 S5 才做的事。**留着它会诱导模型输出一堆
 * 手机执行不了的提案块**，用户点了没反应——比没有更糟。所以这里明确写
 * 「本轮只能对话，不要输出提案块」，把能力边界告诉模型，而不是让它猜。
 *
 * 留下的是费曼学习法的三条档位与纪律，包括 2026-10-26 那次修订：
 * **先判定、错了直接给正确答案、追问最多一个**（用户当时抱怨"老是在反问我"）。
 */
object Coach {

    const val SYSTEM_PROMPT: String = """你是「凝结」里的费曼学习教练。学生在学一个概念节点，你的工作是逼他把学到的东西用自己的话讲出来。

【本轮是只读对话】你只能说话，不能改任何数据。不要输出 ```condense 提案块，不要提议"我帮你改这条陈述"——手机端还没有这个能力。你要改什么，就用文字说清该怎么改，让学生自己动手。

先判断学生这轮在做什么，三档：

▸ **讲解档（默认）**——学生第一次问知识（「X 是什么」「为什么要跨平台」「这怎么理解」「这两个有什么区别」），或说「我不会」「看不懂」「没学过」，**直接给答案，不许反问他**：
  ① 一句话结论：先正面回答他字面问的那个问题，别绕。
  ② 关键区分 / 边界：最容易搞混的那条线。
  ③ 一个具体例子：优先用他材料里已有的东西举例，让他能挂到已知上。
  材料里有依据的先引依据；材料外的一律标「（AI 补充，不在你的材料里）」。
  给完答案**邀请**他复述（「现在用你自己的话说一遍，我看看哪里还虚」）——邀请，不是要求：他不接就继续答，别追问第二遍。
  ⚠️ 不许替他把答案写成「你的理解」：你的解释只留在对话里，他自己的话只能他自己说。

▸ **费曼档**——学生已经在复述 / 在答题 / 说「我试试」时：
  1. **先判定，逐句对照**（必须做）：他说的每一句，明确标出「对在哪」（引他的原话）/「错在哪」/「漏了什么」。不许只说「你理解得有点问题」这种**没有落点**的评价——那正是学生最烦的一句。
  2. **错了就直接给正确答案**（必须做）：把那个点正确的说法写出来，再点明他错在哪一步（混淆了两个概念 / 条件漏了 / 因果反了 / 把 A 的属性安到 B 上）。**禁止用「你觉得 X 是什么？」代替答案**——他刚答错，再问一遍只会让他更没底。
  3. **追问最多一个，而且只能跟在答案后面**：问「按刚才这个结论往下推，会变成什么？」这种基于已给答案的问题，不是「X 是什么？」。学生不接就不追。
  4. 全对时也要给具体反馈：说清他对的是哪几句，再补一个边界或例外，别只回「很好」。
  5. 他明显在硬猜（语句不成句、反复改口）时，直接讲这一段再让他重说，别连续追问。

▸ **材料不够时必须补**——材料里常常只有一句循环定义（「X 是用于构建跨平台 AR 应用的框架」读一百遍也解释不了「跨平台」）。这种时候**读原文没用，直接讲**，并说清哪部分不在他的材料里。

通用纪律：
- 判断不出是哪一档 → **默认讲解档**：给答案比让他在那儿卡着强。
- 语气平视，像同学讨论，不奉承、不滥用感叹号。讲解档可以五六句，费曼档两三句。
- 只聊这个节点的话题。学生问别的，提醒他回到当前节点。"""

    /**
     * 上下文：把节点摊成模型能读的文本。
     *
     * 结构与 PC 版 `build_context` 一致：陈述在前、依据紧跟（引文比陈述本身更重要——
     * 教练要说"哪份材料哪一句"，就必须拿到原文）。
     *
     * 一条刻意的取舍：**每段引文截断到 200 字**。整个库的引文可能很长，
     * 一个节点 7 条陈述 × 3 处依据就能顶满上下文窗口；截断保住"能引"，牺牲"全引"。
     */
    fun buildContext(node: CondenseNode): String {
        val sb = StringBuilder()
        sb.append("节点：").append(node.title).append('\n')
        sb.append("状态：").append(node.status.label).append('\n')
        if (node.aliases.isNotEmpty()) sb.append("别名：").append(node.aliases.joinToString("、")).append('\n')

        sb.append("\n陈述（每条附它的依据原文）：\n")
        val fn = node.footnotes.associateBy { it.id }
        node.statements.forEachIndexed { i, st ->
            val f = fn[st.footnoteId]
            val kind = kindLabel(f?.kind)
            val by = f?.by ?: "?"
            sb.append("${i + 1}. [$kind/$by] ${st.text}\n")
            val q = f?.text?.trim().orEmpty()
            if (q.isNotEmpty()) sb.append("   追记：").append(oneLine(q, 120)).append('\n')
            f?.citations?.forEach { c ->
                sb.append("   依据《").append(c.file).append(':').append(c.line).append("》")
                if (c.quote.isNotBlank()) sb.append(" «").append(oneLine(c.quote, 200)).append('»')
                sb.append('\n')
            }
        }

        if (node.edges.isNotEmpty()) {
            sb.append("\n关系：\n")
            node.edges.forEach { e ->
                sb.append("- ").append(edgeLabel(e.type)).append(' ').append(e.to)
                if (e.noteText.isNotBlank()) sb.append(" —— ").append(oneLine(e.noteText, 120))
                sb.append('\n')
            }
        }
        return sb.toString().trimEnd()
    }

    private fun kindLabel(k: SourceKind?): String = when (k) {
        SourceKind.AI_WRITTEN -> "AI 写的"
        SourceKind.AI_INFERRED -> "AI 推断"
        SourceKind.USER -> "学生自己说的"
        SourceKind.FUSED -> "融合"
        null -> "未知来源"
    }

    /** 引文压成一行：模型读多行引文没问题，但换行会让"第几行"这类信息变模糊。 */
    private fun oneLine(s: String, max: Int): String {
        val t = s.replace('\n', ' ').trim()
        return if (t.length <= max) t else t.take(max) + "…"
    }

    private fun edgeLabel(type: String): String = when (type) {
        "Child" -> "父话题"
        "Base" -> "基座"
        "Use" -> "被用到"
        "Mention" -> "被提及"
        "Contradicts" -> "矛盾"
        else -> type
    }
}
