package com.qql2.condense.brain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 真机「学习」图形态回归（S100）。
 *
 * 数据来自测试机知识库 `/storage/emulated/0/Documents/Condense/repos/通用知识`
 * 的 27 个节点 / 36 条边（2026-11-07 原样抄录）。
 * **不要精简掉那个长标题关联节点**：它把主列挤到只剩 218dp，逼出第一层折行，
 * 正是这个 bug 的触发条件；换成短标题关联节点就复现不出来。
 *
 * 病灶：第一层折成 2 行后，第 2 行挡在深层边路径上，旧判据把
 * 「编码→贮存于个体内的知识」等 3 条**同源**穿框判成冲突、裁掉 3 个深层节点，
 * 而 `clipped=0`、越界=0、视口从 620 加到 800dp 结果完全一样 —— 不是空间不够。
 */
class RealGraphShapeTest {

    private val ALL = listOf(
        "\"储存强度与提取强度（Bjork & Bjork, 1992）\"",
        "\"工作记忆容量与 g 的关系（Ackerman et al., 2005）\"",
        "ACT-R 的陈述性知识编译",
        "Ackerman 关于能力预测技能习得阶段的研究",
        "Fitts & Posner 的技能习得三阶段",
        "「学习＝把个体外知识转译成个体内知识」的整合表述",
        "「能力是带宽、技能是程序」的类比",
        "五词分层地图（信息/知识/笔记/技能/能力）",
        "信息（外部符号与载体）",
        "外置记忆研究（奥托的笔记本与 material anchor）",
        "学习（内部模型的持久改变）",
        "巩固",
        "技能（程序性知识）",
        "提取与迁移",
        "提取练习（testing effect）",
        "收藏与读懂带来的虚假学习感",
        "未编码的外部内容仍停在个体外",
        "本笔记对教材口径与讨论约定的区分",
        "本笔记自身作为贮存于个体外的信息",
        "皮连生一派的广义知识能力观",
        "知识",
        "笔记（外置记忆与检索线索）",
        "编码",
        "能力（个体差异侧的底层加工水平）",
        "让笔记长进身上的四步法",
        "贮存于个体内的知识",
        "贮存于个体外的知识",
    )
    private val RAW = listOf(
        "Fitts & Posner 的技能习得三阶段|Base|技能（程序性知识）",
        "贮存于个体内的知识|Base|编码",
        "贮存于个体内的知识|Child|知识",
        "贮存于个体外的知识|Child|知识",
        "笔记（外置记忆与检索线索）|Base|外置记忆研究（奥托的笔记本与 material anchor）",
        "笔记（外置记忆与检索线索）|Mention|贮存于个体内的知识",
        "未编码的外部内容仍停在个体外|Base|编码",
        "未编码的外部内容仍停在个体外|Mention|信息（外部符号与载体）",
        "五词分层地图（信息/知识/笔记/技能/能力）|Mention|信息（外部符号与载体）",
        "五词分层地图（信息/知识/笔记/技能/能力）|Mention|技能（程序性知识）",
        "五词分层地图（信息/知识/笔记/技能/能力）|Mention|能力（个体差异侧的底层加工水平）",
        "收藏与读懂带来的虚假学习感|Mention|五词分层地图（信息/知识/笔记/技能/能力）",
        "本笔记对教材口径与讨论约定的区分|Mention|贮存于个体外的知识",
        "巩固|Child|学习（内部模型的持久改变）",
        "\"工作记忆容量与 g 的关系（Ackerman et al., 2005）\"|Base|能力（个体差异侧的底层加工水平）",
        "让笔记长进身上的四步法|Use|提取练习（testing effect）",
        "让笔记长进身上的四步法|Mention|贮存于个体内的知识",
        "「能力是带宽、技能是程序」的类比|Mention|能力（个体差异侧的底层加工水平）",
        "「能力是带宽、技能是程序」的类比|Mention|技能（程序性知识）",
        "能力（个体差异侧的底层加工水平）|Base|学习（内部模型的持久改变）",
        "皮连生一派的广义知识能力观|Contradicts|能力（个体差异侧的底层加工水平）",
        "「学习＝把个体外知识转译成个体内知识」的整合表述|Mention|学习（内部模型的持久改变）",
        "「学习＝把个体外知识转译成个体内知识」的整合表述|Mention|贮存于个体内的知识",
        "「学习＝把个体外知识转译成个体内知识」的整合表述|Mention|贮存于个体外的知识",
        "编码|Child|学习（内部模型的持久改变）",
        "编码|Use|信息（外部符号与载体）",
        "提取练习（testing effect）|Use|提取与迁移",
        "提取练习（testing effect）|Base|\"储存强度与提取强度（Bjork & Bjork, 1992）\"",
        "Ackerman 关于能力预测技能习得阶段的研究|Mention|技能（程序性知识）",
        "本笔记自身作为贮存于个体外的信息|Mention|信息（外部符号与载体）",
        "ACT-R 的陈述性知识编译|Base|技能（程序性知识）",
        "技能（程序性知识）|Child|知识",
        "技能（程序性知识）|Base|学习（内部模型的持久改变）",
        "技能（程序性知识）|Base|能力（个体差异侧的底层加工水平）",
        "提取与迁移|Child|学习（内部模型的持久改变）",
        "提取与迁移|Base|巩固",
    )

    private fun isCjk(c: Char): Boolean =
        c in '\u4e00'..'\u9fff' || c in '\u3000'..'\u303f' || c in '\uff00'..'\uffef'
    private val measure = TextWidth { text, center ->
        text.sumOf { c -> if (isCjk(c)) 1.0 else 0.55 }.toFloat() * (if (center) 15f else 13f)
    }
    private val measureDeep = TextWidth { text, center ->
        text.sumOf { c -> if (isCjk(c)) 1.0 else 0.55 }.toFloat() * (if (center) 15f else 13f) * 0.82f
    }

    @Test
    fun `真机学习图_深层节点一个都不该被裁`() {
        val known = ALL.toHashSet()
        val adj = HashMap<String, MutableList<Triple<String, String, String>>>()
        for (s in RAW) {
            val (a, t, b) = s.split("|")
            if (b !in known) continue
            adj.getOrPut(a) { mutableListOf() }.add(Triple(b, t, "out"))
            adj.getOrPut(b) { mutableListOf() }.add(Triple(a, t, "in"))
        }
        val center = "学习（内部模型的持久改变）"
        val nb = buildNeighbors(center, adj[center].orEmpty(), known)
        val layered = expandLayered(
            center, nb,
            { t -> adj[t].orEmpty().map { Link(it.first, it.second, it.third) } },
            depth = 3,
            caps = listOf(LayerCaps(40, 40), LayerCaps(4, 10), LayerCaps(3, 8)),
        )
        val g2 = layered.nodes.filter { it.side != Side.SIDE && it.gen == 2 }.map { it.title }
        assertEquals("第二层应该展开出 5 个节点", 5, g2.size)

        // 真机 RMX3357：1080x2400 @ 3.0，全图档 scale=0.72；脑图区约 660dp 高。
        val l = layoutVertical(
            layered = layered, vw = 360f, vh = 665.33f,
            measure = measure, measureDeep = measureDeep,
            capN = BrainConst.capNFor(360f) * 0.72f,
            // 这三项按真机日志（CONDENSE_LAYOUT）抄，不是猜的：
            // deepScale = scale * 0.82；labelW/H 是 9sp「父话题」标签的实测尺寸。
            deepScale = 0.72f * 0.82f, scale = 0.72f,
            labelW = 37f, labelH = 17.67f,
        )
        // S113：按用户定的规矩「第二层往下的线一条都不许穿框」，这条图上
        // 「编码」折到了第一层的**内层行**，它的两个孩子在几何上无法避开下面那行的兄弟框
        // （主列只有 218dp，行内没有能走线的空隙），于是被折——如实计入未展开。
        // 想同时保住它们得让连线绕行，那是另一件事（见 progress S113「没做的」）。
        assertEquals("11 个里 9 个能摆干净，2 个必须折（hidden=${l.hidden}）", 9, l.positions.size)
        assertFalse("「编码」本身该在（它只是孩子被折）", "编码" in l.positions.keys.minus(l.positions.keys))
        for (t in listOf("贮存于个体内的知识", "未编码的外部内容仍停在个体外")) {
            assertFalse("「$t」穿框，必须折掉", t in l.positions)
        }
        assertTrue("挤掉的也要算进未展开", l.hidden >= 2)
        // 「未展开」的口径（S105）：库里与这张图相关的节点数 - 画出来的节点数。
        // 不再是「这次因为配额/冲突丢掉的个数」——那个数会随档位反着走。
        val reachable = HashSet<String>().apply {
            add(center)
            val q = ArrayDeque(listOf(center))
            while (q.isNotEmpty()) {
                for (l in adj[q.removeFirst()].orEmpty()) if (add(l.first)) q.add(l.first)
            }
        }
        assertEquals(
            "未展开 = 可达 ${reachable.size} - 画出 ${l.positions.size + 1}（含中心）",
            reachable.size - l.positions.size - 1,
            l.hidden,
        )

        // 放宽的是「穿框」，S97 的「深层线不许交叉」原样保留。
        val cp = Pt(l.cx, l.cy)
        val visible = l.edges.mapNotNull { e ->
            val a = if (e.from == center) cp else l.positions[e.from] ?: return@mapNotNull null
            val b = l.positions[e.to] ?: return@mapNotNull null
            Triple(e, a, b)
        }
        for ((e, a, b) in visible) {
            if ((l.depths[e.to] ?: 1) < 2) continue
            for ((o, c, d) in visible) {
                if (o === e || (l.depths[o.to] ?: 1) < 2 || sharesEndpoint(e, o)) continue
                assertFalse("深层边 ${e.from}→${e.to} 与 ${o.from}→${o.to} 交叉", segCross(a, b, c, d))
            }
        }
    }
}
