package com.qql2.condense.ui

import com.qql2.condense.chat.ChatDelta
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S197：目标 AI 的「看得见在跑」。
 *
 * 两件事分开测，因为坏的方式不同：
 * 1. [ChatStream] 的缓冲语义——目标面板复用它，但用的是**另一种节奏**（每批一次请求、
 *    失败再发一次）。对话那边踩过的「节流吃掉最后一帧」「重连出现两遍前缀」在这里会
 *    以「每批都复现」的形式出现，所以单独钉一遍。
 * 2. 接线契约——S248 之后目标面板不再自己发 AI 请求（起草搬去 `goal.create`）。
 *    这条只能扫源码：Composable 跑不进 JVM 单测，而「面板又长出第二条 AI 链路」
 *    的症状（两套入口口径不一致）在单测里没有可断言的返回值。
 */
class GoalAiStreamTest {

    private fun think(s: String, chars: Int, attempt: Int = 0) =
        ChatDelta(ChatDelta.Kind.THINK, s, thinkingChars = chars, attempt = attempt)

    /**
     * 正文帧。**必须能带 thinkingChars**——真实流里 [ChatApi] 给每一帧都塞了两个累计值，
     * 而快照上的「思考 N 字 / 输出 M 字」取的是**最后一帧**的累计，不是缓冲长度。
     */
    private fun text(s: String, chars: Int, attempt: Int = 0, thinking: Int = 0) =
        ChatDelta(
            ChatDelta.Kind.TEXT, s,
            textChars = chars, thinkingChars = thinking, attempt = attempt,
        )

    // ── 1) ChatStream 的节奏 ─────────────────────────────────────────────

    @Test
    fun `节流窗口内的帧只进缓冲不上屏_过了窗口立刻推`() {
        val st = ChatStream()
        assertNotNull("第一帧要立刻上屏", st.onDelta(think("想", 1), nowMs = 1_000))
        assertNull("100ms 后的帧要被节流", st.onDelta(think("到一半", 4), nowMs = 1_100))
        val pushed = st.onDelta(text("答案", 2, thinking = 4), nowMs = 1_700)
        assertNotNull("过了 600ms 必须推", pushed)
        // 被节流的那两帧没有丢：思考缓冲与正文缓冲各攒各的
        assertEquals("想到一半", pushed!!.thinking)
        assertEquals("答案", pushed.text)
        assertEquals("思考 4 字的累计值要透传", 4, pushed.thinkingChars)
    }

    @Test
    fun `模型重连（attempt 变了）要立刻交空快照_让 UI 清屏`() {
        val st = ChatStream()
        st.onDelta(text("前半段", 3), nowMs = 0)
        val snap = st.onDelta(text("前半段", 3, attempt = 1), nowMs = 10)
        assertEquals("重连后必须从空开始，否则屏幕上两遍前缀", "", snap!!.text)
    }

    @Test
    fun `调用方自己再发一次前先 reset_就不会叠字`() {
        // 这是 GoalsSheet 的失败重试路径：新一次 post 的 attempt 从 0 重来，
        // 与 ChatStream 的 lastAttempt 相等 —— **attempt 变化清屏在这里不生效**，
        // 唯一的办法是调用方手动 reset。这条钉住 reset 确实清干净了。
        val st = ChatStream()
        st.onDelta(think("上一遍的思考", 6), nowMs = 0)
        st.reset()
        // reset 把 lastPush 也归零，所以这里要跨过一个节流窗口才会推
        val snap = st.onDelta(think("这一遍", 3), nowMs = 1_000)
        assertEquals("reset 之后只应有这一遍的字", "这一遍", snap!!.thinking)
    }

    @Test
    fun `flush 补上被节流吃掉的最后一帧`() {
        val st = ChatStream()
        st.onDelta(text("开头", 2), nowMs = 1_000)
        st.onDelta(text("结尾", 4), nowMs = 1_100) // 被节流
        val final = st.flush()
        assertEquals("开头结尾", final.text)
        assertEquals(4, final.textChars)
    }

    // ── 2) 接线契约 ─────────────────────────────────────────────────────

    @Test
    fun `目标面板不再自己发 AI 请求_起草搬到 Agent 的 goal_create`() {
        // S248：面板里那套「让 AI 挑节点」（起草 / 补齐 / 细粒度 / 断点续跑）整块删了，
        // 起草改成对话工具 `goal.create`。这条钉住两件事：
        //   1. 面板不许再长出第二条 AI 链路（两套入口 = 两套口径）；
        //   2. 工具与执行层确实存在（否则「面板删了、AI 里也没有」= 功能消失）。
        val panel = readSource("com/qql2/condense/ui/GoalsSheet.kt")
        assertEquals(
            "面板只做配置，不该再有 chat 调用（S248）",
            0,
            Regex("""\.chat\(""").findAll(panel).count(),
        )
        assertTrue(
            "面板不该再引用 goalStream（S248 起草搬走了）",
            !panel.contains("goalStream"),
        )
        val tools = readSource("com/qql2/condense/chat/AgentTools.kt")
        assertTrue("起草要由 goal.create 提案（S248）", tools.contains("\"goal.create\""))
        val ops = readSource("com/qql2/condense/chat/AgentOps.kt")
        assertTrue("执行层要真建目标（S248）", ops.contains("GOAL_CREATE"))
    }

    @Test
    fun `ChatApi_chat 的默认档是流式`() {
        // 「新写的调用点忘了传 stream」目前只能靠默认值兜住（Kotlin 默认参数不在签名里，
        // 反射读不到）。这里扫源码，断言那个默认值没有被改回 false。
        val src = readSource("com/qql2/condense/chat/ChatApi.kt")
        assertTrue(
            "chat 的 stream 默认值必须是 true（S197）——否则下一个新调用点又会变成黑盒",
            src.contains("stream: Boolean = true"),
        )
    }

    /**
     * 读主源码。Gradle 跑单测时工作目录是 `android/app`，但 IDE 里可能是仓库根，
     * 两个都试；都找不到就**红**——静默跳过等于这条契约不存在。
     */
    private fun readSource(rel: String): String {
        val roots = listOf(
            "src/main/kotlin",
            "app/src/main/kotlin",
            "android/app/src/main/kotlin",
        )
        val f = roots.map { File(it, rel) }.firstOrNull { it.isFile }
        assertTrue(
            "找不到主源码 $rel（试过 ${roots.joinToString()}；cwd=${File(".").absolutePath}）",
            f != null,
        )
        return f!!.readText()
    }
}
