package com.qql2.condense.chat

/**
 * 把一篇材料切成**几次请求能跑完**的段（S187）。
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
object TextChunker {

    /**
     * 一段的目标字数。**这是从真机数据反推的**：
     *
     * 2.8k 字的材料整篇跑一次，真机实测 4 分 7 秒（思考 66,580 字 + 正文 42,261 字）——
     * 而这条流在被掐断的那台手机上只能活 11~100 秒。900 字 ≈ 整篇的三分之一，
     * 一次请求三四十秒，落回「实测能活下来」的窗口里。
     */
    const val TARGET = 900

    /** 单段的硬上限：超过它就先切块，免得「一个超长段落」把整次请求拖长。 */
    const val MAX = 1_300

    /** 尾巴短于这个数就并进上一段（多一次请求 = 多一次被掐的机会）。 */
    const val MIN_TAIL = 300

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
