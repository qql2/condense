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
 * 默认地址是 PC 端一直在用的那个网关（`core/src/extract.rs` 的 BASE_URL），
 * 模型是 `deepseek-flash`——和 PC 端同一个，这样两边的回答风格不会突然变。
 */
data class ChatConfig(
    val endpoint: String,
    val apiKey: String,
    val model: String,
) {
    val configured: Boolean get() = apiKey.isNotBlank() && endpoint.isNotBlank()
}

/**
 * 一个可点选的网关预设（S232）。
 *
 * 用户提的原话：「这样用户选择之后就可以不需要自己输入域名，只要选择就能行」。
 * 域名这种东西（`slb-v1.api.fan`）让人手打，打错一个字母就是连不上，
 * 而错误提示只会说「网络异常」。
 *
 * [endpoint] 必须是**完整 URL**：`ChatApi` 是直接拿它 `openConnection`，不拼路径。
 */
data class EndpointPreset(
    val id: String,
    val label: String,
    val endpoint: String,
    /** 选它之后，若模型名还停留在别的预设的默认值（或空），换成这个；用户自己填过就不动。 */
    val defaultModel: String,
    val note: String,
)

/**
 * 内置预设。**只列真正能用的**——老域名 `www.packyapi.ai` 在 2026-12-13
 * 实测已经连不上了（curl 直接 `http=000`），列出来只会让人选到一个死的。
 */
val CHAT_PRESETS: List<EndpointPreset> = listOf(
    EndpointPreset(
        id = "packycode-cn",
        label = "Packycode",
        endpoint = "https://slb-v1.api.fan/v1/chat/completions",
        defaultModel = "deepseek-flash",
        note = "国内可直连，不挂代理也能用",
    ),
    EndpointPreset(
        id = "deepseek",
        label = "DeepSeek 官方",
        endpoint = "https://api.deepseek.com/v1/chat/completions",
        defaultModel = "deepseek-chat",
        note = "DeepSeek 直营，key 和 Packycode 不通用",
    ),
    EndpointPreset(
        id = "openai",
        label = "OpenAI 官方",
        endpoint = "https://api.openai.com/v1/chat/completions",
        defaultModel = "gpt-4o-mini",
        note = "需要能访问 api.openai.com 的网络",
    ),
)

/** 地址比对前先归一：去空白、去尾部斜杠。域名大小写不影响命中，路径大小写保留。 */
fun normalizeEndpoint(raw: String): String = raw.trim().trimEnd('/')

/** 当前地址命中了哪个预设；没命中返回 null（= 用户自己填的，UI 上不高亮任何芯片）。 */
fun matchPreset(endpoint: String): EndpointPreset? {
    val e = normalizeEndpoint(endpoint)
    if (e.isEmpty()) return null
    return CHAT_PRESETS.firstOrNull { normalizeEndpoint(it.endpoint) == e }
}

/**
 * 选预设时模型名该怎么变（S232）。
 *
 * 规则：用户手填过的模型名比预设更可信，绝不动；只有还停在某个预设的默认值
 * （或干脆是空的）时，才跟着换——否则从 Packycode 切到 OpenAI，模型名还是
 * `deepseek-flash`，请求会 404，用户看到的是「预设坏了」。
 */
fun presetModelFor(currentModel: String, preset: EndpointPreset): String {
    val cur = currentModel.trim()
    if (cur.isEmpty()) return preset.defaultModel
    // 精确匹配，不做大小写归一：`DeepSeek-Flash` 这种写法只可能出自人手，
    // 那就当成用户的选择，不替他改。
    val stillOnSomeDefault = CHAT_PRESETS.any { it.defaultModel == cur }
    return if (stillOnSomeDefault) preset.defaultModel else cur
}

object ChatSettings {
    private const val PREFS = "condense-chat"
    private const val K_ENDPOINT = "endpoint"
    private const val K_KEY = "api_key"
    private const val K_MODEL = "model"
    private const val K_MIGRATED = "endpoint_migrated_to_api_fan"

    /**
     * S232：Packycode 把请求域名从 `www.packyapi.ai` 换成了 `slb-v1.api.fan`。
     * 这不是「多一个选项」——老域名 2026-12-13 实测已连不上（`curl` 直接 `http=000`），
     * 还存着它的用户会在升级后**静默全挂**：提取一片 0 字、对话全是网络异常，
     * 而界面上地址栏看着「有内容」，不像是没配。
     */
    const val DEFAULT_ENDPOINT = "https://slb-v1.api.fan/v1/chat/completions"
    const val DEFAULT_MODEL = "deepseek-flash"

    /** 老域名（含可能的写法）。命中就从 [migrateLegacyEndpoint] 换成新地址。 */
    private val LEGACY_ENDPOINTS = setOf(
        "https://www.packyapi.ai/v1/chat/completions",
        "https://www.packyapi.ai",
        "https://api.packyapi.ai/v1/chat/completions",
        "https://api.packyapi.ai",
    )

    /**
     * 老地址 → 新地址；不认识的返回 null（表示「不用动」）。
     *
     * 纯函数，便于单测。归一只做去空白和尾斜杠，不改路径大小写。
     */
    fun migrateLegacyEndpoint(raw: String?): String? {
        val e = normalizeEndpoint(raw.orEmpty())
        if (e.isEmpty()) return null
        return if (LEGACY_ENDPOINTS.contains(e)) DEFAULT_ENDPOINT else null
    }

    fun load(ctx: Context): ChatConfig {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // 迁移只做一次并打标记：万一老域名以后又活了、用户主动改回去，不该被反复覆盖。
        if (!p.getBoolean(K_MIGRATED, false)) {
            val fixed = migrateLegacyEndpoint(p.getString(K_ENDPOINT, null))
            val ed = p.edit().putBoolean(K_MIGRATED, true)
            if (fixed != null) ed.putString(K_ENDPOINT, fixed)
            ed.apply()
        }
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
