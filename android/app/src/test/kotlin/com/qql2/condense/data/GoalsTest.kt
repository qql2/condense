package com.qql2.condense.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * goals.json 解析。真实文件是**人手写过**的（PC 端点几下就可能留下半截），
 * 所以容错口径是「坏一条就跳一条」，而不是「坏一处整份读不出来」——
 * 目标是辅助信息，不该成为「打不开知识库」的理由。
 */
class GoalsTest {

    private val real = """
        {"goals":[{"id":"g1a1696feb03","title":"手部交互 demo","created":"2026-10-23T23:45","note":null,
        "nodes":{"Unity 的 AR Foundation":3,"XREAL SDK 的 Hand Tracking（手部追踪）":3,"XREAL SDK 3.0.0 的 26 关节手部追踪":2},
        "log":[{"at":"2026-10-23T23:45","by":"你","what":"手动创建"}]}],"active":"g1a1696feb03"}
    """.trimIndent()

    @Test
    fun `解析真实文件`() {
        val g = parseGoals(real)
        assertEquals(1, g.goals.size)
        val goal = g.activeGoal!!
        assertEquals("手部交互 demo", goal.title)
        assertEquals(3, goal.nodes.size)
        assertEquals(3, goal.nodes["Unity 的 AR Foundation"])
        assertEquals(2, goal.nodes["XREAL SDK 3.0.0 的 26 关节手部追踪"])
        assertEquals(1, goal.logCount)
    }

    @Test
    fun `条目二分_两种写法都认`() {
        // S75b：items 是「在目标里的条目 id」数组。旧的数字表也认（>=2 算在，1 算不在）
        val json = """
            {"goals":[{"id":"g1","title":"搞懂编码","created":"2026-11-06T13:00","note":null,
            "items":{"编码":["编码-s1","编码-s3"]},"log":[]}],"active":"g1"}
        """.trimIndent()
        val g = parseGoals(json).activeGoal!!
        assertEquals(2, g.itemCount("编码"))
        assertEquals(2, g.itemTotal)
        assertTrue(g.hasItem("编码", "编码-s1"))
        assertFalse(g.hasItem("编码", "编码-s2"))
        assertTrue(g.inGoal("编码"))
        assertEquals("节点级视图只表达「在」", 2, g.nodes["编码"])
        assertFalse(g.isLegacy)

        // 中途版的数字表：3/2 算在，1 不算
        val numpad = """
            {"goals":[{"id":"g1","title":"旧","created":"","note":null,
            "items":{"编码":{"编码-s1":3,"编码-s2":2,"编码-s3":1}},"log":[]}],"active":"g1"}
        """.trimIndent()
        val b = parseGoals(numpad).activeGoal!!
        assertEquals(listOf("编码-s1", "编码-s2"), b.items["编码"])
    }

    @Test
    fun `旧文件仍然可用_并标记为待迁移`() {
        val g = parseGoals(real).activeGoal!!
        assertEquals(3, g.nodes.size)
        assertEquals("没迁移时 items 是空的，itemTotal 应为 0", 0, g.itemTotal)
    }

    @Test
    fun `active 指向不存在的目标时按没有目标处理`() {
        // 不崩、不猜：宁可「没有激活目标」
        val g = parseGoals(real.replace("\"active\":\"g1a1696feb03\"", "\"active\":\"g-gone\""))
        assertEquals(1, g.goals.size)
        assertNull(g.activeGoal)
    }

    @Test
    fun `坏 JSON 返回空而不是抛`() {
        assertTrue(parseGoals("{ not json").goals.isEmpty())
        assertTrue(parseGoals("").goals.isEmpty())
        assertTrue(parseGoals("[]").goals.isEmpty())
    }

    @Test
    fun `坏条目单独跳过_好的照读`() {
        val mixed = """
            {"goals":[
              {"id":"a","title":"好的","nodes":{"X":3}},
              {"id":"b"},
              {"title":"没有 id","nodes":{}},
              {"id":"c","title":"也好的","nodes":{}}
            ],"active":"c"}
        """.trimIndent()
        val g = parseGoals(mixed)
        assertEquals(listOf("好的", "也好的"), g.goals.map { it.title })
        assertEquals("c", g.activeGoal?.id)
    }

    @Test
    fun `权重不是数字时忽略那一条_不丢整个目标`() {
        val g = parseGoals("""{"goals":[{"id":"a","title":"T","nodes":{"X":3,"Y":"三","Z":1}}],"active":"a"}""")
        val goal = g.activeGoal!!
        assertEquals(setOf("X", "Z"), goal.nodes.keys)
    }


    @Test
    fun `没有 goals 字段返回空`() {
        assertTrue(parseGoals("""{"other":1}""").goals.isEmpty())
    }

    @Test
    fun `排除表解析_缺字段是常态不是坏文件`() {
        // 内核只在非空时写 excluded（S196），所以缺字段的占比很高
        val none = parseGoals("""{"goals":[{"id":"a","title":"T","items":{}}],"active":"a"}""")
        val g0 = none.activeGoal!!
        assertTrue(g0.excludedNodes.isEmpty())
        assertEquals(0, g0.excludedItemTotal)

        val withEx = parseGoals(
            """
            {"goals":[{"id":"a","title":"T","items":{"甲":["甲-s1"]},
            "excluded":{"nodes":["被移出的","另一个"],"items":{"甲":["甲-s2","甲-s3"]}}}],"active":"a"}
            """.trimIndent(),
        )
        val g = withEx.activeGoal!!
        assertEquals(listOf("被移出的", "另一个"), g.excludedNodes)
        assertEquals(2, g.excludedItemTotal)
        assertTrue(g.isExcludedNode("被移出的"))
        assertFalse(g.isExcludedNode("甲"))
        // 排除表不能反过来污染「在目标里」的判断
        assertEquals(1, g.itemTotal)
        assertTrue(g.inGoal("甲"))
    }

    @Test
    fun `排除表里坏一条只跳那一条`() {
        val g = parseGoals(
            """
            {"goals":[{"id":"a","title":"T","items":{},
            "excluded":{"nodes":["好的"],"items":{"甲":["甲-s1"],"乙":"也不是数组"}}}],"active":"a"}
            """.trimIndent(),
        ).activeGoal!!
        assertEquals(listOf("好的"), g.excludedNodes)
        assertEquals("乙 那条坏掉不影响甲", listOf("甲-s1"), g.excludedItems["甲"])
        assertNull(g.excludedItems["乙"])

        // 容器整体类型错了（手改坏）：当没有，不抛、也不连累 items 解析
        val bad = parseGoals(
            """{"goals":[{"id":"a","title":"T","items":{"甲":["甲-s1"]},"excluded":"x"}],"active":"a"}""",
        ).activeGoal!!
        assertTrue(bad.excludedNodes.isEmpty() && bad.excludedItems.isEmpty())
        assertEquals(1, bad.itemTotal)
    }

    @Test
    fun `S254_legacy 与 items 并存时不丢待展开节点`() {
        // 内核 S197 起：整节点「+ 目标」会先记 legacy_nodes 等下次启动展开。
        // 老解析「有 items 就只认 items」会把刚加进来的整节点抹掉 → chip 又变回「+ 目标」。
        val g = parseGoals(
            """
            {"goals":[{"id":"g1","title":"T","created":"","items":{"甲":["甲-乙一"]},
            "nodes":{"甲":3,"乙":3,"丙":1},"log":[]}],"active":"g1"}
            """.trimIndent(),
        ).activeGoal!!
        assertTrue(g.inGoal("甲"))
        assertTrue("待展开节点也算在目标里", g.inGoal("乙"))
        assertFalse("档位 1 不算在", g.inGoal("丙"))
        assertEquals(setOf("甲", "乙", "丙"), g.nodes.keys)
        assertEquals(setOf("乙", "丙"), g.legacyNodes.keys)
    }

    @Test
    fun `S254_marks 解析与标签_只认已知状态`() {
        val g = parseGoals(
            """
            {"goals":[{"id":"g1","title":"T","created":"","items":{"甲":["甲-乙一"]},
            "marks":{"甲":{"甲-乙一":"user_in","甲-乙二":"ai_out","甲-乙三":"乱写的"}},"log":[]}],"active":"g1"}
            """.trimIndent(),
        ).activeGoal!!
        assertEquals(MARK_USER_IN, g.markOf("甲", "甲-乙一"))
        assertEquals(MARK_AI_OUT, g.markOf("甲", "甲-乙二"))
        assertNull("未知状态当没记录", g.markOf("甲", "甲-乙三"))
        assertNull("没出现过的条目 = 未看过", g.markOf("甲", "甲-乙四"))
        assertNull(g.markOf("没有的节点", "x"))
        assertEquals("你手动加入", markLabel(g.markOf("甲", "甲-乙一")))
        assertEquals("还没判定过", markLabel(null))
        assertEquals("AI 排除过 · 你手动加回", markLabel(MARK_AI_OUT_USER_IN))
    }

    @Test
    fun `S254_marks 缺字段与坏值容错`() {
        val none = parseGoals("""{"goals":[{"id":"a","title":"T","items":{}}],"active":"a"}""").activeGoal!!
        assertTrue(none.marks.isEmpty())
        val bad = parseGoals(
            """{"goals":[{"id":"a","title":"T","items":{},
            "marks":{"甲":{"ok":"ai_in","bad":"nope"},"乙":"不是对象"}}],"active":"a"}""",
        ).activeGoal!!
        assertEquals(mapOf("甲" to mapOf("ok" to MARK_AI_IN)), bad.marks)
    }
}
