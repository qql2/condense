#!/usr/bin/env python3
"""S161：切后台 + 反复点通知栏 → 提取失败 的复现脚本。

## 这个脚本要复现什么

用户的操作序列（主力机 vivo PD2408 / Android 15 上手工复现，两次都失败）：

    开始提取 → 切后台 → 从通知栏点进去 → 看几秒 → 再切后台 → 再点进去 ……

间隔 3~5 秒，多来几次就会「提取失败」。主力机 diag.log 里的现场：

    chat 开始 host=www.packyapi.ai body=8710字 stream=true 读超时=120s(空闲)
    chat #1 等回复 272729ms 已发19704B SocketException: Software caused connection abort
    chat 第 2 次尝试（上次：发出去了但没等到回复，272 秒后断开（SocketException）…）
    chat #2 等回复 27143ms 已发19704B SocketException: Software caused connection abort
    extract 完成：节点+0 合并0 关系+0 去重0 悬空0 跳过0 失败1

关键：**重试是从零重来**（第 2 次尝试又把整个 body 发了一遍），
所以第一次已经跑掉的 272 秒 / 几万 token 全部作废，第二遍再断一次就整篇归零。

## 两种模式

- `--mode tap`（默认）：**真·通知栏点击**。下拉通知栏 → uiautomator dump →
  找到提取通知 → 按坐标点 → 收起通知栏。走的是 PendingIntent 本体。
- `--mode amstart`：用 `am start --ez open_extract true --activity-clear-top
  --activity-single-top` 投递**完全等价**的 Intent（同一个 Activity、同一个 extra、
  同样的两个 flag）。更快更稳，用来排除「通知栏本身」这个变量。

## 纪律

只碰测试机：开跑先 `check_device()` 核对型号 = RMX3357，不符直接退出。
不改任何系统设置。

## 用法

    python3 android/scripts/qa/repro_bg_toggle.py --cycles 12 --gap 4
    python3 android/scripts/qa/repro_bg_toggle.py --mode amstart --cycles 20 --gap 3
"""
import argparse
import json
import os
import re
import subprocess
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import driver as qa  # noqa: E402

LIB = os.environ.get("QA_LIB", "/sdcard/Documents/Condense/repos/qa_tmp")
MATERIAL = os.environ.get("QA_MATERIAL", "qa_bg01.md")
PREFS = "condense_app.xml"
RESULT = "/tmp/s161_repro_result.json"


def set_library(path):
    """把 App 的当前库指到 QA 库（App 必须先停，否则它退出时会把自己的偏好写回去）。"""
    qa.sh("am force-stop com.qql2.condense")
    time.sleep(1.0)
    cur = qa.sh("run-as com.qql2.condense cat shared_prefs/%s" % PREFS)
    if "<string name=\"library_path\">" in cur:
        cur = re.sub(
            r"<string name=\"library_path\">.*?</string>",
            "<string name=\"library_path\">%s</string>" % path,
            cur,
            flags=re.S,
        )
    else:
        cur = cur.replace(
            "</map>",
            "    <string name=\"library_path\">%s</string>\n</map>" % path,
        )
    qa.adb(["shell", "run-as com.qql2.condense sh -c 'cat > shared_prefs/%s'" % PREFS],
           inp=cur.encode())
    time.sleep(0.5)
    back = qa.sh("run-as com.qql2.condense cat shared_prefs/%s" % PREFS)
    if path not in back:
        raise SystemExit("✗ 库切换失败，当前仍是：%s" % back)


def set_endpoint(url):
    """把 App 的模型接口指向指定地址（默认指本机 mock 网关 8767）。

    写偏好必须在 App 停着的时候做：它在运行时持有内存副本，退出时会把自己的
    偏好写回去，把我们改的东西盖掉。
    """
    qa.sh("am force-stop com.qql2.condense")
    time.sleep(1.0)
    cur = qa.sh("run-as com.qql2.condense cat shared_prefs/condense-chat.xml")
    if "<string name=\"endpoint\">" in cur:
        cur = re.sub(
            r"<string name=\"endpoint\">.*?</string>",
            "<string name=\"endpoint\">%s</string>" % url,
            cur,
            flags=re.S,
        )
    else:
        cur = cur.replace(
            "</map>",
            "    <string name=\"endpoint\">%s</string>\n</map>" % url,
        )
    qa.adb(["shell", "run-as com.qql2.condense sh -c 'cat > shared_prefs/condense-chat.xml'"],
           inp=cur.encode())
    time.sleep(0.5)
    back = qa.sh("run-as com.qql2.condense cat shared_prefs/condense-chat.xml")
    if url not in back:
        raise SystemExit("✗ 接口地址没改成功：%s" % back)


def prepare():
    """清空 QA 库并放一篇**没提取过**的材料进去。"""
    qa.sh("mkdir -p %s/raw %s/out %s/nodes" % (LIB, LIB, LIB))
    qa.sh("rm -f %s/raw/* %s/out/* %s/nodes/*" % (LIB, LIB, LIB))
    src = os.environ.get("QA_MATERIAL_SRC")
    if src and os.path.isfile(src):
        body = open(src, "rb").read()
    else:
        body = (
        "# 网络排障速查\n\n"
        "## 1. 链路层\n"
        "排查网络故障先看链路层：网口指示灯不亮说明物理链路没起来，"
        "先换线换口，再看交换机端口状态。\n\n"
        "## 2. 网络层\n"
        "链路正常但 ping 不通网关，检查 IP 地址与子网掩码是否匹配，"
        "以及路由表里有没有默认路由。\n\n"
        "## 3. 传输层\n"
        "能 ping 通但端口不通，用 telnet 测目标端口，"
        "确认服务进程是否在监听、���火墙是否放行。\n\n"
        "## 4. 应用层\n"
        "端口通但业务失败，查应用日志与依赖服务健康状态，"
        "重点看超时配置与连接池是否耗尽。\n"
    ).encode()
    # 内容先进 /sdcard/tmp 再 cp：直接 tee 到目标路径，文件名里的非 ASCII 会被
    # 设备 shell 拆词（QA README 里踩过）。
    qa.sh("tee /sdcard/tmp_qa >/dev/null", inp=body)
    qa.sh("cp /sdcard/tmp_qa '%s/raw/%s'" % (LIB, MATERIAL))
    qa.sh("chmod 666 %s/raw/%s" % (LIB, MATERIAL))
    verify_library()


def verify_library():
    """确认 QA 库三个目录都在，且材料读得到。

    **为什么必须查**：`LibraryRoot.root()` 认库的条件是「路径存在 **且** 里面有 nodes/」，
    少一个就**静默回落 default** ——不报错、不提示，只是提取时去另一个库找材料，
    报出来的是「default/raw/xxx: open failed」，看着像文件坏了，其实是库切错了。
    """
    for sub in ("raw", "out", "nodes"):
        out = qa.sh("ls -ld %s/%s" % (LIB, sub))
        if LIB not in out or "No such file" in out:
            raise SystemExit("✗ QA 库缺 %s/：%s" % (sub, out.strip()))
    if MATERIAL not in qa.sh("ls %s/raw" % LIB):
        raise SystemExit("✗ 材料没写进去：%s/raw" % LIB)


def start_app_and_extract():
    # 先把通知栏收起来：上一次调试可能把它留在展开状态，
    # 那样后面的 tap 全打在快捷设置上（症状：找不到任何按钮）。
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


def tap_notification():
    """下拉通知栏 → 点提取那条通知 → 收起。返回是否点到了。

    四个坑（都踩过）：
    1. **顺序**：必须先点再收起。先收起再点，通知已经回到通知栏里，记下的坐标就失效。
    2. **不能滑动**：通知列表在展开状态下就**已经露出提取那条**（Quick Settings 在上、
       通知列表在下）。一滑动就把它推出可视区了 —— uiautomator dump 拍不到，
       结果是「点了 0 次通知」，看起来像脚本坏了。
    3. **先收起再展开**：`cmd statusbar expand-notifications` 对**已经展开**的
       通知栏是空操作，会停在 Quick Settings 那一屏。先 collapse 再 expand 才复位。
    4. **只认「提取」两个字**：系统通知里有「正在检查是否有系统和安全更新」，
       拿「正在」当关键词会点到系统通知上去。
    """
    qa.sh("cmd statusbar collapse")
    time.sleep(0.4)
    qa.sh("cmd statusbar expand-notifications")
    time.sleep(0.9)
    hit = None
    # 找不到就往下滚一屏再找一次（通知多的时候提取那条可能在更下面）
    for scroll in range(3):
        xml = qa.ui_xml()
        for t in re.findall(r"<node[^>]+>", xml):
            txt = qa.node_text(t)
            if "提取" not in txt:
                continue
            b = re.search(r'bounds="([^"]+)"', t)
            c = qa.center(b.group(1)) if b else None
            if c:
                # 点文字本身：它就在通知那一行的可点容器里，点它就会触发 contentIntent
                hit = c
                break
        if hit:
            break
        qa.sh("input swipe 540 1700 540 1100 300")
        time.sleep(0.8)
    if hit:
        qa.tap(*hit)
        time.sleep(0.8)
    qa.sh("cmd statusbar collapse")
    return hit is not None


def app_foreground():
    """App 现在是不是在前台。

    复现的**核心**就是「切后台 → 点通知栏进去」这个来回。
    光记「点了 N 次通知」不够——点歪了也算数。所以每次点完都要验一遍：
    点完 App 必须回到前台，否则这一轮就没复现到用户说的操作。
    """
    s = qa.sh("dumpsys activity activities | grep -E 'mResumedActivity|topResumedActivity'")
    return "com.qql2.condense" in s


def am_start_tap():
    """与通知 PendingIntent 完全等价的 Intent 投递。"""
    qa.sh(
        "am start -n com.qql2.condense/.MainActivity "
        "--ez open_extract true --activity-clear-top --activity-single-top"
    )
    return True


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--cycles", type=int, default=12)
    ap.add_argument("--gap", type=float, default=4.0)
    ap.add_argument("--mode", choices=["tap", "amstart"], default="tap")
    ap.add_argument("--max-seconds", type=float, default=420)
    ap.add_argument("--label", default="")
    ap.add_argument(
        "--endpoint",
        default="http://127.0.0.1:8767/v1/chat/completions",
        help="模型接口地址。默认指本机 mock 网关（可控地制造断流）。传空串表示不改。",
    )
    args = ap.parse_args()

    qa.check_device()
    label = args.label or ("bg_toggle_%s_c%d_g%g" % (args.mode, args.cycles, args.gap))

    diag_before = qa.sh("run-as com.qql2.condense cat files/diag.log")
    usage_before = qa.sh("run-as com.qql2.condense cat files/usage.jsonl")

    prepare()
    set_library(LIB)
    if args.endpoint:
        set_endpoint(args.endpoint)
    started = start_app_and_extract()
    if not started:
        raise SystemExit("✗ 没找到「提取未提取的」按钮")

    tap = tap_notification if args.mode == "tap" else am_start_tap
    t0 = time.time()
    samples = []
    taps = 0
    fg_after_tap = 0
    # 「上一次切后台」的时刻。
    #
    # 两个坑，都是「相对时长」和「绝对时刻」混着减：
    #   1. 不能拿上一次**采样**的时刻当基准——采样每 1 秒多一次，间隔永远比 gap 小；
    #   2. 更狠的是拿绝对时刻去减相对时长：(now-t0) - t0 是个大负数，条件**永远不成立**，
    #      于是点通知一次都没发生，而脚本看上去一切正常（症状：点通知次数 0）。
    # 所以这里统一用**绝对时刻**比。
    last_tap = t0
    while time.time() - t0 < args.max_seconds:
        elapsed = time.time() - t0
        if time.time() - last_tap >= args.gap:
            qa.sh("input keyevent KEYCODE_HOME")
            time.sleep(args.gap / 2)
            if tap():
                taps += 1
                if app_foreground():
                    fg_after_tap += 1
            last_tap = time.time()
        titles, texts = qa.notif()
        samples.append((round(elapsed, 1), titles, texts[:2]))
        if qa.terminal(titles):
            time.sleep(1.5)
            break
        time.sleep(1.0)

    diag_after = qa.sh("run-as com.qql2.condense cat files/diag.log")
    usage_after = qa.sh("run-as com.qql2.condense cat files/usage.jsonl")
    new_diag = (diag_after[len(diag_before):] if diag_after.startswith(diag_before)
                else diag_after).splitlines()
    new_usage = (usage_after[len(usage_before):] if usage_after.startswith(usage_before)
                 else usage_after).splitlines()

    result = {
        "label": label,
        "mode": args.mode,
        "material": MATERIAL,
        "lib": LIB,
        "taps": taps,
        "fg_after_tap": fg_after_tap,
        "elapsed": round(time.time() - t0, 1),
        "terminal": qa.terminal(qa.notif()[0]),
        "notification": [(s[0], s[1], s[2]) for s in samples],
        "diag": new_diag,
        "usage": new_usage,
    }
    with open(RESULT, "a") as f:
        f.write(json.dumps(result, ensure_ascii=False) + "\n")

    print("=== %s（%s）===" % (label, args.mode))
    print("点通知次数：%d（点完 App 回到前台 %d 次）  用时：%.1fs  终态出现：%s"
          % (taps, fg_after_tap, result["elapsed"], result["terminal"]))
    print("--- 通知序列（每行一条时间 + 标题）---")
    for s in samples:
        if s[1] or s[2]:
            print("  %6.1fs  %s | %s" % (s[0], s[1], s[2]))
    print("--- 新增 diag ---")
    for line in new_diag:
        print("  " + line)
    print("--- 新增 usage ---")
    for line in new_usage:
        print("  " + line)
    qa.shot(label)


if __name__ == "__main__":
    main()
