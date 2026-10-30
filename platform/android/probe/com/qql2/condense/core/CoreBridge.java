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

    /** 整库快照：返回 JSON 字符串。 */
    public static native String nativeSnapshot(String nodesDir);

    /** 原样返回：基准用，单独量跨语言拷贝的成本。 */
    public static native String nativeEcho(String s);
}
