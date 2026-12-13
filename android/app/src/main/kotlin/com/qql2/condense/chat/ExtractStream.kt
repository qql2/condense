package com.qql2.condense.chat

import com.qql2.condense.data.Diagnostics

/** 压成一行，免得 diag.log 被换行撑爆。 */
private fun oneLine(s: String): String =
    s.replace("\n", " ").replace("\r", " ").trim()

/**
 * 一篇材料的模型调用 + **断点续跑**（S161）。
 *
 * ## 为什么要有这一层
 *
 * 修复前，提取的失败处理是「重试一次」——而重试是**把整个请求从零重发一遍**。
 * 真机实测（主力机 vivo PD2408）：第一遍跑了 272 秒后被系统 abort，
 * 重试把 272 秒的成果整个扔掉、重新花一遍钱，第二遍又断 → 这篇归零。
 *
 * 用户点的是「提取新的文档」，看到的却是「提取失败，0 个节点」。
 *
 * ## 断点续跑怎么做
 *
 * 大模型是无状态的：断掉的那条流**没法从中间接上**。所以能续的不是「那条流」，
 * 是**已经收到的内容**：
 *
 * 1. 流断 → 从收到的半截 JSON 里**捞出完整的节点与边**（[PartialJson]）。
 * 2. 把它们**带进下一次请求**：告诉模型「这些已经收到了，只补剩下的」。
 * 3. 新回复到达 → 与断点里的内容**按语义去重合并**（同 title 的节点只留一个）。
 * 4. 合并结果一次性交给内核落盘（**只落一次**，不会重复计数）。
 *
 * 第 2 步那句「只补剩下的」是唯一的软肋：模型可能不听、可能重说。
 * 所以第 3 步必须去重——按 title 而不是按文本，重说一遍也只会留一份。
 *
 * ## 为什么断点要落盘
 *
 * 断网只是小场面。切后台被系统掐断、进程被杀、用户杀 App——这些都会让流停在半路。
 * 已经付过钱的推理不该跟着进程一起没。所以每捞到一批就写一次盘（原子覆盖写）。
 *
 * ## 什么时候放弃
 *
 * - 捞不到任何完整节点 → 重试也只是从头再来，**第二轮还不行就停**（别无限烧钱）。
 * - 达到 [maxAttempts] 上限。
 */
class ExtractStream(
    /**
     * 发一次请求。抽成 lambda 是为了能单测：真发请求要钱、要网、还不确定。
     *
     * @param onDelta 流式增量
     */
    private val call: (system: String, user: String, onDelta: (ChatDelta) -> Unit) -> ChatResult,
    /** 最多试几轮（含第一轮）。 */
    private val maxAttempts: Int = 3,
    /**
     * 用户喊停了就别再发新一轮请求（S161）。
     *
     * 为什么要单独问一句：S140 的停止只是「拦下一篇」，当前篇照常跑完。
     * 有了断点续跑之后，一篇材料最多会发 **3 轮**请求——用户点了停止，
     * 后面那两轮就不该再发出去（那是在烧用户的钱）。
     *
     * 默认恒假 = 没人管这件事时的老行为。
     */
    private val shouldStop: () -> Boolean = { false },
    /**
     * 现在是不是在前台（S164）。
     *
     * 为什么提取要关心这件事：真机上「切后台 → 系统掐断连接」不是偶发，是稳定行为。
     * 而掐断的那一刻往往还在思考阶段（正文 0 字），捞不出任何节点——重发只能整篇重来。
     * **在后台重来必被再掐一次**（实测一炉 4 次请求、全部 0 字、钱照扣）。
     * 所以什么都捞不到时，先等用户回到前台，再发下一轮。
     *
     * 默认恒真 = 没人管这件事时的老行为（也方便单测）。
     */
    private val isForeground: () -> Boolean = { true },
    /** 等前台/等重试时的说明，空串 = 清掉。UI 拿它显示「为什么停住了」。 */
    private val onHold: (String) -> Unit = {},
    /** 等前台时多久看一次。单测传 10ms。 */
    private val holdPollMs: Long = 1_000,
) {

    /** 一篇材料的最终结果。 */
    sealed interface Outcome {
        /** 实际发了几轮请求（第一轮算 1）。 */
        val attempts: Int
        /** 从断流里捞回来的节点数。 */
        val salvaged: Int
        /** 这次花掉多少 token（跨轮累加）。 */
        val inTok: Int
        val outTok: Int

        /**
         * 跑成了。[content] 是**合并后**的完整 JSON，可以直接交给内核。
         */
        data class Done(
            val content: String,
            override val attempts: Int,
            override val salvaged: Int,
            override val inTok: Int = 0,
            override val outTok: Int = 0,
        ) : Outcome

        /** 没跑成。[reason] 要能直接给用户看。 */
        data class Failed(
            val reason: String,
            override val attempts: Int,
            override val salvaged: Int,
            override val inTok: Int = 0,
            override val outTok: Int = 0,
        ) : Outcome

        /**
         * **用户喊停**（S161）。
         *
         * 跟 [Failed] 分开是因为它不是失败：
         * - 不该在账本上记成「失败 N 篇」（用户是自己叫停的）；
         * - 该说的是「已收到的 N 个概念存着了，下次提取接着来」，
         *   而不是一句吓人的报错；
         * - 这一篇**不落盘**（回复不完整，落地会把这篇标成「已提取」，
         *   后半篇知识静默丢失——那是 S126 踩过的坑）。
         */
        data class Stopped(
            val reason: String,
            override val attempts: Int,
            override val salvaged: Int,
            override val inTok: Int = 0,
            override val outTok: Int = 0,
        ) : Outcome
    }

    /**
     * 跑一篇材料。
     *
     * @param checkpoint 已有断点（一般是空的；跨进程续跑时从盘上读来）
     * @param onCheckpoint 每轮之后回调一次，调用方负责把它写盘
     */
    fun run(
        checkpoint: ExtractCheckpoint,
        system: String,
        user: String,
        onDelta: (ChatDelta) -> Unit,
        onCheckpoint: (ExtractCheckpoint) -> Unit = {},
        /**
         * 这一段开始时断点里已有多少节点（分段提取用，S234）。
         *
         * 用来区分两种长得一样、其实完全不同的事：
         * - `cp.nodeCount > nodesBeforeChunk` = **这一段自己**跑了一半断了，要续跑；
         * - `cp.nodeCount == nodesBeforeChunk` = 断点里的东西全是**前面几段**的，这是一段新的原文。
         *
         * 不分这两个，第 2 段起就会被告知「连接被中断，只提尚未覆盖的部分」——
         * 结果是把与本段重合的概念整段跳过（真机日志：1.4 万字切 19 段，段段如此）。
         */
        nodesBeforeChunk: Int = 0,
        /** 分段标签，如「第 3 / 19 段」。null = 整篇提取，不是分段。 */
        chunkTag: String? = null,
    ): Outcome {
        var cp = checkpoint
        var attempt = 0
        var lastReason = "请求失败（无详情）"
        // 记账要跨轮累加：续跑是**好几次**模型调用，每次都花了钱。
        // 只记最后一轮的话，账单上会凭空少掉前几轮（S63 踩过：超时那次没落账）。
        var inTok = 0
        var outTok = 0

        while (attempt < maxAttempts) {
            // S161：用户喊停就不再发新请求了。
            // 断点已经存着（每轮都写盘），下次提取从那儿接着来。
            if (shouldStop()) {
                return Outcome.Stopped(
                    "已停止（你点了停止）", attempt, cp.nodeCount, inTok, outTok,
                )
            }
            attempt++
            val round = attempt
            // 每轮一个「轮次号」：把 ChatApi 内部的尝试次数也编进去，
            // 这样**任何一次重发**都会让 attempt 变化，UI 那边就知道该清缓冲了。
            //
            // S169：流式期间也要**周期性落断点**。以前只在「这一轮失败/截断」时才写盘，
            // 进程被系统杀掉时最后一轮一个节点都没存——冷启动再回来只能从零重跑。
            // 现在每收到约 1.2k 字、且距上次写盘 ≥1.5s，就从半截 JSON 里捞完整节点落盘。
            // 只写完整节点，半截的那个留到下一帧；写盘是原子覆盖，重复写不会产生副本。
            val streamBuf = StringBuilder()
            var lastCkptAt = 0L
            var lastCkptLen = 0
            val emit: (ChatDelta) -> Unit = { d ->
                if (d.kind == ChatDelta.Kind.TEXT) streamBuf.append(d.chunk)
                val now = System.currentTimeMillis()
                if (streamBuf.length - lastCkptLen >= 1_200 && now - lastCkptAt >= 1_500) {
                    lastCkptAt = now
                    val got = PartialJson.salvage(streamBuf.toString())
                    if (!got.isEmpty) {
                        cp = absorb(cp, got, attempt)
                        onCheckpoint(cp)
                        lastCkptLen = streamBuf.length
                    }
                }
                onDelta(d.copy(attempt = round * 100 + d.attempt))
            }
            // 本段自己已经收到过东西 → 真的是「这一条回复断了在续」；
            // 否则断点里的东西全是前面段落的成果，这是一段新原文（S234）。
            val isNewChunk = cp.nodeCount > 0 && cp.nodeCount <= nodesBeforeChunk && chunkTag != null
            val askUser = when {
                cp.isEmpty -> user
                isNewChunk -> nextChunkUser(user, cp, chunkTag!!)
                else -> resumeUser(user, cp)
            }
            if (!cp.isEmpty) {
                // S169：续跑证据。只记数目，不记正文，避免 diag.log 膨胀。
                // S234：分清新段与续跑——这两种以前在日志里长得一模一样，
                // 谁也没法从日志看出「第 2 段被告知上次断线了」。
                Diagnostics.append(
                    if (isNewChunk) {
                        "extract 新段 $chunkTag：带 ${cp.nodeCount} 节点 / ${cp.edges.size} 边作去重名单"
                    } else {
                        "extract 续跑：第 $attempt 轮带 ${cp.nodeCount} 节点 / ${cp.edges.size} 边"
                    },
                )
            }

            when (val r = call(system, askUser, emit)) {
                is ChatResult.Ok -> {
                    inTok += r.inTokens
                    outTok += r.outTokens
                    // 记一下回复的**开头长什么样**。vivo 那类 ROM 看不到 logcat，
                    // diag.log 是唯一的账本：形状不对的时候（模型包了一层字符串、外壳、
                    // 或者干脆只给了思考没给正文）光看「节点+0」是猜不出来的。
                    runCatching {
                        Diagnostics.append(
                            "extract 收到回复 ${r.reply.length}字 头=${oneLine(r.reply.take(160))}",
                        )
                    }
                    if (!r.truncated) {
                        // 没被掐断 → **原文交给内核**，不要自己拼。
                        //
                        // 内核才认得「围栏 / 外壳 / 整段 JSON 字符串」这些形状
                        // （core/src/extract.rs 里专门挑顶层 nodes/edges 是数组的那个）。
                        // 我们在外面猜形状，猜错就把好数据判成空：真机实测模型那次回的是
                        // 一整段带引号的 JSON 字符串，PartialJson 一个节点都捞不出来，
                        // 拼成 {"nodes":[]} 交进去，这篇直接归零——和没修之前一模一样。
                        //
                        // 所以：形状的判断权留给内核；我们只负责「掐断了」那种
                        // 确实缺了一半的情况（那才是断点续跑的地盘）。
                        val content = if (cp.isEmpty) {
                            r.reply
                        } else {
                            // 续跑：要把断点里的和这次的合并。
                            val fresh = PartialJson.salvage(r.reply)
                            if (fresh.isEmpty) {
                                // 这次的形状认不出 → 保住断点里已经有的，别把两边都丢了
                                PartialJson.assemble(cp.nodes, cp.edges)
                            } else {
                                PartialJson.assemble(cp.nodes + fresh.nodes, cp.edges + fresh.edges)
                            }
                        }
                        return Outcome.Done(content, attempt, cp.nodeCount, inTok, outTok)
                    }
                    // 被 max_tokens 掐断：当作半截处理——捞出完整的那些，下一轮补齐。
                    // 措辞沿用旧版那条判据（S126）：说清「没落盘」和「能重提」。
                    lastReason = "模型输出被截断，这篇没有落盘；可以直接重提（或拆成更小的材料）"
                    cp = absorb(cp, PartialJson.salvage(r.reply), attempt)
                    onCheckpoint(cp)
                }
                is ChatResult.Fail -> {
                    lastReason = r.reason
                    // S161：**任何**失败都要把已收到的存进断点。
                    //
                    // 以前不可重试的失败是直接 return，已收的那些就白扔了——
                    // 用户点停止、或者看门狗超时，已付过钱的推理不该跟着消失。
                    // 存进断点之后，用户下次提取能从这儿接着来。
                    val got = PartialJson.salvage(r.partial.orEmpty())
                    cp = absorb(cp, got, attempt)
                    onCheckpoint(cp)
                    // 用户喊停：不是失败，停下（不续跑）。
                    if (r.byUserStop) {
                        return Outcome.Stopped(lastReason, attempt, cp.nodeCount, inTok, outTok)
                    }
                    // **不可重试的失败不续跑**（S161）。
                    // 用户点了「停止」、看门狗超时、证书不对——这些是**决定**，不是网络抖动。
                    // 续跑会把用户喊停这件事无视掉（他按了停止，App 却又发了一次请求）。
                    // 判据就是 [ChatResult.Fail.retryable]：只有网络层断了才值得续。
                    if (!r.retryable) {
                        return Outcome.Failed(lastReason, attempt, cp.nodeCount, inTok, outTok)
                    }
                    // 一轮都没捞到东西 = 流刚开就断：重试有意义（换个连接可能就好了）。
                    // 已经捞到东西 = 至少一次有实质进展，继续续。
                    if (cp.isEmpty && attempt >= 2) {
                        return Outcome.Failed(lastReason, attempt, 0, inTok, outTok)
                    }
                    // S164：人已经不在 App 里 → **别急着重发**，等回到前台。
                    //
                    // 真机现场：切后台 → 系统掐断 → 重发 → 再掐 → 再重发，
                    // 一炉 4 次请求全是「0 字」，钱照扣、进度还是 0。
                    // 重发的唯一作用，是让用户在通知栏看到「还在提取」。
                    //
                    // 捞到过节点也照样等：后台发出去同样会被掐，白买一次；
                    // 已经捞到的那些在断点里，等回来再续不损失任何东西。
                    if (!isForeground()) {
                        onHold(HOLD_BG)
                        val back = waitForForeground()
                        // 回到前台**不清**这句话：下一轮要等第一帧到才恢复计数，
                        // 中间那几秒面板上什么都不动——留着它，用户才知道不是卡死。
                        // 清场由 UI 负责（收到帧就清）。
                        if (!back) {
                            onHold("")
                            // 用户中途喊停 = Stopped；只是等前台超时 = Failed。
                            // 后者以前也走 Stopped，导致通知把「0 节点中止」写成「提取完成」
                            // （2026-12-04 10:03 现场）。断点都保留，下次都能接。
                            if (shouldStop()) {
                                return Outcome.Stopped(
                                    "已停止（等回到前台时被叫停）", attempt, cp.nodeCount, inTok, outTok,
                                )
                            }
                            return Outcome.Failed(
                                "在后台等回到前台超过 10 分钟，已中止；断点保留，下次提取可续",
                                attempt, cp.nodeCount, inTok, outTok,
                            )
                        }
                    }
                }
            }
        }
        return Outcome.Failed(lastReason, attempt, cp.nodeCount, inTok, outTok)
    }

    /** 把这一轮捞到的东西并进断点。 */
    private fun absorb(cp: ExtractCheckpoint, got: PartialJson.Salvaged, attempt: Int): ExtractCheckpoint {
        if (got.isEmpty) return cp.copy(attempt = attempt)
        return cp.copy(
            nodes = PartialJson.dedupeNodes(cp.nodes + got.nodes),
            edges = PartialJson.dedupeEdges(cp.edges + got.edges),
            attempt = attempt,
            at = System.currentTimeMillis(),
        )
    }

    /**
     * 等回到前台。返回 false = 用户喊停、或者等超时（那就留着断点下次来）。
     *
     * 为什么用阻塞 sleep 而不是协程 delay：`run()` 本来就在
     * `Dispatchers.IO + NonCancellable` 里跑，而且它整段就是「阻塞地读一条 HTTP 流」，
     * 再引一个挂起点只会让调用方多一层协程边界。轮询间隔可注入，单测传 10ms。
     */
    private fun waitForForeground(): Boolean {
        val t0 = System.currentTimeMillis()
        while (!isForeground()) {
            if (shouldStop()) return false
            if (System.currentTimeMillis() - t0 >= HOLD_MAX_MS) return false
            try {
                Thread.sleep(holdPollMs)
            } catch (_: InterruptedException) {
                return false
            }
        }
        return true
    }

    /**
     * 续跑时的提问：**只补剩下的**。
     *
     * 放在 user 消息的**末尾**，不碰内核那份 system 提示词——
     * 那份是逐字移植自实测验证过的探针（core/src/extract.rs 里写明「一行不改」），
     * 动它就是无谓回归。user 消息末尾追加一段说明，与内核自己追加 `<known_concepts>`
     * 是同一种做法。
     *
     * ## 为什么只给标题，不给全部内容
     *
     * 最初这一段是把**已收到的节点原文整个**塞回去的。实测真机断流时已收到 11 万字符
     * （约 3.7 万 token）——续跑请求的输入比输出预算还大，模型被挤得没地方写正文。
     *
     * 但模型续跑真正需要的只有一件事：**哪些概念已经做完了**。标题就够了：
     * - 原材料还在提示词里，模型自己看得见每个概念讲了什么；
     * - 节点身份 = title（内核里边的 from/to 就是逐字匹配 title），
     *   所以标题就是**身份**，不需要陈述和引文来证明。
     *
     * 重说也不怕：[PartialJson.dedupeNodes] 按 title 去重，同 title 只留一份。
     */
    private fun resumeUser(user: String, cp: ExtractCheckpoint): String = buildString {
        append(user)
        append("\n\n<续跑说明>\n")
        val titles = PartialJson.titlesOf(cp.nodes)
        if (titles.isEmpty()) {
            append("上一次生成这条回复时连接被中断了，但**一个完整节点都没收到**，")
            append("请从头完整提取一遍。\n")
        } else {
            append("上一次生成这条回复时连接被中断了。下面这些概念**已经完整收到**，")
            append("不要重复输出：\n")
            append(titles.take(MAX_RESUME_TITLES).joinToString("、"))
            if (titles.size > MAX_RESUME_TITLES) {
                append("（等共 ")
                append(titles.size)
                append(" 个）")
            }
            append("\n\n")
            append("请只提取原材料中**尚未覆盖**上面这些概念的部分。")
            // 这一句不能省：模型看到「这些概念已经做完了」很可能顺手把
            // 连到它们身上的边也一起省掉——那会让新概念变成**孤立节点**。
            append("**如果新概念与上面已收到的概念有明确关系，")
            append("仍然要照常输出这条边**（from/to 用上面逐字相同的标题）。")
            append("输出格式与原来完全一致：一个 JSON 对象，含 nodes 与 edges 两个数组。\n")
        }
        append("</续跑说明>")
    }

    /**
     * 分段提取时给「一段新原文」的说明（S234）。
     *
     * 和 [resumeUser] 的差别不是措辞好不好听，是会不会少提东西：
     * 那句「上一次生成这条回复时连接被中断了……请只提取原材料中**尚未覆盖**上面这些概念的部分」
     * 用在**新的一段**上，模型看到的是一整段没读过的原文，却被要求「只提尚未覆盖的部分」，
     * 于是把与本段重合的概念整段跳过。
     *
     * 真机账（2026-12-13 18:13，《官方-Props.md》14742 字 → 19 段）：第 2 段起每一段
     * 日志都是 `续跑：第 1 轮带 8x 节点`，走的就是那段文案。
     *
     * 所以这里反过来：先把「这一段要完整提取」说在最前面，标题只当**去重名单**和**连边锚点**。
     * 跨段的边不会因此变少——标题都给了，第 3 条还专门要求照常输出。
     */
    private fun nextChunkUser(user: String, cp: ExtractCheckpoint, tag: String): String {
        val titles = PartialJson.titlesOf(cp.nodes)
        if (titles.isEmpty()) return user
        return buildString {
            append(user)
            append("\n\n<分段说明>\n")
            append("这是同一篇材料的")
            append(tag)
            // 不说「前面几段」：第 1 段也可能带着上次没跑完的断点，说死就会骗模型。
            append("。已经提取出下面这些概念（标题）：\n")
            append(titles.take(MAX_RESUME_TITLES).joinToString("、"))
            if (titles.size > MAX_RESUME_TITLES) {
                append("（等共 ").append(titles.size).append(" 个）")
            }
            append("\n\n要求：\n")
            // 第 1 条必须放最前：它是这段文案存在的唯一理由。
            append("1. **这一段原文里的内容要完整提取**，不要因为上面列过相近的概念就少提。\n")
            append("2. 上面这些概念不要重复输出节点（同名节点会被去重丢掉）；")
            append("这一段若对它们有新的阐述，用边来表达即可。\n")
            append("3. 新概念与上面任何概念有明确关系时，照常输出这条边")
            append("（from/to 用上面逐字相同的标题）。\n")
            append("输出格式与原来完全一致：一个 JSON 对象，含 nodes 与 edges 两个数组。\n")
            append("</分段说明>")
        }
    }
}

/** 续跑提示里最多列多少个标题。超了只列前面这些，剩下的靠去重兜底。 */
private const val MAX_RESUME_TITLES = 400
/** 等在后台被掐断时，面板上说给用户听的那句话（S164）。 */
private const val HOLD_BG =
    "连接被系统掐断（当时在后台）。回到前台自动接着跑；已经收到的进度存在断点里。"

/**
 * 最多等多久回到前台（S164）。
 *
 * 十分钟：比任何一次提取都长得多，又不会让一个「用户锁屏去睡觉」的任务
 * 攥着协程和通知不放。等超时不算失败，断点留着，下次提取从那儿接着来。
 */
private const val HOLD_MAX_MS = 10 * 60 * 1000L
