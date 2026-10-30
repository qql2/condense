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
 *   7. GET  /api/health
 *   8. 数据自助管理（P2-3，D11）：GET /api/data/list · POST /api/data/import ·
 *      POST /api/data/clear（归档式清空）· POST /api/extract/run · GET /api/extract/status
 *
 * 刻意不做：鉴权、并发控制、HTTPS。这是局域网内自用的单人工具——需要登录的
 * 那天，说明它已经不是单人工具了，那时再整体重做。
 */

use std::fs;
use std::io::{BufRead, BufReader, Read, Write};
use std::net::{TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::sync::Arc;

use condense::data_mgmt::{archive_data, import_files, remove_raw, summarize};
use condense::compare;
use condense::edge_types;
use condense::dialogue;
use condense::repos::{lock_recover, ExtractProgressState, JobOutcome, Repo, RepoRegistry};
use condense::extract::{now_shanghai, run_export, run_extract, ExtractProgress, DEFAULT_MODEL};
use condense::goals::{self, GoalLog};
use condense::json_mini::{parse_json, JsonValue};
use condense::node_file::{read_node, title_to_filename, CondenseNode};
use condense::node_file::NodeFileError;
use condense::fsutil::atomic_write;
use condense::writeback::{
    absorb, add_edge, approve_node, edit_edge, find_edge_note_id, remove_edge, rename, replace,
    review, review_item, speak, snooze, snooze_item, AbsorbOutcome, ApproveOutcome, EdgeOutcome,
    Rating, ReplaceOutcome, ReviewItem, create_node, delete_node, delete_stmt, move_stmt,
    split_stmt, add_stmt_reflow,
};

pub struct ServeConfig {
    pub dist: PathBuf,           // 静态站点根目录（web-ui/dist）
    pub repos: RepoRegistry,     // 多仓库注册表（D14）：nodes/raw/cache/archive/snapshot 都从当前仓库解析
    pub api_key: Option<String>, // PACKY_API_KEY；没有只是对话/提取不可用，浏览/认可不受影响
    pub user: String,            // 口述落款是谁（CONDENSE_USER → git config → me）
}

/// 重建当前仓库快照（`nodes/*.md` → 仓库自己的 `graph.json`）。
///
/// v0.9.40 起**只写仓库这一份**。以前还要复制到 `dist/graph.json`（服务读的那份）和
/// `web-ui/public/graph.json`（vite 构建的数据源）——同一份数据三个副本，任何一份没同步
/// 就是「测试数据串进真实快照」那类事故（v0.9.37 踩过一次，v0.9.39 又踩了一次，
/// 而且刷副本的唯一入口是写操作，害得一次 approve 把候选真的认成了正式）。
/// 现在 `/graph.json` 直接读仓库快照，"副本"这个概念整个消失。
///
/// 写完立刻记指纹：下次 `snapshot_stale()` 才知道这份快照对应磁盘的哪个状态。
/// 写完数据之后刷快照。
///
/// 失败**不翻脸**：数据本身已经落盘（原子写保证了），回 500 会让人以为没存上，
/// 于是再点一次——那才是真出错。但必须留日志：否则前端拿到旧快照、
/// 用户以为改动丢了，而日志里一点线索都没有，只能靠猜。
fn snapshot_after_write(repo: &Repo) {
    if let Err(e) = refresh_snapshot(repo) {
        eprintln!("[serve] 数据已写入，但刷新快照失败（前端会暂时看到旧数据）: {e}");
    }
}

fn refresh_snapshot(repo: &Repo) -> Result<String, String> {
    // 串行化：并发请求各写一遍 graph.json 会写出半截文件。
    let _guard = lock_recover(&repo.rebuild);
    refresh_snapshot_locked(repo)
}

/// 已经持有 `repo.rebuild` 的内部版本（写操作路径直接用，省一次加锁）。
fn refresh_snapshot_locked(repo: &Repo) -> Result<String, String> {
    if let Some(parent) = repo.snapshot.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("建 {} 失败: {e}", parent.display()))?;
    }
    let r = run_export(&repo.nodes, &repo.raw, &repo.snapshot);
    // **成败都记指纹**：记的是「我尝试过磁盘的这个状态」，不是「这个状态是好的」。
    // 只记成功的话，一个解析不了的 md 会让每个请求都重跑一遍全量解析（0.4s），
    // 而且永远不收敛——日志里刷满同一条错误，用户还以为服务卡了。
    // 修好文件后 mtime 会变，照样能触发重建。
    repo.mark_nodes_scanned();
    let s = r?;
    Ok(format!("节点 {} · 陈述 {} · 待审 {}", s.nodes, s.statements, s.ai_inferred))
}

/// 读快照之前先问一句「磁盘变了吗」（v0.9.40）。
///
/// 外部编辑器改 md、`git pull` 拉下别人的改动、rsync 进来——都不经过本程序，
/// 以前**只能重启服务**才看得到。现在「谁要读快照，谁负责先确认它没过期」：
/// 扫一遍 `nodes/` 的 stat 是几毫秒，全量解析重建是 0.4 秒，用前者决定要不要做后者，
/// 怎么算都值。
///
/// 重建失败**不阻塞读**：日志记一条，返回旧快照。白屏比"显示上一次的数据"糟得多——
/// 后者用户还能判断「怎么没变」，前者只能重启。
fn ensure_snapshot(repo: &Repo) -> bool {
    if !repo.snapshot_stale() {
        return false;
    }
    let _guard = lock_recover(&repo.rebuild);
    // 双检：等锁期间可能已经有别的线程重建完了，别白跑第二遍（0.4 秒呢）。
    if !repo.snapshot_stale() {
        return false;
    }
    match refresh_snapshot_locked(repo) {
        Ok(s) => {
            eprintln!("[serve] 检测到 nodes/ 有变化，已重建快照（仓库 {}）: {s}", repo.name);
            true
        }
        Err(e) => {
            eprintln!("[serve] 重建快照失败（继续用旧快照）: {e}");
            false
        }
    }
}

/// 把提取任务挂到后台线程（D11-3/D14）。任务归仓库所有：切走仓库，任务继续写它自己的目录。
fn start_extract(cfg: &Arc<ServeConfig>, repo: &Arc<Repo>) -> Result<(), String> {
    let key = {
        let mut job = lock_recover(&repo.job);
        if job.running {
            return Err("提取已在进行中".into());
        }
        let key = cfg
            .api_key
            .clone()
            .filter(|k| !k.is_empty())
            .ok_or_else(|| "未配置 PACKY_API_KEY（启动 serve 的环境变量，不落盘）——提取要调模型".to_string())?;
        job.running = true;
        job.started_at = Some(now_shanghai());
        *lock_recover(&repo.progress) = None; // 新任务从零计进度
        key
    };

    let repo2 = Arc::clone(repo);
    let user = cfg.user.clone();
    std::thread::spawn(move || {
        let t0 = std::time::Instant::now();
        let started_at = now_shanghai(); // D20 比对口径：脚注 at ≥ 它 = 本次新摄入
        eprintln!(
            "[serve] 后台提取开始（仓库 {}）: raw={} nodes={} cache={}",
            repo2.name,
            repo2.raw.display(),
            repo2.nodes.display(),
            repo2.cache.display()
        );
        let prog_repo = Arc::clone(&repo2);
        let on_progress = move |p: ExtractProgress| {
            let mut g = lock_recover(&prog_repo.progress);
            let slot = g.get_or_insert_with(|| ExtractProgressState {
                total: p.total,
                done: 0,
                events: Vec::new(),
            });
            slot.done = p.done;
            slot.events.push(p);
        };
        // 网络抖动是已知常态（P2-1 首跑同样栽过）：网络类错误自动重试，
        // 断点缓存保证重试只补没跑完的，不重复花钱；非网络错误不重试，立即报。
        let mut outcome = None;
        for attempt in 1..=4 {
            match run_extract(
                &repo2.raw,
                &repo2.nodes,
                &repo2.cache,
                &key,
                DEFAULT_MODEL,
                false,
                Some(&on_progress),
            ) {
                Ok(r) => {
                    outcome = Some(JobOutcome {
                        ok: true,
                        finished_at: now_shanghai(),
                        seconds: t0.elapsed().as_secs_f64(),
                        files: r.files,
                        skipped: r.skipped,
                        nodes_written: r.nodes_written,
                        statements: r.statements,
                        ai_inferred: r.ai_inferred,
                        failed: r.failed.iter().map(|(n, e)| format!("{n}：{e}")).collect(),
                        citation_errors: r.citation_errors,
                        error: None,
                    });
                    break;
                }
                Err(e) => {
                    let transient = e.to_lowercase().contains("network error")
                        || e.to_lowercase().contains("timed out");
                    if !transient || attempt == 4 {
                        outcome = Some(JobOutcome {
                            ok: false,
                            finished_at: now_shanghai(),
                            seconds: t0.elapsed().as_secs_f64(),
                            files: 0,
                            skipped: 0,
                            nodes_written: 0,
                            statements: 0,
                            ai_inferred: 0,
                            failed: vec![],
                            citation_errors: vec![],
                            error: Some(format!("{e}（第 {attempt} 次尝试）")),
                        });
                        break;
                    }
                    eprintln!(
                        "[serve] 提取第 {attempt}/4 次尝试网络失败，15s 后自动续跑（断点缓存，不重复花钱）: {e}"
                    );
                    std::thread::sleep(std::time::Duration::from_secs(15));
                }
            }
        }
        let outcome = outcome.unwrap_or_else(|| JobOutcome {
            ok: false,
            finished_at: now_shanghai(),
            seconds: t0.elapsed().as_secs_f64(),
            files: 0,
            skipped: 0,
            nodes_written: 0,
            statements: 0,
            ai_inferred: 0,
            failed: vec![],
            citation_errors: vec![],
            error: Some("内部错误：重试循环未产生结果".into()),
        });
        if let Err(e) = refresh_snapshot(&repo2) {
            eprintln!("[serve] 提取后刷新快照失败: {e}");
        }
        eprintln!(
            "[serve] 后台提取结束（仓库 {}）: ok={} 用时 {:.1}s",
            repo2.name, outcome.ok, outcome.seconds
        );
        // 先收尾任务状态，再跑附加流程。
        // 原因：D20 比对报告还要调 LLM，卡住/失败会让 UI 一直显示「运行中」、
        // 并且挡住下一次提取（start 会报「已在进行中」）——提取本身此时已经完成。
        let ok = outcome.ok;
        {
            let mut job = lock_recover(&repo2.job);
            job.running = false;
            job.last = Some(outcome);
        }
        // D20 比对报告：提取成功后自动跑（新陈述 = 脚注 at ≥ 提取开始时间）。
        // 失败只记日志，不影响提取结果；无 key 不会进到这里（提取线程前置挡了）。
        if ok {
            let proposals_path = repo2.nodes.parent().map(|p| p.join("proposals.json"));
            if let Some(pp) = proposals_path {
                match compare::run_compare(&repo2.nodes, &started_at, &key, DEFAULT_MODEL, &user, &pp) {
                    Ok((n, total)) => eprintln!(
                        "[serve] 比对报告（仓库 {}）: 新陈述 {n} 条，提案共 {total} 条 → {:?}",
                        repo2.name, pp
                    ),
                    Err(e) => eprintln!("[serve] 比对报告失败（不影响提取）: {e}"),
                }
            }
        }
        // D21a 边类型提名：词表外的 type 进质检台待批（幂等，无新类型零动作）
        {
            let base = repo2.nodes.parent();
            let vp = base.map(|p| p.join("edge_types.json"));
            let pp = base.map(|p| p.join("proposals.json"));
            if let (Some(vp), Some(pp)) = (vp, pp) {
                match edge_types::scan_and_nominate(&repo2.nodes, &vp, &pp) {
                    Ok(n) if n > 0 => eprintln!("[serve] 边类型提名（仓库 {}）: {n} 个词表外类型待批", repo2.name),
                    Ok(_) => {}
                    Err(e) => eprintln!("[serve] 边类型扫描失败（不影响提取）: {e}"),
                }
            }
        }
    });
    Ok(())
}

/// 提取任务状态的 JSON（{"running":…,"started_at":…,"progress":…,"last":…}），list 与 status 共用。
fn extract_state_json(repo: &Repo) -> String {
    let job = lock_recover(&repo.job);
    let started = match &job.started_at {
        Some(s) => format!(r#""{}""#, json_escape(s)),
        None => "null".into(),
    };
    let prog = match lock_recover(&repo.progress).as_ref() {
        Some(p) => format!(
            r#"{{"total":{},"done":{},"events":[{}]}}"#,
            p.total,
            p.done,
            p.events
                .iter()
                .map(|e| {
                    format!(
                        r#"{{"file":"{}","secs":{:.1},"cached":{},"nodes":{},"statements":{}}}"#,
                        json_escape(&e.file),
                        e.secs,
                        e.cached,
                        e.nodes,
                        e.statements
                    )
                })
                .collect::<Vec<_>>()
                .join(",")
        ),
        None => "null".into(),
    };
    let last = match &job.last {
        Some(l) => {
            let errs = l
                .citation_errors
                .iter()
                .map(|e| format!(r#""{}""#, json_escape(e)))
                .collect::<Vec<_>>()
                .join(",");
            let err = match &l.error {
                Some(e) => format!(r#""{}""#, json_escape(e)),
                None => "null".into(),
            };
            let fails = l
                .failed
                .iter()
                .map(|e| format!(r#""{}""#, json_escape(e)))
                .collect::<Vec<_>>()
                .join(",");
            format!(
                r#"{{"ok":{},"finished_at":"{}","seconds":{:.1},"files":{},"skipped":{},"nodes_written":{},"statements":{},"ai_inferred":{},"citation_errors":[{}],"failed":[{}],"error":{}}}"#,
                l.ok,
                json_escape(&l.finished_at),
                l.seconds,
                l.files,
                l.skipped,
                l.nodes_written,
                l.statements,
                l.ai_inferred,
                errs,
                fails,
                err
            )
        }
        None => "null".into(),
    };
    format!(
        r#"{{"running":{},"started_at":{},"progress":{},"last":{}}}"#,
        job.running, started, prog, last
    )
}

/// `Option<String>` → JSON 字符串或 null。冲突里 null 表示「那一侧删掉了」。
fn opt_json(v: &Option<String>) -> String {
    match v {
        Some(x) => format!("\"{}\"", json_escape(x)),
        None => "null".into(),
    }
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
    // 记下这次写出的状态：ReqLog 的 Drop 靠它把状态码落进日志。
    // 用 thread_local 而不是给 respond 加参数——respond 被上百处调用，改签名会炸一片。
    LAST_STATUS.with(|c| c.set(status));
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

/// 解 JSON 字符串里的转义：`"` `\` `/` `\b\f\n\r\t` 与 `\uXXXX`（含代理对）。
///
/// 为什么需要（2026-10-26）：`{"title":"\u4e2d\u6587"}` 是**合法** JSON，Python 的
/// `json.dumps` 默认就这么发（ensure_ascii=True）。原来不解转义，title 会带着字面量
/// `\u4e2d\u6587` 去找文件，于是任何非浏览器客户端认可中文节点都必然报
/// 「找不到节点文件（title=…\u4e2d…）」——而且报错本身就是这堆反斜杠，看着像乱码，
/// 完全联想不到「转义没解」。浏览器 `JSON.stringify` 发原字符，所以只有脚本踩坑。
fn unescape_json(s: &str) -> String {
    fn hex4(it: &mut std::str::Chars) -> Option<u32> {
        let mut v = 0u32;
        for _ in 0..4 {
            let d = it.next()?.to_digit(16)?;
            v = v * 16 + d;
        }
        Some(v)
    }
    let mut out = String::with_capacity(s.len());
    let mut it = s.chars();
    while let Some(c) = it.next() {
        if c != '\\' {
            out.push(c);
            continue;
        }
        match it.next() {
            Some('u') => {
                let hi = match hex4(&mut it) {
                    Some(v) => v,
                    None => {
                        out.push('\u{fffd}');
                        continue;
                    }
                };
                // 代理对：\uD83D\uDE00 = 😀。单个代理不是合法 char，必须配对。
                if (0xD800..0xDC00).contains(&hi) {
                    let mut p = it.clone();
                    let mut low = None;
                    if p.next() == Some('\\') && p.next() == Some('u') {
                        if let Some(v) = hex4(&mut p) {
                            if (0xDC00..0xE000).contains(&v) {
                                low = Some(v);
                                it = p; // 只有配对成功才吃掉后半段
                            }
                        }
                    }
                    match low {
                        Some(l) => {
                            let ch = 0x10000 + ((hi - 0xD800) << 10) + (l - 0xDC00);
                            out.push(char::from_u32(ch).unwrap_or('\u{fffd}'));
                        }
                        None => out.push('\u{fffd}'),
                    }
                } else {
                    out.push(char::from_u32(hi).unwrap_or('\u{fffd}'));
                }
            }
            Some('"') => out.push('"'),
            Some('\\') => out.push('\\'),
            Some('/') => out.push('/'),
            Some('b') => out.push('\u{8}'),
            Some('f') => out.push('\u{c}'),
            Some('n') => out.push('\n'),
            Some('r') => out.push('\r'),
            Some('t') => out.push('\t'),
            // 非法转义原样保留：宁可让它「找不到文件」时看得见原文，也别悄悄吞掉
            Some(other) => {
                out.push('\\');
                out.push(other);
            }
            None => out.push('\\'),
        }
    }
    out
}

/// 极简：只从 { "title": "..." } 里取 title。为它引一个 JSON 解析器不值当，
/// 但**只在最外层找**（值里出现 `}` 无所谓：字符串按引号划界），且必须
/// **跳过转义引号**——`"a\"b"` 里那个 `\"` 不是结尾，按 `find('"')` 会截成 `a\`。
fn extract_title(body: &str) -> Option<String> {
    let key = body.find("\"title\"")?;
    let rest = body[key + 7..].trim_start();
    let rest = rest.strip_prefix(':')?.trim_start();
    let rest = rest.strip_prefix('"')?;
    let mut raw = String::new();
    let mut it = rest.chars();
    while let Some(c) = it.next() {
        match c {
            '\\' => {
                raw.push('\\');
                if let Some(n) = it.next() {
                    raw.push(n);
                }
            }
            '"' => return Some(unescape_json(&raw)),
            c => raw.push(c),
        }
    }
    None
}

/// 对话三个接口的请求体有嵌套结构（history 是对象数组），extract_title 那种
/// 字符串查找不够用——这里直接上 json_mini（本来就是零依赖自己人）。
fn field_str(j: &JsonValue, key: &str) -> Option<String> {
    j.get(key).and_then(|v| v.as_str()).map(|s| s.to_string())
}

/// 可选字符串数组字段（v0.9.37 /api/speak 的 absorbs）：缺省/非数组/空 → 空 Vec。
/// 坏条目不报错——去重清单是「建议」，里面掺一条坏的不该让整句口述失败。
fn field_str_arr(j: &JsonValue, key: &str) -> Vec<String> {
    j.get(key)
        .and_then(|v| v.as_arr())
        .map(|a| {
            a.iter()
                .filter_map(|v| v.as_str())
                .map(|s| s.trim().to_string())
                .filter(|s| !s.is_empty())
                .collect()
        })
        .unwrap_or_default()
}

/// D20 融合历史（qql2 2026-10-20 拍板）：解析可选 merged_from 数组
/// [{node, footnote_id}]——/api/replace 与 /api/edge(edit) 共用。
/// Err(说明) = 格式坏（400 用）；Ok(None) = 没带（普通替换/改边）。
fn parse_merged_from(j: &JsonValue) -> Result<Option<Vec<condense::writeback::MergeRef>>, String> {
    match j.get("merged_from") {
        None | Some(JsonValue::Null) => Ok(None),
        Some(JsonValue::Arr(arr)) => {
            let mut refs = Vec::new();
            for item in arr {
                let (Some(node), Some(fid)) = (field_str(item, "node"), field_str(item, "footnote_id")) else {
                    return Err("merged_from 数组项缺 node 或 footnote_id".into());
                };
                refs.push(condense::writeback::MergeRef { node, footnote_id: fid, text: None });
            }
            Ok(Some(refs))
        }
        Some(_) => Err("merged_from 必须是数组 [{node, footnote_id}]".into()),
    }
}

/// 结构变更提案只走白名单字段——模型塞进来的其它东西一律丢掉，不往下传。
/// 字段名与 /api/rename、/api/edge 的请求体对齐，前端拿到就能原样转发。
fn action_to_json(j: &JsonValue) -> Option<String> {
    let op = j.get("op")?.as_str()?;
    if !["rename", "add_edge", "remove_edge", "edit_edge", "delete_stmt", "create_node",
        "move_stmt", "split_stmt", "delete_node", "add_stmt",
    ].contains(&op)
    {
        return None; // 不认识的 op 当没提案，不吓学生
    }
    let mut out = format!(r#"{{"op":"{}""#, json_escape(op));
    for k in ["title", "new_title", "to", "type", "note", "note_id", "footnote_id", "text"] {
        if let Some(v) = j.get(k).and_then(|v| v.as_str()) {
            out.push_str(&format!(r#","{}":"{}""#, k, json_escape(v)));
        }
    }
    out.push('}');
    Some(out)
}

/// 从教练回复里剥出**所有** ```condense {...}``` 结构变更提案块。
/// 返回 (给学生看的纯文本回复, 提案 JSON 列表)。处理矛盾这类活儿常要连着
/// 挪陈述+改边注——模型一次给多个块，全都收下按顺序确认（qql2 2026-10-21：
/// AI 先动、人验收，一个动作一个块地挤牙膏没人受得了）。
/// 解析不出来的块跳过不报错——AI 起草不算数，但也不能因为格式没对上就把对话弄丢。
fn split_actions(reply: &str) -> (String, Vec<String>) {
    let mut actions = Vec::new();
    let mut rest = reply;
    let mut head = String::new();
    while let Some(start) = rest.find("```condense") {
        head.push_str(&rest[..start]);
        let body = start + "```condense".len();
        let Some(rel) = rest[body..].find("```") else {
            head.push_str(&rest[start..]); // 没闭合 = 这块不是提案，原文还给学生
            rest = "";
            break;
        };
        let end = body + rel;
        if let Some(j) = parse_json(rest[body..end].trim()).ok().and_then(|j| action_to_json(&j)) {
            actions.push(j);
        } else {
            head.push_str(&rest[start..end + 3]); // 格式没对上：原样还给学生看
        }
        rest = &rest[end + 3..];
    }
    head.push_str(rest);
    let text = head.trim().to_string();
    (text.clone(), actions)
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
/// 收集指向 title 的入边 (源节点, 类型, 说明)。
/// 矛盾/引用这类关系是双向语义：学生站在目标节点喊「处理矛盾」时，
/// AI 的上下文里也得有那条边——不然只有源节点端会响应（qql2 2026-10-21）
fn incoming_edges(cfg: &ServeConfig, title: &str) -> Vec<(String, String, String)> {
    let repo = cfg.repos.current();
    let mut out = Vec::new();
    let Ok(entries) = fs::read_dir(&repo.nodes) else {
        return out;
    };
    for ent in entries.flatten() {
        let p = ent.path();
        if p.extension().map_or(true, |x| x != "md") {
            continue;
        }
        let Ok(raw) = fs::read_to_string(&p) else { continue };
        let Ok(n) = read_node(&raw) else { continue };
        if n.title == title {
            continue;
        }
        for e in &n.edges {
            if e.to == title {
                out.push((n.title.clone(), e.r#type.clone(), e.note_text.clone()));
            }
        }
    }
    out
}

/// D27b 目标提案（AI 调 goal 工具时记下，学生确认后才走 /api/goal/adjust 落盘）
#[derive(Clone)]
struct GoalProp {
    op: &'static str, // add | remove
    title: String,
    weight: i64, // add 用；remove 忽略
}

/// D27e 对话会话存档：费曼教练每轮对话落盘（sessions/<id>.json），
/// 支持查找/搜索/恢复——学习过程本身是记忆系统的一部分，不该随刷新蒸发
fn sessions_dir(repo: &Repo) -> PathBuf {
    repo.nodes
        .parent()
        .map(|p| p.join("sessions"))
        .unwrap_or_else(|| PathBuf::from("sessions"))
}

/// 会话 id 白名单校验：只允许字母数字（防路径穿越）
fn safe_sid(id: &str) -> bool {
    !id.is_empty() && id.len() <= 32 && id.chars().all(|c| c.is_ascii_alphanumeric())
}

/// 保存一个对话会话（全量覆盖写——前端每次把完整历史带上，天然幂等）
fn save_chat_session(repo: &Repo, id: &str, node: &str, msgs: &[String]) -> Result<(), String> {
    if !safe_sid(id) {
        return Err(format!("非法会话 id: {id}"));
    }
    let dir = sessions_dir(repo);
    fs::create_dir_all(&dir).map_err(|e| format!("建会话目录: {e}"))?;
    let created = if fs::exists(dir.join(format!("{id}.json"))).unwrap_or(false) {
        // 已存在：保留 created
        fs::read_to_string(dir.join(format!("{id}.json")))
            .ok()
            .and_then(|s| condense::json_mini::parse_json(&s).ok())
            .and_then(|j| j.get("created").and_then(|v| v.as_str()).map(String::from))
            .unwrap_or_else(now_shanghai)
    } else {
        now_shanghai()
    };
    let updated = now_shanghai();
    let mut out = String::from(r#"{"id":"#);
    out.push_str(&format!(r#""{}","node":"{}","created":"{}","updated":"{}","msgs":["#,
        json_escape(id), json_escape(node), created, updated));
    // msgs 由调用方序列化好传入——这里直接拼（元素已是合法 JSON 字符串）
    for (i, m) in msgs.iter().enumerate() {
        if i > 0 { out.push(','); }
        out.push_str(m);
    }
    out.push_str(r#"]}"#);
    // 写盘自校验（同 goals 的教训：手拼 JSON 必须先 parse 再落盘）
    condense::json_mini::parse_json(&out).map_err(|e| format!("会话序列化非法，拒绝写盘: {e}"))?;
    atomic_write(dir.join(format!("{id}.json")), out).map_err(|e| format!("写会话: {e}"))
}

/// 待确认提案的旁挂文件：sessions/pending/<会话id>.jsonl（一行一条提议）
///
/// 为什么不塞进 sessions/<id>.json（2026-10-25）：
/// 1. `json_mini` 只有解析、没有序列化。要从已有会话里删掉一个字段，就得手改 JSON
///    文本——改坏了整段对话就没了。
/// 2. 一轮对话可能同时给出「结构提案」和「目标提案」，用户确认其中一类时，
///    另一类必须留着。塞进一个 JSON 数组里就得重写整个 JSON；一行一条的话，
///    「按类型清掉」只是过滤几行文本，剩下的行原样保留，不用序列化。
/// 3. `list_chat_sessions` 遍历 sessions/*.json 当会话解析；本文件在子目录且不是 .json，
///    会被它的 extension() 判断自然跳过，不用额外加过滤。
fn pending_dir(repo: &Repo) -> PathBuf {
    sessions_dir(repo).join("pending")
}

fn pending_file(repo: &Repo, id: &str) -> PathBuf {
    pending_dir(repo).join(format!("{id}.jsonl"))
}

/// 写待确认提案（整文件覆盖）。两类都为空时**什么都不做**——
/// 用户没确认也没拒绝，只是又问了一句别的，那张卡片就该继续等着，不能顺手替他丢掉。
fn save_chat_pending(repo: &Repo, id: &str, actions: &[String], goals: &[String]) -> Result<(), String> {
    if !safe_sid(id) {
        return Err(format!("非法会话 id: {id}"));
    }
    if actions.is_empty() && goals.is_empty() {
        return Ok(());
    }
    let dir = pending_dir(repo);
    fs::create_dir_all(&dir).map_err(|e| format!("建待确认目录: {e}"))?;
    let mut out = String::new();
    for a in actions {
        out.push_str("actions ");
        out.push_str(a);
        out.push('\n');
    }
    for g in goals {
        out.push_str("goals ");
        out.push_str(g);
        out.push('\n');
    }
    // 落盘前逐行校验：手拼 JSON 必须先 parse（同 save_chat_session 的教训）
    for line in out.lines() {
        let body = line.split_once(' ').map(|(_, b)| b).unwrap_or("");
        condense::json_mini::parse_json(body).map_err(|e| format!("待确认提案序列化非法，拒绝写盘: {e}"))?;
    }
    atomic_write(pending_file(repo, id), out).map_err(|e| format!("写待确认提案: {e}"))
}

/// 读待确认提案，拼成 `{"actions":[..],"goal_proposals":[..]}`；没有文件就返回 None。
/// 每条原样嵌回（不重新序列化），所以哪怕以后提案里多了字段也不会被这里吃掉。
fn load_chat_pending(repo: &Repo, id: &str) -> Option<String> {
    if !safe_sid(id) {
        return None;
    }
    let raw = fs::read_to_string(pending_file(repo, id)).ok()?;
    let mut actions: Vec<&str> = Vec::new();
    let mut goals: Vec<&str> = Vec::new();
    for line in raw.lines() {
        let Some((kind, body)) = line.split_once(' ') else { continue };
        if condense::json_mini::parse_json(body).is_err() {
            continue; // 坏行跳过，不要让一条脏数据把整张卡片搞没
        }
        match kind {
            "actions" => actions.push(body),
            "goals" => goals.push(body),
            _ => {}
        }
    }
    if actions.is_empty() && goals.is_empty() {
        return None;
    }
    Some(format!(
        r#"{{"actions":[{}],"goal_proposals":[{}]}}"#,
        actions.join(","),
        goals.join(",")
    ))
}

/// 清待确认提案。`kind` 为 None → 全清；为 Some("actions"|"goals") → 只清那一类，
/// 另一类保持不动（同时有两个卡片时，确认一个不该把另一个也清掉）。
fn clear_chat_pending(repo: &Repo, id: &str, kind: Option<&str>) -> Result<(), String> {
    if !safe_sid(id) {
        return Err(format!("非法会话 id: {id}"));
    }
    let p = pending_file(repo, id);
    if !fs::exists(&p).unwrap_or(false) {
        return Ok(());
    }
    let Some(kind) = kind else {
        return fs::remove_file(&p).map_err(|e| format!("清待确认提案: {e}"));
    };
    let keep_prefix = if kind == "actions" { "goals " } else { "actions " };
    let raw = fs::read_to_string(&p).map_err(|e| format!("读待确认提案: {e}"))?;
    let kept: Vec<&str> = raw.lines().filter(|l| l.starts_with(keep_prefix)).collect();
    if kept.is_empty() {
        return fs::remove_file(&p).map_err(|e| format!("清待确认提案: {e}"));
    }
    atomic_write(&p, kept.join("\n") + "\n").map_err(|e| format!("写待确认提案: {e}"))
}

/// 会话列表/搜索：遍历 sessions/*.json，q 命中节点名或任一消息内容；node 参数按节点过滤
fn list_chat_sessions(repo: &Repo, q: &str, node_filter: &str, limit: usize) -> Result<Vec<String>, String> {
    let dir = sessions_dir(repo);
    let mut items: Vec<(String, condense::json_mini::JsonValue)> = Vec::new();
    if let Ok(entries) = fs::read_dir(&dir) {
        for ent in entries.flatten() {
            let p = ent.path();
            if p.extension().map_or(true, |e| e != "json") || p.file_name().map_or(true, |n| n == "index.json") {
                continue;
            }
            let Ok(raw) = fs::read_to_string(&p) else { continue };
            let Ok(j) = condense::json_mini::parse_json(&raw) else { continue };
            let node = j.get("node").and_then(|v| v.as_str()).unwrap_or("");
            if !node_filter.is_empty() && node != node_filter {
                continue;
            }
            if !q.is_empty() {
                let hit_node = node.contains(q);
                let hit_msg = j
                    .get("msgs")
                    .and_then(|v| v.as_arr())
                    .map(|arr| arr.iter().any(|m| m.get("content").and_then(|c| c.as_str()).map_or(false, |c| c.contains(q))))
                    .unwrap_or(false);
                if !hit_node && !hit_msg {
                    continue;
                }
            }
            let updated = j.get("updated").and_then(|v| v.as_str()).unwrap_or("").to_string();
            items.push((updated, j));
        }
    }
    items.sort_by(|a, b| b.0.cmp(&a.0));
    Ok(items
        .into_iter()
        .take(limit)
        .map(|(_, j)| {
            let empty: Vec<condense::json_mini::JsonValue> = Vec::new();
            let msgs = j.get("msgs").and_then(|v| v.as_arr()).unwrap_or(&empty);
            let first_user = msgs
                .iter()
                .find(|m| m.get("role").and_then(|r| r.as_str()) == Some("user"))
                .and_then(|m| m.get("content").and_then(|c| c.as_str()))
                .unwrap_or("")
                .chars()
                .take(60)
                .collect::<String>();
            let mut hit = String::new();
            if !q.is_empty() {
                for m in msgs.iter() {
                    if let Some(c) = m.get("content").and_then(|c| c.as_str()) {
                        if let Some(pos) = c.find(q) {
                            let start = c.char_indices().nth(pos.saturating_sub(10)).map(|(i, _)| i).unwrap_or(0);
                            hit = c[start..].chars().take(50).collect();
                            break;
                        }
                    }
                }
            }
            let mut o = String::new();
            o.push_str(&format!(
                r#"{{"id":"{}","node":"{}","updated":"{}","count":{},"preview":"{}","hit":"{}"}}"#,
                json_escape(j.get("id").and_then(|v| v.as_str()).unwrap_or("")),
                json_escape(j.get("node").and_then(|v| v.as_str()).unwrap_or("")),
                json_escape(j.get("updated").and_then(|v| v.as_str()).unwrap_or("")),
                msgs.len(),
                json_escape(&first_user),
                json_escape(&hit),
            ));
            o
        })
        .collect())
}

/// goal_remove_node——**不落盘**，记进 prop_store 等学生确认，AI 先动、人验收不变）
fn agent_exec<'a>(
    cfg: &'a ServeConfig,
    prop_store: &'a std::sync::Mutex<Vec<GoalProp>>,
) -> impl Fn(&str, &condense::json_mini::JsonValue) -> Result<String, String> + 'a {
    move |name, args| match name {
        "peek_node" => {
            let title = args
                .get("title")
                .and_then(|v| v.as_str())
                .ok_or("缺 title（要一字不差的节点标题）")?;
            let node = load_node(cfg, title)?;
            let incoming = incoming_edges(cfg, title);
            Ok(dialogue::build_context(&node, None, &incoming))
        }
        "goal_add_node" => {
            let title = args
                .get("title")
                .and_then(|v| v.as_str())
                .ok_or("缺 title（要一字不差的节点标题）")?
                .to_string();
            // 防幻觉：标题必须真实存在于图谱，否则提案会被「目标里塞了个不存在的节点」
            load_node(cfg, &title).map_err(|_| format!("图谱里没有「{title}」这个节点——用 search_nodes 核对准确标题"))?;
            let weight = args.get("weight").and_then(|v| v.as_i64()).unwrap_or(2);
            if !(1..=3).contains(&weight) {
                return Err("weight 只能是 1/2/3".into());
            }
            let repo = cfg.repos.current();
            let gf = goals::load(&repo).unwrap_or_default();
            let Some(active) = &gf.active else {
                return Err("当前没有激活的学习目标——让学生先去「数据」页建一个".into());
            };
            let level = match weight { 3 => "核心", 2 => "相关", _ => "了解" };
            let cur = gf
                .goals
                .iter()
                .find(|g| g.id == *active)
                .and_then(|g| g.nodes.iter().find(|(t, _)| t == &title))
                .map(|(_, w)| *w);
            lock_recover(&prop_store).push(GoalProp {
                op: "add",
                title: title.clone(),
                weight,
            });
            Ok(match cur {
                Some(w) => format!("已列为待确认提案：把「{title}」从档位 {w} 调到 {weight}（{level}）。学生确认后生效。"),
                None => format!("已列为待确认提案：把「{title}」加进目标（{level}）。学生确认后生效。"),
            })
        }
        "goal_remove_node" => {
            let title = args
                .get("title")
                .and_then(|v| v.as_str())
                .ok_or("缺 title（要一字不差的节点标题）")?
                .to_string();
            let repo = cfg.repos.current();
            let gf = goals::load(&repo).unwrap_or_default();
            let Some(active) = &gf.active else {
                return Err("当前没有激活的学习目标——让学生先去「数据」页建一个".into());
            };
            let in_goal = gf
                .goals
                .iter()
                .find(|g| g.id == *active)
                .map(|g| g.nodes.iter().any(|(t, _)| t == &title))
                .unwrap_or(false);
            if !in_goal {
                return Ok(format!("「{title}」本来就不在当前目标里，不用移"));
            }
            lock_recover(&prop_store).push(GoalProp {
                op: "remove",
                title,
                weight: 0,
            });
            Ok("已列为待确认提案：从目标移出该节点。学生确认后生效。".into())
        }
        "search_nodes" => {
            let q = args.get("query").and_then(|v| v.as_str()).unwrap_or("").trim();
            let repo = cfg.repos.current();
            let entries = fs::read_dir(&repo.nodes).map_err(|e| format!("读节点目录失败: {e}"))?;
            let mut lines = Vec::new();
            for ent in entries.flatten() {
                let p = ent.path();
                if p.extension().map_or(true, |x| x != "md") {
                    continue;
                }
                let Ok(raw) = fs::read_to_string(&p) else { continue };
                let Ok(n) = read_node(&raw) else { continue };
                let hit = q.is_empty()
                    || n.title.contains(q)
                    || n.statements.iter().any(|s| s.text.contains(q));
                if !hit {
                    continue;
                }
                lines.push(format!(
                    "- {}（{}，陈述 {} 条，出边 {} 条，入边 {} 条）",
                    n.title,
                    n.status,
                    n.statements.len(),
                    n.edges.len(),
                    incoming_edges(cfg, &n.title).len()
                ));
            }
            if lines.is_empty() {
                Ok(format!("没有匹配「{q}」的节点"))
            } else {
                Ok(lines.join("\n"))
            }
        }
        other => Err(format!("未知工具: {other}")),
    }
}

fn load_node(cfg: &ServeConfig, title: &str) -> Result<CondenseNode, String> {
    let repo = cfg.repos.current();
    let p = repo.nodes.join(format!("{}.md", title_to_filename(title)));
    if !p.exists() {
        return Err(format!("找不到节点「{title}」（{}）", p.display()));
    }
    let md = fs::read_to_string(&p).map_err(|e| format!("读 {} 失败: {e}", p.display()))?;
    read_node(&md).map_err(|e| e.0)
}

thread_local! {
    /// 当前连接线程最近一次写出的 HTTP 状态码（见 respond / ReqLog）
    static LAST_STATUS: std::cell::Cell<u16> = std::cell::Cell::new(0);
    /// 当前请求的附加说明（写操作至少要记「动了谁」）。
    /// 2026-10-25 的缺口：日志里只有 `POST /api/approve → 200`，不记 title，
    /// 事后只能靠文件 mtime 反推认可了哪个节点——这次（10-26）就是这么推的，
    /// 而且是先推错了一次。补在 ReqLog 上，任何写操作调 note() 都能带上现场。
    static LAST_NOTE: std::cell::RefCell<Option<String>> = const { std::cell::RefCell::new(None) };
}

/// 给「本请求的日志行」附一句说明（只保留最后一次调用）
fn note(s: impl Into<String>) {
    LAST_NOTE.with(|c| *c.borrow_mut() = Some(s.into()));
}

/// 请求计时守卫：Drop 时把「方法 路径 状态 耗时」写进可观测日志。
/// 不这么做的话每个 early return 都得手写一行日志，漏一处就丢现场。
struct ReqLog {
    start: std::time::Instant,
    method: String,
    path: String,
}

impl ReqLog {
    fn new(method: &str, path: &str) -> Self {
        LAST_STATUS.with(|c| c.set(0));
        LAST_NOTE.with(|c| *c.borrow_mut() = None);
        Self {
            start: std::time::Instant::now(),
            method: method.to_string(),
            path: path.to_string(),
        }
    }
}

impl Drop for ReqLog {
    fn drop(&mut self) {
        let status = LAST_STATUS.with(|c| c.get());
        let extra = LAST_NOTE.with(|c| c.borrow().clone()).unwrap_or_default();
        condense::obslog::http_extra(
            &self.method,
            &self.path,
            status,
            self.start.elapsed().as_millis(),
            &extra,
        );
    }
}

/// 请求体上限 8MB。真实请求最大的是「导入原材料」（贴几篇 md）和「口述」，
/// 都是 KB 级；8MB 是给意外留的余量。
const MAX_BODY: usize = 8 * 1024 * 1024;
/// 单行（请求行 / 头部）上限 16KB，头部条数上限 64。
const MAX_LINE: usize = 16 * 1024;
const MAX_HEADERS: usize = 64;
/// 三个阶段分开设超时——一个数字管全场会砍掉慢请求。
///
/// 原来是一个 IO_TIMEOUT=60s 统管读写，但 `/api/chat` 的历史实测最长 **50.5 秒**
/// （见 logs 里的 llm 行；ReAct 多轮工具调用还会叠加），60 秒离它只差 10 秒。
/// 而超时发生在「模型还在想」时，服务端其实还在正常调模型——用户看到请求失败，
/// 数据却已经改了。这种误判比不设超时更难查。
const HEADER_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(10); // 连上不发请求行
const BODY_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(60); // 8MB 上传余量
/// 响应超时给宽：慢模型跑完后写响应不该再被卡一次。
const WRITE_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(300);

/// 读一行，最多 cap 字节。
///
/// 为什么不能直接用 `read_line`：它一直读到换行符为止，没有上限。客户端发一行
/// 几个 G 的无换行数据，进程内存会被吃光——那是 OOM abort，不是 panic，
/// `obslog` 的 panic 钩子记不下来，日志里什么线索都没有。
fn read_line_capped(r: &mut impl BufRead, cap: usize) -> std::io::Result<String> {
    let mut buf = Vec::new();
    let n = (&mut *r).take(cap as u64 + 1).read_until(b'\n', &mut buf)?;
    // 读满 cap+1 还没见到换行 = 这一行超长（n==0 是干净的对端关闭）
    if n > cap {
        return Err(std::io::Error::new(
            std::io::ErrorKind::InvalidData,
            format!("请求行/头部超过 {cap} 字节"),
        ));
    }
    Ok(String::from_utf8_lossy(&buf).into_owned())
}

fn handle(mut stream: TcpStream, cfg: &Arc<ServeConfig>) {
    // 读头阶段短超时：防「连上不发数据」永久占住一个线程
    let _ = stream.set_read_timeout(Some(HEADER_TIMEOUT));
    let _ = stream.set_write_timeout(Some(WRITE_TIMEOUT));
    // 以前是 .unwrap()：fd 耗尽时 panic，这个请求线程直接崩、连接没人回
    let Ok(clone) = stream.try_clone() else {
        return;
    };
    let mut reader = BufReader::new(clone);

    let Ok(line) = read_line_capped(&mut reader, MAX_LINE) else {
        return;
    };
    let parts: Vec<&str> = line.split_whitespace().collect();
    if parts.len() < 2 {
        return;
    }
    let method = parts[0].to_uppercase();
    let target = parts[1].to_string();

    // 请求头
    let mut content_len = 0usize;
    let mut headers = 0usize;
    loop {
        // 读不到任何字节 = 对端关闭（原来的 Ok(0) 分支）
        let Ok(h) = read_line_capped(&mut reader, MAX_LINE) else {
            return;
        };
        if h.is_empty() {
            break;
        }
        // 条数也要封顶：光限行长不限条数，客户端可以无限发合法短头
        headers += 1;
        if headers > MAX_HEADERS {
            respond_text(&mut stream, 431, "Request Header Fields Too Large", "头太多");
            return;
        }
        if h == "\r\n" || h == "\n" {
            break;
        }
        if let Some(v) = h.to_lowercase().strip_prefix("content-length:") {
            content_len = v.trim().parse().unwrap_or(0);
        }
    }
    // 先看大小再分配：以前直接 `vec![0u8; content_len]`，而 content_len 来自请求头——
    // 一个 `Content-Length: 999999999999` 就能让进程在分配时 abort。
    if content_len > MAX_BODY {
        respond_text(&mut stream, 413, "Payload Too Large", "请求体太大");
        return;
    }
    // 读 body 阶段放宽（手机信号差时传 8MB 可能超过读头那个 10s）
    let _ = stream.set_read_timeout(Some(BODY_TIMEOUT));
    let mut body = vec![0u8; content_len];
    if content_len > 0 && reader.read_exact(&mut body).is_err() {
        return;
    }
    let body = String::from_utf8_lossy(&body).to_string();
    // 请求已经完整收到，进入处理阶段：**放开读超时**。
    // 这里往后是「调模型 / 扫描全库 / 生成导出」，耗时取决于机器和网络，
    // 不该被一个固定在 60 秒的读超时判死——判死的代价是「用户看到失败，其实已经成功」。
    // 挂死风险仍在两头兜着：读头 10s、写响应 300s。
    let _ = stream.set_read_timeout(None);

    if method == "OPTIONS" {
        respond_text(&mut stream, 204, "No Content", "");
        return;
    }

    let path = target.split('?').next().unwrap_or("/");
    // 可观测：从这个点起计时，函数怎么退出都会留一行日志
    let _reqlog = ReqLog::new(&method, path);
    // D27e 会话列表/搜索的查询参数（?q=&node=&id=）——中文节点名经 percent-encoding，须解码
    let qs = target.split_once('?').map(|(_, q)| q).unwrap_or("");
    let query_param = |key: &str| -> String {
        let raw = qs
            .split('&')
            .filter_map(|kv| kv.split_once('='))
            .find(|(k, _)| *k == key)
            .map(|(_, v)| v)
            .unwrap_or("");
        // 手写 percent-decode：%XX → 字节，'+' → 空格，再按 UTF-8 还原（浏览器只 encode UTF-8）
        let mut bytes = Vec::with_capacity(raw.len());
        let mut chars = raw.chars();
        while let Some(c) = chars.next() {
            match c {
                '%' => {
                    let hex: String = chars.by_ref().take(2).collect();
                    if let Ok(b) = u8::from_str_radix(&hex, 16) {
                        bytes.push(b);
                    }
                }
                '+' => bytes.push(b' '),
                c => {
                    let mut buf = [0u8; 4];
                    bytes.extend_from_slice(c.encode_utf8(&mut buf).as_bytes());
                }
            }
        }
        String::from_utf8_lossy(&bytes).into_owned()
    };

    // 当前仓库（D14）：每个请求解析一次，请求内视图一致
    let repo = cfg.repos.current();

    match (method.as_str(), path) {
        ("GET", "/api/health") => {
            respond_json(&mut stream, 200, "OK", r#"{"ok":true}"#);
        }
        // 只读重建快照（v0.9.40）：只从 nodes/*.md 重新导出，**绝不碰任何 md**。
        // 存在理由：重建索引本来是纯读操作，以前却只能挂在写操作上——
        // v0.9.39 为了把三份副本刷一致调了 /api/approve，把「XREAL 1S」真的认成了正式。
        // 前端「数据」页的按钮和外部工具都走这里。
        ("POST", "/api/reindex") => {
            let repo = cfg.repos.current();
            let started = std::time::Instant::now();
            match refresh_snapshot(&repo) {
                Ok(stats) => respond_json(
                    &mut stream,
                    200,
                    "OK",
                    &format!(
                        r#"{{"ok":true,"repo":"{}","stats":"{}","ms":{}}}"#,
                        json_escape(&repo.name),
                        json_escape(&stats),
                        started.elapsed().as_millis()
                    ),
                ),
                Err(e) => respond_json(
                    &mut stream,
                    500,
                    "Internal Server Error",
                    &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e)),
                ),
            }
        }
        ("POST", "/api/approve") => {
            let title = match extract_title(&body) {
                Some(t) => t,
                None => {
                    respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"请求体缺 title"}"#);
                    return;
                }
            };
            let res = match approve_node(&repo.nodes, &title) {
                Ok(outcome) => {
                    // 写操作要记「动了谁」：日志里只有 200 的话，事后只能靠文件 mtime 反推
                    let tag = match &outcome {
                        ApproveOutcome::Approved { edges } => format!("approved edges={edges}"),
                        ApproveOutcome::AlreadyFormal => "already_formal".to_string(),
                        ApproveOutcome::AlreadyYours => "already_yours".to_string(),
                    };
                    note(format!(r#"title="{title}" {tag}"#));
                    // 改完 md 就刷新快照，前端拿到的是新状态，不用重启服务
                    let snap = refresh_snapshot(&repo);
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
                Err(e) => {
                    note(format!(r#"title="{title}" err={}"#, e.0));
                    format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e.0))
                }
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
            let incoming = incoming_edges(cfg, &title);
            // D27b：当前激活目标注入上下文——教练要先知道目标现状才能提案调档
            let goal_ctx = {
                let gf = goals::load(&cfg.repos.current()).unwrap_or_default();
                match gf.active.as_deref().and_then(|id| gf.goals.iter().find(|g| g.id == id)) {
                    Some(g) => {
                        let mut core = Vec::new();
                        let mut rel = Vec::new();
                        let mut know = Vec::new();
                        for (t, w) in &g.nodes {
                            match w {
                                3 => core.push(t.clone()),
                                2 => rel.push(t.clone()),
                                _ => know.push(t.clone()),
                            }
                        }
                        format!(
                            "\n\n===== 学生当前激活的学习目标：{}（{}） =====\n核心：{}\n相关：{}\n了解：{}\n（学生让你调整目标时，先看现状再动手）",
                            g.title,
                            g.id,
                            if core.is_empty() { "无".into() } else { core.join("、") },
                            if rel.is_empty() { "无".into() } else { rel.join("、") },
                            if know.is_empty() { "无".into() } else { know.join("、") },
                        )
                    }
                    None => "\n\n===== 学生当前激活的学习目标 =====\n（无——学生让你调整目标时，提醒他先去「数据」页建一个）".to_string(),
                }
            };
            let ctx = dialogue::build_context(&node, target.as_deref(), &incoming) + &goal_ctx;
            let prop_store = std::sync::Mutex::new(Vec::<GoalProp>::new());
            // v0.9.37 口述去重：覆盖判定（原话 → 覆盖了哪几条已有陈述）。
            // 判定失败不当错误——去重是锦上添花，不能连累整理稿。
            let mut covers: Vec<dialogue::Cover> = Vec::new();
            let result: Result<(String, Vec<String>), String> = if organize {
                let words = field_str(&j, "words").unwrap_or_default();
                if words.trim().is_empty() {
                    Err("words 不能为空（还没说话呢）".to_string())
                } else {
                    // 整理与判定**并行**发：整理是学生正在等的那一步，
                    // 加个去重判定不能让它慢一倍（串行 = t1 + t2，并行 = max(t1, t2)）。
                    // 两个都是纯 HTTP 调用，没有共享可变状态，thread::scope 足够。
                    let (org, cov) = std::thread::scope(|s| {
                        let h1 = s.spawn(|| dialogue::organize(&key, DEFAULT_MODEL, &ctx, &words));
                        let h2 = s.spawn(|| dialogue::covers(&key, DEFAULT_MODEL, &ctx, &words));
                        let join = |r: std::thread::Result<Result<String, String>>, whose: &str| {
                            match r {
                                Ok(v) => v,
                                Err(_) => Err(format!("{whose}线程异常退出")),
                            }
                        };
                        let cov = match h2.join() {
                            Ok(v) => v,
                            Err(_) => Err("覆盖判定线程异常退出".to_string()),
                        };
                        (join(h1.join(), "整理"), cov)
                    });
                    match cov {
                        Ok(mut c) => {
                            // 模型编的 id 一律丢掉：只认正文里真有的陈述
                            c.retain(|x| node.statements.iter().any(|s| s.footnote_id == x.footnote_id));
                            covers = c;
                        }
                        Err(e) => eprintln!("[serve] 覆盖判定失败（不影响整理）: {e}"),
                    }
                    org.map(|t| (t, Vec::new()))
                }
            } else {
                let message = field_str(&j, "message").unwrap_or_default();
                if message.trim().is_empty() {
                    Err("message 不能为空".to_string())
                } else {
                    let history = parse_history(&j);
                    // 思考程度（v0.9.38）：缺省 true = 老调用方零感知。
                    // 整理（organize）不看这个字段——整理稿要写盘进图谱，
                    // 质量优先于速度，固定深想。
                    let think = j.get("think").and_then(|v| v.as_bool()).unwrap_or(true);
                    dialogue::chat(&key, DEFAULT_MODEL, &ctx, &history, &message, &agent_exec(cfg, &prop_store), think)
                        .map(|a| (a.reply, a.tool_trace))
                }
            };
            let chat_message = if organize { String::new() } else { field_str(&j, "message").unwrap_or_default() };
            match result {
                Ok((text, tool_trace)) => {
                    if organize {
                        // covers：这段理解覆盖了哪几条已有陈述（前端渲染成勾选清单）。
                        // 空数组 = 没有覆盖 / 判定没跑成，前端此时与旧版行为完全一致。
                        let cj: Vec<String> = covers
                            .iter()
                            .map(|c| {
                                format!(
                                    r#"{{"footnote_id":"{}","why":"{}"}}"#,
                                    json_escape(&c.footnote_id),
                                    json_escape(&c.why)
                                )
                            })
                            .collect();
                        respond_json(
                            &mut stream,
                            200,
                            "OK",
                            &format!(
                                r#"{{"ok":true,"draft":"{}","covers":[{}]}}"#,
                                json_escape(&text),
                                cj.join(",")
                            ),
                        );
                    } else {
                        // 教练可能顺带给了结构变更提案（P1-5 AI 代理路径）——
                        // 剥出来单独给前端，前端显示成「AI 提议」卡片等你确认
                        let (reply, actions) = split_actions(&text);
                        let mut extra = String::new();
                        if let Some(a) = actions.first() {
                            extra.push_str(&format!(r#","action":{a}"#)); // 兼容旧字段
                        }
                        if !actions.is_empty() {
                            let arr: Vec<&str> = actions.iter().map(|s| s.as_str()).collect();
                            extra.push_str(&format!(r#","actions":[{}]"#, arr.join(",")));
                        }
                        // agent 工具轨迹透出给前端（AI 查了什么，学生看得见）
                        if !tool_trace.is_empty() {
                            let arr: Vec<String> = tool_trace
                                .iter()
                                .map(|t| format!("\"{}\"", json_escape(t)))
                                .collect();
                            extra.push_str(&format!(r#","tool_trace":[{}]"#, arr.join(",")));
                        }
                        // D27e 会话存档：本轮全量落盘（前端历史 + 本轮问答），幂等覆盖写；
                        // session_id 新会话生成、旧会话沿用——刷新/换页回来能接着聊
                        let sess_id = field_str(&j, "session_id")
                            .filter(|s| !s.is_empty())
                            .unwrap_or_else(|| format!("c{}", std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_millis()).unwrap_or(0)));
                        let mut hist = parse_history(&j);
                        hist.push(("user".into(), chat_message.clone()));
                        hist.push(("assistant".into(), reply.clone()));
                        let msgs_json: Vec<String> = hist
                            .iter()
                            .map(|(r, c)| format!(r#"{{"role":"{}","content":"{}"}}"#, json_escape(r), json_escape(c)))
                            .collect();
                        let session_saved = match save_chat_session(&cfg.repos.current(), &sess_id, &title, &msgs_json) {
                            Ok(_) => {
                                extra.push_str(&format!(r#","session_id":"{}""#, json_escape(&sess_id)));
                                true
                            }
                            Err(e) => {
                                eprintln!("[serve] 会话存档失败（不影响对话）: {e}");
                                false
                            }
                        };
                        // D27b 目标提案透出：AI 调了 goal 工具但未生效——前端渲染确认卡
                        let props = prop_store.into_inner().unwrap_or_default();
                        let mut goal_jsons: Vec<String> = Vec::new();
                        if !props.is_empty() {
                            goal_jsons = props
                                .iter()
                                .map(|p| {
                                    format!(
                                        r#"{{"op":"{}","title":"{}","weight":{}}}"#,
                                        p.op,
                                        json_escape(&p.title),
                                        p.weight
                                    )
                                })
                                .collect();
                            extra.push_str(&format!(r#","goal_proposals":[{}]"#, goal_jsons.join(",")));
                        }
                        // 待确认提案落盘（2026-10-25）：提案以前只活在这条响应和前端 state 里，
                        // 用户趁 AI 思考切到别的页面，卡片就永久消失。这里跟着会话 id 存一份，
                        // 切页/刷新/换设备回来都能原样弹出来等他确认。
                        // 只在会话本身存成功时才写——拿不到 session_id 的提案前端也没法清。
                        if session_saved {
                            if let Err(e) = save_chat_pending(&cfg.repos.current(), &sess_id, &actions, &goal_jsons) {
                                eprintln!("[serve] 待确认提案落盘失败（不影响本轮对话）: {e}");
                            }
                        }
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
            // v0.9.37 口述去重：带 absorbs = 这段理解覆盖了这几条旧陈述——
            // 新陈述进正文，它们离场，它们的历史挂到新陈述的历史树里（writeback::absorb）。
            // 不带 = 老行为（纯追加，一个陈述都不动），老调用方零感知。
            let absorbs = field_str_arr(&j, "absorbs");
            let outcome: Result<(String, usize, usize), NodeFileError> = if absorbs.is_empty() {
                speak(&repo.nodes, &title, &text, &cfg.user)
                    .map(|o| (o.footnote_id, o.statements, 0usize))
            } else {
                absorb(&repo.nodes, &title, &text, &absorbs, &cfg.user).map(|o| match o {
                    AbsorbOutcome::Absorbed { footnote_id, statements, absorbed } => {
                        (footnote_id, statements, absorbed)
                    }
                    // 幂等分支：不是新增，只是重复提交——statements 用 0 表示「没数过」
                    AbsorbOutcome::AlreadyAbsorbed => (String::new(), 0, 0),
                })
            };
            match outcome {
                Ok((fid, statements, absorbed)) => {
                    // 与 approve 同一条：改完 md 就刷新快照，前端拿到的是新状态
                    let snap = refresh_snapshot(&repo);
                    match snap {
                        Ok(_) => respond_json(
                            &mut stream,
                            200,
                            "OK",
                            &format!(
                                r#"{{"ok":true,"footnote_id":"{}","statements":{},"absorbed":{},"status":"你的"}}"#,
                                json_escape(&fid),
                                statements,
                                absorbed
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
            // D20 融合历史 A 方案（qql2 2026-10-20 拍板）：可选 merged_from
            // 数组 [{node, footnote_id}]——声明「新内容融合自哪些陈述」，built 记
            // via=merge、kind=fused、节点回候选。普通替换不带此字段，行为不变。
            let merged_from = match parse_merged_from(&j) {
                Ok(m) => m,
                Err(e) => {
                    respond_json(&mut stream, 400, "Bad Request", &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e)));
                    return;
                }
            };
            match replace(&repo.nodes, &title, &footnote_id, &text, &cfg.user, merged_from.as_deref()) {
                Ok(out) => {
                    // 与 approve/speak 同一条：改完 md 就刷新快照
                    let snap = refresh_snapshot(&repo);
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
            match rename(&repo.nodes, &title, &new_title, &cfg.user) {
                Ok(out) => match refresh_snapshot(&repo) {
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
                    add_edge(&repo.nodes, &title, &to, &ty, &note, &cfg.user).map(|o| match o {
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
                                &repo.nodes,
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
                    remove_edge(&repo.nodes, &title, &note_id, &cfg.user).map(|_| String::new())
                }
                "edit" => {
                    let Some(note_id) = (match field_str(&j, "note_id") {
                        Some(id) => Some(id),
                        None => match field_str(&j, "to") {
                            Some(to) => match find_edge_note_id(
                                &repo.nodes,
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
                    // D20 边融合：带 merged_from = 新材料细化了边说明——边回候选 + built 记 merge
                    let merged_from = match parse_merged_from(&j) {
                        Ok(m) => m,
                        Err(e) => {
                            respond_json(&mut stream, 400, "Bad Request", &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e)));
                            return;
                        }
                    };
                    edit_edge(&repo.nodes, &title, &note_id, ty.as_deref(), note.as_deref(), &cfg.user, merged_from.as_deref())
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
                Ok(extra) => match refresh_snapshot(&repo) {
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
            eprintln!("[serve] 评分请求: title={title} rating={rating}");
            // D19 细颗粒：可选 target=stmt|edge + id——打在陈述/边说明的独立 srs 上；缺省 = 节点级
            let target = field_str(&j, "target");
            let item_id = field_str(&j, "id");
            let result = match (target.as_deref(), item_id.as_deref()) {
                (None, _) | (Some("node"), _) => review(&repo.nodes, &title, r).map(|out| (out.srs, out.status)),
                (Some("stmt"), Some(id)) => review_item(
                    &repo.nodes,
                    &title,
                    &ReviewItem::Statement(id.to_string()),
                    r,
                ),
                (Some("edge"), Some(id)) => {
                    review_item(&repo.nodes, &title, &ReviewItem::Edge(id.to_string()), r)
                }
                (Some(t), _) => {
                    respond_json(
                        &mut stream,
                        400,
                        "Bad Request",
                        &format!(r#"{{"ok":false,"error":"target 只认 node|stmt|edge（收到 {}）；stmt/edge 必须带 id"}}"#,
                            json_escape(t)),
                    );
                    return;
                }
            };
            match result {
                Ok((srs, status)) => {
                    if let Err(e) = refresh_snapshot(&repo) {
                        eprintln!("[serve] 快照刷新失败: {}", e);
                    }
                    let due = match &srs.due {
                        Some(d) => format!(r#""{}""#, json_escape(d)),
                        None => "null".into(),
                    };
                    respond_json(
                        &mut stream,
                        200,
                        "OK",
                        &format!(
                            r#"{{"ok":true,"rating":"{}","status":"{}","srs":{{"due":{},"interval":{},"ease":{},"reps":{}}}}}"#,
                            rating, json_escape(&status), due,
                            srs.interval, srs.ease, srs.reps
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
        ("GET", "/api/proposals") => {
            // D20 比对报告：读当前仓库的 proposals.json（无文件 = 空提案）
            let path = repo.nodes.parent().map(|p| p.join("proposals.json"));
            let (generated_at, list) = match path {
                Some(p) => compare::read_proposals(&p),
                None => (None, Vec::new()),
            };
            let items: Vec<String> = list.iter().map(|p| p.to_json()).collect();
            let at = generated_at
                .map(|d| format!(r#""{}""#, json_escape(&d)))
                .unwrap_or_else(|| "null".into());
            respond_json(
                &mut stream,
                200,
                "OK",
                &format!(
                    r#"{{"ok":true,"generated_at":{},"proposals":[{}]}}"#,
                    at,
                    items.join(",")
                ),
            );
        }
        ("POST", "/api/proposals/merge") => {
            // D20 执行融合（qql2 2026-10-20）：质检台融合提案一键归并——
            // LLM 起草融合稿 → replace 记 merged_from（kind=fused+节点回候选）→
            // 删被并入的旧陈述（空节点连节点删，qql2 早上拍板）→ 提案消。
            let j = match parse_json(&body) {
                Ok(j) => j,
                Err(_) => {
                    respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"坏 JSON"}"#);
                    return;
                }
            };
            let Some(id) = j.get("id").and_then(|v| v.as_str()).map(String::from) else {
                respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"缺 id"}"#);
                return;
            };
            let Some(path) = repo.nodes.parent().map(|p| p.join("proposals.json")) else {
                respond_json(&mut stream, 404, "Not Found", r#"{"ok":false,"error":"无仓库目录"}"#);
                return;
            };
            let (gen_at, list) = compare::read_proposals(&path);
            let Some(prop) = list.iter().find(|p| p.id() == id).cloned() else {
                respond_json(&mut stream, 404, "Not Found", r#"{"ok":false,"error":"提案不存在或已处理"}"#);
                return;
            };
            if prop.kind != compare::ProposalKind::Merge {
                respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"只支持执行融合提案"}"#);
                return;
            }
            // 起草 + 写盘（公共编排：与比对后自动执行同一条路）
            let draft = match compare::draft_merge(
                cfg.api_key.as_deref().unwrap_or(""), DEFAULT_MODEL, &repo.nodes, &prop,
            ) {
                Ok(d) => d,
                Err(e) => {
                    respond_json(&mut stream, 502, "Bad Gateway", &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e)));
                    return;
                }
            };
            if let Err(e) = compare::apply_merge(&repo.nodes, &cfg.user, &prop, &draft) {
                respond_json(&mut stream, 500, "Internal Server Error", &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e)));
                return;
            }
            // 提案消
            let rest: Vec<_> = list.into_iter().filter(|p| p.id() != id).collect();
            if let Err(e) = compare::write_proposals(&path, &gen_at.unwrap_or_else(now_shanghai), &rest) {
                eprintln!("[serve] 融合已落盘，但提案没消掉（刷新后可能重复出现）: {e}");
            }
            snapshot_after_write(&repo);
            respond_json(&mut stream, 200, "OK", &format!(
                r#"{{"ok":true,"node":"{}","merged_text":"{}","remaining":{}}}"#,
                json_escape(&prop.new_title), json_escape(&draft), rest.len()
            ));
        }
        ("POST", "/api/proposals/dismiss") => {
            // D20：忽略一条提案（从 proposals.json 删除）。裁决转正走的是 replace/speak/edge 原有路径。
            let j = match parse_json(&body) {
                Ok(j) => j,
                Err(_) => {
                    respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"坏 JSON"}"#);
                    return;
                }
            };
            let Some(id) = j.get("id").and_then(|v| v.as_str()).map(String::from) else {
                respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"缺 id"}"#);
                return;
            };
            let Some(path) = repo.nodes.parent().map(|p| p.join("proposals.json")) else {
                respond_json(&mut stream, 404, "Not Found", r#"{"ok":false,"error":"无仓库目录"}"#);
                return;
            };
            let (gen_at, list) = compare::read_proposals(&path);
            let before = list.len();
            let rest: Vec<_> = list.into_iter().filter(|p| p.id() != id).collect();
            if rest.len() == before {
                respond_json(&mut stream, 404, "Not Found", r#"{"ok":false,"error":"提案不存在或已处理"}"#);
                return;
            }
            match compare::write_proposals(&path, &gen_at.unwrap_or_else(now_shanghai), &rest) {
                Ok(n) => respond_json(
                    &mut stream,
                    200,
                    "OK",
                    &format!(r#"{{"ok":true,"remaining":{n}}}"#),
                ),
                Err(e) => respond_json(
                    &mut stream,
                    500,
                    "Internal Server Error",
                    &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e)),
                ),
            }
        }
        ("POST", "/api/edge_types/approve") => {
            // D21a：批准一个词表外类型入表（可选补定义），并从提案里撤掉对应提名
            let j = match parse_json(&body) {
                Ok(j) => j,
                Err(_) => {
                    respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"坏 JSON"}"#);
                    return;
                }
            };
            let Some(t) = j.get("type").and_then(|v| v.as_str()).map(str::trim).filter(|x| !x.is_empty()) else {
                respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"缺 type"}"#);
                return;
            };
            let definition = j
                .get("definition")
                .and_then(|v| v.as_str())
                .map(str::to_string)
                .unwrap_or_else(|| "（批准时未补定义）".into());
            let base = repo.nodes.parent().map(|p| p.to_path_buf());
            let Some(base) = base else {
                respond_json(&mut stream, 404, "Not Found", r#"{"ok":false,"error":"无仓库目录"}"#);
                return;
            };
            let vp = base.join("edge_types.json");
            let mut vocab = edge_types::load(&vp);
            if !edge_types::is_known(&vocab, t) {
                vocab.push(edge_types::EdgeType {
                    name: t.to_string(),
                    definition,
                });
                vocab.sort_by(|a, b| a.name.cmp(&b.name));
                if let Err(e) = edge_types::save(&vp, &vocab) {
                    respond_json(&mut stream, 500, "Internal Server Error", &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e)));
                    return;
                }
            }
            // 撤提名：按 kind=type + 类型名匹配（old_title 带出现次数，不拼 id 字符串）
            let pp = base.join("proposals.json");
            let (gen_at, list) = compare::read_proposals(&pp);
            let rest: Vec<_> = list
                .into_iter()
                .filter(|p| {
                    !(matches!(p.kind, compare::ProposalKind::Type) && p.new_title == t)
                })
                .collect();
            let _ = compare::write_proposals(&pp, &gen_at.unwrap_or_else(now_shanghai), &rest);
            respond_json(
                &mut stream,
                200,
                "OK",
                &format!(r#"{{"ok":true,"vocab_size":{}}}"#, vocab.len()),
            );
        }
        ("GET", "/api/sync/conflicts") => {
            // 同步冲突副本清单。与 CLI 的 `condense merge`、手机收件箱同一套分析逻辑
            // （`sync_merge::analyze`），三处结论必须一致。
            let repo = cfg.repos.current();
            let nodes = repo.nodes.clone();
            let base_dir = nodes.parent().unwrap_or(&nodes).join(".sync");
            let names = condense::sync_merge::list_conflicts(&nodes);
            let (ok, bad) = condense::sync_merge::analyze_all(&nodes, &base_dir, &names);

            let items: Vec<String> = ok
                .iter()
                .map(|p| {
                    let cs: Vec<String> = p
                        .conflicts
                        .iter()
                        .map(|c| match c {
                            condense::merge::Conflict::Scalar { field, base, mine, theirs } => format!(
                                r#"{{"kind":"scalar","id":"{}","field":"{}","key":"{}","base":"{}","mine":"{}","theirs":"{}"}}"#,
                                json_escape(&c.id()),
                                json_escape(field),
                                json_escape(field),
                                json_escape(base),
                                json_escape(mine),
                                json_escape(theirs)
                            ),
                            condense::merge::Conflict::Item { field, key, mine, theirs } => format!(
                                r#"{{"kind":"item","id":"{}","field":"{}","key":"{}","base":null,"mine":{},"theirs":{}}}"#,
                                json_escape(&c.id()),
                                json_escape(field),
                                json_escape(key),
                                opt_json(mine),
                                opt_json(theirs)
                            ),
                        })
                        .collect();
                    let notes: Vec<String> =
                        p.notes.iter().map(|n| format!("\"{}\"", json_escape(n))).collect();
                    format!(
                        r#"{{"conflict_file":"{}","node":"{}","title":"{}","clean":{},"has_base":{},"mine_missing":{},"conflicts":[{}],"notes":[{}]}}"#,
                        json_escape(&p.conflict_name),
                        json_escape(&p.node_name),
                        json_escape(&p.title),
                        p.clean(),
                        p.has_base,
                        p.mine_missing,
                        cs.join(","),
                        notes.join(",")
                    )
                })
                .collect();
            let bad_json: Vec<String> = bad
                .iter()
                .map(|(n, e)| {
                    format!(r#"{{"conflict_file":"{}","error":"{}"}}"#, json_escape(n), json_escape(e))
                })
                .collect();

            respond_json(
                &mut stream,
                200,
                "OK",
                &format!(
                    r#"{{"ok":true,"repo":"{}","conflicts":[{}],"broken":[{}]}}"#,
                    json_escape(&repo.name),
                    items.join(","),
                    bad_json.join(",")
                ),
            );
        }
        ("POST", "/api/sync/merge") => {
            // 按裁决合并一份冲突副本。decisions: {冲突 id: 是否用对方那版}
            let j = match parse_json(&body) {
                Ok(j) => j,
                Err(e) => {
                    respond_json(
                        &mut stream,
                        400,
                        "Bad Request",
                        &format!(
                            r#"{{"ok":false,"error":"请求体不是合法 JSON: {}"}}"#,
                            json_escape(&e.to_string())
                        ),
                    );
                    return;
                }
            };
            let Some(conflict_file) = j.get("conflict_file").and_then(|v| v.as_str()) else {
                respond_json(
                    &mut stream,
                    400,
                    "Bad Request",
                    r#"{"ok":false,"error":"缺 conflict_file"}"#,
                );
                return;
            };
            let mut decisions: std::collections::BTreeMap<String, bool> =
                std::collections::BTreeMap::new();
            if let Some(JsonValue::Obj(m)) = j.get("decisions") {
                for (k, v) in m {
                    if let JsonValue::Bool(b) = v {
                        decisions.insert(k.clone(), *b);
                    }
                }
            }

            let repo = cfg.repos.current();
            let nodes = repo.nodes.clone();
            let parent = nodes.parent().unwrap_or(&nodes);
            let base_dir = parent.join(".sync");
            let backup_dir = parent.join("backup");

            match condense::sync_merge::apply(&nodes, &base_dir, &backup_dir, conflict_file, &decisions) {
                Ok(a) => {
                    // 合并会改节点内容 → 快照必须重建，否则前端看到的还是旧的
                    if let Err(e) = refresh_snapshot(&repo) {
                        eprintln!("[serve] 合并后刷新快照失败: {e}");
                    }
                    note(format!("sync_merge title=\"{}\" conflicts={}", a.node_name, a.conflicts));
                    respond_json(
                        &mut stream,
                        200,
                        "OK",
                        &format!(
                            r#"{{"ok":true,"node":"{}","conflicts":{},"archived":{}}}"#,
                            json_escape(&a.node_name),
                            a.conflicts,
                            match &a.archived {
                                Some(p) => format!("\"{}\"", json_escape(&p.to_string_lossy())),
                                None => "null".into(),
                            }
                        ),
                    );
                }
                Err(e) => respond_json(
                    &mut stream,
                    400,
                    "Bad Request",
                    &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e)),
                ),
            }
        }
        ("GET", "/api/repos") => {
            // P2-4（D14）：仓库列表 + 当前仓库；数据 tab 的仓库区一次拉全
            let items = cfg
                .repos
                .list()
                .iter()
                .map(|r| {
                    format!(
                        r#"{{"name":"{}","nodes_count":{},"raw_count":{},"extracting":{},"is_current":{}}}"#,
                        json_escape(&r.name),
                        r.nodes_count,
                        r.raw_count,
                        r.extracting,
                        r.is_current
                    )
                })
                .collect::<Vec<_>>()
                .join(",");
            respond_json(
                &mut stream,
                200,
                "OK",
                &format!(
                    r#"{{"ok":true,"legacy":{},"current":"{}","repos":[{}]}}"#,
                    cfg.repos.legacy_mode,
                    json_escape(&cfg.repos.current().name),
                    items
                ),
            );
        }
        ("POST", "/api/repos/create") => {
            let j = match parse_json(&body) {
                Ok(j) => j,
                Err(e) => {
                    respond_json(
                        &mut stream,
                        400,
                        "Bad Request",
                        &format!(
                            r#"{{"ok":false,"error":"请求体不是合法 JSON: {}"}}"#,
                            json_escape(&e.to_string())
                        ),
                    );
                    return;
                }
            };
            let Some(name) = j.get("name").and_then(|v| v.as_str()).map(String::from) else {
                respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"缺 name"}"#);
                return;
            };
            let copy_raw = j.get("copy_raw").map_or(false, |v| matches!(v, JsonValue::Bool(true)));
            let from = if copy_raw { Some(cfg.repos.current()) } else { None };
            match cfg.repos.create(&name, from.as_deref()) {
                Ok(repo) => {
                    if let Err(e) = refresh_snapshot(&repo) {
                        eprintln!("[serve] 切换后刷新快照失败: {e}");
                    }
                    respond_json(
                        &mut stream,
                        200,
                        "OK",
                        &format!(r#"{{"ok":true,"current":"{}"}}"#, json_escape(&repo.name)),
                    );
                }
                Err(e) => respond_json(
                    &mut stream,
                    400,
                    "Bad Request",
                    &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e)),
                ),
            }
        }
        ("POST", "/api/repos/switch") => {
            let j = match parse_json(&body) {
                Ok(j) => j,
                Err(e) => {
                    respond_json(
                        &mut stream,
                        400,
                        "Bad Request",
                        &format!(
                            r#"{{"ok":false,"error":"请求体不是合法 JSON: {}"}}"#,
                            json_escape(&e.to_string())
                        ),
                    );
                    return;
                }
            };
            let Some(name) = j.get("name").and_then(|v| v.as_str()) else {
                respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"缺 name"}"#);
                return;
            };
            match cfg.repos.switch(name) {
                Ok(repo) => match refresh_snapshot(&repo) {
                    Ok(s) => respond_json(
                        &mut stream,
                        200,
                        "OK",
                        &format!(
                            r#"{{"ok":true,"current":"{}","snapshot":"{}"}}"#,
                            json_escape(&repo.name),
                            json_escape(&s)
                        ),
                    ),
                    Err(e) => respond_json(
                        &mut stream,
                        200,
                        "OK",
                        &format!(
                            r#"{{"ok":true,"current":"{}","snapshot_warn":"{}"}}"#,
                            json_escape(&repo.name),
                            json_escape(&e)
                        ),
                    ),
                },
                Err(e) => respond_json(
                    &mut stream,
                    404,
                    "Not Found",
                    &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e)),
                ),
            }
        }
        ("GET", "/api/logs") => {
            // 可观测：返回当天日志尾部（前端「诊断」面板读它）。?tail=200
            let n: usize = query_param("tail").parse().unwrap_or(200);
            let text = condense::obslog::tail(n.clamp(1, 2000));
            respond_json(&mut stream, 200, "OK", &format!(r#"{{"ok":true,"log":"{}"}}"#, json_escape(&text)));
        }
        ("POST", "/api/log/client") => {
            // 前端上报：未捕获异常 / fetch 失败 —— 带上当时视图、节点、UA 才好还原现场
            match condense::json_mini::parse_json(&body) {
                Ok(j) => {
                    let g = |k: &str| j.get(k).and_then(|v| v.as_str()).unwrap_or("").to_string();
                    condense::obslog::client(&g("kind"), &g("detail"), &g("view"), &g("node"), &g("ua"), &g("ver"));
                    respond_json(&mut stream, 200, "OK", r#"{"ok":true}"#);
                }
                Err(e) => respond_json(
                    &mut stream,
                    400,
                    "Bad Request",
                    &format!(r#"{{"ok":false,"error":"上报体不是 JSON: {}"}}"#, json_escape(&e.0)),
                ),
            }
        }
        ("GET", "/api/chats") => {
            // D27e 会话列表/搜索：q=关键词（命中节点名或消息内容），node=按节点过滤
            let q = query_param("q");
            let node_filter = query_param("node");
            match list_chat_sessions(&repo, &q, &node_filter, 50) {
                Ok(items) => {
                    let body = format!(r#"{{"ok":true,"chats":[{}]}}"#, items.join(","));
                    respond_json(&mut stream, 200, "OK", &body);
                }
                Err(e) => respond_json(&mut stream, 500, "Internal Server Error", &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e))),
            }
        }
        ("GET", "/api/chat/session") => {
            // D27e 会话恢复：按 id 取全文
            let id = query_param("id");
            if !safe_sid(&id) {
                respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"非法会话 id"}"#);
                return;
            }
            let p = sessions_dir(&repo).join(format!("{id}.json"));
            match fs::read_to_string(&p).map_err(|e| format!("读会话失败: {e}")) {
                Ok(raw) => match condense::json_mini::parse_json(&raw) {
                    Ok(_) => {
                        // 待确认提案一起带回去（2026-10-25）：前端恢复这段对话时，
                        // 那张「确认这么改」的卡片也要跟着回来，否则用户切个页就白问一轮。
                        // 提案按会话 id 取，所以从历史里翻出旧对话，拿到的是它自己的提案。
                        let extra = match load_chat_pending(&repo, &id) {
                            Some(pj) => format!(r#","pending":{pj}"#),
                            None => String::new(),
                        };
                        respond_json(&mut stream, 200, "OK", &format!(r#"{{"ok":true,"session":{}{}}}"#, raw, extra))
                    }
                    Err(e) => respond_json(&mut stream, 500, "Internal Server Error", &format!(r#"{{"ok":false,"error":"会话文件损坏: {}"}}"#, json_escape(&e.0))),
                },
                Err(e) => respond_json(&mut stream, 404, "Not Found", &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e))),
            }
        }
        ("POST", "/api/chat/pending") => {
            // 清待确认提案（2026-10-25）：用户点了「确认这么改」执行完、
            // 或者点了「不改，聊别的」，都要来清一次——留着下次进面板又弹出来，像在催他。
            // kind 只清一类：一轮里可能同时有结构提案和目标提案，确认一个不能顺手清掉另一个。
            let j = match parse_json(&body) {
                Ok(j) => j,
                Err(e) => {
                    respond_json(&mut stream, 400, "Bad Request", &format!(r#"{{"ok":false,"error":"请求体不是合法 JSON: {}"}}"#, json_escape(&e.to_string())));
                    return;
                }
            };
            let Some(id) = field_str(&j, "id") else {
                respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"缺会话 id"}"#);
                return;
            };
            let kind = field_str(&j, "kind").filter(|k| k == "actions" || k == "goals");
            match clear_chat_pending(&cfg.repos.current(), &id, kind.as_deref()) {
                Ok(_) => respond_json(&mut stream, 200, "OK", r#"{"ok":true}"#),
                Err(e) => respond_json(&mut stream, 500, "Internal Server Error", &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e))),
            }
        }
        ("GET", "/api/goals") => {
            // D27 学习目标：goals.json 全量（前端状态简单：每次都整替换）
            match goals::load(&repo) {
                Ok(s) => respond_json(&mut stream, 200, "OK", &format!(r#"{{"ok":true,"goals":{}}}"#, s.to_json())),
                Err(e) => respond_json(
                    &mut stream,
                    500,
                    "Internal Server Error",
                    &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e)),
                ),
            }
        }
        ("POST", "/api/goal/draft") => {
            // D27 AI 起草：口述目标 → LLM 挑核心集。只产草稿，落盘走 /api/goal/save
            let Some(key) = cfg.api_key.clone() else {
                respond_json(&mut stream, 503, "Service Unavailable", r#"{"ok":false,"error":"服务端没配 PACKY_API_KEY，AI 起草不可用"}"#);
                return;
            };
            let j = match parse_json(&body) {
                Ok(j) => j,
                Err(e) => {
                    respond_json(&mut stream, 400, "Bad Request", &format!(r#"{{"ok":false,"error":"请求体不是合法 JSON: {}"}}"#, json_escape(&e.to_string())));
                    return;
                }
            };
            let Some(description) = field_str(&j, "description").filter(|s| !s.trim().is_empty()) else {
                respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"缺 description"}"#);
                return;
            };
            // 节点清单 digest：标题 · 连接数（出+入）——连接数给模型「这个节点多枢纽」的直觉
            match goals::node_digest(&repo).and_then(|digest| dialogue::goal_draft(&key, dialogue::default_model(), &digest, &description)) {
                Ok((title, cores)) => {
                    let arr: Vec<String> = cores.iter().map(|c| format!(r#""{}""#, json_escape(c))).collect();
                    respond_json(
                        &mut stream,
                        200,
                        "OK",
                        &format!(r#"{{"ok":true,"title":"{}","cores":[{}]}}"#, json_escape(&title), arr.join(",")),
                    );
                }
                Err(e) => respond_json(
                    &mut stream,
                    502,
                    "Bad Gateway",
                    &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e)),
                ),
            }
        }
        ("POST", "/api/goal/save") => {
            // D27 保存目标（AI 起草你认可 / 手动创建都走这里）。nodes: {节点标题: 权重}
            let j = match parse_json(&body) {
                Ok(j) => j,
                Err(e) => {
                    respond_json(&mut stream, 400, "Bad Request", &format!(r#"{{"ok":false,"error":"请求体不是合法 JSON: {}"}}"#, json_escape(&e.to_string())));
                    return;
                }
            };
            let Some(title) = field_str(&j, "title").filter(|s| !s.trim().is_empty()) else {
                respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"缺 title"}"#);
                return;
            };
            let via = field_str(&j, "via").unwrap_or_else(|| "manual".into());
            let Some(JsonValue::Obj(nodes_map)) = j.get("nodes") else {
                respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"缺 nodes（节点标题→权重表）"}"#);
                return;
            };
            let mut nodes: Vec<(String, i64)> = nodes_map
                .iter()
                .filter_map(|(t, w)| w.as_i64().map(|w| (t.clone(), w)))
                .filter(|(_, w)| (1..=3).contains(w))
                .collect();
            if nodes.is_empty() {
                respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"nodes 为空——目标里至少要有一个节点"}"#);
                return;
            }
            nodes.sort_by(|a, b| b.1.cmp(&a.1).then_with(|| a.0.cmp(&b.0)));
            let mut gf = goals::load(&repo).unwrap_or_default();
            let mut log = Vec::new();
            log.push(goals::stamp_log(if via == "draft" { "AI 起草，你认可后保存" } else { "手动创建" }));
            if let Some(note) = field_str(&j, "note") {
                if !note.is_empty() {
                    log.push(GoalLog { at: now_shanghai(), by: "你".into(), what: format!("目标备注：{note}") });
                }
            }
            let g = goals::Goal {
                id: goals::new_goal_id(),
                title,
                created: now_shanghai(),
                note: field_str(&j, "note"),
                nodes,
                log,
            };
            gf.goals.push(g);
            let new_id = gf.goals.last().unwrap().id.clone();
            gf.active = Some(new_id); // 新建即激活
            let content = gf.to_json();
            match goals::save(&repo, &gf) {
                Ok(_) => {
                    // goals 嵌在 graph.json 顶层——写完立刻刷快照，前端 reload 才拿得到
                    snapshot_after_write(&repo);
                    respond_json(&mut stream, 200, "OK", &format!(r#"{{"ok":true,"goals":{content}}}"#))
                }
                Err(e) => respond_json(&mut stream, 500, "Internal Server Error", &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e))),
            }
        }
        ("POST", "/api/goal/adjust") => {
            // D27 复习中随时调档：weight 1/2/3=设档，0=移出目标
            let j = match parse_json(&body) {
                Ok(j) => j,
                Err(e) => {
                    respond_json(&mut stream, 400, "Bad Request", &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e.to_string())));
                    return;
                }
            };
            let node_title = field_str(&j, "title").filter(|s| !s.is_empty());
            // goal_id 缺省 = 活跃目标（AI 提案场景隐含它；显式传了以传的为准）
            let goal_id = match field_str(&j, "goal_id").filter(|s| !s.is_empty()) {
                Some(id) => Some(id),
                None => goals::load(&repo).ok().and_then(|g| g.active),
            };
            let (Some(goal_id), Some(node_title)) = (goal_id, node_title) else {
                respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"缺 title，且当前没有激活的学习目标可兜底"}"#);
                return;
            };
            let weight = j.get("weight").and_then(|v| v.as_i64()).unwrap_or(0);
            let mut gf = match goals::load(&repo) {
                Ok(g) => g,
                Err(e) => {
                    respond_json(&mut stream, 500, "Internal Server Error", &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e)));
                    return;
                }
            };
            let what = match gf.find_mut(&goal_id) {
                None => {
                    respond_json(&mut stream, 404, "Not Found", &format!(r#"{{"ok":false,"error":"目标 {} 不存在"}}"#, json_escape(&goal_id)));
                    return;
                }
                Some(g) => {
                    let what = match weight {
                        0 => { g.nodes.retain(|(t, _)| t != &node_title); format!("移出「{node_title}」") }
                        w if (1..=3).contains(&w) => {
                            let label = match w { 3 => "核心", 2 => "相关", _ => "了解" };
                            match g.nodes.iter_mut().find(|(t, _)| t == &node_title) {
                                Some(entry) => entry.1 = w,
                                None => g.nodes.push((node_title.clone(), w)),
                            }
                            g.nodes.sort_by(|a, b| b.1.cmp(&a.1).then_with(|| a.0.cmp(&b.0)));
                            format!("「{node_title}」设为{label}")
                        }
                        _ => {
                            respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"weight 只能是 0/1/2/3"}"#);
                            return;
                        }
                    };
                    what
                }
            };
            if let Some(g) = gf.find_mut(&goal_id) {
                g.log.push(goals::stamp_log(&what));
            }
            let content = gf.to_json();
            match goals::save(&repo, &gf) {
                Ok(_) => {
                    // goals 嵌在 graph.json 顶层——写完立刻刷快照，前端 reload 才拿得到
                    snapshot_after_write(&repo);
                    respond_json(&mut stream, 200, "OK", &format!(r#"{{"ok":true,"what":"{}","goals":{content}}}"#, json_escape(&what)))
                }
                Err(e) => respond_json(&mut stream, 500, "Internal Server Error", &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e))),
            }
        }
        ("POST", "/api/goal/activate") => {
            // D27 激活/关闭目标模式：goal_id null = 回全库模式
            let j = match parse_json(&body) {
                Ok(j) => j,
                Err(e) => {
                    respond_json(&mut stream, 400, "Bad Request", &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e.to_string())));
                    return;
                }
            };
            let active = match j.get("goal_id") {
                Some(v) => match v {
                    JsonValue::Null => None,
                    x => x.as_str().map(String::from),
                },
                None => None,
            };
            let mut gf = goals::load(&repo).unwrap_or_default();
            gf.active = active;
            let content = gf.to_json();
            match goals::save(&repo, &gf) {
                Ok(_) => {
                    // goals 嵌在 graph.json 顶层——写完立刻刷快照，前端 reload 才拿得到
                    snapshot_after_write(&repo);
                    respond_json(&mut stream, 200, "OK", &format!(r#"{{"ok":true,"goals":{content}}}"#))
                }
                Err(e) => respond_json(&mut stream, 500, "Internal Server Error", &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e))),
            }
        }
        ("POST", "/api/goal/delete") => {
            let j = match parse_json(&body) {
                Ok(j) => j,
                Err(e) => {
                    respond_json(&mut stream, 400, "Bad Request", &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e.to_string())));
                    return;
                }
            };
            let Some(goal_id) = field_str(&j, "goal_id") else {
                respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"缺 goal_id"}"#);
                return;
            };
            let mut gf = goals::load(&repo).unwrap_or_default();
            let n_before = gf.goals.len();
            gf.goals.retain(|g| g.id != goal_id);
            if gf.goals.len() == n_before {
                respond_json(&mut stream, 404, "Not Found", &format!(r#"{{"ok":false,"error":"目标 {} 不存在"}}"#, json_escape(&goal_id)));
                return;
            }
            if gf.active.as_deref() == Some(goal_id.as_str()) {
                gf.active = None;
            }
            let content = gf.to_json();
            match goals::save(&repo, &gf) {
                Ok(_) => {
                    // goals 嵌在 graph.json 顶层——写完立刻刷快照，前端 reload 才拿得到
                    snapshot_after_write(&repo);
                    respond_json(&mut stream, 200, "OK", &format!(r#"{{"ok":true,"goals":{content}}}"#))
                }
                Err(e) => respond_json(&mut stream, 500, "Internal Server Error", &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e))),
            }
        }
        ("GET", "/api/data/list") => {
            // P2-3（D11）：数据概况 + 提取任务状态，数据管理页一次拉全
            match summarize(&repo.nodes, &repo.cache, &repo.raw, &repo.archive) {
                Ok(s) => {
                    let raw_items = s
                        .raw
                        .iter()
                        .map(|r| {
                            format!(
                                r#"{{"name":"{}","bytes":{},"extracted":{}}}"#,
                                json_escape(&r.name),
                                r.bytes,
                                r.extracted
                            )
                        })
                        .collect::<Vec<_>>()
                        .join(",");
                    let archives = s
                        .archives
                        .iter()
                        .map(|a| format!(r#""{}""#, json_escape(a)))
                        .collect::<Vec<_>>()
                        .join(",");
                    respond_json(
                        &mut stream,
                        200,
                        "OK",
                        &format!(
                            r#"{{"ok":true,"raw":[{}],"nodes_count":{},"cache_count":{},"archives":[{}],"extract":{}}}"#,
                            raw_items,
                            s.nodes_count,
                            s.cache_count,
                            archives,
                            extract_state_json(&repo)
                        ),
                    );
                }
                Err(e) => respond_json(
                    &mut stream,
                    500,
                    "Internal Server Error",
                    &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e)),
                ),
            }
        }
        ("POST", "/api/data/import") => {
            // P2-3（D11-2）：前端 FileReader 读文本，JSON 上传；文件名=材料身份，同名跳过不覆盖
            let parsed = match parse_json(&body) {
                Ok(j) => j,
                Err(e) => {
                    respond_json(
                        &mut stream,
                        400,
                        "Bad Request",
                        &format!(
                            r#"{{"ok":false,"error":"请求体不是合法 JSON: {}"}}"#,
                            json_escape(&e.to_string())
                        ),
                    );
                    return;
                }
            };
            let mut pairs: Vec<(String, String)> = Vec::new();
            if let Some(files) = parsed.get("files").and_then(|v| v.as_arr()) {
                for f in files {
                    let (Some(name), Some(content)) = (
                        f.get("name").and_then(|v| v.as_str()),
                        f.get("content").and_then(|v| v.as_str()),
                    ) else {
                        continue;
                    };
                    pairs.push((name.to_string(), content.to_string()));
                }
            }
            if pairs.is_empty() {
                respond_json(
                    &mut stream,
                    400,
                    "Bad Request",
                    r#"{"ok":false,"error":"files 里没有有效条目（每条要 name + content 文本）"}"#,
                );
                return;
            }
            let n = pairs.len();
            match import_files(&repo.raw, &pairs) {
                Ok((imported, skipped)) => {
                    let imp = imported
                        .iter()
                        .map(|x| format!(r#""{}""#, json_escape(x)))
                        .collect::<Vec<_>>()
                        .join(",");
                    let skip = skipped
                        .iter()
                        .map(|(x, r)| {
                            format!(r#"{{"name":"{}","reason":"{}"}}"#, json_escape(x), json_escape(r))
                        })
                        .collect::<Vec<_>>()
                        .join(",");
                    respond_json(
                        &mut stream,
                        200,
                        "OK",
                        &format!(
                            r#"{{"ok":true,"received":{},"imported":[{}],"skipped":[{}]}}"#,
                            n, imp, skip
                        ),
                    );
                }
                Err(e) => respond_json(
                    &mut stream,
                    500,
                    "Internal Server Error",
                    &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e)),
                ),
            }
        }
        ("POST", "/api/graph/apply") => {
            // D16 结构操作四件套（AI 提案确认后走这里）：op 与提案块一一对应，边界在 writeback 层
            let j = match parse_json(&body) {
                Ok(j) => j,
                Err(e) => {
                    respond_json(
                        &mut stream,
                        400,
                        "Bad Request",
                        &format!(
                            r#"{{"ok":false,"error":"请求体不是合法 JSON: {}"}}"#,
                            json_escape(&e.to_string())
                        ),
                    );
                    return;
                }
            };
            let Some(op) = j.get("op").and_then(|v| v.as_str()).map(String::from) else {
                respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"缺 op"}"#);
                return;
            };
            let get = |k: &str| j.get(k).and_then(|v| v.as_str()).map(String::from);
            let res: Result<String, String> = match op.as_str() {
                "create_node" => match get("title") {
                    Some(t) => create_node(&repo.nodes, &t, &cfg.user)
                        .map(|_| format!("节点「{t}」已创建（候选）"))
                        .map_err(|e| e.0),
                    None => Err("缺 title".into()),
                },
                "delete_node" => match get("title") {
                    Some(t) => delete_node(&repo.nodes, &t, &cfg.user)
                        .map(|n| format!("节点「{t}」已删，连带清理 {n} 条指向它的边"))
                        .map_err(|e| e.0),
                    None => Err("缺 title".into()),
                },
                "add_stmt" => match (get("title"), get("text")) {
                    (Some(t), Some(txt)) => add_stmt_reflow(&repo.nodes, &t, &txt, &cfg.user, "外部讨论总结")
                        .map(|fid| format!("已加为陈述 [{fid}]"))
                        .map_err(|e| e.0),
                    _ => Err("add_stmt 需要 title 和 text".into()),
                },
                "move_stmt" => match (get("title"), get("footnote_id"), get("to")) {
                    (Some(f), Some(fid), Some(to)) => move_stmt(&repo.nodes, &f, &fid, &to, &cfg.user)
                        .map(|k| format!("陈述已挪到「{to}」（{}）", k.as_str()))
                        .map_err(|e| e.0),
                    _ => Err("缺 title / footnote_id / to".into()),
                },
                "split_stmt" => match (get("title"), get("footnote_id"), get("new_title")) {
                    (Some(f), Some(fid), Some(nt)) => split_stmt(&repo.nodes, &f, &fid, &nt, &cfg.user)
                        .map(|nt| format!("已拆出独立节点「{nt}」"))
                        .map_err(|e| e.0),
                    _ => Err("缺 title / footnote_id / new_title".into()),
                },
                other => Err(format!("未知 op: {other}")),
            };
            match res {
                Ok(msg) => {
                    if let Err(e) = refresh_snapshot(&repo) {
                        eprintln!("[serve] 结构操作后刷新快照失败: {e}");
                    }
                    respond_json(
                        &mut stream,
                        200,
                        "OK",
                        &format!(
                            r#"{{"ok":true,"op":"{}","message":"{}"}}"#,
                            json_escape(&op),
                            json_escape(&msg)
                        ),
                    );
                }
                Err(e) => respond_json(
                    &mut stream,
                    400,
                    "Bad Request",
                    &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e)),
                ),
            }
        }
        ("POST", "/api/quiz/ask") | ("POST", "/api/quiz/grade") => {
            // D18 考试模式：出题 / 判卷。判卷对照全部陈述与依据；AI 只建议评分，学生自己点（确认门）。
            let grade = path == "/api/quiz/grade";
            let j = match parse_json(&body) {
                Ok(j) => j,
                Err(e) => {
                    respond_json(
                        &mut stream,
                        400,
                        "Bad Request",
                        &format!(
                            r#"{{"ok":false,"error":"请求体不是合法 JSON: {}"}}"#,
                            json_escape(&e.to_string())
                        ),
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
            let Some(key) = &cfg.api_key else {
                respond_json(
                    &mut stream,
                    400,
                    "Bad Request",
                    r#"{"ok":false,"error":"服务端未配置 PACKY_API_KEY（启动时注入），考试不可用；浏览与认可不受影响"}"#,
                );
                return;
            };
            let node = match load_node(cfg, &title) {
                Ok(n) => n,
                Err(e) => {
                    respond_json(
                        &mut stream,
                        400,
                        "Bad Request",
                        &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e)),
                    );
                    return;
                }
            };
            let ctx = dialogue::build_context(&node, None, &[]);
            eprintln!("[serve] 考试请求: {} title={title}", if grade { "判卷" } else { "出题" });
            let result: Result<String, String> = if grade {
                let question = field_str(&j, "question").unwrap_or_default();
                let answer = field_str(&j, "answer").unwrap_or_default();
                if question.trim().is_empty() {
                    Err("question 不能为空".into())
                } else if answer.trim().is_empty() {
                    Err("answer 不能为空（还没作答呢）".into())
                } else {
                    dialogue::quiz_grade(key, DEFAULT_MODEL, &ctx, &question, &answer).map(|(fb, sug)| {
                        let sug_json = match sug {
                            Some(s) => format!(r#""{}""#, json_escape(&s)),
                            None => "null".into(),
                        };
                        format!(
                            r#"{{"ok":true,"feedback":"{}","suggested":{}}}"#,
                            json_escape(&fb),
                            sug_json
                        )
                    })
                }
            } else {
                // D24 出题缓存：quiz/<title>.json。一次模型调用不便宜，题目复用到内容变化或手动换题。
                // 指纹 = 陈述数 + 全部陈述文本 hash：节点内容变了缓存自动失效，宁可重花一次调用也不出旧题。
                use std::hash::{Hash, Hasher};
                let force = j.get("force").and_then(|v| v.as_bool()).unwrap_or(false);
                let mut fp_hash = std::collections::hash_map::DefaultHasher::new();
                node.statements.len().hash(&mut fp_hash);
                for s in &node.statements {
                    s.text.hash(&mut fp_hash);
                }
                let fp = format!("{:016x}", fp_hash.finish());
                let cache = cfg
                    .repos
                    .current()
                    .snapshot
                    .parent()
                    .unwrap_or(Path::new("."))
                    .join("quiz")
                    .join(format!("{}.json", title));
                let mut hit: Option<String> = None;
                if !force {
                    if let Ok(txt) = fs::read_to_string(&cache) {
                        if let Ok(c) = parse_json(&txt) {
                            let q = c.get("question").and_then(|v| v.as_str()).unwrap_or("");
                            if !q.trim().is_empty()
                                && c.get("statements_fp").and_then(|v| v.as_str())
                                    == Some(fp.as_str())
                            {
                                hit = Some(q.to_string());
                            }
                        }
                    }
                }
                match hit {
                    Some(q) => {
                        eprintln!("[serve] 出题命中缓存: {title}");
                        Ok(format!(
                            r#"{{"ok":true,"question":"{}","cached":true}}"#,
                            json_escape(&q)
                        ))
                    }
                    None => dialogue::quiz_ask(key, DEFAULT_MODEL, &ctx).and_then(|q| {
                        // 写缓存失败不挡返回：题目照常给，只是下次还得再花一次调用
                        let _ = fs::create_dir_all(cache.parent().unwrap_or(Path::new(".")));
                        let _ = atomic_write(
                            &cache,
                            format!(
                                r#"{{"question":"{}","statements_fp":"{}","generated_at":"{}"}}"#,
                                json_escape(&q),
                                fp,
                                now_shanghai()
                            ),
                        );
                        Ok(format!(
                            r#"{{"ok":true,"question":"{}","cached":false}}"#,
                            json_escape(&q)
                        ))
                    }),
                }
            };
            match result {
                Ok(body) => respond_json(&mut stream, 200, "OK", &body),
                Err(e) => respond_json(
                    &mut stream,
                    400,
                    "Bad Request",
                    &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e)),
                ),
            }
        }
        ("POST", "/api/snooze") => {
            // D17 补充：埋卡——srs.snooze = now + SNOOZE_HOURS，不动调度，评分时自动清
            let j = match parse_json(&body) {
                Ok(j) => j,
                Err(e) => {
                    respond_json(
                        &mut stream,
                        400,
                        "Bad Request",
                        &format!(
                            r#"{{"ok":false,"error":"请求体不是合法 JSON: {}"}}"#,
                            json_escape(&e.to_string())
                        ),
                    );
                    return;
                }
            };
            let Some(title) = j.get("title").and_then(|v| v.as_str()) else {
                respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"缺 title"}"#);
                return;
            };
            eprintln!("[serve] 埋卡请求: title={title}");
            // D23：可选 target=stmt|edge + id——跳过**一条**（细颗粒度是唯一调度，跳过也按条）；
            // 不带 = 整卡埋卡（D17 行为不变）
            let target = field_str(&j, "target");
            let item_id = field_str(&j, "id");
            let outcome = match (target.as_deref(), item_id.as_deref()) {
                (None, _) | (Some("card"), _) => snooze(&repo.nodes, title),
                (Some("stmt"), Some(id)) => snooze_item(
                    &repo.nodes,
                    title,
                    &ReviewItem::Statement(id.to_string()),
                ),
                (Some("edge"), Some(id)) => {
                    snooze_item(&repo.nodes, title, &ReviewItem::Edge(id.to_string()))
                }
                (Some(t), _) => {
                    respond_json(
                        &mut stream,
                        400,
                        "Bad Request",
                        &format!(r#"{{"ok":false,"error":"target 只认 card|stmt|edge（收到 {}）；stmt/edge 必须带 id"}}"#,
                            json_escape(t)),
                    );
                    return;
                }
            };
            match outcome {
                Ok(until) => {
                    if let Err(e) = refresh_snapshot(&repo) {
                        eprintln!("[serve] 埋卡后刷新快照失败: {e}");
                    }
                    respond_json(
                        &mut stream,
                        200,
                        "OK",
                        &format!(r#"{{"ok":true,"snooze_until":"{}"}}"#, json_escape(&until)),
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
        ("POST", "/api/statement/delete") => {
            // D15：删除陈述（陈述行 + 依据脚注一起删）。via_ai=true 走 AI 提案路径——
            // 学生自己的话后端也拦（「AI 不替你删你自己的话」），手动删除不受限。
            let j = match parse_json(&body) {
                Ok(j) => j,
                Err(e) => {
                    respond_json(
                        &mut stream,
                        400,
                        "Bad Request",
                        &format!(
                            r#"{{"ok":false,"error":"请求体不是合法 JSON: {}"}}"#,
                            json_escape(&e.to_string())
                        ),
                    );
                    return;
                }
            };
            let (Some(title), Some(footnote_id)) = (
                j.get("title").and_then(|v| v.as_str()),
                j.get("footnote_id").and_then(|v| v.as_str()),
            ) else {
                respond_json(
                    &mut stream,
                    400,
                    "Bad Request",
                    r#"{"ok":false,"error":"缺 title 或 footnote_id"}"#,
                );
                return;
            };
            let via_ai = j.get("via_ai").map_or(false, |v| matches!(v, JsonValue::Bool(true)));
            match delete_stmt(&repo.nodes, title, footnote_id, &cfg.user, via_ai) {
                Ok(kind) => {
                    if let Err(e) = refresh_snapshot(&repo) {
                        eprintln!("[serve] 删陈述后刷新快照失败: {e}");
                    }
                    respond_json(
                        &mut stream,
                        200,
                        "OK",
                        &format!(
                            r#"{{"ok":true,"kind":"{}"}}"#,
                            json_escape(kind.as_str())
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
        ("POST", "/api/data/raw/remove") => {
            // P2-3 补充（qql2 2026-10-17）：移除未提取的原材料。提取进行中拒绝——跑到一半的文件列表会被掏空
            let running = lock_recover(&repo.job).running;
            if running {
                respond_json(
                    &mut stream,
                    409,
                    "Conflict",
                    r#"{"ok":false,"error":"提取正在进行，等它结束再移除原材料"}"#,
                );
                return;
            }
            let j = match parse_json(&body) {
                Ok(j) => j,
                Err(e) => {
                    respond_json(
                        &mut stream,
                        400,
                        "Bad Request",
                        &format!(
                            r#"{{"ok":false,"error":"请求体不是合法 JSON: {}"}}"#,
                            json_escape(&e.to_string())
                        ),
                    );
                    return;
                }
            };
            let Some(name) = j.get("name").and_then(|v| v.as_str()) else {
                respond_json(&mut stream, 400, "Bad Request", r#"{"ok":false,"error":"缺 name"}"#);
                return;
            };
            match remove_raw(&repo.raw, &repo.nodes, &repo.archive, name) {
                Ok(to) => respond_json(
                    &mut stream,
                    200,
                    "OK",
                    &format!(r#"{{"ok":true,"archived_to":"{}"}}"#, json_escape(&to)),
                ),
                Err(e) => respond_json(
                    &mut stream,
                    400,
                    "Bad Request",
                    &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e)),
                ),
            }
        }
        ("POST", "/api/data/clear") => {
            // P2-3（D11-1）：归档式清空。提取进行中拒绝——一边写 nodes 一边 mv 会打架
            let running = lock_recover(&repo.job).running;
            if running {
                respond_json(
                    &mut stream,
                    409,
                    "Conflict",
                    r#"{"ok":false,"error":"提取正在进行，等它结束再清空"}"#,
                );
                return;
            }
            let include_raw = parse_json(&body)
                .ok()
                .and_then(|j| j.get("include_raw").cloned())
                .map_or(false, |v| match v {
                    JsonValue::Bool(b) => b,
                    JsonValue::Num(n) => n != 0.0,
                    _ => false,
                });
            match archive_data(&repo.nodes, &repo.cache, &repo.raw, include_raw, &repo.archive,
                        &repo.nodes.parent().map(|p| p.join("proposals.json")).unwrap_or_default()) {
                Ok(path) => {
                    if let Err(e) = refresh_snapshot(&repo) {
                        eprintln!("[serve] 清空后刷新快照失败: {e}");
                    }
                    respond_json(
                        &mut stream,
                        200,
                        "OK",
                        &format!(r#"{{"ok":true,"archive_path":"{}"}}"#, json_escape(&path)),
                    );
                }
                Err(e) => respond_json(
                    &mut stream,
                    400,
                    "Bad Request",
                    &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e)),
                ),
            }
        }
        ("POST", "/api/extract/run") => {
            // P2-3（D11-3）：后台线程跑 run_extract，立即返回；进度轮询 /api/extract/status
            match start_extract(cfg, &repo) {
                Ok(()) => respond_json(&mut stream, 200, "OK", r#"{"ok":true,"running":true}"#),
                Err(e) => {
                    let running = lock_recover(&repo.job).running;
                    let (code, reason) = if running {
                        (409, "Conflict")
                    } else {
                        (400, "Bad Request")
                    };
                    respond_json(
                        &mut stream,
                        code,
                        reason,
                        &format!(r#"{{"ok":false,"error":"{}"}}"#, json_escape(&e)),
                    );
                }
            }
        }
        ("GET", "/api/extract/status") => {
            respond_json(
                &mut stream,
                200,
                "OK",
                &format!(r#"{{"ok":true,"extract":{}}}"#, extract_state_json(&repo)),
            );
        }
        (m, p) if m == "GET" => {
            // 静态文件：拒绝 .. 路径穿越
            if p.contains("..") {
                respond_text(&mut stream, 403, "Forbidden", "bad path");
                return;
            }
            let rel = p.trim_start_matches('/');
            // /api/* 不能回退到 index.html（2026-10-25 加）：接口名打错时以前会返回
            // 200 + HTML，前端 r.json() 抛 "Unexpected token '<'"，看着像网络故障，
            // 现场很难判断到底是接口挂了还是地址写错了。这里让它明确 404 JSON。
            if rel.starts_with("api/") {
                respond_json(
                    &mut stream,
                    404,
                    "Not Found",
                    &format!(
                        r#"{{"ok":false,"error":"没有这个接口：/{}"}}"#,
                        json_escape(rel)
                    ),
                );
                return;
            }
            // /graph.json 是唯一的数据入口（v0.9.40）：直接读**当前仓库**的快照，
            // 不再往 dist 里放副本。以前那份副本是「页面拿 404 就现场重建」的补丁，
            // 但它同时也是三次数据串台事故的根源（dist/public/repo 三份谁没同步就谁错）。
            //
            // 读之前先 ensure_snapshot：外部编辑器改 md、git pull、rsync 这些不经过本程序
            // 的改动，靠指纹在这里被发现，刷新页面即可生效，不用重启。
            if rel == "graph.json" {
                let repo = cfg.repos.current();
                ensure_snapshot(&repo);
                match fs::read(&repo.snapshot) {
                    Ok(bytes) => {
                        respond(&mut stream, 200, "OK", "application/json; charset=utf-8", &bytes);
                    }
                    Err(e) => respond_json(
                        &mut stream,
                        500,
                        "Internal Server Error",
                        &format!(
                            r#"{{"ok":false,"error":"读快照失败（{}）: {}"}}"#,
                            json_escape(&repo.snapshot.display().to_string()),
                            json_escape(&e.to_string())
                        ),
                    ),
                }
                return;
            }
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
    // 可观测先装钩子：之后任何线程 panic 都会落进 logs/（以前只进 stderr，进程还不死）
    condense::obslog::install_panic_hook();
    let start_repo = cfg.repos.current();
    start_repo.ensure_dirs();
    match refresh_snapshot(&start_repo) {
        Ok(s) => println!("[serve] 快照已刷新（仓库 {}）: {s}", start_repo.name),
        Err(e) => eprintln!("[serve] 启动前刷新快照失败（继续启动）: {e}"),
    }
    let addr = format!("{host}:{port}");
    let listener = TcpListener::bind(&addr).map_err(|e| format!("绑定 {addr} 失败: {e}"))?;
    let cfg = Arc::new(cfg);
    println!("[serve] Condense 已启动: http://{addr}  （dist={}）", cfg.dist.display());
    println!("[serve] 当前仓库: {}（多仓库管理在「数据」页）", cfg.repos.current().name);
    condense::obslog::line(
        "serve",
        &format!("启动 http://{addr} 仓库={} dist={}", cfg.repos.current().name, cfg.dist.display()),
    );
    println!("[serve] 接口: GET /api/health · POST /api/approve · POST /api/chat · POST /api/organize · POST /api/speak · POST /api/replace · POST /api/review · POST /api/rename · POST /api/edge · GET /api/data/list · POST /api/data/import · POST /api/data/clear · POST /api/extract/run · GET /api/extract/status · GET /api/repos · POST /api/repos/create · POST /api/repos/switch · POST /api/statement/delete · POST /api/graph/apply · POST /api/snooze · POST /api/quiz/ask · POST /api/quiz/grade · GET /api/proposals · POST /api/proposals/merge · POST /api/proposals/dismiss · GET /api/chats · GET /api/chat/session · POST /api/chat/pending · GET /api/logs · POST /api/log/client");
    if cfg.api_key.is_none() {
        println!("[serve] ⚠️ 未配置 PACKY_API_KEY——对话/提取接口不可用（浏览/认可/数据管理正常）");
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

#[cfg(test)]
mod split_actions_tests {
    use super::split_actions;

    #[test]
    fn 单块照旧剥出() {
        let (text, actions) = split_actions("结论在此。```condense\n{\"op\":\"remove_edge\",\"title\":\"A\",\"to\":\"B\"}\n```");
        assert_eq!(actions.len(), 1);
        assert!(actions[0].contains("remove_edge"));
        assert!(!text.contains("condense"), "提案块从正文剥掉: {text}");
        assert!(text.contains("结论在此。"));
    }

    #[test]
    fn 多块全收且按序() {
        // qql2 2026-10-21：挪陈述+改边注这种组合拳，两个块都要落地
        let (text, actions) = split_actions(
            "裁决。```condense\n{\"op\":\"move_stmt\",\"title\":\"A\",\"footnote_id\":\"s1\",\"to\":\"B\"}\n```然后```condense\n{\"op\":\"edit_edge\",\"title\":\"A\",\"to\":\"B\",\"note\":\"版本差异\"}\n```",
        );
        assert_eq!(actions.len(), 2, "两个块都要: {actions:?}");
        assert!(actions[0].contains("move_stmt"));
        assert!(actions[1].contains("edit_edge"));
        assert!(!text.contains("```condense"));
        assert!(text.contains("裁决。"));
        assert!(text.contains("然后"));
    }

    #[test]
    fn 无块与坏块不丢对话() {
        let (t, a) = split_actions("纯聊天");
        assert_eq!(a.len(), 0);
        assert_eq!(t, "纯聊天");
        // 没闭合：原文还给学生
        let (t, a) = split_actions("想想```condense\n{\"op\":\"rename\"");
        assert_eq!(a.len(), 0);
        assert!(t.contains("rename"), "没闭合的块原样保留");
        // 格式对不上：跳过该块但正文留着
        let (t, a) = split_actions("看这```condense\n不是json\n```完");
        assert_eq!(a.len(), 0);
        assert!(t.contains("不是json"));
    }
}

#[cfg(test)]
mod extract_title_tests {
    use super::{extract_title, unescape_json};

    #[test]
    fn 浏览器发原字符照旧可用() {
        let b = r#"{"title":"AR 应用与 ControlGlasses 的运行时通信"}"#;
        assert_eq!(extract_title(b).unwrap(), "AR 应用与 ControlGlasses 的运行时通信");
    }

    #[test]
    fn 解_unicode_转义() {
        // 2026-10-26 的坑：Python json.dumps 默认把中文写成 \uXXXX，
        // 原来不解转义 → title 带着字面量反斜杠去找文件 → 「找不到节点文件」。
        let b = r#"{"title":"\u5e94\u7528\u4e0e \u8fd0\u884c\u65f6\u901a\u4fe1"}"#;
        assert_eq!(extract_title(b).unwrap(), "应用与 运行时通信");
        // 大小写混写
        let b = r#"{"title":"\u4E2D\u6587"}"#;
        assert_eq!(extract_title(b).unwrap(), "中文");
    }

    #[test]
    fn 解常见转义与转义引号() {
        assert_eq!(unescape_json(r#"a\"b"#), "a\"b");
        assert_eq!(unescape_json(r#"C:\\tmp"#), "C:\\tmp");
        assert_eq!(unescape_json(r#"a\/b"#), "a/b");
        assert_eq!(unescape_json(r#"x\ny"#), "x\ny");
        // title 里带引号时，扫描收尾引号必须跳过转义的那个
        let b = r#"{"title":"say \"hi\"","x":1}"#;
        assert_eq!(extract_title(b).unwrap(), "say \"hi\"");
    }

    #[test]
    fn 代理对与非法转义() {
        assert_eq!(unescape_json(r#"\ud83d\ude00"#), "😀");
        // 孤立代理：不 panic，给替换字符
        assert_eq!(unescape_json(r#"\ud83d"#), "\u{fffd}");
        // 非法转义原样保留（看得见原文，比静默吞掉强）
        assert_eq!(unescape_json(r#"a\qb"#), "a\\qb");
    }

    #[test]
    fn 缺字段与格式宽松() {
        assert!(extract_title(r#"{"other":1}"#).is_none());
        assert!(extract_title("{}").is_none());
        // 冒号两侧有空格、键在中间
        assert_eq!(extract_title(r#"{ "x": 1, "title" : "T" }"#).unwrap(), "T");
    }
}
