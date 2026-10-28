package com.qql2.condense.data

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * 两份实现对账：Kotlin 解析 `nodes/` 下的 md，结果必须与 Rust 导出（`graph.json`）逐字段相等。
 *
 * 这是「双份实现不打架」三道防线里的第 1+3 道（共享 fixture / 端到端对账）。
 * 单元测试只能证明「我按我以为的规则实现了」，这个测试证明「两份实现产出同一份数据」。
 *
 * 为什么要跑全量 537 个文件而不是挑几个样例：格式的坑都在长尾里
 * ——多行引文、历史树、块式 edges、缩进不足的续行，每个都只在个别文件里出现。
 * 样例挑得再用心，也挑不出「没见过的形状」。
 *
 * 语料目录用系统属性传入（不把 500+ 个 md 塞进 git）：
 *   ./gradlew :app:testDebugUnitTest -Pcorpus.dir=/Users/.../data/repos/xreal-dev
 * 没传就跳过（JUnit 记为 skipped，不是 passed——不能假装测过）。
 */
class CorpusContractTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun corpusRoot(): File? {
        val p = System.getProperty("corpus.dir") ?: System.getenv("CONDENSE_CORPUS") ?: return null
        val f = File(p)
        return if (f.isDirectory) f else null
    }

    @Test
    fun `全部真实节点与 Rust 导出逐字段一致`() {
        val root = corpusRoot()
        assumeTrue(
            "未提供 corpus.dir（真实语料对账需要显式指定节点目录），本测试跳过",
            root != null,
        )
        val nodesDir = if (File(root, "nodes").isDirectory) File(root, "nodes") else root!!
        val graphFile = File(nodesDir.parentFile, "graph.json")
        assertTrue("找不到 graph.json：$graphFile", graphFile.isFile)

        // 1) Kotlin 侧全量解析，失败的一个都不能有
        val files = nodesDir.listFiles { f -> f.isFile && f.name.endsWith(".md") }!!.sortedBy { it.name }
        assertTrue("节点目录里没有 md：$nodesDir", files.isNotEmpty())
        val errors = mutableListOf<String>()
        val parsed = LinkedHashMap<String, CondenseNode>()
        val started = System.currentTimeMillis()
        for (f in files) {
            try {
                val n = readNode(f.readText())
                parsed[n.title] = n
            } catch (e: NodeFileException) {
                errors.add("${f.name}: ${e.message}")
            }
        }
        val elapsed = System.currentTimeMillis() - started
        println("[对账] Kotlin 解析 ${files.size} 个文件，成功 ${parsed.size}，失败 ${errors.size}，耗时 ${elapsed}ms")
        assertTrue("有文件解析失败（Rust 能读，Kotlin 读不了 = 两份实现分歧）：\n" +
            errors.take(10).joinToString("\n"), errors.isEmpty())

        // 2) 与 Rust 导出逐字段比
        val graph = json.parseToJsonElement(graphFile.readText()).jsonObject
        val rustNodes = graph["nodes"]!!.jsonArray
        assertEquals("节点数不一致", rustNodes.size, parsed.size)

        val mismatches = mutableListOf<String>()
        fun mismatch(title: String, field: String, kotlin: Any?, rust: Any?) {
            if (mismatches.size < 20) mismatches.add("[$title] $field\n  kotlin=$kotlin\n  rust  =$rust")
        }

        for (rn in rustNodes) {
            val o = rn.jsonObject
            val title = o.str("title")
            val kn = parsed[title] ?: run { mismatch(title, "节点存在性", "缺失", "存在"); null } ?: continue

            if (kn.status.wire != o.str("status")) mismatch(title, "status", kn.status.wire, o.str("status"))

            // 陈述：顺序 + 文本 + 脚注 id
            val rustStmts = o["statements"]!!.jsonArray
            if (kn.statements.size != rustStmts.size) {
                mismatch(title, "陈述数", kn.statements.size, rustStmts.size)
            } else {
                for (i in kn.statements.indices) {
                    val rs = rustStmts[i].jsonObject
                    if (kn.statements[i].text != rs.str("text") || kn.statements[i].footnoteId != rs.str("footnote_id")) {
                        mismatch(title, "陈述[$i]", kn.statements[i], rs.str("text") + " / " + rs.str("footnote_id"))
                    }
                }
            }

            // 边：类型/目标/状态，顺序敏感（md 里的顺序就是权威）
            val rustEdges = o["edges"]!!.jsonArray
            if (kn.edges.size != rustEdges.size) {
                mismatch(title, "边数", kn.edges.size, rustEdges.size)
            } else {
                for (i in kn.edges.indices) {
                    val re = rustEdges[i].jsonObject
                    val k = "${kn.edges[i].type}→${kn.edges[i].to}:${kn.edges[i].status}"
                    val r = "${re.str("type")}→${re.str("to")}:${re.str("status")}"
                    if (k != r) mismatch(title, "边[$i]", k, r)
                }
            }

            // 脚注：id/kind/at/by/text/引文（引文逐字，跨行换行必须一致）
            val rustFn = o["footnotes"]!!.jsonArray
            if (kn.footnotes.size != rustFn.size) {
                mismatch(title, "脚注数", kn.footnotes.size, rustFn.size)
            }
            val kById = kn.footnotes.associateBy { it.id }
            for (rf in rustFn) {
                val fo = rf.jsonObject
                val id = fo.str("id")
                val kf = kById[id] ?: run { mismatch(title, "脚注存在性", "缺 $id", "存在"); null } ?: continue
                if (kf.kind?.wire != fo.strOrNull("kind")) mismatch(title, "脚注[$id].kind", kf.kind?.wire, fo.strOrNull("kind"))
                if (kf.at != fo.strOrNull("at")) mismatch(title, "脚注[$id].at", kf.at, fo.strOrNull("at"))
                if (kf.by != fo.strOrNull("by")) mismatch(title, "脚注[$id].by", kf.by, fo.strOrNull("by"))
                if (kf.text != fo.strOrNull("text")) mismatch(title, "脚注[$id].text", kf.text, fo.strOrNull("text"))

                val rc = fo["citations"]?.jsonArray ?: JsonArray(emptyList())
                if (kf.citations.size != rc.size) {
                    mismatch(title, "脚注[$id].引文数", kf.citations.size, rc.size)
                } else {
                    for (i in kf.citations.indices) {
                        val c = rc[i].jsonObject
                        // 逐字比：file:line «quote»。quote 为空时 Rust 侧不写该字段，
                        // 所以 null 与空串按等价处理（这里统一成空串再比）。
                        val kq = "${kf.citations[i].file}:${kf.citations[i].line} «${kf.citations[i].quote}»"
                        val rq = "${c.str("file")}:${c.str("line")} «${c.strOrNull("quote").orEmpty()}»"
                        if (kq != rq) mismatch(title, "脚注[$id].引文[$i]", kq, rq)
                    }
                }
            }

            // 构建历史（按 at 序列比）
            val rustBuilt = o["built"]!!.jsonArray
            if (kn.built.size != rustBuilt.size) {
                mismatch(title, "built 数", kn.built.size, rustBuilt.size)
            } else {
                for (i in kn.built.indices) {
                    val rb = rustBuilt[i].jsonObject
                    val k = "${kn.built[i].by}/${kn.built[i].at}/${kn.built[i].via}"
                    val r = "${rb.str("by")}/${rb.str("at")}/${rb.str("via")}"
                    if (k != r) mismatch(title, "built[$i]", k, r)
                }
            }
        }

        assertTrue(
            "共 ${mismatches.size} 处与 Rust 导出不一致（最多显示 20 条）：\n" + mismatches.joinToString("\n\n"),
            mismatches.isEmpty(),
        )

        // 汇总数字用来自我证明「真的全量跑了」，不是只跑了一个文件也绿
        val totalStatements = parsed.values.sumOf { it.statements.size }
        println("[对账] 节点 ${parsed.size} · 陈述 $totalStatements · 与 graph.json 完全一致")
    }

    private fun JsonObject.str(key: String): String = this[key]!!.jsonPrimitive.content
    private fun JsonObject.strOrNull(key: String): String? =
        this[key]?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.jsonPrimitive?.content
}
