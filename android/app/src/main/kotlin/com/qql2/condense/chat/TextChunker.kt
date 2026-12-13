package com.qql2.condense.chat

/**
 * 把一篇材料切成**几次请求能跑完**的段（S192）。
 *
 * ## 为什么必须切
 *
 * 提取的一整篇是「一次请求、一条流、三五分钟」。真机实测（vivo PD2408，2026-12-07）：
 * 一篇 8k 字的材料，流在大约 11~100 秒之间被系统掐断，
 * `SocketException: Software caused connection abort`，四次请求全是 0 节点。
 * 而同一时期**13 秒内跑完的请求一次都没断过**。
 *
 * 也就是说：断的不是「请求」，是「长连接」。断点续跑能把已经收到的节点捡回来，
 * 但只要模型还在思考阶段（正文 0 字），就一个节点也捡不到——重发等于再买一次同样的失败。
 *
 * 所以真正能解决的是**缩短每一次请求**：把正文切成 1~2 千字的段，
 * 每段一次请求，几十秒内跑完；断了只重跑这一段，已经跑完的段不重来。
 *
 * ## 切在哪
 *
 * 按**空行分段**（markdown 的段落），不按字数硬切：
 * - 标题行（`#` 开头）一定跟着下一段走，不许单独结尾——「## 某某」单独成段的提示词
 *   会让模型对着一个标题瞎编。
 * - 段落整体超过上限时才按行切；单行还超长（一整段没换行的长文）才按句号切。
 * - 尾巴太短（< [minTail]）就并进上一段：一段只剩两句话，等于多花一次请求。
 *
 * ## 不做什么
 *
 * 不重排、不删内容、不加任何标记——切出来的段拼回去就是原文（空行可能被规整成两个换行）。
 * 提示词仍由内核拼（`prepare_prompt_for_text`），这里只负责「切」。
 */
/**
 * 一次分段请求读多少字（S236）。
 *
 * 以前 [TextChunker.TARGET] / `MAX` / `MIN_TAIL` 是三个硬编码常量，段大小只有开发者能改。
 * 但「多长的请求活得住」取决于网络、网关和机型——同一条 900 字在 RMX3357 上稳，
 * 在别的组合里未必最优。所以把 [target] 交给用户，另两个由它推：
 *
 * - [max] = target + 400：单段硬上限。**必须跟着 target 走**，否则用户把 target 调到 2000、
 *   max 还是 1300，`splitOversized` 会把每段又切回 1300——设置看起来生效了，其实没有。
 * - [minTail] = min(300, target / 3)：尾巴太短就并进上一段。target 调小到 400 时，
 *   300 的尾段已经占了四分之三，得按比例缩。
 *
 * 默认值下 of(TARGET) 正好是旧的三件套（900 / 1300 / 300），升级后行为一字不差。
 */
data class ChunkLimits(val target: Int, val max: Int, val minTail: Int) {
    companion object {
        /** 再小就没有意义：每段只剩两三百字，固定开销（系统提示词）占比过高、跨概念边更稀。 */
        const val MIN_TARGET = 300

        /**
         * 「整篇」档（S237）：把段撑到能把 1M 上下文**填满**，效果等于不分段。
         *
         * 1M 是**上下文**不是字数：中文约 0.6~1 token/字，取 50 万字 ≈ 0.5~0.8M token，
         * 给系统提示词（约 3k）和已知概念名单留出余量。现实材料最大 1.4 万字，
         * 在这一档下 `split` 永远只返回 1 段——也就是用户要的「接近不分段」。
         *
         * **代价是真实的，不许藏着**：S235 在 RMX3357 实测，整篇 4959 字（body 13.8k）
         * 两次 15 秒断、一次挂死 11 分钟。所以这一档只适合「网络特别稳、愿意赌一次质量」，
         * 赌输了不会白等——整篇失败且 0 节点时，`DataScreen` 会自动退回默认 900 字分段重跑。
         */
        const val WHOLE_TARGET = 500_000

        /** 再大就真超 1M 上下文了（系统提示词、已知节点、回复都要占额度），没有意义。 */
        const val MAX_TARGET = WHOLE_TARGET

        fun of(target: Int): ChunkLimits {
            val t = target.coerceIn(MIN_TARGET, MAX_TARGET)
            return ChunkLimits(target = t, max = t + 400, minTail = minOf(300, t / 3))
        }

        /** 这一档是不是「整篇」（≈不分段）。UI 与日志都用它判断，别各处比魔法数字。 */
        fun isWhole(target: Int): Boolean = target >= WHOLE_TARGET
    }
}

object TextChunker {

    /**
     * 一段的目标字数。**这是从真机数据反推的**：
     *
     * 2.8k 字的材料整篇跑一次，真机实测 4 分 7 秒（思考 66,580 字 + 正文 42,261 字）——
     * 而这条流在被掐断的那台手机上只能活 11~100 秒。900 字 ≈ 整篇的三分之一，
     * 一次请求三四十秒，落回「实测能活下来」的窗口里。
     *
     * S236：这是**默认值**，用户可在设置里改（见 [ChunkLimits]）。
     */
    const val TARGET = 900

    /** 单段的硬上限：超过它就先切块，免得「一个超长段落」把整次请求拖长。 */
    const val MAX = 1_300

    /** 尾巴短于这个数就并进上一段（多一次请求 = 多一次被掐的机会）。 */
    const val MIN_TAIL = 300

    /** 按一套段规格切。调用方（提取）用这个重载，别再各自拼三个参数。 */
    fun split(text: String, limits: ChunkLimits): List<String> =
        split(text, target = limits.target, max = limits.max, minTail = limits.minTail)

    /**
     * 整篇档失败后的兜底切法（S237）：**换回默认 900 字切**。
     *
     * 为什么不能直接拿整篇档切出来的 `chunks` 兜底：那一档下它只有 1 段，
     * 再跑一遍等于把同一个几万字的大请求原样再买一次——用户选整篇是想要一次更高的质量，
     * 不是想被同一个请求反复卖。
     *
     * 短材料（不足 [MAX]）这里同样只返回 1 段，与旧行为一致：它本来就切不开。
     */
    fun splitAsFallback(text: String): List<String> = split(text, ChunkLimits.of(TARGET))

    /**
     * 切段。返回至少一段；正文本身不超过 [MAX] 时原样一段返回（**不做任何改动**）。
     */
    fun split(
        text: String,
        target: Int = TARGET,
        max: Int = MAX,
        minTail: Int = MIN_TAIL,
    ): List<String> {
        val body = text.replace("\r\n", "\n").replace('\r', '\n').trim()
        if (body.isEmpty()) return listOf(body)
        if (body.length <= max) return listOf(body)

        val blocks = attachHeadings(paragraphs(body))
        val chunks = mutableListOf<String>()
        val sb = StringBuilder()
        for (block in blocks) {
            for (piece in splitOversized(block, max)) {
                if (sb.isEmpty()) {
                    sb.append(piece)
                    continue
                }
                // 目标值只是「该收尾了」，不是硬上限：硬上限由 splitOversized 保证。
                // 但**只有标题**的时候不许收尾——那样就留下一个只有标题的段。
                if (sb.length + 2 + piece.length > target && !onlyHeadings(sb)) {
                    chunks.add(sb.toString())
                    sb.setLength(0)
                    sb.append(piece)
                } else {
                    sb.append("\n\n").append(piece)
                }
            }
        }
        if (sb.isNotEmpty()) chunks.add(sb.toString())

        // 尾巴太短并进上一段。整篇只有一段时不合并（本来就是一段）。
        if (chunks.size >= 2 && chunks.last().length < minTail) {
            val tail = chunks.removeAt(chunks.size - 1)
            chunks[chunks.size - 1] = chunks.last() + "\n\n" + tail
        }
        return chunks
    }

    /** 按空行切段（markdown 的段落分隔）。 */
    private fun paragraphs(text: String): List<String> =
        text.split(Regex("\n[ \t]*\n+"))
            .map { it.trim('\n') }
            .filter { it.isNotBlank() }

    /**
     * 标题行（一个块里**全是** `#` 开头的行）挂到紧跟其后的那段上。
     *
     * 不挂的话会出现「以 `## 某某` 结尾的段」——模型拿到这种段，只能对着标题编内容。
     */
    private fun attachHeadings(blocks: List<String>): List<String> {
        val out = mutableListOf<String>()
        val pending = StringBuilder()
        for (b in blocks) {
            if (b.lineSequence().all { it.trimStart().startsWith("#") }) {
                if (pending.isNotEmpty()) pending.append("\n\n")
                pending.append(b)
                continue
            }
            if (pending.isNotEmpty()) {
                out.add(pending.toString() + "\n\n" + b)
                pending.setLength(0)
            } else {
                out.add(b)
            }
        }
        // 末尾只剩标题（材料以标题结尾）：单独成段，总比丢掉强。
        if (pending.isNotEmpty()) out.add(pending.toString())
        return out
    }

    /** 这一坨是不是只有标题行（还没有任何正文）。 */
    private fun onlyHeadings(sb: StringBuilder): Boolean =
        sb.lineSequence().all { it.isBlank() || it.trimStart().startsWith("#") }

    /** 单个块超过 [limit] 时先按行切，单行还超长再按句子切。 */
    private fun splitOversized(block: String, limit: Int): List<String> {
        if (block.length <= limit) return listOf(block)
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        for (line in block.split('\n')) {
            for (piece in hardSplit(line, limit)) {
                if (sb.isEmpty()) {
                    sb.append(piece)
                } else if (sb.length + 1 + piece.length > limit && !onlyHeadings(sb)) {
                    out.add(sb.toString())
                    sb.setLength(0)
                    sb.append(piece)
                } else {
                    sb.append('\n').append(piece)
                }
            }
        }
        if (sb.isNotEmpty()) out.add(sb.toString())
        return out
    }

    /** 一行就超长（整篇没换行的长文）：按句末标点切，找不到就按字数硬切。 */
    private fun hardSplit(line: String, limit: Int): List<String> {
        if (line.length <= limit) return listOf(line)
        val out = mutableListOf<String>()
        var rest = line
        while (rest.length > limit) {
            var cut = -1
            for (i in limit - 1 downTo limit / 2) {
                if (rest[i] in "。！？；!?;") {
                    cut = i + 1
                    break
                }
            }
            if (cut <= 0) {
                // 没有句末标点：只能在标点处退一步，再不行按字数硬切。
                cut = (limit - 1 downTo limit / 2).firstOrNull { rest[it] in "，、,：:" }?.plus(1) ?: limit
            }
            out.add(rest.substring(0, cut).trimEnd())
            rest = rest.substring(cut).trimStart()
        }
        if (rest.isNotEmpty()) out.add(rest)
        return out.filter { it.isNotEmpty() }
    }
}
