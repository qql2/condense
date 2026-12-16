package com.qql2.condense.chat

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import com.qql2.condense.ui.ChatStreamHandle
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 一段 Agent 会话在进程里的全部状态（S256 多开）。
 *
 * ## 为什么从「一个全局状态」拆成「每会话一份」
 *
 * 原来 [AgentChat] 是单例：turns / busy / stream / sessionId 全是全局的。
 * 那个形状下「多开」是不可能的——开第二个会话等于把第一个的屏幕状态清掉，
 * 而它还挂在 [AgentRunner] 的那一条运行上（停止键也会打到别人身上）。
 *
 * 现在的边界：
 * - **每段会话一个 runtime**：回合、输入框、忙/错、流、标题、摘要、作用域都在里面；
 * - **[AgentRunner] 的归属名跟着会话走**（[owner]）：停止只停这一段，
 *   两段同时跑时各自的 socket 互不影响；
 * - **界面只观察 active 那一段**，但后台跑完的回合写回**它自己的 runtime**，
 *   切回来才看得到——这是「不丢消息」的关键（见 AgentScreen.run 的 rt 绑定）。
 */
class AgentChatRuntime(id: String, val createdAt: Long) {

    /**
     * 会话 id。**可改**：界面先写回合、后补 id 的顺序真实存在（冷启动恢复、
     * 以及测试里「先放内容再命名」），这时活跃 runtime 只是一个「还没命名」的空壳，
     * 给它命名必须**就地改名**而不是另开一段——否则刚才写进去的回合会凭空消失。
     */
    var id: String = id
        internal set

    val turns = mutableStateOf(listOf<AgentTurn>())
    val draft = mutableStateOf("")
    val busy = mutableStateOf(false)
    val err = mutableStateOf<String?>(null)

    /** 刚跑完的那一步（S238）。批量任务里这是「补到第几批」的唯一进度线索。 */
    val liveStep = mutableStateOf<String?>(null)
    val liveSkills = mutableStateOf(listOf<String>())

    /** 懒初始化：构造要 Looper，JVM 单测里一碰就炸。 */
    private val streamRef = lazy { ChatStreamHandle() }
    val stream: ChatStreamHandle get() = streamRef.value

    /** 换库/新会话时清掉实时流（含还没初始化的情况）。 */
    fun resetStream() {
        if (streamRef.isInitialized()) streamRef.value.reset()
    }

    val createdAtState = mutableStateOf(createdAt)
    val sessionTitle = mutableStateOf("")
    val summarized = mutableStateOf(0)
    val summary = mutableStateOf("")
    val scopeNode = mutableStateOf<String?>(null)

    /** 这炉在 [AgentRunner] 里的归属名。**每个会话唯一**，并行时才不会互相误杀。 */
    val owner: String get() = "${AgentChat.OWNER}:$id"

    /** 这一段的「名字」：用户改过的标题 > 首句 > 空会话。 */
    val label: String
        get() = sessionTitle.value.ifBlank {
            if (turns.value.isEmpty()) "新会话" else AgentSessionStore.titleOf(turns.value)
        }

    fun snapshot(): AgentSessionFile = AgentSessionFile(
        id = id,
        title = sessionTitle.value.ifBlank { AgentSessionStore.titleOf(turns.value) },
        createdAt = createdAtState.value.takeIf { it > 0 } ?: System.currentTimeMillis(),
        updatedAt = System.currentTimeMillis(),
        summarized = summarized.value,
        summary = summary.value,
        turns = turns.value,
        nodeTitle = scopeNode.value.orEmpty(),
    )
}

/**
 * Agent 页那段「一炉对话」的状态，放在进程里而不是组合里（S207）。
 *
 * 状态为什么必须搬出组合（切页被回收、协程还在跑的旧病灶）见各字段注释；
 * S256 起它由**多段** [AgentChatRuntime] 组成，[activeId] 决定界面在看哪一段。
 *
 * ## 并发纪律
 *
 * 全部读写都发生在主线程（Compose、`AiJobs.scope` 默认 Main）。**不要再加锁**：
 * 加锁反而会把「组合里读状态」和「协程写状态」变成可能死锁的两条路径。
 * 只有 [persist] 的磁盘 IO 会切到 IO 线程，且它只读快照。
 */
object AgentChat {

    /** 这一页在 [AgentRunner] 里的归属名前缀。停止按 `前缀:会话id` 认人。 */
    const val OWNER: String = "Agent"

    /** 这份状态绑在哪个库根上。换库必须清：会话文件跟着库走。 */
    var root: String = ""
        private set

    /** 会话 id → 运行时。按打开顺序保存（界面上的并排列也用它）。 */
    private val runtimes = LinkedHashMap<String, AgentChatRuntime>()

    /** 当前显示哪一段（空 = 还没开过会话）。 */
    val activeId = mutableStateOf("")

    /** 会话表 / 当前会话变了 → 自增，让观察者重组。 */
    val revision = mutableStateOf(0)

    val active: AgentChatRuntime
        get() {
            val id = activeId.value
            if (id.isEmpty()) {
                // 「还没命名的这一段」：不写 activeId（那是会话表的事），
                // 等界面把 sessionId 写进来时再就地改名（见 [SessionIdState]）。
                return runtime("")
            }
            return runtimes[id] ?: runtime(id)
        }

    fun runtime(id: String): AgentChatRuntime = runtimes.getOrPut(id) {
        AgentChatRuntime(id, System.currentTimeMillis())
    }

    /** 会话表（订阅 [revision] 才能在同一进程里看到新增）。空 id 的「未命名段」不列。 */
    fun all(): List<AgentChatRuntime> = runtimes.values.filter { it.id.isNotEmpty() }

    /** 切到某一段。不存在就先建一个空壳（历史面板点进来时用）。 */
    fun activate(id: String) {
        if (id.isEmpty()) return
        runtime(id)
        if (activeId.value != id) {
            activeId.value = id
            revision.value++
        }
    }

    /** 开一段新的空会话并切过去。 */
    fun newSession(id: String = AgentSessionStore.newId()): AgentChatRuntime {
        val rt = runtime(id)
        activeId.value = id
        revision.value++
        return rt
    }

    /** 删掉一段（如果删的是当前会话，调用方先用 [clearCurrentSession] 落到新 id）。 */
    fun forget(id: String) {
        runtimes.remove(id)
        revision.value++
    }

    // ── 界面用的委托（都指向 active 那一段）──

    val turns: MutableState<List<AgentTurn>> get() = active.turns
    val draft: MutableState<String> get() = active.draft
    val busy: MutableState<Boolean> get() = active.busy
    val err: MutableState<String?> get() = active.err
    val liveStep: MutableState<String?> get() = active.liveStep
    val liveSkills: MutableState<List<String>> get() = active.liveSkills
    val stream: ChatStreamHandle get() = active.stream
    val createdAt: MutableState<Long> get() = active.createdAtState
    val sessionTitle: MutableState<String> get() = active.sessionTitle
    val summarized: MutableState<Int> get() = active.summarized
    val summary: MutableState<String> get() = active.summary
    val scopeNode: MutableState<String?> get() = active.scopeNode

    /**
     * 当前会话 id（可读可写）。
     *
     * 写它 = 切到那段会话（不存在就新建）。AgentScreen 里 `if (sessionId.isEmpty())`
     * 这句还会走到——空串写进来是 no-op，随后由调用方 [newSession] 兜住。
     */
    val sessionId: MutableState<String> = SessionIdState()

    private class SessionIdState : MutableState<String> {
        override var value: String
            get() = activeId.value
            set(v) {
                if (v == activeId.value) return
                // 空 id = 「还没落盘的那一段」。给它命名时就地改名，保住已经写进去的回合。
                if (activeId.value.isEmpty() && v.isNotEmpty()) {
                    val rt = runtimes.remove("") ?: AgentChatRuntime(v, System.currentTimeMillis())
                    rt.id = v
                    runtimes[v] = rt
                    activeId.value = v
                    revision.value++
                    return
                }
                if (v.isNotEmpty()) activate(v)
            }

        override fun component1(): String = value
        override fun component2(): (String) -> Unit = { value = it }
    }

    /**
     * 删掉**当前**会话之后，界面该落到哪（S240）。
     *
     * 必须换成一个**新的空会话 id**，不能把 `sessionId` 清成空串：
     * 清空之后 `hasSession=false`，切页回来 `shouldLoadFromDisk` 会把它判成冷启动，
     * 从磁盘把「最近一个会话」读回来——用户看到的就是刚删掉的东西又出现在屏幕上。
     */
    fun clearCurrentSession(newId: String, now: Long = System.currentTimeMillis()) {
        val old = activeId.value
        val rt = newSession(newId)
        rt.createdAtState.value = now
        rt.sessionTitle.value = ""
        rt.summarized.value = 0
        rt.summary.value = ""
        rt.scopeNode.value = null
        rt.turns.value = emptyList()
        rt.err.value = null
        rt.liveStep.value = null
        rt.liveSkills.value = emptyList()
        if (old.isNotEmpty() && old != newId) runtimes.remove(old)
    }

    /** 换库 / 用户明确要「回到没有会话」时清干净。 */
    fun reset() {
        // 还有在跑的会话就先全部叫停：它们的结果属于旧库。
        runCatching { AgentRunner.stopPrefix(OWNER) }
        runtimes.values.forEach { it.resetStream() }
        runtimes.clear()
        activeId.value = ""
        revision.value++
        root = ""
    }

    /**
     * 绑定到某个库根。已经绑对了就什么都不做——切页回来不该把正在跑的会话清掉。
     *
     * @return true = 这次发生了一次换库（调用方据此决定要不要去磁盘读会话）
     */
    fun bind(path: String): Boolean {
        if (root == path) return false
        reset()
        root = path
        // 不在这里建会话：空 id 让 `shouldLoadFromDisk` 成立，界面才会去磁盘恢复
        // 「上一次那段」。建了空会话反而会把它判成「内存里已经有了」，恢复被跳过。
        return true
    }

    /**
     * 切页回来（或冷启动）时，要不要去磁盘读「最近一个会话」。
     *
     * 两条不许读盘的理由：
     * - `running`：这一轮还在跑，磁盘上没有它，读回来等于把它从屏幕上抹掉；
     * - `hasSession`：内存里已经有会话，内存比磁盘新。
     */
    fun shouldLoadFromDisk(hasSession: Boolean, running: Boolean): Boolean = !hasSession && !running

    /**
     * 用户点了「停止」：只断**当前这一段**的连接。
     *
     * 兜底按前缀停：老会话（或测试里直接传 "Agent" 的那一路）归属名可能就是前缀本身。
     *
     * @return false = 这一段其实没在跑
     */
    fun stop(): Boolean =
        AgentRunner.stop(active.owner) || AgentRunner.stopPrefix(OWNER) > 0

    /** 把一段会话打包成可落盘的会话。默认当前那一段。 */
    fun snapshot(rt: AgentChatRuntime = active): AgentSessionFile = rt.snapshot()

    /**
     * 立刻落盘一次（指定会话）。
     *
     * 存在的理由：界面里的防抖保存挂在 `LaunchedEffect` 上，人不在这一页时它是停的。
     * 一炉跑完那一刻不写，用户回来之前杀掉 App，这一轮就白跑了。
     */
    suspend fun persist(libraryRoot: File, rt: AgentChatRuntime = active): Boolean {
        val s = rt.snapshot()
        if (s.id.isEmpty() || s.turns.isEmpty()) return false
        return withContext(Dispatchers.IO) { AgentSessionStore.save(libraryRoot, s) }
    }

    /** [persist] 的后台版：调用方不关心结果。 */
    fun persistLater(libraryRoot: File, rt: AgentChatRuntime = active) {
        val s = rt.snapshot()
        if (s.id.isEmpty() || s.turns.isEmpty()) return
        AiJobs.scope.launch { withContext(Dispatchers.IO) { AgentSessionStore.save(libraryRoot, s) } }
    }
}
