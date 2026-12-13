package com.qql2.condense.ui

import com.qql2.condense.data.CoreOps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 提取结束语与账本的回归（S112）。
 *
 * 这些断言盯的不是「数字对不对」，而是**界面有没有说错话**——
 * 提取面板是用户唯一能知道「这一篇到底发生了什么」的地方，
 * 一句话说错，他就会去做一件白费力气的事（比如重提一次还是 0 条关系）。
 */
class ExtractReportTest {

    private fun st(
        nodes: Int = 2,
        newNodes: Int = 2,
        statements: Int = 3,
        edges: Int = 1,
        dangling: List<String> = emptyList(),
        dup: Int = 0,
        skipped: List<String> = emptyList(),
        cite: List<String> = emptyList(),
        inferred: Int = 0,
    ) = CoreOps.ExtractResult(
        nodes = nodes,
        newNodes = newNodes,
        statements = statements,
        inferred = inferred,
        citationErrors = cite,
        edges = edges,
        danglingEdges = dangling,
        dupEdges = dup,
        skipped = skipped,
    )

    @Test
    fun `多篇的账本要逐项累加`() {
        val t = ExtractTally()
            .plus("a.md", st(nodes = 2, newNodes = 2, statements = 3, edges = 1))
            .plus("b.md", st(nodes = 3, newNodes = 1, statements = 5, edges = 2, inferred = 2))
            .fail("c.md", "超时")
        assertEquals(3, t.nodesNew)
        assertEquals(2, t.nodesMerged)   // (2-2) + (3-1)
        assertEquals(8, t.statements)
        assertEquals(3, t.edgesNew)
        assertEquals(2, t.inferred)
        assertEquals(2, t.doneNames.size)
        assertEquals(1, t.failed.size)
        assertEquals(3, t.settled)
    }

    @Test
    fun `一篇失败不影响后面的篇数`() {
        val t = ExtractTally().fail("a.md", "网络断了")
            .plus("b.md", st(newNodes = 4, statements = 6))
            .fail("c.md", "这篇没切出任何节点")
        assertEquals(1, t.doneNames.size)
        assertEquals(2, t.failed.size)
        assertEquals(4, t.nodesNew)
        assertTrue(extractSummary(t, cancelled = false).contains("失败 2 篇"))
    }

    /**
     * 全部重复的边不能报成「模型没给关系」。
     *
     * 用户看到的后果很具体：提示说「可以重提一次试试」，他去重提，还是 0 条，
     * 又白花一次调用。而真相是上一版已经挂过这些边了。
     */
    @Test
    fun `边全被去重时不能说模型没给关系`() {
        val t = ExtractTally().plus("a.md", st(edges = 0, dup = 3))
        val s = extractSummary(t, cancelled = false)
        assertTrue("要说清是去重：$s", s.contains("已存在"))
        assertFalse("不许说模型没给：$s", s.contains("没给出关系"))
    }

    @Test
    fun `模型真的没给关系时才建议重提`() {
        val t = ExtractTally().plus("a.md", st(edges = 0))
        val s = extractSummary(t, cancelled = false)
        assertTrue("这时候才该建议重提：$s", s.contains("可以重提一次试试"))
    }

    @Test
    fun `字段名不对优先于源节点不存在`() {
        // 两种都在时先说「字段名不对」：那是模型的问题，用户能改的是换模型/重提
        val t = ExtractTally().plus("a.md", st(edges = 0, skipped = listOf("x"), dangling = listOf("y")))
        val s = extractSummary(t, cancelled = false)
        assertTrue(s, s.contains("字段名不对"))
        assertFalse(s, s.contains("源节点不存在"))
    }

    @Test
    fun `全部失败先说失败_不要用新增0个节点开头`() {
        val t = ExtractTally().fail("a.md", "超时").fail("b.md", "证书错误")
        val s = extractSummary(t, cancelled = false)
        assertTrue("原因要在最前面：$s", s.startsWith("全部失败（2 篇）"))
        assertFalse("不要拿 0 当开场白：$s", s.startsWith("新增 0"))
        assertTrue(s, s.contains("a.md：超时"))
    }

    @Test
    fun `单篇失败直接说失败`() {
        val t = ExtractTally().fail("a.md", "证书错误")
        assertEquals("提取失败：a.md：证书错误", extractSummary(t, cancelled = false))
    }

    @Test
    fun `停止与跑完是两种事实`() {
        val t = ExtractTally().plus("a.md", st()).fail("b.md", "用户停止")
        assertEquals("已停止：完成 1 篇，失败 1 篇", extractSummary(t, cancelled = true))
        // 同一个账本，不算停止时说完整摘要
        assertTrue(extractSummary(t, cancelled = false).contains("新增 2 个节点"))
    }

    @Test
    fun `没有失败就不该出现失败字样`() {
        val s = extractSummary(ExtractTally().plus("a.md", st()), cancelled = false)
        assertFalse(s, s.contains("失败"))
        assertTrue(s, s.contains("1 条关系"))
    }

    @Test
    fun `无引文的陈述要单独说_因为它进待审`() {
        val t = ExtractTally().plus("a.md", st(inferred = 2, cite = listOf("x")))
        val s = extractSummary(t, cancelled = false)
        assertTrue(s, s.contains("2 条无引文"))
        assertTrue(s, s.contains("1 条引文对不上"))
    }

    @Test
    fun `有边但有悬空时也要报丢了多少`() {
        val t = ExtractTally().plus("a.md", st(edges = 2, dangling = listOf("a", "b")))
        val s = extractSummary(t, cancelled = false)
        assertTrue(s, s.contains("另有 2 条因找不到源节点被丢弃"))
    }

    // ────────────────── 总进度条（S112） ──────────────────

    /**
     * 中间一篇失败，后面不能再错位。
     *
     * 旧实现是 `filled = i < done`，等价于「成功的一定是最前面那几篇」。
     * 5 篇里第 1 篇失败、第 2 篇成功时，done=2，于是第 0、1 格都画成已完成，
     * 第 2 格（真成功的那篇）画成未开始——一格错位，整条都是假话。
     */
    @Test
    fun `中间一篇失败_后面每一格都不能错位`() {
        val run = ExtractRun(
            total = 5,
            index = 3,
            doneNames = listOf("a.md", "c.md"),
            failed = listOf("b.md：超时"),
            failedIdx = listOf(1),
            finished = false,
        )
        assertEquals(
            listOf(StepState.DONE, StepState.FAILED, StepState.DONE, StepState.CURRENT, StepState.TODO),
            stepStates(run),
        )
    }

    @Test
    fun `跑完之后不该还剩一格在跑`() {
        val run = ExtractRun(
            total = 3,
            index = 2,
            doneNames = listOf("a.md", "c.md"),
            failed = listOf("b.md：证书错误"),
            failedIdx = listOf(1),
            finished = true,
        )
        assertEquals(
            listOf(StepState.DONE, StepState.FAILED, StepState.DONE),
            stepStates(run),
        )
    }

    @Test
    fun `全部失败时每一格都是红的_进度也到顶`() {
        val run = ExtractRun(
            total = 2,
            index = 1,
            failed = listOf("a.md：x", "b.md：y"),
            failedIdx = listOf(0, 1),
            finished = true,
        )
        assertEquals(listOf(StepState.FAILED, StepState.FAILED), stepStates(run))
        assertEquals(1f, run.overall, 0.001f)
    }

    @Test
    fun `正常跑完时进度到顶`() {
        val run = ExtractRun(total = 2, index = 1, doneNames = listOf("a.md", "b.md"), finished = true)
        assertEquals(listOf(StepState.DONE, StepState.DONE), stepStates(run))
        assertEquals(1f, run.overall, 0.001f)
    }

    @Test
    fun `刚开跑时第一格是当前`() {
        val run = ExtractRun(total = 3, index = 0, name = "a.md")
        assertEquals(
            listOf(StepState.CURRENT, StepState.TODO, StepState.TODO),
            stepStates(run),
        )
    }

    // ── S161：被叫停的篇不是失败 ──────────────────────────────────────

    @Test
    fun `被叫停的格不是失败格`() {
        // 用户是自己叫停的。涂成报错的红 = 告诉他「这一篇坏了」，
        // 而它没坏，只是没提完（已收到的存进断点了）。
        val run = ExtractRun(
            total = 3,
            index = 1,
            doneNames = listOf("a.md"),
            failed = listOf("b.md：证书错误"),
            failedIdx = listOf(1),
            stopped = listOf("c.md：已停止"),
            stoppedIdx = listOf(2),
            finished = true,
            cancelled = true,
        )
        assertEquals(
            listOf(StepState.DONE, StepState.FAILED, StepState.STOPPED),
            stepStates(run),
        )
    }

    @Test
    fun `被叫停的篇占掉一篇的进度`() {
        val run = ExtractRun(
            total = 2,
            index = 1,
            stopped = listOf("b.md：已停止"),
            stoppedIdx = listOf(1),
            finished = true,
            cancelled = true,
        )
        assertEquals(1, run.settled)
        assertEquals(0.5f, run.overall, 0.001f)
    }

    @Test
    fun `终态通知里被叫停的不混进失败`() {
        val run = ExtractRun(
            total = 2,
            index = 1,
            doneNames = listOf("a.md"),
            stopped = listOf("b.md：已停止：已收到 3 个概念存着了"),
            stoppedIdx = listOf(1),
            finished = true,
            cancelled = true,
        )
        val (title, text) = extractFinishNotice(run)
        assertEquals("已停止", title)
        assertTrue("失败数是 0：$text", text.contains("失败 0 篇"))
        assertTrue("要单独说叫停：$text", text.contains("已停止 1 篇"))
    }

    @Test
    fun `叫停的篇不该让标题变成提取失败`() {
        val run = ExtractRun(
            total = 1,
            index = 0,
            stopped = listOf("a.md：已停止"),
            stoppedIdx = listOf(0),
            finished = true,
            cancelled = true,
        )
        assertEquals("已停止", extractTitle(run))
    }

    // ────────────── 模型这一跳能不能进落盘（S126） ──────────────

    /**
     * 截断的回复必须被拦在落盘之前。
     *
     * ChatApi 已经把 `finish_reason=length` 标成 `truncated`，但提取这一跳以前
     * 完全没消费这个标志：半截 JSON 照样交给内核 → 内核尽力救回前面写完的节点
     * → 写缓存 → 材料标成「已提取」。后半篇知识静默丢失，用户连重提入口都没有。
     * CLI 那边（run_extract）早就有这条判据，手机端漏了。
     */
    // ────────────── S140：标题与通知不许说错话 ──────────────

    @Test
    fun `整批全失败时标题必须是提取失败`() {
        val run = ExtractRun(
            total = 2, finished = true,
            failed = listOf("A：证书错误", "B：超时"),
        )
        // 旧版只看 finished，一律显示「提取完成」——错误被挤到卡片底部一行小字。
        assertEquals("提取失败", extractTitle(run))
        val (title, text) = extractFinishNotice(run)
        assertEquals("提取失败", title)
        assertTrue("通知要带上失败：$text", text.contains("全部 2 篇失败"))
        assertTrue("通知要带第一个原因：$text", text.contains("证书错误"))
    }

    @Test
    fun `部分失败时标题要报出失败篇数`() {
        val run = ExtractRun(
            total = 3, finished = true,
            doneNames = listOf("A", "B"),
            failed = listOf("C：空回复"),
        )
        assertEquals("提取完成（1 篇失败）", extractTitle(run))
        assertEquals("提取完成（1 篇失败）", extractFinishNotice(run).first)
    }

    @Test
    fun `停止优先于失败_运行中只说正在提取`() {
        assertEquals(
            "已停止",
            extractTitle(ExtractRun(total = 2, finished = true, cancelled = true, failed = listOf("A：x"))),
        )
        assertEquals("正在提取", extractTitle(ExtractRun(total = 2)))
        assertEquals("提取完成", extractTitle(ExtractRun(total = 1, finished = true, doneNames = listOf("A"))))
    }

    @Test
    fun `进行中通知只报已发生的事实`() {
        assertEquals("等模型", extractNotifLine(1, 5, ExtractStage.WAIT, 0, 0))
        assertEquals(
            "等模型 · 已收 思考 30 字 / 正文 120 字",
            extractNotifLine(1, 5, ExtractStage.WAIT, 30, 120),
        )
        assertEquals(
            "解析落盘 · 已收 正文 120 字",
            extractNotifLine(1, 5, ExtractStage.APPLY, 0, 120),
        )
    }

    @Test
    fun `标题带上会动的数字 折叠时也能看出在跑`() {
        // 折叠状态只露标题一行：篇数与字数必须在这里，否则用户看到的是
        // 一条几分钟不变的「正在提取」——S230 的原始反馈就是这个。
        assertEquals("正在提取 2/5", extractNotifTitle(TITLE_RUNNING, 1, 5, 0, 0))
        assertEquals("正在提取 2/5 · 120 字", extractNotifTitle(TITLE_RUNNING, 1, 5, 30, 120))
        // 只有思考、还没有正文时，报思考的字数——否则标题一直停在「2/5」不动。
        assertEquals("正在提取 2/5 · 30 字", extractNotifTitle(TITLE_RUNNING, 1, 5, 30, 0))
    }

    @Test
    fun `出错和停止中的标题是结论 不许被数字改写`() {
        assertEquals("提取出现问题", extractNotifTitle("提取出现问题", 3, 25, 900, 4000))
        assertEquals("正在停止", extractNotifTitle("正在停止", 3, 25, 900, 4000))
    }

    @Test
    fun `安静超过阈值才说 否则是噪音`() {
        // 15 秒以下：正常输出的帧间空隙，不写。
        assertFalse(extractNotifLine(1, 5, ExtractStage.WAIT, 12, 40, idleSec = 14).contains("无新数据"))
        // 到了阈值：这是「模型那头停了」的唯一可见信号。
        assertTrue(extractNotifLine(1, 5, ExtractStage.WAIT, 12, 40, idleSec = 15).contains("15 秒无新数据"))
        // 负数 = 还不知道（刚起手），不写。
        assertFalse(extractNotifLine(1, 5, ExtractStage.WAIT, 0, 0).contains("无新数据"))
    }

    @Test
    fun `通知文案的篇序号不会越界`() {
        assertEquals(
            "等模型",
            extractNotifLine(99, 1, ExtractStage.WAIT, 0, 0),
        )
        assertEquals(
            "正在提取 1/1",
            extractNotifTitle(TITLE_RUNNING, 99, 1, 0, 0),
        )
    }

    @Test
    fun `切库中断会在进程级状态上标 aborted`() {
        ExtractRunner.runState.value = ExtractRun(total = 2)
        ExtractRunner.apiState.value = null
        ExtractRunner.jobState.value = null
        ExtractRunner.abortRequested = false
        try {
            ExtractRunner.stop()
            assertTrue(
                "切库中断必须标 aborted，否则面板会说「当前篇完整收尾」这句假话",
                ExtractRunner.runState.value?.aborted == true,
            )
            assertTrue("独立中断标志也要立起来，供终态判定用", ExtractRunner.abortRequested)
        } finally {
            ExtractRunner.runState.value = null
            ExtractRunner.abortRequested = false
        }
    }

    @Test
    fun `runState被竞态覆盖时_abortRequested仍让终态报已停止`() {
        // 模拟 S151 审查发现的竞态：catch 先写 cancelled=true，随后 stop() 用旧快照
        // 覆盖 runState（丢掉 cancelled）。终态不能因此说成「提取完成」。
        ExtractRunner.runState.value = ExtractRun(total = 1, cancelled = true, finished = true)
        ExtractRunner.abortRequested = true
        try {
            val run = ExtractRunner.runState.value!!.copy(cancelled = false, aborted = true)
            // S153：调生产函数，不再把 DataScreen 的表达式抄到测试里验证抄件。
            val cancelled = wasCancelled(run, false, ExtractRunner.abortRequested)
            assertTrue("runState 丢了 cancelled 也要靠独立标志判为已停止", cancelled)
            assertEquals("已停止", extractTitle(run.copy(cancelled = cancelled)))
        } finally {
            ExtractRunner.runState.value = null
            ExtractRunner.abortRequested = false
            ExtractRunner.stopRequested = false
        }
    }

    @Test
    fun `终态判定三路来源各自独立生效_S153`() {
        val done = ExtractRun(total = 1, finished = true, doneNames = listOf("A"))
        assertFalse("正常跑完不算被叫停", wasCancelled(done, false, false))
        assertTrue("循环里标的 cancelled 算", wasCancelled(done.copy(cancelled = true), false, false))
        assertTrue("用户点停止算", wasCancelled(done, true, false))
        assertTrue("切库硬中断算", wasCancelled(done, false, true))
        // 竞态关键：runState 被覆盖丢掉 cancelled，独立标志仍要生效。
        assertTrue(
            "run 无 cancelled 但 abortRequested=true 仍算",
            wasCancelled(done.copy(cancelled = false), false, true),
        )
    }

    @Test
    fun `停止且全部篇都已处理时不报未处理`() {
        val run = ExtractRun(
            total = 2, finished = true, cancelled = true,
            doneNames = listOf("A", "B"),
        )
        val (_, text) = extractFinishNotice(run)
        assertTrue(text.contains("完成 2 / 2 篇"))
        assertFalse("没有剩余篇数就不该加未处理提示：$text", text.contains("未处理"))
    }

    @Test
    fun `切库中断的终态通知要说明未落盘可重提`() {
        val run = ExtractRun(
            total = 3, finished = true, cancelled = true, aborted = true,
            doneNames = listOf("A"),
        )
        val (title, text) = extractFinishNotice(run)
        assertEquals("已停止", title)
        assertTrue("要说清还有几篇没处理：$text", text.contains("2 篇未处理"))
        assertTrue("要说清切库中断没落盘：$text", text.contains("切库中断未落盘"))
        assertTrue("要给出下一步：$text", text.contains("可重提"))
    }

    @Test
    fun `停止的终态通知要说清完成与失败篇数`() {
        val run = ExtractRun(
            total = 4, finished = true, cancelled = true,
            doneNames = listOf("A"), failed = listOf("B：断网"),
        )
        val (title, text) = extractFinishNotice(run)
        assertEquals("已停止", title)
        assertTrue(text.contains("完成 1 / 4 篇"))
        assertTrue(text.contains("失败 1 篇"))
    }

    @Test
    fun `一炉结束后收着面板就要留看过程入口`() {
        assertTrue(shouldShowReviewEntry(ExtractRun(total = 1, finished = true), false))
    }

    @Test
    fun `面板开着或还没结束时不重复给入口`() {
        val done = ExtractRun(total = 1, finished = true)
        assertFalse("面板已经展开，不需要第二个入口", shouldShowReviewEntry(done, true))
        assertFalse("还在跑，进度行已经能点回去", shouldShowReviewEntry(done.copy(finished = false), false))
        assertFalse("从没跑过", shouldShowReviewEntry(null, false))
    }

    @Test
    fun `空材料在调用模型前就被拦下`() {
        val blank = blankMaterialReason("")
        assertNotNull(blank)
        assertTrue("要说清没送给模型：$blank", blank!!.contains("没有送给模型"))
        assertTrue("要给出下一步：$blank", blank.contains("重提"))
        assertTrue(blankMaterialReason("   \n\t  \n")!!.contains("空"))
    }

    @Test
    fun `有正文的材料不被误判为空`() {
        assertEquals(null, blankMaterialReason("Feedback loops keep a system stable."))
        assertEquals(null, blankMaterialReason("\n  有正文\n"))
    }

    // ── S161：连接被掐断的判据 + 白名单建议 ──────────────────────────
    //
    // 主力机真机现场：`SocketException: Software caused connection abort`。
    // 用户看到这六个字只知道「坏了」，不知道该做什么。而唯一有确定解法的一种
    // （系统掐连接）必须能认出来，否则提示永远说不出那句「去加白名单」。

    @Test
    fun `认得出连接被掐断`() {
        assertTrue(looksLikeCutConnection("发出去了但没等到回复，272 秒后断开（SocketException）：Software caused connection abort"))
        assertTrue(looksLikeCutConnection("unexpected end of stream"))
        assertTrue(looksLikeCutConnection("EOFException: null"))
        assertTrue(looksLikeCutConnection("Connection reset"))
    }

    @Test
    fun `认不出与断连无关的失败`() {
        assertFalse(looksLikeCutConnection("404 not found"))
        assertFalse(looksLikeCutConnection("接口地址不合法"))
        assertFalse(looksLikeCutConnection("还没填 API Key"))
    }

    @Test
    fun `不在白名单且连接被掐：给可执行建议`() {
        val hint = batteryCutHint("SocketException: Software caused connection abort", ignoringBatteryOptimizations = false)
        assertNotNull("该给建议", hint)
        assertTrue("要说清是手机掐的：$hint", hint!!.contains("后台"))
        assertTrue("要给得出下一步：$hint", hint.contains("白名单"))
    }

    @Test
    fun `已经在白名单就不啰嗦`() {
        assertEquals(
            null,
            batteryCutHint("SocketException: Software caused connection abort", ignoringBatteryOptimizations = true),
        )
    }

    @Test
    fun `与断连无关的失败不给白名单建议`() {
        assertEquals(null, batteryCutHint("404 not found", ignoringBatteryOptimizations = false))
    }

    @Test
    fun `被关系覆盖的陈述要说清去哪了`() {
        // S165：那几条没有入库，但信息在关系里。不报出来，用户只会当作「吞了」
        val t = ExtractTally().plus(
            "a.md",
            CoreOps.ExtractResult(
                nodes = 2,
                newNodes = 2,
                statements = 1,
                inferred = 0,
                citationErrors = emptyList(),
                redundant = listOf(
                    CoreOps.RedundantStmt(node = "USB线", text = "需要用转接线。", coveredBy = "需经转接线。", ratio = 1.0),
                ),
            ),
        )
        val s = extractSummary(t, cancelled = false)
        assertTrue("要说清省掉几条：$s", s.contains("另 1 条已在关系里"))
        assertFalse("不许把这些算成失败或丢失：$s", s.contains("失败"))
    }
}

/// S170：后台等前台超时走 Stopped 但不是用户点停（cancelled=false）。
/// 以前会落到「提取完成 / 完成 0 篇」，和「无节点、未提取」自相矛盾。
class ExtractAbortNoticeTest {
    @Test
    fun `后台超时中止不能说成提取完成`() {
        val run = ExtractRun(
            total = 1,
            index = 0,
            stopped = listOf("a.md：在后台等回到前台超过 10 分钟，已中止"),
            stoppedIdx = listOf(0),
            finished = true,
            cancelled = false,
        )
        val (title, text) = extractFinishNotice(run)
        assertEquals("提取已中止", title)
        assertTrue("要说清一篇没完成：$text", text.contains("完成 0 / 1 篇"))
        assertTrue("材料仍是未提取：$text", text.contains("材料仍算未提取"))
    }

    @Test
    fun `中止的摘要不写成完成`() {
        val t = ExtractTally().stop("a.md", "等前台超时")
        val s = extractSummary(t, cancelled = false)
        assertTrue("必须写已中止：$s", s.contains("已中止"))
        assertTrue("必须说仍可重提/续跑：$s", s.contains("未提取"))
    }
}
