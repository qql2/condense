package com.qql2.condense.chat

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 条目级写盘（S208 → S209 抽出）。
 *
 * 为什么单独有这个文件：S208 交付时只测了「提案卡长什么样」，真正**改用户 goals.json**
 * 的那段循环一行测试都没有。而它的失败模式很难在界面上看出来——
 * 三十条里十条没写进去，卡面照样说「已加 30 条」。这里锁的就是那件事。
 *
 * 注入 `write` 而不是真调内核：内核要 .so，JVM 跑不了；而这段逻辑的对手本来也不是
 * 内核，是「一批里有的成、有的不成」这种组合。
 */
class AgentOpsItemPicksTest {

    private fun run(
        picks: String,
        wantIn: Boolean = true,
        fail: (title: String, id: String) -> Boolean = { _, _ -> false },
        calls: MutableList<String>? = null,
    ): AgentOps.ItemApplyResult =
        AgentOps.applyItemPicks(picks, wantIn) { title, id, into ->
            calls?.add("$title|$id|$into")
            if (fail(title, id)) Result.failure(IOException("内核拒了 $title|$id")) else Result.success(Unit)
        }

    @Test
    fun `全成功时条数对得上`() {
        val calls = mutableListOf<String>()
        val r = run("甲\ts2\ts1、s2\n乙\ts1\te1", calls = calls)

        assertEquals(3, r.ok)
        assertEquals(0, r.bad)
        assertTrue(r.failed.isEmpty())
        // 方向必须原样传下去：add 写成 drop 就是「AI 说加了，其实全删了」
        assertEquals(listOf("甲|s1|true", "甲|s2|true", "乙|e1|true"), calls)
    }

    @Test
    fun `移出方向不被写死成加`() {
        val calls = mutableListOf<String>()
        run("甲\ts1\ts1", wantIn = false, calls = calls)
        assertEquals(listOf("甲|s1|false"), calls)
    }

    @Test
    fun `部分失败要留下明细而不是当成功`() {
        // 这是最该防的一条：卡面说「已加 3 条」，实际 1 条没进去。
        val r = run("甲\ts2\ts1、s2、s3", fail = { _, id -> id == "s2" })

        assertEquals(2, r.ok)
        assertEquals(1, r.bad)
        assertEquals(listOf("甲|s2"), r.failed)
    }

    @Test
    fun `全失败时 ok 为 0 而不是被算成一类成功`() {
        val r = run("甲\ts2\ts1、s2", fail = { _, _ -> true })

        assertEquals(0, r.ok)
        assertEquals(2, r.bad)
        assertEquals(2, r.failed.size)
    }

    @Test
    fun `结构坏行计入失败_不静默丢掉`() {
        // 内核侧不可能返回这种行，但 `picks` 是字符串协议，中间过一手就可能坏。
        // 原来 `if (cols.size < 3) continue` 的做法会让它彻底消失。
        val r = run("甲\ts1\n\n无标题列\ts9\t\n乙\ts1\te1")

        assertEquals(1, r.ok)   // 只有乙那条有效
        assertEquals(2, r.bad)  // 缺条目的行 + 缺标题的行
        assertEquals(2, r.failed.size)
    }

    @Test
    fun `空串与纯空白不产生任何调用`() {
        val calls = mutableListOf<String>()
        val r = run("  \n\n\t\n", calls = calls)

        assertEquals(0, r.ok)
        assertEquals(0, r.bad)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun `同一行里重复的条目会被调用两次`() {
        // 不在这里去重，是因为去重属于「提案生成」的职责（那里已经 distinct）。
        // 这条测试只固定现状：一次两次的差别在「已加 N 条」这个数字上会露出来。
        val calls = mutableListOf<String>()
        val r = run("甲\ts2\ts1、s1", calls = calls)
        assertEquals(2, r.ok)
        assertEquals(2, calls.size)
    }
}
