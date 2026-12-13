package com.qql2.condense.probe

import android.app.Activity
import android.os.Bundle
import com.qql2.condense.chat.ChatApi
import com.qql2.condense.chat.ChatResult
import com.qql2.condense.chat.ChatSettings
import com.qql2.condense.data.Diagnostics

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
}
