/**
 * server —— 最小 HTTP 服务（手写，零依赖）
 *
 * 为什么手写：crates.io 在这台机器上拉不动（static.crates.io 不可达），而引一个
 * HTTP 框架只为几个接口不划算。项目里 yaml_mini / json_mini 本来就是同一套路子。
 * 只做几件事：
 *   1. 静态托管 web-ui/dist（vite 的产物，前端不用重新构建就能用）
 *   2. POST /api/approve  —— 认可，改 md 文件（走 writeback），随后刷新快照
 *   3. POST /api/chat     —— 费曼教练对话（P1-2；可选 target：攻克某条陈述，P1-2b）
 *   4. POST /api/organize —— 把口述整理成陈述草稿（P1-2；同样可选 target）
 *   5. POST /api/speak    —— 确认入正文：追加 user 陈述，节点转「你的」（P1-2）
 *   6. POST /api/replace  —— 确认替换：某条陈述换成你的话，旧段进历史（P1-2b）
 *   6. GET  /api/health
 *
 * 刻意不做：鉴权、并发控制、HTTPS。这是局域网内自用的单人工具——需要登录的
 * 那天，说明它已经不是单人工具了，那时再整体重做。
 */

use std::fs;
use std::io::{BufRead, BufReader, Read, Write};
use std::net::{TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::sync::Arc;

use crate::dialogue;
use crate::extract::{run_export, DEFAULT_MODEL};
use crate::json_mini::{parse_json, JsonValue};
use crate::node_file::{read_node, title_to_filename, CondenseNode};
use crate::node_file::NodeFileError;
use crate::writeback::{
    add_edge, approve_node, edit_edge, find_edge_note_id, remove_edge, rename, replace, review,
    speak, ApproveOutcome, EdgeOutcome, Rating, ReplaceOutcome,
};

pub struct ServeConfig {
    pub dist: PathBuf,           // 静态站点根目录（web-ui/dist）
    pub nodes: PathBuf,          // 节点目录（data/nodes）
    pub raw: PathBuf,            // 原材料目录（data/raw）
    pub snapshot: PathBuf,       // 快照 graph.json 写到哪（web-ui/public/graph.json）
    pub api_key: Option<String>, // PACKY_API_KEY；没有只是对话不可用，浏览/认可不受影响
    pub user: String,            // 口述落款是谁（CONDENSE_USER → git config → me）
}

/// 刷新快照：导出到 public/graph.json（构建的输入源），再同步一份到 dist 供服务直接读。
/// 只写 dist 的话，下次 npm run build 会用旧的 public/ 把新数据覆盖掉。
fn refresh_snapshot(cfg: &ServeConfig) -> Result<String, String> {
    let s = run_export(&cfg.nodes, &cfg.raw, &cfg.snapshot)?;
    if let Some(parent) = cfg.snapshot.parent() {
        if parent.exists() {
            let served = cfg.dist.join("graph.json");
            if let Err(e) = fs::copy(&cfg.snapshot, &served) {
                return Err(format!("同步快照到 {} 失败: {e}", served.display()));
            }
        }
    }
    Ok(format!("节点 {} · 陈述 {} · 待审 {}", s.nodes, s.statements, s.ai_inferred))
}

fn json_escape(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for c in s.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out
}

fn respond(stream: &mut TcpStream, status: u16, reason: &str, ctype: &str, body: &[u8]) {
    let head = format!(
        "HTTP/1.1 {} {}\r\nContent-Type: {}\r\nContent-Length: {}\r\nCache-Control: no-store\r\nAccess-Control-Allow-Origin: *\r\nAccess-Control-Allow-Headers: Content-Type\r\nAccess-Control-Allow-Methods: GET,POST,OPTIONS\r\nConnection: close\r\n\r\n",
        status, reason, ctype, body.len()
    );
    let _ = stream.write_all(head.as_bytes());
    let _ = stream.write_all(body);
    let _ = stream.flush();
}

fn respond_text(stream: &mut TcpStream, status: u16, reason: &str, s: &str) {
    respond(stream, status, reason, "text/plain; charset=utf-8", s.as_bytes())
}
fn respond_json(stream: &mut TcpStream, status: u16, reason: &str, s: &str) {
    respond(stream, status, reason, "application/json; charset=utf-8", s.as_bytes())
}

fn mime_of(path: &Path) -> &'static str {
    match path.extension().and_then(|e| e.to_str()).unwrap_or("") {
        "html" => "text/html; charset=utf-8",
        "js" => "application/javascript; charset=utf-8",
        "css" => "text/css; charset=utf-8",
        "json" => "application/json; charset=utf-8",
        "svg" => "image/svg+xml",
        "ico" => "image/x-icon",
        "woff2" => "font/woff2",
        _ => "application/octet-stream",
    }
}

/// 极简：只从 { "title": "..." } 里取 title。为它引一个 JSON 解析器不值当，
/// 但**只在最外层找**——值里出现 `}` 也会被正确跳过（因为只匹配第一个闭合引号对）。
fn extract_title(body: &str) -> Option<String> {
    let key = body.find("\"title\"")?;
    let rest = &body[key + 7..];
    let a = rest.find('"')?;
    let b = rest[a + 1..].find('"')? + a + 1;
    Some(rest[a + 1..b].to_string())
}

/// 对话三个接口的请求体有嵌套结构（history 是对象数组），extract_title 那种
/// 字符串查找不够用——这里直接上 json_mini（本来就是零依赖自己人）。
fn field_str(j: &JsonValue, key: &str) -> Option<String> {
    j.get(key).and_then(|v| v.as_str()).map(|s| s.to_string())
}

/// 结构变更提案只走白名单字段——模型塞进来的其它东西一律丢掉，不往下传。
/// 字段名与 /api/rename、/api/edge 的请求体对齐，前端拿到就能原样转发。
fn action_to_json(j: &JsonValue) -> Option<String> {
    let op = j.get("op")?.as_str()?;
    if !["rename", "add_edge", "remove_edge", "edit_edge"].contains(&op) {
        return None; // 不认识的 op 当没提案，不吓学生
    }
    let mut out = format!(r#"{{"op":"{}""#, json_escape(op));
    for k in ["title", "new_title", "to", "type", "note", "note_id"] {
        if let Some(v) = j.get(k).and_then(|v| v.as_str()) {
            out.push_str(&format!(r#","{}":"{}""#, k, json_escape(v)));
        }
    }
    out.push('}');
    Some(out)
}

/// 从教练回复里剥出 ```condense {...}``` 结构变更提案块。
/// 返回 (给学生看的纯文本回复, 提案 JSON)。解析不出来就当整个回复是纯文本——
/// AI 起草不算数，但也不能因为格式没对上就把对话弄丢。
fn split_action(reply: &str) -> (String, Option<String>) {
    let marker = "```condense";
    let Some(start) = reply.find(marker) else {
        return (reply.trim().to_string(), None);
    };
    let body = start + marker.len();
    let Some(rel) = reply[body..].find("```") else {
        return (reply.trim().to_string(), None); // 没闭合 = 没提案
    };
    let end = body + rel;
    let action = parse_json(reply[body..end].trim()).ok().and_then(|j| action_to_json(&j));
    let Some(action) = action else {
        return (reply.trim().to_string(), None);
    };
    let text = format!("{}{}", reply[..start].trim_end(), reply[end + 3..].trim())
        .trim()
        .to_string();
    (text, Some(action))
}

/// history: [{"role":"user","content":"…"}, …] → [(role, content)]。
/// 脏条目（缺 role/content）跳过而不是报错——前端多带一条空消息不该让整轮对话失败。
fn parse_history(j: &JsonValue) -> Vec<(String, String)> {
    j.get("history")
        .and_then(|h| h.as_arr())
        .map(|arr| {
            arr.iter()
                .filter_map(|m| {
                    let role = m.get("role").and_then(|v| v.as_str())?;
                    let content = m.get("content").and_then(|v| v.as_str())?;
                    Some((role.to_string(), content.to_string()))
                })
                .collect()
        })
        .unwrap_or_default()
}

/// 按 title 找节点文件并读出来（走 title_to_filename，含 / 的标题也能找到）。
fn load_node(cfg: &ServeConfig, title: &str) -> Result<CondenseNode, String> {
    let p = cfg.nodes.join(format!("{}.md", title_to_filename(title)));
    if !p.exists() {
        return Err(format!("找不到节点「{title}」（{}）", p.display()));
    }
    let md = fs::read_to_string(&p).map_err(|e| format!("读 {} 失败: {e}", p.display()))?;
    read_node(&md).map_err(|e| e.0)
}

fn handle(mut stream: TcpStream, cfg: &Arc<ServeConfig>) {
    let mut reader = BufReader::new(stream.try_clone().unwrap());

    let mut line = String::new();
    if reader.read_line(&mut line).is_err() {
        return;
    }
    let parts: Vec<&str> = line.split_whitespace().collect();
    if parts.len() < 2 {
        return;
    }
    let method = parts[0].to_uppercase();
    let target = parts[1].to_string();

    // 请求头
    let mut content_len = 0usize;
    loop {
        let mut h = String::new();
        match reader.read_line(&mut h) {
            Ok(0) => break,
            Ok(_) => {}
            Err(_) => return,
        }
        if h == "\r\n" || h == "\n" {
            break;
        }
        if let Some(v) = h.to_lowercase().strip_prefix("content-length:") {
            content_len = v.trim().parse().unwrap_or(0);
        }
    }
    let mut body = vec![0u8; content_len];
    if content_len > 0 && reader.read_exact(&mut body).is_err() {
        return;
    }
    let body = String::from_utf8_lossy(&body).to_string();

    if method == "OPTIONS" {
        respond_text(&mut stream, 204, "No Content", "");
        return;
    }

    let path = target.split('?').next().unwrap_or("/");

    match (method.as_str(), path) {
        ("GET", "/api/health") => {
            respond_json(&mut stream, 200, "OK", r#"{"ok":true}"#);
        }
        ("POST", "/api/approve") => {
            let title = match extract_title(&body) {
                Some(t) => t,
                None => {
                    respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"请求体缺 title"}"#);
                    return;
                }
            };
            let res = match approve_node(&cfg.nodes, &title) {
                Ok(outcome) => {
                    // 改完 md 就刷新快照，前端拿到的是新状态，不用重启服务
                    let snap = refresh_snapshot(cfg);
                    match (&outcome, snap) {
                        (ApproveOutcome::Approved { edges }, Ok(_)) => format!(
                            r#"{{"ok":true,"outcome":"approved","edges":{},"title":"{}"}}"#,
                            edges, json_escape(&title)
                        ),
                        (ApproveOutcome::AlreadyFormal, _) => format!(
                            r#"{{"ok":true,"outcome":"already_formal","edges":0,"title":"{}"}}"#,
                            json_escape(&title)
                        ),
                        (ApproveOutcome::AlreadyYours, _) => format!(
                            r#"{{"ok":true,"outcome":"already_yours","edges":0,"title":"{}"}}"#,
                            json_escape(&title)
                        ),
                        (ApproveOutcome::Approved { .. }, Err(e)) => format!(
                            r#"{{"ok":false,"error":"已认可，但刷新快照失败: {}"}}"#,
                            json_escape(&e)
                        ),
                    }
                }
                Err(e) => format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e.0)),
            };
            let (code, reason) = if res.contains(r#""ok":true"#) {
                (200, "OK")
            } else {
                (400, "Bad Request")
            };
            respond_json(&mut stream, code, reason, &res);
        }
        ("POST", "/api/chat") | ("POST", "/api/organize") => {
            let organize = path == "/api/organize";
            let j = match parse_json(&body) {
                Ok(j) => j,
                Err(e) => {
                    respond_json(
                        &mut stream,
                        400,
                        "Bad Request",
                        &format!(r#"{{"ok":false,"error":"请求体不是合法 JSON: {}"}}"#, json_escape(&e.to_string())),
                    );
                    return;
                }
            };
            let title = match field_str(&j, "title") {
                Some(t) => t,
                None => {
                    respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"缺 title"}"#);
                    return;
                }
            };
            // 没配 key 就说清楚是服务端没配——不是用户的错，也不是节点的问题
            let Some(key) = cfg.api_key.clone() else {
                respond_json(
                    &mut stream,
                    400,
                    "Bad Request",
                    r#"{"ok":false,"error":"服务端未配置 PACKY_API_KEY（启动时注入），对话不可用；浏览与认可不受影响"}"#,
                );
                return;
            };
            let node = match load_node(cfg, &title) {
                Ok(n) => n,
                Err(e) => {
                    respond_json(&mut stream, 400, "Bad Request", &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e)));
                    return;
                }
            };
            // target：P1-2b「用我的话说」带的焦点（某条陈述的脚注 id），可选
            let target = field_str(&j, "target");
            let ctx = dialogue::build_context(&node, target.as_deref());
            let result = if organize {
                let words = field_str(&j, "words").unwrap_or_default();
                if words.trim().is_empty() {
                    Err("words 不能为空（还没说话呢）".to_string())
                } else {
                    dialogue::organize(&key, DEFAULT_MODEL, &ctx, &words)
                }
            } else {
                let message = field_str(&j, "message").unwrap_or_default();
                if message.trim().is_empty() {
                    Err("message 不能为空".to_string())
                } else {
                    let history = parse_history(&j);
                    dialogue::chat(&key, DEFAULT_MODEL, &ctx, &history, &message)
                }
            };
            match result {
                Ok(text) => {
                    if organize {
                        respond_json(
                            &mut stream,
                            200,
                            "OK",
                            &format!(r#"{{"ok":true,"draft":"{}"}}"#, json_escape(&text)),
                        );
                    } else {
                        // 教练可能顺带给了结构变更提案（P1-5 AI 代理路径）——
                        // 剥出来单独给前端，前端显示成「AI 提议」卡片等你确认
                        let (reply, action) = split_action(&text);
                        let extra = match action {
                            Some(a) => format!(r#","action":{a}"#),
                            None => String::new(),
                        };
                        respond_json(
                            &mut stream,
                            200,
                            "OK",
                            &format!(r#"{{"ok":true,"reply":"{}"{}}}"#, json_escape(&reply), extra),
                        );
                    }
                }
                Err(e) => respond_json(
                    &mut stream,
                    502,
                    "Bad Gateway",
                    &format!(r#"{{"ok":false,"error":"模型调用失败: {}"}}"#, json_escape(&e)),
                ),
            }
        }
        ("POST", "/api/speak") => {
            let j = match parse_json(&body) {
                Ok(j) => j,
                Err(e) => {
                    respond_json(
                        &mut stream,
                        400,
                        "Bad Request",
                        &format!(r#"{{"ok":false,"error":"请求体不是合法 JSON: {}"}}"#, json_escape(&e.to_string())),
                    );
                    return;
                }
            };
            let (Some(title), Some(text)) = (field_str(&j, "title"), field_str(&j, "text")) else {
                respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"缺 title 或 text"}"#);
                return;
            };
            match speak(&cfg.nodes, &title, &text, &cfg.user) {
                Ok(out) => {
                    // 与 approve 同一条：改完 md 就刷新快照，前端拿到的是新状态
                    let snap = refresh_snapshot(cfg);
                    match snap {
                        Ok(_) => respond_json(
                            &mut stream,
                            200,
                            "OK",
                            &format!(
                                r#"{{"ok":true,"footnote_id":"{}","statements":{},"status":"你的"}}"#,
                                json_escape(&out.footnote_id),
                                out.statements
                            ),
                        ),
                        Err(e) => respond_json(
                            &mut stream,
                            500,
                            "Internal Server Error",
                            &format!(r#"{{"ok":false,"error":"已入正文，但刷新快照失败: {}"}}"#, json_escape(&e)),
                        ),
                    }
                }
                Err(e) => respond_json(
                    &mut stream,
                    400,
                    "Bad Request",
                    &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e.0)),
                ),
            }
        }
        ("POST", "/api/replace") => {
            // P1-2b：确认替换——某条陈述换成用户自己的话，旧段连旧引文进历史
            // （决策 #6）。与 speak 同门：写盘走后端，前端只发请求 + 刷新快照。
            let j = match parse_json(&body) {
                Ok(j) => j,
                Err(e) => {
                    respond_json(
                        &mut stream,
                        400,
                        "Bad Request",
                        &format!(r#"{{"ok":false,"error":"请求体不是合法 JSON: {}"}}"#, json_escape(&e.to_string())),
                    );
                    return;
                }
            };
            let (Some(title), Some(footnote_id), Some(text)) = (
                field_str(&j, "title"),
                field_str(&j, "footnote_id"),
                field_str(&j, "text"),
            ) else {
                respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"缺 title、footnote_id 或 text"}"#);
                return;
            };
            match replace(&cfg.nodes, &title, &footnote_id, &text, &cfg.user) {
                Ok(out) => {
                    // 与 approve/speak 同一条：改完 md 就刷新快照
                    let snap = refresh_snapshot(cfg);
                    match snap {
                        Ok(_) => {
                            let (outcome, old_kind) = match &out {
                                ReplaceOutcome::Replaced { old_kind } => {
                                    ("replaced", old_kind.as_str())
                                }
                                ReplaceOutcome::AlreadyYours => ("already_yours", ""),
                            };
                            respond_json(
                                &mut stream,
                                200,
                                "OK",
                                &format!(
                                    r#"{{"ok":true,"outcome":"{}","old_kind":"{}","footnote_id":"{}","status":"你的"}}"#,
                                    outcome,
                                    old_kind,
                                    json_escape(&footnote_id)
                                ),
                            )
                        }
                        Err(e) => respond_json(
                            &mut stream,
                            500,
                            "Internal Server Error",
                            &format!(r#"{{"ok":false,"error":"已替换，但刷新快照失败: {}"}}"#, json_escape(&e)),
                        ),
                    }
                }
                Err(e) => respond_json(
                    &mut stream,
                    400,
                    "Bad Request",
                    &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e.0)),
                ),
            }
        }
        // ── P1-5 结构写回：改名 / 边增删改（写盘 + 刷新快照，与 approve/speak 同一条纪律）──
        ("POST", "/api/rename") => {
            let j = match parse_json(&body) {
                Ok(j) => j,
                Err(e) => {
                    respond_json(
                        &mut stream,
                        400,
                        "Bad Request",
                        &format!(r#"{{"ok":false,"error":"请求体不是合法 JSON: {}"}}"#, json_escape(&e.to_string())),
                    );
                    return;
                }
            };
            let (Some(title), Some(new_title)) = (field_str(&j, "title"), field_str(&j, "new_title")) else {
                respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"缺 title 或 new_title"}"#);
                return;
            };
            match rename(&cfg.nodes, &title, &new_title, &cfg.user) {
                Ok(out) => match refresh_snapshot(cfg) {
                    // edges_updated 回给前端：让 UI 能说清「这次改名连带改了几条边」
                    Ok(_) => respond_json(
                        &mut stream,
                        200,
                        "OK",
                        &format!(
                            r#"{{"ok":true,"title":"{}","edges_updated":{}}}"#,
                            json_escape(&new_title),
                            out.edges_updated
                        ),
                    ),
                    Err(e) => respond_json(
                        &mut stream,
                        500,
                        "Internal Server Error",
                        &format!(r#"{{"ok":false,"error":"已改名，但刷新快照失败: {}"}}"#, json_escape(&e)),
                    ),
                },
                Err(e) => respond_json(
                    &mut stream,
                    400,
                    "Bad Request",
                    &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e.0)),
                ),
            }
        }
        ("POST", "/api/edge") => {
            let j = match parse_json(&body) {
                Ok(j) => j,
                Err(e) => {
                    respond_json(
                        &mut stream,
                        400,
                        "Bad Request",
                        &format!(r#"{{"ok":false,"error":"请求体不是合法 JSON: {}"}}"#, json_escape(&e.to_string())),
                    );
                    return;
                }
            };
            let (Some(action), Some(title)) = (field_str(&j, "action"), field_str(&j, "title")) else {
                respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"缺 action 或 title"}"#);
                return;
            };
            let res: Result<String, NodeFileError> = match action.as_str() {
                "add" => {
                    let (Some(to), Some(ty), Some(note)) =
                        (field_str(&j, "to"), field_str(&j, "type"), field_str(&j, "note"))
                    else {
                        respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"add 缺 to / type / note"}"#);
                        return;
                    };
                    add_edge(&cfg.nodes, &title, &to, &ty, &note, &cfg.user).map(|o| match o {
                        EdgeOutcome::Added { note_id } => format!(r#""note_id":"{}""#, json_escape(&note_id)),
                        _ => String::new(),
                    })
                }
                "remove" => {
                    // note_id（UI 直接编辑）或 to（AI 提案 / 用户的说法：指向谁的那条边）
                    let note_id = match field_str(&j, "note_id") {
                        Some(id) => id,
                        None => match field_str(&j, "to") {
                            Some(to) => match find_edge_note_id(
                                &cfg.nodes,
                                &title,
                                &to,
                                field_str(&j, "type").as_deref(),
                            ) {
                                Ok(id) => id,
                                Err(e) => {
                                    respond_json(&mut stream, 400, "Bad Request",
                                        &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e.0)));
                                    return;
                                }
                            },
                            None => {
                                respond_json(&mut stream, 400, "Bad Request",
                                    r#"{"ok":false,"error":"remove 缺 note_id 或 to"}"#);
                                return;
                            }
                        },
                    };
                    remove_edge(&cfg.nodes, &title, &note_id, &cfg.user).map(|_| String::new())
                }
                "edit" => {
                    let Some(note_id) = (match field_str(&j, "note_id") {
                        Some(id) => Some(id),
                        None => match field_str(&j, "to") {
                            Some(to) => match find_edge_note_id(
                                &cfg.nodes,
                                &title,
                                &to,
                                None,
                            ) {
                                Ok(id) => Some(id),
                                Err(e) => {
                                    respond_json(&mut stream, 400, "Bad Request",
                                        &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e.0)));
                                    return;
                                }
                            },
                            None => None,
                        },
                    }) else {
                        respond_json(&mut stream, 400, "Bad Request",
                            r#"{"ok":false,"error":"edit 缺 note_id 或 to"}"#);
                        return;
                    };
                    let ty = field_str(&j, "type");
                    let note = field_str(&j, "note");
                    if ty.is_none() && note.is_none() {
                        respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"edit 至少要有 type 或 note 之一"}"#);
                        return;
                    }
                    edit_edge(&cfg.nodes, &title, &note_id, ty.as_deref(), note.as_deref(), &cfg.user)
                        .map(|_| String::new())
                }
                other => {
                    respond_json(
                        &mut stream,
                        400,
                        "Bad Request",
                        &format!(r#"{{"ok":false,"error":"未知 action: {}（可用 add / remove / edit）"}}"#, json_escape(other)),
                    );
                    return;
                }
            };
            match res {
                Ok(extra) => match refresh_snapshot(cfg) {
                    Ok(_) => respond_json(
                        &mut stream,
                        200,
                        "OK",
                        &format!(
                            r#"{{"ok":true,"action":"{}","title":"{}"{}}}"#,
                            json_escape(&action),
                            json_escape(&title),
                            if extra.is_empty() { String::new() } else { format!(",{extra}") }
                        ),
                    ),
                    Err(e) => respond_json(
                        &mut stream,
                        500,
                        "Internal Server Error",
                        &format!(r#"{{"ok":false,"error":"已改，但刷新快照失败: {}"}}"#, json_escape(&e)),
                    ),
                },
                Err(e) => respond_json(
                    &mut stream,
                    400,
                    "Bad Request",
                    &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e.0)),
                ),
            }
        }
        ("POST", "/api/review") => {
            // P1-4 复习（D9）：四档评分 → 调度表推进 srs → 只动 frontmatter 的 srs 行。
            // 队列不加 GET——graph.json 带 status+srs，前端自己算。复习不调 LLM，毫秒级。
            let j = match parse_json(&body) {
                Ok(j) => j,
                Err(e) => {
                    respond_json(
                        &mut stream,
                        400,
                        "Bad Request",
                        &format!(r#"{{"ok":false,"error":"请求体不是合法 JSON: {}"}}"#, json_escape(&e.to_string())),
                    );
                    return;
                }
            };
            let (Some(title), Some(rating)) = (field_str(&j, "title"), field_str(&j, "rating")) else {
                respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"缺 title 或 rating"}"#);
                return;
            };
            let r = match Rating::parse(&rating) {
                Some(r) => r,
                None => {
                    respond_json(
                        &mut stream,
                        400,
                        "Bad Request",
                        r#"{"ok":false,"error":"rating 只认 forgot|hard|good|easy"}"#,
                    );
                    return;
                }
            };
            match review(&cfg.nodes, &title, r) {
                Ok(out) => {
                    if let Err(e) = refresh_snapshot(&cfg) {
                        eprintln!("[serve] 快照刷新失败: {}", e);
                    }
                    let due = match &out.srs.due {
                        Some(d) => format!(r#""{}""#, json_escape(d)),
                        None => "null".into(),
                    };
                    respond_json(
                        &mut stream,
                        200,
                        "OK",
                        &format!(
                            r#"{{"ok":true,"rating":"{}","status":"{}","srs":{{"due":{},"interval":{},"ease":{},"reps":{}}}}}"#,
                            rating, json_escape(&out.status), due,
                            out.srs.interval, out.srs.ease, out.srs.reps
                        ),
                    );
                }
                Err(e) => respond_json(
                    &mut stream,
                    400,
                    "Bad Request",
                    &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e.0)),
                ),
            }
        }
        (m, p) if m == "GET" => {
            // 静态文件：拒绝 .. 路径穿越
            if p.contains("..") {
                respond_text(&mut stream, 403, "Forbidden", "bad path");
                return;
            }
            let rel = p.trim_start_matches('/');
            let mut file = cfg.dist.join(rel);
            if rel.is_empty() || !file.exists() || file.is_dir() {
                file = cfg.dist.join("index.html");
            }
            match fs::read(&file) {
                Ok(bytes) => respond(&mut stream, 200, "OK", mime_of(&file), &bytes),
                Err(_) => respond_text(&mut stream, 404, "Not Found", "404"),
            }
        }
        _ => respond_text(&mut stream, 405, "Method Not Allowed", "405"),
    }
}

/// 阻塞运行。host 传 0.0.0.0 即对局域网开放（域名 server.qql2.top 就是这么用的）。
pub fn serve(host: &str, port: u16, cfg: ServeConfig) -> Result<(), String> {
    match refresh_snapshot(&cfg) {
        Ok(s) => println!("[serve] 快照已刷新: {s}"),
        Err(e) => eprintln!("[serve] 启动前刷新快照失败（继续启动）: {e}"),
    }
    let addr = format!("{host}:{port}");
    let listener = TcpListener::bind(&addr).map_err(|e| format!("绑定 {addr} 失败: {e}"))?;
    let cfg = Arc::new(cfg);
    println!("[serve] Condense 已启动: http://{addr}  （dist={}）", cfg.dist.display());
    println!("[serve] 接口: GET /api/health · POST /api/approve · POST /api/chat · POST /api/organize · POST /api/speak · POST /api/replace · POST /api/review · POST /api/rename · POST /api/edge");
    if cfg.api_key.is_none() {
        println!("[serve] ⚠️ 未配置 PACKY_API_KEY——对话接口不可用（浏览/认可正常）");
    }
    for stream in listener.incoming() {
        match stream {
            Ok(s) => {
                let cfg = Arc::clone(&cfg);
                std::thread::spawn(move || handle(s, &cfg));
            }
            Err(e) => eprintln!("[serve] 接受连接失败: {e}"),
        }
    }
    Ok(())
}
