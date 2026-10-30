package com.qql2.condense.data

import android.content.Context
import java.io.File
import java.security.MessageDigest

/**
 * 基线副本：每个节点「上次两端一致时」的原文。
 *
 * 三方合并必须知道**基线**，否则「这条陈述变了」分不清是我改的还是对方改的，
 * 只能二选一（Syncthing 只给两个版本，不给基线）。
 *
 * **放 App 私有目录，不放知识库目录**，两个理由：
 * 1. 它不该同步——「上次一致」是每台设备自己的状态，同步过去毫无意义；
 * 2. 快 500 倍——同样写 537 个小文件，`/sdcard`（FUSE）要几分钟，私有目录 0.2 秒。
 *
 * 什么时候刷新：**没有冲突副本时**。Syncthing 只在「两边都改过」时造副本，
 * 所以「没有副本」意味着当前状态迟早两端一致，可以当新的基线。
 * 有副本时保持旧基线不动——那正是合并要用的东西。
 */
object Baseline {

    private const val DIR = "sync-baseline"

    fun dir(context: Context): File = File(context.filesDir, DIR)

    fun file(context: Context, nodeName: String): File = File(dir(context), nodeName)

    /** 读某个节点的基线原文。null = 没建立过（退化成两路合并）。 */
    fun read(context: Context, nodeName: String): String? = read(dir(context), nodeName)

    /** 同上，接受目录版本 —— 便于 JVM 单测不依赖 Context。 */
    fun read(baseDir: File, nodeName: String): String? = runCatching {
        val f = File(baseDir, nodeName)
        if (f.isFile) f.readText() else null
    }.getOrNull()

    /**
     * 按当前内容刷新基线。只写**内容变了的**（用索引里的哈希判断）。
     *
     * 全量重写的代价不可忽略：537 个文件即使私有目录也要 0.5 秒，而这个动作每次
     * 打开知识库都会触发。索引只是一份 `名字 + 哈希` 的文本，读它比读 537 个文件便宜得多。
     */
    fun refresh(context: Context, texts: Map<String, String>, skip: Set<String> = emptySet()): Int =
        refresh(dir(context), texts, skip)

    /**
     * 从磁盘读原文再刷基线（S12-4）。
     *
     * 为什么需要这条：内核快照**不返回原文**——537 个节点的正文塞进 JSON 会让体积翻倍，
     * 而基线要的只是「每个文件的当前内容」哈希。让它自己读盘，一次 IO 就够。
     */
    fun refreshFromDir(context: Context, nodesDir: File, skip: Set<String> = emptySet()): Int {
        val texts = HashMap<String, String>()
        nodesDir.listFiles()?.forEach { f ->
            if (f.isFile && f.name.endsWith(".md") &&
                !f.name.startsWith("._") && !f.name.contains(".sync-conflict")
            ) {
                runCatching { texts[f.name] = f.readText() }
            }
        }
        return refresh(context, texts, skip)
    }

    /**
     * [skip] 里的节点**既不更新也不删除**——它们是「有未处理冲突副本」的那些。
     *
     * 为什么必须跳而不是整个 refresh 都不做：一个遗留的冲突副本会让整库的基线
     * 永远建不起来，而基线没建立的下一次冲突就退化成两路合并。一个卡住全部，
     * 是比「少一条基线」严重得多的问题。
     */
    fun refresh(dir: File, texts: Map<String, String>, skip: Set<String> = emptySet()): Int {
        if (texts.isEmpty()) return 0
        if (!dir.isDirectory && !dir.mkdirs()) return 0
        val index = readIndex(dir)
        val next = HashMap<String, String>(texts.size)
        var written = 0
        for ((name, text) in texts) {
            if (name in skip) continue
            val h = sha256(text)
            next[name] = h
            if (index[name] == h) continue
            // 只写变化的：写失败不算错（下一次再试），基线是「有更好」不是「必须有」
            runCatching {
                NodeWrite.atomicWrite(File(dir, name), text, "baseline")
                written++
            }
        }
        // 已经不在库里的节点，基线也清掉——否则文件会越积越多
        runCatching {
            dir.listFiles()?.forEach { f ->
                if (f.isFile && f.name != INDEX && f.name !in next && f.name !in skip) f.delete()
            }
        }
        writeIndex(dir, next)
        return written
    }

    /** 某个节点内容变了，就把它的基线更新成新内容（合并成功后调用）。 */
    fun put(context: Context, nodeName: String, text: String) = put(dir(context), nodeName, text)

    fun put(baseDir: File, nodeName: String, text: String) {
        runCatching {
            if (!baseDir.isDirectory && !baseDir.mkdirs()) return
            NodeWrite.atomicWrite(File(baseDir, nodeName), text, "baseline-put")
            val idx = readIndex(baseDir).toMutableMap()
            idx[nodeName] = sha256(text)
            writeIndex(baseDir, idx)
        }
    }

    /** 删掉某个节点的基线（节点被删时）。 */
    fun remove(context: Context, nodeName: String) = remove(dir(context), nodeName)

    fun remove(baseDir: File, nodeName: String) {
        runCatching {
            File(baseDir, nodeName).delete()
            val idx = readIndex(baseDir).toMutableMap()
            idx.remove(nodeName)
            writeIndex(baseDir, idx)
        }
    }

    /* ────────────────── 索引 ────────────────── */

    private const val INDEX = ".index"

    private fun readIndex(baseDir: File): Map<String, String> = runCatching {
        val f = File(baseDir, INDEX)
        if (!f.isFile) return emptyMap()
        f.readLines().mapNotNull { line ->
            val i = line.indexOf('\t')
            if (i <= 0) null else line.substring(0, i) to line.substring(i + 1)
        }.toMap()
    }.getOrDefault(emptyMap())

    private fun writeIndex(baseDir: File, index: Map<String, String>) {
        runCatching {
            val body = index.entries.sortedBy { it.key }.joinToString("") { "${it.key}\t${it.value}\n" }
            val f = File(baseDir, INDEX)
            // **内容没变就不写**。这个索引 537 行 / 60KB，而 refresh 每次打开知识库都会跑；
            // 实测在模拟器上写它要 700ms（FUSE + fsync），纯属白付。
            if (f.isFile && runCatching { f.readText() }.getOrNull() == body) return
            NodeWrite.atomicWrite(f, body, "baseline-index")
        }
    }

    private fun sha256(s: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(64)
        for (b in d) sb.append("%02x".format(b))
        return sb.toString()
    }
}
