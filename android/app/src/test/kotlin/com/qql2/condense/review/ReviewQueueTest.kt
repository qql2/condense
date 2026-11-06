package com.qql2.condense.review

import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.Edge
import com.qql2.condense.data.Footnote
import com.qql2.condense.data.NodeStatus
import com.qql2.condense.data.Srs
import com.qql2.condense.data.Statement
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 复习队列（纯函数）。口径必须与 Web `Recall.jsx` 一致——同一张卡在电脑和手机上
 * 必须是同一个队列、同一个顺序，两边口径一岔，「电脑说复习过了、手机又排出来」
 * 比功能缺失更伤。测试用例直接从 Web 的行为语义翻译过来。
 */
class ReviewQueueTest {

    private val now: LocalDateTime = LocalDateTime.parse("2026-10-28T20:00:00")
    private val today = "2026-10-28"

    private fun node(
        title: String,
        status: NodeStatus = NodeStatus.FORMAL,
        statements: List<Pair<String, String>> = emptyList(), // (id, due?) 用 srsStmt
        edges: List<Pair<String, String>> = emptyList(), // (id, due?) 用 srsEdge
        srsStmt: Map<String, Srs> = emptyMap(),
        srsEdge: Map<String, Srs> = emptyMap(),
    ): CondenseNode = CondenseNode(
        title = title,
        status = status,
        aliases = emptyList(),
        srs = Srs(),
        srsStmt = srsStmt,
        srsEdge = srsEdge,
        edges = edges.map { Edge("Related", "x", "正式", it.first, "说明") },
        built = emptyList(),
        statements = statements.map { Statement("内容", it.first) },
        footnotes = (statements.map { it.first } + edges.map { it.first }).map {
            Footnote(it, null, null, null, "说明", emptyList(), emptyList())
        },
    )

    /* ── pendingItems：准入口径 ── */

    @Test
    fun `未排期的条目算待复习`() {
        val n = node("A", statements = listOf("s1" to "s1"), edges = listOf("e1" to "e1"))
        val p = pendingItems(n, today, now)
        assertEquals(2, p.size)
        assertTrue(p.all { it.due == null })
    }

    @Test
    fun `到期和逾期的都算_未来的不算`() {
        val n = node(
            "A",
            statements = listOf("s1" to "s1", "s2" to "s2", "s3" to "s3"),
            srsStmt = mapOf(
                "s1" to Srs(due = "2026-10-27"), // 逾期
                "s2" to Srs(due = "2026-10-28"), // 今天到期
                "s3" to Srs(due = "2026-10-29"), // 未来
            ),
        )
        val p = pendingItems(n, today, now)
        assertEquals(listOf("s1", "s2"), p.map { it.id })
    }

    @Test
    fun `埋卡中的不算_过期埋卡照算`() {
        val n = node(
            "A",
            statements = listOf("s1" to "s1", "s2" to "s2", "s3" to "s3"),
            srsStmt = mapOf(
                "s1" to Srs(due = today, snooze = "2026-10-28T21:00"), // 埋卡中（现在 20:00）
                "s2" to Srs(due = today, snooze = "2026-10-28T19:00"), // 埋卡已过期
                "s3" to Srs(due = today), // 没埋
            ),
        )
        val p = pendingItems(n, today, now)
        assertEquals(listOf("s2", "s3"), p.map { it.id })
    }

    /* ── buildQueue：准入 + 排序 ── */

    @Test
    fun `候选和没有待复习条目的都不进队列`() {
        val nodes = listOf(
            node("候选", NodeStatus.CANDIDATE, statements = listOf("s1" to "s1")),
            node("没有到期", NodeStatus.FORMAL, statements = listOf("s1" to "s1"), srsStmt = mapOf("s1" to Srs(due = "2026-12-01"))),
            node("正式有到期", NodeStatus.FORMAL, statements = listOf("s1" to "s1")),
        )
        val q = buildQueue(nodes, today, now)
        assertEquals(listOf("正式有到期"), q.map { it.node.title })
    }

    @Test
    fun `新卡排最前_其余按最早到期升序`() {
        val nodes = listOf(
            node("全排期", statements = listOf("s1" to "s1"), srsStmt = mapOf("s1" to Srs(due = "2026-10-25"))),
            node("新卡", statements = listOf("s1" to "s1")),
            node("逾期", statements = listOf("s1" to "s1"), srsStmt = mapOf("s1" to Srs(due = "2026-10-20"))),
        )
        val q = buildQueue(nodes, today, now)
        // 新卡（有未排期条目）最前；逾期 < 过期几天
        assertEquals(listOf("新卡", "逾期", "全排期"), q.map { it.node.title })
    }

    @Test
    fun `条目全部排到未来的节点退出队列_直到最早那条到期`() {
        // Web 同口径：准入看「待复习条目数 > 0」，全排到未来的节点今天没东西可复习
        val nodes = listOf(
            node("全在未来", statements = listOf("s1" to "s1"), srsStmt = mapOf("s1" to Srs(due = "2026-12-01"))),
            node("今天的", statements = listOf("s1" to "s1")),
        )
        val q = buildQueue(nodes, today, now)
        assertEquals(listOf("今天的"), q.map { it.node.title })
    }

    @Test
    fun `同为新卡按title排序`() {
        val nodes = listOf(
            node("乙", statements = listOf("s1" to "s1")),
            node("甲", statements = listOf("s1" to "s1")),
        )
        val q = buildQueue(nodes, today, now)
        assertEquals(listOf("甲", "乙"), q.map { it.node.title })
    }

    /** 造一个目标（S75：权重住在条目上） */
    private fun goal(items: Map<String, Map<String, Int>>): com.qql2.condense.data.Goal =
        com.qql2.condense.data.Goal(
            id = "g1", title = "测试目标", created = "", note = null,
            items = items, legacyNodes = emptyMap(), logCount = 0,
        )

    /* ── D27 / S75 目标模式：只在显式开启时收敛 ── */

    @Test
    fun `不传目标权重时全部入队_默认行为不变`() {
        val nodes = listOf(
            node("目标内", statements = listOf("s1" to "s1")),
            node("目标外", statements = listOf("s1" to "s1")),
        )
        assertEquals(2, buildQueue(nodes, today, now).size)
        assertEquals(2, buildQueue(nodes, today, now, null).size)
    }

    @Test
    fun `只看目标时按条目档位准入_核心相关进_了解不进`() {
        val nodes = listOf(
            node("了解项", statements = listOf("s1" to "s1")),
            node("核心项", statements = listOf("s1" to "s1")),
            node("相关项", statements = listOf("s1" to "s1")),
            node("目标外", statements = listOf("s1" to "s1")),
        )
        val g = goal(
            mapOf(
                "核心项" to mapOf("s1" to 3),
                "相关项" to mapOf("s1" to 2),
                // 整节点只有「了解」：这一轮不进队（S75 的准入变化）
                "了解项" to mapOf("s1" to 1),
            ),
        )
        val q = buildQueue(nodes, today, now, g)
        assertEquals(listOf("核心项", "相关项"), q.map { it.node.title })
    }

    @Test
    fun `同一个节点里只排标了核心相关的条目`() {
        val nodes = listOf(
            node("编码", statements = listOf("s1" to "s1", "s2" to "s2", "s3" to "s3")),
        )
        val g = goal(mapOf("编码" to mapOf("s1" to 3, "s2" to 1, "s3" to 2)))
        val e = buildQueue(nodes, today, now, g).single()
        assertEquals(setOf("s1", "s3"), e.allowed)
        // 会话里只过白名单内的条目——「了解」的 s2 不该出现在这张卡上
        assertEquals(listOf("s1", "s3"), pendingItems(e.node, today, now, e.allowed).map { it.id })
    }

    @Test
    fun `目标里全是候选或没有到期条目时队列为空`() {
        val nodes = listOf(
            node("目标内但是候选", NodeStatus.CANDIDATE, statements = listOf("s1" to "s1")),
            node("目标外", statements = listOf("s1" to "s1")),
        )
        val q = buildQueue(nodes, today, now, goal(mapOf("目标内但是候选" to mapOf("s1" to 3))))
        assertTrue(q.isEmpty())
    }

    @Test
    fun `白名单外的条目到期也不进队列`() {
        val nodes = listOf(
            node(
                "编码",
                statements = listOf("s1" to "s1", "s2" to "s2"),
                srsStmt = mapOf("s1" to Srs(due = "2026-10-01"), "s2" to Srs(due = "2026-10-01")),
            ),
        )
        val g = goal(mapOf("编码" to mapOf("s1" to 3)))
        val e = buildQueue(nodes, today, now, g).single()
        assertEquals(listOf("s1"), pendingItems(e.node, today, now, e.allowed).map { it.id })
    }
}
