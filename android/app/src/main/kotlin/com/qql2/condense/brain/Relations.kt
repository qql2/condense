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
 * - `Base` 语义是「A 建立在 B 之上」：出边 `我 -Base-> Y` 时 Y 是**底层**基础，
 *   入边 `X -Base-> 我` 时 X 是**顶层**构建者
 *   （S83 定稿；S81 的「下层 / 上层」是相对位置，更早的「基座 / 基于」会把上下说反）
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
    /**
     * **这条边写在哪个节点的文件里**（S191）。
     *
     * 出边就是当前节点；入边是「对面那个节点」。改/删/看历史都要落到这个节点上——
     * 以前入边把 noteId 置空、整行只读，同一个关系在两端一能改一不能改，
     * 用户看到的就是「入度这边点开什么都没有」。方向不同不等于权限不同。
     */
    val ownerTitle: String = "",
)

/**
 * 「对面那个节点是什么」——两张表必须成对、同词性、同句式（S81 定的规矩）。
 *
 * 词换过两轮：最早 `Base` 写作「基座 / 基于」——前者名词、后者动词，
 * 「基于」省略主语，最自然的读法「中心基于对面」与事实**相反**；
 * S81 改成「下层 / 上层」，但「上下」是**相对位置**，容易被读成「相邻的两层」，
 * 分不出哪一端才是地基。S83 定稿「底层 / 顶层」：**绝对端点**，
 * 一端是地基、一端是建在它上面的东西，不会因为「比谁高」而含糊。
 * 仍是 2 字，守住 ≤3 字标签上限。「基础」这层意思交给 [edgeTypeName]，不塞进方向标签。
 */
private val LABEL_OUT = mapOf(
    "Child" to "父话题",
    "Base" to "底层",
    "Use" to "被用到",
    "Mention" to "被提及",
    "Contradicts" to "矛盾",
)

private val LABEL_IN = mapOf(
    "Child" to "子话题",
    "Base" to "顶层",
    "Use" to "用到",
    "Mention" to "提及",
    "Contradicts" to "矛盾",
)

fun relationsOf(node: CondenseNode, all: List<CondenseNode>): List<Relation> {
    val out = node.edges.map { e ->
        Relation(
            LABEL_OUT[e.type] ?: e.type, e.to, e.noteText, e.status, "out",
            e.noteId, e.type, ownerTitle = node.title,
        )
    }
    val inEdges = all.asSequence()
        .filter { it.title != node.title }
        .flatMap { other -> other.edges.asSequence().map { other to it } }
        .filter { (_, e) -> e.to == node.title }
        .map { (other, e) ->
            // 入边的 noteId 与 owner 都要带上（S191）：它写在 **other** 的文件里，
            // 改/删/历史都该落到 other 上，而不是让这一端整行只读。
            Relation(
                LABEL_IN[e.type] ?: e.type, other.title, e.noteText, e.status, "in",
                e.noteId, e.type, ownerTitle = other.title,
            )
        }
        .toList()
    // 出边在前（这是节点文件里自己写的），入边在后
    return out + inEdges
}

/**
 * 边类型 → 画在脑图连线中点的短标签（S11）。
 *
 * **方向决定用词**：`Child` 指向父，所以「中心 → 父」这条线上写「父话题」，
 * 反过来（父 → 中心）写「子话题」。`Base` 正好相反：中心指向的是自己的**底层**基础，
 * 别人指向中心时对面是**顶层**构建者。词说的是「对面那个节点是什么」，不是这条边叫什么。
 * 与抽屉里的 [relationsOf] 同一套词表——同一个关系在两个地方不能叫两个名字。
 *
 * 长度上限：≤3 字。脑图连线标签在短边上按真实像素找位置（S79），4 字会把相邻标签挤掉。
 */
fun edgeLabel(type: String, dir: String): String = when (type) {
    "Child" -> if (dir == "out") "父话题" else "子话题"
    "Base" -> if (dir == "out") "底层" else "顶层"
    "Use" -> if (dir == "out") "被用到" else "用到"
    "Mention" -> if (dir == "out") "被提及" else "提及"
    "Contradicts" -> "矛盾"
    else -> type
}

/**
 * 关系类型 → **中性短名**（S48）。图例、类型 chips、复习卡共用这一份。
 *
 * 与 [edgeLabel] 的分工：脑图连线上要写「对面那个节点是什么」（父话题 / 子话题 /
 * 底层 / 顶层），那是带方向的；图例和选择器只说「这是哪一类关系」，不该带方向。
 * 以前这四种场合各抄一份词表，同一个 `Base` 出现「基座 / 基础」两种叫法，
 * 颜色挂在没有统一名字的东西上，一致性就无从谈起。
 *
 * S81：把「基础」这层语义放到这里（S83 只换方向词，这个中性名没动），
 * `Base` 改叫「基础依赖」——和 `Child` 的「层级」一样是不带方向的关系性质。
 */
fun edgeTypeName(type: String): String = when (type) {
    "Base" -> "基础依赖"
    "Child" -> "层级"
    "Use" -> "使用"
    "Mention" -> "提及"
    "Contradicts" -> "矛盾"
    else -> type.ifBlank { "未分类" }
}
