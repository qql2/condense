package com.qql2.condense.data

import java.io.File
import java.io.FileOutputStream
import java.nio.channels.FileChannel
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
object NodeWrite {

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

    /** 节点文件路径：`nodes/<净化后的 title>.md`。 */
    fun nodeFile(nodesDir: File, title: String): File =
        File(nodesDir, titleToFilename(title) + ".md")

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
            if (!tmp.renameTo(target)) throw NodeFileException("rename 失败: $tmp → $target")
        } catch (e: Exception) {
            tmp.delete()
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

    /**
     * 认可一个节点：候选 → 正式，**并把它连出去的边一起认了**
     * （core-design §3.3：「认可」是节点级 + 边级的同一个动作）。
     *
     * 只动这个节点自己的边，不顺着边去认别人——那是另一个节点的事。
     *
     * `AlreadyFormal` / `AlreadyYours` 是**无操作，不是错误**：重复认可不该报错，
     * 报了 UI 就得处理一堆假失败，用户会以为「点了没反应」。
     * 这两个分支不写文件、不备份——字节不变才是真的没动过。
     */
    fun approve(nodesDir: File, title: String): ApproveOutcome = LOCK.withLock {
        val p = nodeFile(nodesDir, title)
        if (!p.isFile) throw NodeFileException("找不到节点文件（title=$title）: ${p.absolutePath}")
        val node = readNode(p.readText())

        when (node.status) {
            NodeStatus.FORMAL -> return@withLock ApproveOutcome.AlreadyFormal
            NodeStatus.YOURS -> return@withLock ApproveOutcome.AlreadyYours
            NodeStatus.CANDIDATE -> Unit
            else -> throw NodeFileException(
                "节点 $title 的 status 是未知值「${node.status.wire}」（只认 候选/正式/你的）",
            )
        }

        var edges = 0
        val newEdges = node.edges.map { e ->
            if (e.status == NodeStatus.CANDIDATE.wire) {
                edges++
                e.copy(status = NodeStatus.FORMAL.wire)
            } else {
                e
            }
        }
        val next = node.copy(status = NodeStatus.FORMAL, edges = newEdges)
        // 先序列化：写坏了在落盘前就抛，不留一份错文件 + 一份没用的备份
        val out = writeNode(next)
        backup(p)
        atomicWrite(p, out, "approve")
        ApproveOutcome.Approved(edges)
    }

/**
 * 埋卡时长（小时）。跳过 = 4 小时内不再出现，不动排期——到点自然回来。
 */
private const val SNOOZE_HOURS = 4L

/**
 * 细颗粒复习：给某条陈述/边说明打一次分，该条的 srs 独立推进，**其余分毫不动**。
 *
 * 校验与 Rust 同闸：
 *  - id 必须真实存在于该节点（防幽灵 id 写出孤儿调度）；
 *  - 候选拒绝评分（core-design ③：候选没过你的眼，不算数，不进复习队列）。
 */
fun reviewItem(nodesDir: File, title: String, item: ReviewItem, rating: Rating): Srs = LOCK.withLock {
    val p = nodeFile(nodesDir, title)
    if (!p.isFile) throw NodeFileException("找不到节点文件（title=$title）: ${p.absolutePath}")
    val node = readNode(p.readText())
    if (node.status == NodeStatus.CANDIDATE) {
        throw NodeFileException("节点「$title」还是候选——候选不进复习队列，先在图谱里认可它")
    }
    val (id, isStatement) = when (item) {
        is ReviewItem.Statement -> {
            if (node.statements.none { it.footnoteId == item.id }) {
                throw NodeFileException("节点「$title」没有陈述脚注 [${item.id}]")
            }
            item.id to true
        }

        is ReviewItem.Edge -> {
            if (node.edges.none { it.noteId == item.id }) {
                throw NodeFileException("节点「$title」没有边说明 [${item.id}]")
            }
            item.id to false
        }
    }

    val current = (if (isStatement) node.srsStmt[id] else node.srsEdge[id]) ?: Srs()
    val next = scheduleSrs(current, rating, todayShanghai())
    val updated = if (isStatement) {
        node.copy(srsStmt = node.srsStmt + (id to next))
    } else {
        node.copy(srsEdge = node.srsEdge + (id to next))
    }
    val out = writeNode(updated)
    backup(p)
    atomicWrite(p, out, "review")
    next
}

/**
 * 跳过这一条（埋卡）：`srs.<id>.snooze = now + 4h`，**不动排期**。
 * 与「忘了」的区别：忘了是「我不会」，调度要重置；跳过是「现在没空/不想看这条」，
 * 排期保持，到点自动回来。
 */
fun snoozeItem(nodesDir: File, title: String, item: ReviewItem): String = LOCK.withLock {
    val p = nodeFile(nodesDir, title)
    if (!p.isFile) throw NodeFileException("找不到节点文件（title=$title）: ${p.absolutePath}")
    val node = readNode(p.readText())
    if (node.status == NodeStatus.CANDIDATE) {
        throw NodeFileException("节点「$title」还是候选——候选不进复习队列，先在图谱里认可它")
    }
    val (id, isStatement) = when (item) {
        is ReviewItem.Statement -> {
            if (node.statements.none { it.footnoteId == item.id }) {
                throw NodeFileException("节点「$title」没有陈述脚注 [${item.id}]")
            }
            item.id to true
        }

        is ReviewItem.Edge -> {
            if (node.edges.none { it.noteId == item.id }) {
                throw NodeFileException("节点「$title」没有边说明 [${item.id}]")
            }
            item.id to false
        }
    }

    val until = shanghaiInHours(SNOOZE_HOURS)
    val current = (if (isStatement) node.srsStmt[id] else node.srsEdge[id]) ?: Srs()
    val next = current.copy(snooze = until)
    val updated = if (isStatement) {
        node.copy(srsStmt = node.srsStmt + (id to next))
    } else {
        node.copy(srsEdge = node.srsEdge + (id to next))
    }
    val out = writeNode(updated)
    backup(p)
    atomicWrite(p, out, "snooze")
    until
    }

/**
 * 替换：把节点里**某一条**陈述换成用户自己的话，旧段连旧引文一起进历史
 * （core-design §3.3「对话修订」）。逐行对照 Rust `writeback::replace`。
 *
 * 与 speak（追加）的差别：replace 是**原位覆盖**——脚注 id 不变，只换内容。
 * 用 footnote_id 指认而不是序号：陈述在文件里的身份就是它的脚注 id，序号会漂它不会。
 *
 * 旧脚注的处置（「旧段进历史」的落地形状）：
 *  - 旧陈述文本 → 历史项 content，旧 kind/at 原样留痕；
 *  - 旧引文 → 挂在对应历史项上（`依据《file:line》` + 逐字 quote 一字不动）；
 *  - **旧脚注有几条引文就生成几条历史项**（内容相同）：格式层一个历史项只挂一条引文，
 *    丢依据不可接受，宁可内容重复；
 *  - 旧脚注自带的历史 → 原样保留，新项追加在后面。
 *
 * 幂等：已经是 user/fused 且文本没变 → `AlreadyYours`，**不写文件**。
 * 重复提交（双击、重发）不该报错，也不该扰动文件——与 approve 的 AlreadyFormal 同门。
 */
fun replace(
    nodesDir: File,
    title: String,
    footnoteId: String,
    text: String,
    by: String = "你",
): ReplaceOutcome = LOCK.withLock {
    // 三条校验不是洁癖：换行会把陈述行切成两半（reader 下次就把下半句当孤儿行），
    // `[^` 会跟脚注标记混，读者会拆错
    val t = text.trim()
    if (t.isEmpty()) throw NodeFileException("陈述不能为空")
    if (t.contains('\n')) throw NodeFileException("陈述不能含换行（一段一句；想分多条就分多次说）")
    if (t.contains("[^")) throw NodeFileException("陈述不能含 [^ （会跟脚注标记混，读者会拆错）")

    val p = nodeFile(nodesDir, title)
    if (!p.isFile) throw NodeFileException("找不到节点文件（title=$title）: ${p.absolutePath}")
    val node = readNode(p.readText())

    val stIdx = node.statements.indexOfFirst { it.footnoteId == footnoteId }
    if (stIdx < 0) throw NodeFileException("节点「$title」里没有脚注为 [^$footnoteId] 的陈述")
    val fIdx = node.footnotes.indexOfFirst { it.id == footnoteId }
    if (fIdx < 0) throw NodeFileException("脚注 [^$footnoteId] 不存在（文件不完整）")

    val old = node.footnotes[fIdx]
    val oldKind = old.kind
        ?: throw NodeFileException("脚注 [^$footnoteId] 没有 kind 首行（不是陈述脚注，不能替换）")
    if ((oldKind == SourceKind.USER || oldKind == SourceKind.FUSED) && node.statements[stIdx].text == t) {
        return@withLock ReplaceOutcome.AlreadyYours
    }

    val at = nowShanghai()
    val oldAt = old.at ?: at
    val oldText = node.statements[stIdx].text
    val history = old.history.toMutableList()
    if (old.citations.isEmpty()) {
        // ai_inferred 这类无引文的：一条无引文历史项，旧版不丢
        history.add(HistoryEntry(oldKind, oldAt, oldText, null, 0))
    } else {
        for (c in old.citations) {
            history.add(HistoryEntry(oldKind, oldAt, oldText, c, 0))
        }
    }

    // 新脚注：与 speak 同形（user · now · by + 原话），无引文
    val newFootnotes = node.footnotes.toMutableList()
    newFootnotes[fIdx] = Footnote(
        id = footnoteId,
        kind = SourceKind.USER,
        at = at,
        by = by,
        text = "原话「$t」",
        citations = emptyList(),
        history = history,
    )
    // 陈述原位替换，id 不变
    val newStatements = node.statements.toMutableList()
    newStatements[stIdx] = Statement(t, footnoteId)

    val updated = node.copy(
        statements = newStatements,
        footnotes = newFootnotes,
        built = node.built + BuiltEntry(
            by = "user",
            model = null,
            at = at,
            via = "replace",
            src = null,
            targets = listOf(footnoteId),
        ),
        // 普通替换过就是终态「你的」——这句话从「AI 说的」变成「我说的」
        status = NodeStatus.YOURS,
    )

    val out = writeNode(updated)
    backup(p)
    atomicWrite(p, out, "replace")
    ReplaceOutcome.Replaced(oldKind)
}

/* ────────────────── 边：加 / 删 / 改 ────────────────── */

/** 下一条边说明的脚注 id：找现有 `e-N` 的最大 N 再 +1。 */
private fun nextEdgeNoteId(node: CondenseNode): String {
    var max = 0
    for (e in node.edges) {
        val rest = e.noteId.removePrefix("e-")
        if (rest == e.noteId) continue // 不是 e-N 形状（手改过的），不参与编号
        rest.toIntOrNull()?.let { if (it > max) max = it }
    }
    return "e-${max + 1}"
}

private fun checkEdgeNote(note: String): String {
    val n = note.trim()
    if (n.isEmpty()) throw NodeFileException("关系说明不能为空")
    if (n.contains('\n') || n.contains("[^")) {
        throw NodeFileException("关系说明不能含换行或脚注标记 [^")
    }
    return n
}

/**
 * 加一条边（本节点 → to）。关系说明存成具名脚注 `e-N`（边脚注无来源标记）。
 *
 * **目标节点必须已存在**：`to` 引用的是 title，指向一个不存在的节点会变成悬空引用——
 * 脑图上画不出线，PC 端对账时也找不到它。手机不做「顺手建新节点」（那是另一件事，
 * 还要处理重名和净化）。
 *
 * 新边一律 `候选`：AI 提的关系和用户手加的关系都还没被「认可」过，
 * 这个口径与 approve（认可时连带把候选边转正）配套。
 */
fun addEdge(
    nodesDir: File,
    from: String,
    to: String,
    type: String,
    note: String,
    by: String = "你",
): EdgeOutcome = LOCK.withLock {
    val n = checkEdgeNote(note)
    if (type !in EDGE_TYPES) {
        throw NodeFileException("边类型只能是 ${EDGE_TYPES.joinToString(" / ")} 之一")
    }
    if (from == to) throw NodeFileException("不能连到自己")
    if (!nodeFile(nodesDir, to).isFile) {
        throw NodeFileException("目标节点「$to」不存在——先建它，或换个目标")
    }

    val p = nodeFile(nodesDir, from)
    if (!p.isFile) throw NodeFileException("找不到节点文件（title=$from）: ${p.absolutePath}")
    val node = readNode(p.readText())
    val noteId = nextEdgeNoteId(node)

    val updated = node.copy(
        edges = node.edges + Edge(
            type = type,
            to = to,
            status = NodeStatus.CANDIDATE.wire,
            noteId = noteId,
            noteText = n,
        ),
        footnotes = node.footnotes + Footnote(
            id = noteId,
            kind = null, // 边说明脚注没有来源标记（node-file 的约定）
            at = null,
            by = null,
            text = n,
            citations = emptyList(),
            history = emptyList(),
        ),
        built = node.built + BuiltEntry(
            by = by,
            model = null,
            at = nowShanghai(),
            via = "add_edge",
            src = to,
            targets = listOf(noteId),
        ),
    )
    val out = writeNode(updated)
    backup(p)
    atomicWrite(p, out, "addEdge")
    EdgeOutcome.Added(noteId)
}

/**
 * 删一条边，**连带删它的说明脚注**——留着就是孤儿脚注，reader 直接报错读不出文件。
 */
fun removeEdge(nodesDir: File, from: String, noteId: String, by: String = "你"): EdgeOutcome =
    LOCK.withLock {
        val p = nodeFile(nodesDir, from)
        if (!p.isFile) throw NodeFileException("找不到节点文件（title=$from）: ${p.absolutePath}")
        val node = readNode(p.readText())
        if (node.edges.none { it.noteId == noteId }) {
            throw NodeFileException("这个节点没有脚注为 $noteId 的边")
        }
        val updated = node.copy(
            edges = node.edges.filterNot { it.noteId == noteId },
            footnotes = node.footnotes.filterNot { it.id == noteId },
            built = node.built + BuiltEntry(
                by = by,
                model = null,
                at = nowShanghai(),
                via = "remove_edge",
                src = noteId,
                targets = listOf(noteId),
            ),
        )
        val out = writeNode(updated)
        backup(p)
        atomicWrite(p, out, "removeEdge")
        EdgeOutcome.Removed
    }

/**
 * 改一条边的类型 / 关系说明（可只改其一）。
 *
 * **不动 status**——改内容是改内容，认可是认可，两码事（与 Rust 同一条）。
 * 边说明实际存在脚注里，所以边和脚注必须**一起改**：只改边会让脑图画的是新说明、
 * 抽屉里显示的是旧说明。
 */
fun editEdge(
    nodesDir: File,
    from: String,
    noteId: String,
    newType: String? = null,
    newNote: String? = null,
    by: String = "你",
): EdgeOutcome = LOCK.withLock {
    if (newType == null && newNote == null) throw NodeFileException("没有要改的内容")
    if (newType != null && newType !in EDGE_TYPES) {
        throw NodeFileException("边类型只能是 ${EDGE_TYPES.joinToString(" / ")} 之一")
    }
    val note = newNote?.let { checkEdgeNote(it) }

    val p = nodeFile(nodesDir, from)
    if (!p.isFile) throw NodeFileException("找不到节点文件（title=$from）: ${p.absolutePath}")
    val node = readNode(p.readText())
    if (node.edges.none { it.noteId == noteId }) {
        throw NodeFileException("这个节点没有脚注为 $noteId 的边")
    }

    val updated = node.copy(
        edges = node.edges.map { e ->
            if (e.noteId != noteId) e
            else e.copy(
                type = newType ?: e.type,
                noteText = note ?: e.noteText,
            )
        },
        footnotes = if (note == null) node.footnotes else node.footnotes.map { f ->
            if (f.id == noteId) f.copy(text = note) else f
        },
        built = node.built + BuiltEntry(
            by = by,
            model = null,
            at = nowShanghai(),
            via = "edit_edge",
            src = noteId,
            targets = listOf(noteId),
        ),
    )
    val out = writeNode(updated)
    backup(p)
    atomicWrite(p, out, "editEdge")
    EdgeOutcome.Edited
}

/* ────────────────── 改名：唯一会动「很多个文件」的写操作 ────────────────── */

/**
 * 改节点名。三条纪律（与 Rust 同）：
 *  1. **脚注 id 不动**——具名脚注是稳定标识，重排会把正文 `[^id]` 引用全打断；
 *  2. **级联改边**——`edges[].to` 引用的是 title，不改就是悬空引用（脑图画不出线、
 *     对账找不到节点）；
 *  3. **撞名报错**——身份不能撞车，静默覆盖等于丢一个节点。
 *
 * 旧名自动进 `aliases`（D20 别名闭环）：别处对旧名的检索不断，改名越改越「全」。
 *
 * ### 与 PC 端的一处刻意差异
 *
 * Rust 的顺序是「写新文件 → 删旧文件 → 级联」，级联中途失败会留下「新文件在、
 * 旧文件没了、一半的边还指着旧名」——**旧名已经无从查证**。
 * 这里改成「写新文件 → 级联 → 最后删旧文件」，中途失败时旧文件还在，
 * 信息没有丢，用户至少能看出发生了什么。
 *
 * ### 这是唯一「不在原子写保障范围内」的操作
 *
 * 单个文件写入还是原子的，但改名要改 N 个文件，**没有跨文件事务**。
 * 所以动手前做两件事：① 所有要写的内容先全部序列化好（任一份失败就整体放弃，
 * 一个字节都不动）；② 所有会被改动的文件先备份。手机没有 git，级联失败是
 * 唯一不可逆的场景，备份是唯一退路。
 */
fun rename(nodesDir: File, old: String, newName: String, by: String = "你"): RenameOutcome =
    LOCK.withLock {
        val target = newName.trim()
        if (target.isEmpty()) throw NodeFileException("新名字不能为空")
        if (target.contains('\n')) throw NodeFileException("新名字不能含换行")
        if (target == old) throw NodeFileException("新名字和现在一样")

        val oldFile = nodeFile(nodesDir, old)
        if (!oldFile.isFile) throw NodeFileException("没有节点「$old」")
        val newFile = nodeFile(nodesDir, target)
        if (newFile.exists()) throw NodeFileException("已经有一个节点叫「$target」了")

        val node = readNode(oldFile.readText())
        val renamed = node.copy(
            title = target,
            // 旧名进 aliases：别处对旧名的检索/引用不断
            aliases = if (node.aliases.contains(old)) node.aliases else node.aliases + old,
            built = node.built + BuiltEntry(
                by = by,
                model = null,
                at = nowShanghai(),
                via = "rename",
                src = old,
                targets = emptyList(),
            ),
        )
        val newMd = writeNode(renamed)

        // ── 阶段一：把要写的东西全部算好。任何一份序列化失败都在这里抛，
        //    此时磁盘一个字节都没动 ──
        val cascade = mutableListOf<Pair<File, String>>()
        var edgesUpdated = 0
        for (f in nodesDir.listFiles() ?: emptyArray()) {
            if (!f.isFile || !f.name.endsWith(".md") || f == oldFile) continue
            val other = try {
                readNode(f.readText())
            } catch (e: Exception) {
                // 一个坏文件不该让改名整体失败——它本来就不在脑图里
                continue
            }
            if (other.edges.none { it.to == old }) continue
            var cnt = 0
            val updated = other.copy(
                edges = other.edges.map { e ->
                    if (e.to == old) {
                        cnt++
                        e.copy(to = target)
                    } else {
                        e
                    }
                },
            )
            edgesUpdated += cnt
            cascade.add(f to writeNode(updated))
        }

        // ── 阶段二：备份 + 落盘 ──
        backup(oldFile)
        cascade.forEach { (f, _) -> backup(f) }

        atomicWrite(newFile, newMd, "rename")
        val done = mutableListOf(newFile.name)
        try {
            for ((f, md) in cascade) {
                atomicWrite(f, md, "rename-cascade")
                done.add(f.name)
            }
            // 最后才删旧文件：中途失败时旧名还在，信息没丢
            if (!oldFile.delete() && oldFile.exists()) {
                throw NodeFileException("删不掉旧文件 ${oldFile.name}")
            }
        } catch (e: Exception) {
            throw NodeFileException(
                "改名中途失败（已写 ${done.size} 个文件，改动前的版本都在 backup/ 里）：" +
                    "${e.message ?: e.javaClass.simpleName}",
            )
        }
        RenameOutcome(edgesUpdated, done)
    }

/* ────────────────── 备份：列出来 + 恢复 ────────────────── */

/**
 * 列出某个节点的备份，**最新在前**（文件名里的时间戳是 `yyyyMMdd-HHmmss`，字典序即时间序）。
 * `tag` 用来区分同一秒的多份（几乎不会发生，但撞名会覆盖）。
 */
fun listBackups(nodesDir: File, title: String): List<Backup> {
    val dir = backupDir(nodesDir)
    if (!dir.isDirectory) return emptyList()
    val prefix = titleToFilename(title) + ".md."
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
    val node = readNode(md) // 解析失败会在这里抛，不会写坏
    if (node.title != title) {
        throw NodeFileException(
            "备份里的标题是「${node.title}」，与当前节点「$title」不一致（文件名可能被改过）",
        )
    }
    val p = nodeFile(nodesDir, title)
    if (p.isFile) backup(p)
    atomicWrite(p, md, "restore")
    }
}

/**
 * 认可的结果。三态而不是 `Boolean`：
 * 「已经是正式」和「刚认成正式」在用户眼里是同一件事（都成功了），
 * 但对 UI 的文案不一样——前者不该弹「已认可 3 条边」。
 */
sealed interface ApproveOutcome {
    /** 候选 → 正式，顺带认了几条边 */
    data class Approved(val edges: Int) : ApproveOutcome

    /** 已经是正式：无操作 */
    data object AlreadyFormal : ApproveOutcome

    /** 已是「你的」——终态且优于正式，不能再认（认了等于降级） */
    data object AlreadyYours : ApproveOutcome
}

/**
 * 替换陈述的结果。`AlreadyYours` 是**无操作，不是错误**：
 * 这条已经是你的原话、文本也没变——重复提交 / 双击不该报错，也不该扰动文件。
 */
sealed interface ReplaceOutcome {
    /** 换掉了；`oldKind` 是旧脚注的来源，UI 提示「旧版进了历史」时可说明它原来是什么 */
    data class Replaced(val oldKind: SourceKind) : ReplaceOutcome

    data object AlreadyYours : ReplaceOutcome
}

/**
 * 复习目标：一条陈述（脚注 id）或一条边的人话说明（note 脚注 id）。
 * 调度分别记在 `srs_stmt.<id>` / `srs_edge.<id>`，与节点级 srs 互不干扰（D19）。
 */
sealed interface ReviewItem {
    data class Statement(val id: String) : ReviewItem
    data class Edge(val id: String) : ReviewItem
}

/** 一份备份。`stamp` 从文件名里取（`<名>.<时间戳>.bak`，同秒的会带 `-2` 后缀）。 */
data class Backup(val file: File, val stamp: String, val size: Long)

/**
 * 改名的结果。`changedFiles` 是**实际被写过的文件数**（含新文件本身）。
 */
data class RenameOutcome(val edgesUpdated: Int, val changedFiles: List<String>)

/**
 * 边类型受控词表（D21a）。与 Rust `writeback::EDGE_TYPES` 同序同值。
 *
 * **词表是硬闸**：手写一个 `Related` 进 md，reader 不报错，但 PC 端的提取流程和
 * 质检台都不认它——「数据能读」和「数据能被系统理解」是两件事。所以手机上也不放行。
 * （PC 端有质检台提名新类型，那条路要联网、要人工批准，手机上不做。）
 */
val EDGE_TYPES = listOf("Base", "Child", "Use", "Mention", "Contradicts")

/** 边操作的结果。`Added` 带新的脚注 id，UI 要拿它定位。 */
sealed interface EdgeOutcome {
    data class Added(val noteId: String) : EdgeOutcome
    data object Removed : EdgeOutcome
    data object Edited : EdgeOutcome
}
