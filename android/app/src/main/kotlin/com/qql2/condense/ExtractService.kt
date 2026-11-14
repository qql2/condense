package com.qql2.condense

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * 提取期间的前台服务（S57）。
 *
 * ## 为什么必须有它
 *
 * 提取一篇要 2~4 分钟，用户自然会切走。S56 在 Realme 上做了 4/4 复现：
 * 点完提取只要按 HOME 或锁屏（哪怕只有 30 秒），切回前台的**同一秒**就会抛
 * `SocketException: Software caused connection abort`；而前台不动时同样请求
 * 199 秒 HTTP 200 成功。唯一变量是「进程是否还处于前台优先级」——
 * 后台时系统把这条 TCP 连接挂起/回收，用户回来时连接已经死了。
 *
 * 前台服务 + 常驻通知（网盘上传那一套）是 Android 里唯一能正当地
 * 让长任务在后台继续持有网络与 CPU 的方式。`keepScreenOn` 只在 Activity
 * 可见时有效，救不了切走；硬超时只是兜底，不保活。
 *
 * ## 接口刻意做成对象方法
 *
 * UI 层只需要 start / update / finish 三件事，不需要绑定 Service、不需要
 * 传 Binder、也不需要在 Activity 重建时重新连一次。通知内容由
 * [update] 按状态变化推过来，Service 本身不认识 ExtractRun。
 *
 * ## S140：通知有终态
 *
 * 旧版标题永远写死「正在提取」、`setOngoing(true)`，且失败分支既不推也不收尾，
 * 于是报错后通知栏仍显示「正在提取 · 等模型」，直到整批跑完才突然消失。
 * 现在进行中推送由**任务循环**（不是 Composable 的 LaunchedEffect）负责，
 * 结束统一走 [finish]：换成一条能滑走、能点开的结果通知，再停服务放锁。
 *
 * ## 不用 WorkManager
 *
 * 提取有实时阶段面板、可取消、结果要立刻落盘并刷新界面；WorkManager
 * 适合「可以晚点再做」的任务，套在这里只会多一层状态同步。
 */
class ExtractService : Service() {

    companion object {
        private const val CHANNEL_ID = "extract_progress"
        private const val NOTIF_ID = 2001
        private const val EXTRA_TEXT = "text"
        private const val EXTRA_TITLE = "title"

        /** 点开通知时把提取面板展开：结果通知里写了「点开看过程」，得说到做到。 */
        const val EXTRA_OPEN_EXTRACT = "open_extract"

        /** 只在同进程内判断「现在有没有一炉在跑」，用不上跨进程同步。 */
        @Volatile
        private var running = false

        /**
         * S140：终态通知要留在通知栏。服务 onDestroy 时就不能用
         * `STOP_FOREGROUND_REMOVE`（那会把刚贴的结果一起删掉），得用 DETACH。
         */
        @Volatile
        private var keepResult = false

        /** 终态文案：给「finish 先于 onStartCommand」的竞态兑底用。 */
        @Volatile
        private var finalTitle: String? = null
        @Volatile
        private var finalText: String? = null

        fun start(ctx: Context, text: String, title: String = "正在提取") {
            ensureChannel(ctx)
            running = true
            keepResult = false
            finalTitle = null
            finalText = null
            val i = Intent(ctx, ExtractService::class.java)
                .putExtra(EXTRA_TEXT, text)
                .putExtra(EXTRA_TITLE, title)
            // startForegroundService 之后系统只给 5 秒调 startForeground；
            // onStartCommand 里第一件事就是它，不会超时。
            val ok = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ctx.startForegroundService(i)
                } else {
                    @Suppress("DEPRECATION")
                    ctx.startService(i)
                }
            }.isSuccess
            if (!ok) {
                // 旧版把异常吞了却不复位 running：于是 update() 会贴一条滑不掉的
                // ongoing 通知，而根本没有一个前台服务会来撤它。
                running = false
                runCatching { ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID) }
            }
        }

        /**
         * 更新同一条通知（id 不变）——不是重新弹一条，否则每换一个阶段
         * 就响一次，用户会被自己手机烦死。
         */
        /** 标题也要能变：出错时通知栏不能还写着「正在提取」。 */
        fun update(ctx: Context, text: String, title: String = "正在提取") {
            if (!running) return
            runCatching {
                ctx.getSystemService(NotificationManager::class.java)
                    ?.notify(NOTIF_ID, build(ctx, title, text, ongoing = true))
            }
        }

        /**
         * 终态（S140）：把常驻通知换成一条明确写「完成 / 失败 / 已停止」的结果通知，
         * 然后停掉服务释放 CPU/Wi-Fi 锁。
         *
         * 为什么不再 `cancel(NOTIF_ID)`：用户回到手机时任务已经结束，
         * 栏里什么都不剩，他分不清是跑完了、报错了还是被掐了。
         * 结果通知 `setOngoing(false)`，能滑走、点开回面板。
         */
        fun finish(ctx: Context, title: String, text: String) {
            ensureChannel(ctx)
            running = false
            keepResult = true
            finalTitle = title
            finalText = text
            runCatching {
                ctx.getSystemService(NotificationManager::class.java)
                    ?.notify(NOTIF_ID, build(ctx, title, text, ongoing = false))
            }
            runCatching { ctx.stopService(Intent(ctx, ExtractService::class.java)) }
        }

        private fun ensureChannel(ctx: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            val ch = NotificationChannel(
                CHANNEL_ID,
                "提取进度",
                NotificationManager.IMPORTANCE_LOW, // 不响铃、不震动、不弹横幅
            ).apply {
                description = "提取期间保持连接，显示当前篇数与阶段"
                setSound(null, null)
                enableVibration(false)
            }
            nm.createNotificationChannel(ch)
        }

        private fun build(ctx: Context, title: String, text: String, ongoing: Boolean): Notification {
            val open = PendingIntent.getActivity(
                ctx,
                0,
                Intent(ctx, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    .putExtra(EXTRA_OPEN_EXTRACT, true),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(ctx, CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(ctx)
            }
            return b
                .setSmallIcon(R.drawable.ic_stat_extract)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(open)
                // 进行中滑不走；终态必须能滑走，不然又是一条永远清不掉的「正在提取」。
                .setOngoing(ongoing)
                .setOnlyAlertOnce(true)
                .setCategory(if (ongoing) Notification.CATEGORY_PROGRESS else Notification.CATEGORY_STATUS)
                .apply {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        // 别让系统把「进前台」推迟到下一次时机，长任务等不起
                        setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                    }
                }
                .build()
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        // 第二层保活：厂商 ROM（Realme/ColorOS 有 cached_apps_freezer）即使承认
        // 前台服务，也可能把进程冻结、或让 Wi-Fi 掉进省电态。网盘类应用通常
        // 同时持有 CPU 锁与 Wi-Fi 锁，这里补上，且只在提取这几分钟里持有。
        runCatching {
            val pm = getSystemService(PowerManager::class.java)
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "condense:extract").apply {
                setReferenceCounted(false)
                // 带超时获取：万一四条收尾路径全漏了，系统也会在 11 分钟后自动放掉，
                // 不会因为一个 bug 把手机整夜挂着。
                // 40 分钟不是拍脑袋：日志里单篇最长跑过 1646 秒（27 分钟），
                // 原来是 11 分钟——**锁在 11 分钟时就自动放了**，之后 CPU 可以休眠、
                // 网络被挂起，流式读到一半就断。这是「切后台一会儿回来就失败」的直接原因。
                acquire(40 * 60 * 1000L)
            }
        }
        runCatching {
            // 必须用 applicationContext：WifiManager 直接绑 Service 会泄漏。
            val wm = applicationContext.getSystemService(WifiManager::class.java)
            // 用 HIGH_PERF 而不是 LOW_LATENCY（S64）：
            // LOW_LATENCY 的语义是「屏幕亮着时压低延迟」，**锁屏后不保证保持高功耗**，
            // 而提取恰恰是在屏幕熄灭时跑。HIGH_PERF 虽然被标 deprecated，但它的行为
            // 就是「别让 Wi-Fi 进省电」，正是这里要的。
            @Suppress("DEPRECATION")
            val mode = WifiManager.WIFI_MODE_FULL_HIGH_PERF
            wifiLock = wm.createWifiLock(mode, "condense:extract").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // S140：整批很快结束 / 全篇瞬时失败时，`finish()` 可能先于这次投递发生。
        // 旧版这里无条件 startForeground，于是又把一条「正在提取」贴回来，
        // 而 running=false 让后续 update 全部失效——通知永久残留。
        if (!running) {
            // 仍要满足「startForegroundService 后 5 秒内必须 startForeground」的硬要求，
            // 否则系统会判前台服务没起来直接杀进程。贴终态内容 → DETACH 保留 → stopSelf。
            runCatching {
                val n = build(this, finalTitle ?: "提取已结束", finalText ?: "点开看结果", ongoing = false)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                } else {
                    startForeground(NOTIF_ID, n)
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_DETACH)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(false)
            }
            stopSelf()
            return START_NOT_STICKY
        }
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: "正在提取…"
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "正在提取"
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIF_ID,
                    build(this, title, text, ongoing = true),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
            } else {
                startForeground(NOTIF_ID, build(this, title, text, ongoing = true))
            }
        }
        // 被系统杀掉时不自动重启：重启后没有 ExtractRun 状态，只会挂一条
        // 永远不消失的空通知，比老老实实报失败更糟。
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        running = false
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        wakeLock = null
        wifiLock = null
        // 终态通知是直接 notify 出来的结果，不该被 stopForeground 顺手删掉。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(if (keepResult) STOP_FOREGROUND_DETACH else STOP_FOREGROUND_REMOVE)
        } else {
            // 旧 API 的布尔参数是「是否移除通知」，与新版语义正好相反。
            @Suppress("DEPRECATION")
            stopForeground(!keepResult)
        }
        keepResult = false
        super.onDestroy()
    }
}
