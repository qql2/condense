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
 * 2. 接线本身——`GoalsSheet` 里每一处 `chat` 都必须把 `onDelta` 接到同一条流上。
 *    这只能扫源码：Composable 跑不进 JVM 单测，而漏接的症状（用户看到一个不动的
 *    「正在挑…」）在单元测试里没有任何可断言的返回值。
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
    fun `GoalsSheet 里每一处 chat 都把流接到同一条 goalStream`() {
        val src = readSource("com/qql2/condense/ui/GoalsSheet.kt")
        val calls = Regex("""\.chat\(""").findAll(src).count()
        val wired = Regex("""onDelta = goalStream::onDelta""").findAll(src).count()
        assertTrue("GoalsSheet 里至少要有一处 chat（否则这个测试在测空气）", calls >= 1)
        assertEquals(
            "每一处 chat 都必须接 onDelta（S197）：$calls 处调用 / $wired 处接线",
            calls,
            wired,
        )
        assertTrue(
            "目标 AI 不许关掉流式——用户要的就是看见它在跑",
            !src.contains("stream = false"),
        )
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
