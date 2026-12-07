package com.qql2.condense.core

/**
 * 内核（Rust）在手机端的入口（S12-3b）。
 *
 * 现在只接了**两个探针函数**：版本号与 md 往返。真正的业务接口（快照/认可/替换/合并/提取）
 * 在 S12-4 逐个接——那一步之前，这个类不该有业务逻辑。
 *
 * 加载用 runCatching：`.so` 没打进某些 ABI 时，**不能一进页面就崩**。
 * 失败信息要能显示出来（手感页会显示它），否则「为什么内核没生效」无从查起。
 */
object CoreBridge {

    /** 加载结果：null = 成功，否则是失败原因。 */
    val loadError: String? = runCatching {
        System.loadLibrary("condense_android")
    }.exceptionOrNull()?.let { it.javaClass.simpleName + ": " + (it.message ?: "") }

    /** 内核标识，例如 `condense-core 0.1.0`。没加载成功时返回 null。 */
    fun version(): String? =
        if (loadError != null) null else runCatching { nativeVersion() }.getOrNull()

    /**
     * md 读 → 写往返（逐字节应当相同）。返回 `ERR:…` 表示内核侧报错或崩溃被拦。
     * 这是「边界通不通」的自检，不参与业务。
     */
    fun roundtrip(md: String): String? =
        if (loadError != null) null else runCatching { nativeRoundtrip(md) }.getOrNull()

    /** 提取第 1 段：返回 {system,user,knownDropped} 的 JSON。 */
    fun extractPrompt(rawDir: String, nodesDir: String, name: String): String? =
        if (loadError != null) null else runCatching { nativeExtractPrompt(rawDir, nodesDir, name) }.getOrNull()

    /**
     * 提取第 1 段（分段版，S187）：正文由调用方给，用于长材料切段后逐段提取。
     *
     * 为什么不复用 [extractPrompt]：那条路要求正文以文件形式躺在 rawDir 里。
     * 为了切段去伪造「材料名#段2.md」，材料列表会多出一堆假材料、
     * 「已提取」判据也会认错对象——代价比多一个 JNI 入口大得多。
     */
    fun extractPromptText(rawDir: String, nodesDir: String, name: String, text: String): String? =
        if (loadError != null) null
        else runCatching { nativeExtractPromptText(rawDir, nodesDir, name, text) }.getOrNull()

    /** 提取第 2 段：模型返回内容 → 落盘，返回统计 JSON。 */
    fun extractApply(
        rawDir: String,
        nodesDir: String,
        outDir: String,
        name: String,
        content: String,
        model: String,
    ): String? =
        if (loadError != null) null
        else runCatching { nativeExtractApply(rawDir, nodesDir, outDir, name, content, model) }.getOrNull()

    /** 通用写操作（op + JSON 参数）。失败返回 null。 */
    fun op(nodesDir: String, op: String, argsJson: String): String? =
        if (loadError != null) null else runCatching { nativeOp(nodesDir, op, argsJson) }.getOrNull()

    /** 认可一个节点，返回 JSON。失败返回 null。 */
    fun approve(nodesDir: String, title: String): String? =
        if (loadError != null) null else runCatching { nativeApprove(nodesDir, title) }.getOrNull()

    /** title → 文件名（含 .md）。文件名规则只有内核这一份。 */
    fun filenameForTitle(title: String): String? =
        if (loadError != null) null else runCatching { nativeFilenameForTitle(title) }.getOrNull()

    /** 整库快照（JSON）。失败返回 null。 */
    fun snapshot(nodesDir: String): String? =
        if (loadError != null) null else runCatching { nativeSnapshot(nodesDir) }.getOrNull()

    private external fun nativeVersion(): String

    private external fun nativeSnapshot(nodesDir: String): String

    private external fun nativeApprove(nodesDir: String, title: String): String

    private external fun nativeOp(nodesDir: String, op: String, argsJson: String): String

    private external fun nativeExtractPrompt(rawDir: String, nodesDir: String, name: String): String

    private external fun nativeExtractPromptText(
        rawDir: String,
        nodesDir: String,
        name: String,
        text: String,
    ): String

    private external fun nativeExtractApply(
        rawDir: String,
        nodesDir: String,
        outDir: String,
        name: String,
        content: String,
        model: String,
    ): String

    private external fun nativeFilenameForTitle(title: String): String

    private external fun nativeRoundtrip(md: String): String
}
