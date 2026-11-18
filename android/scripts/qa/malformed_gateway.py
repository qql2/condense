#!/usr/bin/env python3
"""S148 异常模型输出网关（8771）。模式写 /tmp/s148_mode.txt。

模式：
  ok          正常
  malformed   正文不是合法 JSON
  wrapped     结果被包在 {"result":{...}} 外壳里
  wrongtype   nodes 是对象不是数组
  emptyarray  {"nodes":[],"edges":[]}
  badfields   节点字段类型全错
  weirdtitle  title 含路径穿越/斜杠/emoji
  hugenode    title 超长（300 字）
"""
import json
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT = 8771
MODE = "/tmp/s148_mode.txt"
GOOD_NODE = {"title": "稳定节点", "statements": [{
    "content": "QA 陈述。", "question": "问题？", "kind": "ai_inferred", "citations": []}]}


def body(mode):
    if mode == "malformed":
        return '{"nodes":[{"title":"坏JSON","statements":['  # 半截
    if mode == "wrapped":
        return json.dumps({"result": {"nodes": [GOOD_NODE], "edges": []}}, ensure_ascii=False)
    if mode == "wrongtype":
        return json.dumps({"nodes": {"0": GOOD_NODE}, "edges": []}, ensure_ascii=False)
    if mode == "emptyarray":
        return '{"nodes":[],"edges":[]}'
    if mode == "badfields":
        return json.dumps({"nodes": [
            {"title": 123, "statements": "not array"},
            {"title": "有陈述但类型错", "statements": [
                {"content": 456, "kind": []},
                {"content": "好的句子", "kind": "ai_written"},
            ]},
        ], "edges": [{"from": {}, "to": None}]}, ensure_ascii=False)
    if mode == "weirdtitle":
        return json.dumps({"nodes": [
            {"title": "../穿越", "statements": [{"content": "A", "kind": "ai_written"}]},
            {"title": "斜杠/反斜杠\\", "statements": [{"content": "B", "kind": "ai_written"}]},
            {"title": "emoji🙂安全", "statements": [{"content": "C", "kind": "ai_written"}]},
            {"title": "", "statements": [{"content": "D", "kind": "ai_written"}]},
        ], "edges": []}, ensure_ascii=False)
    if mode == "hugenode":
        return json.dumps({"nodes": [{
            "title": "超长" * 150,
            "statements": [{"content": "X", "kind": "ai_written"}],
        }], "edges": []}, ensure_ascii=False)
    return json.dumps({"nodes": [GOOD_NODE], "edges": []}, ensure_ascii=False)


class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def do_POST(self):
        n = int(self.headers.get("Content-Length", 0))
        self.rfile.read(n)
        try:
            m = open(MODE).read().strip()
        except OSError:
            m = "ok"
        text = body(m)
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.send_header("Transfer-Encoding", "chunked")
        self.end_headers()

        def frame(obj):
            d = ("data: " + json.dumps(obj, ensure_ascii=False) + "\n\n").encode()
            self.wfile.write(("%x\r\n" % len(d)).encode() + d + b"\r\n")

        frame({"choices": [{"delta": {"reasoning_content": "QA: " + m, "content": None}, "finish_reason": None}]})
        for i in range(0, len(text), 48):
            frame({"choices": [{"delta": {"content": text[i:i + 48]}, "finish_reason": None}]})
        frame({"choices": [{"delta": {"content": None}, "finish_reason": "stop"}]})
        d = b"data: [DONE]\n\n"
        self.wfile.write(("%x\r\n" % len(d)).encode() + d + b"\r\n")
        self.wfile.write(b"0\r\n\r\n")
        self.wfile.flush()

    def log_message(self, *a):
        pass


if __name__ == "__main__":
    print("S148 gateway on %d" % PORT, flush=True)
    ThreadingHTTPServer(("0.0.0.0", PORT), H).serve_forever()
