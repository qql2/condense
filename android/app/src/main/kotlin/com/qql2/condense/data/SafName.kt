package com.qql2.condense.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns

/**
 * 从系统文件选择器拿到的名字（S37）。
 *
 * ## 这里踩过一个坑，代价是「选 .md 文件报错」
 *
 * 原来用 `uri.lastPathSegment` 当文件名。在 SAF 里那是**provider 的内部 id**，
 * 不是文件名：
 *  - 下载目录的文件 → `msf:1000000184`
 *  - 某些网盘 → `document/12345`
 *
 * 于是所有文件都被判成「不是 .md/.txt」，一个也导不进来。
 * 正确做法是查 `OpenableColumns.DISPLAY_NAME`——那才是文件管理里显示的那个名字。
 *
 * ## 扩展名大小写
 *
 * Windows / 微信传过来的文件常常是 `.MD`、`.Markdown`。原来的 `endsWith(".md")`
 * 区分大小写，这类文件同样全被拒。凡是**读得懂的文字文件**都该收，
 * 名字统一成小写扩展名再落盘——文件名是材料的身份，不能今天 `A.MD` 明天 `A.md` 各存一份。
 */
object SafName {

    /** 用户看到的文件名。查不到就退到路径末段，再不行给个占位。 */
    fun displayName(ctx: Context, uri: Uri): String? {
        val queried = runCatching {
            ctx.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null, null, null,
            )?.use { c ->
                if (c.moveToFirst() && c.columnCount > 0 && !c.isNull(0)) c.getString(0) else null
            }
        }.getOrNull()
        if (!queried.isNullOrBlank()) return queried
        val seg = runCatching { uri.lastPathSegment }.getOrNull() ?: return null
        return seg.substringAfterLast('/').ifBlank { null }
    }

    /**
     * 收成材料名。**收不了就返回 null**（调用方负责说清「只收 .md / .txt」）。
     *
     * 认：`.md`、`.markdown`、`.txt`（大小写都不敏感）。
     */
    fun materialName(raw: String?): String? {
        val base = raw.orEmpty()
            .trim()
            .substringAfterLast('/')
            .substringAfterLast('\\')
        if (base.isBlank()) return null
        val lower = base.lowercase()
        return when {
            lower.endsWith(".markdown") -> base.dropLast(".markdown".length) + ".md"
            lower.endsWith(".md") -> base.dropLast(".md".length) + ".md"
            lower.endsWith(".txt") -> base.dropLast(".txt".length) + ".txt"
            else -> null
        }
    }
}
