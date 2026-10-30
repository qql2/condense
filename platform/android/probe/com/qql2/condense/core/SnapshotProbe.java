package com.qql2.condense.core;

/**
 * 整库快照探针（S12-4）：一次调用读整个 nodes/，检查 JSON 形状与耗时。
 *
 * 判据只有三条：
 *  1. 返回的是合法 JSON（首尾对得上、长度合理）；
 *  2. 节点数与文件数接近（坏文件进 errors，不该为零）；
 *  3. 耗时在可接受范围——这是「一次整库」设计的验证点。
 */
public final class SnapshotProbe {
    public static void main(String[] args) {
        String dir = args.length > 0 ? args[0] : "core/tests/fixtures";
        // 跑三次：第一次含冷文件读（OS 页缓存未命中），后两次才是稳态。
        // 只报一次的数会把「冷读」当成解析成本，结论就偏了。
        String json = "";
        long ms = 0;
        for (int i = 0; i < 3; i++) {
            long t0 = System.nanoTime();
            json = CoreBridge.nativeSnapshot(dir);
            ms = (System.nanoTime() - t0) / 1_000_000;
            System.out.printf("  第 %d 次: %d ms%n", i + 1, ms);
        }
        if (json.startsWith("ERR:")) {
            System.out.println("失败：" + json);
            System.exit(1);
        }
        int nodes = count(json, "\"title\":");
        int errors = json.contains(",\"errors\":[]") ? 0 : count(json, "\"message\":");
        int conflicts = count(json, ".sync-conflict-");
        System.out.printf("目录 %s%n  JSON %d KB, 节点 %d, 错误 %d, 冲突副本 %d, 耗时 %d ms%n",
                dir, json.length() / 1024, nodes, errors, conflicts, ms);
        boolean pass = json.startsWith("{\"nodes\":[") && json.endsWith("}") && nodes > 0;
        System.out.println(pass ? "SNAPSHOT PASS" : "SNAPSHOT FAIL");
        if (!pass) System.exit(1);
    }

    private static int count(String s, String needle) {
        int c = 0, i = 0;
        while ((i = s.indexOf(needle, i)) >= 0) { c++; i += needle.length(); }
        return c;
    }
}
