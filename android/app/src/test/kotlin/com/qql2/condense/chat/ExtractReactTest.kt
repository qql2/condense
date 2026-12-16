package com.qql2.condense.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * S255：ReAct 提取会话的**本地持久化状态**。
 *
 * 不碰内核和网络：只验「规划 → 读 → 暂存 → 断点续传」这条状态机——
 * 每步都落盘、按游标续读、按标题/边语义去重、材料改了作废旧会话。
 */
class ExtractReactTest {

    private fun root(name: String): File =
        Files.createTempDirectory("extract-react-$name").toFile().also {
            File(it, "raw").mkdirs()
        }

    @Test
    fun `读原文按游标切片_暂存后落盘可续_去重生效`() {
        val root = root("resume")
        val text = (1..80).joinToString("") { "第${it}句内容。" } + "结尾"
        File(root, "raw/材料A.md").writeText(text)

        // 规划步骤写入会话
        val planOut = ExtractReact.plan(root, "材料A.md", "1. 开头\n2. 中段\n3. 结尾")
        assertTrue(planOut.contains("开头"))

        // 第一次读：从 0 开始
        val r1 = ExtractReact.read(root, "材料A.md", from = 0, limit = 300)
        assertTrue(r1.contains("本次读 0–300"))

        // 暂存：一条节点 + 一条边，readTo=200
        val nodeJson = """{"title":"概念甲","statements":[{"content":"甲说","kind":"ai_written"}]}"""
        val edgeJson = """{"from":"概念甲","to":"概念乙","type":"Base","note":"关系"}"""
        val st1 = ExtractReact.stage(
            root, "材料A.md",
            result = """{"nodes":[$nodeJson],"edges":[$edgeJson]}""",
            readTo = 300, note = "第一片",
        )
        assertTrue(st1.contains("新增 1 节点 / 1 边"))
        assertTrue(st1.contains("游标 300/${text.length}"))

        // 断点续传：会话文件在盘上，status 能看到游标/计划/暂存
        val status = ExtractReact.status(root, "材料A.md")
        assertTrue(status.contains("游标 300"))
        assertTrue(status.contains("1 节点 / 1 边"))
        assertTrue(status.contains("开头"))

        // 第二次读默认从游标开始（不重头读）
        val r2 = ExtractReact.read(root, "材料A.md", from = null, limit = 12_000)
        assertTrue(r2.contains("本次读 300–${text.length}"))
        assertTrue(r2.contains("去重名单：概念甲，概念乙") || r2.contains("概念甲"))

        // 重复提交同一节点 → 按 title 去重，不重复计入
        val st2 = ExtractReact.stage(
            root, "材料A.md",
            result = """{"nodes":[$nodeJson],"edges":[$edgeJson]}""",
            readTo = text.length,
        )
        assertTrue(st2.contains("新增 0 节点 / 0 边"))
        assertTrue(st2.contains("累计 1 节点 / 1 边"))
        assertTrue(st2.contains("原文已读完"))

        // 会话状态应为 ready（可提交）
        assertTrue(ExtractReact.status(root, "材料A.md").contains("状态 ready"))
        assertFalse(ExtractReact.status(root, "材料A.md").contains("还有"))
        // 记录里落过每一步
        val saved = ExtractReactStore.load(root, "材料A.md")!!
        assertEquals("材料A.md", saved.material)
        assertEquals(3, saved.plan.size)
        assertEquals(text.length, saved.cursor)
        assertTrue(saved.log.size >= 3)

        // 游标不回退：再交一片旧的 readTo 不动
        ExtractReact.stage(root, "材料A.md", """{"nodes":[],"edges":[]}""", readTo = 10)
        assertEquals(text.length, ExtractReactStore.load(root, "材料A.md")!!.cursor)
    }

    @Test
    fun `材料改过旧会话作废_坏结果不推进游标`() {
        val root = root("hash")
        val f = File(root, "raw/材料B.md")
        f.writeText("第一版内容")
        ExtractReact.stage(
            root, "材料B.md",
            result = """{"nodes":[{"title":"旧概念","statements":[{"content":"旧","kind":"ai_written"}]}],"edges":[]}""",
            readTo = 5,
        )
        assertTrue(ExtractReact.status(root, "材料B.md").contains("1 节点"))

        // 材料内容变了 → 旧会话作废
        f.writeText("第二版完全不同内容")
        val st = ExtractReact.status(root, "材料B.md")
        assertTrue(st.contains("0 节点"))
        assertTrue(st.contains("游标 0"))

        // 解析不出节点/边的 result 不能推进游标
        val bad = ExtractReact.stage(root, "材料B.md", "这不是 JSON", readTo = 4)
        assertTrue(bad.contains("没捞出完整节点"))
        assertEquals(0, ExtractReactStore.load(root, "材料B.md")!!.cursor)

        // 不存在的材料 / 路径穿越 都被挡
        assertTrue(ExtractReact.read(root, "没有这篇.md", null, null).contains("没有材料"))
        assertTrue(ExtractReact.read(root, "../goals.json", null, null).contains("没有材料"))
    }

    @Test
    fun `真机同款简写_字符串陈述与source别名_暂存前归一成内核格式`() {
        // S255 真机 2026-12-16：模型写 statements:["句子",…]（字符串数组）而内核要对象数组，
        // 原样落盘时 0 节点、14 条格式不对。暂存前必须归一：字符串→{kind,content}，别名边→from/to/type。
        val root = root("normalize")
        val text = "睡眠与记忆巩固。慢波睡眠帮助陈述性记忆。"
        File(root, "raw/材料C.md").writeText(text)
        val result = """{"nodes":[
            {"title":"慢波睡眠","statements":["慢波睡眠帮助陈述性记忆。","深度睡眠期海马重放白天序列。"]},
            {"title":"睡眠纺锤波","statements":[{"text":"纺锤波与陈述性记忆相关。","kind":"ai_inferred","citations":["无对象引文"]}]}
        ],"edges":[
            {"source":"睡眠纺锤波","target":"慢波睡眠","relation":"mention","note":"机制相关"}
        ]}"""
        val out = ExtractReact.stage(root, "材料C.md", result, readTo = text.length)
        assertTrue(out.contains("新增 2 节点 / 1 边"))
        val s = ExtractReactStore.load(root, "材料C.md")!!
        assertTrue("字符串陈述要转成含 content 的对象（实际：${s.nodes}）", s.nodes[0].contains("\"content\""))
        assertTrue("text 字段也要补成 content（实际：${s.nodes[1]}）", s.nodes[1].contains("纺锤波与陈述性记忆相关"))
        assertFalse("非法引文要丢掉", s.nodes[1].contains("无对象引文"))
        assertTrue("边要归一为 from/to/type（实际：${s.edges}）", s.edges[0].contains("\"from\"") && s.edges[0].contains("\"to\""))
        assertTrue("边类型大小写对齐内核枚举（实际：${s.edges}）", s.edges[0].contains("Mention"))
        // 合成后的 content 应是内核可读的：nodes[].statements[].content
        val content = PartialJson.assemble(s.nodes, s.edges)
        assertTrue(content.contains("\"statements\":[{\"kind\":\"ai_written\",\"content\":\"慢波睡眠帮助陈述性记忆。\"}"))
    }
}
