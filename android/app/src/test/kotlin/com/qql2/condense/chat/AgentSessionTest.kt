package com.qql2.condense.chat

import com.qql2.condense.test.TestDirs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import java.io.File

/**
 * Agent 会话落盘与压缩（S121）。
 *
 * 锁三件会**静默丢失用户资产**的事：
 * 1. 存了读不回来（格式/字段不一致）——用户以为记下了，重开是空的；
 * 2. 压缩把最近的对话也吃掉——它就不记得"刚才那句"了；
 * 3. 压缩后摘要没落盘，每轮重复摘要一次——每轮多花一次钱还更慢。
 */
class AgentSessionTest {

    private fun root(): File = TestDirs.tempDir("agent-sess")

    private fun session(id: String = "s1", at: Long = 1000, turns: List<AgentTurn> = listOf(AgentTurn(1, "user", "帮我看看"))) =
        AgentSessionFile(
            id = id,
            title = AgentSessionStore.titleOf(turns),
            createdAt = at,
            updatedAt = at,
            turns = turns,
        )

    @Test
    fun `节点会话读回来时把旧版本写进去的工具标记藏掉`() {
        // S172：旧版本把 DSML 标记原样写进了 turn.text。只修解析器对已存下的那几轮没用，
        // 用户重新打开节点还会看到那一屏。user 那侧不许动。
        val r = root()
        val stray = "<\uFF5C\uFF5CDSML\uFF5C\uFF5C calls>\n" +
            "<\uFF5C\uFF5CDSML\uFF5C\uFF5C invoke name=\"graph.neighbors\">\n" +
            "<\uFF5C\uFF5CDSML\uFF5C\uFF5C parameter name=\"title\" string=\"false\">三层交换机" +
            "</\uFF5C\uFF5CDSML\uFF5C\uFF5C parameter>\n" +
            "</\uFF5C\uFF5CDSML\uFF5C\uFF5C invoke>\n</\uFF5C\uFF5CDSML\uFF5C\uFF5C calls>"
        val s = AgentSessionFile(
            title = "三层交换机",
            turns = listOf(
                AgentTurn(1, "user", "这里是不是提到了 ASIC？"),
                AgentTurn(2, "agent", stray),
                AgentTurn(3, "agent", "我查一下。\n\n" + stray + "\n\n稍等。"),
            ),
        )
        assertTrue(AgentSessionStore.saveNode(r, "三层交换机", s))

        val back = AgentSessionStore.loadNode(r, "三层交换机")!!
        assertEquals("这里是不是提到了 ASIC？", back.turns[0].text)
        assertFalse("标记不能露出来", back.turns[1].text.contains("DSML"))
        assertTrue("不能让气泡空着", back.turns[1].text.isNotBlank())
        assertEquals("我查一下。\n\n稍等。", back.turns[2].text)
    }

    @Test
    fun `存了能原样读回来`() {
        val r = root()
        val s = session(
            turns = listOf(
                AgentTurn(1, "user", "帮我看看重复"),
                AgentTurn(2, "agent", "有两组候选", steps = listOf(AgentStep("graph.redundancy", "扫重复", "2 组"))),
                AgentTurn(
                    3, "agent", "要改吗",
                    pendings = listOf(
                        AgentPending(
                            AgentProposal("stmt.absorb", "适用范围", "融合 2 条", "影响：3→2", mapOf("a" to "b"), "重复"),
                            PendingState.DONE, "已融合",
                        ),
                    ),
                ),
            ),
        )
        assertTrue(AgentSessionStore.save(r, s))
        val back = AgentSessionStore.load(r, s.id)
        assertNotNull(back)
        back!!
        assertEquals(3, back.turns.size)
        assertEquals("有两组候选", back.turns[1].text)
        assertEquals("graph.redundancy", back.turns[1].steps[0].name)
        assertEquals(PendingState.DONE, back.turns[2].pendings[0].state)
        assertEquals("适用范围", back.turns[2].pendings[0].proposal.title)
        assertEquals("b", back.turns[2].pendings[0].proposal.args["a"])
    }

    @Test
    fun `列表按更新时间倒序_并且能删`() {
        // S268：本机文件系统会"删了返回成功、文件还在"（同步盘+过滤驱动），这条断言在这类机器上必假红，跳过而不是赖代码
        Assume.assumeTrue("本机删除不可靠，跳过", TestDirs.canDeleteFiles)
        val r = root()
        AgentSessionStore.save(r, session("a", at = 100))
        AgentSessionStore.save(r, session("b", at = 300))
        AgentSessionStore.save(r, session("c", at = 200))
        val list = AgentSessionStore.list(r)
        assertEquals(listOf("b", "c", "a"), list.map { it.id })
        assertTrue(AgentSessionStore.delete(r, "c"))
        assertNull(AgentSessionStore.load(r, "c"))
        assertEquals(listOf("b", "a"), AgentSessionStore.list(r).map { it.id })
    }

    @Test
    fun `坏文件不拖垮整个列表`() {
        val r = root()
        AgentSessionStore.save(r, session("good", at = 100))
        File(AgentSessionStore.dir(r), "broken.json").writeText("{不是 JSON")
        val list = AgentSessionStore.list(r)
        assertEquals(1, list.size)
        assertEquals("good", list[0].id)
    }

    @Test
    fun `标题取首条用户消息_过长截断_空会话有默认名`() {
        assertEquals("帮我看看重复", AgentSessionStore.titleOf(
            listOf(AgentTurn(1, "agent", "先说"), AgentTurn(2, "user", "帮我看看重复")),
        ))
        val long = "一".repeat(40)
        val t = AgentSessionStore.titleOf(listOf(AgentTurn(1, "user", long)))
        assertTrue("应当截断（实际 $t）", t.length <= 25)
        assertEquals("新会话", AgentSessionStore.titleOf(emptyList()))
    }

    @Test
    fun `会话 id 不会撞`() {
        val a = AgentSessionStore.newId(1_700_000_000_000)
        val b = AgentSessionStore.newId(1_700_000_001_999)
        assertTrue("id 应当不同（$a / $b）", a != b)
        assertTrue("id 只含字母数字与横线，避免路径问题", a.matches(Regex("[0-9a-zA-Z-]+")))
    }

    /* ── 压缩 ── */

    private fun longSession(n: Int): AgentSessionFile {
        val turns = (1..n).map { i ->
            if (i % 2 == 1) AgentTurn(i.toLong(), "user", "第 $i 句：别急着改，先说结论")
            else AgentTurn(i.toLong(), "agent", "第 $i 句：我看了 $i 个节点")
        }
        return AgentSessionFile(id = "s", title = "t", createdAt = 1, updatedAt = 1, turns = turns)
    }

    /* ── 批量执行（S123） ── */

    @Test
    fun `批量执行_按序取待确认_处理完就停`() {
        val p = listOf(
            AgentPending(state = PendingState.DONE),
            AgentPending(state = PendingState.WAITING),
            AgentPending(state = PendingState.SKIPPED),
            AgentPending(state = PendingState.WAITING),
        )
        assertEquals(1, AgentBatch.nextWaiting(p))
        // 模拟：把第 1 条改成 FAILED（执行失败也算处理完，不能卡住循环）
        val after = p.toMutableList()
        after[1] = after[1].copy(state = PendingState.FAILED, result = "内核拒绝")
        assertEquals(3, AgentBatch.nextWaiting(after))
        val all = after.toMutableList()
        all[3] = all[3].copy(state = PendingState.DONE)
        assertEquals(-1, AgentBatch.nextWaiting(all))
    }

    /* ── 计划卡解冻（S124） ── */

    @Test
    fun `解冻只把计划卡变成待确认_已执行已跳过的不复活`() {
        val p = listOf(
            AgentPending(state = PendingState.PLANNED),
            AgentPending(state = PendingState.DONE),
            AgentPending(state = PendingState.SKIPPED),
            AgentPending(state = PendingState.PLANNED),
        )
        val out = AgentBatch.unfreeze(p)
        assertEquals(
            listOf(
                PendingState.WAITING, PendingState.DONE,
                PendingState.SKIPPED, PendingState.WAITING,
            ),
            out.map { it.state },
        )
        assertEquals("原列表不该被改", 2, AgentBatch.countPlanned(p))
        assertEquals(0, AgentBatch.countPlanned(out))
        assertEquals(0, AgentBatch.nextWaiting(out))
    }

    @Test
    fun `计划卡不算待确认_批量执行不会误冻`() {
        val p = listOf(AgentPending(state = PendingState.PLANNED))
        assertEquals(-1, AgentBatch.nextWaiting(p))
        assertEquals(0, p.count { it.state == PendingState.WAITING })
    }

    /* ── 命名与检索（S125） ── */

    @Test
    fun `改名只动标题_正文与轮数不变`() {
        val r = root()
        val s = session("a", turns = listOf(AgentTurn(1, "user", "原来的第一句")))
        AgentSessionStore.save(r, s)
        assertTrue(AgentSessionStore.rename(r, "a", "冗余体检 2026"))
        val back = AgentSessionStore.load(r, "a")!!
        assertEquals("冗余体检 2026", back.title)
        assertEquals("原来的第一句", back.turns[0].text)
        assertEquals(1, back.turns.size)
        // UI 的兜底逻辑：标题非空就不再用首条消息覆盖
        assertEquals("冗余体检 2026", back.title.ifBlank { AgentSessionStore.titleOf(back.turns) })
    }

    @Test
    fun `改不存在的会话返回 false`() {
        val r = root()
        assertFalse(AgentSessionStore.rename(r, "missing", "x"))
    }

    @Test
    fun `跨会话检索_能命中正文与工具结果_不只搜标题`() {
        val s = session("a", turns = listOf(AgentTurn(1, "user", "帮我看看"))).copy(
            turns = listOf(
                AgentTurn(1, "user", "帮我看看"),
                AgentTurn(
                    2, "agent", "有重复",
                    steps = listOf(AgentStep("graph.redundancy", "扫重复", "0.71 贮存于个体内")),
                ),
            ),
        )
        val text = AgentSessionStore.searchText(s)
        assertTrue("标题应当可搜", text.contains("帮我看看"))
        assertTrue("正文应当可搜", text.contains("有重复"))
        assertTrue("工具结果应当可搜（实际：$text）", text.contains("0.71"))
        assertTrue(text.contains("graph.redundancy"))
    }

    @Test
    fun `短会话不压_压了反而丢细节`() {
        assertFalse(AgentCompact.needed(longSession(6)))
    }

    @Test
    fun `长会话该压`() {
        assertTrue(AgentCompact.needed(longSession(20)))
    }

    @Test
    fun `摘要落盘后覆盖到最近十条之前_且不重复压`() {
        val s = longSession(20)
        val applied = AgentCompact.applyDigest(s, "· 用户要求别急着改\n· 已看过 20 个节点")
        assertEquals(10, applied.summarized)
        assertEquals(20, applied.turns.size)
        // 刚压完不该再压：turns.size - summarized = 10，未超过 KEEP_RECENT + 2
        assertFalse(AgentCompact.needed(applied))
        // 再聊三轮才值得压第二次
        val grown = applied.copy(
            turns = applied.turns + (21..23).map {
                AgentTurn(it.toLong(), if (it % 2 == 1) "user" else "agent", "第 $it 句")
            },
        )
        assertTrue(AgentCompact.needed(grown))
    }

    @Test
    fun `待摘要的输入包含旧摘要_但绝不包含最近十条原文`() {
        val s = longSession(20).copy(summary = "旧的结论：两组候选", summarized = 4)
        val input = AgentCompact.toDigest(s)
        assertTrue("要把已有摘要带上，否则摘要会断代", input.contains("旧的结论"))
        assertTrue("要包含未覆盖的旧轮次", input.contains("第 5 句") || input.contains("第 6 句"))
        assertFalse("最近十条不该再进摘要（那是要保留原文的）", input.contains("第 20 句"))
    }

    @Test
    fun `发给模型的 history_有摘要时第一条是摘要_并且只带最近十条`() {
        val s = longSession(18).copy(summary = "· 用户要求先看再改", summarized = 8)
        val h = AgentCompact.historyFor(s)
        assertEquals("摘要 + 最近 10 条", 11, h.size)
        assertEquals("assistant", h[0].role)
        assertTrue(h[0].text.contains("早前对话摘要"))
        assertTrue(h[0].text.contains("先看再改"))
        assertTrue("最后一条应当是最近一轮", h.last().text.contains("第 18 句"))
    }

    @Test
    fun `没有摘要时 history 就是最近十条_不塞空摘要`() {
        val h = AgentCompact.historyFor(longSession(18))
        assertEquals(10, h.size)
        assertFalse(h[0].text.contains("摘要"))
    }

    @Test
    fun `空正文的轮次也要占位_否则模型看不到它做过一轮工具`() {
        val s = AgentSessionFile(
            id = "s", title = "t", createdAt = 1, updatedAt = 1,
            turns = listOf(AgentTurn(1, "user", "查一下"), AgentTurn(2, "agent", "")),
        )
        val h = AgentCompact.historyFor(s)
        assertEquals(2, h.size)
        assertTrue(h[1].text.contains("执行了工具"))
    }

    @Test
    fun `摘要输入超长时截断_不让摘要请求自己撑爆`() {
        val turns = (1..40).map { AgentTurn(it.toLong(), "user", "很长的内容".repeat(200)) }
        val s = AgentSessionFile(id = "s", title = "t", createdAt = 1, updatedAt = 1, turns = turns)
        val input = AgentCompact.toDigest(s)
        assertTrue("应当截断（长度 ${input.length}）", input.length <= AgentCompact.DIGEST_INPUT_MAX + 20)
    }

    /* ── S139：历史与摘要里必须留下「用户指过哪个对象」 ── */

    private fun withNodeQuote(text: String) = AgentTurn(
        id = 1, role = "user", text = text,
        quotes = listOf(
            Quote(
                kind = QuoteKind.NODE,
                node = "「能力是带宽、技能是程序」的类比",
                label = "「能力是带宽、技能是程序」的类比",
                text = "状态 正式".repeat(60),
            ),
        ),
    )

    @Test
    fun `history 里带引用行_删这个节点不再是没对象的裸句子`() {
        val s = AgentSessionFile(
            id = "s", title = "t", createdAt = 1, updatedAt = 1,
            turns = listOf(withNodeQuote("删除这个节点。")),
        )
        val h = AgentCompact.historyFor(s)
        assertTrue(h[0].text.contains("删除这个节点。"))
        assertTrue("必须写明指的是哪个节点", h[0].text.contains("节点《「能力是带宽、技能是程序」的类比》"))
    }

    @Test
    fun `引用行只带身份_不把整段原文搬进历史`() {
        val s = AgentSessionFile(
            id = "s", title = "t", createdAt = 1, updatedAt = 1,
            turns = listOf(withNodeQuote("删除这个节点。")),
        )
        assertFalse("塞原文会把历史撑爆", AgentCompact.historyFor(s)[0].text.contains("状态 正式"))
    }

    @Test
    fun `待摘要的旧轮次也带引用行`() {
        val s = longSession(20).copy(
            turns = longSession(20).turns.toMutableList().also { it[4] = withNodeQuote("删掉这个节点") },
        )
        val input = AgentCompact.toDigest(s)
        assertTrue("压缩后也得留下对象，否则摘要会把指代抹平", input.contains("节点《「能力是带宽、技能是程序」的类比》"))
    }
    /* ─────────── S240：冲突副本与删除 ─────────── */

    @Test
    fun `历史列表不收同步冲突副本_删主文件时副本一起删`() {
        // S268：本机文件系统会"删了返回成功、文件还在"（同步盘+过滤驱动），这条断言在这类机器上必假红，跳过而不是赖代码
        Assume.assumeTrue("本机删除不可靠，跳过", TestDirs.canDeleteFiles)
        val r = root()
        assertTrue(AgentSessionStore.save(r, session(id = "s1", at = 1000)))
        // 微力同步 / 网盘留下的冲突副本：同一条会话，文件名多一段 .sync-conflict-…
        val main = AgentSessionStore.file(r, "s1")
        val conflict = java.io.File(
            AgentSessionStore.dir(r),
            "s1.sync-conflict-20261214-135110-ABCDEFG.json",
        )
        conflict.writeText(main.readText())

        assertEquals(
            "冲突副本不该在历史里多出一条（删了主文件它还在，用户看到的就是删了又出现）",
            1,
            AgentSessionStore.list(r).size,
        )

        assertTrue(AgentSessionStore.delete(r, "s1"))
        assertFalse("主文件要删掉", main.exists())
        assertFalse("冲突副本也要一起删", conflict.exists())
        assertTrue("删完列表里就不该再有它", AgentSessionStore.list(r).isEmpty())
    }
    /* ─────────── S267：列表这条路也要 heal ─────────── */

    @Test
    fun `跑到一半被杀_列表里点进去也是中断态_不能显示已完成`() {
        // 真机现场：草稿落盘时 status=running、正文为空、steps 有 3 条。
        // 点列表项走的是 openSession(list 里的对象)，原先只有 load() 做了 heal，
        // 于是界面上写「已完成 · 3 个工具」、正文一片空白 —— 用户报的「什么也没回复」。
        val r = root()
        val dead = session(
            id = "dead",
            at = 2000,
            turns = listOf(
                AgentTurn(1, "user", "给这个库做一次结构体检，先说结论"),
                AgentTurn(
                    id = 2,
                    role = "agent",
                    text = "",
                    status = AgentTurn.STATUS_RUNNING,
                    steps = listOf(
                        AgentStep("graph.search", "搜「别名」", "没有命中"),
                        AgentStep("graph.search", "搜「别名」", "没有命中"),
                        AgentStep("graph.search", "搜「别名」", "没有命中"),
                    ),
                ),
            ),
        )
        assertTrue(AgentSessionStore.save(r, dead))

        val row = AgentSessionStore.list(r).single()
        val t = row.turns.last()
        assertEquals(AgentTurn.STATUS_INTERRUPTED, t.status)
        assertTrue("正文要补成人话，不能空着", t.text.contains("进程被系统回收"))
        assertTrue("步骤是它真查到的，不许丢", t.steps.size == 3)
        assertEquals("user 那侧不许动", "给这个库做一次结构体检，先说结论", row.turns.first().text)
    }

    @Test
    fun `正常跑完的回合列表里不许被标成中断`() {
        val r = root()
        assertTrue(
            AgentSessionStore.save(
                r,
                session(id = "ok", at = 1000, turns = listOf(AgentTurn(1, "user", "问"), AgentTurn(2, "agent", "答"))),
            ),
        )
        val t = AgentSessionStore.list(r).single().turns.last()
        assertEquals("", t.status)
        assertEquals("答", t.text)
    }
}
