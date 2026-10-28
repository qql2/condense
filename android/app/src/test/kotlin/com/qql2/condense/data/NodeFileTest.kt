package com.qql2.condense.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 节点文件解析的单元测试。
 *
 * 每一条都对应 Rust 版 `tests/node_file.rs` 里的一条真实行为，或者我在移植时
 * 特意确认过的边角。**断言的是行为，不是实现**——比如「历史 depth 被夹到 prev+1」
 * 是 Rust 里一个防手改文件导致悬空的补丁，不是格式规范本身。
 */
class NodeFileTest {

    private val fullNode = """
        ---
        title: 示例节点
        status: 候选
        srs: {due: null, interval: 0, ease: 2.5, reps: 0}
        aliases:
        - 别名甲
        - 别名乙
        edges:
        - {type: Use, to: 芯片, status: 候选, note: "[^e-1]"}
        built:
        - {by: ai, at: 2026-10-22T21:32, via: extract, model: deepseek-flash, src: 产品页.md, targets: s1|s2}
        ---

        # 示例节点

        第一句陈述。[^s1]
        第二句陈述。[^s2]

        <!-- ── 脚注区：正文不显示，点角标才展开 ── -->

        [^s1]: ai_written · 2026-10-22T21:32 · deepseek-flash
             问「它是什么？」
             依据《产品页.md:9》
             > 第一行引文
             > 第二行引文
             历史[user · 2026-10-23T10:00]: 我改过的旧版本
             依据《外部讨论.md:3》
             > 旧引文

        [^s2]: user · 2026-10-24T09:00 · qql1
             原话「我自己的理解」

        [^e-1]: 这条边的人话说明。
    """.trimIndent()

    @Test
    fun `完整节点：陈述、脚注、引文、历史、边说明都拆出来`() {
        val n = readNode(fullNode)
        assertEquals("示例节点", n.title)
        assertEquals(NodeStatus.CANDIDATE, n.status)
        assertEquals(listOf("别名甲", "别名乙"), n.aliases)
        assertEquals(2, n.statements.size)
        assertEquals("第一句陈述。", n.statements[0].text)
        assertEquals("s1", n.statements[0].footnoteId)

        // 边：note 引用被解析成 id，说明文本来自脚注
        assertEquals(1, n.edges.size)
        assertEquals("Use", n.edges[0].type)
        assertEquals("芯片", n.edges[0].to)
        assertEquals("这条边的人话说明。", n.edges[0].noteText)

        val f = n.footnotes.first { it.id == "s1" }
        assertEquals(SourceKind.AI_WRITTEN, f.kind)
        assertEquals("2026-10-22T21:32", f.at)
        assertEquals("deepseek-flash", f.by)
        // 自由文本 = 那一行「问…」（依据/引文/历史都不算）
        assertEquals("问「它是什么？」", f.text)
        // 自己的依据只该有 1 条（第二组依据属于历史项）
        assertEquals(1, f.citations.size)
        assertEquals("产品页.md", f.citations[0].file)
        assertEquals(9, f.citations[0].line)
        // 引文跨行要保留换行（逐字，不能被合并）
        assertEquals("第一行引文\n第二行引文", f.citations[0].quote)
        // 历史项：来源/时间/内容 + 它自己的引文
        assertEquals(1, f.history.size)
        assertEquals(SourceKind.USER, f.history[0].kind)
        assertEquals("我改过的旧版本", f.history[0].content)
        assertEquals("外部讨论.md", f.history[0].citation?.file)
        assertEquals("旧引文", f.history[0].citation?.quote)
        assertEquals(0, f.history[0].depth)

        // 边说明脚注没有 kind
        val e = n.footnotes.first { it.id == "e-1" }
        assertNull(e.kind)

        // built 的 targets 按 | 切成列表
        assertEquals(listOf("s1", "s2"), n.built[0].targets)
    }

    @Test
    fun `历史树的台阶前缀决定层级，且不允许跳过父级`() {
        val md = """
            ---
            title: T
            status: 正式
            ---

            # T

            一句话。[^a]

            [^a]: ai_written · 2026-10-22T21:32 · m
                 历史[user · 2026-10-23T10:00]: 根
                 历史[user · 2026-10-23T11:00]: 子
                 ↳历史[user · 2026-10-23T12:00]: 孙
                 ↳↳历史[user · 2026-10-23T13:00]: 曾孙
                 ↳↳↳历史[user · 2026-10-23T14:00]: 硬跳第四层
        """.trimIndent()
        val f = readNode(md).footnotes[0]
        // 前两条是平级（都没有 ↳），第 3 条 ↳ 是第 2 条的子，第 4 条 ↳↳ 是第 3 条的子，
        // 第 5 条写 ↳↳↳ 想跳两层，被夹到「上一条 + 1」
        assertEquals(listOf(0, 0, 1, 2, 3), f.history.map { it.depth })
    }

    @Test
    fun `历史项 kind 为 fused 时不会被吞成正文`() {
        // Rust 版这里手写过 kind 名单、漏了 fused，`历史[fused · …]` 解析失败后被当成正文；
        // Kotlin 版必须走同一个 SourceKind.parse，不能再抄一份名单。
        val md = """
            ---
            title: T
            status: 正式
            ---

            # T

            融合后的一句话。[^a]

            [^a]: fused · 2026-10-25T10:00 · m
                 历史[fused · 2026-10-24T10:00]: 融合自两条
        """.trimIndent()
        val f = readNode(md).footnotes[0]
        assertEquals(SourceKind.FUSED, f.kind)
        assertEquals(1, f.history.size)
        assertEquals("融合自两条", f.history[0].content)
        // 关键：自由文本里不能残留那行历史
        assertEquals("", f.text)
    }

    @Test
    fun `多行边说明：续行缩进后仍能读回`() {
        val md = """
            ---
            title: T
            status: 候选
            edges:
            - {type: Use, to: X, status: 候选, note: "[^e-1]"}
            ---

            # T

            一句话。[^s1]

            [^s1]: user · 2026-10-24T09:00 · me
                 原话

            [^e-1]: 第一行
                 第二行
                 第三行
        """.trimIndent()
        val n = readNode(md)
        assertEquals("第一行\n第二行\n第三行", n.edges[0].noteText)
    }

    @Test
    fun `块式 edges 也能读（手改容错）`() {
        val md = """
            ---
            title: T
            status: 候选
            edges:
            - type: Use
              to: X
              status: 候选
              note: "[^e-1]"
            ---

            # T

            一句话。[^s1]

            [^s1]: user · 2026-10-24T09:00 · me
                 原话

            [^e-1]: 说明
        """.trimIndent()
        val n = readNode(md)
        assertEquals(1, n.edges.size)
        assertEquals("X", n.edges[0].to)
    }

    @Test
    fun `细颗粒调度 srs_stmt 与 srs_edge 扁平键被收集`() {
        val md = """
            ---
            title: T
            status: 正式
            srs_stmt.s1: {due: 2026-10-30, interval: 3, ease: 2.6, reps: 2}
            srs_edge.e-1: {due: null, interval: 1, ease: 2.5, reps: 1}
            ---

            # T

            一句话。[^s1]

            [^s1]: user · 2026-10-24T09:00 · me
                 原话
        """.trimIndent()
        val n = readNode(md)
        assertEquals(3.0, n.srsStmt["s1"]?.interval ?: -1.0, 0.001)
        assertEquals("2026-10-30", n.srsStmt["s1"]?.due)
        assertEquals(1.0, n.srsEdge["e-1"]?.reps ?: -1.0, 0.001)
    }

    @Test
    fun `缩进不足的续行被剥成空串时保留为一空行，不过滤不合并`() {
        // 首条续行缩进 5（定基准），第二条只有 2 个空格 + 3 个字 = 5 个字符，
        // skip(5) 之后正好是空串。Rust 版累积 text 是「为空就赋值、否则 拼 \n + 行」，
        // 所以这个空串会变成中间的一行空白。
        //
        // 这条测试钉住的是「别自作聪明去过滤空行」——一个"帮用户清理空行"的改动
        // 会让手机和 PC 的文本不一致，而 footnote.text 是要参与字节级比对的。
        val md = "---\ntitle: T\nstatus: 正式\n---\n\n# T\n\n一句话。[^a]\n\n" +
            "[^a]: user · 2026-10-24T09:00 · me\n     第一段\n  短缩进\n     第三段\n"
        val f = readNode(md).footnotes[0]
        assertEquals("第一段\n\n第三段", f.text)
    }

    /* ── 报错路径：这些错误必须报错，不能静默吞掉 ── */

    @Test
    fun `缺脚注要报错`() {
        assertFail("第 1 句的脚注", """
            ---
            title: T
            status: 正式
            ---

            # T

            一句话。[^nope]
        """)
    }

    @Test
    fun `一句里两个脚注标记要报错`() {
        assertFail("只能有一个句尾脚注标记", """
            ---
            title: T
            status: 正式
            ---

            # T

            前半[^a]后半[^b]

            [^a]: user · 2026-10-24T09:00 · me
                 原话

            [^b]: user · 2026-10-24T09:00 · me
                 原话
        """)
    }

    @Test
    fun `孤儿脚注要报错`() {
        assertFail("孤儿脚注", """
            ---
            title: T
            status: 正式
            ---

            # T

            一句话。[^a]

            [^a]: user · 2026-10-24T09:00 · me
                 原话

            [^b]: user · 2026-10-24T09:00 · me
                 没人引用我
        """)
    }

    @Test
    fun `陈述脚注缺 kind 要报错`() {
        assertFail("缺少 kind 首行", """
            ---
            title: T
            status: 正式
            ---

            # T

            一句话。[^a]

            [^a]: 我没有 kind 首行
        """)
    }

    @Test
    fun `边说明脚注带了 kind 要报错`() {
        assertFail("不应带 kind 首行", """
            ---
            title: T
            status: 正式
            edges:
            - {type: Use, to: X, status: 候选, note: "[^e-1]"}
            ---

            # T

            一句话。[^a]

            [^a]: user · 2026-10-24T09:00 · me
                 原话

            [^e-1]: user · 2026-10-24T09:00 · me
                 我不该有 kind
        """)
    }

    @Test
    fun `正文标题与 frontmatter 不一致要报错`() {
        assertFail("不一致", """
            ---
            title: 甲
            status: 正式
            ---

            # 乙

            一句话。[^a]

            [^a]: user · 2026-10-24T09:00 · me
                 原话
        """)
    }

    @Test
    fun `正文无法识别的行要报错`() {
        assertFail("无法识别的行", """
            ---
            title: T
            status: 正式
            ---

            # T

            这句没脚注
        """)
    }

    @Test
    fun `非空流式列表要报错（YAML 子集边界）`() {
        assertFail("暂不支持非空流式列表", """
            ---
            title: T
            status: 正式
            aliases: [a, b]
            ---

            # T

            一句话。[^a]

            [^a]: user · 2026-10-24T09:00 · me
                 原话
        """)
    }

    private fun assertFail(expectedSubstring: String, md: String) {
        // trimIndent 移除的是各行共同的缩进，相对缩进不变——脚注续行的层次仍然成立
        val text = md.trimIndent()
        try {
            readNode(text)
            fail("应当报错，但解析成功了：$expectedSubstring")
        } catch (e: NodeFileException) {
            assertTrue("错误信息里应包含「$expectedSubstring」，实际是「${e.message}」",
                e.message.orEmpty().contains(expectedSubstring))
        }
    }

    /* ── YAML 子集 ── */

    @Test
    fun `YAML：标量类型与引号`() {
        val m = parseYaml(
            """
            a: 1
            b: "x: y"
            c: 'it''s'
            d: true
            e: null
            f: 2.5
            g: 已转义 \"x\"
            """.trimIndent(),
        )
        assertEquals(1.0, (m["a"] as YamlValue.Num).v, 0.001)
        assertEquals("x: y", (m["b"] as YamlValue.Str).v)
        assertEquals(true, (m["d"] as YamlValue.Bool).v)
        assertEquals(YamlValue.Null, m["e"])
        assertEquals(2.5, (m["f"] as YamlValue.Num).v, 0.001)
        // 没有引号包裹的 \" 不做反转义（只在被引号包住时才 unescape）
        assertEquals("已转义 \\\"x\\\"", (m["g"] as YamlValue.Str).v)
    }

    @Test
    fun `YAML：行内注释被剥掉，引号内的井号保留`() {
        val m = parseYaml(
            """
            a: 1 # 注释
            b: "带 # 号的值"
            """.trimIndent(),
        )
        assertEquals(1.0, (m["a"] as YamlValue.Num).v, 0.001)
        assertEquals("带 # 号的值", (m["b"] as YamlValue.Str).v)
    }

    @Test
    fun `YAML：空流式列表等价于空 Seq`() {
        val m = parseYaml("aliases: []")
        assertEquals(0, (m["aliases"] as YamlValue.Seq).items.size)
    }

    @Test
    fun `YAML：流式映射里的冒号值不被误切`() {
        val m = parseYaml("""srs: {due: 2026-10-30T10:00, interval: 1.5}""")
        val srs = (m["srs"] as YamlValue.Mapping).entries
        assertEquals("2026-10-30T10:00", (srs["due"] as YamlValue.Str).v)
        assertEquals(1.5, (srs["interval"] as YamlValue.Num).v, 0.001)
    }
}
