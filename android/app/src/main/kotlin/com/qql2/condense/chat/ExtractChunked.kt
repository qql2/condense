package com.qql2.condense.chat

import com.qql2.condense.data.Diagnostics

/**
 * 分段提取（S192）：把一篇材料切成几段，**每段一次请求**，段与段之间串行。
 *
 * ## 什么时候走这条
 *
 * 整篇一次提完质量最好：模型一眼看到全部材料，跨段的边自然就出来了。
 * 但它要跑三到五分钟，而真机上这条流活不了那么久（见下）。所以两种时候切段：
 * 1. **材料够长**（≥1500 字）——整篇几乎注定跑不完，直接切段，省掉一次白花的整篇请求；
 * 2. **整篇跑失败且 0 个节点可捡**——短材料本来能整篇过，失败了再切段兜底。
 *
 * 真机现场（vivo PD2408，2026-12-07）：整篇请求在 11~100 秒之间被系统掐断，
 * 断的时候还在思考阶段、0 个节点可捡——再重发只是再买一次同样的失败。
 * 切段之后每次请求几十秒就能跑完，断也只断一段。
 *
 * ## 思考一律开到最大，不许关
 *
 * 降载手段**只有一种：缩短单次请求的正文**。
 * - 网关只认 `thinking.type`，`enabled` 本身就是最大档（`budget_tokens` /
 *   `reasoning_effort` 实测被忽略，见 ChatApi.complete 的注释）；
 * - 所以某段仍被掐断时，做法是**把这一段对半再切**，用更小的段重跑，
 *   思考照旧 enabled——不是「少想一点」，而是「少读一点」。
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

/** 小于这个字数的段不再对半切：再切每段只剩两三百字，提示词开销占比过高、边也更稀。 */
private const val MIN_SPLIT_CHARS = 600

/** 对半切最多几层：900 → 450 → 225 字，够小了。第一层成功率已经很高，第二层只是兜底。 */
private const val MAX_SPLIT_DEPTH = 2

/**
 * 跑完所有段。
 *
 * @param promptFor (段号从 0 开始, 总段数, 这一段正文) → (system, user)。失败返回 failure。
 * @param call 发一次请求（与 [ExtractStream] 的 call 同一个签名）。**思考档位由它决定，这里不改。**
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
    // 每段先试 2 次（含第一次）：第一次失败常见是网络抖一下；
    // 再失败就不拿同一条「思考几分钟」的请求赌第三次了，直接换成更小的段（见下）。
    maxAttemptsPerChunk: Int = 2,
    onLog: (String) -> Unit = {},
): ChunkedResult {
    var cp = checkpoint
    var attempts = 0
    var inTok = 0
    var outTok = 0
    var done = 0
    var lastReason: String? = null
    var single: String? = null

    fun result(reason: String?, stopped: Boolean = false) = ChunkedResult(
        content = mergeOrNull(cp, single, chunks.size),
        done = done,
        total = chunks.size,
        attempts = attempts,
        salvaged = cp.nodeCount,
        inTok = inTok,
        outTok = outTok,
        reason = reason,
        stopped = stopped,
        singleContent = single,
    )

    for ((idx, text) in chunks.withIndex()) {
        if (shouldStop()) return result("已停止（你点了停止）", stopped = true)
        onChunk(idx, chunks.size)

        var stoppedInSeg = false

        /**
         * 跑一段；跑不通就把**这一段正文**对半切、用更小的段重跑。
         *
         * 绝不动思考开关：`thinking` 一律由调用方给（提取恒为 enabled）。
         * 能压的只有「一次请求读多少字」。
         *
         * @return null = 这一段（连同它的所有子段）都跑完了；否则是失败原因。
         */
        suspend fun runSeg(text: String, depth: Int, label: String): String? {
            val prompt = promptFor(idx, chunks.size, text).getOrElse { e ->
                return "第 $label 段拼不出提示词：${e.message ?: e.javaClass.simpleName}"
            }
            // S234：进这一段之前断点里有多少节点。全是前面段落（或上次没跑完）的成果，
            // 用来让 ExtractStream 分清「这一段跑到一半断了」和「这是一段新原文」——
            // 分不清的话第 2 段起会被告知「连接被中断，只提尚未覆盖的部分」，
            // 于是把与本段重合的内容整段跳过。
            val nodesBeforeChunk = cp.nodeCount
            val r = ExtractStream(
                call = call,
                maxAttempts = maxAttemptsPerChunk,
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
                nodesBeforeChunk = nodesBeforeChunk,
                chunkTag = "第 $label 段",
            )
            attempts += r.attempts
            inTok += r.inTok
            outTok += r.outTok
            return when (r) {
                is ExtractStream.Outcome.Done -> {
                    single = r.content
                    cp = cp.copy(
                        nodes = PartialJson.dedupeNodes(cp.nodes + PartialJson.salvage(r.content).nodes),
                        edges = PartialJson.dedupeEdges(cp.edges + PartialJson.salvage(r.content).edges),
                        at = System.currentTimeMillis(),
                    )
                    onCheckpoint(cp)
                    onLog("第 $label 段完成（${r.attempts} 次请求，${cp.nodeCount} 个节点）")
                    null
                }

                is ExtractStream.Outcome.Stopped -> {
                    stoppedInSeg = true
                    r.reason
                }

                is ExtractStream.Outcome.Failed -> {
                    val subs = if (depth < MAX_SPLIT_DEPTH && text.length >= MIN_SPLIT_CHARS && !shouldStop()) {
                        splitInHalf(text)
                    } else {
                        emptyList()
                    }
                    if (subs.size >= 2) {
                        onLog(
                            "第 $label 段被掐断（${r.reason}），对半切成 ${subs.size} 段重跑" +
                                "（思考仍开到最大）",
                        )
                        Diagnostics.append("extract 第 $label 段对半切 ${subs.size} 段重跑：${r.reason}")
                        for ((j, sub) in subs.withIndex()) {
                            val why = runSeg(sub, depth + 1, "$label.${j + 1}")
                            if (why != null) return why
                        }
                        null
                    } else {
                        "第 $label 段没跑完：${r.reason}"
                    }
                }
            }
        }

        val why = runSeg(text, 0, "${idx + 1} / ${chunks.size}")
        if (why == null) {
            done++
            continue
        }
        lastReason = why
        if (stoppedInSeg) return result(why, stopped = true)
        break
    }

    return result(if (done == chunks.size) null else lastReason)
}

/** 把一段再对半切（走同一套切段规则：标题跟下一段、不删内容）。切不开就返回空。 */
private fun splitInHalf(text: String): List<String> {
    val half = (text.length / 2).coerceAtLeast(MIN_SPLIT_CHARS / 2)
    val subs = TextChunker.split(text, target = half, max = half + 200, minTail = MIN_SPLIT_CHARS / 2)
    return if (subs.size >= 2) subs else emptyList()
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
