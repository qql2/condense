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
 * UI 层只需要 start / update / stop 三件事，不需要绑定 Service、不需要
 * 传 Binder、也不需要在 Activity 重建时重新连一次。通知内容由
 * [update] 按状态变化推过来，Service 本身不认识 ExtractRun。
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

        /** 只在同进程内判断「现在有没有一炉在跑」，用不上跨进程同步。 */
        @Volatile
        private var running = false

        fun start(ctx: Context, text: String) {
            ensureChannel(ctx)
            running = true
            val i = Intent(ctx, ExtractService::class.java).putExtra(EXTRA_TEXT, text)
            // startForegroundService 之后系统只给 5 秒调 startForeground；
            // onStartCommand 里第一件事就是它，不会超时。
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ctx.startForegroundService(i)
                } else {
                    @Suppress("DEPRECATION")
                    ctx.startService(i)
                }
            }
        }

        /**
         * 更新同一条通知（id 不变）——不是重新弹一条，否则每换一个阶段
         * 就响一次，用户会被自己手机烦死。
         */
        fun update(ctx: Context, text: String) {
            if (!running) return
            runCatching {
                ctx.getSystemService(NotificationManager::class.java)
                    ?.notify(NOTIF_ID, build(ctx, text))
            }
        }

        /** 完成、失败、用户点停止、页面销毁，四条路都要走这里。 */
        fun stop(ctx: Context) {
            running = false
            runCatching { ctx.stopService(Intent(ctx, ExtractService::class.java)) }
            runCatching { ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID) }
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

        private fun build(ctx: Context, text: String): Notification {
            val open = PendingIntent.getActivity(
                ctx,
                0,
                Intent(ctx, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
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
                .setContentTitle("正在提取")
                .setContentText(text)
                .setContentIntent(open)
                .setOngoing(true) // 常驻：手指滑不走，只能等任务结束
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_PROGRESS)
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
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: "正在提取…"
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIF_ID,
                    build(this, text),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
            } else {
                startForeground(NOTIF_ID, build(this, text))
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        super.onDestroy()
    }
}
