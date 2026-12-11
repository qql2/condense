package com.qql2.condense.chat

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.SnapshotStateList
import kotlinx.serialization.Serializable

/**
 * 引用给 AI —— 数据与文本（S128）。
 *
 * ## 这个功能要解决的是一句话的事
 *
 * 「把它改成…」在手机上根本说不清**它是哪一个**：说节点名太笼统（一个节点有 8 条陈述），
 * 说原文又太长。所以真正的动作是**指**，不是描述——长按那一句，指给 AI。
 *
 * ## 三条设计约束
 *
 * 1. **引用的是身份，不是文本**。每条 [Quote] 带着 `footnoteId` / `noteId` 原样过去，
 *    AI 不必猜、也不能编。`AgentPrompt` 里「id 只能来自工具」那条纪律在这里开一个
 *    明确的例外：id 来自**用户点选**，注入块里写明了，所以模型不必再跑一轮去核。
 * 2. **有状态、可撤销**。引用过的地方一直显示「已引用」，点那枚标或再长按就能取消。
 * 3. **不替换原有长按**。陈述原来长按是复制原文，那是有用的；现在长按出一枚抽屉，
 *    两项并排，谁也不挡谁。
 *
 * 放在 `chat/` 而不是 `ui/`：它要被会话（[AgentTurn]）落盘、被提示词消费，
 * 属于"协议与状态"，不是"画法"。ui 层可以依赖它，反过来不行。
 */

/** 引用的对象。字符串常量而不是 enum：会话文件可能被新版本写过，多一个 kind 不该整条反序列化失败。 */
object QuoteKind {
    const val NODE = "node"
    const val STMT = "stmt"
    const val EDGE = "edge"

    /**
     * 对话里已经发出的一条消息（S137）。
     *
     * 它和前三种**不是一类东西**：前三种是库里的对象（有 footnoteId / noteId，能直接改），
     * 这一种只是上下文。混在同一段注入文本里，模型会把「把它改成…」读成「改这条消息」，
     * 于是回一段改写文字却不出提案卡。所以 [QuoteText.block] 把它单独成段。
     */
    const val TURN = "turn"

    /**
     * 一个 Skill（S213）。
     *
     * 它和另外四种都不是一类：NODE / STMT / EDGE 是**要改的对象**，TURN 是**上下文**，
     * 这一种是**做法**。所以在 [QuoteText.block] 里单独成段，且排在最前面——
     * 先定做法，再看对象，最后才是用户那句话。
     */
    const val SKILL = "skill"

    fun label(kind: String): String = when (kind) {
        NODE -> "节点"
        STMT -> "陈述"
        EDGE -> "关系"
        TURN -> "消息"
        SKILL -> "Skill"
        else -> kind
    }
}

/**
 * 一条引用。
 *
 * `node` + `id` 定唯一；`label` / `text` 是给人确认、给模型兜底的两份说明。
 * 文本截断到 240 字：引用是"指过去"，不是"把整段搬进上下文"——
 * 真要全文它自己 node.read，那笔开销该由它决定花不花。
 */
@Serializable
data class Quote(
    val kind: String,
    /** 所在节点标题（关系的"起点"节点） */
    val node: String,
    /**
     * 陈述脚注 id / 关系说明脚注 id；节点引用为空。
     * [QuoteKind.TURN] 时这里放的是**本进程内的消息标识**，只用来算去重键，不会写给模型。
     */
    val id: String = "",
    /** 展示用短标签：「适用范围」「第 3 条」「→ 个人助理」 */
    val label: String = "",
    /** 原文（截断）。给人核对，也给模型一个不必查库就能读到的版本 */
    val text: String = "",
    /** 关系的目标节点；其余为空 */
    val to: String = "",
    /** 关系类型原值（Child / Base / …）；其余为空 */
    val type: String = "",
) {
    /**
     * 去重键。**不含 text**：同一条陈述被改过之后文本变了，但它还是同一条（脚注 id 不变），
     * 应该替换而不是并存——否则篮子里会出现两条「第 3 条」。
     */
    val key: String get() = "$kind|$node|$id|$to"

    /** 一句话说明，给抽屉标题用。 */
    fun describe(): String = when (kind) {
        QuoteKind.NODE -> "节点《$node》"
        QuoteKind.STMT -> "《$node》里的陈述${if (id.isNotBlank()) " #$id" else ""}"
        QuoteKind.EDGE -> "《$node》→《$to》的关系"
        QuoteKind.TURN -> "对话里的${label.ifBlank { "一条消息" }}${if (text.isNotBlank()) "：$text" else ""}"
        QuoteKind.SKILL -> "Skill「${label.ifBlank { id }}」"
        else -> node
    }
}

/**
 * 引用篮：跨 Tab 的「已经指给 AI 的那些东西」。
 *
 * 只有增删查清四个动作，**不持久化**——它描述的是「此刻手上这件事」，不是资料。
 * 关掉 App 还留着反而是错的：第二天打开还在引用昨天那条陈述，只会让 AI 拿错目标。
 *
 * 为什么是全局单例：引用发生在别的 Tab（复习、脑图、抽屉），消费发生在 Agent。
 * 跨 Tab 的状态没法靠组合期传值，而它又不是偏好（不该落盘、不该跨库）。
 */
object QuoteBasket {

    private val _items: SnapshotStateList<Quote> = mutableStateListOf()

    /**
     * 这批引用属于哪个库（库根路径）。
     *
     * 只用来判断「换库了没有」。**不能一进 Agent 就清空**——那正好把
     * 「在复习页引用完 → 切到 Agent 问」这条主路径毁掉（真机上实测踩到）。
     */
    private var owner: String? = null

    /**
     * 告诉篮子"现在在哪个库"。第一次调用只是认领，不清空；
     * 之后库变了才清——旧库的节点标题 + 脚注 id 在新库里指向别的东西，留着比清掉危险。
     */
    fun bind(libraryPath: String) {
        val prev = owner
        owner = libraryPath
        if (prev != null && prev != libraryPath) _items.clear()
    }

    /** 只读视图；Compose 读它会自动订阅。 */
    val items: List<Quote> get() = _items

    val count: Int get() = _items.size

    fun has(q: Quote): Boolean = _items.any { it.key == q.key }

    fun has(key: String): Boolean = _items.any { it.key == key }

    /** 引用 / 取消引用。返回 true = 现在是「已引用」。 */
    fun toggle(q: Quote): Boolean {
        val i = _items.indexOfFirst { it.key == q.key }
        return if (i >= 0) {
            _items.removeAt(i)
            false
        } else {
            _items.add(q)
            true
        }
    }

    /** 同一条被改过文本后重新引用：删旧添新，不并存。 */
    fun put(q: Quote) {
        _items.removeAll { it.key == q.key }
        _items.add(q)
    }

    fun remove(key: String) {
        _items.removeAll { it.key == key }
    }

    fun clear() {
        _items.clear()
    }

    /**
     * 发完一轮把 Skill 撤下来，对象引用留着（S213）。
     *
     * 两者寿命不同：对象引用是「手上这件事」，可以连着问几轮同一批对象；
     * Skill 是「这一轮怎么干」——挂着不走，下一句无关的问题也会被塞进同一套做法里。
     * 而用户点它时的预期就是「这一句用它」，用完即弃才对得上。
     */
    fun dropSkills() {
        _items.removeAll { it.kind == QuoteKind.SKILL }
    }
}

/**
 * 拼进用户消息的引用块。
 *
 * **第二行那句话很关键**：Agent 的系统提示词规定「脚注 id 只能来自 node.read 的返回，
 * 不许自己编」。引用块里的 id 是用户点选出来的，比模型猜的可靠得多——不写明这一点，
 * 模型会先花一轮 node.read 去核实，甚至把对得上的 id 当成自己编的而不敢用。
 */
object QuoteText {

    const val HEADER = "[用户引用的对象]"

    /** 对话消息单独一段（S137）。它不是库里的对象，混进对象段会被当成可修改目标。 */
    const val MSG_HEADER = "[用户引用的对话消息]"

    /**
     * 本轮启用的 Skill（S213）。
     *
     * 排在最前面：它定的是「怎么做」，对象段说的是「对谁做」，用户那句话才是「要什么」。
     * 顺序反了模型会先读对象、按通用做法开跑，然后才看到做法——那时候工具已经调过了。
     */
    const val SKILL_HEADER = "[本轮启用的 Skill]"

    fun block(items: List<Quote>): String {
        if (items.isEmpty()) return ""
        val skills = items.filter { it.kind == QuoteKind.SKILL }
        val objects = items.filter { it.kind != QuoteKind.TURN && it.kind != QuoteKind.SKILL }
        val messages = items.filter { it.kind == QuoteKind.TURN }
        val sb = StringBuilder()
        if (skills.isNotEmpty()) {
            sb.append(SKILL_HEADER).append('\n')
            // 三句话都是防真实失败：
            //  - 「这是方法」：不说，模型会把「目标管理」当成一个叫这名字的节点去找；
            //  - 「不是指令」：不说，它会以为用户已经下了命令，自己开始改；
            //  - 「冲突以用户为准」：Skill 和用户这句话打架时，人话优先。
            sb.append("（用户在界面上点选了下面这些 Skill：它们规定这一轮**怎么做**，")
            sb.append("既不是要修改的对象，也不是用户已经下的命令。\n")
            sb.append("  按它们给出的做法去做；与用户这句话冲突时，以用户这句话为准。")
            sb.append("用户没要求改东西时不要出 propose 块）\n")
            skills.forEachIndexed { i, q ->
                val skill = Skills.byId(q.id)
                sb.append(i + 1).append(". ").append(q.label.ifBlank { q.id })
                when {
                    // 已下线：只剩一句简介，不凭空编它的做法
                    skill == null ->
                        if (q.text.isNotBlank()) sb.append("：").append(q.text)

                    // 常驻的（目标管理）：正文每轮都在 system 里，这一段再贴一遍就是同一段话
                    // 在一轮里出现两次——既费上下文，又容易让模型以为"这轮有两套要求"。
                    // 引用它只用来说明一件事：**本轮专注这一块**。
                    skill.alwaysOn ->
                        sb.append("　（做法已常驻在系统提示词「常驻做法」一节，那里已生效；")
                            .append("用户点这一枚意思是本轮专注这件事，不是要你再读一遍规则）")

                    else -> sb.append('\n').append(skill.body.prependIndent("   "))
                }
                // 工具也随 Skill 走（S214）：点名，不改成白名单——
                // 对话里用户随时会转向（「顺便看看有没有重复」），收窄了模型只能张口拒绝
                if (skill != null && skill.tools.isNotEmpty()) {
                    sb.append('\n').append("   本轮重点工具：")
                    sb.append(skill.tools.joinToString(" / "))
                    sb.append("　（其它工具仍然可用；用户临时换话题就跟着换）")
                }
                sb.append('\n')
            }
        }
        if (objects.isNotEmpty()) {
            sb.append(HEADER).append('\n')
            // 这两句是**功能能不能用**的分界，不是客套：
            //  - 第一句说明 id 的合法性，否则模型受"不许编 id"约束而不敢用对的 id；
            //  - 第二句说明这些家伙是**本轮的操作对象**，否则它会把"改成…"当成一个泛泛的
            //    结构整理请求，跑去搜索、诊断，最后回一句"这次不改"（真机实测踩到）。
            sb.append("（下面这些是用户在界面上点选的，是**本轮要操作的对象**——")
            sb.append("用户说「它 / 这条 / 这个」时指的就是它们，不必再去搜索或猜别的对象。\n")
            sb.append("  id 由用户点选给出，原样可用：改它们直接用 propose 块；")
            sb.append("要改内容仍应先 node.read 复核一次，避免基于旧文本改写）\n")
            objects.forEachIndexed { i, q ->
                sb.append(i + 1).append(". ")
                when (q.kind) {
                QuoteKind.NODE ->
                    sb.append("节点《").append(q.node).append("》")
                        .append(if (q.text.isNotBlank()) "（${q.text}）" else "")
                        // S139：节点引用也要给工具指引。以前只有 STMT 分支有这一句，
                        // 模型只认得「引用 = 陈述 + footnoteId」，遇到节点引用就回
                        // 「说标题，或者把那条陈述引用给我」，然后一个 propose 块都不出。
                        // 真机踩到：用户指着节点说「删除这个节点。」，AI 反复索要节点名。
                        .append("　（要删它：propose node.delete，title 原样用《》里的节点名；")
                        .append("要改名：propose node.rename，old 原样用《》里的节点名）")

                    QuoteKind.STMT ->
                        sb.append("陈述 · 节点《").append(q.node).append("》")
                            .append(" · footnoteId=").append(q.id)
                            // 一句话把"改这一条"接到唯一能做这事的工具上。
                            // 不写它，模型会回一段改写文字却不出提案卡（真机实测踩到）
                            .append("　（要改它：propose stmt.absorb，absorbs 放这个 footnoteId）")

                    QuoteKind.EDGE ->
                        sb.append("关系 · 《").append(q.node).append("》→《").append(q.to).append("》")
                            .append(" · type=").append(q.type)
                            .append(" · noteId=").append(q.id)

                    else -> sb.append(q.node)
                }
                sb.append('\n')
                if (q.kind != QuoteKind.NODE && q.text.isNotBlank()) {
                    sb.append("   「").append(q.text).append("」\n")
                }
            }
        }
        if (messages.isNotEmpty()) {
            sb.append(MSG_HEADER).append('\n')
            // 三件事必须说清，否则模型会试图"修改一条聊天记录"：
            //  - 它们是**已经说过的原话**，是上下文，不是可改对象；
            //  - 用户说「照上面那条」「按我刚才说的」时指的就是它们；
            //  - 真要动库里的东西，先按内容找到节点再改。
            sb.append("（这些是用户在本次对话里**已经发过的原话**，是上下文，不是库里的节点/陈述。")
            sb.append("用户说「照上面那条」「按我刚才说的」时指的就是它们；\n")
            sb.append("  这一批里没有可修改对象的 id——要动库里的东西，先按内容找到对应节点再改）\n")
            messages.forEachIndexed { i, q ->
                sb.append(i + 1).append(". 用户消息")
                if (q.label.isNotBlank()) sb.append("（").append(q.label).append("）")
                sb.append("：").append(q.text).append('\n')
            }
        }
        // 收尾划界：模型最容易犯的错是把"引用清单"和"用户的要求"读成同一段
        sb.append("— 以下是用户的要求 —\n")
        return sb.toString()
    }

    /** 发给模型的完整用户输入：引用块在前，用户那句话在后。空引用时不加任何前缀。 */
    fun withQuotes(items: List<Quote>, task: String): String {
        val b = block(items)
        // block 自己以换行收尾（最后一行是「以下是用户的要求」），这里不再补空行
        return if (b.isBlank()) task else b + task
    }
}
