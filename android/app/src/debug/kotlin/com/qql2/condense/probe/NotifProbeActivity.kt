package com.qql2.condense.probe

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.qql2.condense.ExtractService
import com.qql2.condense.ui.ExtractStage
import com.qql2.condense.ui.TITLE_RUNNING
import com.qql2.condense.ui.extractNotifLine
import com.qql2.condense.ui.extractNotifTitle

/**
 * 只在 debug 包里存在的通知自检入口（S231）。
 *
 * 为什么需要它：进行中通知长什么样，单测只能锁住字符串，锁不住系统怎么渲染
 * （折叠时露哪一行、BigTextStyle 有没有生效、通道重要级别对不对）。要验这个
 * 必须真发一条通知，而 [ExtractService] 不导出，adb 起不来，只能让应用自己发。
 *
 * 它不发任何假数据给模型、不碰知识库，只是拿真实的两个文案函数
 * [extractNotifLine] / [extractNotifTitle] 拼出串，按真实节拍推给通知栏。
 * release 包不包含本文件（在 src/debug 下）。
 *
 * 用法：
 *   adb shell am start -n com.qql2.condense/.probe.NotifProbeActivity
 *   adb shell am start -n com.qql2.condense/.probe.NotifProbeActivity --es act stop
 */
class NotifProbeActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = applicationContext

        if (intent.getStringExtra("act") == "stop") {
            ExtractService.finish(app, "已停止", "自检清理")
            finishAndRemoveTask()
            return
        }

        val total = intent.getIntExtra("total", 25)
        val index = intent.getIntExtra("index", 2) // 0 起算 → 第 3 篇

        // 起手这一条与 DataScreen 里真实起手完全同一串参数组合。
        ExtractService.start(
            app,
            extractNotifLine(index, total, ExtractStage.PREPARE, 0, 0),
            extractNotifTitle(TITLE_RUNNING, index, total, 0, 0),
        )

        // 用独立线程而不是 Handler：第一版用 Handler 挂在 Activity 上，
        // Activity 被系统收掉时 onDestroy 清了回调，通知停在第二拍——
        // 那测到的是自检入口的寿命，不是产品的行为。进程活着就得继续推。
        Thread {
            val main = Handler(Looper.getMainLooper())
            for (step in 0 until STEPS) {
                sleepQuietly(STEP_MS)
                val textChars = (step + 1) * 640
                val thinking = (step + 1) * 210
                // 第 4 拍故意装一次「安静 18 秒」：验证 idleSec 那段真会出现在通知里，
                // 也验证它只在这时才追加（其余拍的正文不该有这句）。
                val idle = if (step == 3) 18 else -1
                main.post {
                    ExtractService.update(
                        app,
                        extractNotifLine(index, total, ExtractStage.WAIT, thinking, textChars, idle),
                        extractNotifTitle(TITLE_RUNNING, index, total, thinking, textChars),
                    )
                }
            }
        }.apply { isDaemon = true }.start()

        finishAndRemoveTask()
    }

    private fun sleepQuietly(ms: Long) = runCatching { Thread.sleep(ms) }

    private companion object {
        const val STEP_MS = 5_000L
        const val STEPS = 8
    }
}
