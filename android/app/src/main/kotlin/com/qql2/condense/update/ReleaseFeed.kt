package com.qql2.condense.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.net.HttpURLConnection
import java.net.URL

/**
 * 发布页上的「最新一版」是什么。
 *
 * ## 为什么要一个公开仓库放 APK
 *
 * 代码仓库（qql2/condense）是 **private**，而 GitHub 的 release asset 对私有仓库
 * **不提供匿名下载**——任何匿名 GET 都会 404。所以 APK 另发在一个只放产物的
 * **public** 仓库（[OWNER]/[REPO]）里：代码仍然私有，下载不需要 token，
 * 也就没有「把 PAT 打进 APK」那种既泄密又会过期的做法。
 *
 * ## 版本怎么认
 *
 * [versionCode] 是判定「谁更新」的唯一依据（分钟级时间戳，单调递增，回退提交也不会变小）。
 * 它在 release 正文里以 `versionCode: 1234` 一行出现（见 scripts/release.sh 生成的正文）。
 * 解析不到时退回 0，由 [UpdateCenter] 改按 versionName 的三段数字比较——
 * 两条路都单调，只是 versionCode 更准（同一提交多次构建时它还会继续涨）。
 */
data class ReleaseInfo(
    /** 给人看的版本名，如 0.1.872 */
    val versionName: String,
    /** 给系统看的版本码；0 表示发布正文里没写 */
    val versionCode: Int,
    /** APK 资产的直链（匿名可下） */
    val apkUrl: String,
    val apkName: String,
    /** 资产字节数；0 表示不知道（GitHub 偶尔不给 size 时） */
    val apkSize: Long,
    /** 发布说明（正文） */
    val notes: String,
    /** 给人看的发布页地址（浏览器打开用） */
    val pageUrl: String,
)

object ReleaseFeed {

    /** 只放产物的公开仓库：代码仍是 private，APK 匿名可下。 */
    const val OWNER = "qql2"
    const val REPO = "condense-releases"

    private const val TIMEOUT_MS = 15_000

    /**
     * 拉「最新」一次。
     *
     * 返回 [Result] 而不是抛异常：调用方在 UI 线程上，失败要变成一行可见的状态，
     * 不是一次崩溃。`Result.success(null)` 表示「仓库里还没有任何发布」——
     * 这和「网络不通」必须分开显示，否则第一次发布前用户永远看到的是「检查失败」。
     */
    suspend fun latest(): Result<ReleaseInfo?> = withContext(Dispatchers.IO) {
        runCatching {
            val api = "https://api.github.com/repos/$OWNER/$REPO/releases/latest"
            val text = httpGet(api)
            if (text == null) return@runCatching null
            parse(text)
        }
    }

    private fun parse(text: String): ReleaseInfo? {
        val root = Json.parseToJsonElement(text).jsonObject
        // 没有发布时 GitHub 返回的是 {"message":"Not Found"}，走不到这里（404 已在上层转 null）
        val tag = root["tag_name"]?.jsonPrimitive?.contentOrNullSafe() ?: return null
        val versionName = tag.trim().removePrefix("v").removePrefix("V")
        val body = root["body"]?.jsonPrimitive?.contentOrNullSafe().orEmpty()
        val htmlUrl = root["html_url"]?.jsonPrimitive?.contentOrNullSafe().orEmpty()

        val assets = root["assets"]?.jsonArray ?: return null
        val apk = assets
            .map { it.jsonObject }
            .firstOrNull { (it["name"]?.jsonPrimitive?.contentOrNullSafe() ?: "").endsWith(".apk", true) }
            ?: return null
        val apkName = apk["name"]?.jsonPrimitive?.contentOrNullSafe().orEmpty()
        val apkUrl = apk["browser_download_url"]?.jsonPrimitive?.contentOrNullSafe() ?: return null
        val size = apk["size"]?.jsonPrimitive?.longOrNull ?: 0L

        return ReleaseInfo(
            versionName = versionName,
            versionCode = versionCodeOf(body),
            apkUrl = apkUrl,
            apkName = apkName,
            apkSize = size,
            notes = body,
            pageUrl = htmlUrl,
        )
    }

    /** 正文里找 `versionCode: 1234`（允许 markdown 包一层 `-`、`*` 或代码符号）。 */
    private fun versionCodeOf(body: String): Int {
        val m = Regex("""versionCode\s*[:：]\s*(\d{1,10})""").find(body) ?: return 0
        return m.groupValues[1].toIntOrNull() ?: 0
    }

    /**
     * GET 一个 URL 的正文。404 返回 null（= 还没有发布），其它非 2xx 直接抛。
     *
     * 必须带 User-Agent：api.github.com 对无 UA 的请求返回 403，
     * 而在 App 里 403 会被显示成「检查失败」，很难看也很难查。
     */
    private fun httpGet(url: String): String? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            requestMethod = "GET"
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", "condense-android")
        }
        try {
            val code = conn.responseCode
            if (code == 404) return null
            if (code !in 200..299) {
                throw IllegalStateException("GitHub 返回 $code")
            }
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    // kotlinx.serialization 里 JsonPrimitive.content 对 JsonNull 会抛，这里统一收成 null
    private fun JsonElement.contentOrNullSafe(): String? = runCatching {
        jsonPrimitive.content.takeIf { it.isNotEmpty() && it != "null" }
    }.getOrNull()

    @Suppress("unused")
    private fun JsonElement.intOrNullSafe(): Int? = runCatching { jsonPrimitive.intOrNull }.getOrNull()
}