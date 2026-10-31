package com.qql2.condense.data

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * 节点模型的**唯一一份定义**。
 *
 * 这些类型直接 `@Serializable`，内核 `coreSnapshot` 返回的 JSON 一步反序列化到位——
 * 中间不再有 `DtoNode` 那样一份逐字段镜像的副本。之前那份 DTO 有 11 个类、180 行，
 * 每个字段都要在 `toNode` 里抄一遍：加一个字段忘了抄，前端就静默少一个字段
 * （`srsStmt` / `srsEdge` 就是这样丢过一次，复习队列里的卡片全没了，不报错）。
 *
 * **类型留在这里、算法在内核**：类型是「界面与数据的约定」，App 的 Compose 代码按它
 * 渲染；而怎么从 md 算出这些字段，只有 `core/` 一份实现。Kotlin 不再解析 md。
 *
 * 字段名与内核 JSON 的 key 逐字对应（都是 camelCase），所以没有一个 `@SerialName`。
 * 改变任一字段名 = 改协议，两边同时改。
 */

/** 一条陈述 / 一条边说明的来源。JSON 里是 [wire]（小写下划线）。 */
@Serializable(with = SourceKindSerializer::class)
enum class SourceKind(val wire: String) {
    AI_WRITTEN("ai_written"),
    AI_INFERRED("ai_inferred"),
    USER("user"),

    /** 融合陈述（归并自其它陈述的新内容）。徽章常驻——认可后 kind 不动。 */
    FUSED("fused");

    companion object {
        fun parse(s: String): SourceKind? = entries.firstOrNull { it.wire == s }
    }
}

/**
 * 节点状态。**不是 enum，是「包着原始字符串的值类」**。
 *
 * 内核把 status 当字符串透传，Kotlin 折成四个枚举值就会把未知值（手改的「草案」、
 * 以后新增的「归档」）变成空串。以前读错只是显示错，现在写也走内核，但**显示仍然
 * 要诚实**：文件里写了什么，界面上就能看见什么。
 *
 * 换成 value class 后 `status == NodeStatus.FORMAL` 仍然成立（按 raw 比较）。
 */
@Serializable(with = NodeStatusSerializer::class)
@JvmInline
value class NodeStatus(val wire: String) {
    /** UI 显示用。未知值原样显示——比显示「?」诚实。 */
    val label: String get() = wire.ifEmpty { "?" }

    override fun toString(): String = label

    companion object {
        val CANDIDATE = NodeStatus("候选")
        val FORMAL = NodeStatus("正式")
        val YOURS = NodeStatus("你的")

        /** 占位用（节点查不到时）。 */
        val UNKNOWN = NodeStatus("")

        fun parse(s: String): NodeStatus = NodeStatus(s)
    }
}

/**
 * 来源的 JSON 映射。
 *
 * 反序列化时遇到未知 kind **兜底成 ai_written**，不抛异常：内核以后加了新 kind，
 * 老 App 读到不该整库打不开。代价是那一枚徽章显示成「AI 撰写」——比白屏好，
 * 而且内核与 App 一起发版时不会出现。
 */
object SourceKindSerializer : KSerializer<SourceKind> {
    override val descriptor =
        PrimitiveSerialDescriptor("SourceKind", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: SourceKind) = encoder.encodeString(value.wire)

    override fun deserialize(decoder: Decoder): SourceKind =
        SourceKind.parse(decoder.decodeString()) ?: SourceKind.AI_WRITTEN
}

object NodeStatusSerializer : KSerializer<NodeStatus> {
    override val descriptor =
        PrimitiveSerialDescriptor("NodeStatus", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: NodeStatus) = encoder.encodeString(value.wire)

    override fun deserialize(decoder: Decoder): NodeStatus = NodeStatus(decoder.decodeString())
}

@Serializable
data class Citation(val file: String, val line: Int, val quote: String)

/**
 * 一条历史项。`depth` 让它能表达**树**：
 * 0 = 这条陈述自己的旧版本；≥1 = 被吸收陈述带来的子树，深度由 md 里 `↳` 的个数承载。
 *
 * 不做 children 递归：md 是唯一真相源，缩进/前缀本来就是扁平序列上的相对量。
 */
@Serializable
data class HistoryEntry(
    val kind: SourceKind,
    val at: String,
    val content: String,
    val citation: Citation? = null,
    val depth: Int = 0,
)

/** 陈述脚注（kind 存在）或边说明脚注（kind 为空） */
@Serializable
data class Footnote(
    val id: String,
    val kind: SourceKind? = null,
    val at: String? = null,
    val by: String? = null,
    val text: String,
    val citations: List<Citation> = emptyList(),
    val history: List<HistoryEntry> = emptyList(),
)

@Serializable
data class Statement(val text: String, val footnoteId: String = "")

@Serializable
data class Edge(
    val type: String,
    val to: String,
    val status: String = "",
    val noteId: String = "",
    val noteText: String = "",
)

@Serializable
data class Srs(
    val due: String? = null,
    val snooze: String? = null,
    val interval: Double = 0.0,
    val ease: Double = 2.5,
    val reps: Double = 0.0,
)

@Serializable
data class BuiltEntry(
    val by: String,
    val model: String? = null,
    val at: String,
    val via: String = "",
    val src: String? = null,
    val targets: List<String> = emptyList(),
)

@Serializable
data class CondenseNode(
    // title/status 给默认值：冲突合并里 `base` 可能是「本机还没有这个节点」的空壳，
    // 内核会照样吐出一个 title 为空的节点。缺默认值会让整次分析反序列化失败，
    // 而那正是最需要看到冲突明细的时候。
    val title: String = "",
    val status: NodeStatus = NodeStatus.UNKNOWN,
    val aliases: List<String> = emptyList(),
    val srs: Srs = Srs(),
    val srsStmt: Map<String, Srs> = emptyMap(),
    val srsEdge: Map<String, Srs> = emptyMap(),
    val edges: List<Edge> = emptyList(),
    val built: List<BuiltEntry> = emptyList(),
    val statements: List<Statement> = emptyList(),
    val footnotes: List<Footnote> = emptyList(),
) {
    /** 陈述脚注（有 kind 的那些），UI 展开陈述依据时用。不参与序列化。 */
    val statementFootnotes: Map<String, Footnote> by lazy {
        footnotes.filter { it.kind != null }.associateBy { it.id }
    }
}
