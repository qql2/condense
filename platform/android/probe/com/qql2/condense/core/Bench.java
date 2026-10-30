package com.qql2.condense.core;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 边界开销微基准（回答「换成 JNI 会不会更慢」）。
 *
 * 三个数决定结论：
 *  1. 一次空调用（版本号）的往返成本 → 纯 JNI 开销；
 *  2. 每 KB 字符串的往返成本 → 编解码 + 拷贝的成本；
 *  3. 与「现在手机端解析 537 个节点」的量级对比（真机 217ms / 模拟器 1.9s）。
 */
public final class Bench {
    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args.length > 0 ? args[0] : "core/tests/fixtures");

        // 预热：JIT + 首次调用会把类加载、符号解析都算进去
        for (int i = 0; i < 2000; i++) CoreBridge.nativeVersion();

        int n1 = 20000;
        long t0 = System.nanoTime();
        for (int i = 0; i < n1; i++) CoreBridge.nativeVersion();
        long t1 = System.nanoTime();
        System.out.printf("空调用: %.2f µs/次 (%d 次)%n", (t1 - t0) / 1000.0 / n1, n1);

        // 取最大的 fixture 当负载
        String md = "";
        try (var s = Files.list(fixtures)) {
            for (Path p : s.filter(p -> p.toString().endsWith(".md")).toList()) {
                String t = Files.readString(p);
                if (t.length() > md.length()) md = t;
            }
        }
        int kb = md.getBytes(java.nio.charset.StandardCharsets.UTF_8).length / 1024;
        int n2 = 5000;
        for (int i = 0; i < 200; i++) CoreBridge.nativeRoundtrip(md);
        long t2 = System.nanoTime();
        for (int i = 0; i < n2; i++) CoreBridge.nativeRoundtrip(md);
        long t3 = System.nanoTime();
        double perCallUs = (t3 - t2) / 1000.0 / n2;
        System.out.printf("往返(读+写) %dKB: %.1f µs/次 → %.2f µs/KB (%d 次)%n", kb, perCallUs, perCallUs / Math.max(1, kb), n2);

        // 纯边界：同样的字符串原样进出，不含任何解析
        int n3 = 20000;
        for (int i = 0; i < 200; i++) CoreBridge.nativeEcho(md);
        long t4 = System.nanoTime();
        for (int i = 0; i < n3; i++) CoreBridge.nativeEcho(md);
        long t5 = System.nanoTime();
        double echoUs = (t5 - t4) / 1000.0 / n3;
        System.out.printf("纯边界(echo) %dKB: %.1f µs/次 → %.2f µs/KB%n", kb, echoUs, echoUs / Math.max(1, kb));
        System.out.printf("其中解析+写: %.1f µs/次（%.0f%%）%n", perCallUs - echoUs,
            100.0 * (perCallUs - echoUs) / perCallUs);

        // 537 个节点规模的等效估算（只算边界，不含解析）
        double perKb = perCallUs / Math.max(1, kb);
        System.out.printf("等效: 537 节点 × 2KB 的字符串往返 ≈ %.0f ms（仅边界）%n", perKb * 2 * 537 / 1000.0);
    }
}
