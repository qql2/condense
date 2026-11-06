package com.qql2.condense.chat

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * 进程级协程作用域：**所有 AI 请求都挂在这上面**（S92）。
 *
 * ## 为什么不能用 `rememberCoroutineScope()`
 *
 * 它挂在 Compose 的 composition 子树上——**界面离开组合，Job 立刻取消**。
 * 而 AI 请求动辄十几秒到几分钟，用户在等的时候会去切页、切后台、锁屏：
 *
 * - 关掉抽屉 / 滑到别的 Tab → 抽屉子树 dispose → 请求被取消；
 * - 切后台被系统冻进程 → 协程、状态、请求一起消失。
 *
 * 结果就是用户回来看到「什么都没发生」，或者只拿到半截回复。命名那次更糟：
 * 请求被掐断在思考阶段，正文为空，而当时的 ChatApi 把「只有思考」当成功返回，
 * 于是文件名变成了「模型只返回了思考过程，没有正式回答」。
 *
 * ## 为什么不是 ViewModel / WorkManager
 *
 * - ViewModel 跟着 Activity 走，仍会随 Activity 销毁而清理；这些请求要跨界面存活；
 * - WorkManager 适合"可延后、可重试"的后台任务，而这里用户**正在等**结果，
 *   要立刻落盘、要能取消，WorkManager 的最小调度延迟与这套语义冲突
 *   （`ExtractRunner` 早就为此写过同样的取舍）。
 *
 * `SupervisorJob`：一次请求失败不许连累其它请求（命名失败不该把对话也带走）。
 * `Dispatchers.Main.immediate`：各处的 UI 状态（mutableStateOf）都在主线程改。
 */
object AiJobs {
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
}
