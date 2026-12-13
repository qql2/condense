package com.qql2.condense.data

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent

/**
 * 防冻结：靠一个**什么也不做**的无障碍服务让系统把本进程留在 freezer 之外。
 *
 * ## 这是 S227 对照实验的唯一胜者
 *
 * 2026-12-13 在 vivo PD2408（Funtouch 15 / Android 15）上编了一个探针 APK，同一个 app
 * 起四个子进程，只改一个变量，同时起服务、同时 `KEYCODE_HOME` 切后台，同一时刻读
 * `/sys/fs/cgroup/uid_<uid>/pid_<pid>/cgroup.freeze`（1 = 被冻，0 = 没被冻）：
 *
 * | 进程 | 变量 | 切后台 30 秒后 |
 * | --- | --- | --- |
 * | `:plain` | 只有 `specialUse` 前台服务 | **冻（1）** |
 * | `:audio` | + 静音 `AudioTrack` 循环播放 | **冻（1）** |
 * | `:loc` | + `specialUse|location` 前台服务与 60 秒定位订阅 | **冻（1）** |
 * | `:a11y` | + 被系统绑定一个空的无障碍服务 | **不冻（0）** |
 *
 * 第二轮把定位权限撤掉、只留无障碍：四个进程（含上面的 `:plain`、`:loc`）**全部不冻**；
 * 第三轮把无障碍关掉、定位留下：三个进程**全部在 15～30 秒内被冻**。
 * 也就是说：
 *
 * 1. 免冻结的判据**不是**声明什么前台服务类型，也不是有没有在放音频 / 在定位；
 * 2. 只要这个 UID 有一个**被系统绑定的无障碍服务**，整个 UID 的所有进程都不冻；
 * 3. 反过来，没有绑定就一定会冻，其它层（Doze 白名单、允许后台高耗电、自启动、
 *    最近任务锁定、唤醒锁、`device_config freeze_exempted_packages`）全部无效。
 *
 * 这个结论与 DSHGo（`ccch1mneyyy/dsh-Go`）的做法一致：它的 `PhoneA11yService`
 * 常驻绑定，实测在后台活了 1 小时 23 分；它的静音音频与定位订阅只是可选的补充。
 *
 * ## 代价，必须对用户说清楚
 *
 * 无障碍是一个**高权限**开关，系统的授权页会明确警告「可以查看和控制屏幕内容」。
 * 本服务 `canRetrieveWindowContent=false`、不读事件内容、不注入任何操作——
 * [onAccessibilityEvent] 是空的，只为拿到那条系统绑定。用户在系统设置里点开一次即可。
 *
 * **怎么关**（S229 之后有讲究）：不要让他去系统那一页关——[A11yKeeper] 会在下次冷启动
 * 把它写回去，用户会看到「明明关了又自己开」。关的正确入口是 App 里的
 * 「设置 → 后台保活」，那条路会先清标记、再把自己的条目从系统设置里摘掉。
 * 关掉后提取仍能跑，只是切后台会被冻结。
 */
object A11yKeep {

    /** 本服务在系统「已启用的无障碍服务」列表里的写法：`包名/类名`。 */
    private fun component(ctx: Context) = ComponentName(ctx, A11yKeepService::class.java)

    /**
     * 系统是否真的把它绑上了。
     *
     * 只看 `ENABLED_ACCESSIBILITY_SERVICES` 不够——那个列表可能写着、服务却没被绑定
     * （用户点了「强制停止」、或服务崩溃后系统放弃重绑，就是 DSHGo 里说的「无法运行」态）。
     * 所以两个条件都要：列表里有它，**并且** `AccessibilityManager` 报无障碍总开关开着。
     * 更严格的做法是查 `getEnabledAccessibilityServiceList`，那个要走 Binder 且每次
     * 组合都会重算，放在界面上每帧跑不划算；这里用「列表 + 总开关」近似，
     * 判错的后果只是提示条多显示一次。
     */
    fun isEnabled(ctx: Context): Boolean {
        val am = ctx.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
            ?: return false
        if (!am.isEnabled) return false
        val listed = runCatching {
            Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        }.getOrNull().orEmpty()
        val me = component(ctx).flattenToString()
        val shortMe = component(ctx).flattenToShortString()
        return listed.split(':').any { it.equals(me, true) || it.equals(shortMe, true) }
    }

    /** 跳到系统的无障碍列表页。各 ROM 都实现了标准 action，不需要厂商私有入口。 */
    fun openSettings(ctx: Context): Boolean = runCatching {
        ctx.startActivity(
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        true
    }.getOrDefault(false)
}

/**
 * 空的无障碍服务。存在的唯一目的是让系统绑定它——绑定之后本 UID 不再被厂商 freezer 冻结。
 *
 * **不要**在这里加任何读屏、点击、截图的逻辑。一旦它开始干活，就该走「手机操控」类
 * 权限说明的审查，而本应用只需要「别被冻」这一件事。
 */
class A11yKeepService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        bound = true
        Diagnostics.append("keepalive 无障碍已绑定，进程不再被厂商冻结")
        // S229：这一刻是「用户真的把它打开了」的唯一可信信号，记下来给 A11yKeeper 用。
        // 之后掉线（升级 / 强制停止）它照这个标记写回去；用户想关就在设置里关那个开关，
        // 那条路会先把标记清掉，所以不会出现「说了不要又长回来」。
        AppPrefs.setA11yKeepWanted(this, true)
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        bound = false
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        bound = false
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    companion object {
        /**
         * 服务是不是**真的被系统绑着**。
         *
         * 不能拿 `ENABLED_ACCESSIBILITY_SERVICES` 里有没有我们来代替：那个串可能写着我们、
         * 服务却没起来（强制停止后、或系统放弃重绑的「无法运行」态）。而防冻结靠的正是
         * 这条绑定，不是那个字符串。
         */
        @Volatile
        private var bound = false

        fun isConnected(): Boolean = bound
    }
}
