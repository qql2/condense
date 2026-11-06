package com.qql2.condense.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AI 维护建议的解析（S85）。
 *
 * 这块的失败模式很具体：把「这次不用补」误判成「AI 坏了」会逼用户反复重试；
 * 把 `"add": null` 读成一句「null」则会让内核去库里找一个不存在的节点。
 */
class GoalMaintainTest {

    @Test
    fun `标准输出带理由`() {
        val d = GoalMaintain.parse(
            """{"add":["图像追踪","渲染管线"],"why":"这两个是目标建立后新摄入的核心概念"}""",
        )
        assertEquals(listOf("图像追踪", "渲染管线"), d!!.add)
        assertEquals("这两个是目标建立后新摄入的核心概念", d.why)
    }

    @Test
    fun `代码围栏与前后解释都要剥掉`() {
        val d = GoalMaintain.parse(
            """
            我按目标范围筛了一遍：
            ```json
            {"add":["图像追踪"],"why":"新摄入且直接相关"}
            ```
            以上。
            """.trimIndent(),
        )
        assertEquals(listOf("图像追踪"), d!!.add)
    }

    @Test
    fun `add 为空是合法结果_不是解析失败`() {
        val d = GoalMaintain.parse("""{"add":[],"why":"这次没有该补的节点"}""")
        assertTrue("空建议必须是合法的", d != null)
        assertTrue(d!!.add.isEmpty())
    }

    @Test
    fun `缺 add 字段才算坏输出`() {
        assertNull(GoalMaintain.parse("""{"why":"只写了理由"}"""))
        assertNull(GoalMaintain.parse("完全不是 JSON"))
    }

    @Test
    fun `数组里的 null 不能变成假标题`() {
        val d = GoalMaintain.parse("""{"add":["图像追踪",null,"  ","图像追踪"],"why":null}""")
        assertEquals(listOf("图像追踪"), d!!.add)
        assertNull(d.why)
    }

    @Test
    fun `围栏没收尾也要能解析`() {
        val d = GoalMaintain.parse(
            """
            ```json
            {"add":["图像追踪"],"why":"被截断"}
            """.trimIndent(),
        )
        assertEquals(listOf("图像追踪"), d!!.add)
    }
}
