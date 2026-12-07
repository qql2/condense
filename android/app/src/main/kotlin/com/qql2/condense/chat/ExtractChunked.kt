package com.qql2.condense.chat

import com.qql2.condense.data.Diagnostics

/**
 * 分段提取（S192）：把一篇材料切成几段，**每段一次请求**，段与段之间串行。
 *
 * ## 什么时候走这条
 *
 * 整篇一次提完质量最好：模型一眼看到全部材料，跨段的边自然就出来了。
 * 但它要跑三到五分钟，而真机上这条流活不了那么久（见下）。所以两种时候切段：
 * 1. **材料够长**（≥ [TextChunker] 那条约 1.5k 字）——整篇几乎注定跑不完，
 *    直接切段，省掉一次白花的整篇请求；
 * 2. **整篇跑失败且 0 个节点可捡**——短材料本来能整篇过，失败了再切段兜底。
 *
 * 真机现场（vivo PD2408，2026-12-07）：整篇请求在 11~100 秒之间被系统掐断，
 * 断的时候还在思考阶段、0 个节点可捡——再重发只是再买一次同样的失败。
 * 切段之后每次请求几十秒就能跑完，断也只断一段。
 *
 * ## 代价（写清楚，别装作没有）
 *
 * - 后一段看不到前一段刚提出的新概念（提示词里的 known_concepts 只含**已经在库里**的），
 *   所以跨段的边会比整篇少。
 * - 段数 × 一次的固定开销（系统提示词）会多花一点 token。
 *
 * 换来的是「长材料在会被掐断的网络里也能提完」。用户要的是这个。
 *
 * ## 断点
 *
 * 段与段共用同一个断点（按材料名 + 正文指纹存），所以：
 * - 第 2 段断了，捡回的节点进断点，第 2 段重试时能带着「这些已经收到了」；
 * - 进程被杀，冷启动续跑还能从断点里的节点接着拼。
 */
data class ChunkedResult(
    /** 合并后的 JSON（交给内核落盘）。null = 一个完整节点都没拿到。 */
    val content: String?,
    /** 跑完的段数。 */
    val done: Int,
    /** 总段数。 */
    val total: Int,
    val attempts: Int,
    val salvaged: Int,
    val inTok: Int,
    val outTok: Int,
    /** 有段没跑完时的原因（null = 全部段都跑完了）。 */
    val reason: String? = null,
    /** 用户点了停止。 */
    val stopped: Boolean = false,
    /** 被外部硬中断（切库）。 */
    val aborted: Boolean = false,
    /** 最后一段的原始回复——只有一段时直接用它，形状保真。 */
    val singleContent: String? = null,
)

/**
 * 跑完所有段。
 *
 * @param promptFor (段号从 0 开始, 总段数, 这一段正文) → (system, user)。失败返回 failure。
 * @param call 发一次请求（与 [ExtractStream] 的 call 同一个签名）。
 */
suspend fun runChunked(
    chunks: List<String>,
    materialName: String,
    promptFor: (Int, Int, String) -> Result<Pair<String, String>>,
    call: (system: String, user: String, onDelta: (ChatDelta) -> Unit) -> ChatResult,
    checkpoint: ExtractCheckpoint,
    onCheckpoint: (ExtractCheckpoint) -> Unit,
    onChunk: (Int, Int) -> Unit = { _, _ -> },
    onDelta: (ChatDelta) -> Unit,
    shouldStop: () -> Boolean,
    isForeground: () -> Boolean,
    onHold: (String) -> Unit,
    // 每段先试 2 次（含第一次）：第一次失败常见是网络抖一下；再失败就别再拿同一条
    // 「思考三分钟」的请求赌第三次了，直接换关掉思考的版本（见 [callNoThinking]）。
    maxAttemptsPerChunk: Int = 2,
    /**
     * 关掉思考的同一个 `call`（S192）。
     *
     * 为什么需要它：真机实测这一篇光「思考」就写了 66,580 字，正文 42,261 字，
     * 整条流跑了 4 分 7 秒——而主力机那条流在 11~100 秒就被系统掐断。
     * 也就是说：**思考占了这条流六成的时间**，而它全在被掐断之前。
     *
     * 所以每段失败之后还有一招：同一段正文、关掉思考再跑一次。
     * 段小了、思考没了，一次请求 30~60 秒，落回实测能活下来的窗口里。
     * 质量上确实差一点（少了一层自查），但总比「一个节点都没有」强。
     */
    callNoThinking: ((system: String, user: String, onDelta: (ChatDelta) -> Unit) -> ChatResult)? = null,
    onLog: (String) -> Unit = {},
): ChunkedResult {
    var cp = checkpoint
    var attempts = 0
    var inTok = 0
    var outTok = 0
    var done = 0
    var lastReason: String? = null
    var single: String? = null

    for ((idx, text) in chunks.withIndex()) {
        if (shouldStop()) {
            return ChunkedResult(
                mergeOrNull(cp, single, chunks.size),
                done, chunks.size, attempts, cp.nodeCount, inTok, outTok,
                reason = "已停止（你点了停止）", stopped = true, singleContent = single,
            )
        }
        onChunk(idx, chunks.size)
        val prompt = promptFor(idx, chunks.size, text).getOrElse { e ->
            lastReason = "第 ${idx + 1} 段拼不出提示词：${e.message ?: e.javaClass.simpleName}"
            break
        }
        // 每一段都是独立的一轮「整篇」：段内该有的重试、等前台、断点续跑一样不少。
        fun runOne(useCall: (String, String, (ChatDelta) -> Unit) -> ChatResult, tries: Int) =
            ExtractStream(
                call = useCall,
                maxAttempts = tries,
                shouldStop = shouldStop,
                isForeground = isForeground,
                onHold = onHold,
            ).run(
                checkpoint = cp,
                system = prompt.first,
                user = prompt.second,
                onDelta = onDelta,
                onCheckpoint = { next ->
                    cp = next
                    onCheckpoint(next)
                },
            )

        var r = runOne(call, maxAttemptsPerChunk)
        attempts += r.attempts
        inTok += r.inTok
        outTok += r.outTok
        // 这一段的流还是被掐断了 → 同一段**关掉思考**再跑一次。
        // 只换思考，不换别的：提示词、正文、断点全都一样，命中注定要比从头再来省。
        if (r is ExtractStream.Outcome.Failed && callNoThinking != null && !shouldStop()) {
            val why = r.reason
            onLog("第 ${idx + 1} / ${chunks.size} 段被掐断（$why），关掉思考重跑这一段")
            Diagnostics.append("extract 第 ${idx + 1} 段改不思考重跑：$why")
            val again = runOne(callNoThinking, 2)
            attempts += again.attempts
            inTok += again.inTok
            outTok += again.outTok
            r = again
        }
        when (r) {
            is ExtractStream.Outcome.Done -> {
                done++
                single = r.content
                cp = cp.copy(
                    nodes = PartialJson.dedupeNodes(cp.nodes + PartialJson.salvage(r.content).nodes),
                    edges = PartialJson.dedupeEdges(cp.edges + PartialJson.salvage(r.content).edges),
                    at = System.currentTimeMillis(),
                )
                onCheckpoint(cp)
                onLog("第 ${idx + 1} / ${chunks.size} 段完成（${r.attempts} 次请求，${cp.nodeCount} 个节点）")
            }
            is ExtractStream.Outcome.Stopped -> {
                return ChunkedResult(
                    mergeOrNull(cp, single, chunks.size),
                    done, chunks.size, attempts, cp.nodeCount, inTok, outTok,
                    reason = r.reason, stopped = true, singleContent = single,
                )
            }
            is ExtractStream.Outcome.Failed -> {
                lastReason = "第 ${idx + 1} / ${chunks.size} 段没跑完：${r.reason}"
                break
            }
        }
    }

    val content = mergeOrNull(cp, single, chunks.size)
    return ChunkedResult(
        content = content,
        done = done,
        total = chunks.size,
        attempts = attempts,
        salvaged = cp.nodeCount,
        inTok = inTok,
        outTok = outTok,
        reason = if (done == chunks.size) null else lastReason,
        singleContent = single,
    )
}

/**
 * 只有一段且跑成了 → 直接用原文（保真）；否则把断点里的节点/边拼成一份 JSON。
 * 一个节点都没有 → null（调用方按失败处理，别拿 `{"nodes":[]}` 去糊内核）。
 */
private fun mergeOrNull(cp: ExtractCheckpoint, single: String?, total: Int): String? {
    if (total <= 1 && !single.isNullOrBlank()) return single
    if (cp.isEmpty) return null
    return PartialJson.assemble(cp.nodes, cp.edges)
}
