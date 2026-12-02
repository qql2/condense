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

# S161：断点续跑的用例材料。
# 先完整吐 N 个节点，再在**下一个节点中间**腰斩——模拟「流到一半被系统掐断」。
# 修复前：这一炉收到的完整节点会被整个丢掉，重试从零再来（等于白花一遍钱）。
# 修复后：这 N 个节点要被捞出来、带进下一次请求，模型只补剩下的。
PARTIAL_NODES = [
    {"title": "半1", "statements": [{"content": "断点前收到的第一个节点。",
                                   "question": "第一个节点是什么？",
                                   "kind": "ai_inferred", "citations": []}]},
    {"title": "半2", "statements": [{"content": "断点前收到的第二个节点。",
                                   "question": "第二个节点是什么？",
                                   "kind": "ai_inferred", "citations": []}]},
    {"title": "半3", "statements": [{"content": "断点前收到的第三个节点。",
                                   "question": "第三个节点是什么？",
                                   "kind": "ai_inferred", "citations": []}]},
]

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

    def _cut(self):
        """把连接硬断掉，**不发 chunked 的结束块**。

        客户端会先收到已经写出去的那些帧，然后在读结尾时抛
        `unexpected end of stream`——这才是「流到一半被掐断」的样子。

        **不要用 Content-Length 假装长度**：那样写出去的是分帧长度行而不是
        `data:` 帧，客户端第一行就认不出格式，一个数据帧都读不到
        （S161 踩过：帧数恒为 0，断点续跑无从谈起）。
        """
        self.close_connection = True
        try:
            self.wfile.flush()
            self.connection.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass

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
            # 续跑说明（如果有）单独落一份：它有多长、带了什么，是断点续跑最要紧的证据。
            # 实测过把整份已收内容塞回去 = 11 万字符、3.7 万 token；改成只给标题后是几百字节。
            k = body.find("续跑说明")
            if k >= 0:
                f.write("    [续跑说明] %s\n" % body[k:k + 900].replace("\n", " "))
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
            # 写几帧后硬关连接 → 客户端 premature EOF → 重试
            self._sse_headers()
            self._think("QA: first part")
            self._text('{"nodes":[{"title":"前半段"')
            self._text(',"statements":[]}]')
            self._cut()
            return
        if mode == "drop_after":
            # S161：完整吐 3 个节点，然后在**第 4 个节点中间**硬关连接。
            # 客户端收到的是「半个 JSON」——前 3 个节点是好的，第 4 个是半截。
            # 用 chunked（不声明 Content-Length），并且**不发结束块**：
            # 这样客户端会先拿到那 3 个节点，再在读结尾时收到 unexpected end of stream。
            self._sse_headers()
            self._text('{"nodes":[')
            for nd in PARTIAL_NODES:
                self._text(json.dumps(nd, ensure_ascii=False))
                self._text(",")
            # 第 4 个节点写到一半就断
            self._text('{"title":"半4","statements":[{"content":"写到一半')
            self._cut()
            return
        if mode == "think_forever":
            # S164：**只吐思考、永不吐正文**，一直挂着直到对面断。
            #
            # 复现的是「真实提取的第一个阶段」：模型在思考，正文一个字都还没有。
            # 旧场景（drop_after / drop_mid）都是「先有正文再断」，所以
            # `ChatResult.Fail.partial` 非空、断点续跑接得住；而真机上被系统掐断的
            # 那一刻往往正好在这个阶段——结果是**重试从零把整个 body 再发一遍**。
            #
            # 这里不主动断：断不断由设备/系统决定，脚本要量的就是「断之后客户端做了什么」。
            self._sse_headers()
            i = 0
            try:
                while i < 2400:      # 20 分钟上限，够任何一次复现
                    self._think("QA: 正在思考第 %d 段（还没有正文）" % i)
                    i += 1
                    time.sleep(0.5)
            except OSError:
                pass
            with open(LOG, "a") as f:
                f.write("    [think_forever] 对面断开：已发 %d 帧\n" % i)
            return
        if mode == "drop_thinking":
            # S164：思考若干帧后**硬断**，正文一个字都没有。
            #
            # 这是真机断流的真实形状（主力机 2026-12-03 00:03：672 帧 / 0 字）。
            # 用它把「零正文断流」做成确定性场景，不必依赖设备后台策略。
            self._sse_headers()
            for i in range(20):
                self._think("QA: 思考中 %d" % i)
                time.sleep(0.1)
            self._cut()
            return
        if mode == "thinking_only":
            self._sse_headers()
            for i in range(3):
                self._think("QA: only thinking %d" % i)
                time.sleep(0.2)
            self._finish("stop")
            return
        if mode == "slow_nodes":
            # S161：慢慢吐**完整**节点，中途不结束连接。
            # 用来验「用户点停止」那条路：连接被断开时，已经完整收到的那些节点
            # 会被存进断点（面板上会说「已收到 N 个概念存着了，下次提取接着来」）。
            # 断流之后连接就断了，所以这里必须一个节点一个节点地慢慢吐，
            # 让「停」发生在已经有几个完整节点之后。
            self._sse_headers()
            self._text('{"nodes":[')
            for i, nd in enumerate(PARTIAL_NODES):
                if i:
                    self._text(",")
                self._text(json.dumps(nd, ensure_ascii=False))
                time.sleep(5.0)
            self._text('],"edges":[]}')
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
