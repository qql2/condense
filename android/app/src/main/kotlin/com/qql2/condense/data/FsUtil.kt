package com.qql2.condense.data

import com.qql2.condense.core.CoreBridge
import java.io.File
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 写操作落地（S5）：**第一次让手机改用户的 `.md`**。
 *
 * 这一层只做三件事，每件都对应一种「不可逆」：
 *
 * | 事 | 不做会怎样 |
 * |---|---|
 * | 原子写（临时文件 + fsync + rename） | 写一半被系统杀进程，留在盘上的是半截文件，旧内容已不可恢复 |
 * | 写锁 | 两个动作同时改一个节点 = lost update：后写的盖先写的，先改的内容凭空消失，两边都返回成功 |
 * | 写前备份 | 手机没有 git。改错了（包括我这一版代码的 bug）没有任何回滚路径 |
 *
 * 备份是**手机端特有的**，PC 端 Rust 没有这一步（那边有 git）。用户的原则是
 * 「可回滚优先于可正确」——AI 跑偏是常态，能一键回到上一个可用状态比这次改对更重要。
 * 备份放 `knowledge/backup/`（`nodes/` 的同级目录），所以不会被节点扫描读进去。
 *
 * 所有写操作都是「读 md → 改内存 → 写回」的完整一轮：**不缓存、不增量**。
 * 手机上写操作是低频动作（一次认可、一次评分），省这一下读取毫无意义，
 * 却要维护「内存里的节点和磁盘是否一致」这个额外的故障面。
 */
/** 文件系统操作失败。消息直接给用户看，所以要说清是哪一步、哪个文件。 */
class NodeFileException(message: String) : Exception(message)

object FsUtil {

    /** 每个文件保留几份备份。5 份足够覆盖「改错了，往回退几步」。 */
    private const val BACKUP_KEEP = 5

    /**
     * 把所有「改节点」的动作串成一条线。
     *
     * 为什么是一把全局锁而不是按 title 分片：单人自用的工具，写操作是低频动作，
     * 抢锁概率可以忽略；分片锁要多维护一张 title → 锁的映射，rename 时还得换名，不值。
     * 覆盖不到的：另一个进程（比如同时用 adb pull 改文件），那要文件锁，现在没这个场景。
     */
    private val LOCK = ReentrantLock()

    /** 临时文件名的一次性标记 + 序号。跨进程也不撞（Rust 用 pid，这里用随机串）。 */
    private val TMP_TAG = java.util.UUID.randomUUID().toString().take(8)
    private val SEQ = AtomicLong(0)

    /**
     * 节点文件路径：`nodes/<title>.md`。**文件名规则只有内核一份**——
     * 以前这里有一份 Kotlin 的 titleToFilename，两份规则一旦分叉，
     * 「界面上有、磁盘上找不到」就会成为常态。
     */
    fun nodeFile(nodesDir: File, title: String): File {
        val name = CoreBridge.filenameForTitle(title)
            ?: throw IllegalStateException("推导文件名失败（内核未加载）")
        return File(nodesDir, name)
    }

    /**
     * 在写锁里执行一段「读 → 改 → 写」的组合。
     *
     * 给冲突合并用：它要读主文件、读冲突副本、合并、写回、归档副本，中间任何一步
     * 被别的写操作插进来都会得到一份自相矛盾的结果。锁是可重入的，块内再调
     * [atomicWrite] 不会死锁。
     */
    fun <T> locked(block: () -> T): T = LOCK.withLock { block() }

    /** 给外部（冲突合并）用的写前备份。语义同内部 [backup]。 */
    fun backupFile(target: File) = backup(target)

    /** 备份目录（`nodes/` 的同级）。可视化排查时用户能直接找到。 */
    fun backupDir(nodesDir: File): File = File(nodesDir.parentFile ?: nodesDir, "backup")

    /**
     * 原子写：要么整份新内容，要么原封不动的旧内容，没有中间态。
     *
     * 三步缺一不可：
     *  1. 同目录写临时文件——跨分区的 rename 不是原子的；
     *  2. `fd.sync()`——不落盘就 rename，掉电后可能是「长度对、内容全零」的空洞文件；
     *  3. `rename` 覆盖目标——POSIX 保证原子。
     *
     * 临时文件带 `.` 前缀且扩展名不是 md（`.X.md.tmp.<tag>.<n>`），节点扫描不会把它当节点。
     * 失败时一定把临时文件收走：留在 `nodes/` 里的半截文件会被当成节点读进去。
     */
    fun atomicWrite(target: File, content: String, reason: String = "unknown") {
        // 写一次日志：知识库搬到 /sdcard 之后，一次写入要走 FUSE（模拟器上实测
        // 单文件 0.5 秒，私有目录是同量级操作的 1/25）。这条日志是回答
        // 「为什么点认可要等一下」的唯一依据——没有它只能猜。
        //
        // [reason] 是「谁动的这个文件」。同一秒里同一个文件被写了两遍时，
        // 只有这一栏能分清是同一个动作重复执行、还是两个动作撞在了一起。
        val t0 = System.currentTimeMillis()
        val dir = target.parentFile ?: throw NodeFileException("目标文件没有父目录: $target")
        if (!dir.isDirectory && !dir.mkdirs()) throw NodeFileException("建不了目录: $dir")
        val tmp = File(dir, ".${target.name}.tmp.$TMP_TAG.${SEQ.incrementAndGet()}")
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(content.toByteArray(Charsets.UTF_8))
                fos.flush()
                fos.fd.sync()
            }
            if (!replaceAtomic(tmp, target)) throw NodeFileException("rename 失败: $tmp → $target")
        } catch (e: Exception) {
            deleteFile(tmp)
            if (e is NodeFileException) throw e
            throw NodeFileException("写 ${target.name} 失败: ${e.javaClass.simpleName}: ${e.message}")
        }
        syncDir(dir)
        val took = System.currentTimeMillis() - t0

        // **写完 mtime 必须是「现在」**，这一点不能指望文件系统。
        //
        // 真机实测（vivo V2408A / Android 15、realme RMX3357 / Android 13 都有）：
        // 内容只换同样长度的字（`候选` → `正式`，都是 6 字节）时，写完之后
        // **size 不变、mtime 也不变**，只有 ctime 变。而 mtime 是「这个文件变过」
        // 的唯一判据——微力同步靠 size+mtime 决定传不传，App 自己的
        // [KnowledgeStore.Fingerprint] 也靠它让缓存失效。两者都会把这种改动当没发生。
        //
        // 第一次的修法是「读回 mtime，发现停在旧值才修」。真机回来打脸：
        // **写这个文件的那个进程读到的 mtime 是新的，别的进程 stat 到的还是旧的**
        // （日志里一条「mtime修正」都没有，`stat` 却仍停在几天前）。所以这里不做
        // 检测——**无条件设一次**，最少保证我们真的把 setattr 推下去了。
        val now = System.currentTimeMillis()
        val before = target.lastModified()
        val pushed = runCatching { target.setLastModified(now) }.getOrDefault(false)
        runCatching {
            // 带上目录名：基线目录里有**和节点同名**的文件（`sync-baseline/节点名.md`），
            // 只打文件名的话，「写节点」和「写它的基线」在日志里长得一模一样——
            // 我第一次看就误判成「一次认可写了两遍节点」。
            val shown = "${target.parentFile?.name ?: "?"}/${target.name}"
            val extra = if (before > 0 && kotlin.math.abs(now - before) > MTIME_TOLERANCE_MS) {
                " mtime=%s→now(set=%s)".format(java.util.Date(before), pushed)
            } else ""
            val msg = "atomicWrite $shown: ${took}ms [$reason]$extra"
            android.util.Log.d("CondenseIO", msg)
            // logcat 是**看牌子**的（vivo 屏蔽第三方日志），diag.log 才是保底的账。
            // 放在 took 之后算：这条自身的 IO 不算进被测量的耗时里。
            Diagnostics.append(msg)
        }
    }

    /**
     * mtime 容差。FUSE 落盘时间戳有几十毫秒的抖动，拿「完全相等」比会天天误报；
     * 而真正要抓的是「停在几天前」那种，差得远。1.5 秒两头都够用。
     */
    private const val MTIME_TOLERANCE_MS = 1500L

    /** 让 rename 这个动作本身也落盘。做不到就算了——不能因为目录 fsync 不支持就不写文件。 */
    private fun syncDir(dir: File) {
        runCatching {
            FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) }
        }
    }

    /**
     * 用 [tmp] 覆盖 [target]（S268）。
     *
     * 原来这里只有 `tmp.renameTo(target)`。POSIX 的 rename(2) 对已存在的目标就是原子覆盖，
     * Android 上一直没问题；但**`File.renameTo` 在 Windows 上目标已存在时直接返回 false**
     * ——于是「改一个已经存在的文件」在所有非 Android 环境（本机 CI 跑单测、以后可能有的
     * 桌面端）一律失败，症状是保存返回 false、还留一地 `.tmp`。
     *
     * 换成 NIO 的 move：先试 ATOMIC_MOVE（POSIX 上仍然是一条 rename，原子性不变），
     * 不行再试 REPLACE_EXISTING，最后才回退老路径。三步里任意一步成功就算成功。
     */
    internal fun replaceAtomic(tmp: File, target: File): Boolean {
        val src = tmp.toPath()
        val dst = target.toPath()
        if (runCatching { Files.move(src, dst, StandardCopyOption.ATOMIC_MOVE) }.isSuccess) return true
        if (runCatching { Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING) }.isSuccess) return true
        return runCatching { tmp.renameTo(target) }.getOrDefault(false)
    }

    /**
     * 删一个文件（S268）。`File.delete()` 在 Windows 上偶尔返回 false（句柄刚释放），
     * NIO 的 deleteIfExists 更稳；两条都试过才算失败。
     */
    internal fun deleteFile(f: File): Boolean {
        if (!f.exists()) return true
        if (runCatching { Files.deleteIfExists(f.toPath()) }.getOrDefault(false)) return true
        return runCatching { f.delete() }.getOrDefault(false)
    }

    /**
     * 写前备份。只在**真要写**的时候调用（无操作的分支不留垃圾备份）。
     * 备份失败**不阻止写**：知识库能用比备份完整重要，但会在日志里留一行。
     */
    private fun backup(target: File) {
        val dir = backupDir(target.parentFile ?: return)
        if (!dir.isDirectory && !dir.mkdirs()) return
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val prefix = "${target.name}."
        runCatching {
            // 同一秒内可能备份两次（比如「改一次 → 立刻恢复」，恢复前也要备一份）。
            // 时间戳精确到秒，直接覆盖会把上一次的备份弄丢——加序号错开。
            var dst = File(dir, "$prefix$stamp.bak")
            var n = 2
            while (dst.exists()) {
                dst = File(dir, "$prefix$stamp-$n.bak")
                n++
            }
            target.copyTo(dst, overwrite = false)
            // 只留最近 N 份（名字带时间戳，字典序即时间序）
            val all = dir.listFiles { f -> f.name.startsWith(prefix) }?.sortedBy { it.name }
            if (all != null && all.size > BACKUP_KEEP) {
                all.take(all.size - BACKUP_KEEP).forEach { it.delete() }
            }
        }
    }

/* ────────────────── 备份：列出来 + 恢复 ────────────────── */

/**
 * 列出某个节点的备份，**最新在前**（文件名里的时间戳是 `yyyyMMdd-HHmmss`，字典序即时间序）。
 * `tag` 用来区分同一秒的多份（几乎不会发生，但撞名会覆盖）。
 */
fun listBackups(nodesDir: File, title: String): List<Backup> {
    val dir = backupDir(nodesDir)
    if (!dir.isDirectory) return emptyList()
    val prefix = nodeFile(nodesDir, title).name + "."
    return (dir.listFiles() ?: emptyArray())
        .filter { it.isFile && it.name.startsWith(prefix) && it.name.endsWith(".bak") }
        .sortedByDescending { it.name }
        .map {
            Backup(it, it.name.removePrefix(prefix).removeSuffix(".bak"), it.length())
        }
}

/**
 * 用一份备份覆盖当前节点。
 *
 * 三条纪律：
 *  1. **备份必须能被解析**——恢复一个坏文件等于把节点弄坏两次，宁可拒绝；
 *  2. **标题必须对得上**——拿 A 的备份盖 B 的文件是静默的数据错乱；
 *  3. **恢复前先把当前版本也备份**——「恢复」本身也要可回滚（恢复错了还能回去）。
 *
 * 写回是**逐字节还原备份原文**，不是解析后重新序列化：备份就是当时的真实文件，
 * 原样回去才叫恢复。
 */
fun restoreBackup(nodesDir: File, title: String, snapshot: Backup): Unit = LOCK.withLock {
    val md = snapshot.file.readText()
    // 只读 frontmatter 里的 title 一行做校验，不再拉起整个 md 解析器：
    // 解析器已经随内核迁走了，而这里的判据只有一条——「这份备份是不是这个节点的」。
    val backedUp = Regex("(?m)^title:\\s*(.+)$").find(md)?.groupValues?.get(1)
        ?.trim()?.trim('"', '\'')
        ?: throw NodeFileException("备份里没有 title，不敢拿它覆盖")
    if (backedUp != title) {
        throw NodeFileException(
            "备份里的标题是「$backedUp」，与当前节点「$title」不一致（文件名可能被改过）",
        )
    }
    val p = nodeFile(nodesDir, title)
    if (p.isFile) backup(p)
    atomicWrite(p, md, "restore")
    }
}

/**
 * 边类型受控词表（D21a）。与 Rust `writeback::EDGE_TYPES` 同序同值。
 *
 * **词表是硬闸**：手写一个 `Related` 进 md，reader 不报错，但 PC 端的提取流程和
 * 质检台都不认它——「数据能读」和「数据能被系统理解」是两件事。所以手机上也不放行。
 */
val EDGE_TYPES = listOf("Base", "Child", "Use", "Mention", "Contradicts")
