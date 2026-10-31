package com.qql2.condense.core;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 提取探针（S12-6）：不打真模型，用「手写的模型返回」验两段接口。
 *
 * 要验的不是模型好不好，是这三件：
 *  1. 提示词由内核生成（带行号正文；调用方拿到的就是能直接发的 system/user）；
 *  2. 落盘走内核的解析 + 合并 + 写盘，节点真的出现在目录里；
 *  3. 判据在内核里：引文对不上原文时必须报出来，而不是静默丢掉。
 */
public final class ExtractProbe {
    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("condense-extract");
        Path raw = Files.createDirectories(tmp.resolve("raw"));
        Path nodes = Files.createDirectories(tmp.resolve("nodes"));
        String name = "probe-material.md";
        String text = "触感是手机上唯一不经过视觉的反馈通道。\n确认表示做成了。\n";
        Files.writeString(raw.resolve(name), text);

        int pass = 0;
        int fail = 0;

        String p = CoreBridge.nativeExtractPrompt(raw.toString(), nodes.toString(), name);
        boolean hasSystem = p.contains("\"system\"");
        boolean hasNumbered = p.contains("1|触感是手机上唯一");
        boolean okPrompt = hasSystem && hasNumbered;
        report(okPrompt, "提示词含带行号正文");
        pass += okPrompt ? 1 : 0;
        fail += okPrompt ? 0 : 1;

        // 一条引文正确、一条故意写错：后者必须被降级并报出来（这是「可核对」的底线）
        String content = """
                {"nodes":[{"title":"触感的定位","statements":[
                  {"content":"触感是唯一不经过视觉的反馈通道","question":"触感是什么","kind":"ai_written",
                   "citations":[{"file":"__NAME__","line":1,"quote":"触感是手机上唯一不经过视觉的反馈通道"}]},
                  {"content":"确认用于表示成功","question":"确认表示什么","kind":"ai_written",
                   "citations":[{"file":"__NAME__","line":2,"quote":"这句话原文里没有"}]}
                ]}],"edges":[]}
                """.replace("__NAME__", name);

        String r = CoreBridge.nativeExtractApply(raw.toString(), nodes.toString(), name, content, "probe-model");
        System.out.println("apply: " + r);
        Path nodeFile = nodes.resolve("触感的定位.md");
        boolean wrote = Files.exists(nodeFile);
        String md = wrote ? Files.readString(nodeFile) : "";
        boolean candidate = md.contains("status: 候选");
        boolean hasCite = md.contains(name + ":1");
        boolean errReported = r.contains("citationErrors") && !r.contains("\"citationErrors\":[]");

        report(wrote, "节点文件已写入");
        report(candidate, "状态是候选");
        report(hasCite, "引文带 文件名:行号");
        report(errReported, "错引文被报出来（citationErrors 非空）");
        for (boolean b : new boolean[]{wrote, candidate, hasCite, errReported}) {
            pass += b ? 1 : 0;
            fail += b ? 0 : 1;
        }

        // 空内容：必须报错，不能静默成功（否则「提取成功但库里没东西」无从解释）
        String blank = CoreBridge.nativeExtractApply(raw.toString(), nodes.toString(), name, "", "probe-model");
        boolean rejected = blank.startsWith("ERR:");
        report(rejected, "空内容被拒");
        pass += rejected ? 1 : 0;
        fail += rejected ? 0 : 1;

        System.out.println("通过 " + pass + " / 失败 " + fail);
        System.out.println(fail == 0 ? "EXTRACT PASS" : "EXTRACT FAIL");
        if (fail != 0) {
            System.exit(1);
        }
    }

    private static void report(boolean b, String what) {
        System.out.println((b ? "  ok " : "  NG ") + what);
    }
}
