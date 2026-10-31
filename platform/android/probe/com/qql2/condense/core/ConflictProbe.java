package com.qql2.condense.core;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 冲突合并探针（S12-6）：三路合并走内核。
 *
 * 三件必须验的事：
 *  1. 分析能给出「逐条冲突 + 三方原文 + 合并结果」——界面靠这些渲染差异；
 *  2. 裁决没覆盖全部冲突时**必须拒绝**（少一处就是替用户做了决定）；
 *  3. 裁决覆盖后写回主文件、副本归档进 backup/、remaining 归零。
 */
public final class ConflictProbe {
    private static final String BASE = """
            ---
            title: 冲突测试
            status: 候选
            srs: {due: null, interval: 0, ease: 2.5, reps: 0}
            edges:
            built:
            ---

            # 冲突测试

            原始陈述。[^冲突测试-s1]

            [^冲突测试-s1]: ai_written · 2026-10-31T09:00 · m
                 依据《a.md:1》
                 > 原始

            """;

    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("condense-conflict");
        Path nodes = Files.createDirectories(tmp.resolve("nodes"));
        Path base = Files.createDirectories(tmp.resolve("base"));
        Path backup = Files.createDirectories(tmp.resolve("backup"));

        String main = "冲突测试.md";
        String copy = "冲突测试.md.sync-conflict-20261031-100000-AAAAAAA.md";
        Files.writeString(nodes.resolve(main), variant("我这边的改法"));
        Files.writeString(nodes.resolve(copy), variant("对方那边的改法"));
        Files.writeString(base.resolve(main), BASE);

        int pass = 0;
        int fail = 0;

        String list = CoreBridge.nativeOp(nodes.toString(), "conflict_list", "{}");
        boolean listed = list.contains(copy);
        report(listed, "列出冲突副本");
        pass += listed ? 1 : 0;
        fail += listed ? 0 : 1;

        String analyzeJson = CoreBridge.nativeOp(nodes.toString(), "conflict_analyze",
                "{\"baseDir\":\"" + esc(base.toString()) + "\",\"name\":\"" + esc(copy) + "\"}");
        System.out.println("analyze: " + head(analyzeJson, 260));
        boolean hasBase = analyzeJson.contains("\"hasBase\":true");
        boolean hasConflict = !analyzeJson.contains("\"conflicts\":[]");
        boolean hasTriple = analyzeJson.contains("\"mine\":{") && analyzeJson.contains("\"theirs\":{")
                && analyzeJson.contains("\"merged\":{");
        String conflictId = firstConflictId(analyzeJson);
        report(hasBase, "认定有基线");
        report(hasConflict, "分析出冲突项");
        report(hasTriple, "带回三方与合并结果");
        report(conflictId != null, "冲突项有稳定 id（" + conflictId + "）");
        for (boolean b : new boolean[]{hasBase, hasConflict, hasTriple, conflictId != null}) {
            pass += b ? 1 : 0;
            fail += b ? 0 : 1;
        }

        // ① 裁决不完整：必须拒绝（替用户决定是这一层最不能犯的错）
        String partial = CoreBridge.nativeOp(nodes.toString(), "conflict_apply",
                "{\"baseDir\":\"" + esc(base.toString()) + "\",\"backupDir\":\"" + esc(backup.toString())
                        + "\",\"name\":\"" + esc(copy) + "\",\"decisions\":{}}");
        boolean refused = partial.startsWith("ERR:") && partial.contains("没选");
        report(refused, "裁决不完整被拒：" + head(partial, 80));
        pass += refused ? 1 : 0;
        fail += refused ? 0 : 1;

        // ② 完整裁决（全部用我方）：写回主文件、归档副本
        Map<String, Boolean> decisions = allConflictIds(analyzeJson, false);
        StringBuilder d = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Boolean> e : decisions.entrySet()) {
            if (!first) {
                d.append(',');
            }
            first = false;
            d.append('"').append(esc(e.getKey())).append("\":").append(e.getValue());
        }
        d.append('}');
        String applied = CoreBridge.nativeOp(nodes.toString(), "conflict_apply",
                "{\"baseDir\":\"" + esc(base.toString()) + "\",\"backupDir\":\"" + esc(backup.toString())
                        + "\",\"name\":\"" + esc(copy) + "\",\"decisions\":" + d + "}");
        System.out.println("apply: " + applied);
        String after = Files.readString(nodes.resolve(main));
        boolean okApply = applied.contains("\"ok\":true");
        boolean keptMine = after.contains("我这边的改法");
        boolean copyGone = !Files.exists(nodes.resolve(copy));
        boolean archived = applied.contains("\"remaining\":0") && Files.exists(backup);
        report(okApply, "应用成功");
        report(keptMine, "主文件保留我方版本");
        report(copyGone, "冲突副本已离开 nodes/");
        report(archived, "remaining 归零");
        for (boolean b : new boolean[]{okApply, keptMine, copyGone, archived}) {
            pass += b ? 1 : 0;
            fail += b ? 0 : 1;
        }

        System.out.println("通过 " + pass + " / 失败 " + fail);
        System.out.println(fail == 0 ? "CONFLICT PASS" : "CONFLICT FAIL");
        if (fail != 0) {
            System.exit(1);
        }
    }

    private static String variant(String statement) {
        return """
                ---
                title: 冲突测试
                status: 候选
                srs: {due: null, interval: 0, ease: 2.5, reps: 0}
                edges:
                built:
                ---

                # 冲突测试

                %s。[^冲突测试-s1]

                [^冲突测试-s1]: ai_written · 2026-10-31T09:00 · m
                     依据《a.md:1》
                     > 原始

                """.formatted(statement);
    }

    private static String head(String s, int n) {
        return s.length() <= n ? s : s.substring(0, n) + "…";
    }

    /** 只在 conflicts 数组里找 id。节点内部的脚注 id 也叫 "id"，从整个 JSON 里扫会抓错。 */
    private static String firstConflictId(String json) {
        java.util.List<String> ids = conflictIds(json);
        return ids.isEmpty() ? null : ids.get(0);
    }

    private static java.util.List<String> conflictIds(String json) {
        java.util.List<String> out = new java.util.ArrayList<>();
        int start = json.indexOf("\"conflicts\":[");
        if (start < 0) {
            return out;
        }
        int end = json.indexOf("],\"notes\"", start);
        if (end < 0) {
            end = json.length();
        }
        int at = start;
        while (true) {
            int i = json.indexOf("\"id\":\"", at);
            if (i < 0 || i > end) {
                break;
            }
            out.add(readStr(json, i + 6));
            at = i + 6;
        }
        return out;
    }

    private static Map<String, Boolean> allConflictIds(String json, boolean value) {
        Map<String, Boolean> out = new LinkedHashMap<>();
        for (String id : conflictIds(json)) {
            out.put(id, value);
        }
        return out;
    }

    private static String readStr(String json, int from) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i >= 0 && i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '\\' && i + 1 < json.length()) {
                sb.append(json.charAt(++i));
                continue;
            }
            if (c == '"') {
                break;
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static String esc(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static void report(boolean b, String what) {
        System.out.println((b ? "  ok " : "  NG ") + what);
    }
}
