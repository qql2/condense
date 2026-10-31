package com.qql2.condense.data

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 观测文件：把「发生了什么、花了多久」写进 App 私有目录的 `diag.log`。
 *
 * **为什么不能只靠 logcat**：vivo V2408A（Android 15, OriginOS）**屏蔽第三方应用的日志**——
 * 那个 pid 的日志行数是 0，缓冲区里只剩网易云音乐在刷。同一份代码在 realme RMX3357
 * 上能正常看到 `CondenseIO`。也就是说「有没有耗时数字」取决于手机品牌，
 * 而这恰恰是最需要证据的地方（写一次多少毫秒、哪一步慢）。
 *
 * 所以落一份自己的账：`/data/user/0/<包名>/files/diag.log`，
 * debug 包用 `adb shell run-as com.qql2.condense cat files/diag.log` 就能读。
 *
 * **为什么放私有目录**：公共目录 `/sdcard/Documents/Condense` 会被微力同步整个传走，
 * 一台手机的诊断流水账没有理由同步到另一台；`nodes/` 的扫描也只看 `nodes/`。
 *
 * 三条纪律：
 *  1. **绝不影响主流程**：所有调用点都包 `runCatching`，写诊断失败不能让写文件失败；
 *  2. **有上限**：超过 [MAX_BYTES] 就只留最后 [KEEP_LINES] 行——手机存储不是无底洞；
 *  3. **时间戳到毫秒**：要回答的是「几毫秒」，秒级看不出来。
 */
object Diagnostics {

    private const val MAX_BYTES = 64 * 1024L
    private const val KEEP_LINES = 120

    @Volatile
    private var target: File? = null

    private val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    /** 在 `MainActivity` 启动时调一次；没调过就静默不写（JVM 单测里就不会产生文件）。 */
    fun init(dir: File) {
        target = File(dir, "diag.log")
    }

    fun append(line: String) {
        val f = target ?: return
        runCatching {
            val body = "${stamp.format(Date())} $line\n"
            f.appendText(body)
            if (f.length() > MAX_BYTES) trim(f)
        }
    }

    /**
     * 读最后 n 行（调试模式看用）。没 init 过 / 文件还没生成时返回空列表——
     * 「没有日志」和「读失败」在界面上是同一句话：还没记录到东西。
     */
    fun tail(n: Int = 40): List<String> {
        val f = target ?: return emptyList()
        if (!f.isFile) return emptyList()
        return runCatching { f.readLines().takeLast(n) }.getOrDefault(emptyList())
    }

    /** 日志文件在哪（分享/导出时给用户看路径）。没 init 过返回 null。 */
    fun filePath(): String? = target?.absolutePath

    /** 只留最后若干行。读一次整份再写回——它只在超限时才发生，不值得为它做流式处理。 */
    private fun trim(f: File) {
        val lines = f.readLines()
        if (lines.size <= KEEP_LINES) return
        f.writeText(lines.takeLast(KEEP_LINES).joinToString("\n", postfix = "\n"))
    }
}
