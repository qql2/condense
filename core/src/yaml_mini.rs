/**
 * yaml_mini —— Condense 节点文件 frontmatter 的 YAML 子集解析器
 *
 * 从 `lib/yaml_mini.ts` 移植（2026-10-14 P0-2）。范围与容错规则与原实现逐条对齐：
 *   key: 标量                      （字符串/数字/布尔/null）
 *   key: {a: 1, b: "x"}           （流式映射，一层）
 *   key:                          （后接列表）
 *   - {a: 1, b: 2}                （流式映射列表项）
 *   - 标量                         （字符串列表项）
 *   - a: 1                        （块式映射列表项，可多行缩进续键——容忍手改）
 *   注释：整行 # 开头；行内 " #" 之后视为注释
 *
 * 刻意不做：多级嵌套、锚点引用、多行字面量、tag。碰到就抛错——
 * 让格式漂移在第一时间暴露，而不是被静默吞掉。
 */

use std::collections::BTreeMap;
use std::fmt;

#[derive(Debug, Clone, PartialEq)]
pub enum YamlValue {
    Str(String),
    Num(f64),
    Bool(bool),
    Null,
    Seq(Vec<YamlValue>),
    Map(YamlMap),
}

pub type YamlMap = BTreeMap<String, YamlValue>;

#[derive(Debug, Clone)]
pub struct YamlError(pub String);

impl fmt::Display for YamlError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{}", self.0)
    }
}
impl std::error::Error for YamlError {}

/// 找 " #"（前面必须有空白）；引号内的 # 不算
fn strip_comment(s: &str) -> &str {
    let mut in_s = false;
    let mut in_d = false;
    let mut prev: Option<char> = None;
    for (i, c) in s.char_indices() {
        let p = prev;
        prev = Some(c);
        if c == '\'' && !in_d {
            in_s = !in_s;
        } else if c == '"' && !in_s {
            in_d = !in_d;
        } else if c == '#' && !in_s && !in_d && p.is_some_and(|p| p.is_whitespace()) {
            return &s[..i];
        }
    }
    s
}

/// 按顶层逗号切分（尊重引号与花括号）
fn split_top(s: &str) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    let mut depth: i32 = 0;
    let mut in_s = false;
    let mut in_d = false;
    let mut cur = String::new();
    for c in s.chars() {
        if c == '\'' && !in_d {
            in_s = !in_s;
        }
        if c == '"' && !in_s {
            in_d = !in_d;
        }
        if !in_s && !in_d {
            if c == '{' || c == '[' {
                depth += 1;
            }
            if c == '}' || c == ']' {
                depth -= 1;
            }
            if c == ',' && depth == 0 {
                out.push(cur.trim().to_string());
                cur.clear();
                continue;
            }
        }
        cur.push(c);
    }
    if !cur.trim().is_empty() {
        out.push(cur.trim().to_string());
    }
    out
}

/// 数字：^-?\d+(\.\d+)?$（\d 只认 ASCII，与 JS 一致）
fn is_number(s: &str) -> bool {
    let b = s.as_bytes();
    let mut i = 0;
    if i < b.len() && b[i] == b'-' {
        i += 1;
    }
    let int_start = i;
    while i < b.len() && b[i].is_ascii_digit() {
        i += 1;
    }
    if i == int_start {
        return false;
    }
    if i < b.len() && b[i] == b'.' {
        i += 1;
        let frac_start = i;
        while i < b.len() && b[i].is_ascii_digit() {
            i += 1;
        }
        if i == frac_start {
            return false;
        }
    }
    i == b.len()
}

/// 单趟反转义：`\'` `\"` `\\` → 对应字符（与 JS `replace(/\\(['"\\])/g,'$1')` 同语义）
fn unescape(s: &str) -> String {
    let chars: Vec<char> = s.chars().collect();
    let mut out = String::new();
    let mut i = 0;
    while i < chars.len() {
        if chars[i] == '\\'
            && i + 1 < chars.len()
            && (chars[i + 1] == '\'' || chars[i + 1] == '"' || chars[i + 1] == '\\')
        {
            out.push(chars[i + 1]);
            i += 2;
        } else {
            out.push(chars[i]);
            i += 1;
        }
    }
    out
}

pub fn parse_scalar(raw: &str) -> YamlValue {
    let s = raw.trim();
    if s.is_empty() {
        return YamlValue::Null;
    }
    if s == "null" || s == "~" {
        return YamlValue::Null;
    }
    if s == "true" {
        return YamlValue::Bool(true);
    }
    if s == "false" {
        return YamlValue::Bool(false);
    }
    if is_number(s) {
        return YamlValue::Num(s.parse::<f64>().unwrap_or(0.0));
    }
    if s.len() >= 2
        && ((s.starts_with('"') && s.ends_with('"')) || (s.starts_with('\'') && s.ends_with('\'')))
    {
        return YamlValue::Str(unescape(&s[1..s.len() - 1]));
    }
    YamlValue::Str(s.to_string())
}

/// 是否形如 `{...}`
pub fn is_flow_map(s: &str) -> bool {
    let t = s.trim();
    t.starts_with('{') && t.ends_with('}')
}

pub fn parse_flow_map(raw: &str) -> Result<YamlMap, YamlError> {
    let t = raw.trim();
    if !(t.starts_with('{') && t.ends_with('}')) {
        return Err(YamlError(format!("不是流式映射: {}", raw)));
    }
    let inner = &t[1..t.len() - 1];
    let mut out = YamlMap::new();
    for part in split_top(inner) {
        if part.is_empty() {
            continue;
        }
        let i = part
            .find(':')
            .ok_or_else(|| YamlError(format!("流式映射项缺少冒号: {}", part)))?;
        let k = part[..i].trim().trim_matches(|c| c == '"' || c == '\'');
        out.insert(k.to_string(), parse_scalar(&part[i + 1..]));
    }
    Ok(out)
}

struct Line {
    indent: usize,
    content: String,
    line_no: usize,
}

fn to_lines(text: &str) -> Vec<Line> {
    text.split('\n')
        .enumerate()
        .filter_map(|(i, raw)| {
            let no_comment = strip_comment(raw);
            let trimmed = no_comment.trim_start();
            let indent = no_comment.chars().count() - trimmed.chars().count();
            let content = trimmed.to_string();
            if content.is_empty() {
                None
            } else {
                Some(Line {
                    indent,
                    content,
                    line_no: i + 1,
                })
            }
        })
        .collect()
}

/// 顶层键值切分：`^([^:]+):(.*)$`
fn split_kv(s: &str) -> Option<(String, String)> {
    let i = s.find(':')?;
    if i == 0 {
        return None;
    }
    Some((s[..i].trim().to_string(), s[i + 1..].trim().to_string()))
}

/// 解析 frontmatter 文本（不含首尾 --- 行）
pub fn parse_yaml(text: &str) -> Result<YamlMap, YamlError> {
    let lines = to_lines(text);
    let mut out = YamlMap::new();
    let mut i = 0;
    while i < lines.len() {
        let line = &lines[i];
        let kv = split_kv(&line.content);
        if kv.is_none() || line.indent != 0 {
            return Err(YamlError(format!(
                "第 {} 行不是顶层键值: {}",
                line.line_no, line.content
            )));
        }
        let (key, rest) = kv.unwrap();
        if !rest.is_empty() {
            // 行内有值：流式映射或标量（[] 空列表容忍，非空流式列表拒收）
            if rest == "[]" {
                out.insert(key, YamlValue::Seq(Vec::new()));
            } else if rest.starts_with('[') {
                return Err(YamlError(format!(
                    "第 {} 行：暂不支持非空流式列表，请用 - 逐行写",
                    line.line_no
                )));
            } else if is_flow_map(&rest) {
                out.insert(key, YamlValue::Map(parse_flow_map(&rest)?));
            } else {
                out.insert(key, parse_scalar(&rest));
            }
            i += 1;
            continue;
        }
        // 行内无值：必须跟列表（列表项 - 可顶格也可缩进，规范输出为顶格）
        i += 1;
        let mut items: Vec<YamlValue> = Vec::new();
        while i < lines.len() && lines[i].content.starts_with('-') {
            let (item_line_no, item_indent, body) = {
                let item = &lines[i];
                (item.line_no, item.indent, item.content[1..].trim().to_string())
            };
            if body.is_empty() {
                return Err(YamlError(format!(
                    "第 {} 行：暂不支持列表项换行",
                    item_line_no
                )));
            }
            if is_flow_map(&body) {
                items.push(YamlValue::Map(parse_flow_map(&body)?));
                i += 1;
            } else if let Some((k, v)) = split_kv(&body) {
                // 块式映射列表项：- key: v，后续键以相同缩进续行
                let mut map = YamlMap::new();
                map.insert(k, parse_scalar(&v));
                let base = item_indent;
                i += 1;
                while i < lines.len() && lines[i].indent > base && !lines[i].content.starts_with('-') {
                    let (k2, v2) = split_kv(&lines[i].content).ok_or_else(|| {
                        YamlError(format!("第 {} 行无法解析: {}", lines[i].line_no, lines[i].content))
                    })?;
                    map.insert(k2, parse_scalar(&v2));
                    i += 1;
                }
                items.push(YamlValue::Map(map));
            } else {
                items.push(parse_scalar(&body));
                i += 1;
            }
        }
        out.insert(key, YamlValue::Seq(items));
    }
    Ok(out)
}

/// 序列化辅助：值按需加引号（写出 canonical 流式格式用）
pub fn flow_value(v: &YamlValue) -> String {
    match v {
        YamlValue::Null => "null".to_string(),
        YamlValue::Num(n) => format!("{}", n),
        YamlValue::Bool(b) => b.to_string(),
        YamlValue::Str(s) => {
            // 裸日期（YYYY-MM-DD）在 YAML 1.1 里会被解析成 date 而非 string——
            // Obsidian/其他标准工具读 frontmatter 时类型就变了，必须加引号。
            // （built.at 带 T 不匹配本模式，无需处理）
            let is_bare_date = s.len() == 10
                && s.as_bytes()[4] == b'-'
                && s.as_bytes()[7] == b'-'
                && s.bytes().enumerate().all(|(i, c)| {
                    if i == 4 || i == 7 { true } else { c.is_ascii_digit() }
                });
            let needs_quote = s.is_empty()
                || is_bare_date
                || s.starts_with(|c| {
                    matches!(c, ',' | '{' | '}' | '[' | ']' | '#' | '&' | '*' | '!' | '|' | '>' | '\'' | '"' | '%' | '@' | '`')
                })
                || s.contains(": ")
                || s.contains(", ")
                // S129：before/after 是任意用户文本，" #" 在流式 YAML 里会被当行内注释
                // 截断，必须加引号。其余字段不受影响（原来就靠 ends_with 兜尾部）。
                || s.contains(" #")
                || s.ends_with(" #")
                || s != s.trim();
            if needs_quote {
                format!("\"{}\"", s.replace('\\', "\\\\").replace('"', "\\\""))
            } else {
                s.clone()
            }
        }
        // 节点文件不会写出嵌套结构；真碰到也不静默丢，按流式渲染
        YamlValue::Map(m) => {
            let entries: Vec<(&str, YamlValue)> =
                m.iter().map(|(k, v)| (k.as_str(), v.clone())).collect();
            flow_map(&entries)
        }
        YamlValue::Seq(items) => {
            let parts: Vec<String> = items.iter().map(flow_value).collect();
            format!("[{}]", parts.join(", "))
        }
    }
}

/// 序列化流式映射（单层，按传入顺序——调用方保证顺序即 canonical 顺序）
pub fn flow_map(entries: &[(&str, YamlValue)]) -> String {
    let parts: Vec<String> = entries
        .iter()
        .map(|(k, v)| format!("{}: {}", k, flow_value(v)))
        .collect();
    format!("{{{}}}", parts.join(", "))
}
