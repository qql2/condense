#!/usr/bin/env python3
"""mock_llm —— 本地假 LLM 端点（零依赖，仅用于验证对话链路）

用途：没有真 key / 不想花钱时，验证 condense 的对话全链路：
  请求体形状 → post_once → 响应解析 → /api/chat|/api/organize 返回。

用法：
  python3 scripts/mock_llm.py [端口]            # 默认 8099
  CONDENSE_API_BASE=http://127.0.0.1:8099/v1/chat/completions \\
  PACKY_API_KEY=test-key ./target/release/condense serve

它把每个请求体追加写到 /tmp/condense_mock_llm.log（验证请求形状用），
并按 system prompt 里是「费曼学习教练」还是「整理员」返回不同的假回复。
真模型的质量验证不归它管——那要真 key + 人看。
"""

import json
import re
import sys
from http.server import BaseHTTPRequestHandler, HTTPServer

LOG = "/tmp/condense_mock_llm.log"
PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 8099


class Handler(BaseHTTPRequestHandler):
    def do_POST(self):
        body = self.rfile.read(int(self.headers.get("Content-Length", 0)))
        with open(LOG, "a", encoding="utf-8") as f:
            f.write(body.decode("utf-8", "replace") + "\n")

        try:
            req = json.loads(body)
        except Exception:
            req = {}
        system = next(
            (m.get("content", "") for m in req.get("messages", []) if m.get("role") == "system"),
            "",
        )
        last_user = next(
            (m.get("content", "") for m in reversed(req.get("messages", [])) if m.get("role") == "user"),
            "",
        )
        if "原材料文件：" in last_user:
            # 提取（S35）：把材料开头的几行原样做成「一条陈述 + 引文」，
            # 好让手机端的提取面板能完整跑到「完成」——面板要验的是过程，不是质量。
            reply = build_extract_reply(last_user)
        elif "起一个文件名" in system:
            # 材料起名（S31）：安卓端「粘贴文字」收材料时会问一次。
            # 故意带一组包裹符号，验证 App 侧的清洗闸门（模型脏输出是常态）。
            reply = "「手部追踪的光学定位原理」"
        elif "整理员" in system:
            reply = f"[mock 整理稿] 用户说的是：{last_user[-40:]}"
        else:
            reply = f"[mock 教练] 先别急着看答案——用你自己的话说，这说的是什么？（收到：{last_user[-20:]}）"

        resp = {
            "choices": [{"message": {"role": "assistant", "content": reply}, "finish_reason": "stop"}],
            "usage": {"completion_tokens": 1},
        }
        payload = json.dumps(resp, ensure_ascii=False).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def log_message(self, *args):  # 别往 stderr 刷
        pass


def build_extract_reply(user):
    m = re.search(r"原材料文件：(.+)", user)
    name = m.group(1).strip() if m else "mock.md"
    body = user.split("（每行行号|原文）", 1)[-1]
    rows = []
    for line in body.split("\n"):
        mm = re.match(r"^(\d+)\|(.*)$", line)
        if mm and mm.group(2).strip():
            rows.append((int(mm.group(1)), mm.group(2).strip()))
        if len(rows) >= 3:
            break
    if not rows:
        rows = [(1, "mock")]
    stmts = [
        {
            "content": "这一行讲的是：" + t[:40],
            "question": "这一段在说什么？",
            "kind": "ai_written",
            "citations": [{"file": name, "line": n, "quote": t}],
        }
        for n, t in rows
    ]
    return json.dumps(
        {"nodes": [{"title": "Mock 提取节点", "statements": stmts}], "edges": []},
        ensure_ascii=False,
    )


if __name__ == "__main__":
    print(f"[mock_llm] 假端点在 http://127.0.0.1:{PORT}/v1/chat/completions，请求体记到 {LOG}")
    HTTPServer(("127.0.0.1", PORT), Handler).serve_forever()
