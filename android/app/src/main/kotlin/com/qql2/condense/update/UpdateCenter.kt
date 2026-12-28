package com.qql2.condense.update

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.qql2.condense.UpdateDownloadService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * 更新这件事的**唯一状态源**。
 *
 * 为什么放在一个 object 里而不是塞进 Composable：下载要在界面退出、用户切去别的 App
 * 之后继续跑（[UpdateDownloadService] 带着前台通知下载），回来时界面必须能接上
 * 「已经下到 63%」——状态若活在 Composable 里，一销毁就归零。
 *
 * ## 状态机（每一步都是用户能看见的一句话）
 *
 * ```
 * Idle ──check──> Checking ──> UpToDate | Available | Failed
 * Available ──download──> Downloading ──> Ready | Failed
 * Ready ──install──> （系统安装器接管，本 App 的活到此为止）
 * ```
 *
 * ## 「后台更新」到底能做到哪一步
 *
 * 能自动的部分：检查、下载（前台服务 + 通知进度，App 在后台也继续）。
 * **必须用户点一下的部分：安装确认**。Android 从 8.0 起第三方应用装包一律要用户在
 * 系统安装器上确认（除非是设备所有者/系统签名，本 App 都不是），这是平台红线，
 * 不是没做——绕过它的唯一办法是 adb/root，不该被塞进普通用户的更新路径里。
 */
sealed interface UpdateState {
    /** 还没查过（或刚打开设置页） */
    data object Idle : UpdateState

    data object Checking : UpdateState

    /** 已经是最新：带上当前版本名，好让用户知道「查的是哪一版」 */
    data class UpToDate(val current: String) : UpdateState

    data class Available(val info: ReleaseInfo, val current: String) : UpdateState

    data class Downloading(
        val info: ReleaseInfo,
        /** 0..100；总长度未知时为 -1（此时只显示已下载字节） */
        val progress: Int,
        val bytes: Long,
        val total: Long,
    ) : UpdateState

    data class Ready(val info: ReleaseInfo, val file: File) : UpdateState

    data class Failed(val message: String) : UpdateState
}

object UpdateCenter {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    /** 下载目录：cacheDir/updates（FileProvider 里已经暴露这一个子目录）。 */
    fun updatesDir(ctx: Context): File =
        File(ctx.cacheDir, "updates").apply { if (!exists()) mkdirs() }

    /**
     * 当前安装包的版本。返回 (versionName, versionCode)。
     *
     * 用 PackageManager 读而不是 BuildConfig：AGP 9 默认不生成 BuildConfig，
     * 为两个字段去开 buildConfig 开关不值得；更何况 PackageManager 读到的
     * **就是系统认定正在跑的那个包**，比编译期常量更不会骗人。
     */
    fun currentVersion(ctx: Context): Pair<String, Long> = runCatching {
        val pm = ctx.packageManager
        @Suppress("DEPRECATION")
        val info = pm.getPackageInfo(ctx.packageName, 0)
        val name = info.versionName ?: "0"
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        name to code
    }.getOrDefault("0" to 0L)

    /** 远端这一版算不算更新。versionCode 缺失时退回 versionName 三段比较。 */
    fun isNewer(remote: ReleaseInfo, currentCode: Long, currentName: String): Boolean {
        if (remote.versionCode > 0) return remote.versionCode.toLong() > currentCode
        return compareVersionNames(remote.versionName, currentName) > 0
    }

    /** 逐段比数字：0.1.872 vs 0.1.871 → 1。非数字段按字典序兜底。 */
    private fun compareVersionNames(a: String, b: String): Int {
        fun parts(s: String) = s.trim().removePrefix("v").split('.', '-', '+')
        val pa = parts(a)
        val pb = parts(b)
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val x = pa.getOrNull(i)
            val y = pb.getOrNull(i)
            if (x == null) return -1
            if (y == null) return 1
            val nx = x.toIntOrNull()
            val ny = y.toIntOrNull()
            val c = if (nx != null && ny != null) nx.compareTo(ny) else x.compareTo(y)
            if (c != 0) return c
        }
        return 0
    }

    /** 查一次远端最新版。已在检查/下载中时直接忽略，避免连点打出一串并发请求。 */
    fun check(ctx: Context) {
        val now = _state.value
        if (now is UpdateState.Checking || now is UpdateState.Downloading) return
        _state.value = UpdateState.Checking
        val app = ctx.applicationContext
        scope.launch {
            val (name, code) = currentVersion(app)
            val r = ReleaseFeed.latest()
            _state.value = r.fold(
                onSuccess = { info ->
                    when {
                        info == null -> UpdateState.Failed("发布页还没有任何版本")
                        isNewer(info, code, name) -> UpdateState.Available(info, name)
                        else -> UpdateState.UpToDate(name)
                    }
                },
                onFailure = { e ->
                    UpdateState.Failed(e.message?.take(60) ?: "网络不通")
                },
            )
        }
    }

    /**
     * 开始下载 + 拉起前台服务。
     *
     * 调用点必须在 Activity 交互中（用户点的），否则 Android 12+ 会拒绝前台服务启动。
     * 另外「允许安装未知应用」在这里就顺手确认一次：跳到系统页让用户开，
     * 下载同时进行——等他授权回来，包已经下好了，不用来回点两轮。
     */
    fun download(ctx: Context, info: ReleaseInfo) {
        val app = ctx.applicationContext
        if (!canInstall(app)) {
            runCatching { app.startActivity(unknownSourcesIntent(app)) }
        }
        UpdateDownloadService.start(app, info)
    }

    /** 系统设置里这一项开了没有（Android 8.0+ 是 per-app 授权）。 */
    fun canInstall(ctx: Context): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= 26) ctx.packageManager.canRequestPackageInstalls() else true
    }.getOrDefault(true)

    private fun unknownSourcesIntent(ctx: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${ctx.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /**
     * 把安装器叫起来。
     *
     * 三件事缺一不可：
     * 1. content:// 而不是 file://——Android 7.0 起 file:// 会直接 FileUriExposedException；
     * 2. 显式给 READ 授权，否则安装器打不开这个 uri；
     * 3. 补一份 clipData——有些 ROM 的安装器只认 clipData 里的授权（只看 flag 会「解析包错误」）。
     */
    fun installIntent(ctx: Context, file: File): Intent {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            clipData = ClipData.newRawUri(file.name, uri)
        }
    }

    fun install(ctx: Context, file: File) {
        val app = ctx.applicationContext
        if (!canInstall(app)) {
            // 没授权时不要硬拉安装器：系统安装器会直接弹「已阻止」，看起来像 App 坏了。
            // 送到授权页，用户回来再点一次。
            runCatching { app.startActivity(unknownSourcesIntent(app)) }
            return
        }
        runCatching { app.startActivity(installIntent(app, file)) }
            .onFailure { _state.value = UpdateState.Failed("打不开安装器：${it.message?.take(40)}") }
    }

    /** 下载器汇报进度（服务在 IO 线程调，这里只写 StateFlow，线程安全）。 */
    internal fun onProgress(info: ReleaseInfo, bytes: Long, total: Long) {
        val p = if (total > 0) ((bytes * 100) / total).toInt().coerceIn(0, 100) else -1
        _state.value = UpdateState.Downloading(info, p, bytes, total)
    }

    internal fun onReady(info: ReleaseInfo, file: File) {
        _state.value = UpdateState.Ready(info, file)
    }

    internal fun onFailed(message: String) {
        _state.value = UpdateState.Failed(message)
    }

    /** 安装完（或用户手动装完）后清掉下载目录，别让旧 APK 一直占着 cache。 */
    fun clearDownloaded(ctx: Context) {
        runCatching { updatesDir(ctx).listFiles()?.forEach { it.delete() } }
        if (_state.value is UpdateState.Ready) _state.value = UpdateState.Idle
    }

    @Suppress("unused")
    private fun installedVersionName(ctx: Context): String = runCatching {
        @Suppress("DEPRECATION")
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "0"
    }.getOrDefault("0")

    @Suppress("unused")
    private fun hasInstallPermission(ctx: Context): Boolean = try {
        ctx.checkSelfPermission(android.Manifest.permission.REQUEST_INSTALL_PACKAGES) ==
            PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }
}