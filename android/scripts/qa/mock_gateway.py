#!/usr/bin/env python3
"""S140 提取 QA 假网关（8767）：按请求序号返回可配置的响应形态。

控制文件：
  /tmp/s140_qa_plan.txt   每行一个模式，按请求序号取；用完后回落到 ok
  /tmp/s140_qa_mode.txt   非空时覆盖所有请求（用于单个用例）
日志：
  /tmp/s140_qa_count.txt  当前序号
  /tmp/s140_qa_log.txt    每次请求的序号/模式/长度
"""
import json
import socket
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT = 8767
PLAN = "/tmp/s140_qa_plan.txt"
MODE = "/tmp/s140_qa_mode.txt"
COUNT = "/tmp/s140_qa_count.txt"
LOG = "/tmp/s140_qa_log.txt"

OK_JSON = json.dumps({
    "nodes": [{
        "title": "QA节点",
        "statements": [{
            "content": "QA 用例生成的一条陈述。",
            "question": "这是什么？",
            "kind": "ai_inferred",
            "citations": [],
        }],
    }],
    "edges": [],
}, ensure_ascii=False)
EMPTY_JSON = '{"nodes":[],"edges":[]}'
TRUNC_JSON = '{"nodes":[{"title":"半截","statements":[{"content":"写到一半'

_lock = threading.Lock()


def _read(path):
    try:
        with open(path) as f:
            return f.read().strip()
    except OSError:
        return ""


def pick_mode(seq):
    override = _read(MODE)
    if override:
        return override
    plan = [x.strip() for x in _read(PLAN).splitlines() if x.strip()]
    return plan[seq - 1] if seq - 1 < len(plan) else "ok"


def next_seq():
    """序号从文件读：QA 驱动写 0 即可重置用例间的计划。"""
    with _lock:
        try:
            cur = int(_read(COUNT))
        except ValueError:
            cur = 0
        n = cur + 1
        with open(COUNT, "w") as f:
            f.write(str(n))
        return n


class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def _frame(self, obj):
        data = ("data: " + json.dumps(obj, ensure_ascii=False) + "\n\n").encode()
        self.wfile.write(("%x\r\n" % len(data)).encode() + data + b"\r\n")
        self.wfile.flush()

    def _think(self, text):
        self._frame({"choices": [{"index": 0,
                                  "delta": {"reasoning_content": text, "content": None},
                                  "finish_reason": None}]})

    def _text(self, text):
        self._frame({"choices": [{"index": 0,
                                  "delta": {"content": text},
                                  "finish_reason": None}]})

    def _finish(self, reason="stop"):
        self._frame({"choices": [{"index": 0,
                                  "delta": {"content": None},
                                  "finish_reason": reason}]})
        done = b"data: [DONE]\n\n"
        self.wfile.write(("%x\r\n" % len(done)).encode() + done + b"\r\n")
        self.wfile.write(b"0\r\n\r\n")
        self.wfile.flush()

    def _sse_headers(self, length=None):
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.send_header("Cache-Control", "no-cache")
        self.send_header("Connection", "close")
        if length is not None:
            self.send_header("Content-Length", str(length))
        else:
            self.send_header("Transfer-Encoding", "chunked")
        self.end_headers()

    def _stream_json(self, text, think=True, finish="stop", delay=0.12):
        self._sse_headers()
        if think:
            for t in ["QA: reading material", "QA: planning schema"]:
                self._think(t)
                time.sleep(0.25)
        for i in range(0, len(text), 24):
            self._text(text[i:i + 24])
            time.sleep(delay)
        self._finish(finish)

    def do_POST(self):
        n = int(self.headers.get("Content-Length", 0))
        body = self.rfile.read(n).decode("utf-8", "replace")
        seq = next_seq()
        mode = pick_mode(seq)
        with open(LOG, "a") as f:
            f.write("%.3f #%d mode=%s stream=%s len=%d\n" %
                    (time.time(), seq, mode, '"stream":true' in body, n))
        if mode == "fail502":
            payload = b'{"error":{"message":"QA 502"}}'
            self.send_response(502)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)
            return
        if mode == "plain":
            payload = json.dumps({"choices": [{"message": {"role": "assistant", "content": OK_JSON},
                                               "finish_reason": "stop"}]},
                                 ensure_ascii=False).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)
            return
        if mode == "drop_mid":
            # 声明一个远大于实际写入的长度，写几帧后硬关连接 → 客户端 premature EOF → 重试
            self._sse_headers(length=100000)
            self._think("QA: first part")
            self._text('{"nodes":[{"title":"前半段"')
            self._text(',"statements":[]}]')
            self.wfile.flush()
            self.close_connection = True
            try:
                self.connection.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
            return
        if mode == "thinking_only":
            self._sse_headers()
            for i in range(3):
                self._think("QA: only thinking %d" % i)
                time.sleep(0.2)
            self._finish("stop")
            return
        if mode == "slow":
            self._sse_headers()
            for i in range(15):
                self._think("QA: slow thinking %d" % i)
                time.sleep(0.6)
            for i in range(0, len(OK_JSON), 24):
                self._text(OK_JSON[i:i + 24])
                time.sleep(0.15)
            self._finish("stop")
            return
        if mode == "empty":
            self._stream_json(EMPTY_JSON)
            return
        if mode == "truncated":
            self._stream_json(TRUNC_JSON, finish="length")
            return
        self._stream_json(OK_JSON)

    def log_message(self, *args):
        pass


if __name__ == "__main__":
    open(COUNT, "w").write("0")
    open(LOG, "w").close()
    print("S140 QA gateway on 0.0.0.0:%d" % PORT, flush=True)
    ThreadingHTTPServer(("0.0.0.0", PORT), H).serve_forever()
