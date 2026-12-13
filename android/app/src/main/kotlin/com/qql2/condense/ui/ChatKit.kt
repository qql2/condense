package com.qql2.condense.ui

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.qql2.condense.chat.ChatDelta
import java.util.concurrent.atomic.AtomicInteger

/**
 * 对话两处（节点抽屉的费曼对话 / Agent 的工具循环）共用的**一套**流式件（S155）。
 *
 * ## 为什么要抽
 *
 * 同一件事写了两遍：Agent 有流式与「模型实时数据流」，节点对话却连思考帧都收不到——
 * 那边调 `api.chat(...)` 没传 `stream`，ChatApi 收到的 reasoning 帧被直接丢掉。
 * 复用不是审美问题：**同一个网关、同一种帧，两处看到的东西不该不一样。**
 *
 * ## 抽的边界
 *
 * 只抽「一次回复正在生成时怎么显示」：缓冲区、节流、重连、尾窗、实时卡片、输入栏。
 * 消息列表与气泡**不抽**——Agent 的 turn 带步骤条/提案卡/计划态，节点对话只有文本，
 * 硬合并会造出一堆 `if (isAgent)`，那是耦合不是内聚。
 */

/** 尾窗：只留最近这么多字。长回答不该把渲染和内存一起拖垮。 */
private const val TAIL_CHARS = 1_200

/** 节流：主线程每 600ms 最多推一次快照。每帧都推会让 LazyColumn 抖成幻灯片。 */
private const val PUSH_INTERVAL_MS = 600L

/**
 * 一次流式回复的**纯状态**：缓冲、节流判据、重连清空、尾部 flush。
 *
 * 这两件事都真出过事：
 * - 节流吃掉最后一帧，面板停在「思考 800 字」不再动（S140 修过一次）；
 * - 重连后模型从头重发，界面出现两遍前缀。
 *
 * 放纯类里才写得出单测——在 UI 里只能靠肉眼看。
 */
class ChatStream {

    /** 一帧快照。字段与 [LiveStreamCard] 一一对应，UI 不做二次加工。 */
    data class Snapshot(
        val thinking: String = "",
        val text: String = "",
        val thinkingChars: Int = 0,
        val textChars: Int = 0,
        val phase: StreamPhase = StreamPhase.IDLE,
        val hasThinking: Boolean = false,
    )

    private val thinkBuf = StringBuilder()
    private val textBuf = StringBuilder()
    private var lastAttempt = 0
    private var lastPush = 0L
    private var lastDelta: ChatDelta? = null

    fun reset() {
        thinkBuf.clear()
        textBuf.clear()
        lastAttempt = 0
        lastPush = 0L
        lastDelta = null
    }

    /**
     * 收一帧。
     *
     * @return 该推给 UI 的快照；null = 被节流（这一帧只进缓冲，不上屏）。
     *   重连（attempt 变了）时**立刻**返回一张空快照，UI 据此清屏——
     *   模型从头重发，旧前缀必须马上消失。
     */
    fun onDelta(d: ChatDelta, nowMs: Long = System.currentTimeMillis()): Snapshot? {
        lastDelta = d
        if (d.attempt != lastAttempt) {
            lastAttempt = d.attempt
            thinkBuf.clear()
            textBuf.clear()
            lastPush = 0L
            return Snapshot()
        }
        val isThink = d.kind == ChatDelta.Kind.THINK
        val buf = if (isThink) thinkBuf else textBuf
        buf.append(d.chunk)
        if (buf.length > TAIL_CHARS) buf.delete(0, buf.length - TAIL_CHARS)
        if (nowMs - lastPush < PUSH_INTERVAL_MS) return null
        lastPush = nowMs
        return snapshot(if (isThink) StreamPhase.THINKING else StreamPhase.WRITING)
    }

    /** 当前缓冲的快照。字数取**最近一帧的累计值**，不是缓冲里剩的字数。 */
    fun snapshot(phase: StreamPhase = StreamPhase.WRITING): Snapshot {
        val d = lastDelta
        return Snapshot(
            thinking = thinkBuf.toString(),
            text = textBuf.toString(),
            thinkingChars = d?.thinkingChars ?: 0,
            textChars = d?.textChars ?: 0,
            phase = phase,
            hasThinking = (d?.thinkingChars ?: 0) > 0,
        )
    }

    /** 整轮收齐后强制写最终快照：节流会吃掉最后一帧，不 flush 停在半路。 */
    fun flush(): Snapshot = snapshot(StreamPhase.WRITING)
}

/**
 * 把 [ChatStream] 接进 Compose：主线程投递 + **迟到帧作废**。
 *
 * 为什么要 gen：一轮结束（或重开一轮）后，上一轮还在 post 队列里的快照会被补到
 * 新状态上——界面先是空的，两秒后突然跳出上一轮的思考尾巴。每轮 reset 时递增，
 * 投递前比对，过期直接丢。
 */
@Stable
class ChatStreamHandle internal constructor() {
    var state by mutableStateOf(ChatStream.Snapshot())
        internal set

    private val stream = ChatStream()
    private val gen = AtomicInteger(0)
    private val main = Handler(Looper.getMainLooper())

    fun reset() {
        gen.incrementAndGet()
        stream.reset()
        state = ChatStream.Snapshot()
    }

    fun onDelta(d: ChatDelta) {
        val snap = stream.onDelta(d) ?: return
        val g = gen.get()
        main.post { if (g == gen.get()) state = snap }
    }

    /** 在**主线程**收尾时调用（协程 resume 处），直接写最终快照，不再 post。 */
    fun flush() {
        gen.incrementAndGet()
        state = stream.flush()
    }
}

@Composable
fun rememberChatStream(): ChatStreamHandle {
    val h = remember { ChatStreamHandle() }
    DisposableEffect(h) { onDispose { h.reset() } }
    return h
}

/**
 * 运行时的「模型实时数据流」。
 *
 * 两块都是**已经收到的原文**：思考链路来自 reasoning 帧，输出文本来自 content 帧。
 * 网关不给思考帧时明说没给，不拿正文冒充思考，也不编一句「正在分析」。
 * 半截的工具协议在输出块里原样可见，但只有整段收齐才会被解析执行。
 */
@Composable
fun LiveStreamCard(s: ChatStream.Snapshot, title: String = "模型实时数据流", note: String? = null) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 6.dp)
            // M3 重构：实时流卡片是气泡里的一层内嵌块，走容器角色 Surface2.inset()（实色），
            // 圆角走 M3 形状阶 Rd.inner；原来是 surfaceVariant 叠 35% 半透明 + 手写 10dp 圆角
            .background(Surface2.inset(), Rd.inner)
            .padding(12.dp),
    ) {
        Text("$title · ${s.phase.label}", style = Ty.body(), fontWeight = FontWeight.Medium)
        Text(
            "思考 ${s.thinkingChars} 字 / 输出 ${s.textChars} 字",
            style = Ty.caption(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // S238：多批任务里「刚补完一批」比字数有用——用户靠它判断是在动还是卡住。
        if (!note.isNullOrBlank()) {
            Text(
                note,
                style = Ty.caption(),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        // 一帧都还没收到时不能断言「网关没给思考帧」——那是在替还不知道的事下结论。
        // 只有确实收到过帧、且其中没有思考帧，才如实说明。
        val anyFrame = s.thinkingChars + s.textChars > 0
        if (!s.hasThinking && anyFrame) {
            Text(
                "这个网关这次没返回思考帧；下面是模型的原始输出。",
                style = Ty.caption(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        } else if (!anyFrame) {
            Text(
                "还没收到第一帧。",
                style = Ty.caption(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        if (s.thinking.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text("思考链路（最近一段）", style = Ty.caption(), fontWeight = FontWeight.Medium)
            LiveScroll(s.thinking)
        }
        if (s.text.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text("输出文本（最近一段）", style = Ty.caption(), fontWeight = FontWeight.Medium)
            LiveScroll(s.text)
        }
    }
}

/** 流式文本贴底、可选中：与提取面板的 LiveBlock 同一套语义。 */
@Composable
private fun LiveScroll(text: String) {
    val scroll = rememberScrollState()
    LaunchedEffect(text) { scroll.scrollTo(scroll.maxValue) }
    SelectionContainer {
        Text(
            text,
            // M3 重构：等宽小字收成唯一一份 Ty.mono()（labelSmall + Monospace + 11/16sp + onSurfaceVariant），
            // 不再在这里手拼一份
            style = Ty.mono(),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 150.dp)
                .verticalScroll(scroll)
                .padding(8.dp),
        )
    }
}

/**
 * 输入栏：**一个容器装全部**（S218）。
 *
 * 框里从上到下：`header`（引用 / Skill）→ 文字 → 动作行（模式、次动作、发送 / 停止）。
 * 2026-12-12 之前它是「新对话图标 + 胶囊输入框 + 框外圆形发送键」三件并排——
 * 输入框被两侧挤到占位文案都要截断，而石墨参考（千问 / 文心 / ChatGPT）都是
 * 一个圆角容器把「这一句话带着什么」和「这句话发不发」装在一起。
 *
 * 差异用插槽表达，不用布尔参数堆：
 * - [header]：引用条与 Skill 一排（挂在框内顶部，数量为 0 时不占高度）
 * - [leading]：动作行左侧，Agent 的「先出方案」
 * - [secondary]：动作行次左，节点对话的「入正文」
 * - [onLongSend]：Agent 的长按切「先出方案」
 * - [onStop]：忙时这颗键点下去就是停止（S212）。**同一颗键、同一个位置**——
 *   等待中用户唯一想按的就是它，另起一颗新键会让人先找再点
 */
@Composable
fun ChatComposer(
    value: String,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    busy: Boolean,
    placeholder: String,
    modifier: Modifier = Modifier,
    /**
     * 容器顶部那几行「这一句话带着什么」：引用条、Skill 一排（S218）。
     *
     * 为什么挂在**框内**而不是框上方：参考产品（千问 / 文心 / ChatGPT）都把
     * 附件与模式收在同一个输入容器里——框外每多一条 bar，消息区就少一条 bar 的高度，
     * 而这些都是「这句话的一部分」，不是「另一件事」。
     */
    header: (@Composable () -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    secondary: (@Composable () -> Unit)? = null,
    onLongSend: (() -> Unit)? = null,
    /** 忙时点发送键 = 停止当前这一炉；null = 老行为（只转圈，不可点）。 */
    onStop: (() -> Unit)? = null,
    stopDesc: String = "停止本次对话",
    sendDesc: String = "发送",
    /** 键盘上的动作键（节点对话是「发送」）；默认不接管。 */
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    val canSend = !busy && value.isNotBlank()
    // 忙且有停止入口 → 这颗键变成「停止」（S212）。不是转圈旁边再加一颗：
    // 等待中手指已经在这个位置，多一颗键只多一次寻找。
    val canStop = busy && onStop != null
    // S220：忙且动作行里没有别的东西（Agent 页就是这样——忙时「先出方案」和 Skill 入口都收起）
    // → 把停止键收进**文字那一行**，整条动作行不再画。
    //
    // 这是 Duck.ai / ChatGPT 生成中的形态：一次只有一件事在发生，输入区就是「一行字 + 一颗停止键」。
    // 留一条空的动作行会白占 48dp —— 那正好是消息区少掉的一行。
    val inlineStop = canStop && leading == null && secondary == null
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            // S218：输入区从「三个件并排」收成**一个容器**——千问 / 文心 / ChatGPT 都是这么做的：
            // 附着的上下文挂容器顶部，文字在中间，动作行在底部，发送键回到框内右下角。
            // 旧版是「新对话图标 + 胶囊输入框 + 框外圆形发送键」，输入框被挤到占位文案都要截断。
            .clip(Rd.card)
            .background(Surface2.inset())
            // 1dp 描边：这一屏只有这一处输入面，压在 surfaceContainer 的底栏上要能看见边界。
            // 只靠底色，动态取色换一套之后它就和底栏糊成一片（参考产品全都给了这条边）。
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, Rd.card)
            .padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 6.dp),
    ) {
        // 顶部：这一句话带着什么（引用条 / Skill 一排）。没有的时候一行都不占。
        header?.let { it() }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = if (header != null) 6.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 26.dp),
            ) {
                if (value.isEmpty()) {
                    Text(
                        placeholder,
                        // Ty.caption() 已捆好 onSurfaceVariant，占位不再叠 75% 半透明
                        style = Ty.caption(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    // Ty.row() 已经是 bodyMedium + onSurface，不再 copy(color = …)
                    textStyle = Ty.row(),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    // 4 → 5 行：框不再被左边图标和右边圆键夹着，宽出来那一截留给长句
                    maxLines = 5,
                    keyboardOptions = keyboardOptions,
                    keyboardActions = keyboardActions,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            // 忙时那一颗就住在这一行的右端（见 inlineStop）
            if (inlineStop) {
                Spacer(Modifier.width(6.dp))
                ComposerActionButton(
                    canSend = canSend,
                    canStop = canStop,
                    busy = busy,
                    onSend = onSend,
                    onStop = onStop,
                    onLongSend = onLongSend,
                    sendDesc = sendDesc,
                    stopDesc = stopDesc,
                )
            }
        }
        if (!inlineStop) {
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 动作行左侧：Agent 的「先出方案」、节点对话的「入正文」。
                // 放在框内而不是框外——框外那一排每多一件，输入框就窄一截。
                leading?.let { it() }
                secondary?.let { it() }
                Spacer(Modifier.weight(1f))
                ComposerActionButton(
                    canSend = canSend,
                    canStop = canStop,
                    busy = busy,
                    onSend = onSend,
                    onStop = onStop,
                    onLongSend = onLongSend,
                    sendDesc = sendDesc,
                    stopDesc = stopDesc,
                )
            }
        }
    }
}

/**
 * 发送 / 停止那一颗（S212 起的同一颗键，S220 抽出来给两处调用）。
 *
 * **框内右下角**，视觉 36dp 圆，命中区仍是 48dp：36dp 的视觉比动作行里别的件都小，
 * 直接给它 36dp 就低于最小点击目标；套一层透明 48dp 把「看得见的圆」和「点得到的区」分开，
 * 涟漪也仍然裁在圆里。
 */
@Composable
private fun ComposerActionButton(
    canSend: Boolean,
    canStop: Boolean,
    busy: Boolean,
    onSend: () -> Unit,
    onStop: (() -> Unit)?,
    onLongSend: (() -> Unit)?,
    sendDesc: String,
    stopDesc: String,
) {
    Box(
        Modifier
            .size(48.dp)
            .clip(CircleShape)
            .then(
                if (canStop) {
                    // 忙时不接管长按：长按切「先出方案」在等待中没有意义，
                    // 而误触切换模式会让下一句行为变化，用户却不知道是自己按出来的
                    Modifier.combinedClickable(onClick = { onStop?.invoke() }, onLongClick = {})
                } else if (onLongSend != null) {
                    Modifier.combinedClickable(onClick = { if (canSend) onSend() }, onLongClick = onLongSend)
                } else {
                    Modifier.combinedClickable(
                        onClick = { if (canSend) onSend() },
                        onLongClick = {},
                    )
                }
            )
            .semantics { contentDescription = if (canStop) stopDesc else sendDesc },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(
                    when {
                        // 停止是「打断正在发生的事」：用 error 色，与发送的成功感分开，
                        // 且整颗实心——等待中它是唯一的可操作件，必须一眼看见
                        canStop -> MaterialTheme.colorScheme.error
                        canSend -> MaterialTheme.colorScheme.primary
                        // 禁用态用容器角色实色，别用「主题色叠半透明」——
                        // 半透明在动态取色下会和框底色叠出第三种颜色
                        else -> MaterialTheme.colorScheme.surfaceContainerHighest
                    }
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (canStop) {
                Icon(
                    Icons.Default.Stop,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onError,
                    modifier = Modifier.size(18.dp),
                )
            } else if (busy) {
                // 没接停止入口的调用点（老行为）：转圈照样转。
                // 这里保留 CircularProgressIndicator：按钮里这颗只有 18dp，
                // 而 LoadingIndicator 的尺寸由规范内部给定（48dp 一档），
                // 换过去会把整颗按钮撑满——「发送键的尺寸不变」是硬约束，所以不动。
                CircularProgressIndicator(
                    Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                ArrowUpGlyph(
                    color = if (canSend) MaterialTheme.colorScheme.onPrimary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 发送键的箭头。
 *
 * S136 时这里是自绘的 Canvas 线条（「不引入图标库，线条图形与全系统的手绘风格一致」）。
 * M3 重构后图标库已随 material-icons-extended 引入，改用标准件 [Icons.Default.ArrowUpward]：
 * 不再靠三根 drawLine 拼，图标本身由规范保证粗细与栅格对齐。
 *
 * 为什么不是 `Icons.AutoMirrored.Filled.ArrowUpward`：**它不存在**——
 * automirrored 那一组只收 RTL 下会翻向的图标（ArrowLeft / ArrowRight / Send…），
 * 向上的箭头在 RTL 里不翻转，所以只在 `filled` 里。**签名没变**（color / size），调用点不用动。
 */
@Composable
fun ArrowUpGlyph(color: Color, size: Dp = 18.dp) {
    Icon(
        Icons.Default.ArrowUpward,
        // 装饰性图标：整颗按钮的 contentDescription（sendDesc）已经给了读屏名字
        contentDescription = null,
        tint = color,
        modifier = Modifier.size(size),
    )
}
