package com.qql2.condense

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.qql2.condense.chat.AgentChat
import com.qql2.condense.chat.AgentRunner

/**
 * Agent 并行面板（S256）：通知栏里的一张常驻卡片。
 *
 * ## 为什么需要它
 *
 * 会话多开之后，用户最常问的三个问题在界面上都不成立——他在别的 App 里。：
 * 「现在一共几个 AI 在跑」「哪一个停了/挂了」「它是不是还活着」。
 * 通知栏是唯一不用切回来就能回答这些的地方。
 *
 * ## 数据从哪来（心跳必须符合事实）
 *
 * 全部来自 [AgentRunner.states]：
 * - 活跃 = 登记表里真的还有一条运行（socket 还在）；
 * - 心跳 = 那一条最后一次**真的收到东西**的时刻（流式片段/工具步骤/请求返回），
 *   不是这个服务自己的定时器——所以「心跳 92s 前」是真的 92 秒没产出；
 * - 停止/出错 = 那条运行以什么状态结束的（用户按停止 / 异常）。
 *
 * 服务每 10 秒刷一次；最后一炉结束时贴一条可滑走的结果通知再退出前台，
 * 而不是让「正在跑」的卡片一直挂在那儿（那正是 S140 修过的旧病灶）。
 */
class AgentPanelService : Service() {

    companion object {
        private const val CHANNEL_ID = "agent_parallel_v1"
        private const val NOTIF_ID = 2101
        private const val RESULT_NOTIF_ID = 2102
        private const val REFRESH_MS = 5_000L

        fun start(ctx: Context) {
            runCatching {
                ContextCompat.startForegroundService(
                    ctx,
                    Intent(ctx, AgentPanelService::class.java),
                )
            }
        }

        fun stop(ctx: Context) {
            runCatching { ctx.stopService(Intent(ctx, AgentPanelService::class.java)) }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var lastRefresh = 0L

    private val loop = object : Runnable {
        override fun run() {
            // **一次快照走完**：原来「先看 runningCount 再 build」中间隔着几十毫秒，
            // 最后一炉正好在这期间结束时，会贴出一条「正在跑」却写着「都结束了」的通知。
            val states = AgentRunner.states()
            val running = states.count { it.state == "running" }
            if (running == 0) {
                postResult(states)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return
            }
            lastRefresh = System.currentTimeMillis()
            notify(NOTIF_ID, build(states, ongoing = true))
            main.postDelayed(this, REFRESH_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 服务是被「即将开跑」叫起来的，登记表里那条运行还在路上——此时贴
        // 「都结束了」是假话。写「启动中」，5 秒后的第一跳就会换成真实状态。
        val states = AgentRunner.states()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                NOTIF_ID,
                build(states, ongoing = true, starting = states.none { it.state == "running" }),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIF_ID, build(states, ongoing = true, starting = states.none { it.state == "running" }))
        }
        main.removeCallbacks(loop)
        main.postDelayed(loop, REFRESH_MS)
        return START_STICKY
    }

    override fun onDestroy() {
        main.removeCallbacks(loop)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val ch = NotificationChannel(
            CHANNEL_ID,
            "AI 并行面板",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Agent 多会话并行时的状态（活跃 / 停止 / 出错）"
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    /** 一行一段：名字 + 事实状态（含心跳年龄）。 */
    private fun lines(states: List<AgentRunner.RunRecord>, now: Long): List<String> {
        val labels = AgentChat.all().associate { it.id to it.label }
        return states.take(6).map { r ->
            val name = labels[r.session] ?: r.session.takeLast(6)
            val age = (now - r.lastEventAt).coerceAtLeast(0) / 1000
            val what = when (r.state) {
                "running" -> if (age >= 90) "活跃 · 心跳停 ${age}s" else "活跃 · 心跳 ${age}s 前"
                "stopped" -> "已停止"
                "error" -> "出错"
                else -> "已完成"
            }
            "· $name：$what"
        }
    }

    private fun build(
        states: List<AgentRunner.RunRecord>,
        ongoing: Boolean,
        starting: Boolean = false,
    ): Notification {
        val now = System.currentTimeMillis()
        val live = states.filter { it.state == "running" }
        val stopped = states.count { it.state == "stopped" }
        val errors = states.count { it.state == "error" }
        val title = when {
            starting -> "AI 并行面板 · 启动中…"
            live.isNotEmpty() ->
                "AI 并行面板 · ${live.size} 个在跑" +
                    (if (stopped + errors > 0) "（另有 $stopped 停止 / $errors 出错）" else "")
            else -> "AI 并行面板 · 都结束了（$stopped 停止 / $errors 出错）"
        }
        val body = lines(states, now).joinToString("\n")
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(title)
            .setContentText(body.lineSequence().firstOrNull().orEmpty())
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(open)
            .setOngoing(ongoing)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()
    }

    private fun notify(id: Int, n: Notification) {
        runCatching { getSystemService(NotificationManager::class.java)?.notify(id, n) }
    }

    /** 最后一炉结束：贴一条结果（可滑走），再说「跑完了」。 */
    private fun postResult(states: List<AgentRunner.RunRecord>) {
        if (states.isEmpty()) return
        val errors = states.count { it.state == "error" }
        val stopped = states.count { it.state == "stopped" }
        val n = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("AI 都跑完了")
            .setContentText("$stopped 停止 · $errors 出错 · 共 ${states.size} 段")
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    (listOf("$stopped 停止 · $errors 出错 · 共 ${states.size} 段") +
                        lines(states, System.currentTimeMillis())).joinToString("\n"),
                ),
            )
            .setOngoing(false)
            .setAutoCancel(true)
            .build()
        notify(RESULT_NOTIF_ID, n)
    }
}
