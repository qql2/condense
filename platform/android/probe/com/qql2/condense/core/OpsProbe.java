package com.qql2.condense.core;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 写操作全家桶探针（S12-5）：改名 / 加边 / 改边 / 删边 / 埋卡。
 *
 * 全部在**临时副本**上跑。每个 op 只看两件事：返回 ok，且文件真的变了。
 * 这是「内核能改用户数据」的逐项证据——比一次 UI 点通更硬，也比它更省时间。
 */
public final class OpsProbe {
    public static void main(String[] args) throws Exception {
        Path src = Path.of(args.length > 0 ? args[0] : "core/tests/fixtures");
        Path tmp = Files.createTempDirectory("condense-ops");
        String file = null;
        int copied = 0;
        try (var s = Files.list(src)) {
            for (Path p : s.filter(p -> p.toString().endsWith(".md")).toList()) {
                if (file == null && Files.readString(p).contains("status: 候选")) {
                    file = p.getFileName().toString();
                    Files.copy(p, tmp.resolve(file));
                    copied++;
                } else if (copied < 2) {
                    Files.copy(p, tmp.resolve(p.getFileName().toString()));
                    copied++;
                }
                if (copied >= 2 && file != null) break;
            }
        }
        if (file == null) { System.out.println("SKIP"); return; }
        // fixture 的文件名不是 title 派生出来的：全按内核规则改一遍。
        // 先把「旧名 → 新名」算完再动，边遍历边改名会让后续条目指向已消失的路径。
        java.util.List<Path> mine = Files.list(tmp).toList();
        java.util.Map<Path, String> renames = new java.util.LinkedHashMap<>();
        for (Path p : mine) {
            String t = titleOf(Files.readString(p));
            String proper = CoreBridge.nativeFilenameForTitle(t);
            if (!proper.equals(p.getFileName().toString())) renames.put(p, proper);
        }
        for (var e : renames.entrySet()) Files.move(e.getKey(), tmp.resolve(e.getValue()));
        String snap = CoreBridge.nativeSnapshot(tmp.toString());
        String title = strBefore(snap, "\"status\":\"候选\"", "title");
        String proper = CoreBridge.nativeFilenameForTitle(title);
        // 上面统一改名时已经处理过候选文件，这里只更新变量
        file = proper;
        String snapFull = CoreBridge.nativeSnapshot(tmp.toString());
        String noteId = strAfter(snapFull, "\"footnoteId\":");
        String target = null;
        int from = 0;
        while (true) {
            int t = snapFull.indexOf("\"title\":\"", from);
            if (t < 0) break;
            String v = readStr(snapFull, t + 9);
            if (!v.equals(title)) { target = v; break; }
            from = t + 9;
        }
        if (target == null) { System.out.println("SKIP: 只有一个节点"); return; }
        System.out.println("主语: " + title + " / 目标: " + target);

        int pass = 0, fail = 0;

        // ① 埋卡：srs.snooze 应有值
        String r = CoreBridge.nativeOp(tmp.toString(), "snooze", "{\"title\":\"" + esc(title) + "\"}");
        boolean ok = r.contains("\"ok\":true") && Files.readString(tmp.resolve(file)).contains("snooze:");
        pass += ok ? 1 : 0; fail += ok ? 0 : 1;
        System.out.println("snooze: " + r);

        // ② 加边：to 必须已存在（悬空边会被拒），用自己指自己最省事
        r = CoreBridge.nativeOp(tmp.toString(), "edge_add",
                "{\"title\":\"" + esc(title) + "\",\"to\":\"" + esc(target) + "\",\"type\":\"Mention\",\"note\":\"自指测试\"}");
        String edgeNote = strAfter(r, "\"noteId\":");
        ok = r.contains("\"ok\":true") && !edgeNote.isEmpty()
                && Files.readString(tmp.resolve(file)).contains("自指测试");
        pass += ok ? 1 : 0; fail += ok ? 0 : 1;
        System.out.println("edge_add: " + r);

        // ③ 改边：类型 Mention → Use
        r = CoreBridge.nativeOp(tmp.toString(), "edge_edit",
                "{\"title\":\"" + esc(title) + "\",\"noteId\":\"" + esc(edgeNote) + "\",\"type\":\"Use\"}");
        ok = r.contains("\"ok\":true") && Files.readString(tmp.resolve(file)).contains("type: Use");
        pass += ok ? 1 : 0; fail += ok ? 0 : 1;
        System.out.println("edge_edit: " + r);

        // ④ 删边
        r = CoreBridge.nativeOp(tmp.toString(), "edge_remove",
                "{\"title\":\"" + esc(title) + "\",\"noteId\":\"" + esc(edgeNote) + "\"}");
        ok = r.contains("\"ok\":true") && !Files.readString(tmp.resolve(file)).contains("自指测试");
        pass += ok ? 1 : 0; fail += ok ? 0 : 1;
        System.out.println("edge_remove: " + r);

        // ⑤ 改名：文件名跟着变（脚注 id 不许变）
        String newTitle = title + "-改名";
        r = CoreBridge.nativeOp(tmp.toString(), "rename",
                "{\"title\":\"" + esc(title) + "\",\"newTitle\":\"" + esc(newTitle) + "\"}");
        Path renamed = tmp.resolve(CoreBridge.nativeFilenameForTitle(newTitle));
        ok = r.contains("\"ok\":true") && Files.exists(renamed)
                && Files.readString(renamed).contains(noteId);
        pass += ok ? 1 : 0; fail += ok ? 0 : 1;
        System.out.println("rename: " + r);

        // ⑥ 导入：合法节点写进去；同一份再导一次必须被拒（同名跳过，不是另存一份）
        String node = "---\ntitle: 导入探针节点\nstatus: 候选\nsrs: {due: null, interval: 0, ease: 2.5, reps: 0}\nedges:\nbuilt:\n---\n\n# 导入探针节点\n\n一句话。[^导入探针节点-s1]\n\n[^导入探针节点-s1]: ai_inferred · 2026-10-31T07:00 · m\n";
        String imp = "{\"text\":\"" + esc(node) + "\"}";
        r = CoreBridge.nativeOp(tmp.toString(), "import_node", imp);
        ok = r.contains("\"ok\":true") && Files.exists(tmp.resolve("导入探针节点.md"));
        pass += ok ? 1 : 0; fail += ok ? 0 : 1;
        System.out.println("import_node: " + r);

        String againImp = CoreBridge.nativeOp(tmp.toString(), "import_node", imp);
        ok = againImp.contains("已有同名节点");
        pass += ok ? 1 : 0; fail += ok ? 0 : 1;
        System.out.println("import_node(重复): " + againImp);

        System.out.println("通过 " + pass + " / 失败 " + fail);
        System.out.println(fail == 0 ? "OPS PASS" : "OPS FAIL");
        if (fail != 0) System.exit(1);
    }

    private static String strBefore(String json, String anchor, String field) {
        int st = json.indexOf(anchor);
        int t = json.lastIndexOf("\"" + field + "\":\"", st);
        return readStr(json, t + field.length() + 4);
    }

    private static String strAfter(String json, String field) {
        int t = json.indexOf(field);
        if (t < 0) return "";
        return readStr(json, t + field.length() + 1);
    }

    private static String readStr(String json, int from) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i >= 0 && i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '\\' && i + 1 < json.length()) { sb.append(json.charAt(++i)); continue; }
            if (c == '"') break;
            sb.append(c);
        }
        return sb.toString();
    }

    private static String titleOf(String md) {
        for (String line : md.split("\n")) {
            if (line.startsWith("title: ")) {
                String v = line.substring(7).trim();
                if (v.startsWith("\"") && v.endsWith("\"") && v.length() > 1) v = v.substring(1, v.length() - 1);
                return v;
            }
        }
        return "unknown";
    }

    private static String esc(String s) { return s.replace("\\", "\\\\").replace("\"", "\\\""); }
}
