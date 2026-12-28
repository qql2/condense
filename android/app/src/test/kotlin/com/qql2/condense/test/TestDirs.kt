package com.qql2.condense.test

import java.io.File
import java.nio.file.Files

/**
 * 单测的临时目录。
 *
 * S268 的两件事，都是本机跑单测时踩出来的：
 *
 * 1. `File.createTempFile(prefix, "").delete().mkdirs()` 在这个环境里会**假失败**——
 *    delete 返回 true、mkdirs 返回 false、目录并不存在，于是所有要写盘的测试一起红叉。
 *    改用 `Files.createTempDirectory`，一步到位。
 * 2. 更狠的一条：本机的临时目录（`E:\Temp`）和仓库目录都处在同步/备份工具的监视下，
 *    刚写完的文件被删掉之后会被**立刻拉回来**——`File.delete()` 返回 true，文件却还在。
 *    这种情况下「清空后读回空串」这类断言必然红，而且红得莫名其妙（代码是对的）。
 *
 * 所以这里不硬编码路径，而是**先自检再选目录**：写下探针文件、删掉、确认真的没了，
 * 才算这个目录能用来跑写盘测试。哪个都不行才退回系统临时目录（至少能跑，报错也看得见）。
 */
object TestDirs {

    /** 探针要试的基准目录，按优先级。 */
    private val candidates: List<File>
        get() = listOfNotNull(
            // 用户级临时目录：本机实测这里删得干净（E:\Temp 与仓库目录都被同步/接管了）
            System.getenv("LOCALAPPDATA")?.let { File(it, "Temp\\condense-qa") },
            System.getProperty("user.dir")?.let { File(it, "build/qa-tmp") },
            System.getProperty("java.io.tmpdir")?.let { File(it) },
        )

    /**
     * 本机文件系统能不能真的删文件。
     *
     * 有些环境（本机就是：装了同步盘 + 文件过滤驱动）会让删除请求**返回成功但文件还在**，
     * 连 cmd / PowerShell 子进程都一样。这种环境下「删完再断言不存在」的测试必然假红，
     * 所以那几个测试用 `Assume.assumeTrue(TestDirs.canDeleteFiles)` 跳过，
     * 而不是把红叉挂在代码上——红叉要指向代码，不能指向机器。
     */
    val canDeleteFiles: Boolean by lazy { picked != null }

    private val picked: File? by lazy { candidates.firstOrNull { usable(it) } }

    private val base: File by lazy {
        val hit = picked
        if (hit == null) {
            // 走到这里说明这台机器的文件系统在"删了又回来"，测试结果不可信，先喊一声
            println("[TestDirs] 没有找到能可靠删除文件的临时目录，退回系统临时目录；写盘类断言可能假红")
            File(System.getProperty("java.io.tmpdir") ?: ".")
        } else {
            hit
        }
    }

    /**
     * 这个目录能不能真的删文件。
     *
     * 只看 `canWrite()` 没用——同步工具不改权限，只在你删完之后把文件放回来。
     * 而且**必须在子目录里试**：本机的坑正是「根目录删得掉、新建的子目录里删不掉」，
     * 只测根目录会得出错误结论。
     */
    private fun usable(dir: File): Boolean = runCatching {
        if (!dir.isDirectory && !dir.mkdirs()) return@runCatching false
        val sub = Files.createTempDirectory(dir.toPath(), "probe-").toFile()
        val probe = File(sub, "x.txt")
        val wrote = runCatching { probe.writeText("x") }.isSuccess && probe.isFile
        val gone = wrote && runCatching { probe.delete() }.getOrDefault(false) && !probe.exists()
        runCatching { probe.delete() }
        runCatching { sub.delete() }
        gone
    }.getOrDefault(false)

    fun tempDir(prefix: String): File = Files.createTempDirectory(base.toPath(), prefix).toFile()

    fun tempDir(prefix: String, vararg subdirs: String): File {
        val root = tempDir(prefix)
        subdirs.forEach { File(root, it).mkdirs() }
        return root
    }
}