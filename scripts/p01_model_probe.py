#!/usr/bin/env python3
"""P0-1 模型探针：图谱提取实测（qwen3.8-flash）

对 corpus_vue 的每份材料跑图谱提取（陈述 + 引文 + 边），自动核对：
  - 稳定性：成功 / 超时 / 报错计数、时延
  - 引文真实率：quote 是否逐字存在于对应文件（严格=原文子串；宽松=去空白后子串）
  - 行号准确率：声称的行号是否真的是 quote 所在行
  - 推断占比：ai_inferred 语句比例（材料外内容，应进待审队列）
  - 边质量：类型分布 + 空话说明启发式标记（人判读用）

用法：
  PACKY_API_KEY=sk-xxx python3 scripts/p01_model_probe.py [--model qwen3.8-flash] \
      [--rounds 3] [--out scripts/out/p01_results.json]

Key 只从环境变量读，不落盘。语料来自 Cortex 仓库 fixtures（corpus_vue 5 篇真实笔记，
拷贝进本仓库使实测自包含可复现，出处见 findings.md P0-1 一节）。
"""
import argparse
import json
import os
import re
import statistics
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

BASE_URL = "https://www.packyapi.ai/v1/chat/completions"
CORPUS_DIR = Path(__file__).resolve().parent / "fixtures" / "corpus_vue"
REQUEST_TIMEOUT = 180  # 秒；超时记为 timeout（mimo 的教训就是超时率）
MAX_TOKENS = 16384     # Cortex 实测渠道接受 8192/32768/65536；可用 --max-tokens 覆盖做诊断

SCHEMA = {
    "type": "object",
    "properties": {
        "nodes": {
            "type": "array",
            "items": {
                "type": "object",
                "properties": {
                    "title": {"type": "string"},
                    "statements": {
                        "type": "array",
                        "items": {
                            "type": "object",
                            "properties": {
                                "content": {"type": "string"},
                                "kind": {"type": "string", "enum": ["ai_written", "ai_inferred"]},
                                "citations": {
                                    "type": "array",
                                    "items": {
                                        "type": "object",
                                        "properties": {
                                            "file": {"type": "string"},
                                            "line": {"type": "integer"},
                                            "quote": {"type": "string"},
                                        },
                                        "required": ["file", "line", "quote"],
                                    },
                                },
                            },
                            "required": ["content", "kind", "citations"],
                        },
                    },
                },
                "required": ["title", "statements"],
            },
        },
        "edges": {
            "type": "array",
            "items": {
                "type": "object",
                "properties": {
                    "from": {"type": "string"},
                    "to": {"type": "string"},
                    "type": {"type": "string", "enum": ["Base", "Child", "Use", "Mention", "Contradicts"]},
                    "note": {"type": "string"},
                },
                "required": ["from", "to", "type", "note"],
            },
        },
    },
    "required": ["nodes", "edges"],
}

SYSTEM_PROMPT = """你是知识图谱编译引擎（切片工，不是作者）。从原材料里切出概念节点，并给出概念间的关系边。

硬规则（违反任何一条即为废品）：
1. 陈述（content）的主语必须是本概念本身，独立成立。原文的逐字摘抄不许放进 content——摘抄只能作为引文支撑陈述。
2. 每条陈述必须标 kind：
   - "ai_written"：材料里有依据。citations 必须非空，每条引文给出 file（文件名）、line（行号）、quote（从原文逐字复制，含标点，不许改写删节）。
   - "ai_inferred"：材料里没有、来自你的训练知识。citations 必须为空数组。这类陈述要克制，宁缺毋滥。
3. 边的 type 只能是五类之一：Base（概念基础）/ Child（上下级）/ Use（使用）/ Mention（提及）/ Contradicts（矛盾）。
   note 必须用一句话说清这两个概念具体是什么关系，禁止「两者相关」「有关联」这类空话——写不出具体关系就别建这条边。
4. 不许编造材料里没有的引文。line 是该句在原文件中的行号（原文带行号提供）。
5. 只输出符合 schema 的 JSON。"""

# 无结构化路径用的格式锚点（Cortex 实测：deepseek 系 400 "does not support json_schema"，
# 追加锚点 + 宽松解析是验证过的替代方案；降级必须记录，不许静默）
FORMAT_ANCHOR = ('\n\n输出要求：只输出一个 JSON 对象，禁止 markdown 代码围栏和任何解释文字。结构：'
                 '{"nodes":[{"title":"概念名","statements":[{"content":"…","kind":"ai_written 或 ai_inferred",'
                 '"citations":[{"file":"文件名","line":行号,"quote":"逐字原文"}]}]}],'
                 '"edges":[{"from":"概念A","to":"概念B","type":"Base|Child|Use|Mention|Contradicts","note":"一句话具体关系"}]}')


def numbered_text(text: str) -> str:
    return "\n".join(f"{i + 1}|{line}" for i, line in enumerate(text.splitlines()))


def parse_graph_json(content: str) -> dict:
    """宽松解析：剥代码围栏、截取最外层 JSON 对象。"""
    text = content.strip()
    fence = re.search(r"```(?:json)?\s*(.*?)```", text, re.S)
    if fence:
        text = fence.group(1).strip()
    start, end = text.find("{"), text.rfind("}")
    if start == -1 or end <= start:
        raise ValueError("no JSON object found")
    return json.loads(text[start:end + 1])


def _post(body: dict, api_key: str):
    req = urllib.request.Request(
        BASE_URL,
        data=json.dumps(body).encode("utf-8"),
        headers={"Content-Type": "application/json", "Authorization": f"Bearer {api_key}"},
        method="POST",
    )
    t0 = time.monotonic()
    try:
        with urllib.request.urlopen(req, timeout=REQUEST_TIMEOUT) as resp:
            payload = json.loads(resp.read().decode("utf-8"))
        return "ok", payload, None, time.monotonic() - t0
    except urllib.error.HTTPError as e:
        detail = e.read().decode("utf-8", "replace")[:300]
        return f"http_error({e.code})", {"error": detail}, None, time.monotonic() - t0
    except (urllib.error.URLError, TimeoutError, OSError) as e:
        return "timeout" if "timed out" in str(e).lower() else f"network_error({type(e).__name__})", {"error": str(e)[:300]}, None, time.monotonic() - t0


def call_model(model: str, corpus_name: str, raw_text: str, api_key: str):
    """返回 (status, content, usage, latency, schema_path)；status ∈ ok/timeout/http_error/parse_error"""
    user_msg = f"原材料文件：{corpus_name}\n\n{numbered_text(raw_text)}"
    body = {
        "model": model,
        "messages": [
            {"role": "system", "content": SYSTEM_PROMPT},
            {"role": "user", "content": user_msg},
        ],
        "temperature": 0,
        "max_tokens": MAX_TOKENS,
        "response_format": {
            "type": "json_schema",
            "json_schema": {"name": "graph_extraction", "strict": True, "schema": SCHEMA},
        },
    }
    status, payload, usage, latency = _post(body, api_key)
    schema_path = "json_schema"
    if status.startswith("http_error(400"):
        # 400 = 大概率不支持 json_schema（Cortex 实测结论）→ 降级无结构化路径
        schema_path = "fallback_plain"
        plain = {k: v for k, v in body.items() if k != "response_format"}
        plain["messages"] = [body["messages"][0], {"role": "user", "content": user_msg + FORMAT_ANCHOR}]
        status, payload, usage, latency = _post(plain, api_key)

    if status != "ok":
        return status, payload, None, latency, schema_path
    usage = payload.get("usage")
    try:
        content = payload["choices"][0]["message"]["content"]
        try:
            data = json.loads(content)
        except json.JSONDecodeError:
            schema_path = schema_path + "+loose_parse"
            data = parse_graph_json(content)
        return "ok", data, usage, latency, schema_path
    except (KeyError, IndexError, ValueError, json.JSONDecodeError) as e:
        raw = payload.get("choices", [{}])[0].get("message", {}).get("content", "")[:300] if "choices" in payload else str(payload)[:300]
        return f"parse_error({type(e).__name__})", {"error": f"{e}", "raw_head": raw}, usage, latency, schema_path


def norm_ws(s: str) -> str:
    return re.sub(r"\s+", "", s)


def validate_extraction(extraction: dict, corpus: dict) -> dict:
    """corpus: {文件名: 原文}。返回统计与明细（供人工判读）。"""
    stat = {
        "nodes": 0,
        "statements": 0, "ai_written": 0, "ai_inferred": 0, "no_citation_written": 0,
        "citations": 0, "citations_verbatim_ok": 0, "citations_verbatim_ok_loose": 0,
        "citations_line_ok": 0, "citations_bad_file": 0,
        "edges": 0, "edge_types": {}, "edges_vague_note": 0,
        "bad_citations": [],
    }
    vague_re = re.compile(r"^(两者|二者|它们)?(之间)?(相互|互相|互相)?(有关|相关|有联系|有关联)[。的]?.{0,6}$")

    for node in extraction.get("nodes", []):
        stat["nodes"] += 1
        for st in node.get("statements", []):
            stat["statements"] += 1
            kind = st.get("kind")
            stat["ai_written" if kind == "ai_written" else "ai_inferred"] += 1
            cits = st.get("citations", [])
            if kind == "ai_written" and not cits:
                stat["no_citation_written"] += 1
            for c in cits:
                stat["citations"] += 1
                fname, line_no, quote = c.get("file", ""), c.get("line", -1), c.get("quote", "")
                raw = corpus.get(fname)
                if raw is None:  # 容错：模型可能带目录前缀
                    matches = [k for k in corpus if k.endswith(fname.split("/")[-1])]
                    raw = corpus[matches[0]] if len(matches) == 1 else None
                if raw is None:
                    stat["citations_bad_file"] += 1
                    stat["bad_citations"].append({"file": fname, "line": line_no, "quote": quote[:60]})
                    continue
                lines = raw.splitlines()
                verbatim_ok = quote in raw
                loose_ok = norm_ws(quote) in norm_ws(raw)
                actual_lines = [i + 1 for i, ln in enumerate(lines) if quote in ln or (loose_ok and norm_ws(quote) and norm_ws(quote) in norm_ws(ln))]
                stat["citations_verbatim_ok"] += verbatim_ok
                stat["citations_verbatim_ok_loose"] += loose_ok
                stat["citations_line_ok"] += line_no in actual_lines
                if not verbatim_ok:
                    stat["bad_citations"].append({"file": fname, "line": line_no, "quote": quote[:60]})

    for e in extraction.get("edges", []):
        stat["edges"] += 1
        stat["edge_types"][e.get("type", "?")] = stat["edge_types"].get(e.get("type", "?"), 0) + 1
        note = (e.get("note") or "").strip()
        if len(norm_ws(note)) <= 8 or vague_re.match(note):
            stat["edges_vague_note"] += 1
    return stat


def main():
    global MAX_TOKENS
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", default="qwen3.8-flash")
    ap.add_argument("--rounds", type=int, default=3)
    ap.add_argument("--files", nargs="*", help="只跑指定文件（默认全 5 篇）")
    ap.add_argument("--out", default=str(Path(__file__).resolve().parent / "out" / "p01_results.json"))
    ap.add_argument("--resume", action="store_true", help="断点续跑：跳过 JSONL 里已完成的 (round, file)")
    ap.add_argument("--max-tokens", type=int, default=MAX_TOKENS, help="输出预算上限（诊断推理型模型截断用）")
    args = ap.parse_args()
    MAX_TOKENS = args.max_tokens

    api_key = os.environ.get("PACKY_API_KEY")
    if not api_key:
        sys.exit("缺少 PACKY_API_KEY 环境变量")

    corpus = {p.name: p.read_text(encoding="utf-8") for p in sorted(CORPUS_DIR.glob("*.md"))}
    if args.files:
        corpus = {k: v for k, v in corpus.items() if k in args.files}
    if not corpus:
        sys.exit(f"corpus_vue 里没找到材料：{CORPUS_DIR}")

    results = {"meta": {"model": args.model, "rounds": args.rounds, "files": list(corpus), "started_at": time.strftime("%F %T")}, "calls": [], "aggregate": None}

    # 逐调用追加 JSONL：进程被杀/中断不丢已完成的数据，--resume 可断点续跑
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    jsonl = out.with_suffix(".jsonl")
    done = set()
    if args.resume and jsonl.exists():
        for line in jsonl.read_text(encoding="utf-8").splitlines():
            try:
                rec = json.loads(line)
            except json.JSONDecodeError:
                continue
            key = (rec.get("round"), rec.get("file"))
            # 同键多次出现时保留最后一次（失败的会被重试并覆盖）
            results["calls"] = [c for c in results["calls"] if (c.get("round"), c.get("file")) != key]
            results["calls"].append(rec)
            if rec.get("file") and rec.get("status") == "ok":
                done.add(key)
        print(f"[resume] 已有 {len(done)} 次成功调用，错误将重试", flush=True)
    else:
        jsonl.write_text("", encoding="utf-8")

    for rnd in range(1, args.rounds + 1):
        for fname, raw in corpus.items():
            if (rnd, fname) in done:
                continue
            status, content, usage, latency, schema_path = call_model(args.model, fname, raw, api_key)
            call_rec = {"round": rnd, "file": fname, "status": status, "latency_s": round(latency, 1), "usage": usage, "schema_path": schema_path}
            if status == "ok":
                call_rec["stats"] = validate_extraction(content, corpus)
                call_rec["extraction"] = content
            results["calls"].append(call_rec)
            with jsonl.open("a", encoding="utf-8") as f:
                f.write(json.dumps(call_rec, ensure_ascii=False) + "\n")
            print(f"[r{rnd}] {fname}: {status} {latency:.1f}s", flush=True)

    oks = [c for c in results["calls"] if c["status"] == "ok"]
    agg = {
        "calls": len(results["calls"]), "ok": len(oks),
        "timeout": sum(1 for c in results["calls"] if "timeout" in c["status"]),
        "errors": sum(1 for c in results["calls"] if "error" in c["status"] or "parse" in c["status"]),
    }
    if oks:
        lats = [c["latency_s"] for c in oks]
        agg["latency_median_s"] = round(statistics.median(lats), 1)
        agg["latency_max_s"] = round(max(lats), 1)
        for key in ("nodes", "statements", "ai_written", "ai_inferred", "no_citation_written", "citations", "citations_verbatim_ok", "citations_verbatim_ok_loose", "citations_line_ok", "citations_bad_file", "edges", "edges_vague_note"):
            agg[key] = sum(c["stats"].get(key, 0) for c in oks)
        agg["edge_types"] = {}
        for c in oks:
            for t, n in c["stats"]["edge_types"].items():
                agg["edge_types"][t] = agg["edge_types"].get(t, 0) + n
        if agg["citations"]:
            agg["verbatim_rate"] = round(agg["citations_verbatim_ok"] / agg["citations"], 3)
            agg["line_accuracy"] = round(agg["citations_line_ok"] / agg["citations"], 3)
        if agg["statements"]:
            agg["inferred_ratio"] = round(agg["ai_inferred"] / agg["statements"], 3)
    results["aggregate"] = agg

    out.write_text(json.dumps(results, ensure_ascii=False, indent=1), encoding="utf-8")
    print(json.dumps(agg, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
