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
     */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val busyState = mutableStateOf(false)
    val runState = mutableStateOf<ExtractRun?>(null)
    val showState = mutableStateOf(false)
    val jobState = mutableStateOf<Job?>(null)
    val apiState = mutableStateOf<ChatApi?>(null)

    /**
     * 停：**先断连接，再取消 Job**。
     *
     * Job 取消只能把协程标成 cancelled，中断不了阻塞中的 socket read（S53 的教训：
     * 那次「点了停止但连接还在跑」）。先 cancel 掉 api，read 会立刻抛异常退出。
     */
    fun stop() {
        apiState.value?.cancel()
        jobState.value?.cancel()
    }

    /** 有没有一炉还在跑。 */
    fun running(): Boolean = jobState.value?.isActive == true
}
