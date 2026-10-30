package com.qql2.condense.data

import java.io.File

/**
 * 导入外部 `.md` 成节点（S9）。
 *
 * **只收「凝结认识的节点文件」**：必须能通过 [readNode] 解析（有 title / status /
 * statements / 脚注）。理由很实在——把一篇任意 markdown 塞进 `nodes/`，
 * 它要么解析失败变成一条「打不开」的脏数据常驻知识库页，要么被解析成一个
 * 空壳节点（0 条陈述），两种都比「不让导入」更糟。
 *
 * 写盘走 [NodeWrite.atomicWrite]：临时文件 + fsync + rename + 落 mtime 那一套，
 * 和 App 内部写节点是同一条路径——导入的文件同样会被微力同步、被复习队列读。
 */
object NodeImport {

    /** 一次导入的结果。失败要带原因，否则用户只知道「没成功」。 */
    data class Result(val added: List<String>, val failed: List<Pair<String, String>>) {
        val ok: Boolean get() = failed.isEmpty()
    }

    /**
     * @param files 文件名 → 内容。文件名只用于报错和兜底命名。
     */
    /**
     * 单份的「校验 + 落盘」，内核不可用时由 CoreOps 调用。
     * 与内核实现同语义：解析不了不写、同名跳过、走原子写。
     */
    fun validateAndWrite(nodesDir: File, text: String): Pair<String, String?> = try {
        val node = readNode(text)
        if (node.title.isBlank()) throw NodeFileException("没有 title")
        val target = NodeWrite.nodeFile(nodesDir, node.title)
        if (target.exists()) throw NodeFileException("已有同名节点「${node.title}」")
        NodeWrite.atomicWrite(target, text, "import")
        node.title to null
    } catch (e: Exception) {
        "" to (e.message ?: e.javaClass.simpleName)
    }

    /**
     * 走门面的导入（S12-5）：引擎是 rust 就用内核校验+落盘，否则用本地实现。
     * 两者语义一致（同名跳过、解析不了不写），所以这里只挑一条路，不做双写。
     */
    fun importAll(ctx: android.content.Context, nodesDir: File, files: List<Pair<String, String>>): Result {
        val added = mutableListOf<String>()
        val failed = mutableListOf<Pair<String, String>>()
        for ((name, text) in files) {
            val (title, err) = CoreOps.importNode(ctx, nodesDir, text)
            if (err == null) added += title else failed += name to err
        }
        return Result(added, failed)
    }

    fun importAll(nodesDir: File, files: List<Pair<String, String>>): Result {
        val added = mutableListOf<String>()
        val failed = mutableListOf<Pair<String, String>>()
        for ((name, text) in files) {
            try {
                val node = readNode(text) // 解析不了就抛，绝不半信半疑地写进去
                if (node.title.isBlank()) throw NodeFileException("没有 title")
                // **已有同名就跳过**，不改成「名字 2」。
                //
                // 第一版是「撞名就另存一份」，真机一跑就发现它制造了更坏的后果：
                // 文件名叫「… 2.md」，但文件**里面声明的 title 没变**，于是库里多出
                // 两个同标题节点——正是「写操作按 title 反推路径，只会命中其中一个」
                // 那个著名静默 bug 的入口。导入不该主动造出这种状态。
                val target = NodeWrite.nodeFile(nodesDir, node.title)
                if (target.exists()) throw NodeFileException("已有同名节点「${node.title}」")
                NodeWrite.atomicWrite(target, text, "import")
                added += node.title
            } catch (e: Exception) {
                failed += name to (e.message ?: e.javaClass.simpleName)
            }
        }
        return Result(added, failed)
    }

}
