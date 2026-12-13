package com.qql2.condense.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qql2.condense.data.TextNoise
import kotlinx.coroutines.delay

/**
 * 提取过程（S35）——**把黑盒打开给用户看**。
 *
 * ## 为什么不是一根进度条
 *
 * 提取一篇的耗时 95% 在「等网关」。一根按时间爬的进度条只能靠猜，
 * 猜错了就是「卡在 80% 三分钟」——那比什么都不显示更让人失控。
 * 所以这里用**分段**：4 个阶段，每一段都是真实发生的，卡在哪一段就停在哪一段。
 * 用户看到的是「现在在等模型，已经等了 42 秒」，这是事实，不是估算。
 *
 * ## 为什么要把提示词给用户看
 *
 * 用户要看的不是那几千字，而是**确认系统没乱来**：原文有没有被篡改、带了哪些既有概念、
 * 有没有把噪声喂进去。所以第一层只给**结构摘要**（多少行、多少个概念、多少行疑似噪声），
 * 想看全文再展开。事前可见，才是可控；事后才给日志，那是追责。
 *
 * ## 口径
 *
 * - 阶段只前进不后退，取消/失败都会写明「第几篇没做完」。
 * - 预计剩余**只在已有完成样本时**给，且带「约」；样本不足就老实说「还剩 N 篇」。
 */
enum class ExtractStage(val label: String) {
    PREPARE("准备"),
    WAIT("等模型"),
    APPLY("解析落盘"),
    DONE("完成"),
}

/**
 * 实时数据流当前停在哪一路（S140）。
 *
 * 这不是进度：它由「上一帧是什么」决定，模型先思考后输出就一定是 THINKING → WRITING。
 * 网关不给思考帧时会直接从 IDLE 跳到 WRITING，那是事实，不需要补一段假思考。
 */
enum class StreamPhase(val label: String) {
    IDLE("等第一帧"),
    THINKING("思考中"),
    WRITING("输出中"),
    DONE("已结束"),
}

/** 一篇的「这次带去了什么」。全部是拼提示词时顺手量出来的事实。 */
data class PromptFacts(
    val sourceLines: Int = 0,
    val systemChars: Int = 0,
    val userChars: Int = 0,
    val knownConcepts: Int = 0,
    val noise: TextNoise.Report? = null,
)

data class ExtractRun(
    val total: Int = 0,
    /** 当前正在处理第几篇（0 起）。跑完之后停在最后一篇——「完成到第几篇」看 [done]。 */
    val index: Int = 0,
    val name: String = "",
    val stage: ExtractStage = ExtractStage.PREPARE,
    val startedAt: Long = 0,
    val itemStartedAt: Long = 0,
    val facts: PromptFacts = PromptFacts(),
    val promptSystem: String = "",
    val promptUser: String = "",
    /** 模型回了多少字（拿到回答后才有） */
    val replyChars: Int = 0,
    val replyHead: String = "",
    val log: List<String> = emptyList(),
    val doneNames: List<String> = emptyList(),
    val failed: List<String> = emptyList(),
    /**
     * 失败的是第几篇（0 起）。
     *
     * 进度条原来按 `i < done` 涂色，隐含假设「成功的是前 done 篇」。一旦中间某篇失败，
     * 这个假设就塌了：失败那篇被画成「还没开始」，而后一篇成功了的被画成「还没到」——
     * 一条进度条上同时有两处假话（S112）。
     */
    val failedIdx: List<Int> = emptyList(),
    /**
     * 被用户叫停的篇（S161）。**不是失败**——用户是自己叫停的，
     * 混进 `failed` 里会让他以为这一篇坏了。
     */
    val stopped: List<String> = emptyList(),
    /** 被叫停的是第几篇（0 起）。进度条要单独涂一种颜色，不能涂成「失败」的红色。 */
    val stoppedIdx: List<Int> = emptyList(),
    /**
     * 用户刚点了「停止」、这一篇正在收尾（S161）。
     *
     * 为什么要有这个中间态：停止会**立刻断开连接**，这一篇马上就结束，
     * 但面板的状态是 `extract = extract?.copy(...)` 一帧一帧更新的。
     * 没有这个标志，用户点了按钮之后面板要等这一篇走完整个收尾流程才变样——
     * 中间那几秒看起来就是「点了没反应」。
     */
    val stopping: Boolean = false,
    val finished: Boolean = false,
    val cancelled: Boolean = false,
    /** 流式已收到的正文字数（0 = 还没收到第一帧）。 */
    val streamChars: Int = 0,
    /** 最近一小段原文：让用户看见模型真的在写，而不是盯着不动的进度条。 */
    val streamTail: String = "",
    // ── S140：思考链路 + 输出文本。都是尾部窗口，只给面板看，不落盘、不进账本。 ──
    val thinkingChars: Int = 0,
    val thinkingText: String = "",
    val streamText: String = "",
    val streamPhase: StreamPhase = StreamPhase.IDLE,
    /** 这次请求有没有真的收到思考帧。没有就如实说，不拿正文冒充思考。 */
    val hasThinking: Boolean = false,
    /**
     * S230：长材料分段跑时停在第几段（`"分段 3 / 5"`）。空 = 没在分段。
     *
     * 为什么要放进状态里：通知有两个推送源——流式帧每 5 秒一次、兜底节拍每 10 秒一次。
     * 分段信息原来只写在 onChunk 那一次推送里，节拍下一条就把它盖掉，
     * 用户会以为分段没了。放进状态让两路推送说同一句话。
     */
    val chunkLabel: String = "",
    /**
     * S142：被切库等外部动作硬中断（当前请求立刻断开、本篇不落盘）。
     * 与用户点「停止」不同——后者会让当前篇收完并落盘，面板不能共用一句话。
     */
    val aborted: Boolean = false,
    /**
     * 「为什么停住了」（S164）。
     *
     * 真机上切后台会被系统掐断连接，而掐断时往往还没写出正文——重发只能整篇重来。
     * 所以 App 什么都不捞到时先等回到前台，这段等待期间字数不再增长。
     * 不说这一句，用户只会看到「数字不动了」，判断成卡死。
     */
    val holdNote: String? = null,
) {
    val done: Int get() = doneNames.size

    /** 已有结论的篇数（成功 + 失败 + 叫停）。循环是顺序跑的，所以它们一定是 0..settled-1。 */
    val settled: Int get() = doneNames.size + failed.size + stopped.size

    /** 整批的进度（只按篇算，不含篇内的小数——不假装精确）。 */
    val overall: Float get() = if (total <= 0) 0f else (settled.toFloat() / total).coerceIn(0f, 1f)
}

private fun secs(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s < 60) "${s} 秒" else "${s / 60} 分 ${s % 60} 秒"
}

/**
 * 提取面板。
 *
 * 用 `fullHeight = true`：提示词全文要能滚，半屏不够。
 */
@Composable
fun ExtractSheet(
    run: ExtractRun,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
    /** S57：厂商 ROM 的后台管控无视前台服务，没进电池优化白名单就会掉连接。 */
    batteryWarning: Boolean = false,
    /**
     * S162：提示正文由调用方给。
     *
     * 原来这里写死「请允许忽略电池优化」，在 vivo 上是一句**会误导人的话**：
     * 那台机器的电池优化白名单早就开着了（`dumpsys deviceidle whitelist` 命中），
     * 用户照着去开，看到的却是「已允许」——问题一点没变。真正拦它的是
     * 「后台高耗电管理」那一层，得单独说。
     */
    batteryHint: String = "切到后台会被这台手机掐断连接，请允许「忽略电池优化」。",
    /** S162：按钮文字也跟着变。vivo 上点它去的是后台高耗电页，不是白名单弹窗。 */
    batteryAction: String = "去开启",
    onOpenBatterySettings: () -> Unit = {},
) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(run.finished, run.stage) {
        // 只在没结束时走表。500ms 够看，也不至于让整块每帧重组。
        while (true) {
            now = System.currentTimeMillis()
            delay(500)
        }
    }

    // S140：全批失败不能再叫「提取完成」，判定在 ExtractReport.kt（有单测）。
    val title = extractTitle(run)
    val sub = when {
        run.total > 0 -> "第 ${(run.index + 1).coerceAtMost(run.total)} / ${run.total} 篇 · 已用 ${
            secs(if (run.startedAt > 0) now - run.startedAt else 0)
        }"
        else -> ""
    }

    CondenseSheet(
        title = title,
        subtitle = sub,
        onDismiss = onDismiss,
        // 不用 fullHeight：内容少时撑满一屏就是一块空板。展开提示词时它自己会长，
        // 超过 92% 由 CondenseSheet 的内容区滚。
        fullHeight = false,
        headerActions = {
            if (!run.finished) {
                if (run.stopping) {
                    // 已经喊停了：按钮变成状态，不再是能点的（S161）。
                    // 点了没反应比不给反馈更让人以为按钮坏了。
                    Text("停止中…", style = Ty.caption())
                } else {
                    OutlinedButton(onClick = onCancel) { Text("停止") }
                }
            }
        },
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
            // 实时数据流（S140）：把大模型返回的两条流都摊开。
            // 非流式时这几个字永远不会出现，用户只能看到一个不动的进度条，
            // 22 分钟里没有任何证据说明模型到底在干活还是已经死了。
            // 两段都是**已经收到的原文**，不是估算、不是动画；没给思考帧就明说没给。
            if (run.holdNote != null) {
                Text(
                    run.holdNote,
                    style = Ty.caption(),
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
            if (run.thinkingChars > 0 || run.streamChars > 0) {
                Section(
                    head = if (run.finished || run.cancelled) "模型数据流" else "实时数据流",
                    hint = "${run.streamPhase.label} · 思考 ${run.thinkingChars} 字 / 正文 ${run.streamChars} 字",
                    defaultOpen = true,
                ) {
                    Text(
                        "网关逐帧发回的原文。",
                        style = Ty.caption(),
                    )
                    if (!run.hasThinking) {
                        Text(
                            "这个网关这次没有返回思考帧。",
                            style = Ty.caption(),
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    if (run.thinkingText.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "思考链路 · 最近 ${run.thinkingText.length} 字",
                            style = Ty.caption(),
                            fontWeight = FontWeight.Medium,
                        )
                        LiveBlock(run.thinkingText)
                    }
                    if (run.streamText.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "输出文本 · 最近 ${run.streamText.length} 字",
                            style = Ty.caption(),
                            fontWeight = FontWeight.Medium,
                        )
                        LiveBlock(run.streamText)
                    }
                }
            }

            // S57：白名单是厂商 ROM 上的硬门槛，光靠前台服务挡不住。
            // 只在任务没结束时提示，不弹窗、不拦截提取，用户自己决定去不去开。
            if (batteryWarning && !run.finished) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                ) {
                    Row(
                        Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            batteryHint,
                            style = Ty.caption(),
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onOpenBatterySettings) { Text(batteryAction) }
                    }
                }
            }
            // ── 总进度：按篇，方块 ──
            if (run.total > 0) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val steps = stepStates(run)
                    repeat(run.total) { i ->
                        Box(
                            Modifier
                                .weight(1f)
                                .height(6.dp)
                                .background(
                                    // 五态是**信息**不是装饰：只换色、不换结构（换成
                                    // LinearProgressIndicator 会丢掉「失败要红」和按篇的粒度）。
                                    when (steps.getOrElse(i) { StepState.TODO }) {
                                        StepState.DONE -> MaterialTheme.colorScheme.primary
                                        StepState.FAILED -> MaterialTheme.colorScheme.error
                                        // 被叫停的格子用中性色：不是失败，不该涂成报错的红。
                                        // M3 重构：原来是 onSurface 叠 38% 半透明，静态分层换成
                                        // 描边角色 outline（实色，两套主题下都是「中等重量的灰」）。
                                        StepState.STOPPED -> MaterialTheme.colorScheme.outline
                                        // 正在跑这一篇：比「已完成」淡一档的紫。M3 没有
                                        // 「primary 的中间档」角色，而这一档浓淡**就是状态**
                                        // （夹在 done 与 todo 之间），不是静态分层，所以保留 alpha。
                                        StepState.CURRENT ->
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                                        // 未开始的格子必须在深色主题下也看得见：
                                        // 用 surfaceVariant 时它和背景几乎同色，整条进度看着像只有一格。
                                        // M3 重构：换成容器角色 surfaceContainerHighest（Surface2.raised），
                                        // 同样是「比背景亮一点」，但对比度由主题保证。
                                        StepState.TODO -> Surface2.raised()
                                    },
                                    RoundedCornerShape(3.dp),
                                ),
                        )
                    }
                }
            }

            // ── 当前这一篇 ──
            if (!run.finished) {
                Spacer(Modifier.height(8.dp))
                Text(
                    run.name.ifBlank { "…" },
                    style = Ty.row(),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "这一篇 ${
                        secs(if (run.itemStartedAt > 0) now - run.itemStartedAt else 0)
                    }" + restHint(run),
                    style = Ty.caption(),
                )
                Spacer(Modifier.height(8.dp))
                StageBar(run.stage)
            }

            Hairline(Modifier.padding(vertical = 10.dp))

            // ── 这次发出去的东西（事前可见） ──
            Section(
                head = "这次发出去的东西",
                hint = factsHint(run.facts),
                defaultOpen = false,
            ) {
                if (run.promptUser.isBlank()) {
                    Text(
                        "还没有拼好提示词",
                        style = Ty.caption(),
                    )
                } else {
                    Text(
                        "系统提示词 ${run.promptSystem.length} 字 · 用户消息 ${run.promptUser.length} 字" +
                            "（原文 ${run.facts.sourceLines} 行）",
                        style = Ty.caption(),
                    )
                    val noise = run.facts.noise
                    // 图片单独说：它承载的信息系统根本读不到，不能混在「噪声」里一句带过
                    if (noise != null && noise.images > 0) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "含 ${noise.images} 处图片：图里的内容系统读不到，不会进知识库" +
                                "（要保留就把图里的关键信息写成一句话放进正文）",
                            style = Ty.caption(),
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                    }
                    if (noise != null && noise.noiseLines > 0) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "其中 ${noise.noiseLines} 行疑似非正文（${(noise.ratio * 100).toInt()}%）：" +
                                noise.byRule().joinToString("、") { (r, n) -> "${r.label} $n" },
                            style = Ty.caption(),
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                        noise.hits.take(12).forEach { h ->
                            Text(
                                "  第 ${h.line} 行 · ${h.text.take(28)}",
                                style = Ty.caption(),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (noise.hits.size > 12) {
                            Text(
                                "  …还有 ${noise.hits.size - 12} 行",
                                style = Ty.caption(),
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    MonoBlock(run.promptSystem + "\n\n──────── 以下是发给模型的消息 ────────\n\n" + run.promptUser)
                }
            }

            // ── 模型回来的 ──
            if (run.replyChars > 0) {
                Section(
                    head = "模型回来的",
                    hint = "${run.replyChars} 字",
                    defaultOpen = false,
                ) {
                    MonoBlock(run.replyHead)
                }
            }

            // ── 日志 ──
            if (run.log.isNotEmpty()) {
                Section(head = "过程", hint = "${run.log.size} 条", defaultOpen = true) {
                    run.log.forEach {
                        Text(
                            it,
                            style = Ty.caption(),
                            modifier = Modifier.padding(vertical = 1.dp),
                        )
                    }
                }
            }

            // ── 结果 ──
            if (run.finished || run.cancelled) {
                Spacer(Modifier.height(10.dp))
                if (run.doneNames.isNotEmpty()) {
                    Text(
                        "已提取 ${run.done} 篇：${run.doneNames.joinToString("、")}",
                        style = Ty.caption(),
                    )
                }
                if (run.failed.isNotEmpty()) {
                    Text(
                        "失败 ${run.failed.size} 篇：${run.failed.joinToString("；")}",
                        style = Ty.caption(),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (run.stopped.isNotEmpty()) {
                    Text(
                        "已停止 ${run.stopped.size} 篇：${run.stopped.joinToString("；")}",
                        style = Ty.caption(),
                    )
                }
                if (run.cancelled) {
                    Text(
                        if (run.aborted) {
                            "切库中断了这一炉：正在等模型的那一篇已断开、没有落盘；" +
                                "材料仍算未提取，可以重提。已经写进去的节点不会回退。"
                        } else {
                            "停止会立刻断开这一篇：已经收到的内容存着了，" +
                                "下次提取从那儿接着来，不用从头再来。已经写进去的节点不会回退。"
                        },
                        style = Ty.caption(),
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

/**
 * 剩余篇数的说法：有样本才给时间，否则只给篇数。
 *
 * 用 [ExtractRun.settled] 而不是 `done`：失败的那篇也占掉了一篇的时间。
 * 按 `done` 算的话，10 篇里失败 3 篇会让「还剩」多报 3 篇、每篇耗时被高估一半（S112）。
 */
private fun restHint(run: ExtractRun): String {
    val left = run.total - run.settled - 1
    if (left <= 0) return ""
    val spent = run.settled
    if (spent <= 0) return " · 还剩 $left 篇"
    val per = ((System.currentTimeMillis() - run.startedAt).coerceAtLeast(0)) / spent
    return " · 还剩 $left 篇，约 ${secs(per * left)}"
}

private fun factsHint(f: PromptFacts): String {
    if (f.sourceLines <= 0) return "还没开始"
    val n = f.noise?.noiseLines ?: 0
    val img = f.noise?.images ?: 0
    return "原文 ${f.sourceLines} 行 · 既有概念 ${f.knownConcepts} 个" +
        (if (n > 0) " · 疑似噪声 $n 行" else "") +
        (if (img > 0) " · 图片 $img 处（读不到）" else "")
}

/**
 * 四段进度：**每段都是真的发生过的事**，不含插值动画。
 *
 * 等模型那段会停很久——这是对的，它本来就在等。用户看到「等模型 42 秒」
 * 比看到「进度 63%」更安心，因为前者可解释。
 */
@Composable
private fun StageBar(stage: ExtractStage) {
    val stages = listOf(ExtractStage.PREPARE, ExtractStage.WAIT, ExtractStage.APPLY, ExtractStage.DONE)
    val at = stages.indexOf(stage).coerceAtLeast(0)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        stages.forEachIndexed { i, s ->
            val done = i < at
            val current = i == at
            Column(Modifier.weight(1f)) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .background(
                            // 与总进度同一条纪律：只换色、不换结构（阶段是事实，不是进度百分比）。
                            when {
                                done -> MaterialTheme.colorScheme.primary
                                // 当前这段：比「已过」淡一档的紫。这一档浓淡**就是状态**，
                                // M3 没有「primary 的中间档」角色，所以保留 alpha。
                                current -> MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                                // 还没到的段：静态分层换成容器角色 surfaceContainerHighest
                                // （原来是 onSurface 叠 14% 半透明）
                                else -> Surface2.raised()
                            },
                            RoundedCornerShape(2.dp),
                        ),
                )
                Text(
                    s.label,
                    style = Ty.caption(),
                    color = if (current) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
        }
    }
}

/** 可折叠的一段。默认收起，除了日志——日志是用来扫的，不是用来点开的。 */
@Composable
private fun Section(
    head: String,
    hint: String,
    defaultOpen: Boolean = false,
    body: @Composable ColumnScope.() -> Unit,
) {
    var open by remember { mutableStateOf(defaultOpen) }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        // 可点行 → 共享 RowItem（底层 M3 ListItem）：48dp 命中区、role、状态层由规范给，
        // 原来 Row + clickable 的命中区只有文字那么高。整行都是点击区，
        // 右侧的「收起 / 展开」只是状态文字，没有嵌套 clickable。
        RowItem(
            title = head,
            hint = hint,
            onClick = { open = !open },
            leadingContent = {
                Box(
                    Modifier
                        .size(6.dp)
                        .background(
                            // 展开 = 主色圆点；收起 = 描边角色 outlineVariant
                            // （原来是 onSurfaceVariant 叠 50% 半透明，静态分层不叠 alpha）
                            if (open) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.outlineVariant,
                            CircleShape,
                        ),
                )
            },
        ) {
            Text(
                if (open) "收起" else "展开",
                style = Ty.caption(),
                color = MaterialTheme.colorScheme.primary,
            )
        }
        if (open) body()
    }
}

/**
 * 流式文本块：自动贴到底部（模型在往下写），可选中复制。
 *
 * 为什么单独一块而不是复用 MonoBlock：提示词/最终回复是**静态**的，
 * 用户会自己往上翻；流是**持续追加**的，不自动跟到底就永远停在最前面几行。
 */
@Composable
private fun LiveBlock(text: String) {
    val scroll = rememberScrollState()
    LaunchedEffect(text) {
        scroll.scrollTo(scroll.maxValue)
    }
    Surface(
        // 卡片里的内嵌块 → 容器角色 surfaceContainerHigh（Surface2.inset），实色；
        // 原来是 surfaceVariant 叠 50% 半透明。圆角走 M3 形状阶 Rd.small。
        color = Surface2.inset(),
        shape = Rd.small,
        modifier = Modifier.fillMaxWidth(),
    ) {
        SelectionContainer {
            Text(
                text,
                // 等宽小字走唯一的 Ty.mono()（labelSmall + Monospace + 11sp/16sp + onSurfaceVariant），
                // 不再在这里手拼一份
                style = Ty.mono(),
                modifier = Modifier
                    .heightIn(max = 150.dp)
                    .verticalScroll(scroll)
                    .padding(10.dp),
            )
        }
    }
}

/** 等宽可选中：提示词是给人**核对**的，不是给人看的，所以能选中复制。 */
@Composable
private fun MonoBlock(text: String) {
    Surface(
        // 与 LiveBlock 同一档容器角色（原来是 surfaceVariant 叠 50% 半透明）
        color = Surface2.inset(),
        shape = Rd.small,
        modifier = Modifier.fillMaxWidth(),
    ) {
        SelectionContainer {
            Text(
                text,
                style = Ty.mono(),
                modifier = Modifier
                    .heightIn(max = 300.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(10.dp),
            )
        }
    }
}
