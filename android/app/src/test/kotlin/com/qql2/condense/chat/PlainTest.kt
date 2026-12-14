package com.qql2.condense.chat

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * S249：模型正文里的 `**` 不该原样出现在气泡与卡片上。
 *
 * 只测这一件事：成对星号被拆掉、文字一字不少、没有星号的正文不动。
 * 不测标题井号 / 链接 / 代码块——那些故意不处理（见 [Plain] 的口径）。
 */
class PlainTest {

    @Test
    fun `拆掉成对的加粗标记_文字一字不动`() {
        assertEquals(
            "学习是内部模型的持久改变，能力是带宽、技能是程序",
            Plain.of("**学习**是内部模型的持久改变，**能力是带宽、技能是程序**"),
        )
    }

    @Test
    fun `没有标记的正文原样返回`() {
        val s = "把 8 个节点补进目标「了解即可」"
        assertEquals(s, Plain.of(s))
    }

    @Test
    fun `单个星号是乘号或注释_不动它`() {
        assertEquals("3 * 4 = 12", Plain.of("3 * 4 = 12"))
    }

    @Test
    fun `幂等_重复调用结果一致`() {
        val once = Plain.of("**甲**和**乙**")
        assertEquals(once, Plain.of(once))
    }
}
