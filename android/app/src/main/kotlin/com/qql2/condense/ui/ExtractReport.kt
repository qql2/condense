package com.qql2.condense.ui

import com.qql2.condense.data.CoreOps
import com.qql2.condense.data.VendorKeepAlive

/**
 * 一炉提取的累计账本（S112）。
 *
 * 为什么把它从 `runExtract` 里搬出来：这段累加与摘要原来写在 250 行协程里，
 * 一层层 `if` 嵌在 `finally` 中间，**没法测**。于是「0 条关系时该怎么解释」
 * 这类最容易说错话的地方，只能靠读代码。
 *
 * 现在它是纯数据 + 纯函数：给一串结局，出同一条摘要。三条用例守着
 * （见 `ExtractReportTest`）——尤其是「全部重复的边不能报成模型没给」。
 */
data class ExtractTally(
    val nodesNew: Int = 0,
    val nodesMerged: Int = 0,
    val edgesNew: Int = 0,
    val statements: Int = 0,
    /** 无引文的陈述数（进待审）。 */
    val inferred: Int = 0,
    /** 引文对不上原文的条数。 */
    val citeWarn: Int = 0,
    /** 源节点不存在被丢掉的边。 */
    val dangling: Int = 0,
    /** 字段名不对被跳过的条目。 */
    val skipped: Int = 0,
    /** 已经存在、被去重掉的边。 */
    val dupEdges: Int = 0,
    /**
     * S165：被本节点自己的关系说明覆盖、因而没有入库的陈述。
     *
     * 不是丢数据（同一条信息在关系里），但**必须说出来**：用户看到「模型写了两句、
     * 库里只剩一句」时，第一反应是「吞了」。
     */
    val redundant: Int = 0,
    val doneNames: List<String> = emptyList(),
    val failed: List<String> = emptyList(),
    /** S170：被中止（后台等前台超时）的篇。不是用户点停，也不是失败。 */
    val stopped: List<String> = emptyList(),
) {
    /** 这一炉动过的节点数（新增 + 合并进已有）。 */
    val touched: Int get() = nodesNew + nodesMerged

    /** 有结论的篇数（成功 + 失败）。 */
    val settled: Int get() = doneNames.size + failed.size

    fun plus(name: String, st: CoreOps.ExtractResult): ExtractTally = copy(
        nodesNew = nodesNew + st.newNodes,
        nodesMerged = nodesMerged + st.mergedNodes,
        edgesNew = edgesNew + st.edges,
        statements = statements + st.statements,
        inferred = inferred + st.inferred,
        citeWarn = citeWarn + st.citationErrors.size,
        dangling = dangling + st.danglingEdges.size,
        skipped = skipped + st.skipped.size,
        dupEdges = dupEdges + st.dupEdges,
        redundant = redundant + st.redundant.size,
        doneNames = doneNames + name,
    )

    fun fail(name: String, why: String): ExtractTally =
        copy(failed = failed + "$name：$why")

    /** 中止不是失败：留在未提取队列里，断点也保留。 */
    fun stop(name: String, why: String): ExtractTally =
        copy(stopped = stopped + "$name：$why")
}

/*
 * S161：`extractRejectReason` 退役。
 *
 * 它守的是「模型输出被截断时，半截 JSON 不许进内核」（S126）。
 * 现在这道关由 ExtractStream 守，而且守得更严：
 * 截断的回复**先当半截处理**——捞出已经完整写完的节点，带进下一轮续跑；
 * 续不动就不落盘，材料仍是「未提取」，用户能重提。
 *
 * 口径搬到了 ExtractStream 里（`truncated` 分支），单测也跟过去了。
 */

/**
 * 空材料在**调用模型之前**就该被拦下来（S147 真机发现）。
 *
 * 0 字节或只有空白的 .md 照样送进模型：真机实测一次「空材料」发了 2436B 请求、
 * 生成 1 个凭空的节点——既花钱又污染图谱。更糟的是材料会被标成「已提取」，
 * 用户后来补上正文却再也提不了。
 *
 * 返回 null = 有正文可用；否则是可直接给用户看的失败原因。
 * 判据用 `isBlank()`：只有空白/换行也算空，别让模型去猜一个空文件。
 */
fun blankMaterialReason(text: String): String? = if (text.isBlank()) {
    "这篇材料是空的，没有送给模型；补上正文后可以重提"
} else {
    null
}

/**
 * 失败看起来像「连接被中途掐断」吗？
 *
 * 为什么要有这个判据：连接断了有好几种，处置完全不同——
 * - 域名解析不了 / 对方拒连：网络或地址错了，改配置才有用；
 * - 连上了、发出去了、然后断了：**有人掐了这条连接**。
 *
 * 第二种在真机上绝大多数是「系统在后台回收了连接」。用户看到的却只是
 * 「SocketException: Software caused connection abort」——六个字，谁也不知道该干什么。
 */
fun looksLikeCutConnection(reason: String): Boolean =
    listOf(
        "connection abort", "SocketException", "EOFException", "ProtocolException",
        "unexpected end of stream", "socket closed", "Connection reset", "StreamResetException",
    ).any { reason.contains(it, ignoreCase = true) }

/**
 * 「连接被掐了」而且**应用不在电池优化白名单**里 → 给一条能直接照做的建议。
 *
 * 为什么这条值得单独判：S57 的实测已经证明（ColorOS 三层保活全在仍 95 秒 abort，
 * 加白名单后 187 秒 HTTP 200）——厂商 ROM 的后台管控**无视**前台服务 + CPU 锁 +
 * Wi-Fi 锁，只有进了白名单才跑得完。用户不点那个入口，提取在后台就是会断。
 *
 * 所以这句提示不是安慰，是**唯一能真正解决这个问题的动作**。
 *
 * S162 修正：原来这里只要「已在白名单」就返回 null，于是在 vivo 上什么提示都不给——
 * 而 vivo 恰恰是**白名单里照样被冻结**的那种机器（实测 `dumpsys power` 里
 * `condense:extract` 被标 DISABLED 且进程在 freezer 里，CPU 零调度）。
 * 对这类机器，断连提示必须继续说下去，只是要指向正确的那一层开关。
 *
 * @param ignoringBatteryOptimizations 应用当前是否已在 AOSP 的电池优化白名单里
 * @param vendorLayer 这台手机的厂商是否在 AOSP 之外另有一层后台管控（vivo/小米/OPPO 等）
 * @param advice 具体该去开什么，由 [VendorKeepAlive.cutFixAdvice] 按机型生成
 */
fun batteryCutHint(
    reason: String,
    ignoringBatteryOptimizations: Boolean,
    vendorLayer: Boolean = false,
    advice: String = "把「凝结」加进电池优化白名单（下面有入口），不然切后台就会断",
): String? = when {
    // 不像「被掐断」：别把网络错误说成电池问题。
    !looksLikeCutConnection(reason) -> null
    // 在 AOSP 白名单里、且这台机器没有第二层管控：确实没什么可让用户做的。
    ignoringBatteryOptimizations && !vendorLayer -> null
    // 其余情况（尤其 vivo）：照实说，且说清是哪一层开关。
    else -> "手机在后台掐掉了这条连接：$advice"
}

/**
 * 「模型给了关系，但一条都没挂上」的原因。
 *
 * 四种可能，**顺序有讲究**：字段名不对（最可能是模型的问题）→ 源节点不存在
 * （本次没切出那个节点）→ 已存在被去重（不是失败，是重复劳动）→ 没给。
 *
 * 漏掉第三种会直接误导用户：界面说「这次模型没给关系——可以重提一次试试」，
 * 而他重提一次还会是 0 条，再白花一次调用（S112）。
 */
fun noEdgeReason(skipped: Int, dangling: Int, dup: Int): String? = when {
    skipped > 0 -> "$skipped 个条目字段名不对被跳过"
    dangling > 0 -> "$dangling 条因源节点不存在被丢弃"
    dup > 0 -> "$dup 条关系已存在，去重了"
    else -> null
}

/**
 * 一炉提取结束后卡片上那句话。
 *
 * 三条规矩：
 * 1. 0 条关系必须解释，且要解释对（见 [noEdgeReason]）；
 * 2. 全部失败时先说失败——旧版开头永远是「新增 0 个节点，0 条关系」，
 *    真正的原因被推到句末，用户读到的第一眼是「好像成功了」；
 * 3. 停止（用户点停）与跑完是两种事实，不许混成一句。
 */
fun extractSummary(t: ExtractTally, cancelled: Boolean): String {
    val done = t.doneNames.size
    if (cancelled) return "已停止：完成 $done 篇，失败 ${t.failed.size} 篇"
    // S170：后台等前台超时是中止，不是完成。材料仍在未提取队列，断点保留。
    if (done == 0 && t.stopped.isNotEmpty()) {
        return "已中止：${t.stopped.first()}；材料仍算未提取，可回前台重提或续跑"
    }
    if (done == 0 && t.failed.isNotEmpty()) {
        return if (t.failed.size == 1) {
            "提取失败：${t.failed.first()}"
        } else {
            "全部失败（${t.failed.size} 篇）：${t.failed.first()}"
        }
    }
    return buildString {
        append("新增 ${t.nodesNew} 个节点")
        if (t.nodesMerged > 0) append("、合并进已有 ${t.nodesMerged} 个")
        append("，${t.edgesNew} 条关系")
        // 0 条关系必须解释：不说清，用户只能以为系统坏了
        if (t.edgesNew == 0 && t.touched > 0) {
            val why = noEdgeReason(t.skipped, t.dangling, t.dupEdges)
            append(if (why != null) "（$why，见诊断日志）" else "（这次模型没给出关系——可以重提一次试试）")
        } else if (t.dangling > 0) {
            append("（另有 ${t.dangling} 条因找不到源节点被丢弃）")
        }
        append("，涉及 ${t.statements} 条陈述")
        // 被关系说清的那几条没有入库：说清楚「去哪了」，否则看起来像被吞了
        if (t.redundant > 0) append("（另 ${t.redundant} 条已在关系里，没有重复存）")
        if (t.inferred > 0) append("；其中 ${t.inferred} 条无引文（进待审）")
        if (t.citeWarn > 0) append("；${t.citeWarn} 条引文对不上原文（请核对）")
        if (t.failed.isNotEmpty()) append("。失败 ${t.failed.size} 篇：${t.failed.first()}")
    }
}

/** 总进度条上的一格。 */
enum class StepState {
    /** 这篇成功进图了。 */
    DONE,

    /** 这篇失败了（失败原因见面板下方那行字）。 */
    FAILED,

    /** 这篇被用户叫停了（S161）。不是失败——用户是自己叫停的。 */
    STOPPED,

    /** 正在跑这一篇。 */
    CURRENT,

    /** 还没轮到。 */
    TODO,
}

/**
 * 总进度条的每一格。
 *
 * `i < done` 那种写法隐含「成功的是前 done 篇」。中间有一篇失败时，这个假设就塌了：
 * 失败那篇被画成「还没开始」、后一篇已成功的被画成「还没到」——一格错位，后面全错。
 * 循环是顺序跑的，所以「已有结论的」一定是 0..settled-1 这一段，再单独把失败的挑出来。
 */
fun stepStates(run: ExtractRun): List<StepState> = List(run.total) { i ->
    when {
        i in run.stoppedIdx -> StepState.STOPPED
        i in run.failedIdx -> StepState.FAILED
        i < run.settled -> StepState.DONE
        i == run.index && !run.finished -> StepState.CURRENT
        else -> StepState.TODO
    }
}

// ── S140：面板标题 / 通知文案 ──────────────────────────────────────────
// 全是纯函数：这些字要出现在通知栏，用户不在 App 里也能看见，说错比不显示更糟。

/**
 * 面板标题。旧版只看 `cancelled / finished`，于是**整批全失败**也写「提取完成」——
 * 错误被挤到卡片底部一行小字里。判定放这里，配单测锁住。
 */
fun extractTitle(run: ExtractRun): String = when {
    run.cancelled -> "已停止"
    !run.finished -> "正在提取"
    run.total > 0 && run.failed.size >= run.total -> "提取失败"
    run.failed.isNotEmpty() -> "提取完成（${run.failed.size} 篇失败）"
    else -> "提取完成"
}

/**
 * 进行中通知的一行。只报已经发生的事实（第几篇、哪一段、真收到了多少字），
 * 不按时间插值——S35 已经否掉过假进度条。
 *
 * ## 为什么篇数搬去了标题（S230）
 *
 * 原来这一行是 `第 3 / 25 篇 · 等模型 · 已收 思考 1234 字 / 正文 5678 字`，三十多个字。
 * 通知**折叠**时（IMPORTANCE_LOW 的通道在不少 ROM 上默认折进「其他通知」）只露标题，
 * 而标题固定是「正在提取」——于是用户看到的是一条几分钟不变的静态通知，
 * 判断不出来到底还在跑还是卡死了。这正是「多篇提取看不出在不在工作」的来源。
 *
 * 现在：会变的数字搬进 [extractNotifTitle]，这一行只留阶段与字数明细（展开才要细看）。
 *
 * @param idleSec 距上次收到数据过了多少秒；负数 = 不显示（刚起或已结束）。
 * 这个数字是给「卡住」用的：它涨到几十秒还没归零，就是真的没在收东西了。
 */
fun extractNotifLine(
    index: Int,
    total: Int,
    stage: ExtractStage,
    thinkingChars: Int,
    textChars: Int,
    idleSec: Int = -1,
): String = buildString {
    append(stage.label)
    if (thinkingChars > 0 || textChars > 0) {
        append(" · 已收 ")
        if (thinkingChars > 0) append("思考 ").append(thinkingChars).append(" 字 / ")
        append("正文 ").append(textChars).append(" 字")
    }
    if (idleSec >= NOTIF_QUIET_SEC) {
        append(" · ").append(idleSec).append(" 秒无新数据")
    }
}

/**
 * 多久没收到数据才值得在通知里说一句（S230）。
 *
 * 阈值不能太小：流式帧之间本来就有几十上百毫秒的空档，正常输出时也会偶尔停一两秒，
 * 每次都写「2 秒无新数据」等于噪音。十五秒以上一个字没来，才是真值得一看的信号。
 */
const val NOTIF_QUIET_SEC = 15

/**
 * 进行中通知的**标题**（S230）。标题是折叠状态下唯一可见的一行，所以「会动的数字」
 * 必须放在这里：篇数 + 已收字数，每推一次就变一次。
 *
 * 只改「正在提取」这一种：出错（「提取出现问题」）、停止中（「正在停止」）时标题是**结论**，
 * 往后加数字会把结论冲淡。
 */
fun extractNotifTitle(
    base: String,
    index: Int,
    total: Int,
    thinkingChars: Int,
    textChars: Int,
): String {
    if (base != TITLE_RUNNING) return base
    val i = (index + 1).coerceAtMost(total.coerceAtLeast(1))
    val chars = if (textChars > 0) textChars else thinkingChars
    return buildString {
        append(TITLE_RUNNING).append(' ').append(i).append('/').append(total)
        if (chars > 0) append(" · ").append(chars).append(" 字")
    }
}

/** 「正在提取」这个字面量出现在三处（初值、标题判断、面板），抽出来免得改一处漏两处。 */
const val TITLE_RUNNING = "正在提取"


/** 终态通知的标题 + 正文。返回 Pair 而不是两处各拼一次，免得标题和正文说反。 */
fun extractFinishNotice(run: ExtractRun): Pair<String, String> = when {
    run.cancelled -> {
        // S142：0 完成 0 失败时，旧文案「完成 0 / 1 篇，失败 0 篇」看不出有一篇没处理。
        // 把「未处理、是否落盘、能不能重提」说清楚，切库中断尤其需要。
        val left = (run.total - run.done - run.failed.size - run.stopped.size).coerceAtLeast(0)
        val tail = when {
            run.aborted && left > 0 -> " · $left 篇未处理，切库中断未落盘可重提"
            left > 0 -> " · $left 篇未处理，材料仍算未提取可重提"
            else -> ""
        }
        // S161：被叫停的那几篇单独说，别混进「失败」里——用户是自己叫停的。
        val stoppedPart = if (run.stopped.isEmpty()) "" else "，已停止 ${run.stopped.size} 篇"
        "已停止" to "完成 ${run.done} / ${run.total} 篇，失败 ${run.failed.size} 篇$stoppedPart$tail"
    }
    run.total > 0 && run.failed.size >= run.total ->
        "提取失败" to "全部 ${run.total} 篇失败：${run.failed.firstOrNull().orEmpty().take(90)}"
    run.failed.isNotEmpty() ->
        "提取完成（${run.failed.size} 篇失败）" to
            "完成 ${run.done} / ${run.total} 篇 · ${run.failed.first().take(90)}"
    // S170：后台等前台超时走 Stopped，以前会落到最后的「提取完成」，
    // 用户看到「完成 0/1 篇」但没有任何节点。中止必须单独说。
    run.stopped.isNotEmpty() ->
        "提取已中止" to
            "完成 ${run.done} / ${run.total} 篇，已中止 ${run.stopped.size} 篇；材料仍算未提取，可重提"
    else -> "提取完成" to "完成 ${run.done} / ${run.total} 篇"
}

/**
 * 要不要在材料卡片上留一个「看过程」入口（S144 真机发现）。
 *
 * 原来这个入口和「提取未提取的」按钮一起包在 `if (list.isNotEmpty())` 里：
 * 切库中断后新库可能一篇材料都没有，整行被隐藏，用户只剩一句紫色的
 * 「已停止：完成 0 篇，失败 0 篇」——看起来像链接，实际点不动；
 * 终态通知却写着「点开看过程」。入口必须与「有没有材料」解耦。
 *
 * 收起面板时才需要；面板开着就别再给一个重复的入口。
 */
fun shouldShowReviewEntry(run: ExtractRun?, panelOpen: Boolean): Boolean =
    run?.finished == true && !panelOpen

/**
 * 这一炉算不算「被叫停」（S153：从 DataScreen 抽出来，生产与测试共用同一份判据）。
 *
 * 三个来源都要看：
 * - `run.cancelled`：循环里检测到取消时写的；
 * - `stopRequested`：用户点「停止」，只拦下一篇；
 * - `abortRequested`：切库等外部硬中断，独立标志，不受 stop()/catch 写 runState
 *   的竞态影响（S151）。
 *
 * 抽成纯函数前，测试只能把 DataScreen 里的表达式抄一遍再验证抄件——
 * 生产改了测试不会跟着变，是典型的同源同义假通过。
 */
fun wasCancelled(
    run: ExtractRun?,
    stopRequested: Boolean,
    abortRequested: Boolean,
): Boolean = (run?.cancelled ?: false) || stopRequested || abortRequested
