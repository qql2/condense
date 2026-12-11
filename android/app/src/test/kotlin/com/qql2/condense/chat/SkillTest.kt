package com.qql2.condense.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Skill 引用（S213）。
 *
 * 这一路最容易出的不是崩溃，是**提示词里那句话被读错**：
 * 模型把「目标管理」当成一个叫这名字的节点去改，或者以为用户已经下了命令，
 * 自己开跑。用户看不到任何报错，只觉得「它答得莫名其妙」。
 *
 * 所以这里锁四件事：
 * 1. Skill 单独成段，且**不进对象段**（进了就会被 propose 当成可改目标）；
 * 2. 段落里必须写明「这是做法，不是命令」；
 * 3. 正文要真的注进去（只注一个名字，等于什么都没说）；
 * 4. 发完一轮只撤 Skill，对象引用留着。
 */
class SkillTest {

    @Before
    fun reset() {
        QuoteBasket.clear()
    }

    @Test
    fun `Skill 单独成段，不混进可修改对象`() {
        val b = QuoteText.block(listOf(Skills.GOAL.quote()))
        assertTrue("Skill 必须有自己那一段", b.contains(QuoteText.SKILL_HEADER))
        assertFalse("混进对象段，模型会把「目标管理」当成一个节点去改", b.contains(QuoteText.HEADER))
    }

    @Test
    fun `Skill 段要说清这是做法不是命令`() {
        val b = QuoteText.block(listOf(Skills.GOAL.quote()))
        assertTrue("必须说明它规定怎么做", b.contains("怎么做"))
        assertTrue("必须说明它不是用户下的命令，否则模型会自己开跑", b.contains("不是用户已经下的命令"))
        assertTrue("与用户这句话冲突时以用户为准", b.contains("以用户这句话为准"))
    }

    @Test
    fun `正文要真的注进去，不是只给一个名字`() {
        val b = QuoteText.block(listOf(Skills.GOAL.quote()))
        // 这三条是「目标管理」能不能按对的方式做的关键动作。
        // 只注一个「目标管理」四个字，模型会按通用做法逐条 node.read，然后耗尽步数。
        assertTrue(b.contains("goal.list"))
        assertTrue(b.contains("goal.batch"))
        assertTrue(b.contains("goal.items"))
    }

    @Test
    fun `Skill 与对象混在一起时 先做法 再对象 最后是用户那句话`() {
        val stmt = Quote(kind = QuoteKind.STMT, node = "适用范围", id = "f12", label = "第 1 条", text = "原文")
        val b = QuoteText.block(listOf(stmt, Skills.DEDUPE.quote()))
        assertTrue(b.indexOf(QuoteText.SKILL_HEADER) < b.indexOf(QuoteText.HEADER))
        assertTrue(b.indexOf("以下是用户的要求") > b.indexOf("footnoteId=f12"))
    }

    @Test
    fun `发完一轮只撤 Skill，对象引用留着`() {
        val stmt = Quote(kind = QuoteKind.STMT, node = "适用范围", id = "f12", label = "第 1 条", text = "原文")
        QuoteBasket.toggle(stmt)
        QuoteBasket.toggle(Skills.GOAL.quote())
        assertEquals(2, QuoteBasket.count)

        QuoteBasket.dropSkills()

        assertEquals("对象引用是「手上这件事」，可以连着问几轮", 1, QuoteBasket.count)
        assertTrue(QuoteBasket.has(stmt))
        assertFalse("Skill 是「这一轮怎么做」，用完即弃", QuoteBasket.has(Skills.GOAL.quote()))
    }

    @Test
    fun `同一枚 Skill 点两次是取消，不是加两条`() {
        assertTrue(QuoteBasket.toggle(Skills.GOAL.quote()))
        assertFalse(QuoteBasket.toggle(Skills.GOAL.quote()))
        assertEquals(0, QuoteBasket.count)
    }

    @Test
    fun `Skill 的引用键互不相同，且不带节点名`() {
        val keys = Skills.all.map { it.quote().key }.toSet()
        assertEquals("两枚 Skill 撞键会互相顶掉", Skills.all.size, keys.size)
        // 节点名留空：留成别的东西（比如 Skill 名），引用条会把节点名和标签显示成同一句话
        assertTrue(Skills.all.all { it.quote().node.isBlank() })
    }

    @Test
    fun `下线了的 Skill 只留简介，不凭空编做法`() {
        // 历史会话里可能存着新版本已经删掉的 Skill id。这时不能崩，也不能编：
        // 只把用户当时看到的那句简介给模型，剩下的让它老实问
        val gone = Quote(kind = QuoteKind.SKILL, node = "", id = "gone-skill", label = "老技能", text = "当年的一句话说明")
        val b = QuoteText.block(listOf(gone))
        assertTrue(b.contains("老技能"))
        assertTrue(b.contains("当年的一句话说明"))
    }

    @Test
    fun `byId 找不到时返回 null，不抛异常`() {
        assertNotNull(Skills.byId(Skills.GOAL.id))
        assertNull(Skills.byId("no-such-skill"))
    }

    @Test
    fun `每枚 Skill 的正文都短到值得每轮注入`() {
        // 这些都进 system 上下文，两百字一段就是一次真实开销；
        // 超过 600 字说明在往里塞知识，那应该写进库里的节点，不是 Skill
        Skills.all.forEach { s ->
            assertTrue("${s.title} 的正文 ${s.body.length} 字，太长", s.body.length < 600)
            assertTrue("${s.title} 缺 id", s.id.isNotBlank())
            assertTrue("${s.title} 缺说明，引用条第二行会空着", s.hint.isNotBlank())
        }
    }
}
