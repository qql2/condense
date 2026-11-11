package com.qql2.condense.data

import java.io.File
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

/**
 * S129：一次改动的**发起方**。与 [BuiltEntry.by]（落款）分开：AI 提取 / AI 提案执行 = `ai`，
 * 用户在界面上亲手改 = `user`。老数据没有这个字段（null），界面显示「未知」而不是猜。
 */
@Serializable(with = ActorSerializer::class)
@JvmInline
value class Actor(val wire: String) {
    val label: String
        get() = when (wire) {
            "ai" -> "AI 发起"
            "user" -> "你手动"
            else -> wire.ifEmpty { "未知" }
        }

    override fun toString(): String = label

    companion object {
        val AI = Actor("ai")
        val USER = Actor("user")
        fun parse(s: String): Actor = Actor(s)
    }
}

object ActorSerializer : KSerializer<Actor> {
    override val descriptor = PrimitiveSerialDescriptor("Actor", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Actor) = encoder.encodeString(value.wire)

    override fun deserialize(decoder: Decoder): Actor = Actor(decoder.decodeString())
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
    /** S129：谁发起的；null = 老数据未标记 */
    val actor: Actor? = null,
    /** S129：改之前是什么（删掉的陈述、旧关系说明…），单行快照 */
    val before: String? = null,
    /** S129：改之后是什么 */
    val after: String? = null,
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

/* ────────────────── 写操作的结果类型（内核只回 kind，界面按它选文案） ────────────────── */

/**
 * 认可的结果。三态而不是 `Boolean`：
 * 「已经是正式」和「刚认成正式」在用户眼里是同一件事（都成功了），
 * 但对 UI 的文案不一样——前者不该弹「已认可 3 条边」。
 */
sealed interface ApproveOutcome {
    /** 候选 → 正式，顺带认了几条边 */
    data class Approved(val edges: Int) : ApproveOutcome

    /** 已经是正式：无操作 */
    data object AlreadyFormal : ApproveOutcome

    /** 已是「你的」——终态且优于正式，不能再认（认了等于降级） */
    data object AlreadyYours : ApproveOutcome
}

/**
 * 替换陈述的结果。`AlreadyYours` 是**无操作，不是错误**：
 * 这条已经是你的原话、文本也没变——重复提交 / 双击不该报错，也不该扰动文件。
 */
sealed interface ReplaceOutcome {
    /** 换掉了；`oldKind` 是旧脚注的来源，UI 提示「旧版进了历史」时可说明它原来是什么 */
    data class Replaced(val oldKind: SourceKind) : ReplaceOutcome

    data object AlreadyYours : ReplaceOutcome
}

/**
 * 复习目标：一条陈述（脚注 id）或一条边的人话说明（note 脚注 id）。
 * 调度分别记在 `srs_stmt.<id>` / `srs_edge.<id>`，与节点级 srs 互不干扰（D19）。
 */
sealed interface ReviewItem {
    data class Statement(val id: String) : ReviewItem
    data class Edge(val id: String) : ReviewItem
}

/** 一份备份。`stamp` 从文件名里取（`<名>.<时间戳>.bak`，同秒的会带 `-2` 后缀）。 */
data class Backup(val file: File, val stamp: String, val size: Long)

/** 改名的结果。`changedFiles` 是**实际被写过的文件数**（含新文件本身）。 */
data class RenameOutcome(val edgesUpdated: Int, val changedFiles: List<String>)

/**
 * 口述入正文的结果。
 *
 * `noop` 不是失败：这几条旧陈述早就不在正文里、正文已经有同样的话——重复提交不该报错。
 */
data class SpeakResult(
    /** `spoken`（纯追加）/ `absorbed`（覆盖了旧陈述）/ `noop`（无操作） */
    val kind: String,
    /** 写入后节点的陈述总数 */
    val statements: Int,
    /** 被并进来的旧陈述条数 */
    val absorbed: Int,
) {
    val isNoop: Boolean get() = kind == "noop"
}

/**
 * 边操作的结果。`Added` 带新的脚注 id，UI 要拿它定位。
 */
sealed interface EdgeOutcome {
    data class Added(val noteId: String) : EdgeOutcome
    data object Removed : EdgeOutcome
    data object Edited : EdgeOutcome
}

/**
 * 一条 AI 提案（质检台用）：新材料与现有图谱比对出来的、需要人裁决的地方。
 *
 * 来源是 `<库根>/proposals.json`（`compare::read_proposals`），与 Web 端同一份文件、
 * 同一套字段。`id` 由内核算（方向规范化过），**忽略/确认都按 id**——不能用下标：
 * 列表顺序会随下次比对变，用下标记住选择会错位。
 */
@kotlinx.serialization.Serializable
data class Proposal(
    /** `conflict` 矛盾 / `merge` 融合 / `relation` 新关系 / `type` 类型提名 */
    val kind: String = "",
    @kotlinx.serialization.SerialName("new_title") val newTitle: String = "",
    @kotlinx.serialization.SerialName("new_footnote_id") val newFootnoteId: String = "",
    @kotlinx.serialization.SerialName("old_title") val oldTitle: String = "",
    @kotlinx.serialization.SerialName("old_footnote_id") val oldFootnoteId: String? = null,
    /** AI 的人话解释：为什么判定矛盾/融合/该连边 */
    val rationale: String = "",
    /** 建议的裁决动作描述 */
    val suggestion: String = "",
    val id: String = "",
) {
    val kindLabel: String
        get() = when (kind) {
            "conflict" -> "矛盾"
            "merge" -> "融合"
            "relation" -> "新关系"
            "type" -> "类型提名"
            else -> kind
        }
}

/**
 * 一条对话会话的摘要（存档列表用，不含消息体）。
 *
 * 与 Web 端 `sessions/<id>.json` 同一批文件（实现在 `core/src/session.rs`）。
 * 手机端的会话 id 由节点 title 派生，所以这里主要是「哪些节点聊过、聊到什么时候」。
 */
@kotlinx.serialization.Serializable
data class SessionMeta(
    val id: String = "",
    val node: String = "",
    val created: String = "",
    val updated: String = "",
    /** 消息条数 */
    val turns: Int = 0,
)
