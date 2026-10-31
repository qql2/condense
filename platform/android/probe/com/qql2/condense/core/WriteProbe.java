package com.qql2.condense.core;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 写路径探针（S12-5）：在**临时副本**上跑认可，验证「内核能改文件」这件事。
 *
 * 绝不在真库上跑：写探针的目标是证明能力，不是证明胆子。
 *
 * 标题**从内核快照里取**，不自己解析 frontmatter——第一次就是自作聪明解析
 * `title: "…"` 时没去引号，于是传给内核一个带引号的标题，报「找不到节点文件」。
 * 组件的输出应该由组件自己解释。
 */
public final class WriteProbe {
    public static void main(String[] args) throws Exception {
        Path src = Path.of(args.length > 0 ? args[0] : "core/tests/fixtures");
        Path tmp = Files.createTempDirectory("condense-write");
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
        if (candidate == null) {
            System.out.println("SKIP: 没有候选态 fixture");
            return;
        }

        // fixture 的文件名是 node_xxx.md，与 title 不对应；内核按 title→文件名找文件，
        // 所以先按**内核自己的规则**改名，别在探针里另写一份规则
        String snap0 = CoreBridge.nativeSnapshot(tmp.toString());
        String t0 = titleOfCandidate(snap0);
        if (t0 != null) {
            String proper = CoreBridge.nativeFilenameForTitle(t0);
            if (!proper.equals(candidate)) {
                Files.move(tmp.resolve(candidate), tmp.resolve(proper));
                candidate = proper;
            }
        }

        String snap = CoreBridge.nativeSnapshot(tmp.toString());
        String title = titleOfCandidate(snap);
        if (title == null) {
            System.out.println("SKIP: 快照里没有候选节点");
            return;
        }
        System.out.println("候选节点: " + title);

        String out = CoreBridge.nativeApprove(tmp.toString(), title);
        String after = Files.readString(tmp.resolve(candidate));
        boolean formal = after.contains("status: 正式") || after.contains("status: 你的");
        System.out.println("认可结果: " + out);
        System.out.println("文件状态已变: " + formal);

        // 再认一次：必须幂等（不能把「你的」降级成「正式」）
        String again = CoreBridge.nativeApprove(tmp.toString(), title);
        System.out.println("重复认可: " + again);
        boolean pass = out.contains("\"ok\":true") && formal
                && (again.contains("already_formal") || again.contains("already_yours"));
        System.out.println(pass ? "WRITE PASS" : "WRITE FAIL");
        if (!pass) System.exit(1);
    }

    /** 在快照 JSON 里找 status=候选 的那个节点，取它前面最近的 title。 */
    private static String titleOfCandidate(String json) {
        int st = json.indexOf("\"status\":\"候选\"");
        if (st < 0) return null;
        int t = json.lastIndexOf("\"title\":\"", st);
        if (t < 0) return null;
        int from = t + "\"title\":\"".length();
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '\\' && i + 1 < json.length()) {
                sb.append(json.charAt(++i));
                continue;
            }
            if (c == '"') break;
            sb.append(c);
        }
        return sb.toString();
    }
}
