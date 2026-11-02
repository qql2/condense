package com.qql2.condense.data

import android.content.Context
import com.qql2.condense.core.CoreBridge
import java.io.File

/**
 * 原材料（`raw/`）—— S12-6 之后**只剩路径**，读写全在内核。
 *
 * 三类操作（列 / 收 / 归档）的实现都在 `core/src/materials.rs`，这里只是把
 * 「当前知识库的 raw 和 out 在哪」翻译成一次调用。之所以还留这个类：
 * 路径组装属于 App（库根目录怎么定只有 [LibraryRoot] 知道），而规则不属于 App。
 *
 * **「提取过没有」只有一个判据：提取缓存 `out/<材料名>.json` 在且 content 非空。**
 * 之前这里另立了一个标记文件 `raw/.extracted/<名>`，PC 端用缓存，于是同一条材料
 * 在两台机器上状态不一致：手机说提过、电脑又提一遍，白花一次模型调用，而材料级幂等
 * 又写不进去任何东西——事后极难解释。标记文件已删，**不做兼容迁移**：
 * 手机端此前从未写过提取缓存，升级后已提取的材料会显示「未提取」一次；
 * 重提取不会产生重复节点（材料级幂等），代价只是一次模型调用。
 * 保留标记文件当判据，等于把刚刚收敛掉的两套判据又装回去。
 */
object Materials {

    /** `<库根>/raw`。文件名就是材料的身份（引文靠它对齐），改库不影响。 */
    fun rawDir(context: Context): File = File(LibraryRoot.root(context), "raw")

    /**
     * `<库根>/out`：提取缓存放这里，和 PC 端 `--out` 同一约定。
     *
     * 放在库根而不是 App 私有目录：**缓存是「这篇提取过」的唯一物证**，
     * 它要跟着库一起被同步走，换设备才不会重花一次钱。
     */
    fun outDir(context: Context): File = File(LibraryRoot.root(context), "out")

    fun file(context: Context, name: String): File = File(rawDir(context), name)

    /**
     * 保证 `raw/` 与 `out/` 存在（S38）。
     *
     * 为什么必须显式建：内核的 `op` 入口有一条**通用前置检查**——`dir` 不是目录就直接回
     * 「目录不存在」，而 `material_put` 拿到的 `dir` 正是 `raw/`。新建的库、
     * 或者从电脑同步过来只带 `nodes/` 的库，`raw/` 根本不存在，
     * 于是**收材料这条路整个断掉**（报「Untitled.md: 目录不存在: …/raw」）。
     *
     * 建在这里而不是每个调用点：路径归 [rawDir] 管，那就该它在被用之前把目录备好。
     * 代价是一次 `mkdirs()`，失败也不抛——真建不出来时下一步的报错更有信息量。
     */
    fun ensureDirsFor(context: Context, root: File) {
        runCatching { File(root, "raw").mkdirs() }
        runCatching { File(root, "out").mkdirs() }
    }

    fun ensureDirs(context: Context) {
        runCatching { rawDir(context).mkdirs() }
        runCatching { outDir(context).mkdirs() }
    }

    /**
     * 内核不可用的原因（null = 可用）。
     *
     * 材料卡必须在界面上说出来：list 返回空列表时，用户看到的是「还没有材料」，
     * 而真相是「内核没加载」，这两件事的处置完全不同。
     */
    fun unavailableReason(): String? = CoreBridge.loadError?.let { "内核未加载：$it" }

    /** 材料清单。`extracted` 由内核按提取缓存判定。 */
    fun list(context: Context): List<CoreOps.Material> {
        ensureDirs(context)
        return CoreOps.materialList(rawDir(context), outDir(context))
    }

    /** 收一份材料。成功返回 null，失败返回可以直接给用户看的原因。 */
    fun put(context: Context, name: String, text: String): String? {
        ensureDirs(context)
        return runCatching { CoreOps.materialPut(rawDir(context), name, text) }.exceptionOrNull()?.message
    }

    /**
     * 把一份材料从 `raw/.archive` 拿回来（撤销移除，S41）。
     *
     * **不覆盖**：目标位置已有同名文件就报错。撤销不能把别的东西顶掉——
     * 那种"撤销反而毁掉一份材料"的情况，比不能撤销更糟。
     */
    fun unarchive(context: Context, name: String): String? {
        ensureDirs(context)
        return runCatching {
            val from = File(File(rawDir(context), ".archive"), name)
            val to = File(rawDir(context), name)
            if (!from.isFile) return "归档里没有这份材料"
            if (to.exists()) return "同名材料又出现了，不敢覆盖"
            from.renameTo(to).let { if (!it) "移回失败" else null }
        }.getOrElse { it.message ?: "移回失败" }
    }

    /** 把一份材料移进 `raw/.archive`。成功返回 null。**归档不删除**，可找回。 */
    fun archive(context: Context, name: String): String? =
        runCatching { CoreOps.materialArchive(rawDir(context), name) }.exceptionOrNull()?.message
}
