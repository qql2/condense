#!/usr/bin/env python3
"""S143 专用：保持 SSE 连接 90 秒，给 UI 操作留出充足窗口。"""
import json
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT = 8768


class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def do_POST(self):
        n = int(self.headers.get("Content-Length", 0))
        self.rfile.read(n)
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.send_header("Cache-Control", "no-cache")
        self.send_header("Transfer-Encoding", "chunked")
        self.end_headers()
        frames = [
            {"choices": [{"index": 0, "delta": {"reasoning_content": "QA: hold，等待用户切库", "content": None}, "finish_reason": None}]},
            {"choices": [{"index": 0, "delta": {"content": "{\"nodes\":[{\"title\":\"半截", "reasoning_content": None}, "finish_reason": None}]},
        ]
        for obj in frames:
            data = ("data: " + json.dumps(obj, ensure_ascii=False) + "\n\n").encode()
            self.wfile.write(("%x\r\n" % len(data)).encode() + data + b"\r\n")
        self.wfile.flush()
        # 每 3 秒发一个心跳思考帧，保持连接活跃，直到 90 秒后才结束。
        for i in range(30):
            time.sleep(3)
            obj = {"choices": [{"index": 0,
                                "delta": {"reasoning_content": "QA: holding %d" % i, "content": None},
                                "finish_reason": None}]}
            data = ("data: " + json.dumps(obj, ensure_ascii=False) + "\n\n").encode()
            try:
                self.wfile.write(("%x\r\n" % len(data)).encode() + data + b"\r\n")
                self.wfile.flush()
            except OSError:
                return  # 客户端已断开（切库/停止）
        done = b"data: [DONE]\n\n"
        self.wfile.write(("%x\r\n" % len(done)).encode() + done + b"\r\n")
        self.wfile.write(b"0\r\n\r\n")
        self.wfile.flush()

    def log_message(self, *args):
        pass


if __name__ == "__main__":
    print("S143 hold gateway on 0.0.0.0:%d" % PORT, flush=True)
    ThreadingHTTPServer(("0.0.0.0", PORT), H).serve_forever()
