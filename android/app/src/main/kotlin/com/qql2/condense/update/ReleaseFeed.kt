package com.qql2.condense.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * 远端最新版的信息。
 *
 * [versionCode] 允许为 0：公开 Release 的 tag 只带得上 versionName，没有地方放
 * versionCode。拿不到时由 [UpdateCenter.isNewer] 退回三段版本名比较。
 */
data class ReleaseInfo(
    val versionName: String,
    val versionCode: Int,
    val apkUrl: String,
    val apkName: String,
    val apkSize: Long,
    /** GitHub 页面上给的 digest；拿不到时为空串，此时跳过校验而不是拒绝更新 */
    val apkSha256: String = "",
    val notes: String = "",
    val pageUrl: String = "",
)

/**
 * 从**公开**仓库 `qql2/condense-releases` 取最新版（S263）。
 *
 * ## 为什么刻意不用 api.github.com
 *
 * 第一版用的是 `GET /repos/{o}/{r}/releases/latest`，本机实测直接 403：
 * `API rate limit exceeded for <ip>`——匿名调用是**按 IP 算每小时 60 次**，
 * 出门在外共用出口 IP 的场景（机场代理、公司 NAT、运营商大内网）随时可能撞墙。
 * 更新功能在用户眼里「有时候能查有时候不能」，比没有更糟。
 *
 * 所以改成两步**网页端点**，它们不限流、不要 token：
 *
 * 1. `GET /releases/latest`（不跟随重定向）→ `Location: .../releases/tag/v0.1.871`，取 tag
 * 2. `GET /releases/expanded_assets/<tag>` → Release 页里那段资源列表的 HTML 片段，
 *    从中抓 `.apk` 的下载路径、显示名、以及 GitHub 算好的 sha256
 *
 * expanded_assets 是 Release 页面自己在前端用的片段接口，结构比整页 HTML 稳定得多
 * （不含导航、评论、侧栏）。万一哪天它变了，症状是「查不到更新」而不是「装了个坏包」，
 * 失败方向是安全的。
 */
object ReleaseFeed {

    const val OWNER = "qql2"
    const val REPO = "condense-releases"

    private const val BASE = "https://github.com/$OWNER/$REPO"
    private const val UA = "condense-android"

    private val apkHref = Regex("""href="(/[^"]*?/releases/download/[^"]*?\.apk)"""")
    private val apkLabel = Regex("""<span class="text-bold">\s*([^<]*?\.apk)\s*</span>""")
    private val shaDigest = Regex("""sha256:([0-9a-fA-F]{64})""")

    /** 查最新版。没有发布过任何版本时返回 `success(null)`，不是失败。 */
    suspend fun latest(): Result<ReleaseInfo?> = withContext(Dispatchers.IO) {
        runCatching { fetchLatest() }
    }

    private fun fetchLatest(): ReleaseInfo? {
        val tag = latestTag() ?: return null
        val html = httpText("$BASE/releases/expanded_assets/$tag")
        // expanded_assets 一格里一个资源；先按 Box-row 切块，再块内配对 href / 显示名 / 摘要，
        // 避免「取第 1 个 href + 第 1 个显示名」在遇到多个资源时错配。
        var fallback: ReleaseInfo? = null
        for (block in html.split("Box-row")) {
            if (!block.contains(".apk", ignoreCase = true)) continue
            val href = apkHref.find(block)?.groupValues?.get(1) ?: continue
            val name = apkLabel.find(block)?.groupValues?.get(1)?.trim()
                ?: href.substringAfterLast('/')
            val info = ReleaseInfo(
                versionName = tag.removePrefix("v"),
                versionCode = 0,
                apkUrl = "https://github.com$href",
                apkName = name,
                // expanded_assets 不给字节数；真实长度下载时从 content-length 拿，
                // 这里只用来做「进度条要不要走不确定态」的初值判断。
                apkSize = 0L,
                apkSha256 = shaDigest.find(block)?.groupValues?.get(1)?.lowercase().orEmpty(),
                notes = "",
                pageUrl = "$BASE/releases/tag/$tag",
            )
            // 优先挑名字像 APK 的那一个（将来若同时挂 apk 和 zip，不至于拿错）；
            // 没有就以第一个 .apk 兜底。
            if (info.apkName.endsWith(".apk", ignoreCase = true)) return info
            if (fallback == null) fallback = info
        }
        return fallback
    }

    /** 最新 tag。`/releases/latest` 是 302，不跟随——Location 头里就是答案。 */
    private fun latestTag(): String? {
        val conn = (URL("$BASE/releases/latest").openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 15_000
            instanceFollowRedirects = false
            setRequestProperty("User-Agent", UA)
        }
        try {
            val code = conn.responseCode
            val loc = conn.getHeaderField("Location").orEmpty()
            // 一个版本都没发过时，GitHub 会把 /releases/latest 送到 /releases（不带 tag）
            val tag = loc.substringAfterLast("/tag/", "")
            if (tag.isBlank() || tag.contains('/')) {
                if (code in 300..399 || code == 200) return null
                throw IllegalStateException("HTTP $code")
            }
            return tag
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private fun httpText(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", UA)
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            runCatching { conn.disconnect() }
        }
    }
}
