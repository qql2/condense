package com.qql2.condense.core;

/**
 * 探针用的最小 Kotlin/Java 侧绑定（S12-3）。
 *
 * 方法名必须与 Rust 侧符号一致：`Java_com_qql2_condense_core_CoreBridge_nativeXxx`。
 * 这个类将来会被真正的 Kotlin 适配层取代；先在这里验「符号能绑上、字符串能过去」。
 */
public final class CoreBridge {
    static {
        System.loadLibrary("condense_android");
    }

    private CoreBridge() {}

    public static native String nativeVersion();

    public static native String nativeRoundtrip(String md);

    /** title → 文件名（含 .md）。文件名规则只有内核这一份。 */
    public static native String nativeFilenameForTitle(String title);

    /** 提取第 1 段：返回 {system, user, knownDropped}。 */
    public static native String nativeExtractPrompt(String rawDir, String nodesDir, String name);

    /** 提取第 2 段：模型返回内容 → 落盘，返回统计 JSON。 */
    public static native String nativeExtractApply(
            String rawDir, String nodesDir, String name, String content, String model);

    /** 通用写操作：op(dir, name, argsJson) → JSON。 */
    public static native String nativeOp(String nodesDir, String op, String argsJson);

    /** 认可一个节点（候选 → 正式）。返回 JSON。 */
    public static native String nativeApprove(String nodesDir, String title);

    /** 整库快照：返回 JSON 字符串。 */
    public static native String nativeSnapshot(String nodesDir);

    /** 原样返回：基准用，单独量跨语言拷贝的成本。 */
    public static native String nativeEcho(String s);
}
