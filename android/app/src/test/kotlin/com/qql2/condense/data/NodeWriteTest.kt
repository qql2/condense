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
        val started = System.currentTimeMillis()

        for (f in files) {
            val md = f.readText()
            val out = try {
                writeNode(readNode(md))
            } catch (e: Exception) {
                broken.add("${f.name}: ${e.javaClass.simpleName}: ${e.message}")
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
