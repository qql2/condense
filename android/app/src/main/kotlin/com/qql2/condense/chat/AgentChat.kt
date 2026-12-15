package com.qql2.condense.chat

import androidx.compose.runtime.mutableStateOf
import com.qql2.condense.ui.ChatStreamHandle
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Agent 页那段「一炉对话」的状态，放在进程里而不是组合里（S207）。
 *
 * ## 为什么必须搬出来
 *
 * 这些状态原来是 `AgentScreen` 里的 `remember`。而 Agent 页住在 `HorizontalPager` 的
 * 一页里，`beyondViewportPageCount` 默认是 0——**切到别的 Tab，这一页就被回收**，
 * 所有 `remember` 归零。表面看只是「界面刷新了一下」，实际发生的是：
 *
 * 1. `busy` 被重置成 false，而 `AgentRunner.run()` 那条协程还活在 `AiJobs.scope` 里继续跑；
 * 2. 用户切回来时 `LaunchedEffect(libraryRoot)` 从磁盘读**最近一次保存的会话**，
 *    而进行中那一轮的回合要等跑完才会 `turns = turns + out.turn`——磁盘上没有它；
 * 3. 于是屏幕上只剩「上一轮」的内容，看起来就是「对话自己结束了」。
 *
 * 真机现象与代码路径完全对得上：切 Tab 回来，提示词还在、答案没了、输入框空了，
 * 而通知栏/日志里那一炉其实还在烧。
 *
 * ## 边界：只搬「会话本身」，不搬纯界面状态
 *
 * 进来的是 turns / busy / err / 流 / 会话 id 与标题 / 摘要 / 作用域节点；
 * 留在组合里的是「历史面板开没开」「按住哪条消息」这类**关掉就该恢复默认**的东西。
 * 搬多了会让「点开历史」这种动作在切页后还粘着，反而更怪。
 */
object AgentChat {

    /**
     * 这份状态绑在哪个库根上。
     *
     * 换库必须清：会话文件跟着库走，把 A 库的对话带进 B 库，等于让用户在错误的
     * 上下文里接着说话。空 = 还没绑定过。
     */
    var root: String = ""
        private set

    val turns = mutableStateOf(listOf<AgentTurn>())
    val draft = mutableStateOf("")
    val busy = mutableStateOf(false)
    val err = mutableStateOf<String?>(null)

    /**
     * 刚跑完的那一步（S238）。批量补别名一次要跑好几分钟、好几批，而流式面板只显示
     * 「思考 N 字」——用户分不出它是补到第 3 批还是卡住了。这里放最近一条工具结果摘要。
     */
    val liveStep = mutableStateOf<String?>(null)

    /**
     * 这一轮已经确定的 Skill（S251）：引用里带的 + 已经跑过工具反推出来的。
     *
     * 和 [liveStep] 一样只描述「正在跑的那一炉」，轮末清空；要留到历史里的是
     * `AgentTurn.skills`。界面拿它显示 ChatGPT 那种「正在调用 Skill · 目标管理」。
     */
    val liveSkills = mutableStateOf(listOf<String>())

    /**
     * 这一轮的实时流。**不再用 `rememberChatStream()`**：那个包装在 `onDispose`
     * 里 `reset()`，切页回来正好把还在写字的流清空——与「对话没结束却被清屏」同一个病灶。
     *
     * 懒初始化：`ChatStreamHandle` 的构造要 `Looper.getMainLooper()`，JVM 单测里
     * 一碰就炸。真正用到流的地方（界面、跑任务）一定在主线程上，懒到那一刻正好。
     */
    private val streamRef = lazy { ChatStreamHandle() }
    val stream: ChatStreamHandle get() = streamRef.value

    val sessionId = mutableStateOf("")
    val createdAt = mutableStateOf(0L)
    val sessionTitle = mutableStateOf("")
    val summarized = mutableStateOf(0)
    val summary = mutableStateOf("")
    val scopeNode = mutableStateOf<String?>(null)

    /**
     * 删掉**当前**会话之后，界面该落到哪（S240）。
     *
     * 必须换成一个**新的空会话 id**，不能把 `sessionId` 清成空串：
     * 清空之后 `hasSession=false`，切页回来 `shouldLoadFromDisk` 会把它判成冷启动，
     * 从磁盘把「最近一个会话」读回来——用户看到的就是刚删掉的东西又出现在屏幕上。
     * 真机 2026-12-14 20:5x：删掉当前那条 → 切去脑图 → 切回 Agent，
     * 自动打开了 `20261116-230731-017` 那条旧会话（不是同一条，但屏幕同样被旧对话占满）。
     *
     * 新 id 让 `hasSession=true`，早退不读盘；turns 为空，自动保存也不会写文件。
     */
    fun clearCurrentSession(newId: String, now: Long = System.currentTimeMillis()) {
        sessionId.value = newId
        createdAt.value = now
        sessionTitle.value = ""
        summarized.value = 0
        summary.value = ""
        scopeNode.value = null
        turns.value = emptyList()
        err.value = null
        liveStep.value = null
        liveSkills.value = emptyList()
    }

    /** 换库 / 用户明确要「回到没有会话」时清干净。 */
    fun reset() {
        // 还有一炉在跑就先叫停：它的结果属于旧库（新对话/换库之后没有它的位置），
        // 跑完再往这儿写就是把 A 库的回答记进 B 库。
        runCatching { stop() }
        turns.value = emptyList()
        draft.value = ""
        busy.value = false
        err.value = null
        liveStep.value = null
        liveSkills.value = emptyList()
        if (streamRef.isInitialized()) stream.reset()
        sessionId.value = ""
        createdAt.value = 0L
        sessionTitle.value = ""
        summarized.value = 0
        summary.value = ""
        scopeNode.value = null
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
        return true
    }

    /**
     * 切页回来（或冷启动）时，要不要去磁盘读「最近一个会话」。
     *
     * 抽成纯函数**是为了能测**：这段判断原来埋在 `AgentScreen` 的 `LaunchedEffect` 里，
     * 而 JVM 单测碰不到组合——于是「修了这个 bug」永远没有测试能证明，只能靠嘴说。
     * 挪到这里之后，三条分支都能被断言。
     *
     * 两条不许读盘的理由：
     * - `running`：这一轮还在跑，磁盘上没有它，读回来等于把它从屏幕上抹掉；
     * - `hasSession`：内存里已经有会话（含用户刚点的空「新对话」），内存比磁盘新。
     *
     * 反过来，冷启动（两条都不成立）才必须读——那是唯一想让磁盘覆盖内存的场景。
     */
    fun shouldLoadFromDisk(hasSession: Boolean, running: Boolean): Boolean = !hasSession && !running

    /**
     * 用户点了「停止」（S212）：断掉正在等的那条连接，循环不再买下一轮。
     *
     * 为什么入口放在这里而不是界面里：真正能停的只有 `ChatApi` 那个实例，
     * 而它登记在 [AgentRunner] 上。界面只该知道「叫停这一页的这一炉」。
     *
     * @return false = 这一页其实没在跑（按钮本不该被点到）
     */
    fun stop(): Boolean = AgentRunner.stop(OWNER)

    /** 这一页在 [AgentRunner] 里的归属名。停止按它认人，不误杀节点对话那一路。 */
    const val OWNER: String = "Agent"

    /** 把当前状态打包成可落盘的会话。字段与 `AgentScreen.snapshot()` 逐字一致。 */
    fun snapshot(): AgentSessionFile = AgentSessionFile(
        id = sessionId.value,
        title = sessionTitle.value.ifBlank { AgentSessionStore.titleOf(turns.value) },
        createdAt = if (createdAt.value > 0) createdAt.value else System.currentTimeMillis(),
        updatedAt = System.currentTimeMillis(),
        summarized = summarized.value,
        summary = summary.value,
        turns = turns.value,
        nodeTitle = scopeNode.value.orEmpty(),
    )

    /**
     * 立刻落盘一次。
     *
     * 存在的理由：界面里的防抖保存挂在 `LaunchedEffect` 上，人不在这一页时它是停的。
     * 一炉跑完那一刻不写，用户回来之前杀掉 App，这一轮就白跑了。所以跑完在协程里
     * 直接写一次，不等界面回来。
     */
    suspend fun persist(libraryRoot: File): Boolean {
        val s = snapshot()
        if (s.id.isEmpty() || s.turns.isEmpty()) return false
        return withContext(Dispatchers.IO) { AgentSessionStore.save(libraryRoot, s) }
    }

    /** [persist] 的后台版：调用方不关心结果。 */
    fun persistLater(libraryRoot: File) {
        val s = snapshot()
        if (s.id.isEmpty() || s.turns.isEmpty()) return
        AiJobs.scope.launch { withContext(Dispatchers.IO) { AgentSessionStore.save(libraryRoot, s) } }
    }
}
