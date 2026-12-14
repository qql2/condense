package com.qql2.condense.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Skill 引用（S213 / S214）。
 *
 * 这一路最容易出的不是崩溃，是**提示词里那句话被读错或读两遍**：
 * 模型把「目标管理」当成一个叫这名字的节点去改；或者同一套口径在一轮里出现两次，
 * 它开始在两份要求之间挑。用户看不到任何报错，只觉得「它答得莫名其妙」。
 *
 * 所以这里锁五件事：
 * 1. 常驻 Skill 的正文**只出现一次**（system 里），引用它只加「聚焦」；
 * 2. 非常驻 Skill 被引用时，正文真的进用户消息（只注一个名字等于什么都没说）；
 * 3. Skill 段单独成段，且**不进对象段**（进了就会被 propose 当成可改目标）；
 * 4. 段里点名重点工具，但明说「不是白名单」；
 * 5. tools 里写的每个名字都真的存在（字符串常量最容易和实现对不上）。
 */
class SkillTest {

    @Before
    fun reset() {
        QuoteBasket.clear()
    }

    private fun system() = AgentPrompt.system(memoryBlock = "", libraryLabel = "测试库")

    /* ── 常驻：只出现一次 ── */

    @Test
    fun `目标管理的正文在系统提示词里，不需要引用也在`() {
        val sys = system()
        assertTrue("常驻 Skill 必须每轮都在，否则「把新学的补进来」会退回拆卡", sys.contains("一次做完，不要拆卡"))
        assertTrue(sys.contains("宁多勿缺"))
        assertTrue(sys.contains("逐字复制"))
    }

    @Test
    fun `目标管理的口径全文只出现一次`() {
        // S214 的核心：以前 catalog 里一份、Skill 里一份，改一处另一处就陈旧。
        // 现在 catalog 只留一句「见常驻做法」，正文只有 Skill 那一份。
        val sys = system()
        assertEquals(
            "同一句硬规则在一轮里出现两次，模型会在两份要求之间挑",
            1,
            Regex(Regex.escape("一次做完，不要拆卡")).findAll(sys).count(),
        )
    }

    @Test
    fun `引用常驻 Skill 只加聚焦，不重复贴正文`() {
        val b = QuoteText.block(listOf(Skills.GOAL.quote()))
        assertTrue("要点明「本轮专注」", b.contains("本轮专注"))
        assertTrue("要说清做法已经在系统提示词里生效", b.contains("常驻"))
        assertFalse("正文不该在引用块里再贴一遍", b.contains("宁多勿缺"))
    }

    /* ── 被引用：正文与工具 ── */

    @Test
    fun `引用非常驻 Skill 时正文真的注进去`() {
        val b = QuoteText.block(listOf(Skills.DEDUPE.quote()))
        assertTrue(b.contains("graph.redundancy"))
        assertTrue(b.contains("parentChildOverlap"))
    }

    @Test
    fun `Skill 段点名重点工具，并明说不是白名单`() {
        val b = QuoteText.block(listOf(Skills.DEDUPE.quote()))
        assertTrue("要点名本轮该先用哪个工具", b.contains("本轮重点工具"))
        assertTrue(b.contains("graph.redundancy"))
        assertTrue(
            "不说「其它仍然可用」，用户随口换话题时模型会张口拒绝",
            b.contains("其它工具仍然可用"),
        )
    }

    @Test
    fun `Skill 单独成段，不混进可修改对象`() {
        val b = QuoteText.block(listOf(Skills.DEDUPE.quote()))
        assertTrue(b.contains(QuoteText.SKILL_HEADER))
        assertFalse("混进对象段，模型会把 Skill 名当成一个节点去改", b.contains(QuoteText.HEADER))
    }

    @Test
    fun `Skill 段要说清这是做法不是命令`() {
        val b = QuoteText.block(listOf(Skills.DEDUPE.quote()))
        assertTrue(b.contains("怎么做"))
        assertTrue("不说这句，模型会以为用户已经下了命令，自己开跑", b.contains("不是用户已经下的命令"))
        assertTrue(b.contains("以用户这句话为准"))
    }

    @Test
    fun `Skill 与对象混在一起时 先做法 再对象 最后是用户那句话`() {
        val stmt = Quote(kind = QuoteKind.STMT, node = "适用范围", id = "f12", label = "第 1 条", text = "原文")
        val b = QuoteText.block(listOf(stmt, Skills.DEDUPE.quote()))
        assertTrue(b.indexOf(QuoteText.SKILL_HEADER) < b.indexOf(QuoteText.HEADER))
        assertTrue(b.indexOf("以下是用户的要求") > b.indexOf("footnoteId=f12"))
    }

    /* ── 篮子 ── */

    @Test
    fun `发完一轮只撤 Skill，对象引用留着`() {
        val stmt = Quote(kind = QuoteKind.STMT, node = "适用范围", id = "f12", label = "第 1 条", text = "原文")
        QuoteBasket.toggle(stmt)
        QuoteBasket.toggle(Skills.DEDUPE.quote())
        assertEquals(2, QuoteBasket.count)

        QuoteBasket.dropSkills()

        assertEquals("对象引用是「手上这件事」，可以连着问几轮", 1, QuoteBasket.count)
        assertTrue(QuoteBasket.has(stmt))
        assertFalse("Skill 是「这一轮怎么做」，用完即弃", QuoteBasket.has(Skills.DEDUPE.quote()))
    }

    @Test
    fun `同一枚 Skill 点两次是取消，不是加两条`() {
        assertTrue(QuoteBasket.toggle(Skills.DEDUPE.quote()))
        assertFalse(QuoteBasket.toggle(Skills.DEDUPE.quote()))
        assertEquals(0, QuoteBasket.count)
    }

    @Test
    fun `Skill 的引用键互不相同，且不带节点名`() {
        val keys = Skills.all.map { it.quote().key }.toSet()
        assertEquals("两枚 Skill 撞键会互相顶掉", Skills.all.size, keys.size)
        assertTrue(Skills.all.all { it.quote().node.isBlank() })
    }

    /* ── 字符串常量与实现对齐 ── */

    @Test
    fun `tools 里写的每个工具都真的存在`() {
        // 提示词里的工具名是字符串，写错不会编译报错，只会让模型调一个不存在的工具，
        // 然后它在正文里回「这个工具用不了」——用户看到的是 AI 变笨了
        val real = (AgentTools.READ + AgentTools.WRITE).toSet()
        Skills.all.forEach { s ->
            s.tools.forEach { t ->
                assertTrue("${s.title} 点名的 $t 不在 AgentTools 里", t in real)
            }
        }
    }

    @Test
    fun `每枚 Skill 都有 id 简介，正文短到值得注入`() {
        Skills.all.forEach { s ->
            assertTrue("${s.title} 缺 id", s.id.isNotBlank())
            assertTrue("${s.title} 缺简介，引用条第二行会空着", s.hint.isNotBlank())
            // 这些都要进上下文，一段两百字就是一次真实开销。
            // 两档上限，理由不同：
            // - 常驻的每轮都在，但它替掉的是原来 catalog 里那一大段（净增量接近于零），
            //   所以放宽到 900——再长就说明在往里塞知识，那该写进库里的节点；
            // - 按需的叠在常驻之上，400 已经够写清步骤，超了就是话多。
            val limit = if (s.alwaysOn) 900 else 400
            assertTrue("${s.title} 的正文 ${s.body.length} 字，超过 $limit", s.body.length < limit)
        }
    }

    @Test
    fun `只有真的需要常驻的才常驻`() {
        // 常驻 = 每轮都付一次上下文开销。放多了就把真正的知识上下文挤掉。
        assertEquals(listOf(Skills.GOAL.id), Skills.alwaysOn.map { it.id })
    }

    /* ── 兜底 ── */

    @Test
    fun `下线了的 Skill 只留简介，不凭空编做法`() {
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
    fun `目标面板回到界面_提示词让用户去面板而不再由 AI 发卡`() {
        val body = Skills.GOAL.body
        assertTrue("不能再调 goal.manage（实际：$body）", !body.contains("goal.manage"))
        assertTrue("要指向界面面板（实际：$body）", body.contains("面板"))
        assertTrue("不许用正文列清单让人回数字选（实际：$body）", body.contains("不要用正文列清单"))
    }

    @Test
    fun `起草新目标交给 goal_create_配置类仍归面板`() {
        val body = Skills.GOAL.body
        assertTrue("起草要走 goal.create（实际：$body）", body.contains("goal.create"))
        assertTrue("工具表要挂上它（实际：${Skills.GOAL.tools}）", "goal.create" in Skills.GOAL.tools)
        // 新建归 AI、改名/删除归用户：两句都必须还在，否则模型会把删除也当成自己能干的
        assertTrue("改名/删除仍指向面板（实际：$body）", body.contains("改名 / 删除"))
    }
}
