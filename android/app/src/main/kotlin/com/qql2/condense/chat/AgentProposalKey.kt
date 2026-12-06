package com.qql2.condense.chat

/**
 * 提案的**目标身份**（S177）。
 *
 * ## 为什么不能按「整份参数」去重
 *
 * 原来的去重键是「op + title + 全部参数」。同一件事只要模型换一句措辞，键就变了——
 * 于是同一条陈述上会出现两张一模一样的卡：标题都是「融合「测试节点」的 1 条陈述」，
 * 只有正文措辞不同。真机复现（2026-12-06）：一轮里模型先重提上一轮的旧版本、
 * 再给一个更好的版本，两张卡并列，用户不知道该确认哪张。
 *
 * ## 口径
 *
 * 键只回答一个问题：**这次改的是哪一个东西**。
 * - 陈述类动作：节点 + 脚注 id（融合再加「融合哪几条」这一组 id，因为改的范围不同）；
 * - 关系类动作：起点节点 + noteId（edge.add 是 from + to，类型/说明换了也还是同一条关系）；
 * - 节点类动作：节点身份；
 * - 记忆：规范化后的正文（记忆没有别的身份）。
 *
 * 文本一律规范化（折叠空白、去首尾），但**不忽略措辞差异**——文本本身不是身份，
 * 所以文本变化根本不该进键（陈述类动作按上面几条已经不看 text 了）。
 *
 * 纯函数：放这里才写得出单测。判断逻辑在 `AgentRunner`：同键的第二个提案
 * **替换**第一张卡（那是同一件事的新版本），不并列。
 */
object AgentProposalKey {

    fun of(p: AgentProposal): String = when (p.op) {
        // 融合：同一条陈述、同一组被融合的 id = 同一件事；text 是这次的说法，不算身份
        "stmt.absorb" -> key(p.op, p.title, ids(p.args["absorbs"]))
        "stmt.delete" -> key(p.op, p.title, p.args["footnoteId"])
        "stmt.move" -> key(p.op, p.args["from"], p.args["to"], p.args["footnoteId"])
        // 加关系：(from, to) 就是身份；S171 起 type/note 换一个不算新提案
        "edge.add" -> key(p.op, p.title, p.args["to"])
        // 改/删关系：起点 + noteId 是身份；改类型、改说明都是对同一条的编辑
        "edge.edit", "edge.remove" -> key(p.op, p.title, p.args["noteId"])
        "node.rename" -> key(p.op, p.args["old"] ?: p.title)
        "node.delete" -> key(p.op, p.args["title"] ?: p.title)
        // 记忆没有目标 id，正文就是它的身份；措辞不同算两条（用户确实可能记两条）
        "memory.remember" -> key(p.op, norm(p.args["text"]))
        else -> key(
            p.op,
            p.title,
            p.args.toSortedMap().entries.joinToString("\u0001") { "${it.key}=${norm(it.value)}" },
        )
    }

    private fun key(vararg parts: String?): String = parts.joinToString("\u0000") { it.orEmpty() }

    /** 多行 id 列表 → 排序去重后的单行。模型可能换顺序、换分隔方式，集合才是身份。 */
    private fun ids(raw: String?): String =
        raw.orEmpty()
            .split('\n', ',', '、')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .sorted()
            .joinToString(",")

    /** 折叠空白：模型常在句尾多一个空格或换行，那不该算另一条提案。 */
    private fun norm(s: String?): String =
        s.orEmpty().replace(Regex("\\s+"), " ").trim()
}
