package com.qql2.condense.data

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

/**
 * 厂商后台管控的入口（S162）。
 *
 * ## 为什么 AOSP 的白名单不够
 *
 * S57 的结论是「把应用加进电池优化白名单就能后台跑完」。这套结论在 AOSP 与
 * ColorOS 上成立，在 vivo 上**不成立**——2026-12-11 在 vivo V2408A
 * （Funtouch 15 / Android 15）上的实测：
 *
 * ```
 * dumpsys deviceidle whitelist   → user,com.qql2.condense,10620   （已在白名单）
 * dumpsys activity services      → ExtractService isForeground=true（前台服务在）
 * dumpsys wifi                   → WifiLock{condense:extract}    （Wi-Fi 锁在）
 * 息屏 3 分钟后 dumpsys power    → PARTIAL_WAKE_LOCK 'condense:extract' DISABLED mIsFrozen
 *                                  mWakeLockSummary=0x0 / Suspend Blockers ref count=0
 * /proc/<pid>/stat               → utime/stime 连续 11 分钟零增长
 * ```
 *
 * 也就是说：**Doze 白名单、前台服务、CPU 锁、Wi-Fi 锁四层全在，系统仍然把
 * 这盏 CPU 锁标成 DISABLED，把进程挂在 freezer 里，CPU 一次都不调度。**
 * 这不是应用的 bug，是厂商在 AOSP 之外又加了一层「后台高耗电管理」，
 * 而那一层没有 API 可读、没有 API 可写，只能由用户在系统设置里手工放行。
 *
 * 所以这里能做的只有两件事：
 *  1. 把用户**准确**送到那个页面（不同 ROM 的入口完全不同，送错页面等于没送）；
 *  2. 在提示里写清楚要开哪个开关，而不是笼统说「忽略电池优化」——
 *     用户按那句话去开了，问题依然在，这比不提示更糟。
 *
 * 所有跳转都包 runCatching 且逐个兜底：这些组件名是厂商私有实现，
 * 跨版本、跨机型随时会变，解析不到就往下退，最后退到应用详情页。
 */
object VendorKeepAlive {

    /** vivo / iQOO 系的品牌标识。BBK 是 vivo 的母公司代号，部分机型只报这个。 */
    private val VIVO_BRANDS = listOf("vivo", "iqoo", "bbk")

    /** 厂商在 AOSP 之外另加了一层后台管控的品牌 → 那一层的名字，用于文案。 */
    private fun vendorName(): String? {
        val brand = (Build.BRAND + " " + Build.MANUFACTURER).lowercase()
        return when {
            VIVO_BRANDS.any { brand.contains(it) } -> "vivo"
            brand.contains("oppo") || brand.contains("realme") || brand.contains("oneplus") ->
                "ColorOS"
            brand.contains("xiaomi") || brand.contains("redmi") -> "MIUI"
            brand.contains("huawei") || brand.contains("honor") -> "EMUI"
            else -> null
        }
    }

    /**
     * 这台手机是否存在「AOSP 白名单之外」的第二层管控。
     *
     * 值不值得为它多提示一句话，取决于这个判断：在没有第二层管控的机器上
     * （Pixel、AOSP 类），白名单开了就真的开了，再让用户去翻设置是骚扰。
     */
    fun hasVendorLayer(): Boolean = vendorName() != null

    /** 厂商那一层的名字，写进提示文案里用。没有第二层时返回 null。 */
    fun vendorLayerName(): String? = vendorName()

    /**
     * 打开「允许后台高耗电 / 后台耗电管理」，也就是 vivo 那第二层开关。
     *
     * ## S166：这个函数原来是错的，真机上点了只会弹空框
     *
     * 上一版塞了四个厂商私有入口，全部在真机（vivo PD2408 / Funtouch 15 / Android 15）
     * 上实测过，逐个都不通：
     *
     * | 入口 | 实测结果 |
     * | --- | --- |
     * | 隐式 action `com.vivo.abe.highpower.search.powermanageractivity` | 无处理者，resolve 到 `intentresolver/ResolverActivity`（match=0x0）→ 弹出「打开方式：没有应用可执行此操作」 |
     * | `com.vivo.abe/...ExcessivePowerManagerActivity` | `SecurityException`：requires `com.vivo.abe.permission.action.openhpactivity`（系统私有权限，第三方申请不到） |
     * | `com.iqoo.powersaving/...ExcessivePowerManagerActivity` | 同上，`SecurityException` |
     * | `com.iqoo.powersaving/...BackgroundHighUsageActivity` | 同上 |
     *
     * 注意前两个的差别很阴：**能解析**不等于**打得开**。解析只说明组件存在，
     * 启动时还有一道权限闸。所以现在的判据是「解析到非 Resolver 的处理者」
     * 并且「startActivity 不抛异常」，两道都过才算成功。
     *
     * 真正能用的是标准 action `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`：
     * vivo 把它落到 `com.android.settings/.Settings$AppBatteryUsageActivity`
     * ——「应用耗电管理」列表，点进「凝结」就是那个「允许后台高耗电」开关。
     * 厂商把官方标准入口重定向到了自家页面，这条路反而是通的。
     *
     * @return 是否成功把用户送到某个页面
     */
    fun openHighPowerSettings(ctx: Context): Boolean {
        val candidates = listOf(
            // 标准入口；vivo 会重定向到自家的「应用耗电管理」，实测可打开。
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            // 少数 ROM 不走重定向，直接给「高耗电应用」列表。
            ComponentName(
                "com.android.settings",
                "com.android.settings.Settings\$HighPowerApplicationsActivity",
            ).let { explicit(it) },
        )
        if (launchFirst(ctx, candidates)) {
            Diagnostics.append("keepalive 已跳转后台耗电管理页")
            return true
        }
        // 不在这里兜底到应用详情页——调用方还要先试「自启动管理」（vivo 上实测能打开），
        // 兜底交给最外层的 openBatterySettings 统一收口。
        Diagnostics.append("keepalive 后台耗电管理页打不开")
        return false
    }

    /** 打开「自启动管理」：有些 ROM 只有这个开关拦后台，两个页面常常要一起开。 */
    fun openAutoStartSettings(ctx: Context): Boolean {
        val candidates = listOf(
            Intent("com.iqoo.secure.BGSTARTUPMANAGER"),
            ComponentName(
                "com.vivo.permissionmanager",
                "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
            ).let { explicit(it) },
        )
        if (launchFirst(ctx, candidates)) {
            Diagnostics.append("keepalive 已跳转自启动管理页")
            return true
        }
        return false
    }

    /**
     * AOSP 的「忽略电池优化」系统弹窗。
     *
     * 已经是白名单时这个弹窗会被系统直接拒掉（因为没有可申请的权限），
     * 所以调用方应当在 [isInBatteryWhitelist] 为 false 时才走这里。
     */
    fun openBatteryOptimization(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        val req = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${ctx.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // S166：同样先解析再启动。已经在白名单里时这个 action 会解析成功、但系统
        // 打开的是没有可申请项的空页面（部分 ROM 干脆弹空选择器），所以这一步
        // 只在「还没进白名单」时才有意义——调用方已按这个前提分流。
        if (handlers(ctx.packageManager, req).isNotEmpty()) {
            if (runCatching { ctx.startActivity(req) }.isSuccess) return true
        }
        // 部分 ROM 没有这个直达入口，退到应用详情页让用户自己找「电池」。
        return openAppDetails(ctx)
    }

    /**
     * 「切后台会断」这件事，在这台机器上到底该让用户做什么。
     *
     * 三种机器三种说法，**不能统一成一句「忽略电池优化」**：
     * - 不在白名单：先去开白名单，这是所有 ROM 的第一步；
     * - 在白名单但厂商还有第二层（vivo 实测就是这种）：白名单已经开了、问题仍在，
     *   必须再开「后台高耗电」，否则用户会以为自己在按提示做、实际毫无作用；
     * - 在白名单且没有第二层：没别的可做，如实说。
     */
    fun cutFixAdvice(inBatteryWhitelist: Boolean): String {
        val vendor = vendorLayerName()
        return when {
            !inBatteryWhitelist ->
                "把「凝结」加进电池优化白名单，不然切后台就会断"
            vendor == "vivo" ->
                "这台是 vivo：光加电池优化白名单不够（实测白名单里仍会被冻结）。" +
                    "还要去「设置 → 电池 → 后台耗电管理」里把「凝结」设为「允许后台高耗电」，" +
                    "并在「i管家 → 应用管理 → 自启动」里打开它"
            vendor != null ->
                "这台是 $vendor：在电池设置里把「凝结」的后台运行/自启动一并允许"
            else ->
                "已经在电池优化白名单里了；如果还断，检查系统的「后台限制」是否被设成「受限」"
        }
    }

    /** 是否已在 AOSP 的 Doze 白名单里（低版本一律视为在，避免反复提示）。 */
    fun isInBatteryWhitelist(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        val pm = ctx.getSystemService(PowerManager::class.java) ?: return true
        return runCatching { pm.isIgnoringBatteryOptimizations(ctx.packageName) }.getOrDefault(true)
    }

    private fun explicit(cn: ComponentName) = Intent().setComponent(cn)

    /**
     * 按顺序试，第一个**确实打开了**的就停；全部失败返回 false。
     *
     * ## 为什么必须先 resolveActivity 再 startActivity（S166）
     *
     * 原来判成功的依据是「startActivity 没抛异常」。这个判据在 vivo 上是错的：
     * 一个没有任何应用能接的隐式 Intent，系统**不抛 ActivityNotFoundException**，
     * 而是弹一个空的「打开方式 —— 没有应用可执行此操作」选择器。startActivity 正常
     * 返回 → 代码以为跳成了 → 直接 return，后面几个真能用的显式组件一个都没试到。
     * 用户看到的就是「点了引导，弹个空框，引导了个啥」。
     *
     * 所以先问清楚「有没有人能接」：解析不到就跳过这个候选，绝不 launcher 那一枪。
     * 这样最差的结果是「什么都没弹」，而不是「弹一个空洞的对话框」——再由
     * [openHighPowerSettings] 的兜底把用户送到一定有界面的地方。
     */
    private fun launchFirst(ctx: Context, candidates: List<Intent>): Boolean {
        val pm = ctx.packageManager
        for (i in candidates) {
            val intent = i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (handlers(pm, intent).isEmpty()) continue
            val ok = runCatching { ctx.startActivity(intent) }.isSuccess
            if (ok) return true
        }
        return false
    }

    /**
     * 这个 Intent 有没有**真正的**处理者。
     *
     * 只判断 `resolveActivity(...) != null` 是不够的（S166 真机回归）：没有任何应用
     * 能接时，系统返回的不是 null，而是 `com.android.intentresolver/.ResolverActivity`
     * ——「打开方式」那个空选择器本身就是「处理者」。拿它当成功，照样会弹空框。
     * 所以这里把选择器自己从结果里剔掉，剩下的才算数。
     */
    private fun handlers(pm: android.content.pm.PackageManager, intent: Intent): List<android.content.pm.ResolveInfo> =
        runCatching { pm.queryIntentActivities(intent, 0) }
            .getOrDefault(emptyList())
            .filterNot { it.activityInfo.packageName == "android" || it.activityInfo.name.endsWith("ResolverActivity") }

    /**
     * 最后的兜底：应用详情页。每台 Android 都有，一定打得开。
     *
     * 到这一步说明厂商那几个私有页面在这台机器上都解析不到（ROM 改了包名、
     * 或者那个 Activity 被删了）。与其静默无反应，不如把人送到详情页，
     * 让他从「电池 / 耗电管理」里自己找——至少是个能操作的地方。
     */
    fun openAppDetails(ctx: Context): Boolean = runCatching {
        ctx.startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${ctx.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }.isSuccess
}
