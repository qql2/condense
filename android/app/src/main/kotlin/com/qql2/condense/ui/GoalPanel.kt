package com.qql2.condense.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 目标面板的**跨页面打开请求**（S200）。
 *
 * ## 为什么要有这一层
 *
 * 面板原来只有一个 `Boolean`：三个入口（脑图 / 知识库 / 复习）各自 `remember` 一个
 * `showGoals`，谁都只能「开/关」，说不出「开到哪一档、预填什么、要不要直接跑」。
 * 结果 Agent 答完「还差 1 个候选，去面板里挑」之后，**它那一侧的闭环就断了**：
 * 用户得自己切页、找入口、展开折叠区、再点一次「补齐」——一句话的建议换来四次点击。
 *
 * 现在改成「谁想让面板开，就往这里放一个请求」：
 * - 请求挂在**进程级**单例上而不是某个页面的 state 上——Agent 步骤条和面板不在
 *   同一棵子树里（面板挂在 Activity 根部，步骤条在对话流里），页面内 state 传不过去。
 * - [Request.seq] 每次打开都加一：Compose 的 `LaunchedEffect` 认的是 key，
 *   同一份参数点第二次也得能再跑一次（自动开跑那条路尤其需要）。
 * - 只做「请求」不做「结果」：关不关、跑不跑得成由 [GoalsSheet] 自己决定，
 *   这里保持成一个哑管道，不引入第二份状态机。
 */
object GoalPanel {

    /**
     * @param maintain true = 补齐已有目标；false = 起草新目标
     * @param prefill 输入框预填的话（可以空：维护模式不需要用户说明）
     * @param autoStart 打开就**直接开跑**。只在用户主动点「补齐目标」时给 true——
     *                  这是「一键」的全部含义；其他地方开面板不该白花一次模型调用。
     * @param seq 每次 [open] 自增，用作 Composable 的 key
     */
    data class Request(
        val maintain: Boolean = true,
        val prefill: String = "",
        val autoStart: Boolean = false,
        val seq: Int = 0,
    )

    var request by mutableStateOf<Request?>(null)
        private set

    private var seq = 0

    fun open(
        maintain: Boolean = true,
        prefill: String = "",
        autoStart: Boolean = false,
    ) {
        seq += 1
        request = Request(maintain = maintain, prefill = prefill, autoStart = autoStart, seq = seq)
    }

    fun close() {
        request = null
    }
}
