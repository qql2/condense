#!/usr/bin/env python3
"""S161：提取过程中点「停止」到底有没有效果（真机复现脚本）。

## 要查什么

用户反馈：「我点停止按钮，现在怎么没有效果？」

代码里「停止」是这么实现的（`DataScreen.kt` 的 `onCancel`）：

- `ExtractRunner.stopRequested = true` —— 标志位；
- 通知标题改成「正在停止：等这一篇收尾后结束」；
- **不动 socket、不取消 Job**：当前这一篇继续收完并落盘（S140 的设计）。

按设计，停止的语义是「不再开始**下一篇**」。但有两件事要实测：

1. 点了停止之后，App 还会不会**继续发新请求**？
   —— S161 加了断点续跑（`ExtractStream` 最多三轮），而 `stopRequested`
   只在**材料循环开头**检查，续跑那一层不知道这个标志。
   如果流在停止后失败，续跑会**再发一轮**，用户点了停止还在烧钱。
2. 面板上有没有立刻的反馈？
   —— `run.cancelled` 要等当前篇跑完才置位，所以点完按钮面板**看起来没反应**。

本脚本把这两件事量出来：点停止之后盯 `diag.log` 里还有没有新的 `chat 开始`，
以及通知标题变成了什么。

## 纪律

只碰测试机：开跑先 `check_device()` 核对型号 = RMX3357，不符直接退出。
不改任何系统设置。

## 用法

    python3 android/scripts/qa/repro_stop_button.py --endpoint http://127.0.0.1:8767/v1/chat/completions
"""
import argparse
import json
import os
import re
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import driver as qa  # noqa: E402

RESULT = "/tmp/s161_stop_result.json"

LIB = os.environ.get("QA_LIB", "/sdcard/Documents/Condense/repos/qa_tmp")
MATERIAL = os.environ.get("QA_MATERIAL", "qa_stop01.md")
MATERIAL_SRC = os.environ.get("QA_MATERIAL_SRC", "")

# 「停止」按钮在提取面板的右上角。先把面板拉出来才点得到。
STOP_TEXTS = ("停止",)


def find_and_tap(texts):
    """在当前界面里找含这些字的节点并点它。返回是否点到。"""
    xml = qa.ui_xml()
    for t in re.findall(r"<node[^>]+>", xml):
        txt = qa.node_text(t)
        if not any(k in txt for k in texts):
            continue
        b = re.search(r'bounds="([^"]+)"', t)
        c = qa.center(b.group(1)) if b else None
        if c:
            qa.tap(*c)
            return c
    return None


def prepare():
    """清空 QA 库并放一篇**没提取过**的材料进去。

    直接复用 `repro_bg_toggle.prepare()`：它处理了「文件名里的非 ASCII 会被设备
    shell 拆词」这个坑（先写 /sdcard/tmp_qa 再 cp），还有 `verify_library()`——
    少了 `nodes/` 目录时 `LibraryRoot.root()` 会**静默回落 default**，
    报出来的是「default/raw/xxx: open failed」，看着像文件坏了，其实是库切错了。
    """
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    import repro_bg_toggle as r
    r.MATERIAL = MATERIAL
    r.LIB = LIB
    r.prepare()


def start_app_and_extract():
    qa.sh("cmd statusbar collapse")
    qa.sh("am force-stop com.qql2.condense")
    qa.sh("am start -n com.qql2.condense/.MainActivity >/dev/null 2>&1")
    time.sleep(3.0)
    qa.sh("input tap 630 2260")  # 知识库 tab
    time.sleep(1.2)
    qa.sh("input swipe 540 700 540 1400 300")
    time.sleep(0.8)
    for _ in range(4):
        c = qa.click_text("提取未提取的")
        if c:
            return c
        qa.sh("input swipe 540 700 540 1400 300")
        time.sleep(0.8)
    return None


def open_sheet():
    """把提取面板拉出来（点通知栏那条通知）。"""
    qa.sh("cmd statusbar collapse")
    time.sleep(0.4)
    qa.sh("cmd statusbar expand-notifications")
    time.sleep(0.9)
    hit = None
    xml = qa.ui_xml()
    for t in re.findall(r"<node[^>]+>", xml):
        txt = qa.node_text(t)
        if "提取" not in txt:
            continue
        b = re.search(r'bounds="([^"]+)"', t)
        c = qa.center(b.group(1)) if b else None
        if c:
            hit = c
            break
    if hit:
        qa.tap(*hit)
        time.sleep(1.2)
    qa.sh("cmd statusbar collapse")
    return hit is not None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument(
        "--endpoint",
        default="https://www.packyapi.ai/v1/chat/completions",
        help="模型接口地址。传空串表示不改。",
    )
    ap.add_argument("--wait-before-stop", type=float, default=25.0,
                    help="开跑后等多久点停止（要等流真的跑起来）")
    ap.add_argument("--watch-seconds", type=float, default=120.0,
                    help="点完停止后再盯多久")
    args = ap.parse_args()

    qa.check_device()
    prepare()
    if args.endpoint:
        # 借 repro_bg_toggle 的那套写入方式
        sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
        import repro_bg_toggle as r
        r.set_endpoint(args.endpoint)

    diag_before = qa.sh("run-as com.qql2.condense cat files/diag.log")
    started = start_app_and_extract()
    if not started:
        raise SystemExit("✗ 没找到「提取未提取的」按钮")

    time.sleep(args.wait_before_stop)

    # 切后台 → 点通知栏把面板拉回来 → 点「停止」
    qa.sh("input keyevent KEYCODE_HOME")
    time.sleep(1.5)
    sheet = open_sheet()
    stop_at = time.time()
    hit = find_and_tap(STOP_TEXTS) if sheet else None
    notif_right_after, _ = qa.notif()

    # 点完停止之后继续盯：还有没有新的请求发出去？
    seen = []
    t_end = stop_at + args.watch_seconds
    while time.time() < t_end:
        titles, texts = qa.notif()
        seen.append((round(time.time() - stop_at, 1), titles[:1], texts[:1]))
        if any(t.startswith(("提取完成", "提取失败", "已停止")) for t in titles):
            time.sleep(1.5)
            break
        time.sleep(2.0)

    diag_after = qa.sh("run-as com.qql2.condense cat files/diag.log")
    new_diag = (diag_after[len(diag_before):] if diag_after.startswith(diag_before)
                else diag_after).splitlines()

    chats = [l for l in new_diag if "chat 开始" in l]
    result = {
        "sheet_opened": sheet,
        "stop_button_found": hit is not None,
        "notif_right_after_stop": notif_right_after,
        "chats_after_start": chats,
        "diag": new_diag,
        "notif_samples": seen[-6:],
    }
    with open(RESULT, "a") as f:
        f.write(json.dumps(result, ensure_ascii=False) + "\n")

    print("=== 停止按钮复现 ===")
    print("面板打开：%s   停止按钮点到：%s" % (sheet, hit is not None))
    print("点完立刻的通知标题：%s" % notif_right_after)
    print("--- 这一炉一共发了几次请求 ---")
    for c in chats:
        print("  " + c)
    print("--- 新增 diag ---")
    for l in new_diag:
        print("  " + l)
    print("--- 停止之后的通知 ---")
    for s in seen[-6:]:
        print("  +%6.1fs  %s | %s" % s)
    qa.shot("stop_button")


if __name__ == "__main__":
    main()
