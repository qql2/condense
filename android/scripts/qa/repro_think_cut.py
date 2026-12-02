#!/usr/bin/env python3
"""S164：提取在**只收到思考、还没有正文**时被掐断 → 重试从零把整个 body 再发一遍。

## 为什么单独立一个脚本

真机现场（主力机 vivo V2408A / Android 15，2026-12-03 00:02）：

    chat 开始 ... body=9314字 已发21218B
    chat #1 等回复 35448ms ... 帧=672 SocketException: Software caused connection abort
    chat 第 2 次尝试（…已收到 672 帧 / 0 字）
    chat #2 等回复 107303ms ... 帧=165 SocketException: Software caused connection abort
    chat 开始 ... body=9314字 已发21218B      ← 第三遍，还是同一份 body

关键不是「断了」——**断是系统干的，改不了**。关键是断的那一刻**正文一个字都没有**：
672 帧全是思考，`ChatResult.Fail.partial` 只装正文，所以它是空的；
断点里也没有任何节点可捞。于是每一层都判定「什么都没收到 → 重发一遍」，
把已经付过钱的思考全扔掉。用户看到的就是「回来一次，从零字节重来一次」。

S161 的 `drop_after` / `drop_mid` 都是**先有正文再断**，正好绕开了这个形状。
本脚本用 mock 的 `think_forever` 把它做成确定性场景：只吐思考、永不吐正文，
断不断、什么时候断，交给设备（切后台）——和真机一模一样。

## 用法

    python3 android/scripts/qa/repro_think_cut.py            # 切后台 90 秒再回来
    python3 android/scripts/qa/repro_think_cut.py --bg 60
    python3 android/scripts/qa/repro_think_cut.py --stay     # 不切后台，只断流（对照）

只碰测试机（RMX3357）。
"""
import argparse
import os
import re
import subprocess
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import driver as qa            # noqa: E402
import repro_bg_toggle as bg   # noqa: E402

MOCK = os.path.join(HERE, "mock_gateway.py")
MODE = "/tmp/s140_qa_mode.txt"
COUNT = "/tmp/s140_qa_count.txt"
GLOG = "/tmp/s140_qa_log.txt"


def host_ip():
    """Mac 在局域网里的地址（手机要能打到 mock 网关）。"""
    for nic in ("en0", "en1"):
        p = subprocess.run(["ipconfig", "getifaddr", nic],
                           stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        ip = p.stdout.decode().strip()
        if ip:
            return ip
    raise SystemExit("✗ 取不到本机局域网 IP")


def ensure_mock():
    out = subprocess.run(["lsof", "-nP", "-iTCP:8767", "-sTCP:LISTEN"],
                         stdout=subprocess.PIPE).stdout.decode()
    if "mock_gateway" in out or "Python" in out:
        return None
    p = subprocess.Popen([sys.executable, MOCK],
                         stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    time.sleep(1.0)
    return p


def diag_lines():
    return qa.sh("run-as com.qql2.condense cat files/diag.log").splitlines()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--bg", type=int, default=90, help="切后台多少秒（0 = 不切）")
    ap.add_argument("--settle", type=int, default=15, help="开始提取后先跑多少秒再切后台")
    ap.add_argument("--after", type=int, default=12, help="回到前台后观察多少秒")
    ap.add_argument("--mode", default="think_forever",
                    choices=["think_forever", "drop_thinking"],
                    help="think_forever=只吐思考等系统掐；drop_thinking=mock 主动在思考阶段硬断")
    args = ap.parse_args()

    qa.check_device()
    proc = ensure_mock()

    ip = host_ip()
    print("mock 网关：http://%s:8767" % ip)
    bg.set_library(bg.LIB)
    bg.set_endpoint("http://%s:8767/v1/chat/completions" % ip)
    bg.prepare()

    open(MODE, "w").write(args.mode)
    open(COUNT, "w").write("0")
    open(GLOG, "w").close()

    before = len(diag_lines())
    hit = bg.start_app_and_extract()
    print("开始提取：", "点到了" if hit else "✗ 没点到按钮")
    if not hit:
        raise SystemExit(1)

    time.sleep(args.settle)
    t_bg = time.time()
    if args.bg > 0:
        qa.sh("input keyevent KEYCODE_HOME")
        print("已切后台，等 %d 秒…" % args.bg)
        time.sleep(args.bg)
        # 从通知栏点回去（走真实的 PendingIntent）
        ok = bg.tap_notification()
        print("点通知：", "回到 App" if ok else "✗ 没点到通知")
    time.sleep(args.after)

    lines = diag_lines()[before:]
    glog = open(GLOG).read().splitlines() if os.path.exists(GLOG) else []

    print("\n===== mock 网关看到的请求 =====")
    for l in glog:
        print("  " + l)

    print("\n===== 设备 diag.log =====")
    for l in lines[-30:]:
        print("  " + l)

    starts = [l for l in lines if "chat 开始" in l]
    bodies = re.findall(r"已发(\d+)B", "\n".join(lines))
    cuts = [l for l in lines if "SocketException" in l or "帧=" in l]
    zero = [l for l in cuts if re.search(r"/ 0 字", l)]

    def ts(line):
        # diag.log 的时间戳是 "MM-DD HH:MM:SS.mmm"，没有年份——按当月算秒数就够比先后。
        m = re.match(r"(\d+)-(\d+) (\d+):(\d+):(\d+)\.(\d+)", line.strip())
        if not m:
            return None
        mo, d, h, mi, se, ms = (int(x) for x in m.groups())
        return ((d * 24 + h) * 60 + mi) * 60 + se + ms / 1000.0

    # 「断了之后多久又发了一轮」——这是判定修复的关键量：
    # 秒级 = 传输层直接重发（旧行为）；只有等用户回来才出现 = 现在这版。
    gap = None
    if len(starts) >= 2 and cuts:
        t_cut = ts(cuts[0])
        t_next = ts(starts[1])
        if t_cut is not None and t_next is not None:
            gap = t_next - t_cut

    print("\n===== 判定 =====")
    print("  请求次数（chat 开始）：%d" % len(starts))
    print("  每轮发出字节：%s" % ", ".join(bodies))
    print("  零正文断流：%d 次" % len(zero))
    if gap is not None:
        print("  断流 → 下一轮请求的间隔：%.1f 秒" % gap)
    same = len(set(bodies)) == 1
    if len(starts) <= 1:
        verdict = "✓ 没有重发（只有一轮请求）"
    elif args.bg <= 0:
        # 对照跑：人一直在前台。这里重发一次是**预期**的（断了换条连接再试一次），
        # 判据只管「后台那一路」，别把对照跑也判成 bug。
        verdict = "✓ 前台对照：断了会立刻重发（预期，共 %d 次）" % len(starts)
    elif same and gap is not None and gap < 5:
        verdict = "✗ 复现——断了立刻把同一份 body 从零又发了一遍"
    elif same and gap is not None:
        verdict = "✓ 已修——断了之后没有再发；下一轮等到回到前台才发"
    else:
        verdict = "? 有多轮请求，但 body 不完全相同（含续跑说明）"
    print("  结论：%s" % verdict)

    if proc:
        proc.terminate()


if __name__ == "__main__":
    main()
