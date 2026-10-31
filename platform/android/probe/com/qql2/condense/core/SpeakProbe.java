package com.qql2.condense.core;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 口述入正文探针（S13）：验证 `speak` op 真的把话写进了 md。
 *
 * 为什么用探针而不是点 UI：这条路径的核心风险在「内核有没有按纪律写盘」，
 * 不在「按钮有没有反应」。UI 自动化在模拟器上试过三轮，`adb input text` 注入的文字
 * 进了 EditText 但 Compose 的 TextFieldValue 没同步（按钮一直是 disabled），
 * 再点下去只会得到「看起来没反应」这个假结论。探针一次跑完，还能复用。
 *
 * 三件事：
 * 1. 纯追加：新陈述带 `user · … · me` 脚注，节点转「你的」；
 * 2. 幂等：同一句话再说一遍，陈述数不变（不是又加一条）；
 * 3. 原文件其余内容逐字不动（引文、旧脚注、edges 都还在）。
 */
public final class SpeakProbe {

    public static void main(String[] args) throws Exception {
        Path src = Path.of(args.length > 0 ? args[0] : "core/tests/fixtures");
        Path tmp = Files.createTempDirectory("condense-speak");
        String title = null;
        Path target = null;

        // 挑一个「正式」的节点：speak 会把它转成「你的」，能直接看出状态变化
        for (Path p : Files.list(src).filter(p -> p.toString().endsWith(".md")).sorted().toList()) {
            String md = Files.readString(p);
            if (!md.contains("status: 正式")) continue;
            title = titleOf(md);
            String proper = CoreBridge.nativeFilenameForTitle(title);
            target = tmp.resolve(proper);
            Files.writeString(target, md);
            break;
        }
        if (title == null || target == null) {
            System.out.println("SKIP：没有 status 正式的 fixture");
            return;
        }

        String before = Files.readString(target);
        int stmtBefore = countLinesWith(before, "。[^");
        String text = "这是我用自己的话讲的一遍，用来验证口述能不能落进正文。";

        String r1 = CoreBridge.nativeOp(tmp.toString(), "speak",
                "{\"title\":\"" + title + "\",\"text\":\"" + text + "\"}");
        String after = Files.readString(target);

        boolean ok1 = r1.contains("\"ok\":true") && r1.contains("\"kind\":\"spoken\"");
        boolean hasUser = after.contains("user · ") && after.contains(" · me");
        boolean yours = after.contains("status: 你的");
        boolean keptOld = after.contains("[^") && after.length() > before.length();
        int stmtAfter = countLinesWith(after, "。[^");

        System.out.println("1) 纯追加 → " + r1);
        System.out.println("   新陈述带 user 脚注: " + hasUser + " / 节点转你的: " + yours
                + " / 旧内容还在: " + keptOld);
        System.out.println("   陈述数 " + stmtBefore + " → " + stmtAfter);

        // 幂等：同一句话再说一遍，不该多出一条
        String r2 = CoreBridge.nativeOp(tmp.toString(), "speak",
                "{\"title\":\"" + title + "\",\"text\":\"" + text + "\"}");
        String after2 = Files.readString(target);
        int stmtTwice = countLinesWith(after2, "。[^");
        boolean idem = stmtTwice == stmtAfter;
        System.out.println("2) 重复同一句 → " + r2);
        System.out.println("   陈述数 " + stmtAfter + " → " + stmtTwice + "（应当不变）: " + idem);

        // 3) 覆盖（absorb）：这段理解取代了某几条旧陈述
        //    旧陈述离场、新陈述进正文、旧的历史挂到新陈述下面。
        //    这是 Web 端 v0.9.37 的去重动作，手机端原来完全没有入口。
        String beforeAbsorb = after2;
        String oldFid = firstFootnoteId(beforeAbsorb);
        boolean absorbOk = false;
        boolean absorbIdem = false;
        int stmtAbsorbed = stmtTwice;
        if (oldFid != null) {
            String text2 = "换一种说法把这件事讲清楚，旧的几条可以退场了。";
            String r3 = CoreBridge.nativeOp(tmp.toString(), "speak",
                    "{\"title\":\"" + title + "\",\"text\":\"" + text2 + "\",\"absorbs\":[\"" + oldFid + "\"]}");
            String after3 = Files.readString(target);
            stmtAbsorbed = countLinesWith(after3, "。[^");
            boolean gone = !after3.contains("[" + oldFid + "]:");
            boolean historyKept = after3.contains("历史") || after3.contains("↳") || after3.contains("原话");
            absorbOk = r3.contains("\"kind\":\"absorbed\"") && gone && historyKept;
            System.out.println("3) 覆盖旧陈述 → " + r3);
            System.out.println("   旧陈述离场: " + gone + " / 历史保留: " + historyKept
                    + " / 陈述数 " + stmtTwice + " → " + stmtAbsorbed);

            String r4 = CoreBridge.nativeOp(tmp.toString(), "speak",
                    "{\"title\":\"" + title + "\",\"text\":\"" + text2 + "\",\"absorbs\":[\"" + oldFid + "\"]}");
            int stmtTwice2 = countLinesWith(Files.readString(target), "。[^");
            absorbIdem = stmtTwice2 == stmtAbsorbed;
            System.out.println("4) 重复覆盖 → " + r4 + "（陈述数应不变: " + absorbIdem + "）");
        }

        boolean pass = ok1 && hasUser && yours && keptOld && stmtAfter == stmtBefore + 1
                && idem && absorbOk && absorbIdem;
        System.out.println(pass ? "SPEAK PASS" : "SPEAK FAIL");
        if (!pass) System.exit(1);
    }

    /** 从 md 头部取 title（fixture 与内核输出同格式）。 */
    private static String titleOf(String md) {
        for (String line : md.split("\n")) {
            if (line.startsWith("title: ")) return line.substring("title: ".length()).trim();
        }
        return "";
    }

    /**
     * 正文里第一条**陈述**的脚注 id。
     *
     * 不能直接找第一个 `[^`：脚注区里的引文锚点（`[^e-ref]`）和「依据」里的标记
     * 会先出现，取到的是它们，absorb 会报「这几条陈述已经不在正文里了」。
     * 陈述脚注总是紧跟在句号后面（`。[^xxx]`），按这个形状找。
     */
    private static String firstFootnoteId(String md) {
        var m = java.util.regex.Pattern.compile("。\\[\\^([^\\]]+)\\]").matcher(md);
        return m.find() ? m.group(1) : null;
    }

    /** 数「陈述行」：正文里每条陈述后面跟一个脚注角标。 */
    private static int countLinesWith(String md, String marker) {
        int n = 0;
        for (String line : md.split("\n")) {
            if (line.contains(marker)) n++;
        }
        return n;
    }
}
