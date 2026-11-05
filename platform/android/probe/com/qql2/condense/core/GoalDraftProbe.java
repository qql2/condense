package com.qql2.condense.core;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.stream.Stream;

/**
 * AI 起草目标探针（S71）：`goal_draft_prompt` / `goal_save` 两个新 op。
 *
 * 为什么不做端到端：起草要真的调一次模型（花钱 + 依赖网络），而界面上那个输入框
 * 用 `adb input text` 打不进字（Compose TextFieldValue 不同步，老问题）。
 * 所以这里拆成两段验：
 * - 内核这半：提示词拼得对不对、保存落盘对不对（本探针）
 * - 模型那半：ChatApi + JSON 解析（GoalDraftTest 单测）
 * 中间那条「发请求」的线是复用的，没有新逻辑。
 *
 * 关键判据（都是踩过或可能踩的）：
 * 1. digest 里必须真的有节点（否则模型对着空清单瞎挑）
 * 2. 非法权重（9）要丢掉，而不是原样写进 goals.json
 * 3. 保存后 active 必须指向新目标 —— 否则建完还得手动切，等于白建
 * 4. 重名要报错，不能静默覆盖用户已有的学习计划
 */
public final class GoalDraftProbe {

    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("condense-draft");
        Path nodes = tmp.resolve("nodes");
        Files.createDirectories(nodes);
        // 用内核自带的夹具当节点：格式一定是合法的，探针不掺进格式问题
        Path fixtures = Path.of(args.length > 0 ? args[0] : "core/tests/fixtures");
        int copied = 0;
        try (Stream<Path> s = Files.list(fixtures)) {
            for (Path p : (Iterable<Path>) s.filter(f -> f.toString().endsWith(".md"))::iterator) {
                Files.copy(p, nodes.resolve(p.getFileName()), StandardCopyOption.REPLACE_EXISTING);
                if (++copied >= 4) break;
            }
        }
        String dirArg = nodes.toString();

        // 1) 提示词
        String r1 = CoreBridge.nativeOp(dirArg, "goal_draft_prompt",
                "{\"description\":\"我想搞懂渲染管线\"}");
        boolean hasSystem = r1.contains("\"system\":");
        boolean hasUser = r1.contains("\"user\":");
        boolean digestHasNodes = r1.contains("节点清单") && r1.contains(" · ");
        boolean hasAsk = r1.contains("我想搞懂渲染管线");
        System.out.println("1) 提示词 → 长度 " + r1.length() + " / system: " + hasSystem
                + " / user: " + hasUser + " / 清单有节点: " + digestHasNodes
                + " / 带上用户那句话: " + hasAsk);

        String r2 = CoreBridge.nativeOp(dirArg, "goal_draft_prompt", "{\"description\":\"   \"}");
        boolean emptyRejected = r2.startsWith("ERR:");
        System.out.println("2) 空描述 → " + r2 + "（应报错: " + emptyRejected + "）");

        // 3) 保存（含一个非法权重 9，应被丢掉）
        String save = "{\"title\":\"AI 起草的目标\",\"via\":\"draft\",\"nodes\":["
                + "{\"title\":\"甲\",\"weight\":3},"
                + "{\"title\":\"乙\",\"weight\":2},"
                + "{\"title\":\"丙\",\"weight\":9}]}";
        String r3 = CoreBridge.nativeOp(dirArg, "goal_save", save);
        Path gf = tmp.resolve("goals.json");
        String body = Files.exists(gf) ? Files.readString(gf) : "";
        boolean saved = body.contains("\"title\":\"AI 起草的目标\"");
        boolean droppedBad = !body.contains("\"丙\"");
        boolean twoNodes = body.contains("\"甲\"") && body.contains("\"乙\"");
        boolean viaDraft = body.contains("AI 起草");
        String idFromReply = between(r3, "\"id\":\"", "\"");
        boolean activeSet = !idFromReply.isEmpty() && body.contains("\"active\":\"" + idFromReply + "\"");
        System.out.println("3) 保存 → " + r3);
        System.out.println("   落盘: " + saved + " / 非法权重被丢: " + droppedBad
                + " / 两个合法节点: " + twoNodes + " / 日志写「AI 起草」: " + viaDraft
                + " / active 指向新目标: " + activeSet);

        // 4) 重名
        String r4 = CoreBridge.nativeOp(dirArg, "goal_save", save);
        boolean dupRejected = r4.startsWith("ERR:");
        System.out.println("4) 重名 → " + r4 + "（应被拒: " + dupRejected + "）");

        // 5) 空目标
        String r5 = CoreBridge.nativeOp(dirArg, "goal_save",
                "{\"title\":\"空的\",\"nodes\":[]}");
        boolean emptyGoalRejected = r5.startsWith("ERR:");
        System.out.println("5) 没有节点 → " + r5 + "（应被拒: " + emptyGoalRejected + "）");

        boolean pass = hasSystem && hasUser && digestHasNodes && hasAsk && emptyRejected
                && saved && droppedBad && twoNodes && viaDraft && activeSet
                && dupRejected && emptyGoalRejected;
        System.out.println();
        System.out.println(pass ? "GOAL DRAFT PASS（5/5）" : "GOAL DRAFT FAIL");
        if (!pass) System.exit(1);
    }

    private static String between(String s, String a, String b) {
        int i = s.indexOf(a);
        if (i < 0) return "";
        int j = s.indexOf(b, i + a.length());
        return j < 0 ? "" : s.substring(i + a.length(), j);
    }
}
