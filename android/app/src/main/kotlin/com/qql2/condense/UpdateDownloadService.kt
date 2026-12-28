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
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.qql2.condense.update.ReleaseInfo
import com.qql2.condense.update.UpdateCenter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.net.HttpURLConnection
import java.security.MessageDigest
import java.net.URL

/**
 * 更新包的后台下载（S 更新）。
 *
 * ## 为什么要前台服务
 *
 * 一个 30MB 的 APK 在手机网络下要几十秒到几分钟，用户不会盯着设置页看。普通后台
 * 线程会在 App 退到后台后被系统（这台 realme 尤其狠，约 15 秒就冻结）掐掉，
 * 于是「下到 40% 不动了」。前台服务 + 常驻通知是唯一被平台承认的「我还在干活」。
 *
 * ## 为什么要自己下而不用 DownloadManager
 *
 * DownloadManager 也会后台下载，但它的落盘位置是系统库、完成通知由系统发、点击行为
 * 由系统决定——我们既拿不到进度条挂在自己的设置页上，也没法让那条通知**直接拉起安装器**。
 * 自己下就能做到：进度同时出现在设置页和通知栏，下载完那条通知点一下就是安装界面。
 *
 * ## 关于「失败要看得见」
 *
 * 下载失败**不能静默**：用户已经离开界面了，若只在 StateFlow 里写一行字，他回来
 * 才发现「什么都没发生」。所以失败也发通知（可点回 App）。
 */
class UpdateDownloadService : Service() {

    companion object {
        private const val CHANNEL_ID = "update_download_v1"
        private const val NOTIF_ID = 2401
        private const val DONE_NOTIF_ID = 2402

        private const val EXTRA_URL = "apk_url"
        private const val EXTRA_NAME = "apk_name"
        private const val EXTRA_VERSION = "apk_version"
        private const val EXTRA_CODE = "apk_code"
        private const val EXTRA_SIZE = "apk_size"
        private const val EXTRA_SHA = "apk_sha256"

        /** 从设置页点「更新」时调用（必须在 Activity 交互中，否则会被前台服务限制挡下）。 */
        fun start(ctx: Context, info: ReleaseInfo) {
            val i = Intent(ctx, UpdateDownloadService::class.java).apply {
                putExtra(EXTRA_URL, info.apkUrl)
                putExtra(EXTRA_NAME, info.apkName)
                putExtra(EXTRA_VERSION, info.versionName)
                putExtra(EXTRA_CODE, info.versionCode)
                putExtra(EXTRA_SIZE, info.apkSize)
                putExtra(EXTRA_SHA, info.apkSha256)
            }
            runCatching { ContextCompat.startForegroundService(ctx, i) }
                .onFailure { UpdateCenter.onFailed("启动下载失败：${it.message?.take(40)}") }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var running = false

    override fun onCreate() {
        super.onCreate()
        createChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 已经在下一份了就不重复起：重复点「更新」不该变成两条并发下载抢同一个文件。
        if (running) return START_NOT_STICKY
        val url = intent?.getStringExtra(EXTRA_URL)
        if (url.isNullOrBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }
        val info = ReleaseInfo(
            versionName = intent.getStringExtra(EXTRA_VERSION).orEmpty(),
            versionCode = intent.getIntExtra(EXTRA_CODE, 0),
            apkUrl = url,
            apkName = intent.getStringExtra(EXTRA_NAME).orEmpty(),
            apkSize = intent.getLongExtra(EXTRA_SIZE, 0L),
            apkSha256 = intent.getStringExtra(EXTRA_SHA).orEmpty(),
            notes = "",
            pageUrl = "",
        )

        // 先挂上前台通知再干活：Android 要求 startForegroundService 之后 5 秒内必须
        // 调用 startForeground，否则 ANR。所以这一句必须在下载之前。
        val initial = buildProgress(info, 0, 0)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, initial, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, initial)
        }

        running = true
        scope.launch { runDownload(info) }
        return START_NOT_STICKY
    }

    private fun runDownload(info: ReleaseInfo) {
        val dir = UpdateCenter.updatesDir(this)
        // 文件名带版本号：不同版本不会互相覆盖，也便于用户去文件管理器里认出来。
        val safeName = info.apkName.ifBlank { "condense-${info.versionName}.apk" }
        val target = File(dir, safeName)
        val part = File(dir, "$safeName.part")
        var conn: HttpURLConnection? = null
        try {
            part.delete()
            conn = (URL(info.apkUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "condense-android")
                // GitHub 的 asset 会 302 到 objects.githubusercontent.com，跟随后才是文件本体
                setRequestProperty("Accept", "application/octet-stream")
            }
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: info.apkSize

            var lastPush = 0L
            var read = 0L
            conn.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        read += n
                        val now = System.currentTimeMillis()
                        // 节流：每 300ms 才刷一次通知与状态，避免每 64KB 都去跨进程更新通知
                        if (now - lastPush > 300) {
                            lastPush = now
                            pushProgress(info, read, total)
                        }
                    }
                    out.flush()
                }
            }
            if (total > 0 && read < total) throw IllegalStateException("下载不完整（$read/$total）")
            if (!part.renameTo(target)) {
                // 某些 ROM 上 rename 会因为目标已存在失败，退一步：复制后删临时文件
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            pushProgress(info, read, if (total > 0) total else read)
            // 从网上下一个包然后拿它自安装，只有「长度对」不够。GitHub 页面给了 sha256，
            // 有就核对——不匹配宁可报错，也不能让用户点开一个被替换过的安装包。
            // 页面没给（拿不到）时跳过，这是已知的宽松分支，不是漏做。
            if (info.apkSha256.isNotBlank()) {
                val got = sha256Of(target)
                if (!got.equals(info.apkSha256, ignoreCase = true)) {
                    target.delete()
                    throw IllegalStateException("校验不通过：包可能已损坏或被替换")
                }
            }
            UpdateCenter.onReady(info, target)
            notifyDone(info, target)
        } catch (t: Throwable) {
            runCatching { part.delete() }
            val msg = t.message?.take(60) ?: t.javaClass.simpleName
            UpdateCenter.onFailed("下载失败：$msg")
            notifyFailed(msg)
        } finally {
            runCatching { conn?.disconnect() }
            running = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun pushProgress(info: ReleaseInfo, bytes: Long, total: Long) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.notify(NOTIF_ID, buildProgress(info, bytes, total)) }
        UpdateCenter.onProgress(info, bytes, total)
    }

    private fun buildProgress(info: ReleaseInfo, bytes: Long, total: Long): Notification {
        val pct = if (total > 0) ((bytes * 100) / total).toInt().coerceIn(0, 100) else 0
        val text = if (total > 0) {
            "$pct% · ${mb(bytes)} / ${mb(total)}"
        } else {
            "已下载 ${mb(bytes)}"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("正在下载 ${info.versionName}")
            .setContentText(text)
            .setProgress(100, pct, total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun notifyDone(info: ReleaseInfo, file: File) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        // 点通知直接进系统安装器：用户不用先回 App 再点一次。
        val pi = PendingIntent.getActivity(
            this,
            0,
            UpdateCenter.installIntent(this, file),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("${info.versionName} 已下载完成")
            .setContentText("点一下安装（系统会再问一次确认）")
            .setAutoCancel(true)
            .setContentIntent(pi)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        runCatching { nm.notify(DONE_NOTIF_ID, n) }
    }

    private fun notifyFailed(msg: String) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val back = packageManager.getLaunchIntentForPackage(packageName)
        val pi = back?.let {
            PendingIntent.getActivity(
                this,
                0,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val n = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("更新下载失败")
            .setContentText(msg)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        runCatching { nm.notify(DONE_NOTIF_ID, n) }
    }

    /** 流式算 sha256，24MB 的包不整个读进内存。 */
    private fun sha256Of(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun mb(b: Long): String = "%.1f MB".format(b / 1024.0 / 1024.0)

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val ch = NotificationChannel(CHANNEL_ID, "应用更新", NotificationManager.IMPORTANCE_LOW).apply {
            description = "下载凝结更新包时的进度提示"
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}