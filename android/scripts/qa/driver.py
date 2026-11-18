#!/usr/bin/env python3
"""真机 QA 驱动：所有 adb 带 -s，默认 RMX3357 测试机。

用 QA_SERIAL / QA_LIB 覆盖 serial 与测试库路径。
check_device() 核对型号 = RMX3357 才动手，绝不碰主力机。
"""
import json
import os
import re
import subprocess
import sys
import time

SERIAL = os.environ.get(
    "QA_SERIAL", "adb-SERIAL._adb-tls-connect._tcp")
LIB = os.environ.get(
    "QA_LIB", "/sdcard/Documents/Condense/repos/qa_tmp")
PLAN = "/tmp/s140_qa_plan.txt"
MODE = "/tmp/s140_qa_mode.txt"
COUNT = "/tmp/s140_qa_count.txt"
GLOG = "/tmp/s140_qa_log.txt"
RESULT = "/tmp/s140_qa_results.jsonl"
TERMINAL_HINT = ("提取完成", "提取失败", "已停止", "提取异常")


def adb(args, inp=None, timeout=90):
    p = subprocess.run(["adb", "-s", SERIAL] + args, input=inp,
                       stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=timeout)
    return p.stdout.decode("utf-8", "replace"), p.stderr.decode("utf-8", "replace")


def sh(cmd, inp=None, timeout=90):
    return adb(["shell", cmd], inp=inp, timeout=timeout)[0]


def check_device():
    model = sh("getprop ro.product.model").strip()
    state = adb(["get-state"])[0].strip()
    if model != "RMX3357" or state != "device":
        raise SystemExit("设备不符：model=%s state=%s" % (model, state))


def ui_xml():
    sh("uiautomator dump /data/local/tmp/qa_ui.xml >/dev/null 2>&1")
    return sh("cat /data/local/tmp/qa_ui.xml")


def node_text(tag):
    m = re.search(r'text="([^"]*)"', tag)
    return m.group(1) if m else ""


def center(b):
    m = re.match(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', b)
    if not m:
        return None
    x1, y1, x2, y2 = map(int, m.groups())
    if x2 <= x1 or y2 <= y1:
        return None
    return (x1 + x2) // 2, (y1 + y2) // 2


def tap(x, y):
    sh("input tap %d %d" % (x, y))


def click_text(text, back=3):
    ts = re.findall(r"<node[^>]+>", ui_xml())
    for i, t in enumerate(ts):
        if text not in node_text(t):
            continue
        cands = []
        for x in ts[max(0, i - back):i + 1]:
            if 'clickable="true"' in x:
                b = re.search(r'bounds="([^"]+)"', x)
                c = center(b.group(1)) if b else None
                if c:
                    cands.append(c)
        if cands:
            tap(*cands[-1])
            return cands[-1]
    return None


def notif():
    s = sh("dumpsys notification --noredact")
    titles = re.findall(r"android\.title=String \(([^)]*)\)", s)
    texts = re.findall(r"android\.text=String \(([^)]*)\)", s)
    rel_t = [t for t in titles if any(k in t for k in ("提取", "失败", "停止", "异常"))]
    rel_x = [x for x in texts if any(k in x for k in ("篇", "字", "点开", "失败"))]
    return rel_t, rel_x


def terminal(titles):
    return any(any(t.startswith(h) for h in TERMINAL_HINT) for t in titles)


def diag(n=14):
    return sh("run-as com.qql2.condense cat files/diag.log").splitlines()[-n:]


def shot(name):
    p = subprocess.run(["adb", "-s", SERIAL, "exec-out", "screencap", "-p"],
                       stdout=subprocess.PIPE, timeout=60)
    open("/tmp/qa_%s.png" % name, "wb").write(p.stdout)


def ui_texts():
    return [t for t in (node_text(x) for x in re.findall(r"<node[^>]+>", ui_xml())) if t.strip()]


def set_plan(plan, mode=None):
    open(PLAN, "w").write("\n".join(plan) + "\n")
    open(MODE, "w").write(mode or "")
    open(COUNT, "w").write("0")
    try:
        return len(open(GLOG).read().splitlines())
    except OSError:
        return 0


def gateway_lines(since):
    try:
        return open(GLOG).read().splitlines()[since:]
    except OSError:
        return []


def reset_lib(names):
    sh("rm -f %s/raw/* %s/out/* %s/nodes/*" % (LIB, LIB, LIB))
    for name in names:
        content = ("QA material %s.\nA controller compares output with a target.\n"
                   "A third line gives the model something to read.\n" % name).encode()
        sh("tee %s/raw/%s >/dev/null" % (LIB, name), inp=content)
        sh("chmod 666 %s/raw/%s" % (LIB, name))


def restart():
    sh("am force-stop com.qql2.condense")
    sh("am start -n com.qql2.condense/.MainActivity >/dev/null 2>&1")
    time.sleep(2.5)
    tap(630, 2260)  # 知识库 tab
    time.sleep(1.0)
    sh("input swipe 540 700 540 1400 300")
    time.sleep(0.6)


def start_extract():
    for _ in range(3):
        c = click_text("提取未提取的")
        if c:
            return c
        sh("input swipe 540 700 540 1400 300")
        time.sleep(0.6)
    return None


def run_case(cfg):
    since = set_plan(cfg.get("plan", []), cfg.get("mode"))
    reset_lib(cfg["materials"])
    restart()
    started = start_extract()
    if not started:
        return {"id": cfg["id"], "error": "未找到提取按钮"}
    t0 = time.time()
    samples = []
    actions = [(d, fn, False) for d, fn in cfg.get("actions", [])]
    wait = cfg.get("wait", 45)
    while time.time() - t0 < wait:
        elapsed = time.time() - t0
        for i, (d, fn, fired) in enumerate(actions):
            if not fired and elapsed >= d:
                fn()
                actions[i] = (d, fn, True)
        titles, texts = notif()
        samples.append((round(elapsed, 1), titles, texts))
        if terminal(titles):
            time.sleep(1.0)
            break
        time.sleep(1.5)
    result = {
        "id": cfg["id"], "name": cfg["name"],
        "samples": samples,
        "ui": ui_texts(),
        "diag": diag(16),
        "gateway": gateway_lines(since),
    }
    shot(cfg["id"])
    return result


CASES = [
    {"id": "C1", "name": "混合成败", "plan": ["empty", "ok"],
     "materials": ["qa_a.md", "qa_b.md"], "wait": 50},
    {"id": "C2", "name": "中途断连重试", "plan": ["drop_mid", "ok"],
     "materials": ["qa_retry.md"], "wait": 50},
    {"id": "C3", "name": "点停止后收尾", "mode": "slow", "plan": [],
     "materials": ["qa_cancel.md"], "wait": 50,
     "actions": [(2.5, lambda: click_text("停止"))]},
    {"id": "C4", "name": "只有思考无正文", "mode": "thinking_only", "plan": [],
     "materials": ["qa_think.md"], "wait": 35},
    {"id": "C5", "name": "回复被截断", "mode": "truncated", "plan": [],
     "materials": ["qa_trunc.md"], "wait": 35},
    {"id": "C6", "name": "网关忽略stream", "mode": "plain", "plan": [],
     "materials": ["qa_plain.md"], "wait": 35},
]


def main():
    check_device()
    ids = sys.argv[1:]
    cases = [c for c in CASES if not ids or c["id"] in ids]
    with open(RESULT, "a") as f:
        for c in cases:
            print("=== %s %s ===" % (c["id"], c["name"]), flush=True)
            try:
                r = run_case(c)
            except Exception as e:
                r = {"id": c["id"], "error": repr(e)}
            f.write(json.dumps(r, ensure_ascii=False) + "\n")
            f.flush()
            if "error" in r:
                print("  ERROR", r["error"], flush=True)
                continue
            print("  通知序列:", [(s[0], s[1], s[2][:1]) for s in r["samples"]], flush=True)
            print("  UI:", [t for t in r["ui"] if any(k in t for k in
                    ("提取", "失败", "停止", "数据流", "思考", "输出", "篇", "节点"))][:14], flush=True)
            print("  网关:", r["gateway"], flush=True)
            print("  diag:", r["diag"][-5:], flush=True)


if __name__ == "__main__":
    main()
