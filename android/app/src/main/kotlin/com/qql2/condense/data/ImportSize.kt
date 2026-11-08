package com.qql2.condense.data

import java.io.InputStream

/**
 * 导入前的**体积闸**（S111）。
 *
 * 内核 `materials::put` 本来就有 2MB 上限，但那条闸在**读完文件之后**才生效：
 * 界面先把整个文件 `readBytes()` 读进内存，再交给内核判超限。
 * 用户在文件选择器里点错一个大文件（几十上百 MB 的日志、PDF 改名成 .txt，
 * 或者微信传过来的整本电子书），这一步就是一次 OOM —— 应用直接崩，
 * 而且崩在导入回调里，用户连「为什么不让我导」都看不到。
 *
 * 所以：先看 statSize（不读内容），超限直接拒；拿不到大小的（provider 不报），
 * 退化成**限量读取**——最多读 MAX_BYTES + 1 个字节，多一个就判超限。
 */
object ImportSize {

    /** 与内核 `core/src/materials.rs` 的 MAX_BYTES 保持一致（2MB）。 */
    const val MAX_BYTES: Long = 2L * 1024 * 1024

    /** 已知大小：明显超限就别读了。返回 null = 可以读。 */
    fun rejectIfTooBig(sizeBytes: Long): String? =
        if (sizeBytes > MAX_BYTES) "超过 2MB（${human(sizeBytes)}）" else null

    /**
     * 不知道该多大时的兜底读法。**超限返回 null**，绝不把整个大文件读进内存。
     */
    fun readText(ins: InputStream, max: Long = MAX_BYTES): String? {
        val buf = ByteArray(64 * 1024)
        val out = java.io.ByteArrayOutputStream()
        var total = 0L
        while (true) {
            val n = ins.read(buf)
            if (n <= 0) break
            total += n
            if (total > max) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray().toString(Charsets.UTF_8)
    }

    fun human(bytes: Long): String = when {
        bytes >= 1024L * 1024 -> String.format("%.1fMB", bytes / 1048576.0)
        bytes >= 1024L -> "${bytes / 1024}KB"
        else -> "${bytes}B"
    }
}
