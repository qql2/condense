package com.qql2.condense.data

import android.content.Context

/**
 * 本机偏好（不是知识库的一部分，**不参与同步**）。
 *
 * 只放「打开 App 时应该恢复成什么样」这件事：
 *  - 上次停在哪个 Tab、脑图看的是哪个节点 —— 关掉再打开不该回到别的地方；
 *  - 外观（跟随系统 / 浅色 / 深色）；
 *  - 调试模式开关 —— 决定「手感」这类开发者页面要不要出现在 Tab 里。
 *
 * 为什么用 SharedPreferences 而不是 DataStore：这里全是几个标量、同步读一次就够，
 * 引入 DataStore 的协程与序列化成本换不来任何东西。而且**启动首帧就要读**，
 * 异步读会先画一帧默认状态再跳，反而更难看。
 *
 * 为什么不放在 `nodes/` 或知识库里：它是「这台手机的界面偏好」，
 * 电脑和手机的看法可以不同（比如手机上深色、电脑上浅色），同步过去只会打架。
 */
object AppPrefs {

    private const val FILE = "condense_app"

    private const val K_SCREEN = "last_screen"
    private const val K_CENTER = "last_center"
    private const val K_THEME = "theme_mode"
    private const val K_DEBUG = "debug_mode"

    private fun p(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /* ── 上次的界面位置 ── */

    fun lastScreen(ctx: Context): String? = p(ctx).getString(K_SCREEN, null)

    fun setLastScreen(ctx: Context, name: String) {
        p(ctx).edit().putString(K_SCREEN, name).apply()
    }

    fun lastCenter(ctx: Context): String? = p(ctx).getString(K_CENTER, null)

    /** 空串表示「用户把中心留空过」，与「没记录」区分开；调用方按需处理。 */
    fun setLastCenter(ctx: Context, title: String) {
        p(ctx).edit().putString(K_CENTER, title).apply()
    }

    /* ── 外观 ── */

    /** 存的是 [com.qql2.condense.ui.ThemeMode] 的枚举名，读不到就回落到跟随系统。 */
    fun themeName(ctx: Context): String = p(ctx).getString(K_THEME, null) ?: "SYSTEM"

    fun setThemeName(ctx: Context, name: String) {
        p(ctx).edit().putString(K_THEME, name).apply()
    }

    /* ── 调试模式 ── */

    fun debug(ctx: Context): Boolean = p(ctx).getBoolean(K_DEBUG, false)

    fun setDebug(ctx: Context, on: Boolean) {
        p(ctx).edit().putBoolean(K_DEBUG, on).apply()
    }
}
