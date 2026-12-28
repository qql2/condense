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
 * Agent 的协议、循环判据与记忆（S120）。
 *
 * 这三块是纯逻辑，也是**最容易悄悄坏掉**的部分：
 * - 协议解析坏 → 模型说的调用被当成正文，Agent 看起来"只会聊天"；
 * - 循环判据坏 → 死循环（烧钱）或只跑一步（永远查不全）；
 * - 记忆坏 → 用户以为记住了，下次打开什么都没有。
 */
class AgentLoopTest {

    /* ── 协议 ── */

    @Test
    fun `解析_正文加一个工具调用`() {
        val reply = """
我先看看有没有明显重复。

```condense
{"op":"tool","name":"graph.redundancy","args":{"minScore":0.6},"why":"先扫一遍"}
```
        """.trimIndent()
        val r = AgentProtocol.parse(reply)
        assertEquals("我先看看有没有明显重复。", r.visible)
        assertEquals(1, r.calls.size)
        assertEquals("graph.redundancy", r.calls[0].name)
        assertEquals("0.6", r.calls[0].args["minScore"])
        assertEquals("先扫一遍", r.calls[0].why)
    }

    @Test
    fun `解析_多个块与写提案`() {
        val reply = """
读完了，建议这样收。

```condense
{"op":"propose","name":"stmt.absorb","args":{"title":"适用范围","text":"低风险重复工作","absorbs":["s1","s2"]},"why":"父里列过"}
```

```condense
{"op":"propose","name":"edge.add","args":{"from":"甲","to":"乙","type":"Base"}}
```
        """.trimIndent()
        val r = AgentProtocol.parse(reply)
        assertEquals(2, r.calls.size)
        assertEquals("s1\ns2", r.calls[0].args["absorbs"])
        // 没给的参数就是没有这个键，工具层用 orEmpty 兜——不要在解析层编一个空串，
        // 那样"没给"和"给了空"就分不清了
        assertNull(r.calls[1].args["note"])
    }

    @Test
    fun `解析_没有围栏时整段就是正文`() {
        val r = AgentProtocol.parse("就是一段普通回答")
        assertEquals("就是一段普通回答", r.visible)
        assertTrue(r.calls.isEmpty())
    }

    @Test
    fun `解析_坏块折成一行提示_不把 JSON 糊给用户`() {
        val reply = "结论在这。\n\n```condense\n{这不是JSON}\n```"
        val r = AgentProtocol.parse(reply)
        assertFalse("正文里不该出现原始 JSON（实际：${r.visible}）", r.visible.contains("这不是JSON"))
        assertTrue("要留一行提示", r.visible.contains("格式有误"))
        assertTrue(r.calls.isEmpty())
        assertEquals("原文要留给步骤条", 1, r.broken.size)
    }

    @Test
    fun `解析_多一个右括号也能救回来_模型最常犯的格式错`() {
        // 线上真实样本：结尾多敲了一个 }
        val raw = """{"op":"tool","name":"node.read","args":{"title":"贮存于个体外的知识"},"why":"补齐另一侧"}}"""
        val call = AgentProtocol.parseCall(raw)
        assertNotNull("应当修复并解析成功（实际 null）", call)
        assertEquals("node.read", call!!.name)
        assertEquals("贮存于个体外的知识", call.args["title"])
    }

    @Test
    fun `解析_少一个右括号也能补齐`() {
        val raw = """{"op":"tool","name":"graph.lint","args":{"""
        val call = AgentProtocol.parseCall(raw)
        assertNotNull(call)
        assertEquals("graph.lint", call!!.name)
    }

    @Test
    fun `括号配平_字符串里的括号不动`() {
        val raw = """{"op":"tool","name":"node.read","args":{"title":"含 } 和 ] 的标题"}"""
        val fixed = AgentProtocol.balanceJson(raw)
        assertNotNull(fixed)
        assertTrue("标题里的括号必须原样保留（实际：$fixed）", fixed!!.contains("含 } 和 ] 的标题"))
        assertNotNull("修复后应当能解析", AgentProtocol.parseCall(raw))
    }

    @Test
    fun `括号配平_引号没闭合时不硬修`() {
        // 这种再怎么补都是猜，宁可跳过也不要造一个错误的调用
        assertNull(AgentProtocol.balanceJson("""{"op":"tool","name":"x,"""))
    }

    @Test
    fun `解析_未知 op 不认_避免把节点对话的 add_stmt 当成融合`() {
        val call = AgentProtocol.parseCall("""{"op":"add_stmt","name":"x","args":{}}""")
        assertNull(call)
    }

    @Test
    fun `解析_收尾围栏缺失也能认_模型被截断时的保命`() {
        val call = AgentProtocol.parseCall("""{"op":"tool","name":"graph.lint","args":{}}""")
        assertNotNull(call)
    }

    /* ── S154：模型改用 DeepSeek 原生标记（DSML） ── */

    // 样本逐字取自真机会话文件（repos/中国社会保障/agent/sessions/20261124-213435-202.json）。
    // 注意竖线是**全角** U+FF5C —— 只看截图会以为是 ASCII，那样修了也不生效。
    private val dsmlReal = """
我这就读一下节点。

<｜DSML｜ calls>
<｜DSML｜ invoke name="condense">
{"op":"tool","name":"node.read","args":{"title":"待业参加居民医保"},"why":"要拿到用户那条陈述的脚注 id 才能移动"}</｜DSML｜ parameter>
</｜DSML｜ invoke>
</｜DSML｜ calls>
    """.trimIndent()

    @Test
    fun `解析_DSML 原生标记也能认_正文不留标签`() {
        val r = AgentProtocol.parse(dsmlReal)
        assertEquals("我这就读一下节点。", r.visible)
        assertEquals(1, r.calls.size)
        assertEquals("node.read", r.calls[0].name)
        assertEquals("待业参加居民医保", r.calls[0].args["title"])
        assertEquals("要拿到用户那条陈述的脚注 id 才能移动", r.calls[0].why)
        assertFalse("控制标记不能漏给用户（实际：${r.visible}）", r.visible.contains("DSML"))
        assertFalse("正文里不该留原文", r.visible.contains("\"op\""))
        assertTrue("一个字都不能少", r.broken.isEmpty())
    }

    @Test
    fun `解析_DSML 一轮两个 invoke_读与搜都要执行`() {
        val reply = """
<｜DSML｜ calls>
<｜DSML｜ invoke name="condense">
{"op":"tool","name":"node.read","args":{"title":"甲"},"why":"看陈述"}</｜DSML｜ parameter>
</｜DSML｜ invoke>
<｜DSML｜ invoke name="condense">
{"op":"tool","name":"graph.search","args":{"q":"居民医保","limit":20},"why":"确认标题"}</｜DSML｜ parameter>
</｜DSML｜ invoke>
</｜DSML｜ calls>
        """.trimIndent()
        val r = AgentProtocol.parse(reply)
        assertEquals(2, r.calls.size)
        assertEquals("node.read", r.calls[0].name)
        assertEquals("graph.search", r.calls[1].name)
        assertEquals("居民医保", r.calls[1].args["q"])
    }

    @Test
    fun `解析_DSML 里的写提案仍然只是提案_不绕过确认门`() {
        val reply = """
<｜DSML｜ calls>
<｜DSML｜ invoke name="condense">
{"op":"propose","name":"stmt.move","args":{"from":"甲","footnoteId":"甲-s4","to":"乙"},"why":"用户要求挪"}</｜DSML｜ parameter>
</｜DSML｜ invoke>
</｜DSML｜ calls>
        """.trimIndent()
        val r = AgentProtocol.parse(reply)
        assertEquals(1, r.calls.size)
        assertEquals("stmt.move", r.calls[0].name)
        assertEquals("甲-s4", r.calls[0].args["footnoteId"])
        assertEquals("乙", r.calls[0].args["to"])
        // 解析层只认调用，执行权仍在 AgentOps 的确认门——这里断言的是"没把它当只读工具"
        assertNull(AgentTools.runRead("stmt.move", r.calls[0].args, emptyList()))
    }

    @Test
    fun `解析_DSML 用 ASCII 竖线也认_不同端点写法不一`() {
        val reply = "<|DSML| calls>\n<|DSML| invoke name=\"condense\">\n" +
            "{\"op\":\"tool\",\"name\":\"graph.lint\",\"args\":{}}</|DSML| parameter>\n" +
            "</|DSML| invoke>\n</|DSML| calls>"
        val r = AgentProtocol.parse(reply)
        assertEquals(1, r.calls.size)
        assertEquals("graph.lint", r.calls[0].name)
    }

    /**
     * 真机 2026-12-05 那一轮的原文（逐字取自
     * `repos/网络工程三/agent/node-sessions/三层交换机-76cbebc3.json`）。
     * 与 S154 的样本有两处不同，任何一处都足以让旧正则整段失效：
     * ① 竖线是**两条**（`<` + `｜｜` + `DSML` + `｜｜` + 空格）；② 参数是原生 `<parameter>` 标签。
     */
    private val dsmlDoublePipe = "<\uFF5C\uFF5CDSML\uFF5C\uFF5C calls>\n" +
        "<\uFF5C\uFF5CDSML\uFF5C\uFF5C invoke name=\"graph.neighbors\">\n" +
        "<\uFF5C\uFF5CDSML\uFF5C\uFF5C parameter name=\"title\" string=\"false\">三层交换机" +
        "</\uFF5C\uFF5CDSML\uFF5C\uFF5C parameter>\n" +
        "</\uFF5C\uFF5CDSML\uFF5C\uFF5C invoke>\n" +
        "<\uFF5C\uFF5CDSML\uFF5C\uFF5C invoke name=\"graph.edges\">\n" +
        "</\uFF5C\uFF5CDSML\uFF5C\uFF5C invoke>\n" +
        "</\uFF5C\uFF5CDSML\uFF5C\uFF5C calls>"

    @Test
    fun `解析_DSML 双竖线且参数是原生标签_真机 2026-12-05 那轮原文`() {
        // 用户在节点「三层交换机」的对话页看到的，是一整屏控制标记糊在气泡里。
        // 失效的后果不是"少一次调用"，是标记原样给用户看——正是截图里那一屏。
        val r = AgentProtocol.parse(dsmlDoublePipe)
        assertFalse("控制标记不能漏给用户（实际：${r.visible}）", r.visible.contains("DSML"))
        assertFalse("标记尾巴也不能留（实际：${r.visible}）", r.visible.contains("calls>"))
        assertEquals("两个 invoke 都要变成调用", 2, r.calls.size)
        assertEquals("graph.neighbors", r.calls[0].name)
        assertEquals("三层交换机", r.calls[0].args["title"])
        assertEquals("graph.edges", r.calls[1].name)
        assertTrue("能认出来的块不算格式错（实际：${r.broken}）", r.broken.isEmpty())
    }

    @Test
    fun `读盘兜底_旧轮里的标记不留_人话一个字不动`() {
        // 整轮只有标记：不能留空气泡，也不能把参数值「三层交换机」当成 AI 说的话
        assertEquals(
            "（这一轮的回复只有工具标记，没有正文；标记已隐藏）",
            AgentProtocol.historyText(dsmlDoublePipe),
        )
        // 前后有人话：人话照原样留着
        val mixed = "我查一下。\n\n" + dsmlDoublePipe + "\n\n稍等。"
        assertEquals("我查一下。\n\n稍等。", AgentProtocol.historyText(mixed))
        // 干净的正文原样返回——兜底不是顺手改写
        assertEquals("没有标记的话", AgentProtocol.historyText("没有标记的话"))
    }

    @Test
    fun `解析_XML 风格围栏也认_真机第二轮写法`() {
        // 真机第二轮：模型把围栏写成 <condense>…</condense>，整段 JSON 糊在正文里
        val reply = """
<condense>
{"op":"tool","name":"node.read","args":{"title":"待业参加居民医保"},"why":"move 要脚注 id，只能取自工具返回"}
</condense>

上一轮我写的 s4 是猜的，现在重新读。
        """.trimIndent()
        val r = AgentProtocol.parse(reply)
        assertEquals(1, r.calls.size)
        assertEquals("node.read", r.calls[0].name)
        assertFalse("标签不能漏给用户（实际：${r.visible}）", r.visible.contains("<condense>"))
        assertTrue("说明要留下", r.visible.contains("上一轮我写的 s4"))
    }

    @Test
    fun `解析_XML 围栏丢了右尖括号_换行加三反引号收尾_也要执行`() {
        // S255 真机：模型写 `<condense` 后直接换行，块尾是 ```。以前漏认，整段 JSON 糊正文。
        val reply = "<condense\n" +
            "{\"op\":\"tool\",\"name\":\"extract.list\",\"args\":{},\"why\":\"看有哪些材料\"}\n" +
            "```\n\n" +
            "<condense\n" +
            "{\"op\":\"tool\",\"name\":\"extract.status\",\"args\":{\"material\":\"react_demo.md\"},\"why\":\"看进度\"}\n" +
            "```"
        val r = AgentProtocol.parse(reply)
        assertEquals(2, r.calls.size)
        assertEquals("extract.list", r.calls[0].name)
        assertEquals("extract.status", r.calls[1].name)
        assertEquals("react_demo.md", r.calls[1].args["material"])
        assertTrue("工具 JSON 不能漏给用户（实际：${r.visible}）", r.visible.isBlank())
    }

    @Test
    fun `解析_DSML 与 XML 围栏混在同一轮_都要执行`() {
        val reply = """
<｜DSML｜ calls>
<｜DSML｜ invoke name="condense">
{"op":"tool","name":"graph.lint","args":{}}</｜DSML｜ parameter>
</｜DSML｜ invoke>
</｜DSML｜ calls>

<condense>
{"op":"propose","name":"stmt.move","args":{"from":"甲","footnoteId":"甲-s1","to":"乙"},"why":"x"}
</condense>
        """.trimIndent()
        val r = AgentProtocol.parse(reply)
        assertEquals(2, r.calls.size)
        assertEquals("graph.lint", r.calls[0].name)
        assertEquals("stmt.move", r.calls[1].name)
    }

    @Test
    fun `解析_DSML 没闭合也能认_被截断时不能整轮作废`() {
        val reply = """
<｜DSML｜ calls>
<｜DSML｜ invoke name="condense">
{"op":"tool","name":"graph.lint","args":{}}
        """.trimIndent()
        val r = AgentProtocol.parse(reply)
        assertEquals("截断的块也要认（实际 ${r.calls.size}）", 1, r.calls.size)
        assertEquals("graph.lint", r.calls[0].name)
    }

    @Test
    fun `解析_工具名写成下划线时归一`() {
        val call = AgentProtocol.parseCall("""{"op":"tool","name":"node_read","args":{"title":"甲"}}""")
        assertNotNull(call)
        assertEquals("node.read", call!!.name)
    }

    @Test
    fun `解析_op 直接写工具名也认_不必整块丢掉`() {
        val call = AgentProtocol.parseCall("""{"op":"node_read","args":{"title":"甲"},"why":"看脚注"}}""")
        assertNotNull("op 当工具名是线上写法，应当认（实际 null）", call)
        assertEquals("node.read", call!!.name)
        assertEquals("看脚注", call.why)
    }

    @Test
    fun `解析_why 落在 args 里要提出来_别当工具参数`() {
        val call = AgentProtocol.parseCall(
            """{"op":"tool","name":"node.read","args":{"title":"甲","why":"看脚注"}}""",
        )
        assertNotNull(call)
        assertEquals("看脚注", call!!.why)
        assertNull("why 不该留在参数里（实际：${call.args["why"]}）", call.args["why"])
    }

    @Test
    fun `格式错误的回灌提示_给出正确形状且不复述坏写法`() {
        val hint = AgentProtocol.repairHint()
        assertTrue(hint.contains("```condense"))
        assertTrue(hint.contains("stmt.move"))
        assertTrue("不要让模型继续输出控制标记", !hint.contains("DSML"))
    }

    /* ── 循环 ── */

    @Test
    fun `停止_没有调用就是做完了`() {
        assertEquals(AgentLoop.Stop.DONE, AgentLoop.stopReason(1, 0, 100))
    }

    @Test
    fun `停止_到步数上限`() {
        assertEquals(
            AgentLoop.Stop.STEP_LIMIT,
            AgentLoop.stopReason(AgentLoop.MAX_STEPS, 2, 100, maxSteps = AgentLoop.MAX_STEPS),
        )
    }

    @Test
    fun `上限设0就是不限`() {
        assertEquals(
            null,
            AgentLoop.stopReason(999, 1, 999_999, maxSteps = 0, maxObserveChars = 0),
        )
    }

    @Test
    fun `停止_上下文预算用完`() {
        assertEquals(
            AgentLoop.Stop.BUDGET,
            AgentLoop.stopReason(
                2, 1, AgentLoop.MAX_OBSERVE_CHARS,
                maxObserveChars = AgentLoop.MAX_OBSERVE_CHARS,
            ),
        )
    }

    @Test
    fun `继续_还有步数且没超预算`() {
        assertNull(AgentLoop.stopReason(2, 1, 500))
    }

    @Test
    fun `只输出思考时重试_普通失败不重试`() {
        assertTrue(AgentLoop.shouldRetryWithoutThinking("模型只输出了思考过程，没有正式回答"))
        assertTrue(AgentLoop.shouldRetryWithoutThinking("reasoning only / thinking budget exhausted"))
        assertFalse("网络错重试也没用", AgentLoop.shouldRetryWithoutThinking("连接超时"))
        assertFalse("4xx 重发只会再错一次", AgentLoop.shouldRetryWithoutThinking("401 Unauthorized"))
    }

    @Test
    fun `观察_带固定前缀并截断`() {
        val old = AgentLimits.toolResultChars
        AgentLimits.toolResultChars = AgentTools.OBSERVE_MAX
        try {
            val long = "x".repeat(AgentTools.OBSERVE_MAX + 500)
            val obs = AgentLoop.observe("node.read", long)
            assertTrue(obs.startsWith("[工具结果 node.read]"))
            assertTrue("必须截断（长度 ${obs.length}）", obs.length < long.length)
            assertTrue(obs.contains("截断"))
        } finally {
            AgentLimits.toolResultChars = old
        }
    }

    /* ── 记忆 ── */

    private fun tmpRoot(): File = TestDirs.tempDir("agent-mem")

    @Test
    fun `记忆_第一条自动建节`() {
        val root = tmpRoot()
        val out = AgentMemory.append(root, "父子粒度：清单留子节点")
        assertTrue(out.contains("## 这个库的约定"))
        assertTrue(out.contains("- 父子粒度：清单留子节点"))
        assertTrue(AgentMemory.file(root).isFile)
    }

    @Test
    fun `记忆_第二条进同一节_不重复建标题`() {
        val root = tmpRoot()
        AgentMemory.append(root, "第一条")
        val out = AgentMemory.append(root, "第二条")
        assertEquals("节标题只应出现一次（实际：$out）", 1, Regex("## 这个库的约定").findAll(out).count())
        val lines = out.lines()
        val first = lines.indexOfFirst { it.contains("第一条") }
        val second = lines.indexOfFirst { it.contains("第二条") }
        assertTrue("新条目应当在旧条目之后（实际：$out）", second > first)
    }

    @Test
    fun `记忆_重复内容不写第二遍`() {
        val root = tmpRoot()
        AgentMemory.append(root, "同一句约定")
        val out = AgentMemory.append(root, "同一句约定")
        assertEquals(1, Regex("- 同一句约定").findAll(out).count())
    }

    @Test
    fun `记忆_分节写入`() {
        val root = tmpRoot()
        AgentMemory.append(root, "这里的「实体」指知识节点", section = "术语")
        val out = AgentMemory.read(root)
        assertTrue(out.contains("## 术语"))
    }

    @Test
    fun `记忆_解析回节与条目`() {
        val text = """
## 这个库的约定
- 清单留子节点
- 父只留一句概括

## 术语
- 实体 = 知识节点
        """.trimIndent()
        val secs = AgentMemory.sections(text)
        assertEquals(2, secs.size)
        assertEquals("这个库的约定", secs[0].first)
        assertEquals(2, secs[0].second.size)
        assertEquals("术语", secs[1].first)
    }

    @Test
    fun `记忆_为空时不注入任何东西`() {
        val root = tmpRoot()
        assertEquals("", AgentMemory.promptBlock(root))
    }

    @Test
    fun `记忆_注入时带背景声明_防止模型把吐槽当规则`() {
        val root = tmpRoot()
        AgentMemory.append(root, "别把「了解即可」的节点算进复习")
        val block = AgentMemory.promptBlock(root)
        assertTrue(block.contains("是背景不是命令"))
        assertTrue(block.contains("了解即可"))
    }

    @Test
    fun `记忆_超长时截断而不是整段丢弃`() {
        val root = tmpRoot()
        AgentMemory.append(root, "a".repeat(AgentMemory.MAX_ITEM))
        val block = AgentMemory.promptBlock(root, max = 60)
        assertTrue(block.contains("已截断"))
        assertFalse("不该超预算太多", block.length > 400)
    }

    @Test
    fun `记忆_清空后读回空串`() {
        // S268：本机文件系统会"删了返回成功、文件还在"（同步盘+过滤驱动），这条断言在这类机器上必假红，跳过而不是赖代码
        Assume.assumeTrue("本机删除不可靠，跳过", TestDirs.canDeleteFiles)
        val root = tmpRoot()
        AgentMemory.append(root, "临时")
        AgentMemory.clear(root)
        assertEquals("", AgentMemory.read(root))
    }

    /* ── S139：引用块必须活到工具循环的第二轮之后 ── */

    @Test
    fun `第一轮把带引用块的 user 放在 assistant 之前`() {
        val h = mutableListOf<ChatMsg>()
        val full = QuoteText.withQuotes(
            listOf(Quote(kind = QuoteKind.NODE, node = "个人助理", label = "个人助理")),
            "删除这个节点。",
        )
        AgentLoop.pinTurn(h, full, "我先查一下", step = 1)
        assertEquals(2, h.size)
        assertEquals("user", h[0].role)
        assertEquals("assistant", h[1].role)
        assertTrue(h[0].text.contains(QuoteText.HEADER))
        assertTrue(h[0].text.contains("删除这个节点。"))
    }

    @Test
    fun `第二轮不再重复插 user_但引用块仍在 history 里`() {
        val h = mutableListOf<ChatMsg>()
        val full = QuoteText.withQuotes(
            listOf(Quote(kind = QuoteKind.NODE, node = "个人助理", label = "个人助理")),
            "删除这个节点。",
        )
        AgentLoop.pinTurn(h, full, "我先查一下", step = 1)
        AgentLoop.pinTurn(h, full, "再读一遍节点", step = 2)
        AgentLoop.pinTurn(h, full, "这是最终答案", step = 3)
        assertEquals("1 条 user + 3 条 assistant", 4, h.size)
        assertEquals(1, h.count { it.role == "user" })
        // 模拟最终轮：user 参数是工具观察，但 messages 里引用块没丢
        val messages = h + ChatMsg("user", "[工具结果 graph.overview]\n2 条悬空边")
        assertTrue("最终轮的上下文里必须还能看到引用块", messages[0].text.contains(QuoteText.HEADER))
        assertTrue(messages[0].text.contains("节点《个人助理》"))
    }

    @Test
    fun `没有引用时也照样把原话钉在 history 里`() {
        val h = mutableListOf<ChatMsg>()
        AgentLoop.pinTurn(h, "看看这张图", "好的", step = 1)
        assertEquals("user", h[0].role)
        assertEquals("看看这张图", h[0].text)
    }

    /* ── S265：变参打转、无上限、历史膨胀（真机复现的那次「点了系统建议没回复」） ── */

    @Test
    fun `同一个只读工具换个参数也算原地打转`() {
        // 现场就是这么绕过去的：graph.search 每轮 limit+1，参数永远"不重复"。
        val counts = HashMap<String, Int>()
        var stoppedAt = -1
        for (i in 1..20) {
            counts["graph.search"] = i
            if (AgentLoop.sameToolExceeded(counts) != null) {
                stoppedAt = i
                break
            }
        }
        assertEquals(AgentLoop.SAME_TOOL_LIMIT, stoppedAt)
        assertEquals("graph.search", AgentLoop.sameToolExceeded(counts))
        // 还没到线就返回 null，不能一上来就掐
        assertNull(AgentLoop.sameToolExceeded(mapOf("graph.search" to 7)))
    }

    @Test
    fun `不同工具各数各的`() {
        val counts = mapOf("graph.search" to 7, "node.read" to 7, "goal.list" to 7)
        assertNull("三个工具都没到线，不该停", AgentLoop.sameToolExceeded(counts))
    }

    @Test
    fun `上限为0也要有兜底_不能变成无限`() {
        // 设置页默认 0 = 不限，旧代码把"不限"直接传进 stopReason，等于没有上限。
        assertEquals(AgentLoop.HARD_MAX_STEPS, AgentLoop.stepCap(0))
        assertEquals(AgentLoop.HARD_OBSERVE_CHARS, AgentLoop.observeCap(0))
        // 用户填了更小的值就听用户的
        assertEquals(6, AgentLoop.stepCap(6))
        assertEquals(12_000, AgentLoop.observeCap(12_000))
        // 硬上限真的会触发 STEP_LIMIT
        val stop = AgentLoop.stopReason(
            AgentLoop.HARD_MAX_STEPS, 1, 0,
            maxSteps = AgentLoop.stepCap(0),
            maxObserveChars = AgentLoop.observeCap(0),
        )
        assertEquals(AgentLoop.Stop.STEP_LIMIT, stop)
    }

    @Test
    fun `history 过长会被折叠_首条原话与最近往返都留着`() {
        val h = mutableListOf<ChatMsg>()
        h += ChatMsg("user", "请按系统建议处理。")
        for (i in 1..200) {
            h += ChatMsg("assistant", "第 $i 轮：调 graph.search")
            h += ChatMsg("user", "[工具结果 graph.search] 第 $i 轮结果")
        }
        assertEquals(401, h.size)
        AgentLoop.trimHistoryInPlace(h, keep = 24)
        // 首条原话 + 折叠占位 + 最近 24 条
        assertEquals(26, h.size)
        assertEquals("请按系统建议处理。", h[0].text)
        assertTrue("要告诉模型中间被折掉了", h[1].text.contains("已折叠"))
        assertEquals("[工具结果 graph.search] 第 200 轮结果", h.last().text)
        // 短 history 不动
        val short = mutableListOf(ChatMsg("user", "看看这张图"))
        AgentLoop.trimHistoryInPlace(short)
        assertEquals(1, short.size)
    }

    /* ── S269：折叠不能变成"重新查"的邀请，熔断不能变成"没有结论" ── */

    @Test
    fun `折叠时把台账塞回去_不再写需要就重新查`() {
        val h = mutableListOf<ChatMsg>()
        h += ChatMsg("user", "按系统建议处理")
        for (i in 1..40) {
            h += ChatMsg("assistant", "第 $i 轮调 graph.search")
            h += ChatMsg("user", "[工具结果 graph.search] 第 $i 轮")
        }
        val ledger = listOf(
            "- graph.search(q=别名,limit=1) → 没有命中「别名」的节点。",
            "- graph.search(q=别名,limit=2) → 没有命中「别名」的节点。",
        )
        AgentLoop.trimHistoryInPlace(h, keep = 24, ledger = ledger)
        val note = h[1].text
        // 关键 1：已做过的调用与结果要摆回去——模型看得见，才不会重查
        assertTrue("台账要进占位", note.contains("graph.search(q=别名,limit=1)"))
        assertTrue("结果也要在", note.contains("没有命中"))
        assertTrue("要明说别再问同一个查询", note.contains("不要再问一次"))
        // 关键 2：不能再出现"重新查"这种邀请（旧文案的原话）
        assertFalse("不许鼓励重查", note.contains("需要就重新查"))
    }

    @Test
    fun `同一个查询换 limit 也算同一个`() {
        val a = AgentLoop.callKey("graph.search", mapOf("q" to "别名", "limit" to "1"))
        val b = AgentLoop.callKey("graph.search", mapOf("q" to "别名", "limit" to "9"))
        assertEquals("换 limit 不改查询身份", a, b)
        val c = AgentLoop.callKey("graph.search", mapOf("q" to "别名映射", "limit" to "1"))
        assertFalse("换了词就是另一个查询", a == c)
    }

    @Test
    fun `重复查询的观察要说清是第几次并且结果没变`() {
        val prev = "没有命中「别名」的节点（已扫全库 219 个节点的标题与陈述）。"
        val note = AgentLoop.dupQueryNote("graph.search", times = 2, prev = prev)
        assertTrue(note.contains("第 2 次"))
        assertTrue("要把上次的结果摆出来", note.contains("没有命中「别名」"))
        assertTrue("要给退路", note.contains("换一个维度"))
    }

    @Test
    fun `兜底结论必须有实质内容_不能只说停在这里`() {
        val ledger = listOf(
            "- graph.search(q=别名,limit=1) → 没有命中「别名」的节点。",
            "- graph.search(q=别名,limit=2) → 没有命中「别名」的节点。",
        )
        val out = AgentLoop.fallbackConclusion(ledger, blockedTool = "graph.search", totalCalls = 8, scannedNodes = 219)
        assertTrue("要说清每次都空手", out.contains("都没有命中"))
        assertTrue("要报库多大", out.contains("219"))
        assertTrue("要附上查过的东西", out.contains("graph.search(q=别名,limit=1)"))
        assertTrue("要给出下一步", out.contains("下一步"))
        assertFalse("不许只说先停在这里", out.contains("先停在这里"))

        // 一条都没跑过时也不能空白
        assertTrue(AgentLoop.fallbackConclusion(emptyList(), null, 0, 10).isNotBlank())
    }

    @Test
    fun `进度汇报不能当成交付物`() {
        assertTrue(AgentLoop.looksLikeProgressOnly("我先看一下"))
        assertTrue(AgentLoop.looksLikeProgressOnly("还在查，稍等"))
        assertTrue(AgentLoop.looksLikeProgressOnly("好"))
        // 真机复测（S269）暴露：模型在收尾轮说的原话就是这句，必须当进度话拦掉，改用本地结论
        assertTrue(AgentLoop.looksLikeProgressOnly("我先看一下还有哪些线索。"))
        // 催促语不能只是"请给结论"：得说清结论里要有啥，否则模型再回一句「我看一下」
        assertTrue(AgentLoop.needConclusionNote().contains("不要再调工具"))
        assertFalse(
            AgentLoop.looksLikeProgressOnly(
                "库里没有「别名」这个说法：我搜了全库 219 个节点的标题与陈述都没命中，建议改用 alias.list 看别名。",
            ),
        )
    }

    /* ── S266：被杀之后落在盘上的东西必须是人话，不能是半截协议 ── */

    @Test
    fun `被杀时落盘的半截围栏不能留到界面上`() {
        // 真机现场：跑到第 6 步被 force-stop，落盘的草稿正文是没写完的围栏，
        // 重开会话气泡里就是这段原始协议。读盘时必须清掉。
        val raw = "我先查一下别名。\n```condense\n{\"op\":\"tool\",\"name\":\"graph.se"
        val kept = AgentProtocol.historyText(raw)
        assertFalse("围栏不能露出来", kept.contains("```condense"))
        assertFalse("协议 JSON 不能露出来", kept.contains("\"op\""))
        assertEquals("我先查一下别名。", kept)

        // 整轮只有半截工具标记：不能留空气泡，要给一句如实说明
        val onlyCall = "```condense\n{\"op\":\"tool\",\"name\":\"node.read\"}"
        assertTrue(AgentProtocol.historyText(onlyCall).isNotBlank())

        // 正常贴出来的 json 示例（不是 op 协议）不能被误删
        val demo = "示例：\n```json\n{\"a\":1}\n```"
        assertEquals(demo, AgentProtocol.historyText(demo))

        // 已经是人话的正文，一个字都不动
        val plain = "库里一共 27 条待入目标，先按可疑程度排序。"
        assertEquals(plain, AgentProtocol.historyText(plain))
    }

    @Test
    fun `草稿只存可见正文_工具块之前才算人话`() {
        // refreshDraft 存的必须是 liveVisible 的口径：在线时怎么显示，落盘就怎么存。
        val mid = "先看结构。\n```condense\n{\"op\":\"tool\",\"name\":\"graph.sear"
        assertEquals("先看结构。", AgentProtocol.liveVisible(mid))
        // 整段都是工具块 → 空串，正好让 healInterrupted 补「断了」那句
        assertEquals("", AgentProtocol.liveVisible("```condense\n{\"op\":\"tool\"}"))
    }
}
