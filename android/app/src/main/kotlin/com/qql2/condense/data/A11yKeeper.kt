package com.qql2.condense.data

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import android.provider.Settings

/**
 * 无障碍自愈（S229）：让 [A11yKeepService] 掉了之后自己长回来。
 *
 * ## 为什么必须有它
 *
 * [A11yKeep] 的结论是「只要有系统绑定的无障碍服务，本 UID 就不会被厂商 freezer 冻」。
 * 但那条绑定**不是永久的**：
 *
 *  - 手机重启后，系统会重绑列表里的服务——这一条其实不用我们管；
 *  - **应用升级**（`MY_PACKAGE_REPLACED`）后，包被替换，绑定会断，而且有些 ROM 干脆
 *    把条目从 `ENABLED_ACCESSIBILITY_SERVICES` 里摘掉；
 *  - 用户在系统里点一次「强制停止」，AOSP 会把该包的无障碍服务停用并从列表里移除
 *    （`AccessibilityManagerService.onPackagesForceStopped`）。
 *
 * 这几种情况用户看到的都是同一句话：「昨天还好好的，今天切后台又只提取一两篇」。
 * 而他能做的只有在系统设置里再点一遍——他并不知道要这么点。
 *
 * ## 抄的是谁
 *
 * DSHGo（`ccch1mneyyy/dsh-Go`）的 `phone/a11y/A11yKeeper.kt`，逻辑与 [A11yKeeperPlan]
 * 的退避参数都照搬（那份代码已经被它自己在真机上跑了很久）：
 *  - 列表里没有我们 → [A11yKeeperPlan.Step.ADD]，补回去；
 *  - 列表里有、但服务**没被绑上**（系统那个「无法运行」态）→ 先摘掉、隔一秒再写回
 *    （[A11yKeeperPlan.Step.REBIND]），逼系统重新绑定；
 *  - 连续写失败时按 5s→10s→20s… 最多 10 分钟退避，绑住满 60 秒则把计数清零，
 *    所以不会变成「每秒写一次系统设置」的循环。
 *
 * 它只写两个键：`ENABLED_ACCESSIBILITY_SERVICES`（只动我们自己那一条，
 * 其它应用原样保留——这一点很要紧，见下）和 `ACCESSIBILITY_ENABLED`。
 *
 * ## 与 DSHGo 的一处不同：什么时候才「抢开关」
 *
 * 系统设置里分不清「用户主动关掉」和「系统强制停止摘掉」——两者都是
 * 「列表里没我们了」。所以这里把「要不要保活」搬到 App 里显式记一笔
 * （[AppPrefs.a11yKeepWanted]，用户在我们引导下打开过一次就记为 true），
 * 只在两处动手：
 *
 *  1. **冷启动 / 升级后**（[healAsync] 带 `force = true`）：此刻是用户亲手打开了 App
 *     或刚装完包，恢复无障碍是「让 App 能用」，不算抢；
 *  2. **提取跑着时的心跳**（`force = false`）：只在无障碍**总开关还开着**时补。
 *     总开关被关掉说明是用户自己关的（强制停止不会去动那个总开关），那就认，
 *     不跟他抢——他下次想看提取进度时 App 会重新提示。
 *
 * 用户想彻底关掉，走设置里那个开关（[disable]）：它会先摘掉自己再清标记。
 *
 * ## 权限
 *
 * 需要 `WRITE_SECURE_SETTINGS`，用户装不上这个权限（系统只给 adb / 系统应用）。
 * 一次性：
 *
 * ```
 * adb shell pm grant com.qql2.condense android.permission.WRITE_SECURE_SETTINGS
 * ```
 *
 * 没给权限时这个类**什么都不做**：只读不看、不写、不报错，界面上的提示条
 * 照旧按 [A11yKeep.isEnabled] 判断。也就是说它是纯增益，不给权限也不会更糟。
 */
object A11yKeeper {

    /** 摘下与写回之间要隔一会儿：系统必须**看见**这两次变化才会重新绑定。 */
    private const val REBIND_GAP_MS = 1_000L

    /** 决策状态机跨调用保留（退避计数在里面）。只有 [heal] 碰它，且 [heal] 是同步的。 */
    private var plan: A11yKeeperPlan? = null

    /** 这个包的 `WRITE_SECURE_SETTINGS` 有没有被 adb 授过。 */
    fun granted(ctx: Context): Boolean =
        ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * 无障碍总开关。**注意它不等于「我们被绑上」**：总开关是全局的，列表里可能只剩
     * 别的应用；而我们那条被摘掉时总开关未必变 0。这里只用它回答一个问题：
     * 「这次掉线是不是用户自己把总开关关了」。
     */
    private fun masterOn(ctx: Context): Boolean = runCatching {
        Settings.Secure.getInt(ctx.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED) == 1
    }.getOrDefault(false)

    /** 不等结果、不占调用线程。给 Activity 冷启动、心跳这类地方用。 */
    fun healAsync(ctx: Context, force: Boolean = false) {
        val app = ctx.applicationContext
        Thread({ heal(app, force) }, "condense-a11y-keeper").start()
    }

    /**
     * 看一眼，该补就补。**会阻塞**（重新绑定那一支要睡 1 秒），只能在后台线程调。
     *
     * @param force 冷启动 / 升级后传 true：不理会总开关（那时用户刚亲手打开 App）；
     *   运行中的心跳传 false：总开关被关了就不动手。
     * @return 处理完之后我们是不是「在管这件事」（想保活 + 有权限）。不代表已经绑上。
     */
    @Synchronized
    fun heal(ctx: Context, force: Boolean = false): Boolean {
        val app = ctx.applicationContext
        // 升级广播 / 心跳拉起的进程里 MainActivity 还没跑过，`Diagnostics` 没 init 过，
        // 这之后的每一笔 append 都会被静默丢掉——于是「明明写回了，日志里一片空白」。
        // init 只是设一个 File，重复调无害。
        Diagnostics.init(app.filesDir)
        if (!AppPrefs.a11yKeepWanted(app)) return false
        if (!granted(app)) return false
        // 运行中且总开关关着：用户自己关的，别拧回去。
        if (!force && !masterOn(app)) return false

        val p = plan ?: A11yKeeperPlan(app.packageName, A11yKeepService::class.java.name).also { plan = it }
        val listed = read(app)
        val connected = A11yKeepService.isConnected()
        val step = p.next(
            on = true,
            granted = true,
            list = listed,
            connected = connected,
            now = SystemClock.elapsedRealtime(),
        )
        return try {
            when (step) {
                A11yKeeperPlan.Step.ADD -> {
                    write(app, p.withMe(read(app)), enable = true)
                    Diagnostics.append("keepalive 无障碍被摘掉了，已写回系统设置")
                }
                A11yKeeperPlan.Step.REBIND -> {
                    // 先摘掉，让系统看见「没了」；再写回，逼它重新绑。
                    write(app, p.withoutMe(read(app)), enable = true)
                    SystemClock.sleep(REBIND_GAP_MS)
                    write(app, p.withMe(read(app)), enable = true)
                    Diagnostics.append("keepalive 无障碍在列表里但没绑上，已摘下重写")
                }
                A11yKeeperPlan.Step.NONE -> Unit
            }
            true
        } catch (e: Exception) {
            // SecurityException（权限被撤）/ 厂商 ROM 拒写都在这里。写失败不能影响调用方，
            // 只记一笔；退避已经由 [A11yKeeperPlan] 排好，不会连着重试。
            Diagnostics.append("keepalive 写回失败：${e.javaClass.simpleName}")
            false
        }
    }

    /**
     * 用户打开「后台保活」。
     *
     * 有权限就直接写系统设置（不用跳设置页，省一次来回）；没权限只能返回 false，
     * 由界面把用户送到系统无障碍页——那边手动打开一次，[A11yKeepService.onServiceConnected]
     * 会把「想保活」记下来，之后 [heal] 才接手。
     */
    fun enable(ctx: Context): Boolean {
        val app = ctx.applicationContext
        AppPrefs.setA11yKeepWanted(app, true)
        if (!granted(app)) return false
        val p = plan ?: A11yKeeperPlan(app.packageName, A11yKeepService::class.java.name).also { plan = it }
        return runCatching {
            write(app, p.withMe(read(app)), enable = true)
            true
        }.getOrElse {
            Diagnostics.append("keepalive 开启失败：${it.javaClass.simpleName}")
            false
        }
    }

    /**
     * 用户关掉「后台保活」。
     *
     * 先清标记再摘条目：万一写失败，至少不会再自己长回来——「说了不要还回来」比
     * 「说了不要但还在」更让人恼火。
     */
    fun disable(ctx: Context) {
        val app = ctx.applicationContext
        AppPrefs.setA11yKeepWanted(app, false)
        if (!granted(app)) return
        val p = plan ?: A11yKeeperPlan(app.packageName, A11yKeepService::class.java.name).also { plan = it }
        runCatching {
            // 只摘自己那一条，别的应用（比如用户原有的 DSHGo）原样留着——
            // 整串重写错一次就会把别人的无障碍一起关掉，这是不可接受的副作用。
            val left = p.withoutMe(read(app))
            Settings.Secure.putString(
                app.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                left,
            )
            if (left.isBlank()) {
                Settings.Secure.putInt(app.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0)
            }
        }.onFailure { Diagnostics.append("keepalive 关闭失败：${it.javaClass.simpleName}") }
    }

    private fun read(app: Context): String? = runCatching {
        Settings.Secure.getString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
    }.getOrNull()

    private fun write(app: Context, list: String, enable: Boolean) {
        Settings.Secure.putString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, list)
        if (enable) Settings.Secure.putInt(app.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
    }

    /**
     * 升级后重新长回来（`MY_PACKAGE_REPLACED`）。
     *
     * 只认这一个 action：`MY_PACKAGE_REPLACED` 是「我被替换了」，排在
     * `PACKAGE_REPLACED` 之后，一次升级只会来一条。开机不去抢——那时系统的
     * 无障碍服务本来就还没起来，写了也会被覆盖。
     */
    class Receiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
            val pending = goAsync()
            Thread({
                try {
                    heal(context, force = true)
                } finally {
                    pending.finish()
                }
            }, "condense-a11y-keeper").start()
        }
    }
}

/**
 * [A11yKeeper] 的判断逻辑，与 Android 隔开，好在 JVM 单测里跑。
 *
 * `ENABLED_ACCESSIBILITY_SERVICES` 是 `包名/类名`（或 `包名/.短类名`）用 `:` 连起来的串。
 * 所有编辑都只增删**我们那一条**，其它条目原样保留：写坏了会把用户其它无障碍应用
 * 一起关掉（S228 现场踩过：`settings put` 里混进一条无效条目，整串变 null）。
 */
class A11yKeeperPlan(private val pkg: String, private val cls: String) {

    enum class Step { NONE, ADD, REBIND }

    private val me = "$pkg/$cls"
    private var unboundSince = NEVER
    private var heldSince = NEVER
    private var writes = 0
    private var nextAt = 0L

    /**
     * 此刻该做什么。
     *
     * @param on 用户想不想保活（App 里的标记）
     * @param granted 有没有 `WRITE_SECURE_SETTINGS`
     * @param list `ENABLED_ACCESSIBILITY_SERVICES` 的原样内容
     * @param connected 我们的服务是不是真被系统绑着
     * @param now `SystemClock.elapsedRealtime()`
     */
    fun next(on: Boolean, granted: Boolean, list: String?, connected: Boolean, now: Long): Step {
        if (!on) {
            unboundSince = NEVER
            heldSince = NEVER
            writes = 0
            nextAt = 0L
            return Step.NONE
        }
        if (connected) {
            unboundSince = NEVER
            if (heldSince == NEVER) heldSince = now
            // 稳定绑了一段时间：说明之前掉线不是有人在跟我们拉锯，退避从头算。
            if (now - heldSince >= STABLE_MS) {
                writes = 0
                nextAt = 0L
            }
            return Step.NONE
        }
        heldSince = NEVER
        if (!granted) {
            unboundSince = NEVER
            return Step.NONE
        }
        val step = if (!listed(list)) {
            Step.ADD
        } else {
            if (unboundSince == NEVER) unboundSince = now
            // 在列表里却还没绑上：可能系统正在绑（正常要几百毫秒），
            // 也可能它已经放弃了。等够 [UNBOUND_MS] 还不行才算「放弃」。
            if (now - unboundSince < UNBOUND_MS) return Step.NONE
            Step.REBIND
        }
        if (now < nextAt) return Step.NONE
        writes = (writes + 1).coerceAtMost(8)
        nextAt = now + backoff(writes)
        unboundSince = NEVER
        return step
    }

    /** 这一串里有没有我们（认全名也认 `包名/.短类名`）。 */
    fun listed(list: String?): Boolean = list.orEmpty().split(':').any(::ours)

    /** 把 [list] 补上我们（已经在里面就原样返回）。 */
    fun withMe(list: String?): String = when {
        listed(list) -> list.orEmpty()
        list.isNullOrEmpty() -> me
        else -> "$list:$me"
    }

    /** 把 [list] 里的我们摘掉，其余条目原样保留。 */
    fun withoutMe(list: String?): String =
        list.orEmpty().split(':').filterNot(::ours).joinToString(":")

    private fun ours(entry: String): Boolean {
        val e = entry.trim()
        val slash = e.indexOf('/')
        if (slash <= 0 || e.substring(0, slash) != pkg) return false
        val c = e.substring(slash + 1)
        return c == cls || (c.startsWith('.') && pkg + c == cls)
    }

    companion object {
        private const val NEVER = Long.MIN_VALUE

        /** 在列表里但没绑上超过这么久：系统不会自己绑了。 */
        const val UNBOUND_MS = 10_000L

        /** 绑住超过这么久：下一次掉线重新从头退避。 */
        const val STABLE_MS = 60_000L

        private const val FIRST_WAIT_MS = 5_000L
        private const val MAX_WAIT_MS = 10 * 60_000L

        /** 连续第 [n] 次写之后隔多久：5s、10s、20s…… 最多 10 分钟。 */
        fun backoff(n: Int): Long = minOf(FIRST_WAIT_MS shl (n - 1).coerceIn(0, 7), MAX_WAIT_MS)
    }
}
