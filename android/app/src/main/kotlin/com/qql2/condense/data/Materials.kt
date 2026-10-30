package com.qql2.condense.data

import android.content.Context
import java.io.File

/**
 * 原材料（S10-6）：`<知识库根> 的 raw 目录里每篇 .md`。
 *
 * 与 PC 端同一套布局：`raw/` 放原文，`nodes/` 放编译出来的节点。**文件名就是材料的身份**
 * （Web 端的原话：导入后别改名），所以这里一律以文件名为 key，不看内容。
 *
 * 「已提取」用**标记文件**（`raw/.extracted/<文件名>`）而不是把状态写进原文：
 * 原文是用户的，一个字节都不该被我们改；而标记丢了最多重提取一次（花钱，但不错）。
 */
object Materials {

    fun rawDir(context: Context): File = File(LibraryRoot.root(context), "raw")

    fun file(context: Context, name: String): File = File(rawDir(context), name)

    /** 材料名 → 是否提取过。目录不存在时返回空。 */
    fun list(context: Context): List<Material> {
        val dir = rawDir(context)
        val marks = File(dir, MARK_DIR)
        val names = (dir.list() ?: emptyArray())
            .filter { it.endsWith(".md") || it.endsWith(".txt") }
            .sorted()
        return names.map { n ->
            Material(
                name = n,
                bytes = File(dir, n).length(),
                extracted = File(marks, n).exists(),
            )
        }
    }

    data class Material(val name: String, val bytes: Long, val extracted: Boolean)

    /**
     * 收一份材料。**同名跳过不覆盖**——和导入节点同一条纪律：
     * 覆盖等于悄悄换掉别人已经提取过的依据，引文会集体失效。
     */
    fun put(context: Context, name: String, text: String): String? {
        val dir = rawDir(context)
        if (!dir.isDirectory && !dir.mkdirs()) return "建不了目录：${dir.absolutePath}"
        val f = File(dir, safeName(name))
        if (f.exists()) return "已有同名材料"
        // 单篇上限 2MB：和 Web 端一致（提示词要塞下全文，模型也读不完更大的）
        if (text.toByteArray(Charsets.UTF_8).size > MAX_BYTES) return "超过 2MB"
        f.writeText(text)
        return null
    }

    fun markExtracted(context: Context, name: String) {
        val marks = File(rawDir(context), MARK_DIR)
        if (!marks.isDirectory) marks.mkdirs()
        File(marks, name).writeText("ok")
    }

    /** 移走一份材料：**归档不删除**（和清除图谱同一条纪律，可找回）。 */
    fun archive(context: Context, name: String): String? {
        val dir = rawDir(context)
        val f = File(dir, name)
        if (!f.exists()) return "文件不在了"
        val arch = File(dir, ARCHIVE_DIR)
        if (!arch.isDirectory) arch.mkdirs()
        val target = File(arch, name)
        return if (f.renameTo(target)) null else "移动失败"
    }

    /** 文件名只做最小净化：去掉路径分隔符与控制字符。 */
    fun safeName(name: String): String = name
        .substringAfterLast('/')
        .filter { !it.isISOControl() && it != '/' && it != '\\' }
        .trim()
        .ifEmpty { "material.md" }

    const val MARK_DIR = ".extracted"
    const val ARCHIVE_DIR = ".archive"
    const val MAX_BYTES = 2 * 1024 * 1024
}
