package com.qql2.condense.ui

import androidx.compose.runtime.mutableStateOf
import com.qql2.condense.chat.ChatApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob

/**
 * 提取任务的**进程级**持有者（S59）。
 *
 * ## 为什么不能用 rememberCoroutineScope()
 *
 * 提取原来整个跑在 `MaterialsCard` 里，scope 是 `rememberCoroutineScope()`。
 * 用户切到别的 tab，`HorizontalPager` 把那页从组合里摘掉，**Composable 的 scope
 * 跟着取消** —— 提取就这么没了。
 *
 * S57 的前台服务保住了**进程**，但保不住**协程**：进程还在、通知还挂着，
 * Job 却已经被 cancel。
 *
 * 实测（模拟器，插桩的 15 秒假任务，不花 API 钱）：一次切 tab 就打出两次
 * `fake job START` —— 第一次跑到第 14 个 tick 被掐断，切回来重建后又从 0 开始。
 * 用户看到的就是「切几下再回来，提取过程没了」。
 *
 * ## 状态为什么也放这里
 *
 * 光把 scope 挪出来不够：`extract` / `busy` 原来是 `remember`，切回来就是 null / false
 * —— 任务在后台跑，面板却是空的。**状态和 scope 必须同生命周期**，否则就是
 * 「跑着但看不见」，比直接停掉更让人困惑。
 *
 * ## 为什么不改成 WorkManager
 *
 * 与 ExtractService 同一个理由：提取要实时阶段面板、要能中途停、结果要立刻落盘
 * 并刷新界面。这些都不是「可以晚点再做」的语义。
 */
object ExtractRunner {
    /**
     * 进程级 scope。**Main.immediate**：UI 状态的赋值要落在主线程，
     * 否则 Compose 的快照写入会抛「not in a mutable snapshot」。
     *
     * `by lazy`（S257）：原来这里是热初始化，类一加载就去碰 `Dispatchers.Main`，
     * 于是纯 JVM 单测（ExtractReportTest 只读 [runState] / 调 [stop]）一碰这个 object
     * 就 `ExceptionInInitializerError`——因为 JVM 里没有 Looper，Main 调度器起不来。
     * 改成惰性后：真机首次真正要跑任务时才建 scope，行为不变；单测不再被无关的
     * 调度器初始化拖死。
     */
    val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }

    val busyState = mutableStateOf(false)
    val runState = mutableStateOf<ExtractRun?>(null)
    val showState = mutableStateOf(false)
    /**
     * S169：用户从通知栏点回来。冷启动时 onCreate 拿到 intent，热启动时 onNewIntent
     * 拿到同一个 extra，都在这里立标志；真正续跑由数据页的 LaunchedEffect 消费。
     * 不用直接调 runExtract——它是 Composable 里的局部函数，Activity 够不着。
     */
    val resumeRequested = mutableStateOf(false)
    val jobState = mutableStateOf<Job?>(null)
    val apiState = mutableStateOf<ChatApi?>(null)

    /**
     * S140 QA：通知标题的进程级状态。
     *
     * 为什么不放 `runExtract` 的局部变量：面板上的「停止」按钮在 Composable 里，
     * 它也要能改标题；而流式回调每 5 秒还会推一次通知，用局部默认值会把
     * 「正在停止 / 提取出现问题」覆盖回「正在提取」。放这里，一处改、处处生效。
     */
    @Volatile
    var notifTitle: String = "正在提取"

    /**
     * S140 QA：用户点了「停止」。
     *
     * 用显式标志而不是 `job.cancel()`：取消 Job 会在当前篇的 suspend 点抛
     * CancellationException，把已经收完的回复丢掉、落盘也跳过——真机实测
     * 面板写着「完整收尾」而节点为 0。标志只拦「下一篇」，当前篇照常跑完。
     */
    @Volatile
    var stopRequested: Boolean = false

    /**
     * 切库等外部硬中断（S151 代码审查）。
     *
     * 为什么不放 `runState.aborted` 一处：stop() 先 cancel Job、再写 runState，
     * 而 catch(CancellationException) 也在写 runState（写 cancelled=true）。
     * 两边都是「读旧快照 → copy → 写回」，交错时会互相覆盖，终态就可能丢掉 cancelled。
     * 把「被硬中断过」放独立原子标志：终态判定读它，不受 runState 写顺序影响。
     */
    @Volatile
    var abortRequested: Boolean = false

    /**
     * App 现在在不在前台（S164）。由 MainActivity 的 onStart/onStop 维护。
     *
     * 提取用它决定「这一轮失败了要不要马上再发」：后台重发必被系统再掐一次，
     * 只是把同一次失败买第二遍。默认 true 是安全的——真前台时会话本来就在跑。
     */
    @Volatile
    var appInForeground: Boolean = true

    /**
     * 停：**先断连接，再取消 Job**。
     *
     * Job 取消只能把协程标成 cancelled，中断不了阻塞中的 socket read（S53 的教训：
     * 那次「点了停止但连接还在跑」）。先 cancel 掉 api，read 会立刻抛异常退出。
     *
     * 取消原因用 [ChatApi.CancelReason.ABORT] 而不是 USER：这是**切库等外部硬中断**，
     * 不是用户点停止。区别在断点的去留——切库时旧断点不能带过去（那一炉读的是
     * 旧库的料），用户点停止则要留着（下次接着来）。见 DataScreen 的 abortRequested 分支。
     */
    fun stop() {
        abortRequested = true // 先立标志，再动 Job：终态判定不依赖 runState 的写顺序。
        apiState.value?.cancel(ChatApi.CancelReason.ABORT)
        jobState.value?.cancel()
        // S142：切库等外部中断会立刻断开当前请求，本篇不落盘；
        // 用户点「停止」则会让当前篇收完。两者都在面板上显示 cancelled，
        // 必须用 aborted 区分，否则「完整收尾」在切库时是假话。
        runState.value?.let { runState.value = it.copy(aborted = true) }
    }

    /** 有没有一炉还在跑。 */
    fun running(): Boolean = jobState.value?.isActive == true
}
