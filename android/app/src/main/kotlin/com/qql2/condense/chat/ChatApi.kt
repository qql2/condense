package com.qql2.condense.chat

import com.qql2.condense.data.Diagnostics
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** 一条对话消息。role ∈ user / assistant。 */
data class ChatMsg(val role: String, val text: String)

/**
 * 流式增量的一帧（S140）。
 *
 * 为什么分 [Kind]：思考（reasoning_content）与正文（content）是两条独立的数据流，
 * 混成一根「已收 N 字」就把「模型在想什么」和「模型在写什么」都抹掉了。
 * [attempt] 是第几次连接尝试：`post()` 重连时模型会从头重发，UI 见到它变化就要清空
 * 缓冲，否则屏幕上会出现两遍同样的字。
 */
data class ChatDelta(
    val kind: Kind,
    val chunk: String,
    /** 到这一帧为止累计的正文字数。 */
    val textChars: Int = 0,
    /** 到这一帧为止累计的思考字数。 */
    val thinkingChars: Int = 0,
    val attempt: Int = 0,
) {
    enum class Kind { THINK, TEXT }
}

/** 一帧 SSE 里拆出来的增量：正文与思考互不串台。 */
internal data class ChatFrame(val text: String = "", val thinking: String = "")

sealed interface ChatResult {
    /**
     * [inTokens] / [outTokens] 来自网关的 `usage` 字段（S34）。
     *
     * 有些兼容层不回 usage，那就都是 0——**不知道就说不知道**，
     * 不要按字数估一个看起来很像的数字，那个数字会被拿去算钱。
     */
    data class Ok(
        val reply: String,
        val inTokens: Int = 0,
        val outTokens: Int = 0,
        /**
         * 回复被 `max_tokens` 掐断了（S92）。`finish_reason == "length"`。
         *
         * 为什么要露出来：命名只给 32 token 时，思考过程把预算吃光、正文为空，
         * 而旧代码把"只有思考"包装成 Ok 并把哨兵串塞进 reply ——
         * 调用方拿到的是一句"（模型只返回了思考过程…）"，然后把它当文件名存了。
         */
        val truncated: Boolean = false,
        val finishReason: String? = null,
    ) : ChatResult

    /**
     * [retryable] 由 [ChatApi] 内部判断：**网络层断了**才算可重试，请求本身有问题（4xx）不算，
     * 重发只会再错一次还多扣一次钱。默认 false，老调用点不用改。
     *
     * [partial] 失败之前**已经收到的正文**（S161）。断流时这部分是真金白银买来的，
     * 扔掉重发等于再花一遍。它只在流式模式下非空。
     *
     * 为什么不给默认值强塞一个空串：空串和「没收到」是两回事，
     * 调用方要靠它判断「值不值得续」。
     *
     * [byUserStop] 是**用户点「停止」**叫停的（不是失败、不是超时）。
     * 有了它，提取那一层才能把「用户喊停」和「网络断了」分开：
     * 前者要把已收到的存进断点、告诉用户「下次接着来」，后者要续跑。
     * 光看 reason 里的字不够——那句文案以后会改。
     */
    data class Fail(
        val reason: String,
        val retryable: Boolean = false,
        val partial: String? = null,
        val byUserStop: Boolean = false,
        /**
         * 失败之前**收到了多少帧**（S164），不论这些帧是思考还是正文。
         *
         * 为什么要跟 [partial] 分开：`partial` 只装正文，而真机上被系统掐断的那一刻
         * 往往整段都是思考——帧收了一堆、正文一个字没有。旧逻辑只看 `partial`，
         * 于是判定「什么都没收到」，把整个 body 从零再发一遍：已经付过钱的思考全扔，
         * 而且后台再发一次还是同样被掐（实测一炉 4 次请求、全部 0 字）。
         *
         * 「收到过帧」= 这条连接已经跑起来过，断的是连接本身。
         * 这种情况**不该由传输层偷偷重发**，交给上层决定「等回前台再续」。
         */
        val receivedFrames: Int = 0,
    ) : ChatResult
}

/**
 * 直连模型网关（OpenAI 兼容）。
 *
 * **为什么不是打 PC 的 `/api/chat`**：用户明确要求「手机要能独立使用，不依赖外部服务器」。
 * 打 PC 意味着电脑一关机手机就废，而且出门在外根本用不了。
 * 所以手机上自己带 key、自己发请求——只依赖模型服务本身（那是它本来就需要的）。
 *
 * 为什么用 `HttpURLConnection` 而不是 OkHttp / Ktor：
 * 只需要一个 POST + 读一段 JSON，OkHttp 是 ~1MB 依赖 + 一条维护线；
 * 项目一路是「能不引就不引」的路线（MiniMd、YamlMini 都是手写的）。
 *
 * 为什么手写请求体、却用 kotlinx 解析响应：
 * 请求体形状固定（model/messages/temperature/max_tokens），手写 + 一个 escape 就够；
 * 响应是**外部输入**，要容错（缺字段、多字段、错误结构），用 JSON 库更稳。
 */
class ChatApi(
    private val endpoint: String,
    private val apiKey: String,
    private val model: String,
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 180_000,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /**
     * @param thinking 是否允许模型输出思考过程。`null` = 不表态（旧调用点行为完全不变）；
     *   `false` 显式发 `thinking:{"type":"disabled"}`。Agent 在"模型整轮只输出了思考、
     *   正文一个字没有"时用它重试一次——那种回复对工具循环等于死信。
     */
    fun chat(
        system: String,
        history: List<ChatMsg>,
        user: String,
        thinking: Boolean? = null,
        /**
         * S140：流式**只改读取方式**。整段收齐后照样返回完整的 [ChatResult]，
         * 所以 Agent 的 ReAct 判据、工具协议解析都不用碰（半截 ```condense 围栏
         * 绝不能拿去 parse）。
         *
         * **默认 true（S197）**：用户明确要求「所有与大模型请求相关的地方都要像 Agent 对话 /
         * 材料提取那样，把流式返回摊给用户看」。默认给流式，让「新写的调用点忘了传 stream」
         * 这件事在类型层面不可能发生——与 max_tokens 拉满、[complete] 默认开思考是同一条
         * 纪律：**不靠调用点自觉**。
         *
         * 真要非流式（例如只等一行标题的短请求），显式写 `false` 并在调用点说明理由；
         * 不要靠「不传」来表达非流式，那和「忘了传」长得一模一样。
         */
        stream: Boolean = true,
        onDelta: ((ChatDelta) -> Unit)? = null,
    ): ChatResult {
        if (apiKey.isBlank()) return ChatResult.Fail("还没有填 API Key")
        if (endpoint.isBlank()) return ChatResult.Fail("还没有填接口地址")

        // S139：以前 diag.log 只有 body 长度，出「模型说没收到引用块」这类问题根本无从查起。
        // 记本轮 user 的结构标记 + 截断正文：一眼能看出引用块在第几轮从 messages 里消失。
        // 只留前 200 字、换行压平：够定位，又不把整篇知识库写进日志。
        Diagnostics.append(
            "chat user ${user.length}字 history=${history.size}条 " +
                "引用块=${if (QuoteText.HEADER in user) "本轮" else if (history.any { QuoteText.HEADER in it.text }) "在history" else "无"} " +
                "消息块=${if (QuoteText.MSG_HEADER in user) "本轮" else "无"} " +
                "工具结果=${if ("[工具结果 " in user) "是" else "否"} " +
                "| ${user.replace('\n', '⏎').take(200)}"
        )

        val body = buildString {
            append("{\"model\":").append(quote(model))
            append(",\"messages\":[")
            append("{\"role\":\"system\",\"content\":").append(quote(system)).append('}')
            for (m in history) {
                append(",{\"role\":").append(quote(m.role))
                append(",\"content\":").append(quote(m.text)).append('}')
            }
            append(",{\"role\":\"user\",\"content\":").append(quote(user)).append('}')
            append("],\"temperature\":0.3,\"max_tokens\":").append(MAX_OUTPUT_TOKENS)
            if (stream) append(",\"stream\":true")
            if (thinking != null) {
                append(",\"thinking\":{\"type\":\"").append(if (thinking) "enabled" else "disabled").append("\"}")
            }
            append("}")
        }

        return post(body, readTimeoutMs, stream, onDelta, think = thinking)
    }

    /**
     * 一次性补全（提取用，S10-6）：只要 system + user，token 预算与超时都比对话大得多。
     *
     * 为什么不给 [chat] 加参数：提取和对话是两条预算完全不同的路——对话 180s
     * 就够，提取要 900s（单篇 15~20 个节点的 JSON）；超时按用途配。
     * **但 max_tokens 不按用途切**：思考也计进这个配额，任何一条路都可能被长输入
     * 吃穿（2026-12-08 修的就是这条）。两处统一用 [MAX_OUTPUT_TOKENS] 拉满。
     */
    fun complete(
        system: String,
        user: String,
        maxTokens: Int = MAX_OUTPUT_TOKENS,
        timeoutMs: Int = 900_000,
        /**
         * 流式（S63）。**提取默认开**。
         *
         * 非流式的死法：请求发出去之后一个字都不回来，要等到整段 JSON 生成完。
         * 真机上实测 994 秒后 `SocketException: Software caused connection abort` ——
         * 中间 16 分钟这条 TCP 上没有任何字节，NAT / 运营商 / 系统省电 任何一环都能
         * 把它当空闲连接回收。
         *
         * 流式之后每几十毫秒就有 `data:` 帧流过，连接不会被判空闲；顺带让用户真的
         * 看见模型在写什么，而不是盯着一个转圈的进度条。
         */
        stream: Boolean = false,
        /** 流式回调：一帧正文或思考。UI 拿它显示思考链路与输出文本（S140）。 */
        onDelta: ((ChatDelta) -> Unit)? = null,
        /**
         * 是否允许模型输出思考过程（S92）。`false` 时显式发 `"thinking":{"type":"disabled"}`。
         *
         * **默认 true（2026-12-02 用户要求「写死开，开到最大级」）**：`complete`
         * 只有两个调用方——提取（要思考）和起名（显式传 false）。默认就给 enabled，
         * 让「提取忘了开思考」这件事在类型层面不可能发生，而不是靠调用点自觉。
         *
         * 为什么 enabled 就是最大级：本网关只认 `type`，`budget_tokens` /
         * `reasoning_effort` 实测被忽略（findings 30 复测：32768 → 3628 tokens，
         * 比基线还低，纯噪声）。所以这里不提供中间档——那是个转起来有手感、
         * 背后什么都没变的假旋钮。
         *
         * 传 null = 不表态（只在「想验证网关默认值」时明确用）。
         */
        thinking: Boolean? = true,
        /**
         * 断流后**不要**在这里从零重发（S161）。
         *
         * true = 收到了一部分就立刻把失败交出去，让调用方拿 [ChatResult.Fail.partial]
         * 去续跑（提取走断点续传）。
         *
         * false（默认）= 老行为：换条连接从头再试一次。对话 / Agent 这条路是对的——
         * 半截的工具调用协议没法续，只能重来。
         */
        stopOnPartial: Boolean = false,
    ): ChatResult {
        if (apiKey.isBlank()) return ChatResult.Fail("还没有填 API Key")
        if (endpoint.isBlank()) return ChatResult.Fail("还没有填接口地址")
        val body = buildString {
            append("{\"model\":").append(quote(model))
            append(",\"messages\":[")
            append("{\"role\":\"system\",\"content\":").append(quote(system)).append('}')
            append(",{\"role\":\"user\",\"content\":").append(quote(user)).append('}')
            append("],\"temperature\":0.2,\"max_tokens\":").append(maxTokens)
            if (stream) append(",\"stream\":true")
            if (thinking != null) {
                append(",\"thinking\":{\"type\":\"").append(if (thinking) "enabled" else "disabled")
                    .append("\"}")
            }
            append('}')
        }
        return post(body, timeoutMs, stream, onDelta, stopOnPartial, think = thinking)
    }

    /** 网络层失败最多再试 1 次（见 [post]）。 */
    private val maxRetry = 1

    /**
     * **一帧都没收到**的失败，多给几次机会（S211）。
     *
     * 真机台账（主力机 diag.log，31 次失败 / 15 次成功）里，失败几乎全是
     * `SSLProtocolException: BAD_RECORD_MAC`，而且都在 0.5–2.1 秒内就断——
     * 那是**连接没建起来**，不是模型慢。这类失败每次只花不到 1 秒，
     * 多试两次的代价远小于「整篇归零」：实测 1 次重试后仍失败的概率约 45%，
     * 两次连续失败就撞上「只跑完 0/7 段」。
     *
     * 只在 [ChatResult.Fail.receivedFrames] == 0 时生效：收到过帧说明连接跑起来过，
     * 再发一遍等于重复购买同一段失败（S164 的判据），不给额外预算。
     */
    private val maxFastRetry = 3
    private val retryBackoffMs = 1_500L

    /**
     * 当前在飞的连接（S53）。
     *
     * 为什么需要它：**协程取消中断不了阻塞的 socket read**。
     * 用户点了「停止」只是把 Coroutine 标成 cancelled，底层 HTTP 线程还在读，
     * 实测能挂到 5055 秒（84 分钟）才抛超时——用户看到的就是「一直在跑」。
     * 只有从另一个线程 `disconnect()` 才能真正把阻塞的读打醒。
     */
    @Volatile
    private var active: HttpURLConnection? = null

    /**
     * 取消的两种来源（S64）。**必须分开**：用户点停止是「你自己不要了」，
     * 看门狗超时是「对端一直没响应，我们替你放弃」。两者都报「已取消」，
     * 用户就会以为是自己点了什么——真机上他盯着屏幕等了 10 分钟，看到「已取消」很自然
     * 会以为 App 自己放弃了，而不是「网关一个字都没回」。
     */
    /**
     * 主动取消的原因。
     *
     * 三种要分开，因为**处置**不同：
     * - [USER]：用户点「停止」——已收到的存进断点，下次提取接着来；
     * - [ABORT]：切库等外部硬中断——那一炉读的是旧库的料，断点不能带过去，要清掉；
     * - [TIMEOUT]：看门狗超时——也是硬中断，处置同 ABORT。
     */
    enum class CancelReason { USER, ABORT, TIMEOUT }

    /** 是否被主动取消（用户点停止 / 硬超时看门狗）。取消后不再重试。 */
    @Volatile
    private var cancelled = false

    @Volatile
    private var cancelReason: CancelReason? = null

    /**
     * 主动中断当前请求。可以从任意线程调：`disconnect()` 会关掉 socket，
     * 阻塞中的 `read()` 立即抛异常，请求当场结束。
     */
    fun cancel(reason: CancelReason = CancelReason.USER) {
        if (cancelled) return
        cancelled = true
        cancelReason = reason
        runCatching { Diagnostics.append("chat 被主动取消（用户停止 / 硬超时）") }
        runCatching { active?.disconnect() }
    }

    /**
     * 断了之后该不该「换条连接把整个 body 再发一遍」（S164）。
     *
     * 三条判据按代价从大到小排：
     * 1. **提取这条路**（[stopOnPartial]）只要收到过帧，就不再重发。
     *    真机现场是「672 帧 / 0 字」——整段都在思考，正文一个字没写。
     *    已经付过钱的思考扔了、重发一遍，结果还是同一个位置被掐（实测一炉 4 次全空）。
     * 2. 收到过正文（[Fail.partial] 非空）也不能重发——那是 S161 的断点续跑。
     * 3. 一个字都没收到（连不上 / 发不出去）：重发有意义，交给 [maxRetry] 那次重试。
     *
     * 对话 / Agent 不受影响（[stopOnPartial]=false）：它们没有断点续跑，
     * 半截的工具调用协议本来也只能重来。
     */
    /**
     * 下一次尝试前睡多久。
     *
     * 两档退避的理由来自真机时间线：`BAD_RECORD_MAC` **不是独立随机事件，是成串来的**。
     * 23:40:13 → 23:40:19 四连败，23:42:40 → 23:42:46 又是四连败，每串持续 6 秒以上。
     * 按 1.5/3/6 退避，四次尝试全部落在串里，等于白试——所以 TLS 类失败要退得更慢：
     * 4s / 8s / 12s，让下一次尝试落到串外。普通网络错误仍用 1.5/3/6，别让用户白等。
     */
    internal fun nextBackoff(attempt: Int, lastReason: String): Long {
        val tls = lastReason.contains("SSL", ignoreCase = true) ||
            lastReason.contains("BAD_RECORD_MAC", ignoreCase = true)
        if (tls) return 4_000L * attempt.coerceAtLeast(1)
        return retryBackoffMs * (1L shl (attempt - 1).coerceAtMost(2))
    }

    /**
     * 这条请求最多允许几次尝试（S211）。
     *
     * 分两档的理由见 [maxFastRetry]：一帧没收到 = 连接层就断了（秒断、免费），
     * 值得多试；收到过帧 = 已经付过钱，重发只是再买一次同样的失败。
     */
    internal fun retryBudget(receivedFrames: Int): Int =
        if (receivedFrames == 0) maxRetry + maxFastRetry else maxRetry

    internal fun shouldResendFromScratch(stopOnPartial: Boolean, fail: ChatResult.Fail): Boolean {
        if (!fail.retryable) return false
        if (!stopOnPartial) return true
        return fail.receivedFrames == 0 && fail.partial.isNullOrEmpty()
    }

    /**
     * 真正的 HTTP。chat 与 complete 只在这里汇合，免得两份超时/错误处理各错一次。
     *
     * ## S49：外面再包一层重试
     *
     * 真机上出现「等 40 秒后 SocketException: Software caused connection abort」，两次都断；
     * 而**同一时刻同一台手机**用 curl 打同一个网关能跑满 103 秒，同一个 APK 在模拟器上
     * 等满 154 秒也拿到了回复。也就是说：不是网络不通、不是网关掐长请求、不是这版代码。
     * 断的是**那一条 TCP 连接**。换一条连接大概率就过去了，所以值得再试一次。
     *
     * 只试一次：单篇提取本来就要等 2~3 分钟，再翻一倍用户会以为死机。
     */
    private fun post(
        body: String,
        timeoutMs: Int,
        stream: Boolean = false,
        onDelta: ((ChatDelta) -> Unit)? = null,
        stopOnPartial: Boolean = false,
        /**
         * 这一条请求的思考档位，**只为写进日志**。
         *
         * 为什么值得单列：2026-12-08 用户问「你是不是把思考关了」。当时日志只有
         * `stream=true`、body 长度，思考开没开在事后无法自证，只能回翻代码。
         * 现在每行 `chat 开始` 都带档位，事后看日志就能答。
         */
        think: Boolean? = null,
    ): ChatResult {
        // S53：开始就要有一行账。以前只在结束时写，于是「跑了 84 分钟」那段时间
        // 日志里一片空白，事后分不清是发送卡住、还是已经发完在等。
        val host = runCatching { URL(endpoint).host }.getOrDefault("?")
        // 流式下实际生效的是 120 秒 idle（不是这里的总预算），日志必须说清哪个是真值，
        // 否则事后看「读超时=900s」会以为流式没生效。
        val effTimeout = if (stream) "120s(空闲)" else "${timeoutMs / 1000}s"
        val thinkTag = when (think) {
            true -> "思考=最大(enabled)"
            false -> "思考=关(disabled)"
            null -> "思考=网关默认"
        }
        Diagnostics.append(
            "chat 开始 host=$host body=${body.length}字 stream=$stream $thinkTag " +
                "读超时=$effTimeout 重试上限=$maxRetry(零帧可到 ${maxRetry + maxFastRetry}，TLS 类退避 4s/8s/12s)",
        )
        var last: ChatResult.Fail? = null
        var attempt = 0
        while (true) {
            if (cancelled) {
                return ChatResult.Fail(
                    when (cancelReason) {
                        CancelReason.TIMEOUT -> "还没开始发就超时了（看门狗已触发）"
                        else -> "已取消（你点了停止）"
                    },
                )
            }
            if (attempt > 0) {
                Diagnostics.append("chat 第 ${attempt + 1} 次尝试（上次：${last?.reason}）")
                Thread.sleep(nextBackoff(attempt, last?.reason.orEmpty()))
            }
            when (val r = postOnce(body, timeoutMs, attempt, stream, onDelta)) {
                is ChatResult.Ok -> return r
                is ChatResult.Fail -> {
                    last = r
                    if (!r.retryable) return r
                    // S161：**已经收到了一部分就不要从零重发。**
                    // 重发 = 把已经付过钱的推理扔掉、再买一遍。真机实测主力机
                    // 第一遍跑了 272 秒被系统 abort，重试从零重来还是断 → 整篇归零。
                    // 这里把失败交出去，由调用方拿 partial 去续（提取走断点续传）。
                    //
                    // S164：判据从「正文非空」放宽到「收到过帧」。
                    // 真机现场是「672 帧 / 0 字」——全在思考阶段，正文一个字没有，
                    // 旧判据判定「没收到东西」，于是又发一遍；下一次还是同样被掐。
                    // 收到过帧说明连接跑起来过，断的是连接本身，重发只是再买一次同样的失败。
                    if (!shouldResendFromScratch(stopOnPartial, r)) return r
                    // S211：预算分两档——收到过帧只多给 1 次；一帧没收到（连接层）
                    // 多给 maxFastRetry 次。这类失败一秒就断，不占用户的时间。
                    val budget = retryBudget(r.receivedFrames)
                    attempt++
                    if (attempt > budget) return r
                }
            }
        }
        @Suppress("UNREACHABLE_CODE")
        return last ?: ChatResult.Fail("请求失败（无详情）")
    }

    /**
     * 一次请求分三段。断在哪一段，对用户的含义完全不同，所以不能只报异常名：
     * 没连上 = 网络/域名/网关挂了；没发完 = body 被拒或连接半路断；
     * 发出去没回 = 请求可能已经在模型那侧跑起来了（这种重发要小心重复计费）。
     */
    private enum class Phase(val label: String) {
        CONNECT("连接"),
        WRITE("发送"),
        READ("等回复"),
    }

    private fun phaseText(p: Phase): String = when (p) {
        Phase.CONNECT -> "没连上网关"
        Phase.WRITE -> "请求没发完"
        Phase.READ -> "发出去了但没等到回复"
    }

    private fun postOnce(
        body: String,
        timeoutMs: Int,
        attempt: Int,
        stream: Boolean = false,
        onDelta: ((ChatDelta) -> Unit)? = null,
    ): ChatResult {
        val t0 = System.currentTimeMillis()
        var phase = Phase.CONNECT
        var sent = 0
        // S161：这几个要提到 try 外面——断流时 catch 分支还得知道
        // 「已经收到多少帧、多少字」。以前它们是 try 块里的局部变量，
        // 一断流就跟着没了，日志里只剩一句「SocketException」，查不出是
        // 「一个字都没收到」还是「收到了 9000 帧才断」（两者处置完全不同）。
        var frames = 0
        val answer = StringBuilder()
        val thinking = StringBuilder()
        var usageIn = 0
        var usageOut = 0
        var finish: String? = null
        /** 已经收到的正文。断流时交出去，交给调用方续（S161）。空 = 一个字都没收到。 */
        fun partialOrNull(): String? = answer.toString().takeIf { it.isNotEmpty() }
        val conn = try {
            (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = connectTimeoutMs
                // 流式下读超时改成「多久没有新字节才算死」：120 秒没有任何一帧就断开重来，
                // 比干等 900 秒强得多。非流式仍然用调用方给的总预算。
                readTimeout = if (stream) 120_000 else timeoutMs
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                if (stream) setRequestProperty("Accept", "text/event-stream")
                setRequestProperty("Authorization", "Bearer $apiKey")
                // 不复用连接池里的旧连接。长请求最容易踩「对端已经把连接关了、池里还留着」，
                // 复用它会在发请求第一步直接断，看起来像网关挂了。
                setRequestProperty("Connection", "close")
                // 明确自报身份：不是伪装，是说清楚是谁在请求。
                // 某些网关/CDN 对空 UA、默认 Dalvik UA 的策略更严。
                setRequestProperty("User-Agent", "Condense-Android/0.1")
            }
        } catch (e: Exception) {
            note(t0, attempt, phase, sent, e)
            return ChatResult.Fail("接口地址不合法：${e.message}")
        }

        return try {
            active = conn
            phase = Phase.WRITE
            val bytes = body.toByteArray(Charsets.UTF_8)
            conn.outputStream.use { it.write(bytes) }
            sent = bytes.size
            phase = Phase.READ
            val code = conn.responseCode
            if (code !in 200..299) {
                val text = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                note(t0, attempt, phase, sent, null, code)
                // 5xx 是服务端自己出事，值得重试；4xx 是请求本身不对，重发只会再错一次。
                return ChatResult.Fail("${code} ${shortError(text)}", retryable = code >= 500)
            }
            if (!stream) {
                val text = conn.inputStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                note(t0, attempt, phase, sent, null, code)
                val (tin, tout) = extractUsage(text)
                return when (val p = parsePayload(text)) {
                    is Parsed.Text -> ChatResult.Ok(
                        p.text, tin, tout,
                        truncated = p.finish == "length", finishReason = p.finish,
                    )
                    is Parsed.NoText -> ChatResult.Fail(p.reason)
                }
            }
            // 流式：逐帧读 SSE（`data: {...}` / `data: [DONE]`）。
            // 每帧都是外部输入，坏帧跳过而不是整体失败——网关偶尔塞一行心跳注释很正常。
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                // S80：先看第一行再决定按哪种格式读。
                // 有些兼容层/代理压根不认 `stream:true`，直接回一整段普通 JSON。
                // 旧代码只找 `data:` 行，于是 frames=0、正文为空，报「流式结束了但一个字
                // 都没收到」——明明回复就在 body 里，却被自己判成失败。
                var line = reader.readLine()
                while (line != null && isSseOverhead(line)) {
                    line = reader.readLine()
                }
                if (line != null && !line.trimStart().removePrefix("\uFEFF").startsWith("data:")) {
                    val text = line + "\n" + reader.readText()
                    note(t0, attempt, phase, sent, null, code)
                    val (tin, tout) = extractUsage(text)
                    // 回退路径也把思考和正文交给 UI：否则「网关忽略 stream」时用户又回到黑盒。
                    val wholeThinking = extractWholeReasoning(text)
                    return when (val p = parsePayload(text)) {
                        is Parsed.Text -> {
                            if (wholeThinking.isNotEmpty()) {
                                onDelta?.invoke(
                                    ChatDelta(
                                        ChatDelta.Kind.THINK, wholeThinking,
                                        thinkingChars = wholeThinking.length, attempt = attempt,
                                    ),
                                )
                            }
                            onDelta?.invoke(
                                ChatDelta(
                                    ChatDelta.Kind.TEXT, p.text,
                                    textChars = p.text.length,
                                    thinkingChars = wholeThinking.length, attempt = attempt,
                                ),
                            )
                            ChatResult.Ok(
                                p.text, tin, tout,
                                truncated = p.finish == "length", finishReason = p.finish,
                            )
                        }
                        is Parsed.NoText -> ChatResult.Fail(p.reason)
                    }
                }
                while (line != null) {
                    val t = line.trimStart().removePrefix("\uFEFF")
                    val payload = if (t.startsWith("data:")) t.removePrefix("data:").trim() else ""
                    if (payload == "[DONE]") break
                    if (payload.isNotEmpty()) {
                        frames++
                        val frame = extractFrame(payload)
                        if (frame.thinking.isNotEmpty()) {
                            thinking.append(frame.thinking)
                            onDelta?.invoke(
                                ChatDelta(
                                    ChatDelta.Kind.THINK, frame.thinking,
                                    textChars = answer.length, thinkingChars = thinking.length,
                                    attempt = attempt,
                                ),
                            )
                        }
                        if (frame.text.isNotEmpty()) {
                            answer.append(frame.text)
                            onDelta?.invoke(
                                ChatDelta(
                                    ChatDelta.Kind.TEXT, frame.text,
                                    textChars = answer.length, thinkingChars = thinking.length,
                                    attempt = attempt,
                                ),
                            )
                        }
                        val (ui, uo) = extractUsage(payload)
                        if (ui > 0) usageIn = ui
                        if (uo > 0) usageOut = uo
                        extractFinish(payload)?.let { finish = it }
                    }
                    line = reader.readLine()
                }
            }
            note(t0, attempt, phase, sent, null, code, frames)
            if (answer.isEmpty()) {
                // S92：只有思考没有正文时，失败原因必须含「思考」两字——
                // AgentLoop.shouldRetryWithoutThinking 靠它决定关掉思考重试一次。
                return ChatResult.Fail(
                    if (thinking.isNotEmpty()) {
                        "模型只输出了思考过程，没有正式回答（流式收到 $frames 帧，思考 ${thinking.length} 字）"
                    } else {
                        "流式结束了但一个字的正文都没收到（收到 $frames 帧）。" +
                            "网关可能不支持 stream，或者把内容放在了别的字段里。"
                    },
                    retryable = false,
                )
            }
            return ChatResult.Ok(
                answer.toString(), usageIn, usageOut,
                truncated = finish == "length", finishReason = finish,
            )
        } catch (e: javax.net.ssl.SSLPeerUnverifiedException) {
            // 真机实测踩到：某些网络下网关出示的证书 SAN 只有 IP，域名对不上。
            // 原文「Hostname www.packyapi.ai not verified」对用户毫无意义，说清是什么事。
            note(t0, attempt, phase, sent, e, null, frames)
            ChatResult.Fail("网关证书和域名对不上（当前网络可能有代理/劫持）：换网络或换接口地址")
        } catch (e: IOException) {
            val secs = (System.currentTimeMillis() - t0) / 1000
            // 主动取消不记成「网络断了」：那是我们自己的决定，重试也没意义。
            if (cancelled) {
                note(t0, attempt, phase, sent, e, null, frames)
                val why = when (cancelReason) {
                    CancelReason.TIMEOUT ->
                        "等了 $secs 秒网关一个字都没回，已主动断开。" +
                            "不是网络断，是对端一直没响应——模型可能排队、卡住，或者这个接口不回这个模型。"
                    else -> "已取消（你点了停止），等了 $secs 秒"
                }
                return ChatResult.Fail(
                    why,
                    retryable = false,
                    partial = partialOrNull(),
                    byUserStop = cancelReason == CancelReason.USER,
                )
            }
            // HttpURLConnection 是**懒连接**：openConnection() 只是造对象，真正建 TCP 发生在
            // 第一次 I/O（也就是 outputStream 那里）。所以「域名解析不了 / 对方拒连」会落在
            // WRITE 阶段——按异常类型纠回来，否则界面会说「请求没发完」，把用户引到错的方向。
            val p = when (e) {
                is java.net.ConnectException,
                is java.net.UnknownHostException,
                is java.net.NoRouteToHostException,
                -> Phase.CONNECT
                else -> phase
            }
            note(t0, attempt, p, sent, e, null, frames)
            // 说清断在哪一段、等了多久、收到多少——「没有收到回复」查不出东西。
            ChatResult.Fail(
                buildString {
                    append(phaseText(p)).append('，').append(secs).append(" 秒后断开")
                    append("（").append(e.javaClass.simpleName).append("）：").append(e.message)
                    if (frames > 0) {
                        append("。已收到 ").append(frames).append(" 帧 / ").append(answer.length).append(" 字")
                    }
                    if (attempt >= maxRetry) append("。已自动换连接重试 ").append(maxRetry).append(" 次仍失败")
                },
                retryable = true,
                partial = partialOrNull(),
                receivedFrames = frames,
            )
        } catch (e: Exception) {
            // message 可能为 null（NetworkOnMainThreadException 就是），
            // 那就把异常类型说出来——「请求出错：null」等于没说。
            note(t0, attempt, phase, sent, e, null, frames)
            ChatResult.Fail(
                "请求出错（${e.javaClass.simpleName}）：${e.message ?: "无详情"}",
                partial = partialOrNull(),
                receivedFrames = frames,
            )
        } finally {
            active = null
            conn.disconnect()
        }
    }

    /**
     * 一条请求一行账，写进 diag.log：第几次、断在哪段、多少毫秒、发了多少字节、HTTP 码、异常。
     *
     * 为什么必须落盘：vivo 屏蔽第三方 logcat（这台的 pid 日志行数就是 0），
     * 上次排查只剩「SocketException」六个字可用，其余全靠猜。
     */
    private fun note(
        t0: Long,
        attempt: Int,
        phase: Phase,
        sent: Int,
        e: Throwable?,
        code: Int? = null,
        frames: Int = 0,
    ) {
        val ms = System.currentTimeMillis() - t0
        Diagnostics.append(
            buildString {
                append("chat #").append(attempt + 1).append(' ').append(phase.label)
                append(' ').append(ms).append("ms")
                if (sent > 0) append(" 已发").append(sent).append('B')
                // 流式的帧数是最有价值的一列：0 帧 = 一个字都没收到（对端没开始写），
                // 几百帧 = 收到了但中途断（网络/省电），两者处置完全不同。
                if (frames > 0) append(" 帧=").append(frames)
                if (code != null) append(" HTTP=").append(code)
                append(' ').append(e?.let { "${it.javaClass.simpleName}: ${it.message}" } ?: "完成")
            },
        )
    }

    /** 响应解析结果：要么有正文（附带 finish_reason），要么是一句**能直接给用户看**的失败原因。 */
    private sealed interface Parsed {
        data class Text(val text: String, val finish: String?) : Parsed
        data class NoText(val reason: String) : Parsed
    }

    /**
     * 从响应里取正文（S92 重写）。
     *
     * 三种形状都要认：正常 `choices[0].message.content`、
     * 内容是数组的分段格式（部分兼容层会这么回）、以及空正文（模型只给了 reasoning）。
     *
     * **旧版最大的错**：正文为空时，把「（模型只返回了思考过程…）」这句**系统提示**
     * 塞进 reply 里当成功返回。于是调用方（命名）把它当成模型答案，存成了文件名
     * ——用户看到的 `模型只返回了思考过程，没有正式回答.md` 就是这么来的。
     * 现在：没有正文就是失败，reason 说清是"思考吃掉了配额"还是"空回复"。
     */
    private fun parsePayload(raw: String): Parsed {
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            ?: return notJson(raw)
        root["error"]?.let { return Parsed.NoText("模型报错：${it.toString().take(200)}") }
        val choice = (root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
        val finish = choice?.get("finish_reason")
            ?.takeIf { it !is JsonNull }?.toString()?.trim('"')
        val msg = choice?.get("message") as? JsonObject
        val delta = choice?.get("delta") as? JsonObject
        // 正文可能在 message.content（标准）、delta.content（把流式帧当整段回）、
        // 或 choices[0].text（老 completions 形状）。三处都看一眼，成本只有几个取值。
        val content = msg?.get("content") ?: delta?.get("content") ?: choice?.get("text")
        val text = contentText(content)
        if (text.isNotBlank()) return Parsed.Text(text, finish)
        // S151：三种思考字段名都要认，和 extractFrame / extractWholeReasoning 同一口径。
        // 以前这里只认 reasoning_content，用 reasoning / thinking 的兼容层在
        // 「只有思考」时会报「空回复」（不含「思考」两字），Agent 的关思考重试就不触发。
        val reasoning = firstReasoning(msg, delta)
        val why = when {
            reasoning.isNotBlank() && finish == "length" ->
                "模型把 token 配额全用在思考上了，正文一个字都没留下（max_tokens 太小）"
            reasoning.isNotBlank() ->
                "模型只输出了思考过程，没有正式回答"
            finish == "length" -> "回复被 max_tokens 截断，正文为空"
            else -> "模型返回了空回复"
        }
        return Parsed.NoText(why)
    }

    /**
     * 响应不是 JSON 时怎么判（S111）。
     *
     * 旧版把整段原文当正文交回去（`Parsed.Text(raw.take(500), null)`）。后果是：
     * 证书错误页、代理 502 页、限流提示页——**这些页面本身就是 200 + HTML**——
     * 被当成「模型的回答」一路送进提取，用户看到的失败信息变成
     * 「解析失败：期望 { 得到 <」，完全指不到真正的原因（网络/证书/网关）。
     *
     * 空 body 同理：以前会得到 `Ok("")`，调用方以为模型答了但什么都没说。
     * 现在这两种都算失败，并且把「回来的到底是什么」写进原因里。
     */
    private fun notJson(raw: String): Parsed {
        val head = raw.trimStart().removePrefix("\uFEFF").take(120)
        return when {
            head.isBlank() -> Parsed.NoText("模型返回了空回复（响应体是空的）")
            head.startsWith("<") ->
                Parsed.NoText("返回的不是 JSON，更像网关/证书的错误页：$head")
            // 既不是 JSON、也不像网页：可能是某种「纯文本直出」的兼容层。
            // 这条退路保留——真机上确实有网关这么回，把它判死会让原本能用的
            // 对话/起名整条断掉。提取那条路本来就需要 JSON，会自己报解析失败。
            else -> Parsed.Text(raw.take(500), null)
        }
    }

    /** 从一帧里取 `finish_reason`（流式收尾那一帧才有）。 */
    private fun extractFinish(frame: String): String? {
        val root = runCatching { json.parseToJsonElement(frame).jsonObject }.getOrNull() ?: return null
        val choice = (root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
        return choice["finish_reason"]?.takeIf { it !is JsonNull }?.toString()?.trim('"')
    }

    /**
     * 从一帧 SSE 里拆出「正文增量 / 思考增量」（S140）。
     *
     * 坏帧返回两个空串而不是抛：网关偶尔发心跳/注释/半截 JSON，一帧坏掉不该让整篇提取失败。
     * 有些兼容层用 `choices[0].message.*`（非流式形状）回帧，也一并认。
     *
     * 思考字段各家叫法不同：`reasoning_content`（DeepSeek / 多数 OpenAI 兼容层）、
     * `reasoning`、`thinking`。**只认增量，不把正文伪装成思考**——没有就是没有。
     *
     * S80：`"content": null` 是 role 首帧 / finish 帧的标准写法，
     * 以前会被读成字面量 "null" 拼进回复。
     */
    internal fun extractFrame(payload: String): ChatFrame = runCatching {
        val obj = json.parseToJsonElement(payload).jsonObject
        val choice = (obj["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
            ?: return ChatFrame()
        val delta = choice["delta"] as? JsonObject
        val message = choice["message"] as? JsonObject
        fun pick(key: String): String =
            contentText(delta?.get(key)).ifEmpty { contentText(message?.get(key)) }
        val text = pick("content").ifEmpty { contentText(choice["text"]) }
        ChatFrame(text, firstReasoning(delta, message))
    }.getOrDefault(ChatFrame())

    /** 窄接口：只要正文增量。留下的单测与旧语义都走这里。 */
    internal fun extractDelta(payload: String): String = extractFrame(payload).text

    /** 网关忽略 `stream:true` 回整段 JSON 时，把里面的思考也取出来给 UI 看。 */
    internal fun extractWholeReasoning(raw: String): String = runCatching {
        val root = json.parseToJsonElement(raw).jsonObject
        val choice = (root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return ""
        firstReasoning(choice["message"] as? JsonObject, choice["delta"] as? JsonObject)
    }.getOrDefault("")

    /**
     * 三种思考字段名取第一个非空的（S151：parsePayload / extractFrame / extractWholeReasoning 共用）。
     * message 优先于 delta——非流式的整段回复放 message，流式帧放 delta。
     */
    private fun firstReasoning(msg: JsonObject?, delta: JsonObject?): String =
        listOf("reasoning_content", "reasoning", "thinking").firstNotNullOfOrNull { k ->
            contentText(msg?.get(k)).ifEmpty { contentText(delta?.get(k)) }
                .takeIf { it.isNotEmpty() }
        }.orEmpty()

    /**
     * `JsonNull` 也是 `JsonPrimitive`：直接取 `.content` 会得到字面量 `"null"`。
     * 这不是理论问题——role 首帧与 finish 帧都带 `"content": null`，
     * 旧实现每收一帧就往答案里拼一个 null。
     */
    private fun textOf(el: JsonElement?): String = when (el) {
        null, is JsonNull -> ""
        is JsonPrimitive -> el.content
        else -> ""
    }

    /** content 的三种真实形状：字符串 / 字符串数组 / `[{"type":"text","text":"…"}]` 分段。 */
    private fun contentText(el: JsonElement?): String = when (el) {
        null, is JsonNull -> ""
        is JsonPrimitive -> el.content
        is JsonArray -> el.joinToString("") { part ->
            when (part) {
                is JsonNull -> ""
                is JsonPrimitive -> part.content
                is JsonObject -> textOf(part["text"]).ifEmpty { textOf(part["content"]) }
                else -> ""
            }
        }
        else -> ""
    }

    /** SSE 的空行 / 注释 / event,id,retry 行都不是数据帧，也不代表「这不是 SSE」。 */
    private fun isSseOverhead(line: String): Boolean {
        val t = line.trimStart().removePrefix("\uFEFF")
        return t.isBlank() || t.startsWith(":") || t.startsWith("event:") ||
            t.startsWith("id:") || t.startsWith("retry:")
    }

    /**
     * 从响应里取 token 用量（S34）。
     *
     * 认两种写法：`usage.prompt_tokens/completion_tokens`（OpenAI 标准）
     * 和 `usage.input_tokens/output_tokens`（部分网关）。都没有就返回 (0,0)。
     */
    private fun extractUsage(raw: String): Pair<Int, Int> {
        val usage = runCatching {
            json.parseToJsonElement(raw).jsonObject["usage"]
        }.getOrNull()?.let { it as? JsonObject } ?: return 0 to 0
        // S80：用量只是记账，形状意外（数组 / 对象 / null）不该有权力毁掉正文。
        // 旧写法 `usage[k]?.jsonPrimitive` 遇到数组会抛，异常一路冒到 postOnce，
        // 用户看到「请求出错」——明明回复正文已经完整收到了。
        fun num(vararg keys: String): Int = keys.firstNotNullOfOrNull { k ->
            usage[k]?.let { textOf(it) }?.toIntOrNull()
        } ?: 0
        return num("prompt_tokens", "input_tokens") to num("completion_tokens", "output_tokens")
    }

    /** 错误体可能是 JSON、也可能是 HTML 网关页。只留一小段给人看，别把整页糊到气泡里。 */
    private fun shortError(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty()) return "（无错误信息）"
        val msg = runCatching {
            val o = json.parseToJsonElement(t).jsonObject
            (o["error"] as? JsonObject)?.get("message")?.jsonPrimitive?.content
                ?: o["message"]?.jsonPrimitive?.content
        }.getOrNull()
        return (msg ?: t).replace(Regex("\\s+"), " ").take(200)
    }

    companion object {
        /**
         * 输出上限：**所有模型调用一律拉满**（2026-12-08 用户要求）。
         *
         * 以前 [chat] 固定 4000：本网关是思考模型，推理 token **也计进 max_tokens**，
         * 目标起草 / 补目标 / 细粒度挑条目一碰到长材料，思考就把 4000 吃光——
         * 正文返回 0 字，用户看到的是「输出配额太小」。这不是某条路径的偶发，
         * 是**上限按用途切分**这个设计本身错了：任何一条路都可能遇到长输入。
         *
         * 65536 是本网关实测接受的上限（提取一直用）。max_tokens 只是上限，
         * 不按声明值计费、也不影响出字速度 → 拉满不会多花钱、不会变慢。
         * 需要短输出的地方（起名、摘要）靠**提示词约束**，不靠掐配额。
         */
        const val MAX_OUTPUT_TOKENS = 65536

        /** JSON 字符串转义。只处理必须的几类——模型回复里的控制字符极少。 */
        fun quote(s: String): String {
            val sb = StringBuilder(s.length + 16)
            sb.append('"')
            for (c in s) {
                when (c) {
                    '"' -> sb.append("\\\"")
                    '\\' -> sb.append("\\\\")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    else -> if (c < ' ') sb.append(String.format("\\u%04x", c.code)) else sb.append(c)
                }
            }
            sb.append('"')
            return sb.toString()
        }
    }
}
