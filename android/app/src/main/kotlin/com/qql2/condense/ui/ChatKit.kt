package com.qql2.condense.ui

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
fun LiveStreamCard(s: ChatStream.Snapshot) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 6.dp)
            .background(
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                RoundedCornerShape(10.dp),
            )
            .padding(12.dp),
    ) {
        Text("模型实时数据流 · ${s.phase.label}", style = Ty.body(), fontWeight = FontWeight.Medium)
        Text(
            "思考 ${s.thinkingChars} 字 / 输出 ${s.textChars} 字",
            style = Ty.caption(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // 一帧都还没收到时不能断言「网关没给思考帧」——那是在替还不知道的事下结论。
        // 只有确实收到过帧、且其中没有思考帧，才如实说明。
        val anyFrame = s.thinkingChars + s.textChars > 0
        if (!s.hasThinking && anyFrame) {
            Text(
                "这个网关这次没返回思考帧；下面是模型的原始输出，收齐后才解析。",
                style = Ty.caption(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        } else if (!anyFrame) {
            Text(
                "还没收到第一帧；模型开始返回后，思考链路与输出文本会分别出现在这里。",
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
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                lineHeight = 16.sp,
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 150.dp)
                .verticalScroll(scroll)
                .padding(8.dp),
        )
    }
}

/**
 * 输入栏：胶囊输入框 + 圆形发送（忙时转圈）。两处对话共用同一套手感。
 *
 * 差异用插槽表达，不用布尔参数堆：
 * - [leading]：Agent 的「新对话」（常驻位的低频动作）
 * - [secondary]：节点对话的「入正文」（把这段话记成你的陈述，不经 AI）
 * - [onLongSend]：Agent 的长按切「先出方案」
 */
@Composable
fun ChatComposer(
    value: String,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    busy: Boolean,
    placeholder: String,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    secondary: (@Composable () -> Unit)? = null,
    onLongSend: (() -> Unit)? = null,
    sendDesc: String = "发送",
    /** 键盘上的动作键（节点对话是「发送」）；默认不接管。 */
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        leading?.let {
            it()
            Spacer(Modifier.width(8.dp))
        }
        Box(
            Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 14.dp, vertical = 13.dp),
        ) {
            if (value.isEmpty()) {
                Text(
                    placeholder,
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                textStyle = Ty.row().copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                maxLines = 4,
                keyboardOptions = keyboardOptions,
                keyboardActions = keyboardActions,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        secondary?.let {
            Spacer(Modifier.width(6.dp))
            it()
        }
        Spacer(Modifier.width(8.dp))
        val canSend = !busy && value.isNotBlank()
        Box(
            Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(
                    if (canSend) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.surfaceVariant
                )
                .then(
                    if (onLongSend != null) {
                        Modifier.combinedClickable(onClick = { if (canSend) onSend() }, onLongClick = onLongSend)
                    } else {
                        Modifier.combinedClickable(
                            onClick = { if (canSend) onSend() },
                            onLongClick = {},
                        )
                    }
                )
                .semantics { contentDescription = sendDesc },
            contentAlignment = Alignment.Center,
        ) {
            if (busy) {
                CircularProgressIndicator(
                    Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                ArrowUpGlyph(
                    color = if (canSend) MaterialTheme.colorScheme.onPrimary
                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                )
            }
        }
    }
}

/** 输入区图形（S136）：不引入图标库，线条图形与全系统的手绘风格一致。 */
@Composable
fun ArrowUpGlyph(color: Color, size: Dp = 18.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = 1.9.dp.toPx()
        val mid = w / 2f
        drawLine(color, Offset(mid, h * 0.82f), Offset(mid, h * 0.2f), sw, StrokeCap.Round)
        drawLine(color, Offset(mid, h * 0.2f), Offset(w * 0.28f, h * 0.48f), sw, StrokeCap.Round)
        drawLine(color, Offset(mid, h * 0.2f), Offset(w * 0.72f, h * 0.48f), sw, StrokeCap.Round)
    }
}
