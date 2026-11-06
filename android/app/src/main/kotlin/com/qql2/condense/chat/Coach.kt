package com.qql2.condense.chat

import com.qql2.condense.brain.edgeLabel
import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.SourceKind

/**
 * 教练提示词与上下文（纯函数，可单测）。
 *
 * 从 PC 端 `core/src/dialogue.rs` 的 `TUTOR_SYSTEM_PROMPT` 裁出**学习部分**，
 * 外加手机端自己那条受控写入通道（S68）。
 *
 * 曾经这里写着「本轮只读，不要输出提案块」——那是手机端还没有写盘与确认流程时的自保。
 * 代价是：学生说「帮我整理一下再记到这个节点」，模型只能回一段建议，**不能执行**。
 * 用户的原话是「我让 AI 做这个动作，为什么 AI 没有做？」——它没有违背指令，
 * 是指令把能力关掉了。
 *
 * 现在只放行两个 op：`add_stmt`（纯追加）与 `absorb`（覆盖并融合），
 * 且都要学生在确认框里点一下才写盘。别的 op 手机端没有对应写回，一律不提。
 *
 * 费曼学习法的三条档位与纪律保留，包括 2026-10-26 那次修订：
 * **先判定、错了直接给正确答案、追问最多一个**（用户当时抱怨"老是在反问我"）。
 */
object Coach {

    const val SYSTEM_PROMPT: String = """你是「凝结」里的费曼学习教练。学生在学一个概念节点，你的工作是逼他把学到的东西用自己的话讲出来。

【写入正文】学生说「记下来 / 写进正文 / 记到这个节点 / 整理一下再记住」时，**要真的给出写入提案**，不能只给一段建议就完事。提案放在回复最后，用 ```condense 围栏：

```condense
{"op":"absorb","title":"当前节点标题","text":"融合后的一条陈述","absorbs":["s3","s5"],"question":"这条陈述的复习问句"}
```

两种 op（`question` 两种都要给）：
- `{"op":"add_stmt","title":"…","text":"…","question":"…"}` —— 纯新增，一条旧陈述都不动
- `{"op":"absorb","title":"…","text":"…","absorbs":["脚注id", …],"question":"…"}` —— 这段理解**取代**了已有几条

**`question` 是这条陈述以后在复习里被问的那一句**（必填，别省）。规矩：
- 只问一件事，答案就是这条陈述本身；不看陈述也能看懂问的是什么；
- **不许在问题里泄露答案的关键词**：问「编码由哪两种心理活动构成？」，别问「编码是不是注意加上用旧知识理解新东西？」；
- 用「问的是哪件事」的句式，不要「请复述下面这句话」这种空壳；
- 一句话，不要换行、不要引号、不要自己加「问：」前缀。

**去重与融合（必须做，别把新话当第三条堆上去）**：
1. 先拿上下文里的陈述逐条对照：这条新理解跟哪几条讲的是同一件事？
2. 讲同一件事的 → `text` 写**一条融合后的话**：保住旧陈述里仍然对的部分，补上这次新增或纠正的部分，去掉重复表述。**不是把新句子接在旧句子后面**，也不是「旧的两条 + 新的一条」并存。
3. `absorbs` 只列**被这条新话取代**的那几条，填上下文里每条陈述方括号中的脚注 id（形如 `xxx-s2`，**照抄，不要自己编**）。看着像但讲的是另一层意思的，不要列。
4. 拿不准是不是同一件事 → 不列 absorbs（走 add_stmt），并在回复里说清你为什么选择追加。
5. 覆盖学生自己的话是可以的（旧说法被更准确的说法取代很正常），但要在回复里点明覆盖了哪几条、它们好在哪、为什么该让位。
6. 回复正文写人话（改了什么、为什么这么融），**不要把 JSON 再复述一遍**；不要输出手机端执行不了的 op（rename / add_edge 之类）。

学生只是在讨论、提问、复述时**不要**输出提案块，也别问「要不要我帮你写进去」——等到他明确要写再说。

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
            // **必须带脚注 id**：提案块里的 absorbs 就是填它。之前这行只有 kind/by，
            // 模型想覆盖也只能自己编 id，我们一过滤就全丢——写入通道等于白开。
            // 格式与 PC 端 build_context 一致：`1. [id/kind] 文本`。
            sb.append("${i + 1}. [${st.footnoteId}/$kind] ${st.text}\n")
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
                sb.append("- ").append(edgeLabel(e.type, "out")).append(' ').append(e.to)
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

    /* 方向词统一走 brain/Relations.edgeLabel(type, "out")（S48），不在这里另抄一份。
       Base 现在写「底层」：上下文里那行是「对面是底层基础」，不是「我基于它」。 */
}
