package com.qql2.condense.probe

import android.app.Activity
import android.os.Bundle
import com.qql2.condense.chat.ChatApi
import com.qql2.condense.chat.ChatConfig
import com.qql2.condense.chat.ChatResult
import com.qql2.condense.chat.ChatSettings
import com.qql2.condense.chat.ChunkLimits
import com.qql2.condense.chat.ExtractCheckpoint
import com.qql2.condense.chat.TextChunker
import com.qql2.condense.chat.runChunked
import com.qql2.condense.data.CoreOps
import com.qql2.condense.data.Diagnostics
import com.qql2.condense.data.KnowledgeStore
import com.qql2.condense.data.Materials
import kotlinx.coroutines.runBlocking

/**
 * 端到端自检：拿**本机真实配置**（地址 / key / 模型）发一次极小的请求（S232）。
 *
 * 为什么需要它：换网关域名这件事，编译通过、`curl` 拿到 401 都只证明「域名活着」，
 * 证明不了「手机上这套 key + 这个模型名 + 新域名」能真的出字。而要走 UI 点一次
 * 真实提取，既慢又会写知识库。这里发一句「只回两个字」，1 秒出结果，写进 diag.log。
 *
 * 只在 debug 包里（src/debug），release 不含。不打印 key，只记长度。
 *
 *   adb shell am start -n com.qql2.condense/.probe.ChatProbeActivity
 *   adb shell run-as com.qql2.condense grep chatprobe files/diag.log
 */
class ChatProbeActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = applicationContext
        runCatching { Diagnostics.init(app.filesDir) }

        val cfg = ChatSettings.load(app)

        // S234：只跑两段的分段自检。用来在真机上确认「第 2 段走的是新段文案」，
        // 而不是被当成「上次断线了在续跑」。不落库（不调集成落盘那一步），
        // 所以知识库不会多出节点——只花两次请求的钱。
        if (intent.getStringExtra("act") == "chunk") {
            Thread { chunkSelfCheck(app, cfg) }.apply { isDaemon = true }.start()
            finishAndRemoveTask()
            return
        }

        // S235：整篇自检——用户质疑「分段是不是多余的，DeepSeek 一兆上下文装得下」。
        // 装得下是真的，但分段当初不是为了上下文，是为了**单次请求活不过两分钟**。
        // 换域名后网络变了，这个结论要重新量：跑最大的一篇，只记录耗时与结果，不落库。
        if (intent.getStringExtra("act") == "whole") {
            Thread { wholeSelfCheck(app, cfg) }.apply { isDaemon = true }.start()
            finishAndRemoveTask()
            return
        }

        Diagnostics.append(
            "chatprobe 开始 endpoint=${cfg.endpoint} model=${cfg.model} " +
                "key=${if (cfg.apiKey.isBlank()) "空" else "有（${cfg.apiKey.length} 位）"}",
        )

        // 请求本身是阻塞的（HttpURLConnection），丢到后台线程；进程有无障碍绑定，
        // Activity 结束后不会被冻结，能跑完。
        Thread {
            val r = runCatching {
                ChatApi(cfg.endpoint, cfg.apiKey, cfg.model).complete(
                    system = "你是连通性自检，只需回两个字。",
                    user = "回两个字：收到",
                    maxTokens = 64,
                    timeoutMs = 60_000,
                    stream = false,
                    thinking = false,
                )
            }.getOrElse { e ->
                ChatResult.Fail("抛异常 ${e.javaClass.simpleName}: ${e.message}")
            }
            when (r) {
                is ChatResult.Ok ->
                    Diagnostics.append("chatprobe 成功 收到${r.reply.length}字：${r.reply.take(40)}")
                is ChatResult.Fail ->
                    Diagnostics.append("chatprobe 失败 ${r.reason}")
            }
        }.apply { isDaemon = true }.start()

        finishAndRemoveTask()
    }

    /**
     * 只跑两段的分段自检（S234）。
     *
     * 验的是**日志里出现「新段」还是「续跑」**——这两种以前长得一模一样，
     * 导致第 2 段起被当成「上次断线了在续跑」，模型于是把与本段重合的内容跳过。
     * 不落库：不调集成落盘那一步，知识库不会多出节点，只花两次请求的钱。
     */
    private fun chunkSelfCheck(app: android.content.Context, cfg: ChatConfig) {
        runBlocking {
            val rawDir = Materials.rawDir(app)
            val nodesDir = KnowledgeStore.nodesDir(app)
            val file = rawDir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".md") }
                ?.minByOrNull { it.length() }
            if (file == null) {
                Diagnostics.append("chatprobe 分段自检：raw 目录里没有 .md 材料")
                return@runBlocking
            }
            // 只取开头一段多点：两段足够看出「第 2 段走哪条文案」。
            val text = file.readText().take(2_200)
            // S235：可以指定段大小，用来验证「段调大还能不能跑完」——
            // 段越大质量越好（跨段损失少），但不能大到大请求被掐。
            //
            // S236：走 ChunkLimits.of，跟真实提取同一套推导。以前这里自己写 `max = target*13/10`，
            // 探针量出来的段数跟 App 里不一样——自检自检，检的得是同一条路。
            val target = intent.getIntExtra("target", 0)
            val limits = ChunkLimits.of(if (target > 0) target else TextChunker.TARGET)
            val chunks = TextChunker.split(text, limits)
            Diagnostics.append(
                "chatprobe 分段自检开始：${file.name} 取 ${text.length} 字 → ${chunks.size} 段" +
                    "（每段 ${limits.target} 字，上限 ${limits.max}）",
            )
            if (chunks.size < 2) {
                Diagnostics.append("chatprobe 分段自检：只切出 ${chunks.size} 段，验不了第 2 段")
                return@runBlocking
            }
            var cp = ExtractCheckpoint(material = "selfcheck", srcHash = "selfcheck")
            val api = ChatApi(cfg.endpoint, cfg.apiKey, cfg.model)
            val r = runChunked(
                chunks = chunks,
                materialName = "selfcheck",
                promptFor = { idx, total, t ->
                    CoreOps.extractPromptText(
                        rawDir, nodesDir, "自检材料（第 ${idx + 1} / $total 段）", t,
                    ).map { it.system to it.user }
                },
                call = { system, user, onDelta ->
                    api.complete(
                        system, user, stream = true,
                        onDelta = onDelta, thinking = true, stopOnPartial = true,
                    )
                },
                checkpoint = cp,
                onCheckpoint = { cp = it },
                onDelta = {},
                shouldStop = { false },
                isForeground = { true },
                onHold = {},
            )
            Diagnostics.append(
                "chatprobe 分段自检结果：${r.done}/${r.total} 段 · 节点 ${r.salvaged} · " +
                    (r.reason ?: "全部跑完"),
            )
        }
    }

    /**
     * 整篇自检（S235）：拿**最大的一篇材料**一次性提完，只记耗时与结果，不落库。
     *
     * 要回答的问题：换到 `slb-v1.api.fan` 之后，一次几分钟的长请求还活不活得下来。
     * 活得下来，整篇就比 19 段质量高（模型一眼看到全文，跨段关系不用靠标题猜）；
     * 活不下来，分段就是必须的——上下文够不代表连接撑得住。
     */
    private fun wholeSelfCheck(app: android.content.Context, cfg: ChatConfig) {
        runBlocking {
            val rawDir = Materials.rawDir(app)
            val nodesDir = KnowledgeStore.nodesDir(app)
            val file = rawDir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".md") }
                ?.maxByOrNull { it.length() }
            if (file == null) {
                Diagnostics.append("chatprobe 整篇自检：raw 目录里没有 .md 材料")
                return@runBlocking
            }
            val text = file.readText()
            val prompt = CoreOps.extractPromptText(rawDir, nodesDir, file.name, text)
                .getOrElse { e ->
                    Diagnostics.append("chatprobe 整篇自检：拼提示词失败 ${e.message}")
                    return@runBlocking
                }
            Diagnostics.append("chatprobe 整篇自检开始：${file.name} ${text.length} 字")
            val t0 = System.currentTimeMillis()
            var frames = 0
            val api = ChatApi(cfg.endpoint, cfg.apiKey, cfg.model)
            val r = api.complete(
                prompt.system, prompt.user,
                stream = true,
                onDelta = { frames++ },
                thinking = true,
                stopOnPartial = true,
            )
            val secs = (System.currentTimeMillis() - t0) / 1000
            when (r) {
                is ChatResult.Ok -> Diagnostics.append(
                    "chatprobe 整篇成功：${secs}s · 帧 $frames · 回复 ${r.reply.length} 字 · " +
                        "截断=${r.truncated}",
                )
                is ChatResult.Fail -> Diagnostics.append(
                    "chatprobe 整篇失败：${secs}s · 帧 $frames · 已收 ${r.partial?.length ?: 0} 字 · ${r.reason}",
                )
            }
        }
    }
}
