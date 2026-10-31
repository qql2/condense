package com.qql2.condense.data

import com.qql2.condense.chat.ChatMsg
import com.qql2.condense.core.CoreBridge
import java.io.File
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 对话记录（S13）：内存缓存 + 磁盘存档。
 *
 * 之前只存在内存 `HashMap` 里，**关掉 App 就丢**。费曼教练的价值在于「昨天我讲到哪、
 * 他追问了什么」，丢了就等于每次重新开始——而它本该是记忆系统的一部分。
 *
 * **存档格式与 Web 端逐字一致**（`sessions/<id>.json`，实现在 `core/src/session.rs`）：
 * 所以手机聊的在电脑上能看见，反之亦然。格式只此一份，不是两端各写各的。
 *
 * 会话 id 由节点 title **稳定派生**（同一个节点永远同一个会话）。手机上要的是
 * 「接着上次聊」，不是「管理很多个会话」——Web 端的会话列表是管理场景，手机不做。
 */
object ChatStore {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val mem = HashMap<String, MutableList<ChatMsg>>()

    /** 哪些节点已经尝试过读盘。避免每次重组都读一次（读空也算读过）。 */
    private val loaded = mutableSetOf<String>()

    /**
     * 最近一次读/写失败的原因（null = 正常）。
     *
     * **必须显示出来**：存档失败时对话还在屏幕上，用户以为存住了，下次打开却是空的。
     * 静默丢失学习记录，比功能不可用更糟。
     */
    var lastError: String? = null
        private set

    fun of(title: String): MutableList<ChatMsg> = mem.getOrPut(title) { mutableListOf() }

    /**
     * 会话 id = `n` + title 的稳定哈希。
     *
     * `String.hashCode()` 由 Java 规范固定，跨进程跨版本稳定；`toUInt().toString(16)`
     * 保证只有 0-9a-f，符合内核的白名单（只允许字母数字，防路径穿越）。
     */
    fun sid(title: String): String = "n" + title.hashCode().toUInt().toString(16)

    /** 从磁盘读一次。**IO 线程调**。读不到（新节点还没有存档）是正常情况，不报错。 */
    fun ensureLoaded(dir: File, title: String) {
        if (!loaded.add(title)) return
        val raw = CoreBridge.op(dir.absolutePath, "session_load", "{\"id\":\"${sid(title)}\"}")
        if (raw == null) {
            CoreBridge.loadError?.let { lastError = "读不了对话存档：$it" }
            loaded.remove(title) // 没读成就不算「已加载」，下次进来再试
            return
        }
        // 会话不存在 = 还没聊过，正常。也去掉标记：真正的首次对话不需要重读，
        // 但内核晚一点才可用时，下一次打开能补上。
        if (raw.startsWith("ERR:")) {
            // 存档读不出来要在 logcat 留一条：界面上的提示可能被用户划走，日志是最后的账
            android.util.Log.w("CondenseChat", "session_load 失败 sid=${sid(title)} → $raw")
            loaded.remove(title)
            return
        }
        val d = runCatching { json.decodeFromString<Wire>(raw) }.getOrNull()
        if (d == null) {
            // 格式不对就别碰它：宁可这一次不显示历史，也不能拿空列表把别人的存档覆盖掉
            lastError = "对话存档格式不认识，已跳过（文件没动）"
            loaded.remove(title)
            return
        }
        val list = of(title)
        list.clear()
        d.msgs.forEach { list += ChatMsg(it.role, it.text) }
    }

    /** 全量覆盖写。**IO 线程调**。前端每轮带完整历史，所以天然幂等。 */
    fun save(dir: File, title: String) {
        val list = of(title)
        if (list.isEmpty()) return
        val arr = list.joinToString(",", prefix = "[", postfix = "]") { m ->
            "{\"role\":\"${esc(m.role)}\",\"content\":\"${esc(m.text)}\"}"
        }
        val args = "{\"id\":\"${sid(title)}\",\"node\":\"${esc(title)}\",\"msgs\":\"${esc(arr)}\"}"
        val raw = CoreBridge.op(dir.absolutePath, "session_save", args)
        lastError = when {
            raw == null -> "对话没存下来：内核没回应"
            raw.startsWith("ERR:") -> "对话没存下来：${raw.removePrefix("ERR:")}"
            else -> null
        }
    }

    /** 会话 JSON 的外壳。只取自己认识的字段，其余（id/created/updated）交给内核维护。 */
    @Serializable
    private data class Wire(val msgs: List<Msg> = emptyList())

    /** 消息。**`content` 与内核/Web 端一致**，Jetpack 侧叫 text 是历史原因。 */
    @Serializable
    private data class Msg(
        val role: String = "",
        @SerialName("content") val text: String = "",
    )

    private fun esc(s: String): String = buildString {
        s.forEach {
            when (it) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(it)
            }
        }
    }
}
