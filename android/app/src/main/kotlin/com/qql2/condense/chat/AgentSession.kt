package com.qql2.condense.chat

import com.qql2.condense.data.FsUtil
import com.qql2.condense.data.isConflictCopyName
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Agent 会话的落盘与压缩（S121）。
 *
 * ## 为什么自己存，不复用 ChatStore
 *
 * `ChatStore` 走内核的 `session_save`，格式与 Web 端逐字一致——那是**节点对话**的约定。
 * Agent 会话没有 Web 端对应物（PC 上没有 Agent 工作台），硬套那套格式等于给内核加一个
 * 只有手机用的协议；而且 Agent 的消息带步骤、提案、状态，塞不进 `{role, content}`。
 *
 * 所以：`<库根>/agent/sessions/<id>.json`，一个会话一个文件，跟着库走。
 * 换库就换会话列表——这是对的，会话内容全是关于那个库的。
 *
 * ## 压缩为什么必须有
 *
 * 一轮工具循环动辄上万字观察，会话攒到十几轮就再也放不进上下文。不压缩的后果不是
 * "变慢"，是**它开始忘掉开头**：用户说的第一条约束悄悄丢了，后面全在错误前提下推理。
 * 压缩策略见 [AgentCompact]。
 */
@Serializable
data class AgentSessionFile(
    val id: String = "",
    val title: String = "",
    /**
     * 这段会话属于哪个节点（S184）。空 = Agent Tab 里的普通会话。
     *
     * 统一之后节点对话就是**带节点引用的 Agent 会话**：同一份存储、同一套引擎、
     * 同一个历史列表。旧版把它另存到 `agent/node-sessions/`，历史里看不见，
     * 于是不得不再加一个「对话」Tab 补入口。
     */
    val nodeTitle: String = "",
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    /** 已摘要覆盖的轮数（turns 的前 N 条由 [summary] 代表）。 */
    val summarized: Int = 0,
    /** 早前对话的摘要。空 = 还没压过。 */
    val summary: String = "",
    val turns: List<AgentTurn> = emptyList(),
)

/** 一条消息。`role` = user / agent。 */
@Serializable
data class AgentTurn(
    /** 仅内存用（列表 key）。落盘时无意义，读回来重新编号。 */
    val id: Long = 0,
    val role: String = "user",
    val text: String = "",
    val steps: List<AgentStep> = emptyList(),
    val pendings: List<AgentPending> = emptyList(),
    /**
     * 这一轮是**计划模式**（S122）：只出方案，不落任何改动。
     * 存下来是为了两件事：界面上给「按这个计划执行」的入口；以及下次打开还能看出
     * "这段是方案，不是做过的动作"。
     */
    val plan: Boolean = false,
    /**
     * 这一轮用户引用给 AI 的对象（S128）。
     *
     * 存下来而不是"发完就忘"：重新打开会话时，用户要能看到自己当时指的是哪一句——
     * 否则那条回答（"改好了"）在事后完全无法核对是在改什么。
     * 带默认值，旧会话文件读回来是空列表，不会反序列化失败。
     */
    val quotes: List<Quote> = emptyList(),
    /**
     * 这一轮用到的 Skill id（S251）。
     *
     * 存下来是为了回看历史时也能看见「当时按什么做法做的」——引用条里的 Skill 在发送时
     * 就撤掉了，不落盘的话过一会儿就只剩步骤条里一串工具名。旧会话没有这个字段，
     * 读回来是空表，[SkillUsage.of] 会用 steps 反推兜底。
     */
    val skills: List<String> = emptyList(),
    /**
     * 这一轮的结局（S265）。
     *
     * `""` = 正常跑完；[STATUS_RUNNING] = 发起时就落盘、还没收尾；
     * [STATUS_INTERRUPTED] = 跑到一半进程没了。
     *
     * 加这个字段的直接原因：系统回收进程时 RunResult 永远回不来，会话里就只剩用户
     * 那一句——用户看到的是"什么都没回复"。带上状态，重启后才能把话补上。
     */
    val status: String = "",
) {
    companion object {
        const val STATUS_RUNNING = "running"
        const val STATUS_INTERRUPTED = "interrupted"
    }
}

/** 一次工具调用（或一次中间思考）在步骤条里的一行。 */
@Serializable
data class AgentStep(
    val name: String = "",
    val summary: String = "",
    val result: String = "",
)

/** 一条待确认的提案 + 它当前的状态。 */
@Serializable
data class AgentPending(
    val proposal: AgentProposal = AgentProposal(),
    val state: String = PendingState.WAITING,
    val result: String = "",
)

/**
 * 提案状态用字符串而不是枚举：文件可能被新版本写过（多一个状态），
 * 老版本读到不认识的枚举值会整条反序列化失败——那是"会话打不开"，代价太大。
 */
object PendingState {
    const val WAITING = "waiting"
    /** 计划模式产出的卡：已校验、可展示，但还没解冻成"能确认执行"。 */
    const val PLANNED = "planned"
    const val DONE = "done"
    const val SKIPPED = "skipped"
    const val FAILED = "failed"
}

/** 提案本身也要能落盘（它是会话的一部分）。 */
@Serializable
data class AgentProposal(
    val op: String = "",
    val title: String = "",
    val headline: String = "",
    val detail: String = "",
    val args: Map<String, String> = emptyMap(),
    val why: String = "",
)

object AgentSessionStore {

    /** 最多保留多少个会话文件。超了按更新时间删最旧的。 */
    const val MAX_KEPT = 30

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; prettyPrint = false }

    private val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)

    fun dir(root: File): File = File(File(root, "agent"), "sessions")

    fun file(root: File, id: String): File = File(dir(root), "$id.json")

    fun newId(now: Long = System.currentTimeMillis()): String =
        stamp.format(Date(now)) + "-" + (now % 1000).toString().padStart(3, '0')

    /**
     * 会话列表（不含正文，只有元信息）。
     *
     * 会话数上限只有 30，直接解析全部文件；不做索引文件——索引和正文两份真相
     * 迟早不一致（删了文件没删索引 = 点进去空白）。
     */
    fun list(root: File): List<AgentSessionFile> {
        migrateLegacyNodeSessions(root)
        // 同步冲突副本不是会话（S240）：微力同步/网盘把「两边都改了同一个文件」另存成
        // `<id>.sync-conflict-….json`，里面的 `id` 与主文件一模一样。收进列表就是
        // 同一条会话显示两遍，而且**删掉主文件后它还在**——用户看到的就是「删了又出现」。
        // 判据用节点那边同一份（KnowledgeStore.isConflictCopyName），不在这里再写一套。
        val files = dir(root).listFiles { f ->
            f.isFile && f.name.endsWith(".json") && !isConflictCopyName(f.name)
        } ?: return emptyList()
        return files
            .mapNotNull { f -> runCatching { json.decodeFromString<AgentSessionFile>(f.readText()) }.getOrNull() }
            // S267：列表也得 heal。真机踩到过——点击列表项走的是 openSession(list 里的对象)，
            // 只有 load() 做了 heal，于是列表里点进去仍然是「已完成 · 3 个工具」＋空正文，
            // 用户看到的就是「跑一半没了、什么也没说」。heal 幂等，两处都过一遍最稳。
            .map(::healInterrupted)
            .map(::repairNodeBinding)
            .sortedByDescending { it.updatedAt }
            .take(MAX_KEPT)
    }

    fun load(root: File, id: String): AgentSessionFile? {
        val f = file(root, id)
        if (!f.isFile) return null
        return runCatching { json.decodeFromString<AgentSessionFile>(f.readText()) }
            .getOrNull()
            ?.let(::hideStrayMarkup)
            ?.let(::healInterrupted)
            ?.let(::repairNodeBinding)
    }

    /** 全量覆盖写。失败返回 false（调用方要显示出来，不能静默丢）。 */
    fun save(root: File, s: AgentSessionFile): Boolean = runCatching {
        val f = file(root, s.id)
        f.parentFile?.mkdirs()
        FsUtil.atomicWrite(f, json.encodeToString(s), "agent-session")
        true
    }.getOrDefault(false)

    /* ────────────────── 节点会话（S168） ────────────────── */

    /**
     * 节点会话目录：`agent/node-sessions/<节点>.json`。
     *
     * 为什么和 Agent Tab 的会话分开放：用户打开「历史」时看的是自己那几件事，
     * 几百个节点的对话混进去会把列表淹掉。两者**格式相同、引擎相同**，
     * 只是收纳位置与入口不同。
     */
    fun nodeDir(root: File): File = File(File(root, "agent"), "node-sessions")

    /**
     * 文件名：能读的中文前缀 + 标题哈希。
     *
     * 只用标题会让「A/B」和「A:B」落到同一个文件；只用哈希则谁也看不出这是哪个节点。
     * 两截都留：前半截给人看（备份、同步冲突时能认），后半截保证唯一。
     */
    fun nodeFile(root: File, title: String): File {
        val base = title.trim()
            .replace(Regex("[^\\p{L}\\p{N}]+"), "-")
            .trim('-')
            .take(40)
            .ifBlank { "node" }
        return File(nodeDir(root), "$base-${Integer.toHexString(title.hashCode())}.json")
    }

    fun loadNode(root: File, title: String): AgentSessionFile? {
        migrateLegacy(root, title)
        return load(root, nodeId(title))?.takeIf { it.nodeTitle == title }
    }

    /**
     * 全部节点会话（S173）：Agent 页的「对话」Tab 要把散在几百个节点里的记录收进一处。
     *
     * 节点名从会话自己的 `title` 取——`saveNode` 写的就是节点标题（见 [ChatPane]）；
     * 老文件若 title 空着，退回文件名前缀（`三层交换机-76cbebc3` → `三层交换机`）。
     * 不做索引文件：索引和正文两份真相迟早不一致，而这里最多几十个 JSON。
     */
    fun listNodeSessions(root: File, limit: Int = 40): List<AgentSessionFile> {
        val files = nodeDir(root).listFiles { f ->
            f.isFile && f.name.endsWith(".json") && !isConflictCopyName(f.name)
        } ?: return emptyList()
        return files
            .mapNotNull { f ->
                runCatching { f to json.decodeFromString<AgentSessionFile>(f.readText()) }.getOrNull()
            }
            .map { (f, s) ->
                s.copy(
                    title = s.title.ifBlank { nodeTitleOf(f.name) },
                    // 老版本没写 updatedAt（那时节点会话不参与排序）：用文件时间兜底，
                    // 否则这些记录会全部挤在列表末尾、时间显示成空白。
                    updatedAt = if (s.updatedAt > 0) s.updatedAt else f.lastModified(),
                )
            }
            // 空会话不列：打开只有一片空白，等于列表里多了一条点不动的东西
            .filter { it.turns.isNotEmpty() }
            .sortedByDescending { it.updatedAt }
            .take(limit)
            .map(::hideStrayMarkup)
    }

    /** 文件名 → 节点名：去掉 `.json` 与尾部哈希（[nodeFile] 生成时补的 `-hex`）。 */
    fun nodeTitleOf(fileName: String): String =
        fileName.removeSuffix(".json").substringBeforeLast('-', fileName.removeSuffix(".json"))

    /**
     * 读盘兜底（S172）：旧版本把 DSML 工具标记**原样写进了 turn.text**，
     * 只修解析器对已经存下来的那几轮毫无作用——用户重新打开节点还是那一屏标记。
     *
     * 只动 agent 那侧：user 的原文一个字都不许改（那是他自己的话）。
     * 磁盘上不动，下次正常落盘时自然写成干净的（[AgentTurn] 是不可变数据类，这里只是换了一份）。
     */
    /**
     * 修补「节点绑定丢了」的会话（S184）。
     *
     * 节点会话的 id 一定是 `node-…`（[nodeId]），标题就是节点名。
     * 中间那几版 Agent 会把它当普通会话自动保存一次，而那时 `nodeTitle` 还是空、
     * 序列化时默认值被省略——绑定就这么被抹掉了。id 前缀是唯一可靠的证据：
     * 有前缀、没绑定 → 补回来。普通会话的 id 是时间戳，不会被误判。
     */
    private fun repairNodeBinding(s: AgentSessionFile): AgentSessionFile =
        if (s.nodeTitle.isBlank() && s.id.startsWith("node-") && s.title.isNotBlank()) {
            s.copy(nodeTitle = s.title)
        } else s

    private fun hideStrayMarkup(s: AgentSessionFile): AgentSessionFile =
        s.copy(
            turns = s.turns.map { t ->
                if (t.role == "agent") t.copy(text = AgentProtocol.historyText(t.text)) else t
            },
        )

    /**
     * 给"跑到一半没了"的回合补一句人话（S265）。
     *
     * 只改状态和**空正文**，不动 steps：那些步骤是它当时真查到的东西，用户还要看。
     * 不补的话，会话重开就是「用户问了一句，然后什么都没有」——这正是用户报的现象。
     */
    private fun healInterrupted(s: AgentSessionFile): AgentSessionFile {
        if (s.turns.none { it.status == AgentTurn.STATUS_RUNNING }) return s
        return s.copy(
            turns = s.turns.map { t ->
                if (t.status != AgentTurn.STATUS_RUNNING) t
                else t.copy(
                    status = AgentTurn.STATUS_INTERRUPTED,
                    text = t.text.ifBlank { interruptedNote(t.steps.size) },
                )
            },
        )
    }

    /** 断在半路时给用户看的话。不带"系统建议"这类内部词，只说发生了什么、能怎么办。 */
    fun interruptedNote(steps: Int): String = if (steps <= 0) {
        "这一轮没跑完就断了：还没查到东西，进程就被回收了。再发一次就好。"
    } else {
        "这一轮没跑完就断了：跑到第 $steps 步时进程被系统回收，不是它自己停的。" +
            "下面的步骤是它当时已经查到的东西，可以先看；要继续的话再发一次。"
    }

    fun saveNode(root: File, title: String, s: AgentSessionFile): Boolean = save(
        root,
        s.copy(id = nodeId(title), nodeTitle = title, title = s.title.ifBlank { title }),
    )

    /** 节点会话的稳定 id（S184）：一个节点一段进行中的对话。 */
    fun nodeId(title: String): String = "node-" + Integer.toHexString(title.hashCode())

    /** 把旧 `agent/node-sessions/` 下的 .json 并进 `agent/sessions/`（S184，一次性，迁完改名）。 */
    private fun migrateLegacy(root: File, title: String) {
        val f = nodeFile(root, title)
        if (f.isFile) importLegacy(root, f)
    }

    private fun migrateLegacyNodeSessions(root: File) {
        val d = nodeDir(root)
        val files = d.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return
        files.forEach { importLegacy(root, it) }
    }

    private fun importLegacy(root: File, f: File) {
        val s = runCatching { json.decodeFromString<AgentSessionFile>(f.readText()) }.getOrNull()
        if (s == null) {
            f.renameTo(File(f.parentFile, f.name + ".broken"))
            return
        }
        val title = s.title.ifBlank { nodeTitleOf(f.name) }
        // 新格式已存在就不覆盖：那一份是用户之后继续聊出来的，比旧的更全
        if (s.turns.isNotEmpty() && load(root, nodeId(title)) == null) {
            save(root, s.copy(id = nodeId(title), nodeTitle = title, title = title))
        }
        f.renameTo(File(f.parentFile, f.name + ".migrated"))
    }

    /**
     * 删一条会话。**连同它的同步冲突副本一起删**（S240）。
     *
     * 只删主文件的话，`<id>.sync-conflict-….json` 还躺在目录里，列表照样能看见它
     * （历史里那条没消失），打开时 `load` 找不到主文件、回退到列表里那份内存副本，
     * 自动保存再把主文件重建出来——删了又回来。删除就是删除：这个 id 的所有副本一起走。
     */
    fun delete(root: File, id: String): Boolean = runCatching {
        val d = dir(root)
        val main = file(root, id)
        // S268：delete 走 FsUtil（NIO 优先）。Windows 上 `File.delete()` 偶发 false，
        // 会出现「删了又回来」——正是这段注释在说的事，只是原因换了平台。
        var ok = FsUtil.deleteFile(main)
        d.listFiles { f ->
            f.isFile && f.name.startsWith("$id.sync-conflict-")
        }?.forEach { if (!FsUtil.deleteFile(it)) ok = false }
        ok
    }.getOrDefault(false)

    /** 改名（S125）。只改标题，正文一个字不动。 */
    fun rename(root: File, id: String, title: String): Boolean {
        val s = load(root, id) ?: return false
        return save(root, s.copy(title = title.trim().take(60)))
    }

    /**
     * 跨会话检索的文本（S125）：标题 + 每轮正文 + **工具结果摘要**。
     *
     * 把步骤结果拼进来是关键——用户往往只记得"那次它扫出了 0.71 的重复"，
     * 不记得会话标题叫什么。只搜标题等于没搜。
     */
    fun searchText(s: AgentSessionFile): String = buildString {
        append(s.title).append('\n')
        append(s.summary).append('\n')
        for (t in s.turns) {
            append(t.text).append('\n')
            for (st in t.steps) {
                append(st.name).append(' ').append(st.summary).append(' ')
                append(st.result.take(200)).append('\n')
            }
        }
    }

    /** 标题取首条用户消息（去换行、截断）。空会话给个默认名。 */
    fun titleOf(turns: List<AgentTurn>): String {
        val first = turns.firstOrNull { it.role == "user" && it.text.isNotBlank() }?.text ?: return "新会话"
        return first.replace('\n', ' ').trim().let { if (it.length > 24) it.take(24) + "…" else it }
    }

    /** 时间给人看：今天只显示时分，其它显示月日。 */
    fun humanTime(ms: Long): String {
        if (ms <= 0) return ""
        val now = Date()
        val f = if (SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(ms)) ==
            SimpleDateFormat("yyyyMMdd", Locale.US).format(now)
        ) {
            SimpleDateFormat("HH:mm", Locale.US)
        } else {
            SimpleDateFormat("MM-dd HH:mm", Locale.US)
        }
        return f.format(Date(ms))
    }
}

/**
 * 批量执行的取件口（S123）。
 *
 * 单独一个纯函数是为了让"什么时候停"能被单测锁住：批量循环每次重新读取当前状态，
 * 靠 [nextWaiting] 找下一条，处理完（或全失败）自然退出。要是这里把 FAILED 也当成
 * WAITING，就会对着同一条反复写盘——那种死循环在 UI 上表现为"卡住 + 文件被反复改"。
 */
object AgentBatch {
    fun nextWaiting(pendings: List<AgentPending>): Int =
        pendings.indexOfFirst { it.state == PendingState.WAITING }

    /**
     * 解冻计划卡（S124）：`PLANNED → WAITING`，其余状态原样。
     *
     * 纯函数是为了能测"解冻不会把已执行/已跳过的卡也复活"——
     * 那种 bug 会让用户点一次执行，之前删过的东西又冒出一张确认卡。
     */
    fun unfreeze(pendings: List<AgentPending>): List<AgentPending> =
        pendings.map {
            if (it.state == PendingState.PLANNED) it.copy(state = PendingState.WAITING) else it
        }

    fun countPlanned(pendings: List<AgentPending>): Int =
        pendings.count { it.state == PendingState.PLANNED }
}

/**
 * 上下文压缩（纯函数，可单测）。
 *
 * 策略：**保留最近 N 轮原文，更早的压成一段摘要**。
 * 摘要只覆盖到 `summarized`，下次只摘要"新增的旧内容"，不重复花钱。
 *
 * 为什么不是"全量重摘"：每轮重摘一次，成本随会话长度线性增长，
 * 而增量摘要是 O(新增)，且摘要越滚越短（模型天然会压缩）。
 */
object AgentCompact {

    /** 发送时带多少条原文。10 条足够让它接上"刚才说的那件事"。 */
    const val KEEP_RECENT = 10

    /** 触发阈值：轮数或总字数超了才压。短会话压了反而丢细节。 */
    const val TRIGGER_TURNS = 16
    const val TRIGGER_CHARS = 9_000

    /** 摘要时喂给模型的旧内容上限（字符），防止摘要请求本身超长。 */
    const val DIGEST_INPUT_MAX = 6_000

    fun needed(s: AgentSessionFile): Boolean {
        val chars = s.turns.sumOf { it.text.length + it.steps.sumOf { st -> st.result.length } }
        val enoughTurns = s.turns.size > TRIGGER_TURNS
        val enoughChars = chars > TRIGGER_CHARS
        if (!enoughTurns && !enoughChars) return false
        // 要有"新的旧内容"值得压：最近 KEEP_RECENT 条不动，其余若已被摘要覆盖就不重复压
        return s.turns.size - s.summarized > KEEP_RECENT + 2
    }

    /**
     * 一句话列出这一轮用户指过的对象（S139）。
     *
     * `AgentTurn.quotes` 以前只喂 UI 芯片，history 和摘要里全是裸的 `t.text`。
     * 于是长会话里「删除这个节点。」连着出现四次，模型看到的是四句没有对象的指令，
     * 只会越来越确信「用户一直没说是哪一个」。
     *
     * 只列身份，不搬原文：引用是「指过去」，把 240 字原文塞进每条历史会挤掉正文。
     */
    private fun quoteLine(t: AgentTurn): String {
        if (t.quotes.isEmpty()) return ""
        val names = t.quotes.joinToString("、") { q ->
            when (q.kind) {
                QuoteKind.NODE -> "节点《${q.node}》"
                QuoteKind.STMT -> "《${q.node}》里的 ${q.id}"
                QuoteKind.EDGE -> "《${q.node}》→《${q.to}》"
                QuoteKind.TURN -> "对话消息「${q.text.take(24)}」"
                else -> q.node
            }
        }
        return "（这一轮用户指着：$names）"
    }

    /** 待摘要的增量文本：已有摘要 + 未覆盖的旧轮次。 */
    fun toDigest(s: AgentSessionFile): String {
        val end = (s.turns.size - KEEP_RECENT).coerceAtLeast(0)
        val old = s.turns.subList(s.summarized.coerceIn(0, end), end)
        val sb = StringBuilder()
        if (s.summary.isNotBlank()) {
            sb.append("已摘要到现在的结论：\n").append(s.summary).append("\n\n")
        }
        sb.append("新的对话片段：\n")
        for (t in old) {
            val who = if (t.role == "user") "用户" else "Agent"
            if (t.text.isNotBlank()) sb.append(who).append("：").append(t.text).append('\n')
            val ql = quoteLine(t)
            if (ql.isNotBlank()) sb.append(ql).append('\n')
            // 步骤只留"做了什么"，不留结果全文——结果里常有大段节点内容，摘进去等于没压
            if (t.steps.isNotEmpty()) {
                sb.append("（工具：").append(t.steps.joinToString("、") { it.summary }).append("）\n")
            }
        }
        return if (sb.length <= DIGEST_INPUT_MAX) sb.toString()
        else sb.take(DIGEST_INPUT_MAX).toString() + "\n…（截断）"
    }

    /** 摘要落盘：覆盖到"最近 KEEP_RECENT 条之前"。 */
    fun applyDigest(s: AgentSessionFile, digest: String): AgentSessionFile = s.copy(
        summary = digest.trim(),
        summarized = (s.turns.size - KEEP_RECENT).coerceAtLeast(0),
    )

    /**
     * 拼出发给模型的 history。
     *
     * 摘要放在最前面、用 assistant 身份：它确实是"Agent 自己说过的话"，
     * 用 user 身份会让模型以为用户又强调了一遍，容易过度遵守。
     */
    fun historyFor(s: AgentSessionFile, limit: Int = KEEP_RECENT): List<ChatMsg> {
        val out = mutableListOf<ChatMsg>()
        if (s.summary.isNotBlank()) {
            out += ChatMsg("assistant", "（早前对话摘要）\n${s.summary}")
        }
        s.turns.takeLast(limit).forEach { t ->
            val who = if (t.role == "user") "user" else "assistant"
            // 空正文的轮次也要占位：完全跳过会让模型看不到"它做过一轮工具"
            // S139：引用对象跟着这一轮走，别让「删除这个节点。」变成没头没尾的一句
            val ql = quoteLine(t)
            val body = t.text.ifBlank { "（执行了工具，没有文字结论）" } +
                if (ql.isBlank()) "" else "\n" + ql
            out += ChatMsg(who, body)
        }
        return out
    }

    /** 摘要用的提示词。要求"只留约束、结论、未完成事项"，因为这三样丢了最贵。 */
    fun digestSystem(): String = """
你在压缩一段「知识图谱 Agent」的对话历史。只输出摘要正文，不要解释、不要标题。

必须保留：
1. 用户说过的**约束与偏好**（"别急着改""清单留子节点""先看再动"）；
2. 已经得出的**结论与裁决**（哪个节点有重复、哪组不能合、为什么）；
3. **未完成的事**（提了但没确认的改动、说好要复查的地方）；
4. 用户**指过的对象**（节点名 / 脚注 id）与那句指令的对应关系，别把「删这个节点」压成没有对象的裸句子。

可以丢：工具调用的细节数字、被推翻的中间判断、寒暄。
摘要控制在 300 字内，用「· 」分隔的几条，不要分段。
""".trim()
}
