package com.qql2.condense.core;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 目标增删探针（S14）：验证 `goal_create` / `goal_delete` 真的改了 goals.json。
 *
 * 为什么不在模拟器上点：一是 `adb input text` 同步不到 Compose 的 TextFieldValue
 * （按钮一直 disabled），二是**更重要的**——库里那份 goals.json 是用户的真实学习计划，
 * 拿它当测试数据去点「删除」，删掉了没法回滚。探针在临时目录里跑，随便造随便删。
 *
 * 四件事：
 * 1. 从零建一个目标（原本没有 goals.json）→ 文件出现，结构合法，带一条 log；
 * 2. 重名被拒（不能靠「点一下没反应」来发现重名）；
 * 3. 再建第二个 → 两个都在，id 不同；
 * 4. 删一个 → 只剩下另一个；删不存在的 id 要报错而不是静默成功。
 */
public final class GoalsProbe {

    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("condense-goals");
        Path nodes = tmp.resolve("nodes");
        Files.createDirectories(nodes);
        // 内核的 op 收的是 nodesDir，goals.json 在它的父目录（与 Web 端同一约定）
        String dirArg = nodes.toString();

        String r1 = CoreBridge.nativeOp(dirArg, "goal_create", "{\"title\":\"第一个目标\"}");
        Path gf = tmp.resolve("goals.json");
        boolean created = Files.exists(gf) && r1.contains("\"ok\":true");
        String body = created ? Files.readString(gf) : "";
        boolean hasTitle = body.contains("第一个目标");
        boolean hasLog = body.contains("\"log\"");
        System.out.println("1) 从零新建 → " + r1 + " / 文件已建: " + created
                + " / 含标题: " + hasTitle + " / 带 log: " + hasLog);

        String r2 = CoreBridge.nativeOp(dirArg, "goal_create", "{\"title\":\"第一个目标\"}");
        boolean dupRejected = r2.startsWith("ERR:");
        System.out.println("2) 重名 → " + r2 + "（应被拒: " + dupRejected + "）");

        String r3 = CoreBridge.nativeOp(dirArg, "goal_create", "{\"title\":\"第二个目标\"}");
        String body3 = Files.readString(gf);
        int goalCount = countOccurrences(body3, "\"title\":\"第");
        String id1 = fieldOf(body3, "第一个目标");
        String id2 = fieldOf(body3, "第二个目标");
        boolean twoGoals = goalCount == 2 && !id1.isEmpty() && !id2.isEmpty() && !id1.equals(id2);
        System.out.println("3) 再建一个 → " + r3 + " / 两个都在: " + twoGoals + " / id 不同: " + !id1.equals(id2));

        String r4 = CoreBridge.nativeOp(dirArg, "goal_delete", "{\"id\":\"" + id2 + "\"}");
        String body4 = Files.readString(gf);
        boolean deleted = !body4.contains("第二个目标") && body4.contains("第一个目标");
        System.out.println("4) 删第二个 → " + r4 + " / 只剩第一个: " + deleted);

        String r5 = CoreBridge.nativeOp(dirArg, "goal_delete", "{\"id\":\"g不存在的id\"}");
        boolean missingRejected = r5.startsWith("ERR:");
        System.out.println("5) 删不存在的 → " + r5 + "（应报错: " + missingRejected + "）");

        // ── 节点侧权重（与 Web 端 /api/goal/adjust 同一个 goals::set_weight）──
        String gid = fieldOf(Files.readString(gf), "第一个目标");
        String r6 = CoreBridge.nativeOp(dirArg, "goal_set_weight",
                "{\"goalId\":\"" + gid + "\",\"title\":\"某节点\",\"weight\":3}");
        String b6 = Files.readString(gf);
        boolean added = r6.contains("\"ok\":true") && b6.contains("\"某节点\":3");
        System.out.println("6) 设为核心 → " + r6 + " / 已进目标且权重 3: " + added);

        String r7 = CoreBridge.nativeOp(dirArg, "goal_set_weight",
                "{\"goalId\":\"" + gid + "\",\"title\":\"某节点\",\"weight\":1}");
        String b7 = Files.readString(gf);
        boolean downgraded = b7.contains("\"某节点\":1") && !b7.contains("\"某节点\":3");
        System.out.println("7) 改成了解 → " + r7 + " / 权重变 1: " + downgraded);

        String r8 = CoreBridge.nativeOp(dirArg, "goal_set_weight",
                "{\"goalId\":\"" + gid + "\",\"title\":\"某节点\",\"weight\":0}");
        String b8 = Files.readString(gf);
        // 只认 nodes 里没有——log 里会留一条「移出「某节点」」，全文搜会说谎
        boolean removed = !b8.contains("\"某节点\":");
        System.out.println("8) 移出 → " + r8 + " / 已移除: " + removed);

        String r9 = CoreBridge.nativeOp(dirArg, "goal_set_weight",
                "{\"goalId\":\"g不存在\",\"title\":\"x\",\"weight\":2}");
        String r10 = CoreBridge.nativeOp(dirArg, "goal_set_weight",
                "{\"goalId\":\"" + gid + "\",\"title\":\"x\",\"weight\":5}");
        boolean badRejected = r9.startsWith("ERR:") && r10.startsWith("ERR:");
        System.out.println("9) 目标不存在 → " + r9 + "（应 ERR: " + r9.startsWith("ERR:") + "）");
        System.out.println("10) weight=5 → " + r10 + "（应 ERR: " + r10.startsWith("ERR:") + "）");

        boolean pass = created && hasTitle && hasLog && dupRejected && twoGoals
                && deleted && missingRejected && added && downgraded && removed && badRejected;
        System.out.println(pass ? "GOALS PASS" : "GOALS FAIL");
        if (!pass) System.exit(1);
    }

    private static int countOccurrences(String s, String sub) {
        int n = 0;
        int i = 0;
        while ((i = s.indexOf(sub, i)) >= 0) {
            n++;
            i += sub.length();
        }
        return n;
    }

    /** 粗暴地从 JSON 里取「标题是 xxx 的那个目标的 id」——探针只认自己的造数据。 */
    private static String fieldOf(String json, String title) {
        int t = json.indexOf("\"title\":\"" + title + "\"");
        if (t < 0) return "";
        int idKey = json.lastIndexOf("\"id\":\"", t);
        if (idKey < 0) return "";
        int start = idKey + "\"id\":\"".length();
        int end = json.indexOf('"', start);
        return end > start ? json.substring(start, end) : "";
    }
}
