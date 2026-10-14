/**
 * yaml_mini —— Condense 节点文件 frontmatter 的 YAML 子集解析器
 *
 * 范围（只支持节点文件会用到的形态，超出即报错）：
 *   key: 标量                      （字符串/数字/布尔/null）
 *   key: {a: 1, b: "x"}           （流式映射，一层）
 *   key:                          （后接列表）
 *   - {a: 1, b: 2}                （流式映射列表项）
 *   - 标量                         （字符串列表项）
 *   - a: 1                        （块式映射列表项，可多行缩进续键——容忍手改）
 *   注释：整行 # 开头；行内 " #" 之后视为注释
 *
 * 刻意不做：多级嵌套、锚点引用、多行字面量、tag。碰到就抛错，
 * 让格式漂移在第一时间暴露，而不是被静默吞掉。
 */

export type YamlValue = string | number | boolean | null | YamlValue[] | { [k: string]: YamlValue };
export type YamlMap = { [k: string]: YamlValue };

export class YamlError extends Error {}

interface Line {
  indent: number;
  content: string; // 去掉缩进、去掉注释后的内容
  lineNo: number; // 1-based，在 frontmatter 文本内的行号
}

const FLOW_MAP = /^\{(.*)\}$/;

function stripComment(s: string): string {
  // 找 " #"（前面必须有空白）；引号内的 # 不算
  let inS = false, inD = false;
  for (let i = 0; i < s.length; i++) {
    const c = s[i];
    if (c === "'" && !inD) inS = !inS;
    else if (c === '"' && !inS) inD = !inD;
    else if (c === '#' && !inS && !inD && i > 0 && /\s/.test(s[i - 1])) return s.slice(0, i);
  }
  return s;
}

function splitTop(s: string): string[] {
  // 按顶层逗号切分（尊重引号与花括号）
  const out: string[] = [];
  let depth = 0, inS = false, inD = false, cur = '';
  for (const c of s) {
    if (c === "'" && !inD) inS = !inS;
    if (c === '"' && !inS) inD = !inD;
    if (!inS && !inD) {
      if (c === '{' || c === '[') depth++;
      if (c === '}' || c === ']') depth--;
      if (c === ',' && depth === 0) { out.push(cur.trim()); cur = ''; continue; }
    }
    cur += c;
  }
  if (cur.trim()) out.push(cur.trim());
  return out;
}

export function parseScalar(raw: string): YamlValue {
  let s = raw.trim();
  if (s === '' ) return null;
  if (s === 'null' || s === '~') return null;
  if (s === 'true') return true;
  if (s === 'false') return false;
  if (/^-?\d+(\.\d+)?$/.test(s)) return Number(s);
  if ((s.startsWith('"') && s.endsWith('"')) || (s.startsWith("'") && s.endsWith("'")))
    return s.slice(1, -1).replace(/\\(['"\\])/g, '$1');
  return s; // 普通字符串（含中文、时间戳、[^id] 等）
}

function parseFlowMap(raw: string): YamlMap {
  const m = raw.trim().match(FLOW_MAP);
  if (!m) throw new YamlError(`不是流式映射: ${raw}`);
  const out: YamlMap = {};
  for (const part of splitTop(m[1])) {
    if (!part) continue;
    const i = part.indexOf(':');
    if (i < 0) throw new YamlError(`流式映射项缺少冒号: ${part}`);
    const k = part.slice(0, i).trim().replace(/^["']|["']$/g, '');
    out[k] = parseScalar(part.slice(i + 1));
  }
  return out;
}

function toLines(text: string): Line[] {
  return text.split('\n').map((raw, i) => {
    const noComment = stripComment(raw);
    const trimmed = noComment.trimStart();
    return { indent: noComment.length - trimmed.length, content: trimmed, lineNo: i + 1 };
  }).filter(l => l.content !== '');
}

/** 解析 frontmatter 文本（不含首尾 --- 行） */
export function parseYaml(text: string): YamlMap {
  const lines = toLines(text);
  const out: YamlMap = {};
  let i = 0;
  while (i < lines.length) {
    const line = lines[i];
    const kv = line.content.match(/^([^:]+):(.*)$/);
    if (!kv || line.indent !== 0) throw new YamlError(`第 ${line.lineNo} 行不是顶层键值: ${line.content}`);
    const key = kv[1].trim();
    const rest = kv[2].trim();
    if (rest !== '') {
      // 行内有值：流式映射或标量（[] 空列表容忍，非空流式列表拒收）
      if (rest === '[]') { out[key] = []; }
      else if (rest.startsWith('[')) throw new YamlError(`第 ${line.lineNo} 行：暂不支持非空流式列表，请用 - 逐行写`);
      else out[key] = FLOW_MAP.test(rest) ? parseFlowMap(rest) : parseScalar(rest);
      i++;
      continue;
    }
    // 行内无值：必须跟列表（列表项 - 可顶格也可缩进，规范输出为顶格）
    i++;
    const items: YamlValue[] = [];
    while (i < lines.length && lines[i].content.startsWith('-')) {
      let item = lines[i];
      let body = item.content.slice(1).trim(); // 去掉 "- "
      if (body === '') throw new YamlError(`第 ${item.lineNo} 行：暂不支持列表项换行`);
      if (FLOW_MAP.test(body)) {
        items.push(parseFlowMap(body));
        i++;
      } else if (/^[^:]+:/.test(body)) {
        // 块式映射列表项：- key: v，后续键以相同缩进续行
        const map: YamlMap = {};
        const first = body.match(/^([^:]+):(.*)$/)!;
        map[first[1].trim()] = parseScalar(first[2]);
        const base = item.indent;
        i++;
        while (i < lines.length && lines[i].indent > base && !lines[i].content.startsWith('-')) {
          const kv2 = lines[i].content.match(/^([^:]+):(.*)$/);
          if (!kv2) throw new YamlError(`第 ${lines[i].lineNo} 行无法解析: ${lines[i].content}`);
          map[kv2[1].trim()] = parseScalar(kv2[2]);
          i++;
        }
        items.push(map);
      } else {
        items.push(parseScalar(body));
        i++;
      }
    }
    out[key] = items;
  }
  return out;
}

/** 序列化辅助：值按需加引号（写出 canonical 流式格式用） */
export function flowValue(v: YamlValue): string {
  if (v === null) return 'null';
  if (typeof v === 'number' || typeof v === 'boolean') return String(v);
  const s = String(v);
  const needsQuote = s === '' || /^[,{}\[\]#&*!|>'"%@`]/.test(s) || /: |, | #$/.test(s) || s !== s.trim();
  return needsQuote ? `"${s.replace(/(["\\])/g, '\\$1')}"` : s;
}

/** 序列化流式映射（单层） */
export function flowMap(obj: { [k: string]: YamlValue }): string {
  return '{' + Object.entries(obj).map(([k, v]) => `${k}: ${flowValue(v)}`).join(', ') + '}';
}
