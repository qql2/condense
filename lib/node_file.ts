/**
 * node_file —— Condense 节点文件（Markdown + 具名脚注）的读写库
 *
 * 格式 v0.1（2026-10-14 qql2 拍板）：
 *   D1 节点身份 = title，文件 = nodes/<title>.md，边 to: 引 title
 *   D2 脚注严格首行 `[^id]: kind · at · by`（kind ∈ ai_written/ai_inferred/user），
 *      依据锚点 `依据《file:line》` + `> 逐字引文`，历史锚点 `历史[kind · at]: content`
 *      其余自由 Markdown，parser 只咬死上述锚点
 *   D3 TypeScript / Node ≥ 24（原生 strip types），零依赖
 *
 * 具名脚注的意义（core-design §5.2）：插删句子不影响别人的标记。
 */

import { parseYaml, flowMap, flowValue } from './yaml_mini.ts';
import type { YamlMap, YamlValue } from './yaml_mini.ts';
import fs from 'node:fs';
import path from 'node:path';

export type SourceKind = 'ai_written' | 'ai_inferred' | 'user';

export interface Citation { file: string; line: number; quote: string }
export interface HistoryEntry { kind: SourceKind; at: string; content: string; citation?: Citation }

/** 陈述脚注（kind 存在）或边说明脚注（kind 为空） */
export interface Footnote {
  id: string;
  kind?: SourceKind;
  at?: string;
  by?: string;
  text: string;               // 自由文本（如「原话『…』」、边的人话说明）
  citations: Citation[];      // 本脚注自身的依据（历史各自的依据挂在 history 里）
  history: HistoryEntry[];
}

export interface Statement { text: string; footnoteId: string }
export interface Edge { type: string; to: string; status: string; noteId: string; noteText: string }
export interface Srs { due: string | null; interval: number; ease: number; reps: number }
export interface BuiltEntry { by: string; model?: string; at: string; via: string; src?: string }

export interface CondenseNode {
  title: string;
  status: string;             // 候选 / 正式 / 你的
  srs: Srs;
  edges: Edge[];
  built: BuiltEntry[];
  statements: Statement[];
  footnotes: Footnote[];
}

export class NodeFileError extends Error {}

const CONT_INDENT = 5; // 脚注续行缩进（写出 canonical 格式）
const KIND_LINE = /^(ai_written|ai_inferred|user)\s*·\s*(.+?)\s*·\s*(.+)$/;
const CIT_ANCHOR = /^依据《(.+?):(\d+)》$/;
const HIST_ANCHOR = /^历史\[(ai_written|ai_inferred|user)\s*·\s*(.+?)\]:\s*(.*)$/;
const STMT_LINE = /^(.+)\[\^([^\]]+)\]\s*$/;

/* ────────────────────────── 读 ────────────────────────── */

function splitFrontmatter(md: string): { fmText: string; body: string } {
  const lines = md.replace(/\r\n/g, '\n').split('\n');
  if (lines[0]?.trim() !== '---') throw new NodeFileError('文件必须以 --- frontmatter 开头');
  const end = lines.findIndex((l, i) => i > 0 && l.trim() === '---');
  if (end < 0) throw new NodeFileError('frontmatter 未闭合（缺第二个 ---）');
  return { fmText: lines.slice(1, end).join('\n'), body: lines.slice(end + 1).join('\n') };
}

function fmToEdges(v: YamlValue | undefined): Edge[] {
  if (v === undefined) return [];
  if (!Array.isArray(v)) throw new NodeFileError('edges 必须是列表');
  return v.map((item, i) => {
    if (typeof item !== 'object' || item === null || Array.isArray(item))
      throw new NodeFileError(`edges[${i}] 必须是映射`);
    const m = item as YamlMap;
    for (const k of ['type', 'to', 'status', 'note'])
      if (typeof m[k] !== 'string') throw new NodeFileError(`edges[${i}].${k} 缺失或不是字符串`);
    const note = m.note as string;
    const nm = note.match(/^\[\^([^\]]+)\]$/);
    if (!nm) throw new NodeFileError(`edges[${i}].note 必须是 [^id] 形式，得到: ${note}`);
    return { type: m.type as string, to: m.to as string, status: m.status as string, noteId: nm[1], noteText: '' };
  });
}

function fmToBuilt(v: YamlValue | undefined): BuiltEntry[] {
  if (v === undefined) return [];
  if (!Array.isArray(v)) throw new NodeFileError('built 必须是列表');
  return v.map((item, i) => {
    if (typeof item !== 'object' || item === null || Array.isArray(item))
      throw new NodeFileError(`built[${i}] 必须是映射`);
    const m = item as YamlMap;
    if (typeof m.by !== 'string' || typeof m.at !== 'string' || typeof m.via !== 'string')
      throw new NodeFileError(`built[${i}] 缺 by/at/via`);
    const e: BuiltEntry = { by: m.by, at: m.at, via: m.via };
    if (typeof m.model === 'string') e.model = m.model;
    if (typeof m.src === 'string') e.src = m.src;
    return e;
  });
}

/** 收集一个脚注的原始行（首行 payload + 续行数组，续行已去缩进） */
function collectFootnotes(bodyLines: string[], startIdx: number, startLineNo: number):
  { id: string; payload: string; cont: string[]; next: number } {
  const head = bodyLines[startIdx].match(/^\[\^([^\]]+)\]:(.*)$/);
  if (!head) throw new NodeFileError(`第 ${startLineNo} 行不是脚注定义: ${bodyLines[startIdx]}`);
  const id = head[1];
  let payload = head[2].trim();
  const cont: string[] = [];
  let i = startIdx + 1;
  let indent = -1;
  while (i < bodyLines.length) {
    const l = bodyLines[i];
    if (l.trim() === '') { i++; continue; } // 脚注之间的空行
    if (!/^[ \t]/.test(l)) break;           // 回到列 0：下一个脚注或结束
    if (indent < 0) indent = l.length - l.trimStart().length;
    const stripped = l.slice(indent).trimEnd();
    if (payload === '' && cont.length === 0) payload = stripped;
    else cont.push(stripped);
    i++;
  }
  return { id, payload, cont, next: i };
}

function parseStatementFootnote(id: string, payload: string, cont: string[], lineNo: number): Footnote {
  const km = payload.match(KIND_LINE);
  if (!km) throw new NodeFileError(`第 ${lineNo} 行脚注 [${id}] 首行不是 kind · at · by: ${payload}`);
  const fn: Footnote = { id, kind: km[1] as SourceKind, at: km[2].trim(), by: km[3].trim(), text: '', citations: [], history: [] };
  let openHist: HistoryEntry | null = null;
  let openCit: Citation | null = null;
  for (const line of cont) {
    const hm = line.match(HIST_ANCHOR);
    if (hm) {
      openHist = { kind: hm[1] as SourceKind, at: hm[2].trim(), content: hm[3].trim() };
      fn.history.push(openHist);
      openCit = null;
      continue;
    }
    const cm = line.match(CIT_ANCHOR);
    if (cm) {
      openCit = { file: cm[1], line: Number(cm[2]), quote: '' };
      if (openHist) openHist.citation = openCit;
      else fn.citations.push(openCit);
      continue;
    }
    if (line.startsWith('>')) {
      if (!openCit) throw new NodeFileError(`第 ${lineNo} 行脚注 [${id}] 的引文行前面没有 依据《》: ${line}`);
      openCit.quote = openCit.quote ? openCit.quote + '\n' + line.slice(1).trim() : line.slice(1).trim();
      continue;
    }
    openCit = null;
    fn.text = fn.text ? fn.text + '\n' + line : line;
  }
  return fn;
}

function parseEdgeFootnote(id: string, payload: string, cont: string[]): Footnote {
  return { id, text: [payload, ...cont].filter(Boolean).join('\n'), citations: [], history: [] };
}

export function readNode(md: string): CondenseNode {
  const { fmText, body } = splitFrontmatter(md);
  let fm: YamlMap;
  try { fm = parseYaml(fmText); }
  catch (e) { throw new NodeFileError(`frontmatter 解析失败: ${(e as Error).message}`); }

  if (typeof fm.title !== 'string') throw new NodeFileError('frontmatter 缺 title');
  if (typeof fm.status !== 'string') throw new NodeFileError('frontmatter 缺 status');
  const srsRaw = (fm.srs && typeof fm.srs === 'object' && !Array.isArray(fm.srs) ? fm.srs : {}) as YamlMap;
  const srs: Srs = {
    due: typeof srsRaw.due === 'string' ? srsRaw.due : null,
    interval: typeof srsRaw.interval === 'number' ? srsRaw.interval : 0,
    ease: typeof srsRaw.ease === 'number' ? srsRaw.ease : 2.5,
    reps: typeof srsRaw.reps === 'number' ? srsRaw.reps : 0,
  };

  const bodyLines = body.split('\n');
  const node: CondenseNode = {
    title: fm.title, status: fm.status, srs,
    edges: fm.edges == null ? [] : fmToEdges(fm.edges),
    built: fm.built == null ? [] : fmToBuilt(fm.built),
    statements: [], footnotes: [],
  };

  // 正文
  let i = 0, headingSeen = false, inFootnotes = false, lineNo = 0;
  while (i < bodyLines.length) {
    const raw = bodyLines[i]; lineNo = i + 1;
    const line = raw.replace(/\r$/, '');
    if (line.trim() === '') { i++; continue; }

    if (!headingSeen && !inFootnotes) {
      const h = line.match(/^# (.+)$/);
      if (!h) throw new NodeFileError(`第 ${lineNo} 行：正文必须以 "# 标题" 开头，得到: ${line}`);
      if (h[1].trim() !== node.title)
        throw new NodeFileError(`第 ${lineNo} 行：正文标题「${h[1]}」与 frontmatter title「${node.title}」不一致`);
      headingSeen = true; i++; continue;
    }

    if (!inFootnotes && /^\[\^[^\]]+\]:/.test(line)) { inFootnotes = true; continue; }
    if (inFootnotes) {
      const collected = collectFootnotes(bodyLines, i, lineNo);
      const kindMatch = collected.payload.match(KIND_LINE);
      node.footnotes.push(kindMatch
        ? parseStatementFootnote(collected.id, collected.payload, collected.cont, lineNo)
        : parseEdgeFootnote(collected.id, collected.payload, collected.cont));
      i = collected.next; continue;
    }

    if (line.startsWith('<!--')) {
      if (!line.trimEnd().endsWith('-->')) throw new NodeFileError(`第 ${lineNo} 行：暂不支持跨行注释`);
      i++; continue;
    }
    const sm = line.match(STMT_LINE);
    if (sm) {
      if (/\[\^[^\]]+\]/.test(sm[1]))
        throw new NodeFileError(`第 ${lineNo} 行：一句陈述只能有一个句尾脚注标记`);
      node.statements.push({ text: sm[1].trim(), footnoteId: sm[2] });
      i++; continue;
    }
    throw new NodeFileError(`第 ${lineNo} 行：正文出现无法识别的行: ${line}`);
  }
  if (!headingSeen) throw new NodeFileError('正文缺少 "# 标题" 行');

  // 引用完整性
  const byId = new Map(node.footnotes.map(f => [f.id, f]));
  const used = new Set<string>();
  for (const [idx, st] of node.statements.entries()) {
    const fn = byId.get(st.footnoteId);
    if (!fn) throw new NodeFileError(`第 ${idx + 1} 句的脚注 [^${st.footnoteId}] 不存在`);
    if (!fn.kind) throw new NodeFileError(`陈述 [^${st.footnoteId}] 的脚注缺少 kind 首行`);
    used.add(st.footnoteId);
  }
  for (const e of node.edges) {
    const fn = byId.get(e.noteId);
    if (!fn) throw new NodeFileError(`边 ${e.type}→${e.to} 的说明脚注 [^${e.noteId}] 不存在`);
    if (fn.kind) throw new NodeFileError(`边说明脚注 [^${e.noteId}] 不应带 kind 首行`);
    e.noteText = fn.text;
    used.add(e.noteId);
  }
  for (const fn of node.footnotes)
    if (!used.has(fn.id))
      throw new NodeFileError(`脚注 [^${fn.id}] 没有被任何陈述或边引用（孤儿脚注）`);
  return node;
}

/* ────────────────────────── 写 ────────────────────────── */

function footnoteBlock(fn: Footnote): string {
  if (!fn.kind) return `[^${fn.id}]: ${fn.text}`;
  const out: string[] = [`[^${fn.id}]: ${fn.kind} · ${fn.at} · ${fn.by}`];
  const emitCit = (c: Citation) => {
    out.push(' '.repeat(CONT_INDENT) + `依据《${c.file}:${c.line}》`);
    for (const q of c.quote.split('\n')) out.push(' '.repeat(CONT_INDENT) + '> ' + q);
  };
  if (fn.text) for (const t of fn.text.split('\n')) out.push(' '.repeat(CONT_INDENT) + t);
  for (const c of fn.citations) emitCit(c);
  for (const h of fn.history) {
    out.push(' '.repeat(CONT_INDENT) + `历史[${h.kind} · ${h.at}]: ${h.content}`);
    if (h.citation) emitCit(h.citation);
  }
  return out.join('\n');
}

export function writeNode(node: CondenseNode): string {
  const L: string[] = [];
  L.push('---');
  L.push(`title: ${flowValue(node.title)}`);
  L.push(`status: ${flowValue(node.status)}`);
  L.push(`srs: ${flowMap({ due: node.srs.due, interval: node.srs.interval, ease: node.srs.ease, reps: node.srs.reps })}`);
  L.push('edges:');
  for (const e of node.edges) L.push(`- ${flowMap({ type: e.type, to: e.to, status: e.status, note: `[^${e.noteId}]` })}`);
  L.push('built:');
  for (const b of node.built) {
    const m: { [k: string]: YamlValue } = { by: b.by, at: b.at, via: b.via };
    if (b.model) m.model = b.model;
    if (b.src) m.src = b.src;
    L.push(`- ${flowMap(m)}`);
  }
  L.push('---');
  L.push('');
  L.push(`# ${node.title}`);
  L.push('');
  for (const st of node.statements) L.push(`${st.text}[^${st.footnoteId}]`);
  L.push('');
  L.push('<!-- ── 脚注区：正文不显示，点角标才展开 ── -->');
  L.push('');
  const byId = new Map(node.footnotes.map(f => [f.id, f]));
  const emitted = new Set<string>();
  // 陈述脚注按正文出现顺序
  for (const st of node.statements) {
    if (emitted.has(st.footnoteId)) continue;
    const fn = byId.get(st.footnoteId);
    if (!fn || !fn.kind) throw new NodeFileError(`陈述引用的脚注 [^${st.footnoteId}] 缺失或无 kind`);
    L.push(footnoteBlock(fn)); L.push('');
    emitted.add(st.footnoteId);
  }
  // 边说明脚注按边顺序
  for (const e of node.edges) {
    if (emitted.has(e.noteId)) continue;
    const fn = byId.get(e.noteId);
    if (!fn) throw new NodeFileError(`边说明脚注 [^${e.noteId}] 缺失`);
    if (fn.kind) throw new NodeFileError(`边说明脚注 [^${e.noteId}] 不应带 kind`);
    L.push(footnoteBlock(fn)); L.push('');
    emitted.add(e.noteId);
  }
  // 兜底：去掉末尾多余空行，保留单个结尾换行
  while (L.length && L[L.length - 1] === '') L.pop();
  return L.join('\n') + '\n';
}

/* ────────────────────────── 引文校验 ────────────────────────── */

export interface ValidateResult { ok: boolean; errors: string[] }

/**
 * 校验节点内全部引文（含历史依据）在原材料中逐字存在。
 * rawRoot: 原材料目录（约定 data/raw/）。
 */
export function validateCitations(node: CondenseNode, rawRoot: string): ValidateResult {
  const errors: string[] = [];
  const check = (c: Citation, where: string) => {
    const p = path.join(rawRoot, c.file);
    let line: string | undefined;
    try {
      const text = fs.readFileSync(p, 'utf8').replace(/\r\n/g, '\n');
      line = text.split('\n')[c.line - 1];
    } catch { errors.push(`${where}: 原材料打不开 ${p}`); return; }
    if (line === undefined) { errors.push(`${where}: ${c.file} 没有第 ${c.line} 行`); return; }
    if (c.quote === '') { errors.push(`${where}: ${c.file}:${c.line} 依据缺逐字引文`); return; }
    if (!line.includes(c.quote))
      errors.push(`${where}: 引文不在 ${c.file}:${c.line} —— 「${c.quote.slice(0, 40)}…」`);
  };
  for (const fn of node.footnotes) {
    if (!fn.kind) continue;
    fn.citations.forEach((c, i) => check(c, `[^${fn.id}] 依据#${i + 1}`));
    fn.history.forEach((h, i) => { if (h.citation) check(h.citation, `[^${fn.id}] 历史#${i + 1}`); });
  }
  return { ok: errors.length === 0, errors };
}
