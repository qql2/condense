package com.qql2.condense.ui

import com.qql2.condense.brain.Relation
import com.qql2.condense.data.CondenseNode

/**
 * 把一个节点渲染成可粘贴的 Markdown。
 *
 * 为什么要有它：节点的价值不只在脑图里——复制出去发给人、贴进笔记、放进 prompt
 * 都是真实用法。以前只能逐条长按复制陈述，关系和原文全靠手动拼。
 *
 * 两条设计约束：
 * 1. **纯函数**。不出 IO、不读偏好、不碰 Clipboard——这样它能被单测钉住，
 *    粘贴出去长什么样，由这个文件一处决定。
 * 2. **不编造**。只渲染节点里真有的东西：原文来自脚注的引文，构建历史来自 built 账本。
 *    没有就不写那一节，不写「暂无」「（无）」这类占位。
 */
object NodeMarkdown {

    /**
     * 复制口径（用户在「设置 → 复制 Markdown」里定）。
     *
     * 默认：带原文、不带构建历史。
     * 原文是「这句话凭什么这么说」，跟着走才有追溯力；构建历史是账本，
     * 复制给别人时多数是噪声，要看时再打开。
     */
    data class Options(
        val withSource: Boolean = true,
        val withHistory: Boolean = false,
    )

    fun render(
        node: CondenseNode,
        relations: List<Relation>,
        options: Options = Options(),
    ): String = buildString {
        append("# ").append(node.title.ifBlank { "（未命名节点）" }).append('\n')

        // 陈述：编号 + 可选原文。原文是脚注里的引文（《文件:行》+ 逐字引用），
        // 用引用块，粘贴到任何 Markdown 里都还看得出「这是原文，不是我的话」。
        if (node.statements.isNotEmpty()) {
            val fn = node.statementFootnotes
            append("\n## 陈述\n\n")
            node.statements.forEachIndexed { i, st ->
                append(i + 1).append(". ").append(st.text.trim()).append('\n')
                if (options.withSource) {
                    val f = fn[st.footnoteId]
                    if (f != null) {
                        if (f.citations.isNotEmpty()) {
                            f.citations.forEach { c ->
                                append("   > 原文《").append(c.file).append(':').append(c.line).append("》：")
                                append(c.quote.trim()).append('\n')
                            }
                        } else if (f.text.isNotBlank()) {
                            // 没有引文的陈述（进待审的那些）：脚注里那行「依据」是它唯一能追溯的东西
                            append("   > 依据：").append(f.text.lineSequence().first().trim()).append('\n')
                        }
                    }
                }
            }
        }

        // 关系：出边在前、入边在后，各自保持邻接表给的顺序。
        // 用 `label`（人话）而不是 `type`（写回磁盘的英文）——复制出去是给人读的。
        val outgoing = relations.filter { it.dir != "in" }
        val incoming = relations.filter { it.dir == "in" }
        if (relations.isNotEmpty()) {
            append("\n## 关系\n\n")
            outgoing.forEach { r ->
                append("- → ").append(r.target)
                if (r.label.isNotBlank()) append("（").append(r.label).append("）")
                if (r.note.isNotBlank()) append("：").append(r.note.trim())
                append('\n')
            }
            incoming.forEach { r ->
                append("- ← ").append(r.target)
                if (r.label.isNotBlank()) append("（").append(r.label).append("）")
                if (r.note.isNotBlank()) append("：").append(r.note.trim())
                append('\n')
            }
        }

        if (options.withHistory && node.built.isNotEmpty()) {
            append("\n## 构建历史\n\n")
            node.built.forEach { b ->
                append("- ").append(stamp(b.at))
                append(" · ").append(viaLabel(b.via))
                b.model?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
                b.src?.takeIf { it.isNotBlank() }?.let { append(" · 《").append(it).append('》') }
                append('\n')
            }
        }
    }

    /**
     * 账本里的时间是 ISO（`2026-10-22T21:32`），写进给人读的文档换成空格隔开。
     *
     * 只动第 11 个字符那一位：别的格式（老数据可能没有 T）原样放过，不猜。
     */
    private fun stamp(at: String): String =
        if (at.length > 10 && at[10] == 'T') at.replaceRange(10, 11, " ") else at
}
