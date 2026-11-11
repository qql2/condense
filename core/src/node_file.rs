/**
 * node_file —— Condense 节点文件（Markdown + 具名脚注）的读写库
 *
 * 从 `lib/node_file.ts` 移植（原实现 2026-10-14 P0-2，TypeScript 版）。
 * 格式 v0.1 的决策不变，只把 D3 的载体语言从 TypeScript 换成 Rust：
 *   D1 节点身份 = title，文件 = nodes/<title>.md，边 to: 引 title
 *   D2 脚注严格首行 `[^id]: kind · at · by`（kind ∈ ai_written/ai_inferred/user），
 *      依据锚点 `依据《file:line》` + `> 逐字引文`，历史锚点 `历史[kind · at]: content`
 *      其余自由 Markdown，parser 只咬死上述锚点
 *   D3 Rust（零依赖；原为 TypeScript / Node ≥ 24 原生 strip types）
 *
 * 具名脚注的意义（core-design §5.2）：插删句子不影响别人的标记。
 */

use std::collections::{BTreeMap, HashSet};
use std::fmt;
use std::path::Path;

use crate::yaml_mini::{flow_map, flow_value, parse_yaml, YamlMap, YamlValue};

const CONT_INDENT: usize = 5; // 脚注续行缩进（写出 canonical 格式）

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SourceKind {
    AiWritten,
    AiInferred,
    User,
    /// 融合陈述（D20 融合历史，qql2 2026-10-20 拍板）：归并自其它陈述的新内容。
    /// 徽章常驻——认可（节点转正）后 kind 不动，来源看构建链（via=merge·融合自…）。
    Fused,
}

impl SourceKind {
    pub fn as_str(self) -> &'static str {
        match self {
            SourceKind::AiWritten => "ai_written",
            SourceKind::AiInferred => "ai_inferred",
            SourceKind::User => "user",
            SourceKind::Fused => "fused",
        }
    }
    pub fn parse(s: &str) -> Option<SourceKind> {
        match s {
            "ai_written" => Some(SourceKind::AiWritten),
            "ai_inferred" => Some(SourceKind::AiInferred),
            "user" => Some(SourceKind::User),
            "fused" => Some(SourceKind::Fused),
            _ => None,
        }
    }
}

impl fmt::Display for SourceKind {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{}", self.as_str())
    }
}

/// 一次改动的**发起方**（S129）。
///
/// 与 `BuiltEntry.by` 分开：`by` 是落款（AI 写的话署模型名、用户写的话署「你」），
/// `actor` 只回答「这次写盘是谁发起的」——AI 提取 / AI 提案执行 = Ai，
/// 用户在界面上亲手改 = User。以前二者混在 `by` 一个自由字符串里，JNI 又统一硬编码
/// 「你」，于是 AI 改的和人改的在盘上完全同形，这是本次要修的第一条缺口。
///
/// 老文件的 built 没有这个字段（`None` = 未知），不猜、不回填。
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Actor {
    Ai,
    User,
}

impl Actor {
    pub fn as_str(self) -> &'static str {
        match self {
            Actor::Ai => "ai",
            Actor::User => "user",
        }
    }
    pub fn parse(s: &str) -> Option<Actor> {
        match s {
            "ai" => Some(Actor::Ai),
            "user" => Some(Actor::User),
            _ => None,
        }
    }
}

impl fmt::Display for Actor {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{}", self.as_str())
    }
}

#[derive(Debug, Clone, PartialEq)]
pub struct Citation {
    pub file: String,
    pub line: usize,
    pub quote: String,
}

/// 一条历史项。`depth` 让它能表达**树**（v0.9.37）：
/// 0 = 这条陈述自己的旧版本；≥1 = 被吸收（口述去重）陈述带来的子树，
/// 深度由 md 里 `↳` 的个数承载。父节点 = 前面最近一条 depth-1 的项。
///
/// 不做 `children: Vec<HistoryEntry>` 递归：md 是唯一真相源，而**缩进/前缀本来就是
/// 扁平序列上的相对量**——写成扁平 Vec 后，读写各改一处即可，git diff 也友好；
/// 实际树深只有 1~2 层，递归 API 换不来什么。
#[derive(Debug, Clone, PartialEq)]
pub struct HistoryEntry {
    pub kind: SourceKind,
    pub at: String,
    pub content: String,
    pub citation: Option<Citation>,
    pub depth: u8,
}

/// 陈述脚注（kind 存在）或边说明脚注（kind 为空）
#[derive(Debug, Clone, PartialEq)]
pub struct Footnote {
    pub id: String,
    pub kind: Option<SourceKind>,
    pub at: Option<String>,
    pub by: Option<String>,
    pub text: String, // 自由文本（如「原话『…』」、边的人话说明）
    pub citations: Vec<Citation>, // 本脚注自身的依据（历史各自的依据挂在 history 里）
    pub history: Vec<HistoryEntry>,
}

#[derive(Debug, Clone, PartialEq)]
pub struct Statement {
    pub text: String,
    pub footnote_id: String,
}

#[derive(Debug, Clone, PartialEq)]
pub struct Edge {
    pub r#type: String,
    pub to: String,
    pub status: String,
    pub note_id: String,
    pub note_text: String,
}

#[derive(Debug, Clone, PartialEq)]
pub struct Srs {
    pub due: Option<String>,
    pub snooze: Option<String>, // 埋卡到期时间（D17 补充）：有值且未过期 = 跳过中；评分时清空
    pub interval: f64,
    pub ease: f64,
    pub reps: f64,
}

impl Srs {
    /// 新提取节点的初始调度状态（due 空 = 新卡）
    pub fn fresh() -> Self {
        Self { due: None, snooze: None, interval: 0.0, ease: 2.5, reps: 0.0 }
    }
}

#[derive(Debug, Clone, PartialEq)]
pub struct BuiltEntry {
    pub by: String,
    pub model: Option<String>,
    pub at: String,
    pub via: String,
    pub src: Option<String>,
    /// 该次构建事件产生/修改的陈述脚注 id 或边的 note_id（可溯源：脚注展开/关系区据此显示构建链）
    pub targets: Vec<String>,
    /// S129：谁发起的（缺省 = 老数据，未知）
    pub actor: Option<Actor>,
    /// S129：改之前的样子（被删的陈述原文、旧关系说明、旧标题…）。
    /// 删除类动作尤其依赖它——「src 记脚注 id、删掉的内容 git 里有底」在手机端不成立，
    /// 手机端并不逐次提交。
    pub before: Option<String>,
    /// S129：改之后的样子（新关系说明、新标题、导入的节点名…）
    pub after: Option<String>,
}

#[derive(Debug, Clone, PartialEq)]
pub struct CondenseNode {
    pub title: String,
    pub status: String, // 候选 / 正式 / 你的
    /// 别名（D20 移植 Cortex name_index）：检索宽口径用，写形差异（虚拟DOM/虚拟 DOM/vdom）靠它撞上
    pub aliases: Vec<String>,
    pub srs: Srs,
    /// 陈述级调度（D19 细颗粒复习）：键 = 陈述脚注 id，只存评过分的（无条目 = 未排期）
    pub srs_stmt: BTreeMap<String, Srs>,
    /// 边说明级调度（D19）：键 = 边 note 脚注 id
    pub srs_edge: BTreeMap<String, Srs>,
    pub edges: Vec<Edge>,
    pub built: Vec<BuiltEntry>,
    pub statements: Vec<Statement>,
    pub footnotes: Vec<Footnote>,
}

#[derive(Debug, Clone)]
pub struct NodeFileError(pub String);

impl fmt::Display for NodeFileError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{}", self.0)
    }
}
impl std::error::Error for NodeFileError {}

/* ────────────────────────── 锚点解析 ────────────────────────── */

/// `^(ai_written|ai_inferred|user|fused)\s*·\s*(.+?)\s*·\s*(.+)$`
fn parse_kind_line(s: &str) -> Option<(SourceKind, String, String)> {
    for k in [
        SourceKind::AiWritten,
        SourceKind::AiInferred,
        SourceKind::User,
        SourceKind::Fused,
    ] {
        let Some(rest0) = s.strip_prefix(k.as_str()) else {
            continue;
        };
        let rest = rest0.trim_start();
        if !rest.starts_with('·') {
            return None;
        }
        // '·' 是多字节字符，必须按字符剥，不能切片 [1..]
        let rest = rest.strip_prefix('·').unwrap().trim_start(); // \s* 之后的 (.+?)
        // 非贪婪：停在第一个 '·'
        let pos = rest.find('·')?;
        let g2 = rest[..pos].trim();
        let g3 = rest[pos + '·'.len_utf8()..].trim();
        if g2.is_empty() || g3.is_empty() {
            return None;
        }
        return Some((k, g2.to_string(), g3.to_string()));
    }
    None
}

/// `^依据《(.+?):(\d+)》$`
fn parse_cit_anchor(s: &str) -> Option<(String, usize)> {
    let inner = s.strip_prefix("依据《")?.strip_suffix("》")?;
    let b = inner.as_bytes();
    let mut i = b.len();
    while i > 0 {
        i -= 1;
        if b[i] == b':' && i > 0 {
            let after = &inner[i + 1..];
            if !after.is_empty() && after.bytes().all(|c| c.is_ascii_digit()) {
                return Some((inner[..i].to_string(), after.parse::<usize>().ok()?));
            }
        }
    }
    None
}

/// `^↳*历史\[(ai_written|ai_inferred|user|fused)\s*·\s*(.+?)\]:\s*(.*)$`
/// 返回 (来源, 时间, 内容, 层级)。层级 = 前置 `↳` 的个数（v0.9.37 构建历史树）。
fn parse_hist_anchor(s: &str) -> Option<(SourceKind, String, String, u8)> {
    // 前缀 ↳ 表示「这是上一条的子树」：口述去重时被吸收陈述的构建历史挂在这里
    let mut depth = 0u8;
    let mut rest = s;
    while let Some(r) = rest.strip_prefix('↳') {
        depth = depth.saturating_add(1);
        rest = r;
    }
    let rest = rest.strip_prefix("历史[")?;
    // kind 取到第一个 `·` 为止，交给 SourceKind::parse 认——别在这里再抄一份名单：
    // 这里原本手写 [ai_written, ai_inferred, user]，漏了 fused，于是
    // `历史[fused · …]` 解析失败、被当成脚注正文吞掉（重跑一次就多一行噪声）。
    let sp = rest.find('·')?;
    let kind = SourceKind::parse(rest[..sp].trim())?;
    let after = rest[sp..].strip_prefix('·').unwrap().trim_start();
    let pos = after.find("]:")?;
    let g2 = after[..pos].trim();
    if g2.is_empty() {
        return None;
    }
    let g3 = after[pos + 2..].trim();
    Some((kind, g2.to_string(), g3.to_string(), depth))
}

/// `^(.+)\[\^([^\]]+)\]\s*$` —— 贪婪：取行尾最后一个 `[^id]`
fn parse_stmt_line(line: &str) -> Option<(String, String)> {
    let t = line.trim_end();
    if !t.ends_with(']') {
        return None;
    }
    let start = t.rfind("[^")?;
    let id = &t[start + 2..t.len() - 1];
    if id.is_empty() || id.contains(']') {
        return None;
    }
    let text = t[..start].to_string();
    if text.is_empty() {
        return None;
    }
    Some((text, id.to_string()))
}

/// 正文里是否还残留另一个脚注标记（一句只能有一个句尾标记）
/// 等价 JS `/\[\^[^\]]+\]/.test(s)`：逐个 `[^` 位置试，取第一个能闭合成 `[^id]` 的
fn has_footnote_marker(s: &str) -> bool {
    let mut rest = s;
    while let Some(i) = rest.find("[^") {
        let after = &rest[i + 2..];
        if let Some(j) = after.find(']') {
            let id = &after[..j];
            if !id.is_empty() && !id.contains(']') {
                return true;
            }
        }
        rest = &rest[i + 2..];
    }
    false
}

/// `^\[\^([^\]]+)\]:(.*)$` —— 脚注定义首行
fn footnote_head(line: &str) -> Option<(String, String)> {
    if !line.starts_with("[^") {
        return None;
    }
    let p = line.find(']')?;
    if !line[p + 1..].starts_with(':') {
        return None;
    }
    let id = &line[2..p];
    if id.is_empty() {
        return None;
    }
    Some((id.to_string(), line[p + 2..].trim().to_string()))
}

/* ────────────────────────── 读 ────────────────────────── */

fn split_frontmatter(md: &str) -> Result<(String, String), NodeFileError> {
    let normalized = md.replace("\r\n", "\n");
    let lines: Vec<&str> = normalized.split('\n').collect();
    if lines.first().map(|l| l.trim()) != Some("---") {
        return Err(NodeFileError("文件必须以 --- frontmatter 开头".into()));
    }
    let end = lines
        .iter()
        .skip(1)
        .position(|l| l.trim() == "---")
        .map(|p| p + 1);
    match end {
        None => Err(NodeFileError("frontmatter 未闭合（缺第二个 ---）".into())),
        Some(e) => Ok((lines[1..e].join("\n"), lines[e + 1..].join("\n"))),
    }
}

fn num_field(m: &YamlMap, key: &str, default: f64) -> f64 {
    match m.get(key) {
        Some(YamlValue::Num(n)) => *n,
        _ => default,
    }
}

fn fm_to_edges(v: Option<&YamlValue>) -> Result<Vec<Edge>, NodeFileError> {
    let items = match v {
        None | Some(YamlValue::Null) => return Ok(Vec::new()),
        Some(YamlValue::Seq(items)) => items,
        _ => return Err(NodeFileError("edges 必须是列表".into())),
    };
    let mut out = Vec::new();
    for (i, item) in items.iter().enumerate() {
        let m = match item {
            YamlValue::Map(m) => m,
            _ => return Err(NodeFileError(format!("edges[{}] 必须是映射", i))),
        };
        let mut vals: Vec<String> = Vec::new();
        for k in ["type", "to", "status", "note"] {
            match m.get(k) {
                Some(YamlValue::Str(s)) => vals.push(s.clone()),
                _ => {
                    return Err(NodeFileError(format!(
                        "edges[{}].{} 缺失或不是字符串",
                        i, k
                    )))
                }
            }
        }
        let note = &vals[3];
        let note_id = parse_note_ref(note)
            .ok_or_else(|| NodeFileError(format!("edges[{}].note 必须是 [^id] 形式，得到: {}", i, note)))?;
        out.push(Edge {
            r#type: vals[0].clone(),
            to: vals[1].clone(),
            status: vals[2].clone(),
            note_id,
            note_text: String::new(),
        });
    }
    Ok(out)
}

fn fm_to_built(v: Option<&YamlValue>) -> Result<Vec<BuiltEntry>, NodeFileError> {
    let items = match v {
        None | Some(YamlValue::Null) => return Ok(Vec::new()),
        Some(YamlValue::Seq(items)) => items,
        _ => return Err(NodeFileError("built 必须是列表".into())),
    };
    let mut out = Vec::new();
    for (i, item) in items.iter().enumerate() {
        let m = match item {
            YamlValue::Map(m) => m,
            _ => return Err(NodeFileError(format!("built[{}] 必须是映射", i))),
        };
        let by = m.get("by").and_then(as_str);
        let at = m.get("at").and_then(as_str);
        let via = m.get("via").and_then(as_str);
        let (Some(by), Some(at), Some(via)) = (by, at, via) else {
            return Err(NodeFileError(format!("built[{}] 缺 by/at/via", i)));
        };
        let targets = m
            .get("targets")
            .and_then(as_str)
            .map(|s| s.split('|').map(str::to_string).collect())
            .unwrap_or_default();
        out.push(BuiltEntry {
            by: by.to_string(),
            model: m.get("model").and_then(as_str).map(str::to_string),
            at: at.to_string(),
            via: via.to_string(),
            src: m.get("src").and_then(as_str).map(str::to_string),
            targets,
            actor: m.get("actor").and_then(as_str).and_then(Actor::parse),
            before: m.get("before").and_then(as_str).map(str::to_string),
            after: m.get("after").and_then(as_str).map(str::to_string),
        });
    }
    Ok(out)
}

fn as_str(v: &YamlValue) -> Option<&str> {
    match v {
        YamlValue::Str(s) => Some(s.as_str()),
        _ => None,
    }
}

/// `^\[\^([^\]]+)\]$`
fn parse_note_ref(s: &str) -> Option<String> {
    let inner = s.strip_prefix("[^")?.strip_suffix(']')?;
    if inner.is_empty() || inner.contains(']') {
        None
    } else {
        Some(inner.to_string())
    }
}

struct Collected {
    id: String,
    payload: String,
    cont: Vec<String>,
    next: usize,
}

/// 收集一个脚注的原始行（首行 payload + 续行数组，续行已去缩进）
fn collect_footnotes(
    body_lines: &[String],
    start_idx: usize,
    start_line_no: usize,
) -> Result<Collected, NodeFileError> {
    let (id, mut payload) = footnote_head(&body_lines[start_idx]).ok_or_else(|| {
        NodeFileError(format!(
            "第 {} 行不是脚注定义: {}",
            start_line_no, body_lines[start_idx]
        ))
    })?;
    let mut cont: Vec<String> = Vec::new();
    let mut i = start_idx + 1;
    let mut indent: Option<usize> = None;
    while i < body_lines.len() {
        let l = &body_lines[i];
        if l.trim().is_empty() {
            i += 1;
            continue; // 脚注之间的空行
        }
        let first = l.chars().next().unwrap_or('x');
        if !(first == ' ' || first == '\t') {
            break; // 回到列 0：下一个脚注或结束
        }
        let ind = l.chars().count() - l.trim_start().chars().count();
        if indent.is_none() {
            indent = Some(ind);
        }
        let stripped: String = l
            .chars()
            .skip(indent.unwrap())
            .collect::<String>()
            .trim_end()
            .to_string();
        if payload.is_empty() && cont.is_empty() {
            payload = stripped;
        } else {
            cont.push(stripped);
        }
        i += 1;
    }
    Ok(Collected {
        id,
        payload,
        cont,
        next: i,
    })
}

enum CitSlot {
    Own(usize),
    Hist(usize),
}

fn parse_statement_footnote(
    id: &str,
    payload: &str,
    cont: &[String],
    line_no: usize,
) -> Result<Footnote, NodeFileError> {
    let (kind, at, by) = parse_kind_line(payload).ok_or_else(|| {
        NodeFileError(format!(
            "第 {} 行脚注 [{}] 首行不是 kind · at · by: {}",
            line_no, id, payload
        ))
    })?;
    let mut f = Footnote {
        id: id.to_string(),
        kind: Some(kind),
        at: Some(at),
        by: Some(by),
        text: String::new(),
        citations: Vec::new(),
        history: Vec::new(),
    };
    let mut open_hist: Option<usize> = None;
    let mut open_cit: Option<CitSlot> = None;
    for line in cont {
        if let Some((k, at2, content, d)) = parse_hist_anchor(line) {
            // 夹一层：扁平表示法允许「跳到不存在的父级」（手改文件就能造出来），
            // 前端按 depth 缩进时那种行会悬空。深度最多比上一条多 1；
            // 第一条的上一条当作 0（所以首条只能是 0 或 1——吸收来的子树根就是 1）。
            let prev = f.history.last().map(|h| h.depth).unwrap_or(0);
            let depth = d.min(prev + 1);
            f.history.push(HistoryEntry {
                kind: k,
                at: at2,
                content,
                citation: None,
                depth,
            });
            open_hist = Some(f.history.len() - 1);
            open_cit = None;
            continue;
        }
        if let Some((file, ln)) = parse_cit_anchor(line) {
            let c = Citation {
                file,
                line: ln,
                quote: String::new(),
            };
            match open_hist {
                Some(hi) => {
                    f.history[hi].citation = Some(c);
                    open_cit = Some(CitSlot::Hist(hi));
                }
                None => {
                    f.citations.push(c);
                    open_cit = Some(CitSlot::Own(f.citations.len() - 1));
                }
            }
            continue;
        }
        if line.starts_with('>') {
            // 只剥 writer 固定写的那一个空格，引文自身的缩进要原样保留——
            // 引文是「逐字」的，缩进是有意义的（代码块的层级）。
            // 曾经用 .trim()，结果重跑一次引文缩进就丢了（34 文件 63 处）。
            let after = &line[1..];
            let q = after.strip_prefix(' ').unwrap_or(after).to_string();
            match &open_cit {
                None => {
                    return Err(NodeFileError(format!(
                        "第 {} 行脚注 [{}] 的引文行前面没有 依据《》: {}",
                        line_no, id, line
                    )))
                }
                Some(CitSlot::Own(i)) => {
                    let i = *i;
                    if f.citations[i].quote.is_empty() {
                        f.citations[i].quote = q;
                    } else {
                        f.citations[i].quote = format!("{}\n{}", f.citations[i].quote, q);
                    }
                }
                Some(CitSlot::Hist(i)) => {
                    let i = *i;
                    let new = {
                        let old = f.history[i].citation.as_ref().unwrap();
                        if old.quote.is_empty() {
                            q.clone()
                        } else {
                            format!("{}\n{}", old.quote, q)
                        }
                    };
                    f.history[i].citation.as_mut().unwrap().quote = new;
                }
            }
            continue;
        }
        open_cit = None;
        if f.text.is_empty() {
            f.text = line.clone();
        } else {
            f.text = format!("{}\n{}", f.text, line);
        }
    }
    Ok(f)
}

/// 边说明脚注（首行是人话说明，没有 kind · at · by）。
///
/// S129 之前这里把 `kind/at/by/history` 一律置空——于是关系永远没有自己的历史，
/// 改边说明的旧版本只能靠节点级 built 猜。现在边脚注和陈述脚注共用 `历史[...]`
/// 锚点：首行仍是纯说明，续行里的历史锚点被解析进 `history`，其余行仍是说明正文。
/// 老文件（无历史锚点）读出来的结果与以前逐字一致。
fn parse_edge_footnote(id: &str, payload: &str, cont: &[String]) -> Footnote {
    let mut f = Footnote {
        id: id.to_string(),
        kind: None,
        at: None,
        by: None,
        text: payload.to_string(),
        citations: Vec::new(),
        history: Vec::new(),
    };
    let mut open_hist: Option<usize> = None;
    let mut open_cit: Option<CitSlot> = None;
    for line in cont {
        if let Some((k, at2, content, d)) = parse_hist_anchor(line) {
            let prev = f.history.last().map(|h| h.depth).unwrap_or(0);
            let depth = d.min(prev + 1);
            f.history.push(HistoryEntry {
                kind: k,
                at: at2,
                content,
                citation: None,
                depth,
            });
            open_hist = Some(f.history.len() - 1);
            open_cit = None;
            continue;
        }
        if let Some((file, ln)) = parse_cit_anchor(line) {
            let c = Citation { file, line: ln, quote: String::new() };
            match open_hist {
                Some(hi) => {
                    f.history[hi].citation = Some(c);
                    open_cit = Some(CitSlot::Hist(hi));
                }
                None => {
                    f.citations.push(c);
                    open_cit = Some(CitSlot::Own(f.citations.len() - 1));
                }
            }
            continue;
        }
        // 只有刚出现过「依据《》」的 `>` 行才是引文；孤立 `>` 行是手写的说明正文，
        // 不能吞掉（边说明是自由文本，老文件里可能出现）。
        if line.starts_with('>') && open_cit.is_some() {
            let after = &line[1..];
            let q = after.strip_prefix(' ').unwrap_or(after).to_string();
            match &open_cit {
                Some(CitSlot::Own(i)) => {
                    let i = *i;
                    if f.citations[i].quote.is_empty() {
                        f.citations[i].quote = q;
                    } else {
                        f.citations[i].quote = format!("{}\n{}", f.citations[i].quote, q);
                    }
                }
                Some(CitSlot::Hist(i)) => {
                    let i = *i;
                    let new = {
                        let old = f.history[i].citation.as_ref().unwrap();
                        if old.quote.is_empty() { q.clone() } else { format!("{}\n{}", old.quote, q) }
                    };
                    f.history[i].citation.as_mut().unwrap().quote = new;
                }
                None => unreachable!(),
            }
            continue;
        }
        open_cit = None;
        if f.text.is_empty() {
            f.text = line.clone();
        } else {
            f.text = format!("{}\n{}", f.text, line);
        }
    }
    f
}

pub fn read_node(md: &str) -> Result<CondenseNode, NodeFileError> {
    let (fm_text, body) = split_frontmatter(md)?;
    let fm = parse_yaml(&fm_text)
        .map_err(|e| NodeFileError(format!("frontmatter 解析失败: {}", e)))?;

    let title = match fm.get("title").and_then(as_str) {
        Some(s) => s.to_string(),
        None => return Err(NodeFileError("frontmatter 缺 title".into())),
    };
    let status = match fm.get("status").and_then(as_str) {
        Some(s) => s.to_string(),
        None => return Err(NodeFileError("frontmatter 缺 status".into())),
    };
    let srs_raw: YamlMap = match fm.get("srs") {
        Some(YamlValue::Map(m)) => m.clone(),
        _ => YamlMap::new(),
    };
    let srs = Srs {
        due: srs_raw.get("due").and_then(as_str).map(str::to_string),
        snooze: srs_raw.get("snooze").and_then(as_str).map(str::to_string),
        interval: num_field(&srs_raw, "interval", 0.0),
        ease: num_field(&srs_raw, "ease", 2.5),
        reps: num_field(&srs_raw, "reps", 0.0),
    };
    // D19 细颗粒调度：扁平键 `srs_stmt.<id>: {due:…}` / `srs_edge.<id>: {…}`
    let srs_stmt = collect_srs_map(&fm, "srs_stmt.");
    let srs_edge = collect_srs_map(&fm, "srs_edge.");
    // D20 别名：块式列表（`aliases:\n- x`），缺失/空 = 无别名；非字符串项忽略
    let aliases = match fm.get("aliases") {
        Some(YamlValue::Seq(items)) => items
            .iter()
            .filter_map(|v| match v {
                YamlValue::Str(s) => Some(s.clone()),
                _ => None,
            })
            .collect(),
        _ => Vec::new(),
    };

    let body_lines: Vec<String> = body.split('\n').map(str::to_string).collect();
    let mut node = CondenseNode {
        title: title.clone(),
        status,
        aliases,
        srs,
        srs_stmt,
        srs_edge,
        edges: fm_to_edges(fm.get("edges"))?,
        built: fm_to_built(fm.get("built"))?,
        statements: Vec::new(),
        footnotes: Vec::new(),
    };

    // 正文
    let mut i = 0;
    let mut heading_seen = false;
    let mut in_footnotes = false;
    let mut line_no: usize;
    while i < body_lines.len() {
        let raw = &body_lines[i];
        line_no = i + 1;
        let line = raw.trim_end_matches('\r').to_string();
        if line.trim().is_empty() {
            i += 1;
            continue;
        }

        if !heading_seen && !in_footnotes {
            let h = match line.strip_prefix("# ") {
                Some(h) if !h.is_empty() => h.to_string(),
                _ => {
                    return Err(NodeFileError(format!(
                        "第 {} 行：正文必须以 \"# 标题\" 开头，得到: {}",
                        line_no, line
                    )))
                }
            };
            if h.trim() != node.title {
                return Err(NodeFileError(format!(
                    "第 {} 行：正文标题「{}」与 frontmatter title「{}」不一致",
                    line_no, h, node.title
                )));
            }
            heading_seen = true;
            i += 1;
            continue;
        }

        if !in_footnotes && footnote_head(&line).is_some() {
            in_footnotes = true;
            continue; // 下一轮同一行进 inFootnotes 分支（与原实现一致）
        }
        if in_footnotes {
            let collected = collect_footnotes(&body_lines, i, line_no)?;
            let is_statement = parse_kind_line(&collected.payload).is_some();
            node.footnotes.push(if is_statement {
                parse_statement_footnote(
                    &collected.id,
                    &collected.payload,
                    &collected.cont,
                    line_no,
                )?
            } else {
                parse_edge_footnote(&collected.id, &collected.payload, &collected.cont)
            });
            i = collected.next;
            continue;
        }

        if line.starts_with("<!--") {
            if !line.trim_end().ends_with("-->") {
                return Err(NodeFileError(format!(
                    "第 {} 行：暂不支持跨行注释",
                    line_no
                )));
            }
            i += 1;
            continue;
        }
        if let Some((text, fid)) = parse_stmt_line(&line) {
            if has_footnote_marker(&text) {
                return Err(NodeFileError(format!(
                    "第 {} 行：一句陈述只能有一个句尾脚注标记",
                    line_no
                )));
            }
            node.statements.push(Statement {
                text: text.trim().to_string(),
                footnote_id: fid,
            });
            i += 1;
            continue;
        }
        return Err(NodeFileError(format!(
            "第 {} 行：正文出现无法识别的行: {}",
            line_no, line
        )));
    }
    if !heading_seen {
        return Err(NodeFileError("正文缺少 \"# 标题\" 行".into()));
    }

    // 引用完整性
    let by_id: BTreeMap<&str, &Footnote> =
        node.footnotes.iter().map(|f| (f.id.as_str(), f)).collect();
    let mut used: HashSet<&str> = HashSet::new();
    for (idx, st) in node.statements.iter().enumerate() {
        let f = by_id
            .get(st.footnote_id.as_str())
            .ok_or_else(|| NodeFileError(format!("第 {} 句的脚注 [^{}] 不存在", idx + 1, st.footnote_id)))?;
        if f.kind.is_none() {
            return Err(NodeFileError(format!(
                "陈述 [^{}] 的脚注缺少 kind 首行",
                st.footnote_id
            )));
        }
        used.insert(st.footnote_id.as_str());
    }
    for e in node.edges.iter_mut() {
        let f = by_id.get(e.note_id.as_str()).ok_or_else(|| {
            NodeFileError(format!(
                "边 {}→{} 的说明脚注 [^{}] 不存在",
                e.r#type, e.to, e.note_id
            ))
        })?;
        if f.kind.is_some() {
            return Err(NodeFileError(format!(
                "边说明脚注 [^{}] 不应带 kind 首行",
                e.note_id
            )));
        }
        e.note_text = f.text.clone();
        used.insert(e.note_id.as_str());
    }
    for f in node.footnotes.iter() {
        if !used.contains(f.id.as_str()) {
            return Err(NodeFileError(format!(
                "脚注 [^{}] 没有被任何陈述或边引用（孤儿脚注）",
                f.id
            )));
        }
    }
    Ok(node)
}

/* ────────────────────────── 写 ────────────────────────── */

fn footnote_block(f: &Footnote) -> String {
    let pad = " ".repeat(CONT_INDENT);
    let emit_cit = |c: &Citation, out: &mut Vec<String>| {
        out.push(format!("{}依据《{}:{}》", pad, c.file, c.line));
        for q in c.quote.split('\n') {
            out.push(format!("{}> {}", pad, q));
        }
    };
    let mut out: Vec<String> = Vec::new();
    match f.kind {
        // 边说明脚注（无 kind 首行）。多行时**必须**和陈述脚注一样缩进续行：
        // 以前这里一行拼完，多出来的行顶格输出，而 collect_footnotes 见到顶格行
        // 就当「下一个脚注」——于是写出来的文件自己读不回来（报「第 N 行不是脚注定义」）。
        None => {
            for (i, t) in f.text.split('\n').enumerate() {
                if i == 0 {
                    out.push(format!("[^{}]: {}", f.id, t));
                } else {
                    out.push(format!("{}{}", pad, t));
                }
            }
        }
        Some(kind) => {
            out.push(format!(
                "[^{}]: {} · {} · {}",
                f.id,
                kind.as_str(),
                f.at.as_deref().unwrap_or(""),
                f.by.as_deref().unwrap_or("")
            ));
            if !f.text.is_empty() {
                for t in f.text.split('\n') {
                    out.push(format!("{}{}", pad, t));
                }
            }
        }
    }
    for c in &f.citations {
        emit_cit(c, &mut out);
    }
    for h in &f.history {
        // `↳` 的个数 = 层级（v0.9.37 构建历史树）。缩进不动——CONT_INDENT 是续行
        // 收集的锚（collect_footnotes 按首条续行的缩进推断），改缩进会连带错位。
        // S129：边脚注也走这里，关系于是和陈述共用同一份历史。
        out.push(format!(
            "{}{}历史[{} · {}]: {}",
            pad,
            "↳".repeat(h.depth as usize),
            h.kind.as_str(),
            h.at,
            h.content
        ));
        if let Some(c) = &h.citation {
            emit_cit(c, &mut out);
        }
    }
    out.join("\n")
}

fn str_val(s: &str) -> YamlValue {
    YamlValue::Str(s.to_string())
}

/// D19：从 frontmatter 收集扁平键细颗粒调度（`srs_stmt.<id>: {due:…}`）。
/// 值不是流式映射的条目忽略（容忍手改坏行，不让整个文件读不出来）。
fn collect_srs_map(fm: &YamlMap, prefix: &str) -> BTreeMap<String, Srs> {
    fm.iter()
        .filter(|(k, _)| k.starts_with(prefix))
        .filter_map(|(k, v)| match v {
            YamlValue::Map(m) => Some((k[prefix.len()..].to_string(), srs_from_map(m))),
            _ => None,
        })
        .collect()
}

fn srs_from_map(m: &YamlMap) -> Srs {
    Srs {
        due: m.get("due").and_then(as_str).map(str::to_string),
        snooze: m.get("snooze").and_then(as_str).map(str::to_string),
        interval: num_field(m, "interval", 0.0),
        ease: num_field(m, "ease", 2.5),
        reps: num_field(m, "reps", 0.0),
    }
}

/// D19：细颗粒调度一行（`srs_stmt.<id>: {…}`）。BTreeMap 保证输出按 id 序稳定。
/// id 含会破坏顶层键解析的字符（: { } , [ ] # 空白）时跳过不写——调度不丢内容，只是该条暂不排期。
fn srs_item_line(prefix: &str, id: &str, s: &Srs) -> Option<String> {
    if id.is_empty() || id.chars().any(|c| ":{}[],# \t".contains(c)) {
        return None;
    }
    let mut pairs: Vec<(&str, YamlValue)> = vec![
        (
            "due",
            s.due.as_ref().map(|x| str_val(x)).unwrap_or(YamlValue::Null),
        ),
        ("interval", YamlValue::Num(s.interval)),
        ("ease", YamlValue::Num(s.ease)),
        ("reps", YamlValue::Num(s.reps)),
    ];
    if let Some(x) = &s.snooze {
        pairs.push(("snooze", str_val(x)));
    }
    Some(format!("{}.{}: {}", prefix, id, flow_map(&pairs)))
}

pub fn write_node(node: &CondenseNode) -> Result<String, NodeFileError> {
    let mut l: Vec<String> = Vec::new();
    l.push("---".into());
    l.push(format!("title: {}", flow_value(&str_val(&node.title))));
    l.push(format!("status: {}", flow_value(&str_val(&node.status))));
    let mut srs_pairs: Vec<(&str, YamlValue)> = vec![
        (
            "due",
            node.srs
                .due
                .as_ref()
                .map(|s| str_val(s))
                .unwrap_or(YamlValue::Null),
        ),
        ("interval", YamlValue::Num(node.srs.interval)),
        ("ease", YamlValue::Num(node.srs.ease)),
        ("reps", YamlValue::Num(node.srs.reps)),
    ];
    // snooze 只在有值时写——旧文件没这个字段，重写保持逐字节不变（roundtrip 幂等）
    if let Some(s) = &node.srs.snooze {
        srs_pairs.push(("snooze", str_val(s)));
    }
    l.push(format!("srs: {}", flow_map(&srs_pairs)));
    // D20 别名：空则一个键都不写（旧文件逐字节不变）；块式列表逐行
    if !node.aliases.is_empty() {
        l.push("aliases:".into());
        for a in &node.aliases {
            l.push(format!("- {}", flow_value(&str_val(a))));
        }
    }
    // D19 细颗粒调度：只写有记录的条目（无条目 = 未排期，不占文件）；空 map 一个键都不写，旧文件逐字节不变
    for (id, s) in &node.srs_stmt {
        if let Some(line) = srs_item_line("srs_stmt", id, s) {
            l.push(line);
        }
    }
    for (id, s) in &node.srs_edge {
        if let Some(line) = srs_item_line("srs_edge", id, s) {
            l.push(line);
        }
    }
    l.push("edges:".into());
    for e in &node.edges {
        l.push(format!(
            "- {}",
            flow_map(&[
                ("type", str_val(&e.r#type)),
                ("to", str_val(&e.to)),
                ("status", str_val(&e.status)),
                ("note", str_val(&format!("[^{}]", e.note_id))),
            ])
        ));
    }
    l.push("built:".into());
    for b in &node.built {
        let mut entries: Vec<(&str, YamlValue)> = vec![
            ("by", str_val(&b.by)),
            ("at", str_val(&b.at)),
            ("via", str_val(&b.via)),
        ];
        if let Some(m) = &b.model {
            if !m.is_empty() {
                entries.push(("model", str_val(m)));
            }
        }
        if let Some(s) = &b.src {
            if !s.is_empty() {
                entries.push(("src", str_val(s)));
            }
        }
        // targets 只在非空时写——老文件的 built 没有这个字段，重写保持逐字节不变（roundtrip 幂等）
        if !b.targets.is_empty() {
            entries.push(("targets", str_val(&b.targets.join("|"))));
        }
        // S129 的新字段一律「有值才写」：老 built 条目重写后仍是原来的那一行，
        // read→write 逐字节幂等不被破坏，也就不需要迁移 1037 个节点文件。
        if let Some(a) = b.actor {
            entries.push(("actor", str_val(a.as_str())));
        }
        if let Some(s) = &b.before {
            if !s.is_empty() {
                entries.push(("before", str_val(s)));
            }
        }
        if let Some(s) = &b.after {
            if !s.is_empty() {
                entries.push(("after", str_val(s)));
            }
        }
        l.push(format!("- {}", flow_map(&entries)));
    }
    l.push("---".into());
    l.push(String::new());
    l.push(format!("# {}", node.title));
    l.push(String::new());
    for st in &node.statements {
        l.push(format!("{}[^{}]", st.text, st.footnote_id));
    }
    l.push(String::new());
    l.push("<!-- ── 脚注区：正文不显示，点角标才展开 ── -->".into());
    l.push(String::new());

    let by_id: BTreeMap<&str, &Footnote> =
        node.footnotes.iter().map(|f| (f.id.as_str(), f)).collect();
    let mut emitted: HashSet<&str> = HashSet::new();
    // 陈述脚注按正文出现顺序
    for st in &node.statements {
        if emitted.contains(st.footnote_id.as_str()) {
            continue;
        }
        let f = by_id.get(st.footnote_id.as_str()).ok_or_else(|| {
            NodeFileError(format!(
                "陈述引用的脚注 [^{}] 缺失或无 kind",
                st.footnote_id
            ))
        })?;
        if f.kind.is_none() {
            return Err(NodeFileError(format!(
                "陈述引用的脚注 [^{}] 缺失或无 kind",
                st.footnote_id
            )));
        }
        l.push(footnote_block(f));
        l.push(String::new());
        emitted.insert(st.footnote_id.as_str());
    }
    // 边说明脚注按边顺序
    for e in &node.edges {
        if emitted.contains(e.note_id.as_str()) {
            continue;
        }
        let f = by_id
            .get(e.note_id.as_str())
            .ok_or_else(|| NodeFileError(format!("边说明脚注 [^{}] 缺失", e.note_id)))?;
        if f.kind.is_some() {
            return Err(NodeFileError(format!(
                "边说明脚注 [^{}] 不应带 kind",
                e.note_id
            )));
        }
        l.push(footnote_block(f));
        l.push(String::new());
        emitted.insert(e.note_id.as_str());
    }
    // 兜底：去掉末尾多余空行，保留单个结尾换行
    while l.last().is_some_and(|s| s.is_empty()) {
        l.pop();
    }
    Ok(l.join("\n") + "\n")
}

/* ────────────────────────── 引文校验 ────────────────────────── */

#[derive(Debug, Clone, PartialEq)]
pub struct ValidateResult {
    pub ok: bool,
    pub errors: Vec<String>,
    pub warnings: Vec<String>,
}

/// 原材料内容缓存：同一份材料会被一个节点的多条引文反复引用，
/// 不缓存就是每条引文一次全量 read_to_string + 一次全文 replace。
/// 只在一次 `validate_citations` 内有效（校验完就扔，不占常驻内存）。
type RawCache = std::collections::BTreeMap<std::path::PathBuf, String>;

fn check_citation(
    c: &Citation,
    where_: &str,
    raw_root: &Path,
    cache: &mut RawCache,
    errors: &mut Vec<String>,
    warnings: &mut Vec<String>,
) {
    let p = raw_root.join(&c.file);
    let text = match cache.entry(p.clone()) {
        std::collections::btree_map::Entry::Occupied(e) => e.into_mut(),
        std::collections::btree_map::Entry::Vacant(e) => match std::fs::read_to_string(&p) {
            Ok(t) => e.insert(t.replace("\r\n", "\n")),
            Err(_) => {
                errors.push(format!("{}: 原材料打不开 {}", where_, p.display()));
                return;
            }
        },
    };
    let idx = match c.line.checked_sub(1) {
        Some(i) => i,
        None => {
            errors.push(format!("{}: {} 没有第 {} 行", where_, c.file, c.line));
            return;
        }
    };
    // 引文可以是多行的（写入时每个 `>` 行拼成 \n，读取时同理）。
    // 以前只取 `c.line` 那**一行**去 contains，多行引文必然不命中——
    // 于是报「引文不在 file:line」的假错，而引文其实一字不差。
    let lines: Vec<&str> = text.split('\n').collect();
    if idx >= lines.len() {
        errors.push(format!("{}: {} 没有第 {} 行", where_, c.file, c.line));
        return;
    }
    let span = c.quote.split('\n').count().max(1);
    let line = lines[idx..(idx + span).min(lines.len())].join("\n");
    if c.quote.is_empty() {
        errors.push(format!(
            "{}: {}:{} 依据缺逐字引文",
            where_, c.file, c.line
        ));
        return;
    }
    if !line.contains(&c.quote) {
        if let Some(reason) = loose_match(&c.quote, &line) {
            warnings.push(format!(
                "{}: {}:{} {}",
                where_, c.file, c.line, reason
            ));
        } else {
            let head: String = c.quote.chars().take(40).collect();
            errors.push(format!(
                "{}: 引文不在 {}:{} —— 「{}…」",
                where_, c.file, c.line, head
            ));
        }
    }
}

/// P0-1 loose 口径兜底（实测 ~2% 噪声，探针的 verbatim_ok_loose 同源）：
/// ① 去空白比较——LLM 复制引文时把原文的 NBSP(\xa0) 归一成普通空格；
/// ② 省略号引文——LLM 截断长引文，分段去空白逐字命中。
/// 两层都只是空白级差异，字符序列不变，改写过的引文依然会被拒。
fn loose_match(quote: &str, line: &str) -> Option<&'static str> {
    let strip = |s: &str| -> String { s.chars().filter(|c| !c.is_whitespace()).collect() };
    let ln = strip(line);
    let q = strip(quote);
    if !q.is_empty() && ln.contains(&q) {
        return Some("引文有空白差异（去空白逐字命中）");
    }
    let qe = quote.replace("...", "…");
    if qe.contains('…') {
        let segs: Vec<String> = qe.split('…').map(strip).filter(|s| !s.is_empty()).collect();
        if !segs.is_empty() && segs.iter().all(|s| ln.contains(s)) {
            return Some("省略号引文（分段去空白逐字命中）");
        }
    }
    None
}

/* ────────────────────────── 文件名净化（D1「title 即文件名」的写入层职责） ────────────────────────── */

/**
 * D1 说 title 即身份、文件名 = `<title>.md`。但 LLM 给出来的 title 字符集不可控
 * （schema 的 `type:string` 锁不住字符集），直接拿去拼路径就是确定性崩溃——
 * P2-1 实测：248 节点崩在 `getter / setter`，只落盘 28。
 *
 * 所以**净化是写入层的固定职责**，不是调用方的好习惯。规则三条：
 *   1. 只改文件名，**文件内 title 一律原样不动**——title 是身份，文件名只是存储键；
 *   2. 非法字符换成**全角替身**，不删除——肉眼还能看出原意，不做不可逆的信息损失；
 *   3. 净化后撞名**报错**，绝不静默覆盖（静默覆盖 = 丢一个节点，且没人会发现）。
 */

/// 文件名非法字符 → 全角替身。
/// `/` `\` 是路径分隔符（POSIX / Windows）；`:` Windows 非法且 macOS 下易被误认 scheme；
/// `*` `?` `"` `<` `>` `|` Windows 非法。
const FILENAME_ESCAPES: [(char, char); 9] = [
    ('/', '／'),
    ('\\', '＼'),
    (':', '：'),
    ('*', '＊'),
    ('?', '？'),
    ('"', '＂'),
    ('<', '＜'),
    ('>', '＞'),
    ('|', '｜'),
];

/// Windows 保留设备名（不带扩展名也中招，如 `con.md` 就是 CON 设备）。
const WINDOWS_RESERVED: [&str; 22] = [
    "con", "prn", "aux", "nul",
    "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
    "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9",
];

/// 文件名主体（不含 .md）的字节上限。ext4 / APFS 都是 255 字节，给 `.md` 留余量。
const FILENAME_MAX_BYTES: usize = 240;

/// 同步工具造的**冲突副本** —— 不是节点，是「同一个文件两边都改过」的证据。
///
/// 命名来自各家工具：
/// - Syncthing / 微力同步：`<原名>.sync-conflict-20261029-201500-ABCDEFG.md`
/// - Dropbox：`<原名> (conflicted copy 2026-10-29).md`
/// - 本地化过的：`<原名> (冲突副本).md`
///
/// **为什么必须排除**：副本里的 `title:` 与原文件完全相同，放进来就变成
/// 「两个文件、同一个 title」，写操作靠 title 反推路径时只能命中一个，
/// 另一个永远改不到也删不掉。
///
/// **只认明确标记，不猜**：`xxx 2.md` 虽可疑但也是合法节点名，宁可漏判不能误伤。
/// 与 Android 端 `isConflictCopyName` 必须一致（双份实现，判据一处都不能差）。
pub fn is_conflict_copy(name: &str) -> bool {
    let lower = name.to_lowercase();
    lower.contains(".sync-conflict-")
        || lower.contains("(conflicted copy")
        || lower.contains(" conflicted copy ")
        || name.contains("(冲突副本")
}

/// 这个文件名是不是一个节点（扫描目录时的唯一判据）。
///
/// 三件事一起挡：扩展名不是 `.md`、macOS 的 AppleDouble 残留 `._X.md`、
/// 同步工具的冲突副本。与 Android 端 `isNodeFileName` 同口径。
pub fn is_node_file_name(name: &str) -> bool {
    name.ends_with(".md") && !name.starts_with("._") && !is_conflict_copy(name)
}

/// 路径版：[is_node_file_name] 只看文件名，不看父目录。
///
/// 扫描 nodes/ 的每一处都必须走这个函数。以前每个调用点各写一遍
/// `extension() == "md"`，后来加 `._` 过滤时就有几处漏改（实测漏了会让 537 个节点
/// 变成 1074 个）。判据只留一份，才不会下次又漏。
pub fn is_node_path(p: &Path) -> bool {
    p.file_name()
        .and_then(|n| n.to_str())
        .map(is_node_file_name)
        .unwrap_or(false)
}

/// title → 落盘文件名（不含 `.md` 后缀）。
pub fn title_to_filename(title: &str) -> String {
    let mut s: String = title
        .chars()
        .filter(|c| !c.is_control()) // 控制字符（含 \n \r \t \0）直接丢弃
        .map(|c| {
            FILENAME_ESCAPES
                .iter()
                .find(|(from, _)| *from == c)
                .map(|(_, to)| *to)
                .unwrap_or(c)
        })
        .collect();

    // 收尾清理：Windows 吃掉尾部点/空格，前导点会变成隐藏文件
    s = s.trim().trim_matches('.').trim().to_string();
    if s.is_empty() {
        s = "untitled".into();
    }
    if WINDOWS_RESERVED.iter().any(|r| s.eq_ignore_ascii_case(r)) {
        s.push('_');
    }
    truncate_bytes(&s, FILENAME_MAX_BYTES)
}

/// 一批 title → 各自的落盘文件名（顺序与入参对齐）。
/// 净化后两个不同 title 撞成同一个文件名时报错——覆盖等于丢节点，不能静默。
pub fn plan_filenames(titles: &[String]) -> Result<Vec<String>, NodeFileError> {
    let mut seen: BTreeMap<String, String> = BTreeMap::new();
    let mut out = Vec::with_capacity(titles.len());
    for t in titles {
        let name = title_to_filename(t);
        if let Some(prev) = seen.get(&name) {
            return Err(NodeFileError(format!(
                "净化后撞名：「{prev}」与「{t}」都会落成 {name}.md —— 不覆盖，请改标题或补净化规则"
            )));
        }
        seen.insert(name.clone(), t.clone());
        out.push(name);
    }
    Ok(out)
}

/// 按字节截断，且不切断 UTF-8 字符。
fn truncate_bytes(s: &str, max: usize) -> String {
    if s.len() <= max {
        return s.to_string();
    }
    let mut end = max;
    while end > 0 && !s.is_char_boundary(end) {
        end -= 1;
    }
    s[..end].to_string()
}

/**
 * 校验节点内全部引文（含历史依据）在原材料中逐字存在。
 * raw_root: 原材料目录（约定 data/raw/）。
 */
pub fn validate_citations(node: &CondenseNode, raw_root: &Path) -> ValidateResult {
    let mut errors: Vec<String> = Vec::new();
    let mut warnings: Vec<String> = Vec::new();
    let mut cache: RawCache = RawCache::new();
    for f in &node.footnotes {
        if f.kind.is_none() {
            continue;
        }
        for (i, c) in f.citations.iter().enumerate() {
            check_citation(
                c,
                &format!("[^{}] 依据#{}", f.id, i + 1),
                raw_root,
                &mut cache,
                &mut errors,
                &mut warnings,
            );
        }
        for (i, h) in f.history.iter().enumerate() {
            if let Some(c) = &h.citation {
                check_citation(
                    c,
                    &format!("[^{}] 历史#{}", f.id, i + 1),
                    raw_root,
                    &mut cache,
                    &mut errors,
                    &mut warnings,
                );
            }
        }
    }
    ValidateResult {
        ok: errors.is_empty(),
        errors,
        warnings,
    }
}

/// D22：从脚注的文本行里取出复习问题（`问「…」`）。
///
/// 问题就存在脚注的自由文本行里——格式本来就有「原话『…』」这类行，
/// 所以不用给结构加字段；旧节点没有这一行 = 该条没提问，roundtrip 不受影响。
pub fn question_of(f: &Footnote) -> Option<String> {
    for line in f.text.split('\n') {
        let t = line.trim();
        let Some(rest) = t.strip_prefix("问「") else {
            continue;
        };
        let Some(q) = rest.strip_suffix("」") else {
            continue;
        };
        if !q.trim().is_empty() {
            return Some(q.trim().to_string());
        }
    }
    None
}
