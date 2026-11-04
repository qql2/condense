package com.qql2.condense.ui

import com.qql2.condense.brain.edgeTypeName
import com.qql2.condense.data.EDGE_TYPES
import com.qql2.condense.data.NodeStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S48 颜色一致性的回归测试。
 *
 * 只测「唯一来源」这一层：不复制任何色值到测试里——复制一份就等于又造了一个来源。
 * 真正的一致性靠「所有界面都调 BrainColors.relation/status」这个结构性事实保证。
 */
class SemanticColorTest {

    @Test
    fun `五类关系色在浅深主题下都两两不同`() {
        listOf(LightBrainColors, DarkBrainColors).forEach { bc ->
            val colors = EDGE_TYPES.map { bc.relation(it) }
            assertEquals("五类关系必须一眼分得开", 5, colors.toSet().size)
        }
    }

    @Test
    fun `同一关系在浅深主题下都取到色且随主题适配`() {
        EDGE_TYPES.forEach { t ->
            assertNotEquals(
                "$t 的深色版必须单独提亮/压饱和，不能直接复用浅色值",
                LightBrainColors.relation(t),
                DarkBrainColors.relation(t),
            )
        }
    }

    @Test
    fun `未知或空关系回退中性灰不抛异常`() {
        listOf(null, "", "以后新增的类型").forEach { t ->
            assertEquals(LightBrainColors.relMention, LightBrainColors.relation(t))
            assertEquals(DarkBrainColors.relMention, DarkBrainColors.relation(t))
        }
    }

    @Test
    fun `四个节点状态与未知值都有确定颜色`() {
        listOf(LightBrainColors, DarkBrainColors).forEach { bc ->
            assertEquals(bc.stCandidate, bc.status(NodeStatus.CANDIDATE))
            assertEquals(bc.stFormal, bc.status(NodeStatus.FORMAL))
            assertEquals(bc.stYours, bc.status(NodeStatus.YOURS))
            assertEquals(bc.stUnknown, bc.status(NodeStatus.UNKNOWN))
            // 值类：文件里手写的「草案」不能被当成空，也不能炸
            assertEquals(bc.stUnknown, bc.status(NodeStatus("草案")))
        }
    }

    @Test
    fun `中性词表覆盖全部受控关系类型`() {
        EDGE_TYPES.forEach { t ->
            val name = edgeTypeName(t)
            assertTrue("$t 必须有中文名", name.isNotBlank())
            assertNotEquals("$t 不该把内部字符串原样漏给界面", t, name)
        }
        assertEquals("未分类", edgeTypeName(""))
    }
}
