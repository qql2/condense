package com.qql2.condense.core;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

/**
 * JNI 边界的宿主探针：不装模拟器、不装 NDK，直接在本机 JVM 上验三件事。
 *
 * 1. 符号能绑上（否则 UnsatisfiedLinkError）；
 * 2. 共享 fixture 的 read → write 逐字节一致；
 * 3. 解析失败返回 `ERR:…` 而不是让进程崩。
 *
 * 用法：java -Djava.library.path=target/release -cp <out> com.qql2.condense.core.Probe <fixtures-dir>
 */
public final class Probe {
    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args.length > 0 ? args[0] : "core/tests/fixtures");
        System.out.println("版本: " + CoreBridge.nativeVersion());

        int ok = 0;
        int bad = 0;
        try (Stream<Path> files = Files.list(fixtures)) {
            for (Path p : files.filter(p -> p.toString().endsWith(".md")).sorted().toList()) {
                String md = Files.readString(p);
                String out = CoreBridge.nativeRoundtrip(md);
                if (out.equals(md)) {
                    ok++;
                } else {
                    bad++;
                    System.out.println("不一致: " + p.getFileName() + " 期望 " + md.length() + " 字节，得到 " + out.length());
                }
            }
        }
        System.out.println("往返一致: " + ok + "，不一致: " + bad);

        String err = CoreBridge.nativeRoundtrip("这不是节点文件");
        System.out.println("非法输入返回: " + err);

        boolean pass = bad == 0 && ok >= 5 && err.startsWith("ERR:");
        System.out.println(pass ? "PROBE PASS" : "PROBE FAIL");
        if (!pass) System.exit(1);
    }
}
