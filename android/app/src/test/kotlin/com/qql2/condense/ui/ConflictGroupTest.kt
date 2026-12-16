package com.qql2.condense.ui

import com.qql2.condense.data.ConflictResolver
import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.MergeConflict
import com.qql2.condense.data.MergeResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 冲突收件箱的「同一节点多份副本」处理（S253）。
 *
 * 线上真实形态：同步器两轮冲突给同一节点留了 2 份副本（后一份 = 前一份 + 补的别名），
 * 收件箱里就出现两张一模一样的「修复」卡。这组测试守住三件事：
 * 按节点归成一张卡、先合最新那份、被内核一并归档的旧副本不能留在待办里。
 */
class ConflictGroupTest {

    private fun pending(name: String, node: String, title: String, conflicts: Int = 0) =
        ConflictResolver.Pending(
            conflictName = name,
            nodeName = node,
            title = title,
            hasBase = false,
            mineMissing = false,
            mine = CondenseNode(),
            theirs = CondenseNode(),
            base = CondenseNode(),
            merge = MergeResult(
                merged = CondenseNode(),
                conflicts = List(conflicts) { MergeConflict.Scalar("f$it", "", "", "") },
                notes = emptyList(),
            ),
        )

    private val oldCopy = pending("峰谷电价.sync-conflict-20261214-135102-BGFDTGO.md", "峰谷电价.md", "峰谷电价", 3)
    private val newCopy = pending("峰谷电价.sync-conflict-20261214-135156-BGFDTGO.md", "峰谷电价.md", "峰谷电价", 3)
    private val other = pending("售电公司.sync-conflict-20261214-135105-BGFDTGO.md", "售电公司.md", "售电公司", 4)

    @Test
    fun `同一节点的两份副本只归成一组`() {
        val groups = groupPendingByNode(listOf(oldCopy, newCopy, other))
        assertEquals(2, groups.size)
        assertEquals(2, groups[0].size)
        assertEquals("峰谷电价.md", groups[0].first().nodeName)
        assertEquals(1, groups[1].size)
    }

    @Test
    fun `一组副本先合最新的那份`() {
        // 时间戳在文件名里，字典序最大 = 最新；合新副本才能把旧副本一并覆盖归档
        assertEquals(newCopy, newestPending(listOf(oldCopy, newCopy)))
        assertEquals(newCopy, newestPending(listOf(newCopy, oldCopy)))
    }

    @Test
    fun `被一并归档的旧副本从待办里拿掉且不跳过去`() {
        val list = listOf(oldCopy, newCopy, other)
        val (remaining, next) = nextPendingAfterResolve(list, newCopy, listOf(oldCopy.conflictName))
        assertEquals(listOf(other), remaining)
        assertNull("同节点副本已被吸收，不该再推进去", next)
    }

    @Test
    fun `同节点还有未覆盖的副本就推进去`() {
        val list = listOf(oldCopy, newCopy)
        val (remaining, next) = nextPendingAfterResolve(list, newCopy, emptyList())
        assertEquals(listOf(oldCopy), remaining)
        assertEquals(oldCopy, next)
    }
}
