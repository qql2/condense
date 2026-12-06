package com.qql2.condense.chat

import android.content.Context
import com.qql2.condense.data.AppPrefs

/**
 * S171：Agent 的运行时上限，全部来自设置页。
 *
 * 背景：原来这些是硬编码的（6 步工具、审计 8 条陈述/30 个节点、关系清单 200 条）。
 * 真机上「查 5 个孤立节点并补边」读到第 3 个就耗尽步数，一条提案都没出。
 * 现在默认 **0 = 不限**，需要克制时用户在「设置 → Agent」里填数字。
 *
 * 为什么是 object：AgentLoop / AgentTools 都是无 Context 的纯函数，
 * 让它们每次调用都传一遍 limits 会把测试和调用点弄脏；启动时 [load] 一次即可。
 * 设置页改完会立刻再 [load] 一次，不需要重启 App。
 */
object AgentLimits {
    /** 一次任务最多几轮工具调用；0 = 不限。 */
    @Volatile var maxSteps: Int = 0

    /** graph.audit 一次最多列几个节点；0 = 不限。 */
    @Volatile var auditNodes: Int = 0

    /** graph.audit 每个节点最多列几条陈述；0 = 不限。 */
    @Volatile var auditStatements: Int = 0

    /** 搜索/关系/列表类工具默认最多列几条；0 = 不限。 */
    @Volatile var listLimit: Int = 0

    /** 工具观察累计字符预算；0 = 不限（可能撑爆上下文，用户自己负责）。 */
    @Volatile var observeChars: Int = 0

    /** 单个工具结果最多多少字；0 = 不限。 */
    @Volatile var toolResultChars: Int = 0

    fun load(ctx: Context) {
        maxSteps = AppPrefs.agentMaxSteps(ctx)
        auditNodes = AppPrefs.agentAuditNodes(ctx)
        auditStatements = AppPrefs.agentAuditStatements(ctx)
        listLimit = AppPrefs.agentListLimit(ctx)
        observeChars = AppPrefs.agentObserveChars(ctx)
        toolResultChars = AppPrefs.agentToolResultChars(ctx)
    }

    /** 0 / 负数 = 不限；返回 null 供 `take` 判断。 */
    fun cap(n: Int): Int? = if (n > 0) n else null
}
