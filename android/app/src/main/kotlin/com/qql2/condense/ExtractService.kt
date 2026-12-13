package com.qql2.condense

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import com.qql2.condense.data.A11yKeeper
import com.qql2.condense.data.Diagnostics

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
 * 结束统一走 [finish]：贴一条能滑走、能点开的结果通知，再停服务放锁。
 *
 * ## S140 真机修正：结果通知必须换一个 ID
 *
 * 第一版把结果通知也贴到前台服务用的 2001，靠 `STOP_FOREGROUND_DETACH` 保留。
 * 真机（RMX3357 / ColorOS 13）实测：服务停止后系统仍把 2001 清掉了，
 * 通知栏什么都不剩，用户还是分不清跑完还是报错。
 * 现在进行中用 2001、结果用 2002：前台服务无论 REMOVE 还是 DETACH，
 * 都碰不到那条结果通知。
 *
 * ## 不用 WorkManager
 *
 * 提取有实时阶段面板、可取消、结果要立刻落盘并刷新界面；WorkManager
 * 适合「可以晚点再做」的任务，套在这里只会多一层状态同步。
 */
class ExtractService : Service() {

    companion object {
        /**
         * S231：从 `extract_progress` 换成 v2，是因为重要性升级只能靠换通道。
         *
         * 旧通道是 `IMPORTANCE_LOW`，而 Android 规定该级别**状态栏不显示小图标**
         * （只在拉下通知栏之后可见）。用户切到后台扫一眼状态栏什么都看不到，
         * 就会判断成「没在工作」——这正是 S230 抱怨的真因，光改文案救不了。
         *
         * 新通道 `IMPORTANCE_DEFAULT` + `setSound(null)` + 关震动：图标回到状态栏，
         * 仍然不响不震不弹横幅（横幅只有 HIGH 才有）。通道建好后应用改不了重要性，
         * 所以只能换 id 重建，旧通道一并删掉，别在系统设置里留两条同名项。
         */
        private const val CHANNEL_ID = "extract_progress_v2"

        /** 已废弃的旧通道 id，只为在升级时清理掉（S231）。 */
        private const val CHANNEL_ID_LEGACY = "extract_progress"
        private const val NOTIF_ID = 2001
        /** 结果通知独立 ID：别和前台服务通知共用一个，服务停止会被系统一起清掉。 */
        private const val RESULT_NOTIF_ID = 2002
        private const val EXTRA_TEXT = "text"
        private const val EXTRA_TITLE = "title"

        /** 点开通知时把提取面板展开：结果通知里写了「点开看过程」，得说到做到。 */
        const val EXTRA_OPEN_EXTRACT = "open_extract"

        /**
         * S162：Doze 心跳的 action。只在本进程内投递，不跨进程、不供外部调用。
         *
         * 为什么需要它：vivo（Funtouch 15 / Android 15）实测——白名单、前台服务、
         * CPU 锁、Wi-Fi 锁四层全在，息屏 3 分钟后 `dumpsys power` 里这盏
         * `condense:extract` 仍被标成 `DISABLED ... mIsFrozen`，`/proc/<pid>/stat`
         * 的 utime 连续零增长。进程没被杀，但 CPU 一次都不调度，于是
         * **协程、Handler、socket 读超时、看门狗全部停摆**，界面上就是「卡死」。
         *
         * 在 Doze 里唯一还能拿到一段 CPU 窗口的机制就是
         * `AlarmManager.setExactAndAllowWhileIdle`。心跳本身推进不了多少活，
         * 但它能做到两件事：把被 DISABLED 的唤醒锁重新取一次；以及在
         * diag.log 里留下「心跳到底有没有被放行」——这是排查冻结的唯一证据。
         */
        private const val ACTION_HEARTBEAT = "com.qql2.condense.EXTRACT_HEARTBEAT"

        /**
         * 心跳间隔。
         *
         * 2026-12-13 试过压到 45 秒（依据：vivo PD2408 切后台 20 秒就
         * `/sys/fs/cgroup/.../cgroup.freeze` = 1，想让单次冻结短于 120 秒读超时）。
         * **实测无效，已回滚。**
         *
         * 原因不是间隔不够短，是这条路本身走不通：进程被冻之后，**连自己的
         * `AlarmManager` 闹钟都收不到**。真机证据两次：
         * 1. `dumpsys alarm` 里凝结的每条 `EXTRACT_HEARTBEAT` 都标着 `Reason=frozen`，
         *    到点了（`elapsed=-2m44s`）也投不递；
         * 2. 45 秒版前台那次 13:45:43 正常响（日志写「距上次取锁 45s」），
         *    切到桌面后 130 秒内一条心跳都没有。
         *
         * 所以这盏闹钟的真实作用只剩：**在解冻窗口里**重取一次唤醒锁，
         * 并在 diag.log 留一行「我活过来了」——它叫不醒一个被冻住的进程。
         * 别再加频次，加了只是往 alarm 队列里堆过期条目。
         */
        private const val HEARTBEAT_MS = 4 * 60 * 1000L

        /** 只在同进程内判断「现在有没有一炉在跑」，用不上跨进程同步。 */
        @Volatile
        private var running = false

        fun start(ctx: Context, text: String, title: String = "正在提取") {
            ensureChannel(ctx)
            running = true
            // 新的一炉开始，上一炉的结果通知不该继续挂着误导人。
            runCatching {
                ctx.getSystemService(NotificationManager::class.java)?.cancel(RESULT_NOTIF_ID)
            }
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
         *
         * 标题也要能变：出错时通知栏不能还写着「正在提取」。
         * S152：title 无默认值——以前默认「正在提取」，调用方漏传会把
         * 「提取出现问题 / 正在停止」悄悄盖回去；必填让漏传变编译错误。
         */
        fun update(ctx: Context, text: String, title: String) {
            if (!running) return
            runCatching {
                ctx.getSystemService(NotificationManager::class.java)
                    ?.notify(NOTIF_ID, build(ctx, title, text, ongoing = true))
            }
        }

        /**
         * 终态（S140）：贴一条明确写「完成 / 失败 / 已停止」的结果通知，撤掉进行中那条，
         * 然后停服务释放 CPU/Wi-Fi 锁。
         *
         * 结果通知用独立 ID 且 `setOngoing(false)`：能滑走、点开回面板，
         * 也不会被前台服务的 stopForeground 连带清掉（真机实测过）。
         */
        fun finish(ctx: Context, title: String, text: String) {
            ensureChannel(ctx)
            running = false
            runCatching {
                val nm = ctx.getSystemService(NotificationManager::class.java)
                nm?.notify(RESULT_NOTIF_ID, build(ctx, title, text, ongoing = false))
                nm?.cancel(NOTIF_ID)
            }
            runCatching { ctx.stopService(Intent(ctx, ExtractService::class.java)) }
        }

        private fun ensureChannel(ctx: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            // 旧通道留着会让用户在系统设置里看到两条「提取进度」，且旧的那条永远是
            // 低重要性、没图标；删掉，避免用户改错地方。
            runCatching { nm.deleteNotificationChannel(CHANNEL_ID_LEGACY) }
            val ch = NotificationChannel(
                CHANNEL_ID,
                "提取进度",
                // 不能降到 LOW：LOW 在状态栏没有图标（S231 实测确认）。
                // 安静靠下面的 setSound(null) + 关震动来保证，不靠降级重要性。
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "提取期间保持连接，显示当前篇数与已收字数"
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
                setShowBadge(false)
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
                // S230：展开后要看得到整行。折叠状态下 contentText 只显示一行、超出直接截断，
                // 而「思考 1234 字 / 正文 5678 字」这些数字正好在尾部——被截掉就等于没显示。
                .setStyle(Notification.BigTextStyle().bigText(text))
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

    /** S162：Doze 状态变化的监听器；null 表示没注册上（低版本或注册失败）。 */
    private var idleReceiver: BroadcastReceiver? = null

    /** 上次成功把唤醒锁取回来的时刻（elapsedRealtime），用于判断锁是不是又被系统关掉了。 */
    @Volatile
    private var lockAcquiredAt = 0L

    /** 心跳 PendingIntent。取消时必须用同一个 requestCode 才能对上。 */
    private var heartbeatIntent: PendingIntent? = null

    override fun onCreate() {
        super.onCreate()
        // S161：服务起落都要有账。以前整条链路上只有「请求发出去没有」这种记录，
        // 事后分不清「连接是被系统掐的」还是「网关不回了」——两种的处置完全不同。
        runCatching { Diagnostics.append("extract 前台服务创建") }
        refreshWakeLock()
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
        // S162：下面两件事只为了让「被冻结」这件事可观测、可自愈，
        // 它们不能阻止厂商冻结进程（没有 API 能做到），别指望它们解决根本问题。
        registerDozeWatch()
        scheduleHeartbeat()
    }

    /**
     * 取（或重取）CPU 唤醒锁。
     *
     * 单独抽出来是因为它会被调用不止一次：vivo 实测在息屏进 Doze 后，系统会把
     * 这盏锁标成 `DISABLED mIsFrozen` 并从 Suspend Blocker 里摘掉——
     * 此时 `wakeLock.isHeld` 仍可能返回 true，光看这个标志判断不出来。
     * 所以心跳醒来时无条件 release + 重新 acquire 一次，指望在系统放行的那段
     * 窗口里把锁重新挂上。成不成交给系统，至少每次都有账。
     */
    private fun refreshWakeLock() {
        runCatching {
            val pm = getSystemService(PowerManager::class.java)
            if (wakeLock == null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "condense:extract").apply {
                    setReferenceCounted(false)
                }
            }
            // 带超时获取：万一四条收尾路径全漏了，系统也会在 40 分钟后自动放掉，
            // 不会因为一个 bug 把手机整夜挂着。
            // 40 分钟不是拍脑袋：日志里单篇最长跑过 1646 秒（27 分钟），
            // 原来是 11 分钟——**锁在 11 分钟时就自动放了**，之后 CPU 可以休眠、
            // 网络被挂起，流式读到一半就断。
            if (wakeLock?.isHeld == true) wakeLock?.release()
            wakeLock?.acquire(40 * 60 * 1000L)
            lockAcquiredAt = SystemClock.elapsedRealtime()
        }
    }

    /**
     * 监听 Doze 进出。
     *
     * 这里**不做任何保活动作**（做不了），只为把事实写进 diag.log：
     * 用户说「切后台就被杀」，日志里能直接看到 `进 Doze` / `出 Doze` 两条，
     * 再对上 `dumpsys power` 的 DISABLED 标记，就能一次说清「不是被杀，是被冻结」。
     */
    private fun registerDozeWatch() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        runCatching {
            val r = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    val pm = getSystemService(PowerManager::class.java)
                    val idle = pm?.isDeviceIdleMode == true
                    runCatching {
                        Diagnostics.append(
                            if (idle) {
                                "extract 进 Doze：系统将限制 CPU/网络，提取会暂停推进（不是被杀）"
                            } else {
                                "extract 出 Doze：恢复调度，唤醒锁重取"
                            },
                        )
                    }
                    if (!idle) refreshWakeLock()
                }
            }
            val filter = IntentFilter(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(r, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(r, filter)
            }
            idleReceiver = r
        }
    }

    /** 排下一次心跳。用 elapsedRealtime 做基准：Doze 里墙上时间会被改，单调时钟不会。 */
    private fun scheduleHeartbeat() {
        runCatching {
            val am = getSystemService(AlarmManager::class.java) ?: return
            val i = Intent(this, ExtractService::class.java).setAction(ACTION_HEARTBEAT)
            val pi = PendingIntent.getService(
                this,
                0,
                i,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            heartbeatIntent = pi
            val at = SystemClock.elapsedRealtime() + HEARTBEAT_MS
            // setExactAndAllowWhileIdle 是 Doze 下唯一能唤醒的手段，但它要精确闹钟
            // 权限（S+ 上没授权会抛 SecurityException）——抛了就退到不精确的版本，
            // 晚几分钟总比彻底不响好。
            runCatching {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
            }.onFailure {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
            }
        }
    }

    private fun cancelHeartbeat() {
        runCatching {
            getSystemService(AlarmManager::class.java)?.cancel(heartbeatIntent ?: return)
        }
        heartbeatIntent = null
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // S162：心跳投递。它不是新的一炉，不能走下面 startForeground 那条路
        // （会把通知内容盖回「正在提取」，也会重新触发「5 秒内必须 startForeground」
        // 的计时）。只做三件事：重取唤醒锁、留账、排下一次。
        if (intent?.action == ACTION_HEARTBEAT) {
            if (!running) {
                // 炉子已经收尾，心跳失去意义，就地取消，别一直响。
                cancelHeartbeat()
                return START_NOT_STICKY
            }
            val gap = SystemClock.elapsedRealtime() - lockAcquiredAt
            refreshWakeLock()
            runCatching {
                Diagnostics.append(
                    "extract 心跳：距上次取锁 ${gap / 1000}s，唤醒锁已重取" +
                        if (gap > HEARTBEAT_MS * 2) "——上一次心跳被系统压掉了，期间 CPU 处于冻结" else "",
                )
            }
            scheduleHeartbeat()
            // S229：心跳顺带看一眼无障碍绑定。它在提取途中被摘掉（系统清理、用户误点）
            // 的话，最多 4 分钟就补回来，不用等下次冷启动。force = false：
            // 无障碍总开关被关着说明是用户自己关的，这时不跟他抢。
            A11yKeeper.healAsync(this)
            return START_NOT_STICKY
        }
        // S140：整批很快结束 / 全篇瞬时失败时，`finish()` 可能先于这次投递发生。
        // 旧版这里无条件 startForeground，于是又把一条「正在提取」贴回来，
        // 而 running=false 让后续 update 全部失效——通知永久残留。
        if (!running) {
            // 仍要满足「startForegroundService 后 5 秒内必须 startForeground」的硬要求，
            // 否则系统会判前台服务没起来直接杀进程。贴一条中性通知再立刻移除；
            // 结果通知在 2002，不参与前台服务生命周期。
            runCatching {
                val n = build(this, "提取已结束", "这炉已经收尾", ongoing = false)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                } else {
                    startForeground(NOTIF_ID, n)
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
            stopSelf()
            return START_NOT_STICKY
        }
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: "正在提取…"
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "正在提取"
        // S161：startForeground 失败**不能吞**。
        //
        // 以前这里整个包在 runCatching 里，抛了就当没事发生——于是「前台服务没起来」
        // 这件事谁都不知道。用户切到后台，进程没有前台优先级，系统把那条 TCP 连接
        // 回收掉，回来时只剩一句 SocketException: connection abort。
        // 看起来像「网络不好」，实际是「保活没生效」。
        //
        // 现在：失败就记进 diag.log（vivo 那类 ROM 看不到 logcat，只有这个文件算数），
        // 并把错误抛出去让提取那边知道保活没成。
        val fgError = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIF_ID,
                    build(this, title, text, ongoing = true),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
            } else {
                startForeground(NOTIF_ID, build(this, title, text, ongoing = true))
            }
        }.exceptionOrNull()
        if (fgError != null) {
            runCatching {
                Diagnostics.append(
                    "extract 前台服务没起来（${fgError.javaClass.simpleName}: ${fgError.message}）" +
                        "——后台期间连接可能被系统掐断",
                )
            }
            // 不抛出去：抛了 Service 会被系统判死，提取直接停，用户更没戏。
            // 记下账，让失败提示里能给建议（见 DataScreen 的 batteryCutHint）。
        } else {
            runCatching { Diagnostics.append("extract 前台服务已就位：$title · $text") }
        }
        // 被系统杀掉时不自动重启：重启后没有 ExtractRun 状态，只会挂一条
        // 永远不消失的空通知，比老老实实报失败更糟。
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        running = false
        // S162：心跳和 Doze 监听必须跟着服务一起收，否则炉子都结束了还在响，
        // 而且是「每秒一次的重取唤醒锁」——那会真的耗电。
        cancelHeartbeat()
        runCatching { idleReceiver?.let { unregisterReceiver(it) } }
        idleReceiver = null
        runCatching { Diagnostics.append("extract 前台服务销毁（放锁）") }
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        wakeLock = null
        wifiLock = null
        // 只清进行中那条（2001）。结果通知在 2002，独立 ID，不受这里影响。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        super.onDestroy()
    }
}
