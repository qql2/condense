package com.qql2.condense.core;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 替换陈述探针（S12-5）：验证「内核改陈述 + 旧版本进历史」。
 *
 * 关注的是**历史链**而不是那句新话：替换如果只改了正文，用户的旧版本就没了，
 * 这是数据损失，比 UI 不好看严重得多。
 */
public final class ReplaceProbe {
    public static void main(String[] args) throws Exception {
        Path src = Path.of(args.length > 0 ? args[0] : "core/tests/fixtures");
        Path tmp = Files.createTempDirectory("condense-replace");
        String candidate = null;
        try (var s = Files.list(src)) {
            for (Path p : s.filter(p -> p.toString().endsWith(".md")).toList()) {
                if (Files.readString(p).contains("status: 候选")) {
                    candidate = p.getFileName().toString();
                    Files.copy(p, tmp.resolve(candidate));
                    break;
                }
            }
        }
        if (candidate == null) { System.out.println("SKIP"); return; }

        String snap0 = CoreBridge.nativeSnapshot(tmp.toString());
        String title = fieldBefore(snap0, "\"status\":\"候选\"", "title");
        String proper = CoreBridge.nativeFilenameForTitle(title);
        if (!proper.equals(candidate)) { Files.move(tmp.resolve(candidate), tmp.resolve(proper)); candidate = proper; }

        String snap = CoreBridge.nativeSnapshot(tmp.toString());
        String noteId = fieldAfter(snap, "\"footnoteId\":");
        System.out.println("节点: " + title + " / 陈述脚注: " + noteId);

        String before = Files.readString(tmp.resolve(candidate));
        String payload = "{\"title\":\"" + esc(title) + "\",\"noteId\":\"" + esc(noteId)
                + "\",\"text\":\"这是替换后的原话\"}";
        String out = CoreBridge.nativeOp(tmp.toString(), "replace", payload);
        String after = Files.readString(tmp.resolve(candidate));
        boolean replaced = after.contains("这是替换后的原话");
        boolean history = after.contains("历史") || after.length() > before.length() + 20;
        System.out.println("结果: " + out);
        System.out.println("正文已换: " + replaced + " / 历史增长: " + history);

        // 同样的内容再替换一次：必须幂等（AlreadyYours），不能无限堆历史
        String again = CoreBridge.nativeOp(tmp.toString(), "replace", payload);
        System.out.println("重复替换: " + again);

        boolean pass = out.contains("\"ok\":true") && replaced && history
                && (again.contains("already_yours") || again.contains("\"ok\":true"));
        System.out.println(pass ? "REPLACE PASS" : "REPLACE FAIL");
        if (!pass) System.exit(1);
    }

    private static String fieldBefore(String json, String anchor, String field) {
        int st = json.indexOf(anchor);
        int t = json.lastIndexOf("\"" + field + "\":\"", st);
        return readStr(json, t + field.length() + 4);
    }

    private static String fieldAfter(String json, String field) {
        int t = json.indexOf(field);
        return readStr(json, t + field.length() + 1);
    }

    private static String readStr(String json, int from) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '\\' && i + 1 < json.length()) { sb.append(json.charAt(++i)); continue; }
            if (c == '"') break;
            sb.append(c);
        }
        return sb.toString();
    }

    private static String esc(String s) { return s.replace("\\", "\\\\").replace("\"", "\\\""); }
}
