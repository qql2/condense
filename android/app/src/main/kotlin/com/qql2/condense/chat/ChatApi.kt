package com.qql2.condense.chat

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** 一条对话消息。role ∈ user / assistant。 */
data class ChatMsg(val role: String, val text: String)

sealed interface ChatResult {
    /**
     * [inTokens] / [outTokens] 来自网关的 `usage` 字段（S34）。
     *
     * 有些兼容层不回 usage，那就都是 0——**不知道就说不知道**，
     * 不要按字数估一个看起来很像的数字，那个数字会被拿去算钱。
     */
    data class Ok(val reply: String, val inTokens: Int = 0, val outTokens: Int = 0) : ChatResult
    data class Fail(val reason: String) : ChatResult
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

    fun chat(system: String, history: List<ChatMsg>, user: String): ChatResult {
        if (apiKey.isBlank()) return ChatResult.Fail("还没有填 API Key")
        if (endpoint.isBlank()) return ChatResult.Fail("还没有填接口地址")

        val body = buildString {
            append("{\"model\":").append(quote(model))
            append(",\"messages\":[")
            append("{\"role\":\"system\",\"content\":").append(quote(system)).append('}')
            for (m in history) {
                append(",{\"role\":").append(quote(m.role))
                append(",\"content\":").append(quote(m.text)).append('}')
            }
            append(",{\"role\":\"user\",\"content\":").append(quote(user)).append('}')
            append("],\"temperature\":0.3,\"max_tokens\":4000}")
        }

        return post(body, readTimeoutMs)
    }

    /**
     * 一次性补全（提取用，S10-6）：只要 system + user，token 预算与超时都比对话大得多。
     *
     * 为什么不给 [chat] 加参数：提取和对话是两条预算完全不同的路——对话 4000 token / 180s
     * 就够，提取要 65536 / 900s（单篇 15~20 个节点的 JSON）。共用一套默认值必然有一边被掐死。
     * **模型调用参数按用途配，不是全局常数**（core-design §6.1）。
     */
    fun complete(
        system: String,
        user: String,
        maxTokens: Int = 65536,
        timeoutMs: Int = 900_000,
    ): ChatResult {
        if (apiKey.isBlank()) return ChatResult.Fail("还没有填 API Key")
        if (endpoint.isBlank()) return ChatResult.Fail("还没有填接口地址")
        val body = buildString {
            append("{\"model\":").append(quote(model))
            append(",\"messages\":[")
            append("{\"role\":\"system\",\"content\":").append(quote(system)).append('}')
            append(",{\"role\":\"user\",\"content\":").append(quote(user)).append('}')
            append("],\"temperature\":0.2,\"max_tokens\":").append(maxTokens).append('}')
        }
        return post(body, timeoutMs)
    }

    /** 真正的 HTTP。chat 与 complete 只在这里汇合，免得两份超时/错误处理各错一次。 */
    private fun post(body: String, timeoutMs: Int): ChatResult {
        val conn = try {
            (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = connectTimeoutMs
                readTimeout = timeoutMs
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Authorization", "Bearer $apiKey")
            }
        } catch (e: Exception) {
            return ChatResult.Fail("接口地址不合法：${e.message}")
        }

        return try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                ChatResult.Fail("${code} ${shortError(text)}")
            } else {
                val (tin, tout) = extractUsage(text)
                ChatResult.Ok(extractContent(text), tin, tout)
            }
        } catch (e: javax.net.ssl.SSLPeerUnverifiedException) {
            // 真机实测踩到：某些网络下网关出示的证书 SAN 只有 IP，域名对不上。
            // 原文「Hostname www.packyapi.ai not verified」对用户毫无意义，说清是什么事。
            ChatResult.Fail("网关证书和域名对不上（当前网络可能有代理/劫持）：换网络或换接口地址")
        } catch (e: IOException) {
            // 超时不等于失败：请求可能已经在模型那侧跑完了。文案要说清"没有回复"，
            // 而不是"发送失败"，否则用户会重发一次，两次都扣钱。
            ChatResult.Fail("没有收到回复（${e.javaClass.simpleName}）：${e.message}")
        } catch (e: Exception) {
            // message 可能为 null（NetworkOnMainThreadException 就是），
            // 那就把异常类型说出来——「请求出错：null」等于没说。
            ChatResult.Fail("请求出错（${e.javaClass.simpleName}）：${e.message ?: "无详情"}")
        } finally {
            conn.disconnect()
        }
    }

    /**
     * 从响应里取正文。
     *
     * 三种形状都要认：正常 `choices[0].message.content`、
     * 内容是数组的分段格式（部分兼容层会这么回）、以及空正文（模型只给了 reasoning）。
     */
    private fun extractContent(raw: String): String {
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            ?: return raw.take(500)
        root["error"]?.let { return "模型报错：${it.toString().take(300)}" }
        val msg = (root["choices"] as? kotlinx.serialization.json.JsonArray)
            ?.firstOrNull()?.jsonObject?.get("message") as? JsonObject
        val content = msg?.get("content")
        val text = when (content) {
            null, is kotlinx.serialization.json.JsonNull -> ""
            else -> content.jsonPrimitive.content
        }
        if (text.isNotBlank()) return text
        // 只有 reasoning、没有 content：不要静默返回空串，说清楚发生了什么
        val reasoning = msg?.get("reasoning_content")?.toString()?.trim('"').orEmpty()
        return if (reasoning.isNotBlank()) {
            "（模型只返回了思考过程，没有正式回答）\n" + reasoning.take(1500)
        } else {
            "（模型返回了空回复）"
        }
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
        fun num(vararg keys: String): Int = keys.firstNotNullOfOrNull { k ->
            usage[k]?.jsonPrimitive?.content?.toIntOrNull()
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
