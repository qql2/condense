package com.qql2.condense.brain

import com.qql2.condense.data.CondenseNode

/**
 * 一个节点在**两个方向**上的关系。
 *
 * 为什么必须有这个：节点文件里只存出边（`edges:`），入边是别人文件里指向我的那些。
 * 只列出边的话，一个只有入边的节点会显示「0 条关系」——而脑图上明明画着线，
 * 用户看到的是自相矛盾的信息。
 *
 * 方向决定用哪张词表（与 PC 端一致）：
 * - 出边 `我 -Child-> Y`：Y 是**父话题** → 用反向表
 * - 入边 `X -Child-> 我`：X 是**子话题** → 用原表
 * 词表说的都是「对面那个节点是什么」，不是这条边叫什么。
 */
data class Relation(
    val label: String,
    val target: String,
    val note: String,
    val status: String,
    /** "out" = 我指向它；"in" = 它指向我。 */
    val dir: String,
    /**
     * 边说明的脚注 id（`e-N`）。**入边为 null**：入边写在别人的文件里，
     * 在这个节点上改/删是不成立的（要改得去对面那个节点）。UI 靠这个判只读。
     */
    val noteId: String? = null,
    /** 原始类型（Child/Base/…）。label 是给人看的词，type 才是写回磁盘的值。 */
    val type: String? = null,
)

private val LABEL_OUT = mapOf(
    "Child" to "父话题",
    "Base" to "基座",
    "Use" to "被用到",
    "Mention" to "被提及",
    "Contradicts" to "矛盾",
)

private val LABEL_IN = mapOf(
    "Child" to "子话题",
    "Base" to "基于",
    "Use" to "用到",
    "Mention" to "提及",
    "Contradicts" to "矛盾",
)

fun relationsOf(node: CondenseNode, all: List<CondenseNode>): List<Relation> {
    val out = node.edges.map { e ->
        Relation(LABEL_OUT[e.type] ?: e.type, e.to, e.noteText, e.status, "out", e.noteId, e.type)
    }
    val inEdges = all.asSequence()
        .filter { it.title != node.title }
        .flatMap { other -> other.edges.asSequence().map { other to it } }
        .filter { (_, e) -> e.to == node.title }
        .map { (other, e) ->
            // 入边不带 noteId：它写在别人的文件里，在这个节点上改不了
            Relation(LABEL_IN[e.type] ?: e.type, other.title, e.noteText, e.status, "in")
        }
        .toList()
    // 出边在前（这是节点文件里自己写的），入边在后
    return out + inEdges
}

/**
 * 边类型 → 画在脑图连线中点的短标签（S11）。
 *
 * **方向决定用词**：`Child` 指向父，所以「中心 → 父」这条线上写「父话题」，
 * 反过来（父 → 中心）写「子话题」。词说的是「对面那个节点是什么」，不是这条边叫什么。
 * 与抽屉里的 [relationsOf] 同一套词表——同一个关系在两个地方不能叫两个名字。
 */
fun edgeLabel(type: String, dir: String): String = when (type) {
    "Child" -> if (dir == "out") "父话题" else "子话题"
    "Base" -> if (dir == "out") "基座" else "基于"
    "Use" -> if (dir == "out") "被用到" else "用到"
    "Mention" -> if (dir == "out") "被提及" else "提及"
    "Contradicts" -> "矛盾"
    else -> type
}
