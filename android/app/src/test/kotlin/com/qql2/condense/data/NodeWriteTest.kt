package com.qql2.condense.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * 写回（S5）的三道防线，Kotlin 这一半。
 *
 * | 防线 | 在哪 |
 * |---|---|
 * | 1. 共享 fixture | `com.qql2.condense.data.NodeWriteTest#共享fixture_*`，跑的是 Rust `tests/fixtures` 里同一批 md |
 * | 2. 字节级往返 | `真实语料全量往返`，500+ 个真实节点 `read → write` 逐字节比 |
 * | 3. 端到端对账 | `CorpusContractTest`（索引 vs `graph.json`）已经在跑 |
 *
 * 为什么写回比对读要严得多：读错了只是这一屏显示不对，退出去再进来还是那屏；
 * 写错了是**用户的 md 被改坏**，而且是静默的——git 之外没有任何回滚路径。
 * 所以这里的判据是「逐字节」，不是「字段相等」。
 */
class NodeWriteTest {

    private fun fixtureDir(): File? {
        val p = System.getProperty("fixtures.dir") ?: return null
        val f = File(p)
        return if (f.isDirectory) f else null
    }

    private fun corpusNodesDir(): File? {
        val p = System.getProperty("corpus.dir") ?: System.getenv("CONDENSE_CORPUS") ?: return null
        val f = File(p)
        if (!f.isDirectory) return null
        return if (File(f, "nodes").isDirectory) File(f, "nodes") else f
    }

    /* ────────────────── 防线 1：共享 fixture ────────────────── */

    @Test
    fun `共享fixture_读再写逐字节还原`() {
        val dir = fixtureDir()
        assumeTrue("未提供 fixtures.dir（gradle 会注入，直接跑 IDE 时可能没有）", dir != null)
        val files = dir!!.listFiles { f -> f.isFile && f.name.endsWith(".md") }!!.sortedBy { it.name }
        assertTrue("fixture 目录里没有 md：$dir", files.isNotEmpty())

        val failed = mutableListOf<String>()
        for (f in files) {
            val md = f.readText()
            val node = try {
                readNode(md)
            } catch (e: NodeFileException) {
                failed.add("${f.name}: 读失败 ${e.message}")
                continue
            }
            val out = try {
                writeNode(node)
            } catch (e: NodeFileException) {
                failed.add("${f.name}: 写失败 ${e.message}")
                continue
            }
            if (out != md) {
                failed.add("${f.name}: 写回与原文字节不一致（${md.length} → ${out.length} 字节）\n${firstDiff(md, out)}")
            }
        }
        assertTrue("共 ${files.size} 个 fixture，${failed.size} 个往返失败：\n" + failed.joinToString("\n\n"), failed.isEmpty())
        println("[fixture] ${files.size} 个共享 fixture 往返逐字节一致")
    }

    /* ────────────────── 防线 2：真实语料 ────────────────── */

    /**
     * 500+ 个真实节点的 `read → write` 逐字节比对。
     *
     * 判据分三档，**只有第三档算失败**：
     *  1. 逐字节一致 —— 目标；
     *  2. 只差行尾空白 —— 已知有极个别文件带行尾空格（PC 端历史上是 536/537），
     *     这不是格式分歧，写回时被规范掉是预期的；
     *  3. 其它差异 —— 真的丢了或改了内容，必须一条都没有。
     *
     * 为什么不直接要求 100% 逐字节：**已知噪声混在断言里，会让真问题淹没在假失败里**，
     * 下次看见红的第一反应就变成「又是那条」，防线就废了。分开报数，红的才可信。
     */
    @Test
    fun `真实语料全量往返`() {
        val nodesDir = corpusNodesDir()
        assumeTrue(
            "未提供 corpus.dir（真实语料往返需要显式指定节点目录），本测试跳过",
            nodesDir != null,
        )
        val files = nodesDir!!.listFiles { f -> f.isFile && f.name.endsWith(".md") }!!.sortedBy { it.name }
        assertTrue("节点目录里没有 md：$nodesDir", files.isNotEmpty())

        var exact = 0
        val trailingOnly = mutableListOf<String>()
        val broken = mutableListOf<String>()
        // 顺带验文件名净化：title 反推回来必须等于它自己的文件名。
        // 写操作靠 title 反推路径，这条只要有一点和 Rust 不一致，手机就「找不到节点文件」。
        val nameMismatch = mutableListOf<String>()
        val started = System.currentTimeMillis()

        for (f in files) {
            val md = f.readText()
            val node = try {
                readNode(md)
            } catch (e: Exception) {
                broken.add("${f.name}: 读失败 ${e.javaClass.simpleName}: ${e.message}")
                continue
            }
            val expectName = titleToFilename(node.title) + ".md"
            if (expectName != f.name) nameMismatch.add("${f.name} → 反推成 $expectName")
            val out = try {
                writeNode(node)
            } catch (e: Exception) {
                broken.add("${f.name}: 写失败 ${e.javaClass.simpleName}: ${e.message}")
                continue
            }
            when {
                out == md -> exact++
                // 只差行尾空白：把行尾空白全削掉再比
                stripTrailing(out) == stripTrailing(md) -> trailingOnly.add(f.name)
                else -> broken.add("${f.name}:\n${firstDiff(md, out)}")
            }
        }
        val elapsed = System.currentTimeMillis() - started
        println(
            "[往返] ${files.size} 个真实节点 · 逐字节一致 $exact · 仅行尾空白差异 ${trailingOnly.size} · " +
                "实质差异 ${broken.size} · 耗时 ${elapsed}ms",
        )
        if (trailingOnly.isNotEmpty()) {
            println("[往返] 仅行尾空白差异：${trailingOnly.joinToString(", ")}")
        }
        assertTrue(
            "共 ${broken.size} 个节点写回后内容变了（最多显示 5 条）：\n" +
                broken.take(5).joinToString("\n\n"),
            broken.isEmpty(),
        )
        assertTrue(
            "共 ${nameMismatch.size} 个节点的 title 反推出的文件名与实际不符（写操作会找不到文件）：\n" +
                nameMismatch.take(5).joinToString("\n"),
            nameMismatch.isEmpty(),
        )
        // 大方向上应该是绝大多数逐字节一致；这条防「三档判据把真问题全归到第 2 档」
        assertTrue(
            "逐字节一致的比例过低（$exact/${files.size}），说明写回格式与现有语料系统性不符",
            exact * 10 >= files.size * 9,
        )
    }

    /* ────────────────── 字段级：不能因为解析就丢东西 ────────────────── */

    @Test
    fun `未知status不被清空`() {
        val md = """
            ---
            title: 草案节点
            status: 草案
            srs: {due: null, interval: 0, ease: 2.5, reps: 0}
            edges:
            built:
            ---

            # 草案节点

            一句话。[^s1]

            <!-- ── 脚注区：正文不显示，点角标才展开 ── -->

            [^s1]: user · 2026-10-28T10:00 · me
        """.trimIndent() + "\n"
        val n = readNode(md)
        // 关键：不认识的 status 必须原样保留。以前折成 UNKNOWN("")，写回就把 status 清空了
        assertEquals("草案", n.status.wire)
        assertTrue(writeNode(n).contains("status: 草案"))
        assertEquals(md, writeNode(n))
    }

    @Test
    fun `陈述脚注缺kind时拒绝写`() {
        val node = CondenseNode(
            title = "坏节点",
            status = NodeStatus.CANDIDATE,
            aliases = emptyList(),
            srs = Srs(),
            srsStmt = emptyMap(),
            srsEdge = emptyMap(),
            edges = emptyList(),
            built = emptyList(),
            statements = listOf(Statement("一句话。", "s1")),
            footnotes = listOf(
                Footnote(id = "s1", kind = null, at = null, by = null, text = "边说明", citations = emptyList(), history = emptyList()),
            ),
        )
        val e = runCatching { writeNode(node) }.exceptionOrNull()
        assertTrue("应当抛 NodeFileException，实际：$e", e is NodeFileException)
        assertTrue(e!!.message!!.contains("缺失或无 kind"))
    }

    /* ────────────────── 数字格式：和 Rust 的 f64 Display 对齐 ────────────────── */

    @Test
    fun `数字格式与Rust一致`() {
        // 期望值由 `rustc` 实测得到（println!("{}", v)），不是猜的
        val cases = listOf(
            0.0 to "0",
            1.0 to "1",
            2.5 to "2.5",
            0.1 to "0.1",
            1.2 to "1.2",
            3.0 to "3",
            123456789.0 to "123456789",
            1.0 / 3.0 to "0.3333333333333333",
            1e-7 to "0.0000001",
            0.0001 to "0.0001",
            -0.0 to "-0",
        )
        for ((v, want) in cases) {
            assertEquals("fmtNum($v)", want, fmtNum(v))
        }
        // 大数：Rust 的 Display 不用指数记数法，1e300 是 1 后面 300 个零
        assertEquals("1" + "0".repeat(300), fmtNum(1e300))
    }

    @Test
    fun `需要引号的字符串会被引号包住`() {
        fun q(s: String) = flowValue(YamlValue.Str(s))
        assertEquals("普通标题", q("普通标题"))
        assertEquals("\"观测: 空间计算的输入\"", q("观测: 空间计算的输入")) // 含 ": "
        assertEquals("\"#1 优先\"", q("#1 优先")) // # 开头会被当注释
        assertEquals("\"[^e-plane]\"", q("[^e-plane]")) // 流式列表里 [ 开头要包
        assertEquals("\"2026-10-30\"", q("2026-10-30")) // 裸日期要被当 string
        assertEquals("2026-11-02T08:00", q("2026-11-02T08:00")) // 带 T 不算裸日期
        assertEquals("\"\"", q("")) // 空串必须写成 ""，不然读回来是 null
        assertEquals("\" 前后有空格 \"", q(" 前后有空格 "))
    }

    /* ────────────────── 写操作：认可 ────────────────── */

    /** 造一个临时知识库：`nodes/` 下放一个候选节点（带一条候选边）。 */
    private fun tempNodes(md: String, name: String = "测试节点.md"): File {
        val root = java.nio.file.Files.createTempDirectory("condense-write").toFile()
        val nodes = File(root, "nodes").apply { mkdirs() }
        File(nodes, name).writeText(md)
        return nodes
    }

    private fun candidateMd(status: String = "候选", edgeStatus: String = "候选") = """
        ---
        title: 测试节点
        status: $status
        srs: {due: null, interval: 0, ease: 2.5, reps: 0}
        edges:
        - {type: Base, to: 另一个节点, status: $edgeStatus, note: "[^e1]"}
        built:
        ---

        # 测试节点

        一句话。[^s1]

        <!-- ── 脚注区：正文不显示，点角标才展开 ── -->

        [^s1]: user · 2026-10-28T10:00 · me
        [^e1]: 边说明
    """.trimIndent() + "\n"

    @Test
    fun `认可候选节点_节点与边一起转正式并留备份`() {
        val nodes = tempNodes(candidateMd())
        val out = NodeWrite.approve(nodes, "测试节点")
        assertEquals("应当返回 Approved(1)", ApproveOutcome.Approved(1), out)

        val after = File(nodes, "测试节点.md").readText()
        assertTrue("status 应转正式：\n$after", after.contains("status: 正式"))
        assertTrue("边状态应一起转正式：\n$after", after.contains("status: 正式, note:"))
        // 落盘的东西必须自己读得回来（写坏文件比写错字段更糟）
        assertEquals(NodeStatus.FORMAL, readNode(after).status)
        assertEquals(NodeStatus.FORMAL.wire, readNode(after).edges[0].status)

        val backups = NodeWrite.backupDir(nodes).listFiles()
        assertEquals("应当留下 1 份备份", 1, backups?.size ?: 0)
        // 备份里必须是**改动前**的内容
        assertTrue(backups!![0].readText().contains("status: 候选"))
    }

    @Test
    fun `重复认可不写文件也不留备份`() {
        val nodes = tempNodes(candidateMd(status = "正式", edgeStatus = "正式"))
        val file = File(nodes, "测试节点.md")
        val before = file.readText()
        val mtime = file.lastModified()

        assertEquals(ApproveOutcome.AlreadyFormal, NodeWrite.approve(nodes, "测试节点"))
        assertEquals("字节必须一模一样", before, file.readText())
        assertEquals("不该动文件", mtime, file.lastModified())
        assertEquals("不该产生备份", 0, NodeWrite.backupDir(nodes).listFiles()?.size ?: 0)
    }

    @Test
    fun `已是你的时拒绝降级`() {
        val nodes = tempNodes(candidateMd(status = "你的"))
        val file = File(nodes, "测试节点.md")
        val before = file.readText()
        assertEquals(ApproveOutcome.AlreadyYours, NodeWrite.approve(nodes, "测试节点"))
        assertEquals(before, file.readText())
    }

    @Test
    fun `未知status拒绝认可且不动文件`() {
        val nodes = tempNodes(candidateMd(status = "草案"))
        val file = File(nodes, "测试节点.md")
        val before = file.readText()
        val e = runCatching { NodeWrite.approve(nodes, "测试节点") }.exceptionOrNull()
        assertTrue("应当抛 NodeFileException，实际：$e", e is NodeFileException)
        assertTrue("错误文案要带上那个未知值：${e!!.message}", e.message!!.contains("草案"))
        assertEquals("拒绝时必须一个字节都没动", before, file.readText())
    }

    /**
     * 并发认可同一个节点：只允许一次生效。
     *
     * 这是写锁存在的理由。没有锁时 4 个线程各自「读 → 改 → 写」，最后一个覆盖前面的，
     * 而**每个都返回成功**——成功提示是真的，改动是假的。手机上双击、连点两次很容易造出来。
     */
    @Test
    fun `并发认可只生效一次`() {
        val nodes = tempNodes(candidateMd())
        val okCount = java.util.concurrent.atomic.AtomicInteger(0)
        val errors = java.util.Collections.synchronizedList(mutableListOf<String>())
        val start = java.util.concurrent.CountDownLatch(1)
        val threads = (1..4).map {
            Thread {
                start.await()
                try {
                    if (NodeWrite.approve(nodes, "测试节点") is ApproveOutcome.Approved) okCount.incrementAndGet()
                } catch (e: Exception) {
                    errors.add("${e.javaClass.simpleName}: ${e.message}")
                }
            }.apply { start() }
        }
        start.countDown()
        threads.forEach { it.join() }

        assertTrue("不该有异常：$errors", errors.isEmpty())
        assertEquals("只能有一次真的改动", 1, okCount.get())
        // 胜负之外，文件必须还是合法可读的（写坏了就是 4 个线程写同一份临时文件的结果）
        val after = readNode(File(nodes, "测试节点.md").readText())
        assertEquals(NodeStatus.FORMAL, after.status)
        assertEquals(1, after.edges.size)
    }

    /* ────────────────── 文件名净化 ────────────────── */

    @Test
    fun `titleToFilename_与Rust规则一致`() {
        // 普通标题原样
        assertEquals("NRSDK 的 Raycast 交点检测", titleToFilename("NRSDK 的 Raycast 交点检测"))
        // 路径分隔符换成全角，不删除（肉眼还能看出原意）
        assertEquals("getter ／ setter", titleToFilename("getter / setter"))
        assertEquals("A： B", titleToFilename("A: B"))
        // 控制字符直接丢
        assertEquals("ab", titleToFilename("a\nb"))
        // 首尾的点会让文件变隐藏文件
        assertEquals("x", titleToFilename("..x.."))
        // Windows 保留名加下划线
        assertEquals("con_", titleToFilename("con"))
        assertEquals("COM1_", titleToFilename("COM1"))
        // 空标题有兜底，绝不返回空串（空名字拼出来是 `nodes/.md`）
        assertEquals("untitled", titleToFilename("   "))
        assertEquals("untitled", titleToFilename("..."))
        // 长标题按字节截断且不切断中文
        val long = "中".repeat(200) // 600 字节
        val cut = titleToFilename(long)
        assertTrue("截断后不能超过 240 字节，实际 ${cut.toByteArray().size}", cut.toByteArray().size <= 240)
        assertEquals("按 3 字节对齐", 240, cut.toByteArray().size)
    }

    /* ────────────────── 写操作：复习评分（条目级） ────────────────── */

    private val formalMd = candidateMd(status = "正式", edgeStatus = "正式")

    @Test
    fun `给陈述评分_调度进srs_stmt且其余分毫不动`() {
        val nodes = tempNodes(formalMd)
        val srs = NodeWrite.reviewItem(nodes, "测试节点", ReviewItem.Statement("s1"), Rating.GOOD)

        assertEquals(1.0, srs.interval, 1e-9)
        assertEquals(1.0, srs.reps, 1e-9)
        assertTrue("due 应该有值", srs.due != null)

        val after = File(nodes, "测试节点.md").readText()
        // 调度落在扁平键上（D19），且能读回来
        val back = readNode(after)
        assertEquals(srs, back.srsStmt["s1"])
        // 陈述、边、脚注一概没动
        assertEquals(1, back.statements.size)
        assertEquals(1, back.edges.size)
        assertEquals(NodeStatus.FORMAL, back.status)
        // 落盘的文件自己读得回来再写回去，逐字节一致（roundtrip 幂等）
        assertEquals(after, writeNode(back))
    }

    @Test
    fun `连续评分覆盖上一条而不是叠加`() {
        val nodes = tempNodes(formalMd)
        NodeWrite.reviewItem(nodes, "测试节点", ReviewItem.Statement("s1"), Rating.GOOD)
        val second = NodeWrite.reviewItem(nodes, "测试节点", ReviewItem.Statement("s1"), Rating.EASY)
        val back = readNode(File(nodes, "测试节点.md").readText())
        assertEquals(1, back.srsStmt.size) // 一条陈述只有一份调度
        assertEquals(second, back.srsStmt["s1"])
        assertEquals(2.0, second.reps, 1e-9)
    }

    @Test
    fun `给边说明评分_调度进srs_edge`() {
        val nodes = tempNodes(formalMd)
        NodeWrite.reviewItem(nodes, "测试节点", ReviewItem.Edge("e1"), Rating.FORGOT)
        val back = readNode(File(nodes, "测试节点.md").readText())
        assertEquals(1, back.srsEdge.size)
        assertEquals(0.0, back.srsEdge["e1"]!!.interval, 1e-9)
        assertEquals(0, back.srsStmt.size) // 边的调度不污染陈述的
    }

    @Test
    fun `幽灵id拒绝评分`() {
        val nodes = tempNodes(formalMd)
        val e = runCatching {
            NodeWrite.reviewItem(nodes, "测试节点", ReviewItem.Statement("不存在"), Rating.GOOD)
        }.exceptionOrNull()
        assertTrue(e is NodeFileException)
        assertTrue(e!!.message!!.contains("没有陈述脚注"))
        // 拒绝时文件没动
        assertEquals(formalMd, File(nodes, "测试节点.md").readText())
    }

    @Test
    fun `候选节点拒绝评分`() {
        val nodes = tempNodes(candidateMd()) // status: 候选
        val e = runCatching {
            NodeWrite.reviewItem(nodes, "测试节点", ReviewItem.Statement("s1"), Rating.GOOD)
        }.exceptionOrNull()
        assertTrue("应当抛 NodeFileException，实际：$e", e is NodeFileException)
        assertTrue(e!!.message!!.contains("候选"))
    }

    @Test
    fun `跳过_只埋卡不动排期`() {
        val nodes = tempNodes(formalMd)
        val until = NodeWrite.snoozeItem(nodes, "测试节点", ReviewItem.Statement("s1"))
        val back = readNode(File(nodes, "测试节点.md").readText())
        val srs = back.srsStmt["s1"]!!
        assertEquals(until, srs.snooze)
        // 没动调度：没评过分的条目 interval/ease/reps 保持初始值
        assertEquals(0.0, srs.interval, 1e-9)
        assertEquals(2.5, srs.ease, 1e-9)
        assertEquals(0.0, srs.reps, 1e-9)
        assertEquals(null, srs.due)
    }

    /* ────────────────── 工具 ────────────────── */

    private fun stripTrailing(s: String): String =
        s.replace("\r\n", "\n").split('\n').joinToString("\n") { it.trimEnd() }.trimEnd('\n')

    private fun firstDiff(a: String, b: String): String {
        val al = a.split('\n')
        val bl = b.split('\n')
        for (i in 0 until maxOf(al.size, bl.size)) {
            val x = al.getOrNull(i) ?: "<无>"
            val y = bl.getOrNull(i) ?: "<无>"
            if (x != y) return "  第 ${i + 1} 行\n  原文: ${x}\n  写回: ${y}"
        }
        return "  （行内容一致，差在结尾换行）"
    }
}
