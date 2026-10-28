package com.qql2.condense.chat

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.File

/**
 * 对话所需的配置：接口地址 / Key / 模型。
 *
 * **全部存在本机**（SharedPreferences），不上传、不进 git。
 * 用户要「手机独立使用」，所以 key 必须随身带，而不是每次去 PC 上取。
 *
 * 默认地址是 PC 端一直在用的那个网关（`src/extract.rs` 的 BASE_URL），
 * 模型是 `deepseek-flash`——和 PC 端同一个，这样两边的回答风格不会突然变。
 */
data class ChatConfig(
    val endpoint: String,
    val apiKey: String,
    val model: String,
) {
    val configured: Boolean get() = apiKey.isNotBlank() && endpoint.isNotBlank()
}

object ChatSettings {
    private const val PREFS = "condense-chat"
    private const val K_ENDPOINT = "endpoint"
    private const val K_KEY = "api_key"
    private const val K_MODEL = "model"

    const val DEFAULT_ENDPOINT = "https://www.packyapi.ai/v1/chat/completions"
    const val DEFAULT_MODEL = "deepseek-flash"

    fun load(ctx: Context): ChatConfig {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = p.getString(K_KEY, "").orEmpty()
        return ChatConfig(
            endpoint = p.getString(K_ENDPOINT, DEFAULT_ENDPOINT).orEmpty().ifBlank { DEFAULT_ENDPOINT },
            // 偏好里没有 key 时，看一眼开发用的文件（见 devKey）
            apiKey = key.ifBlank { devKey(ctx) },
            model = p.getString(K_MODEL, DEFAULT_MODEL).orEmpty().ifBlank { DEFAULT_MODEL },
        )
    }

    fun save(ctx: Context, cfg: ChatConfig) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(K_ENDPOINT, cfg.endpoint.trim())
            .putString(K_KEY, cfg.apiKey.trim())
            .putString(K_MODEL, cfg.model.trim())
            .apply()
    }

    /**
     * 开发期用的 key 文件：`filesDir/dev_apikey.txt`，第一行是 key。
     *
     * 存在的理由很实际：自动化验证要在模拟器里跑真请求，而 `adb shell input text`
     * 敲一个几十位的 key 既慢又容易错。这个文件在 App 私有目录里，只有 `run-as`（debug 包）
     * 或用户自己 root 才读得到，不是对外暴露的口子。
     * **正式版应该删掉这条兜底**——写在这里提醒未来的自己。
     */
    private fun devKey(ctx: Context): String = runCatching {
        val f = File(ctx.filesDir, "dev_apikey.txt")
        if (!f.isFile) "" else f.readLines().firstOrNull()?.trim().orEmpty()
    }.getOrDefault("")
}

/** 有没有可用网络。判 `VALIDATED`：连上了但验证不过（酒店 wifi 登录页）不算有网。 */
fun isOnline(ctx: Context): Boolean = runCatching {
    val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}.getOrDefault(false)
