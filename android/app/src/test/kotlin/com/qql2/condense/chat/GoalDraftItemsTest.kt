package com.qql2.condense.chat

import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.Edge
import com.qql2.condense.data.Statement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 细粒度目标起草（S158）。
 *
 * 锁三类会**静默烧钱或静默写坏数据**的地方：
 * 1. 分批算错 → 请求数翻倍或漏掉节点；
 * 2. 解析太松 → 把模型编的 id 写进目标，复习队列里谁也点不到；
 * 3. 提示词不截断 → 一批 6 个节点的正文撑爆上下文。
 */
class GoalDraftItemsTest {

    private fun node(title: String, stmts: List<Pair<String, String>>, edges: List<Edge> = emptyList()) =
        CondenseNode(
            title = title,
            statements = stmts.map { Statement(it.second, it.first) },
            edges = edges,
        )

    @Test
    fun `分批_33 个核心节点分成 6 批_请求数与耗时按批算`() {
        val cores = (1..33).map { "节点$it" }
        val p = GoalDraftItems.plan(cores)
        assertEquals(6, p.batches.size)
        assertEquals(6, p.requests)
        assertEquals("每批 20 秒的经验值", 120, p.seconds)
        assertEquals("最后一批只剩 3 个", 3, p.batches.last().size)
    }

    @Test
    fun `分批_超过上限只处理前 40 个_并说清楚截断`() {
        val cores = (1..60).map { "节点$it" }
        val p = GoalDraftItems.plan(cores)
        assertEquals(GoalDraftItems.MAX_CORES, p.batches.sumOf { it.size })
        assertTrue("必须告诉用户被截断了（实际：${GoalDraftItems.costLine(60)}）",
            GoalDraftItems.costLine(60).contains("前 40"))
    }

    @Test
    fun `代价说明_带量级_不是空话`() {
        val line = GoalDraftItems.costLine(12)
        assertTrue("要有请求数（实际：$line）", line.contains("2 次请求"))
        assertTrue("要有耗时量级", line.contains("分钟") || line.contains("1 分钟"))
        assertTrue("要说明 token 倍数", line.contains("倍"))
    }

    @Test
    fun `解析_认 items 外层`() {
        val raw = """{"items":{"居民医保":["s1","s3"],"待业参加居民医保":["s4"]}}"""
        val m = GoalDraftItems.parse(raw)
        assertEquals(listOf("s1", "s3"), m?.get("居民医保"))
        assertEquals(listOf("s4"), m?.get("待业参加居民医保"))
    }

    @Test
    fun `解析_模型省掉 items 外层也认`() {
        val raw = """{"居民医保":["s1","s2"]}"""
        assertEquals(listOf("s1", "s2"), GoalDraftItems.parse(raw)?.get("居民医保"))
    }

    @Test
    fun `解析_带围栏和前后解释也能抠出 JSON`() {
        val raw = """
挑完了：
```json
{"items":{"甲":["a1"]}}
```
        """.trimIndent()
        assertEquals(listOf("a1"), GoalDraftItems.parse(raw)?.get("甲"))
    }

    @Test
    fun `解析_不是 JSON 就返回 null_不猜`() {
        assertNull(GoalDraftItems.parse("我觉得这两条都挺重要的"))
        assertNull(GoalDraftItems.parse("""{"items":{}}"""))
    }

    @Test
    fun `解析_单节点超上限时截断`() {
        val ids = (1..20).map { "s$it" }
        val raw = """{"items":{"甲":["${ids.joinToString("\",\"")}"]}}"""
        assertEquals(GoalDraftItems.MAX_PER_NODE, GoalDraftItems.parse(raw)?.get("甲")?.size)
    }

    @Test
    fun `收敛_模型编的 id 一律丢掉_只留真实存在的`() {
        val n = node(
            "居民医保",
            listOf("s1" to "全称城乡居民基本医疗保险", "s2" to "通常不设个人账户"),
            listOf(Edge(type = "Child", to = "中国基本医疗保险", noteId = "e-1", noteText = "两类制度之一")),
        )
        val picks = mapOf("居民医保" to listOf("s1", "s9", "e-1", "e-9"), "不存在的节点" to listOf("s1"))
        val out = GoalDraftItems.sanitize(picks, listOf(n))
        assertEquals(listOf("s1", "e-1"), out["居民医保"])
        assertFalse("不存在的节点整个丢掉", out.containsKey("不存在的节点"))
    }

    @Test
    fun `收敛_一条都没挑中的节点不出现在结果里_由调用方按整节点降级`() {
        val n = node("甲", listOf("s1" to "内容"))
        assertTrue(GoalDraftItems.sanitize(mapOf("甲" to listOf("x1")), listOf(n)).isEmpty())
    }

    @Test
    fun `提示词_每条陈述只露前 90 字_避免一批撑爆上下文`() {
        val long = "很长的陈述".repeat(100)
        val n = node("甲", listOf("s1" to long))
        val u = GoalDraftItems.user(listOf(n), "目标")
        assertTrue("必须带 id", u.contains("s1"))
        assertTrue("必须截断（实际长度 ${u.length}）", u.length < long.length)
        assertTrue(u.contains("目标"))
    }

    @Test
    fun `提示词_关系要带 noteId 与类型`() {
        val n = node("甲", emptyList(), listOf(Edge(type = "Use", to = "乙", noteId = "e-7", noteText = "说明")))
        val u = GoalDraftItems.user(listOf(n), "目标")
        assertTrue(u.contains("e-7"))
        assertTrue(u.contains("Use"))
        assertTrue(u.contains("乙"))
    }
}
