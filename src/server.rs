/**
 * server —— 最小 HTTP 服务（手写，零依赖）
 *
 * 为什么手写：crates.io 在这台机器上拉不动（static.crates.io 不可达），而引一个
 * HTTP 框架只为两个接口不划算。项目里 yaml_mini / json_mini 本来就是同一套路子。
 * 只做三件事：
 *   1. 静态托管 web-ui/dist（vite 的产物，前端不用重新构建就能用）
 *   2. POST /api/approve —— 认可，改 md 文件（走 writeback），随后刷新快照
 *   3. GET  /api/health
 *
 * 刻意不做：鉴权、并发控制、HTTPS。这是局域网内自用的单人工具——需要登录的
 * 那天，说明它已经不是单人工具了，那时再整体重做。
 */

use std::fs;
use std::io::{BufRead, BufReader, Read, Write};
use std::net::{TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::sync::Arc;

use crate::extract::run_export;
use crate::writeback::{approve_node, ApproveOutcome};

pub struct ServeConfig {
    pub dist: PathBuf,     // 静态站点根目录（web-ui/dist）
    pub nodes: PathBuf,    // 节点目录（data/nodes）
    pub raw: PathBuf,      // 原材料目录（data/raw）
    pub snapshot: PathBuf, // 快照 graph.json 写到哪（dist/graph.json）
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
    println!("[serve] 接口: GET /api/health · POST /api/approve {{\"title\":\"…\"}}");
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
