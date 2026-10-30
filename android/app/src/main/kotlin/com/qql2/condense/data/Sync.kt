package com.qql2.condense.data

import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 同步基线：回答「手机上的哪些改动还没回传到 PC」。
 *
 * 手机没有 git，PC 也没法主动连手机（用户要求手机不依赖外部服务器）。所以回传
 * 只能做「手机上攒改动 → 导出成包 → 人拿到 PC」，而「哪些改了」需要一个基线：
 *
 * - **基线 = 上一次「手机和 PC 一致」时的每个文件的指纹**；
 * - 之后任何 add/modify/delete 都是「待回传」。
 *
 * 为什么用**内容哈希**而不是 mtime：mtime 会被解压、拷贝、时区、adb push 的时机
 * 改掉——`push-data.sh` 一跑，537 个文件的 mtime 全部刷新，用 mtime 判断会让
 * 「刚同步完」看起来像「全都改过」。哈希是唯一稳的判据。
 *
 * 基线文件放 `knowledge/.sync-baseline.json`（点开头，节点扫描只看 `.md`，不会被当节点）。
 */
data class SyncBaseline(
    /** 文件名 → 内容哈希 */
    val files: Map<String, String>,
    /** 建立基线的时间（展示用） */
    val at: String,
) {
    companion object {
        val EMPTY = SyncBaseline(emptyMap(), "")
    }
}

/** 相对基线的差异。`added`/`modified` 是文件名，`deleted` 也是（内容已经没了，只能记名字）。 */
data class ChangeSet(
    val added: List<String>,
    val modified: List<String>,
    val deleted: List<String>,
) {
    val total: Int get() = added.size + modified.size + deleted.size
    val isEmpty: Boolean get() = total == 0

    /** 要打包的文件名（新增 + 修改；删除的只有名字）。按名字排序，包里顺序稳定。 */
    val toExport: List<String> get() = (added + modified).sorted()

    companion object {
        val EMPTY = ChangeSet(emptyList(), emptyList(), emptyList())
    }
}

private const val BASELINE_REL = "knowledge/.sync-baseline.json"

object Sync {

    fun baselineFile(context: android.content.Context): File =
        File(context.filesDir, BASELINE_REL)

    /** 导出目录（App 私有，用 `adb pull` 或文件管理器取）。 */
    fun exportDir(context: android.content.Context): File =
        File(context.filesDir, "export")

    /**
     * 一个节点文件的内容哈希。用 SHA-256 而不是 `hashCode()`：
     * 后者是 JVM 实现相关的 32 位值，撞了就是「改了但看不见」。
     */
    fun hashOf(file: File): String = try {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { ins ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }.take(32)
    } catch (e: Exception) {
        // 读不出来（权限/损坏）：用大小 + 名字做退化指纹，至少不会与空值混淆
        "err:${file.length()}:${file.name.hashCode()}"
    }

    /** 扫一遍 nodes/ 算当前指纹。 */
    fun fingerprint(nodesDir: File): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (f in (nodesDir.listFiles() ?: emptyArray()).sortedBy { it.name }) {
            if (!f.isFile || !isNodeFileName(f.name)) continue
            out[f.name] = hashOf(f)
        }
        return out
    }

    fun readBaseline(context: android.content.Context): SyncBaseline {
        val f = baselineFile(context)
        if (!f.isFile) return SyncBaseline.EMPTY
        return runCatching {
            val o = kotlinx.serialization.json.Json.parseToJsonElement(f.readText())
                as kotlinx.serialization.json.JsonObject
            val files = (o["files"] as? kotlinx.serialization.json.JsonObject)?.mapNotNull { (k, v) ->
                val s = (v as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return@mapNotNull null
                k to s
            }?.toMap() ?: emptyMap()
            val at = (o["at"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
            SyncBaseline(files, at)
        }.getOrDefault(SyncBaseline.EMPTY)
    }

    /** 把当前状态记成基线（=「手机和 PC 现在一致」）。 */
    fun writeBaseline(context: android.content.Context, nodesDir: File): SyncBaseline {
        val fp = fingerprint(nodesDir)
        val at = nowShanghai()
        val json = buildString {
            append("{\"at\":")
            append(quote(at))
            append(",\"files\":{")
            append(fp.entries.joinToString(",") { (k, v) -> quote(k) + ":" + quote(v) })
            append("}}")
        }
        val f = baselineFile(context)
        f.parentFile?.mkdirs()
        NodeWrite.atomicWrite(f, json, "sync-fingerprint")
        return SyncBaseline(fp, at)
    }

    /**
     * 相对基线算什么变了。
     *
     * 基线为空（从没建立过）时**不做任何假设**：全部算「新增」会让用户第一次就看到
     * 「537 个改动」，比不给信息更糟。所以空基线 → 返回 EMPTY，UI 引导先「标记已同步」。
     */
    fun diff(baseline: SyncBaseline, current: Map<String, String>): ChangeSet {
        if (baseline.files.isEmpty()) return ChangeSet.EMPTY
        val added = current.keys.filter { it !in baseline.files }.sorted()
        val modified = current.keys
            .filter { it in baseline.files && baseline.files[it] != current[it] }
            .sorted()
        val deleted = baseline.files.keys.filter { it !in current }.sorted()
        return ChangeSet(added, modified, deleted)
    }

    /**
     * 把改动打成一个 zip：包内 `nodes/<文件名>` + 一份 `CHANGES.md` 清单。
     *
     * 为什么带清单：删除的文件内容已经没了，只能靠文字告诉 PC 端「这几个要删」；
     * 另外 PC 端拿到包不解压也能先看一眼改了什么。
     */
    fun exportChanges(
        context: android.content.Context,
        nodesDir: File,
        changes: ChangeSet,
    ): File {
        val dir = exportDir(context)
        if (!dir.isDirectory && !dir.mkdirs()) {
            throw NodeFileException("建不了导出目录: $dir")
        }
        return buildZip(dir, nodesDir, changes)
    }

    /**
     * 真正的打包（不碰 Context，便于 JVM 单测直接验包内容）。
     * 返回写好的 zip 文件。
     */
    fun buildZip(dir: File, nodesDir: File, changes: ChangeSet): File {
        val stamp = nowShanghai().replace(":", "").replace("-", "").replace("T", "-")
        val out = File(dir, "changes-$stamp.zip")

        ZipOutputStream(out.outputStream().buffered()).use { zos ->
            zos.putNextEntry(ZipEntry("CHANGES.md"))
            zos.write(manifest(changes).toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            for (name in changes.toExport) {
                val f = File(nodesDir, name)
                if (!f.isFile) continue
                zos.putNextEntry(ZipEntry("nodes/$name"))
                f.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }
        return out
    }

    /** 包里的清单。PC 端按它执行：覆盖 nodes/、删掉 deleted 里列的。 */
    fun manifest(changes: ChangeSet): String = buildString {
        appendLine("# 手机改动 · ${nowShanghai()}")
        appendLine()
        appendLine("新增 ${changes.added.size} · 修改 ${changes.modified.size} · 删除 ${changes.deleted.size}")
        appendLine()
        if (changes.added.isNotEmpty()) {
            appendLine("## 新增（直接放进 nodes/）")
            changes.added.forEach { appendLine("- $it") }
            appendLine()
        }
        if (changes.modified.isNotEmpty()) {
            appendLine("## 修改（覆盖 nodes/ 里的同名文件）")
            changes.modified.forEach { appendLine("- $it") }
            appendLine()
        }
        if (changes.deleted.isNotEmpty()) {
            appendLine("## 删除（手机上删掉了，PC 端要手工删——包里没有内容可覆盖）")
            changes.deleted.forEach { appendLine("- $it") }
            appendLine()
        }
        appendLine("---")
        appendLine("提示：PC 端解压后先 `git status` 看一眼再提交。手机上的改动是手写的，")
        appendLine("可能和 PC 端的新改动冲突——文件级冲突（同一个文件两边都改）请人来看，")
        appendLine("不要机械覆盖。")
    }

    private fun quote(s: String): String =
        "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
}
