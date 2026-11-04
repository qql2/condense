package com.qql2.condense.brain

import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.Edge
import com.qql2.condense.data.NodeStatus
import com.qql2.condense.data.Srs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 关系的方向词表。
 *
 * 这一条很容易写反，而且反了之后"看起来还挺对"：`Child` 字面上就是"子"，
 * 但 `A -Child-> B` 的语义是「A 是 B 的子项」，所以 B 是**父话题**。
 * 判据永远是「这条描述的是对面那个节点」。
 */
class RelationsTest {

    private fun n(title: String, edges: List<Edge> = emptyList()) = CondenseNode(
        title = title,
        status = NodeStatus.FORMAL,
        aliases = emptyList(),
        srs = Srs(),
        srsStmt = emptyMap(),
        srsEdge = emptyMap(),
        edges = edges,
        built = emptyList(),
        statements = emptyList(),
        footnotes = emptyList(),
    )

    @Test
    fun `出边用反向词，入边用原词`() {
        val child = n("子节点", listOf(Edge("Child", "父节点", "正式", "e-1", "说明")))
        val parent = n("父节点")
        val all = listOf(child, parent)

        val fromChild = relationsOf(child, all)
        assertEquals(1, fromChild.size)
        assertEquals("父话题", fromChild[0].label)
        assertEquals("父节点", fromChild[0].target)
        assertEquals("out", fromChild[0].dir)
        assertEquals("说明", fromChild[0].note)

        // 从父节点看：同一个边是入边，对面是子话题
        val fromParent = relationsOf(parent, all)
        assertEquals(1, fromParent.size)
        assertEquals("子话题", fromParent[0].label)
        assertEquals("子节点", fromParent[0].target)
        assertEquals("in", fromParent[0].dir)
    }

    @Test
    fun `只有入边的节点不会显示成零关系`() {
        // 这是真机上看到的矛盾：脑图画着线，抽屉却说「0 条关系」
        val hub = n("枢纽")
        val leaf = n("叶子", listOf(Edge("Child", "枢纽", "正式", "e-1", "")))
        val r = relationsOf(hub, listOf(hub, leaf))
        assertEquals(1, r.size)
        assertTrue("只有入边时必须列出来", r[0].dir == "in")
    }

    @Test
    fun `入边也必须带关系类型，否则抽屉没法跟脑图同色`() {
        // S48：relationsOf 的入边以前漏传 type，抽屉里所有入边都取不到颜色，
        // 而脑图上那条线是有颜色的——等于同一个关系在两个视图里对不上。
        val hub = n("枢纽")
        val leaf = n("叶子", listOf(Edge("Base", "枢纽", "正式", "e-1", "")))
        val all = listOf(hub, leaf)

        val inEdge = relationsOf(hub, all)
        assertEquals("in", inEdge[0].dir)
        assertEquals("Base", inEdge[0].type)
        // 出边别只修一半
        assertEquals("Base", relationsOf(leaf, all)[0].type)
    }

    @Test
    fun `双向边会各列一条，方向不同词也不同`() {
        val a = n("A", listOf(Edge("Use", "B", "候选", "e-1", "")))
        val b = n("B", listOf(Edge("Use", "A", "候选", "e-2", "")))
        val r = relationsOf(a, listOf(a, b))
        // A→B 一条出边、B→A 一条入边，正好两条，不多不少
        assertEquals(2, r.size)
        assertEquals("被用到", r[0].label) // 出边：B 被我用到
        assertEquals("用到", r[1].label)   // 入边：B 用到了我
    }
}
