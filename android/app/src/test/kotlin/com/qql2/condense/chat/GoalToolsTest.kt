package com.qql2.condense.chat

import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.Goal
import com.qql2.condense.data.GoalsFile
import com.qql2.condense.data.NodeStatus
import com.qql2.condense.data.Statement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 目标面工具（S199）。
 *
 * 锁三件会**静默出错**的事：
 * 1. 候选清单被塞进上下文——数量级上百行，模型还只能靠逐字复述标题点名，
 *    错一个字就匹配失败；这条一旦回退，对话会变慢变贵还更容易出错。
 * 2. 目标边界判错——已在目标里的反复建议、不在的让用户移出，都是让确认卡失去意义。
 * 3. goalId 没在提案里定死——执行时再读盘，就可能出现"卡上写 A 目标、写进 B 目标"。
 */
class GoalToolsTest {

    private fun node(title: String, stmts: Int, aliases: List<String> = emptyList()) = CondenseNode(
        title = title,
        status = NodeStatus.FORMAL,
        aliases = aliases,
        statements = (1..stmts).map { Statement("$title 的第 $it 条", "$title-s$it") },
        footnotes = emptyList(),
    )

    private fun goal(
        id: String,
        title: String,
        items: Map<String, List<String>>,
        excludedNodes: List<String> = emptyList(),
        excludedItems: Map<String, List<String>> = emptyMap(),
    ) = Goal(id = id, title = title, created = "2026-11-01T09:00", note = null,
        items = items, legacyNodes = emptyMap(), logCount = 0,
        excludedNodes = excludedNodes, excludedItems = excludedItems)

    private fun ctx(
        goals: List<Goal>,
        active: String?,
        candidates: (String) -> AgentTools.CandidateStat? = { null },
    ) = AgentTools.GoalCtx(GoalsFile(goals, active), candidates)

    @Test
    fun `目标清单报当前目标与已覆盖节点_模型据此判边界`() {
        val c = ctx(
            listOf(
                goal("g1", "QA目标", mapOf("甲" to listOf("甲-s1"), "乙" to listOf("乙-s1"))),
                goal("g2", "别的目标", mapOf("丙" to listOf("丙-s1"))),
            ),
            "g1",
        )
        val out = AgentTools.runRead("goal.list", emptyMap(), emptyList(), c)!!
        assertTrue("要标出哪个是当前（实际：$out）", out.contains("QA目标（当前）"))
        assertTrue("要报覆盖的节点标题", out.contains("甲") && out.contains("乙"))
        assertTrue("要报规模", out.contains("2 个节点"))
        assertTrue("别的目标也要在列表里", out.contains("别的目标"))
    }

    @Test
    fun `候选只给数量_不给清单`() {
        val c = ctx(listOf(goal("g1", "QA目标", emptyMap())), "g1") {
            AgentTools.CandidateStat(total = 49, fresh = 34, truncated = false)
        }
        val out = AgentTools.runRead("goal.candidates", emptyMap(), emptyList(), c)!!
        assertTrue("要报总数（实际：$out）", out.contains("49"))
        assertTrue("要报新摄入", out.contains("34"))
        // S201：这一档不再把人往面板推，而是明确告诉他「要清单就 full=1，自己挑」
        assertTrue("要指向 full=1（实际：$out）", out.contains("full=1"))
        // 真机踩过：模型拿到「还差 1 个」就自己编「就是刚才移出的那个」，用户读到错解释
        assertTrue("必须禁止模型猜是哪些节点（实际：$out）", out.contains("别猜"))
        // 49 这个数的来源是内核候选，工具不该自己编清单
        assertTrue("不许把候选标题塞进上下文", !out.contains("专利"))
    }

    @Test
    fun `候选拿不到时照实说_不编数字`() {
        val c = ctx(listOf(goal("g1", "QA目标", emptyMap())), "g1") { null }
        val out = AgentTools.runRead("goal.candidates", emptyMap(), emptyList(), c)!!
        assertTrue("实际：$out", out.contains("拉不到"))
        assertTrue("不能凭空给候选数", !out.contains("0 个候选"))
    }

    @Test
    fun `已在目标里的不再建议加入_不在目标的不能建议移出`() {
        val nodes = listOf(node("甲", 2), node("丙", 3))
        val c = ctx(listOf(goal("g1", "QA目标", mapOf("甲" to listOf("甲-s1")))), "g1")

        val dup = AgentTools.proposal("goal.add", mapOf("title" to "甲"), "", nodes, c)
        assertTrue("实际：$dup", dup is AgentTools.ProposalResult.Bad)

        val absent = AgentTools.proposal("goal.remove", mapOf("title" to "丙"), "", nodes, c)
        assertTrue("实际：$absent", absent is AgentTools.ProposalResult.Bad)
    }

    @Test
    fun `加节点提案把目标 id 定死_执行时不再读盘`() {
        val nodes = listOf(node("丙", 3))
        val c = ctx(listOf(goal("g1", "QA目标", emptyMap())), "g1")
        val ok = AgentTools.proposal("goal.add", mapOf("title" to "丙"), "考纲里有", nodes, c)
        val p = (ok as AgentTools.ProposalResult.Ok).proposal
        assertEquals("g1", p.args["goalId"])
        assertTrue("标题要能看出加进哪个目标（实际：${p.headline}）", p.headline.contains("QA目标"))
        assertTrue("确认前要告诉用户多几条进队列（实际：${p.detail}）", p.detail.contains("3 条"))
    }

    @Test
    fun `移出提案说明会进排除列表`() {
        val nodes = listOf(node("甲", 2))
        val c = ctx(listOf(goal("g1", "QA目标", mapOf("甲" to listOf("甲-s1")))), "g1")
        val ok = AgentTools.proposal("goal.remove", mapOf("title" to "甲"), "", nodes, c)
        val p = (ok as AgentTools.ProposalResult.Ok).proposal
        assertEquals("g1", p.args["goalId"])
        assertTrue("后果要说清（实际：${p.detail}）", p.detail.contains("排除列表"))
    }

    @Test
    fun `没有激活目标时所有目标工具都拒`() {
        val nodes = listOf(node("丙", 1))
        val c = ctx(listOf(goal("g1", "QA目标", emptyMap())), active = null)
        assertTrue(AgentTools.proposal("goal.add", mapOf("title" to "丙"), "", nodes, c)
            is AgentTools.ProposalResult.Bad)
        assertTrue(AgentTools.runRead("goal.candidates", emptyMap(), emptyList(), c)!!
            .contains("没有激活"))
    }

    @Test
    fun `工具目录里写清了目标补齐的边界`() {
        val cat = AgentTools.catalog()
        assertTrue(cat.contains("goal.add") && cat.contains("goal.candidates"))
        // S201：默认档仍是「不给清单」，只有 full=1 才给——目录要把这个开关写明
        assertTrue("要写明 full 开关（实际：$cat）", cat.contains("full=1"))
        // S201：补齐由 AI 自己做，不再把人指向按钮。
        // S214：这句从目录搬进了「常驻做法 · 目标管理」，所以断言改在**完整提示词**上——
        // 模型看到的不是目录，是目录 + 常驻做法。断言对象跟着搬家，判据本身没变。
        val prompt = AgentPrompt.system(memoryBlock = "", libraryLabel = "测试库")
        assertTrue("要写「你自己做」（实际：$prompt）", prompt.contains("你自己做"))
    }

    @Test
    fun `目标清单报用户移出过的节点与条目`() {
        val c = ctx(
            listOf(
                goal(
                    "g1", "QA目标", mapOf("甲" to listOf("甲-s1")),
                    excludedNodes = listOf("专利入门", "乙"),
                    excludedItems = mapOf("甲" to listOf("甲-s2", "甲-s3")),
                ),
            ),
            "g1",
        )
        val out = AgentTools.runRead("goal.list", emptyMap(), emptyList(), c)!!
        assertTrue("要名单（实际：$out）", out.contains("专利入门") && out.contains("乙"))
        assertTrue("要报条目数（实际：$out）", out.contains("2 条"))
        // 关键：模型不知道这是用户否决的，就会把刚移出的节点当「还差的候选」再建议一次
        assertTrue("要禁止主动加回（实际：$out）", out.contains("不要建议把它们加回来"))
        assertTrue("用户点名要加时仍允许（实际：$out）", out.contains("除非用户这一轮点名"))
    }

    @Test
    fun `没有排除表时不出现那一段噪音`() {
        val c = ctx(listOf(goal("g1", "QA目标", mapOf("甲" to listOf("甲-s1")))), "g1")
        val out = AgentTools.runRead("goal.list", emptyMap(), emptyList(), c)!!
        assertTrue("空排除表不该写「移出过 0 个」（实际：$out）", !out.contains("移出过"))
    }

    /* ─────────── S201：AI 自己补齐目标（候选清单 → 整批提案） ─────────── */

    /** 与内核 `goal_maintain_messages` 逐字同构的提示词（截一段真实格式）。 */
    private val maintainPrompt = """
        ===== 目标 =====
        QA目标

        ===== 已在目标内（不要重复建议） =====
        甲 · 2 条

        ===== 候选：目前不在目标内的节点（* = 目标建立之后新摄入；标题 · 连接数） =====
        * 戊 · 5
        丙 · 3
        丁 · 1
        …还有 40 个节点未列出

        ===== 学生补充说明（可为空） =====
    """.trimIndent()

    @Test
    fun `候选清单能从提示词里拆出来`() {
        val lines = AgentTools.parseCandidateLines(maintainPrompt)
        assertEquals(listOf("戊", "丙", "丁"), lines.map { it.title })
        assertEquals(listOf(true, false, false), lines.map { it.fresh })
        assertEquals(listOf(5, 3, 1), lines.map { it.degree })
        // 「…还有 N 个未列出」不是候选；已覆盖段不在候选块里
        assertTrue("截断提示行不该被当成节点（实际：${lines.map { it.title }}）",
            lines.none { it.title.contains("未列出") || it.title == "甲" })
    }

    @Test
    fun `候选清单格式对不上时返回空_绝不猜`() {
        assertTrue(AgentTools.parseCandidateLines("随便一段没有区块标记的话").isEmpty())
        assertTrue(AgentTools.parseCandidateLines("").isEmpty())
    }

    @Test
    fun `full 给清单_并写清零多勿缺与逐字复制的口径`() {
        val c = ctx(listOf(goal("g1", "QA目标", emptyMap())), "g1") {
            AgentTools.CandidateStat(
                total = 3, fresh = 1, truncated = true,
                lines = AgentTools.parseCandidateLines(maintainPrompt),
            )
        }
        val out = AgentTools.runRead("goal.candidates", mapOf("full" to "1"), emptyList(), c)!!
        assertTrue("要列标题（实际：$out）", out.contains("戊") && out.contains("丙") && out.contains("丁"))
        assertTrue("要保留下新摄入的标记", out.contains("* 戊"))
        assertTrue("要指向 goal.batch", out.contains("goal.batch"))
        assertTrue("要写宁多勿缺（实际：$out）", out.contains("宁多勿缺"))
        assertTrue("要写逐字复制（实际：$out）", out.contains("逐字复制"))
        // 截断必须说出来（3 个里只列了 3 个，但内核报 truncated=true 时仍要提示）
        assertTrue("截断要说（实际：$out）", out.contains("截断"))
    }

    @Test
    fun `清单解析失败时不给假装有的清单`() {
        val c = ctx(listOf(goal("g1", "QA目标", emptyMap())), "g1") {
            AgentTools.CandidateStat(total = 3, fresh = 1, truncated = false, lines = emptyList())
        }
        val out = AgentTools.runRead("goal.candidates", mapOf("full" to "1"), emptyList(), c)!!
        assertTrue("要明说没解析出来（实际：$out）", out.contains("没解析出来"))
    }

    @Test
    fun `整批提案把目标与标题定死_并列出行上的条数`() {
        val nodes = listOf(node("甲", 2), node("丙", 3), node("戊", 5))
        val c = ctx(listOf(goal("g1", "QA目标", mapOf("甲" to listOf("甲-s1")))), "g1")
        val ok = AgentTools.proposal(
            "goal.batch",
            mapOf("titles" to "丙\n戊"),
            "用户说要准备考试，这几个是考纲里的",
            nodes, c,
        )
        val p = (ok as AgentTools.ProposalResult.Ok).proposal
        assertEquals("g1", p.args["goalId"])
        assertEquals("丙\n戊", p.args["titles"])
        val rows = AgentOps.batchRows(p.args)
        assertEquals(listOf("丙" to 3, "戊" to 5), rows)
        assertTrue("标题要能看出补进哪个目标（实际：${p.headline}）", p.headline.contains("QA目标"))
        assertTrue("要写清会多几条（实际：${p.detail}）", p.detail.contains("8"))
        assertEquals("卡上要写目标名，不是节点名", "QA目标", p.title)
    }

    @Test
    fun `整批提案跳过已在目标里与用户移出过的_并把原因写在卡上`() {
        val nodes = listOf(node("甲", 2), node("丙", 3), node("被移出", 1))
        val c = ctx(
            listOf(
                goal(
                    "g1", "QA目标", mapOf("甲" to listOf("甲-s1")),
                    excludedNodes = listOf("被移出"),
                ),
            ),
            "g1",
        )
        val ok = AgentTools.proposal(
            "goal.batch",
            mapOf("titles" to "甲\n被移出\n丙"),
            "", nodes, c,
        )
        val p = (ok as AgentTools.ProposalResult.Ok).proposal
        assertEquals("只留真能加的", "丙", p.args["titles"])
        assertTrue("已在目标里要说出来（实际：${p.detail}）", p.detail.contains("已在目标里 甲"))
        assertTrue("用户移出过要说出来（实际：${p.detail}）", p.detail.contains("你移出过 被移出"))
    }

    @Test
    fun `整批提案容忍模型的分隔符花样`() {
        val nodes = listOf(node("丙", 3), node("戊", 5))
        val c = ctx(listOf(goal("g1", "QA目标", emptyMap())), "g1")
        // 模型写参数的花样：顿号、竖线、带引号、带 * 前缀。拆错会变成"库里没有"而不是静默写错。
        for (raw in listOf("丙、戊", "丙|戊", "\"丙\"\n\"戊\"", "* 丙\n* 戊", "丙; 戊")) {
            val ok = AgentTools.proposal("goal.batch", mapOf("titles" to raw), "", nodes, c)
            assertTrue("「$raw」应被拆成两个标题（实际：$ok）", ok is AgentTools.ProposalResult.Ok)
            assertEquals(listOf("丙", "戊"), (ok as AgentTools.ProposalResult.Ok).proposal.args["titles"]!!.split('\n'))
        }
    }

    @Test
    fun `整批提案写错标题时拒绝_并让他回去读清单`() {
        val nodes = listOf(node("丙", 3))
        val c = ctx(listOf(goal("g1", "QA目标", emptyMap())), "g1")
        val bad = AgentTools.proposal("goal.batch", mapOf("titles" to "丙丙"), "", nodes, c)
        val msg = (bad as AgentTools.ProposalResult.Bad).reason
        assertTrue("要说哪个找不到（实际：$msg）", msg.contains("丙丙"))
        assertTrue("要让他重读清单（实际：$msg）", msg.contains("goal.candidates(full=1)"))
    }

    @Test
    fun `勾选回写只改整批提案_勾空就是空`() {
        val p = AgentProposal(op = AgentOps.GOAL_BATCH, args = mapOf("titles" to "甲\n乙", "goalId" to "g1"))
        assertEquals("乙", AgentOps.withSelection(p, listOf("乙")).args["titles"])
        assertEquals("勾空不能变回全加", "", AgentOps.withSelection(p, emptyList()).args["titles"])
        // 别的提案不受影响（它们没有勾选区）
        val other = AgentProposal(op = "stmt.delete", args = mapOf("title" to "甲"))
        assertEquals(other, AgentOps.withSelection(other, listOf("乙")))
    }

    /* ─────────── S203：别名覆盖 / 补别名 ─────────── */

    @Test
    fun `别名覆盖默认只给数量_不把清单塞进上下文`() {
        val nodes = listOf(node("甲", 1, aliases = listOf("甲A")), node("乙", 1), node("丙", 1))
        val out = AgentTools.runRead("alias.list", emptyMap(), nodes)!!
        assertTrue("要报覆盖（实际：$out）", out.contains("1/3"))
        assertTrue("要报缺几个", out.contains("缺 2 个"))
        assertTrue("默认档不该列标题（实际：$out）", !out.contains("- 乙"))
        assertTrue("要指向 full=1", out.contains("full=1"))
    }

    @Test
    fun `别名覆盖 full 给缺别名清单_已覆盖的不列`() {
        val nodes = listOf(node("甲", 1, aliases = listOf("甲A")), node("乙", 1), node("丙", 1))
        val out = AgentTools.runRead("alias.list", mapOf("full" to "1"), nodes)!!
        assertTrue("要列缺的（实际：$out）", out.contains("- 乙") && out.contains("- 丙"))
        assertTrue("已覆盖的不该在缺别名清单里", !out.contains("- 甲"))
        assertTrue("要指向 alias.set", out.contains("alias.set"))
    }

    @Test
    fun `别名提案把条目规范化_并把已有别名写在卡上`() {
        val nodes = listOf(node("甲", 2, aliases = listOf("甲A")), node("乙", 1))
        val ok = AgentTools.proposal(
            "alias.set",
            mapOf("entries" to "乙|乙B、乙C\n甲|甲D"),
            "用户要给节点补别名",
            nodes,
        )
        val p = (ok as AgentTools.ProposalResult.Ok).proposal
        assertEquals("乙|乙B、乙C\n甲|甲D", p.args["entries"])
        assertTrue("要写清补哪些（实际：${p.detail}）", p.detail.contains("乙B") && p.detail.contains("甲D"))
        assertTrue("现有别名要显示", p.detail.contains("现有：甲A"))
        assertTrue("标题要有数量（实际：${p.headline}）", p.headline.contains("2 个节点"))
    }

    @Test
    fun `别名撞到别的节点标题时拒掉那一条_其余照常`() {
        val nodes = listOf(node("甲", 1), node("乙乙", 1))
        val ok = AgentTools.proposal(
            "alias.set",
            mapOf("entries" to "甲|乙乙\n甲|甲甲"),
            "",
            nodes,
        )
        val p = (ok as AgentTools.ProposalResult.Ok).proposal
        assertEquals("撞名的乙乙不能进提案", "甲|甲甲", p.args["entries"])
        assertTrue("要说清为什么略过（实际：${p.detail}）", p.detail.contains("已被 乙乙 占用"))
    }

    @Test
    fun `别名太短与不存在的标题都拒_给出可执行的下一步`() {
        val nodes = listOf(node("甲", 1))
        val bad = AgentTools.proposal(
            "alias.set",
            mapOf("entries" to "甲|A\n不存在|bb"),
            "",
            nodes,
        )
        val msg = (bad as AgentTools.ProposalResult.Bad).reason
        assertTrue("要说太短（实际：$msg）", msg.contains("至少 2 个字"))
        assertTrue("要说库里没有（实际：$msg）", msg.contains("不存在"))
        assertTrue("要让他回读清单（实际：$msg）", msg.contains("alias.list(full=1)"))
    }

    @Test
    fun `目录写明别名的口径`() {
        val cat = AgentTools.catalog()
        assertTrue("要列 alias.set（实际：$cat）", cat.contains("alias.set"))
        assertTrue("要列 alias.list", cat.contains("alias.list"))
        assertTrue("要写至少 2 个字（实际：$cat）", cat.contains("至少 2 个字"))
        assertTrue("要写不能和别的节点撞", cat.contains("不能和别的节点标题"))
    }

    @Test
    fun `提示词写明补齐由 AI 自己做_不再把人推给面板`() {
        val cat = AgentTools.catalog()
        assertTrue("要列 goal.batch（实际：$cat）", cat.contains("goal.batch"))
        // S214：这两句搬进了「常驻做法 · 目标管理」（Skills.GOAL），断言改在完整提示词上
        val prompt = AgentPrompt.system(memoryBlock = "", libraryLabel = "测试库")
        assertTrue("要写清「你自己做」（实际：$prompt）", prompt.contains("你自己做"))
        assertTrue("要写宁多勿缺（实际：$prompt）", prompt.contains("宁多勿缺"))
        assertTrue("不该再教模型去点按钮", !prompt.contains("补齐目标」按钮"))
    }
    /* ─────────── S238：一键补全（分批 + 自动写入） ─────────── */

    @Test
    fun `缺口超过一批时_要求补完再读一次_而不是只做一批`() {
        // 真机（2026-12-14）：219 个缺口，旧文案写「清单这一次就够，不要重复调本工具」，
        // 于是整库永远只补第一批。
        val nodes = (1..70).map { node("节点$it", 1) }
        val out = AgentTools.runRead("alias.list", mapOf("full" to "1"), nodes)!!
        assertTrue("要报还有多少个没列（实际：$out）", out.contains("另有 10 个也缺别名"))
        assertTrue("要让它补完再读一次（实际：$out）", out.contains("再调一次本工具"))
        assertTrue("不能再写「不要重复调本工具」（实际：$out）", !out.contains("不要重复调本工具"))
        assertTrue("要拦住它去读整库（实际：$out）", out.contains("别再 audit"))
    }

    /* ─────────── S270：截断提示不能再被读成「节点没进库」 ─────────── */

    @Test
    fun `缺口超过一批时_清单上限写在清单前面_并否掉节点缺失的读法`() {
        // 真机（2026-12-26）：111 个节点缺别名，旧文案在 60 行标题之后单独挂一句
        // 「…还有 51 个没列出来」。用户屏幕上前 60 个标题早滚出去了，只剩这一句，
        // 于是理解成「有 51 个节点没进入知识库」，还以为是数据坏了。
        val nodes = (1..111).map { node("节点$it", 1) }
        val out = AgentTools.runRead("alias.list", mapOf("full" to "1"), nodes)!!
        val note = out.indexOf("另有 51 个也缺别名")
        assertTrue("要报另有 51 个（实际：$out）", note >= 0)
        assertTrue(
            "截断说明必须在清单之前，不能挂在 60 行标题后面（实际：$out）",
            note < out.indexOf("- 节点1"),
        )
        assertTrue("要说明是清单条数上限（实际：$out）", out.contains("一次最多 60 个"))
        assertTrue("要明确否掉「节点缺失」（实际：$out）", out.contains("不是节点缺失"))
        assertTrue("要明确否掉「没进库」（实际：$out）", out.contains("不是没进库"))
        assertTrue("不能再留裸的「…还有 N 个没列出来」（实际：$out）", !out.contains("…还有"))
    }

    @Test
    fun `一批装得下时说清这就是全部_不留翻页悬念`() {
        val nodes = listOf(node("甲", 1), node("乙", 1))
        val out = AgentTools.runRead("alias.list", mapOf("full" to "1"), nodes)!!
        assertTrue("要说这批就是全部（实际：$out）", out.contains("这一批就是全部缺口"))
        assertTrue("不该出现翻页指令（实际：$out）", !out.contains("再调一次本工具"))
    }

    @Test
    fun `别名覆盖的分母只数有标题的节点_与质检台同口径`() {
        // 空标题会让 nodes.size 与非空标题数不一样，「质检台说 1/2、Agent 说 1/3」
        val nodes = listOf(node("", 1), node("甲", 1), node("乙", 1, aliases = listOf("乙B")))
        val out = AgentTools.runRead("alias.list", mapOf("full" to "1"), nodes)!!
        assertTrue("分母只数有标题的（实际：$out）", out.contains("1/2 个节点有别名"))
    }
    /* ─────────── S247：补齐反馈只留事实，不写操作说明 ─────────── */

    @Test
    fun `补齐提案的反馈只留事实_不再写操作说明与括号解释`() {
        val titles = (1..3).map { "节点$it" }
        val nodes = titles.map { node(it, 2) }
        val c = ctx(listOf(goal("g1", "QA目标", emptyMap())), "g1")
        val ok = AgentTools.proposal(
            "goal.batch", mapOf("titles" to titles.joinToString("\n")), "", nodes, c,
        )
        val d = (ok as AgentTools.ProposalResult.Ok).proposal.detail
        assertTrue("要报进队列的条数（实际：$d）", d.contains("6 条陈述进复习队列"))
        assertTrue("不再写操作说明（实际：$d）", !d.contains("勾上的会当场展开成条目"))
        assertTrue("不再带括号口径（实际：$d）", !d.contains("你移出过的条目会跳过"))
        // S249：卡片下方只剩一行数字。「目标现在：…」是目标面板里已有的状态，
        // 抄到卡上就是又一行灰字（用户 2026-12-15 指的就是这类）。
        assertTrue("不再抄目标现有规模（实际：$d）", !d.contains("目标现在"))
        // S256：新增「逐条核对」一行——用户要求卡面能看出哪些条目真的会进目标
        // （没采用的显式打叉），这是**事实**而不是操作说明。
        assertTrue("要说清逐条采用/打叉（实际：$d）", d.contains("逐条核对"))
        assertTrue("采用条数要对（实际：$d）", d.contains("采用 6 条"))
    }

    /* ─────────── S248：AI 起草新目标搬进对话（goal.create） ─────────── */

    @Test
    fun `起草新目标_提案带标题与勾选行_卡默认全选`() {
        val nodes = listOf(node("甲", 2), node("乙", 3))
        val c = ctx(listOf(goal("g1", "已有目标", emptyMap())), "g1")
        val ok = AgentTools.proposal(
            "goal.create",
            mapOf("title" to "XREAL 渲染管线", "titles" to "甲\n乙"),
            "想搞懂渲染管线",
            nodes, c,
        )
        val p = (ok as AgentTools.ProposalResult.Ok).proposal
        assertEquals("op 必须是 goal.create", "goal.create", p.op)
        assertTrue("卡上要写目标名（实际：${p.headline}）", p.headline.contains("XREAL 渲染管线"))
        assertTrue("要报进队列条数（实际：${p.detail}）", p.detail.contains("5 条陈述进复习队列"))
        assertEquals("两个节点都该在卡上", 2, AgentOps.batchRows(p.args).size)
        assertEquals("默认全选", 2, AgentOps.batchDefaultSelection(p.args).size)
        // 勾选回写只换 titles：目标名要是被当成节点行覆盖掉，建出来的目标就叫「甲」了
        val applied = AgentOps.withSelection(p, listOf("乙"))
        assertEquals("目标名不能被勾选改掉", "XREAL 渲染管线", applied.args["title"])
        assertEquals("取消要生效", "乙", applied.args["titles"])
    }

    @Test
    fun `起草重名目标要拒_让模型改用 goal_batch 或换名`() {
        val c = ctx(listOf(goal("g1", "XREAL 渲染管线", emptyMap())), "g1")
        val bad = AgentTools.proposal(
            "goal.create",
            mapOf("title" to "XREAL 渲染管线", "titles" to "甲"),
            "", listOf(node("甲", 1)), c,
        )
        assertTrue("必须拒", bad is AgentTools.ProposalResult.Bad)
        val why = (bad as AgentTools.ProposalResult.Bad).reason
        assertTrue("要说清改走哪条路（实际：$why）", why.contains("goal.batch"))
    }

    @Test
    fun `起草全是库里没有的标题要拒_并让人先读清单`() {
        val c = ctx(emptyList(), null)
        val bad = AgentTools.proposal(
            "goal.create",
            mapOf("title" to "新目标", "titles" to "不存在甲\n不存在乙"),
            "", listOf(node("甲", 1)), c,
        )
        assertTrue("必须拒", bad is AgentTools.ProposalResult.Bad)
        val why = (bad as AgentTools.ProposalResult.Bad).reason
        assertTrue("要让人先读清单（实际：$why）", why.contains("goal.candidates"))
    }

    @Test
    fun `空库时 goal_list 要引导用 goal_create_不再把人推回面板`() {
        val c = ctx(emptyList(), null)
        val out = AgentTools.runRead("goal.list", emptyMap(), emptyList(), c)!!
        assertTrue("要指向 goal.create（实际：$out）", out.contains("goal.create"))
        assertTrue("不该再说「去面板新建」（实际：$out）", !out.contains("面板新建"))
    }

    /* ─────────── S242：整批卡默认全选，不止可见的 30 行 ─────────── */

    @Test
    fun `整批卡默认勾选是全部行_109个不会只加前30`() {
        val titles = (1..109).map { "节点$it" }
        val nodes = titles.map { node(it, 1) }
        val c = ctx(listOf(goal("g1", "QA目标", emptyMap())), "g1")
        val ok = AgentTools.proposal(
            "goal.batch", mapOf("titles" to titles.joinToString("\n")), "", nodes, c,
        )
        val p = (ok as AgentTools.ProposalResult.Ok).proposal
        assertEquals("109 个都该进卡", 109, AgentOps.batchRows(p.args).size)
        val sel = AgentOps.batchDefaultSelection(p.args)
        assertEquals("默认勾选必须是全部 109 个（以前只勾前 30 个）", 109, sel.size)
        val applied = AgentOps.withSelection(p, sel.toList()).args["titles"]!!.split('\n')
        assertEquals("确认时一个都不该丢", 109, applied.size)
    }

    /* ─────────── S250：同目标多个 goal.batch 并成一张卡（224 个候选被拆 3 张） ─────────── */

    private fun batch(goalId: String, titles: List<String>, counts: List<Int>, skipped: String = "") =
        AgentProposal(
            op = AgentOps.GOAL_BATCH,
            title = "QA目标",
            headline = "把 ${titles.size} 个节点补进目标「QA目标」",
            detail = buildString {
                append("约 ${counts.sum()} 条陈述进复习队列")
                if (skipped.isNotEmpty()) append("\n已略过：").append(skipped)
            },
            args = mapOf(
                "goalId" to goalId,
                "titles" to titles.joinToString("\n"),
                "counts" to titles.indices.joinToString("\n") { "${titles[it]}\t${counts[it]}" },
            ),
        )

    @Test
    fun `同目标的多个goal_batch并成一张卡_标题去重条数重算跳过说明保留`() {
        val a = batch("g1", listOf("甲", "乙"), listOf(2, 3))
        val b = batch("g1", listOf("乙", "丙"), listOf(3, 4), skipped = "库里没有 丁")
        val m = AgentOps.mergeGoalBatch(a, b)!!
        val rows = AgentOps.batchRows(m.args)
        assertEquals("并集且按首次出现顺序", listOf("甲", "乙", "丙"), rows.map { it.first })
        assertEquals("甲的条数保留 2", 2, rows[0].second)
        assertEquals("乙只算一次且条数仍 3", 3, rows[1].second)
        assertEquals("丙的条数 4", 4, rows[2].second)
        assertTrue("标题按并集改（实际：${m.headline}）", m.headline.contains("3 个节点"))
        assertTrue("条数按并集重算（实际：${m.detail}）", m.detail.contains("约 9 条陈述"))
        assertTrue("跳过说明不丢（实际：${m.detail}）", m.detail.contains("库里没有 丁"))
        assertEquals("默认全选要覆盖并集", 3, AgentOps.batchDefaultSelection(m.args).size)
    }

    @Test
    fun `不同目标的goal_batch不合并`() {
        val a = batch("g1", listOf("甲"), listOf(1))
        val b = batch("g2", listOf("乙"), listOf(1))
        assertEquals(null, AgentOps.mergeGoalBatch(a, b))
    }

    @Test
    fun `提示词不再写几十个以上才分卡_要求全部写进同一个goal_batch`() {
        val body = Skills.GOAL.body
        assertTrue("不能再写「几十个以上才分卡」（实际：$body）", !body.contains("几十个以上才分卡"))
        assertTrue("要保留不分卡硬约束（实际：$body）", body.contains("一次做完，不要拆卡"))
        assertTrue("要明说全部写进同一个 goal.batch（实际：$body）",
            body.contains("同一个") && body.contains("goal.batch"))
    }

    @Test
    fun `候选清单输出要求全部写进同一个goal_batch_不分卡`() {
        val c = ctx(listOf(goal("g1", "QA目标", emptyMap())), "g1") {
            AgentTools.CandidateStat(
                total = 2, fresh = 0, truncated = false,
                lines = listOf(
                    AgentTools.CandidateLine("甲", false, 2),
                    AgentTools.CandidateLine("乙", false, 1),
                ),
            )
        }
        val out = AgentTools.runRead("goal.candidates", mapOf("full" to "1"), emptyList(), c)!!
        assertTrue("要写同一个 goal.batch（实际：$out）", out.contains("同一个"))
        assertTrue("要写不要拆卡（实际：$out）", out.contains("不要按数量拆"))
    }
}
