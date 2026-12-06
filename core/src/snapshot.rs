/**
 * snapshot —— 整库快照（S12-4）：一次调用把 `nodes/` 全读成一份 JSON。
 *
 * 为什么是「一次整库」而不是「按节点查」：JNI 边界本身很便宜（空调用 0.47µs），
 * 但 537 次调用 + 537 次编解码会把 10ms 变成 100ms（见 docs/kernel-architecture.md §九）。
 * 所以接口只在**库级别**开一个口子，前端拿到 JSON 后自己用一次解析消化掉。
 *
 * JSON 是手写的（和项目里 json_mini 一样的路线）：格式固定、字段少，
 * 引 serde 只为这一处不值得；而手写能保证「字段名就是这里写的这几个」，肉眼可查。
 */
use std::path::Path;
use std::time::Instant;

use crate::node_file::{read_node, BuiltEntry, Citation, CondenseNode, Footnote, HistoryEntry, Srs};

pub struct SnapshotStats {
    pub files: usize,
    /// 同步冲突副本（`.sync-conflict-…`），已排序。不参与解析，但必须报出来。
    pub conflicts: usize,
    /// 被忽略的 macOS 元数据（`._X.md`）个数。
    pub skipped_junk: usize,
    /// title 重复的组数（两个文件声明同一个 title = 写操作只能命中其中一个）。
    pub duplicate_titles: usize,
    pub nodes: usize,
    pub statements: usize,
    pub edges: usize,
    pub errors: usize,
    pub ms: u128,
    /// ms 里花在**读文件**上的部分（S181）：区分「盘慢」还是「解析慢」。
    pub read_ms: u128,
    /// ms 里花在**解析**上的部分。
    pub parse_ms: u128,
}

/// 读整库。坏文件**不中断**：进 errors 数组，其余照常返回（一个坏节点不该让库打不开）。
pub fn snapshot_json(dir: &Path) -> (String, SnapshotStats) {
    let t0 = Instant::now();
    let mut names: Vec<String> = Vec::new();
    let mut conflicts: Vec<String> = Vec::new();
    let mut skipped_junk = 0usize;
    if let Ok(rd) = std::fs::read_dir(dir) {
        for e in rd.filter_map(|e| e.ok()) {
            let n = e.file_name().to_string_lossy().to_string();
            if n.starts_with("._") {
                skipped_junk += 1;
                continue;
            }
            if !n.ends_with(".md") {
                continue;
            }
            if n.contains(".sync-conflict") {
                conflicts.push(n);
                continue;
            }
            names.push(n);
        }
    }
    names.sort();
    conflicts.sort();

    let mut nodes: Vec<CondenseNode> = Vec::with_capacity(names.len());
    let mut errors: Vec<(String, String)> = Vec::new();
    let mut read_ms: u128 = 0;
    let mut parse_ms: u128 = 0;
    for name in &names {
        let t_read = Instant::now();
        let text = std::fs::read_to_string(dir.join(name));
        read_ms += t_read.elapsed().as_millis();
        match text {
            Ok(text) => {
                let t_parse = Instant::now();
                let parsed = read_node(&text);
                parse_ms += t_parse.elapsed().as_millis();
                match parsed {
                    Ok(n) => nodes.push(n),
                    Err(e) => errors.push((name.clone(), e.0)),
                }
            }
            Err(e) => errors.push((name.clone(), format!("读不出来：{e}"))),
        }
    }

    let statements = nodes.iter().map(|n| n.statements.len()).sum::<usize>();
    let edges = nodes.iter().map(|n| n.edges.len()).sum::<usize>();

    // title 重复：title → 文件名列表。正常情况下必须为空；
    // 不为空说明两个文件声明了同一个 title，写操作只能命中其中一个（另一个永远改不到）。
    let mut by_title: std::collections::BTreeMap<String, Vec<String>> = Default::default();
    for (i, n) in nodes.iter().enumerate() {
        by_title.entry(n.title.clone()).or_default().push(names[i].clone());
    }
    let duplicates: Vec<(String, Vec<String>)> = by_title
        .into_iter()
        .filter(|(_, fs)| fs.len() > 1)
        .collect();

    let stats = SnapshotStats {
        files: names.len(),
        conflicts: conflicts.len(),
        skipped_junk,
        duplicate_titles: duplicates.len(),
        nodes: nodes.len(),
        statements,
        edges,
        errors: errors.len(),
        ms: t0.elapsed().as_millis(),
        read_ms,
        parse_ms,
    };

    let mut out = String::with_capacity(256 * 1024);
    out.push_str("{\"nodes\":[");
    for (i, n) in nodes.iter().enumerate() {
        if i > 0 {
            out.push(',');
        }
        write_node(&mut out, n);
    }
    out.push_str("],\"errors\":[");
    for (i, (file, msg)) in errors.iter().enumerate() {
        if i > 0 {
            out.push(',');
        }
        out.push_str("{\"file\":");
        str_json(&mut out, file);
        out.push_str(",\"message\":");
        str_json(&mut out, msg);
        out.push('}');
    }
    out.push_str("],\"files\":[");
    for (i, n) in names.iter().enumerate() {
        if i > 0 {
            out.push(',');
        }
        str_json(&mut out, n);
    }
    out.push_str("],\"conflicts\":[");
    for (i, n) in conflicts.iter().enumerate() {
        if i > 0 {
            out.push(',');
        }
        str_json(&mut out, n);
    }
    out.push_str("],\"duplicates\":{");
    for (i, (title, fs)) in duplicates.iter().enumerate() {
        if i > 0 {
            out.push(',');
        }
        str_json(&mut out, title);
        out.push_str(":[");
        for (j, f) in fs.iter().enumerate() {
            if j > 0 {
                out.push(',');
            }
            str_json(&mut out, f);
        }
        out.push(']');
    }
    out.push_str("},\"skippedJunk\":");
    out.push_str(&skipped_junk.to_string());
    out.push_str(",\"stats\":{");
    out.push_str(&format!(
        "\"files\":{},\"nodes\":{},\"statements\":{},\"edges\":{},\"errors\":{},\"conflicts\":{},\"duplicateTitles\":{},\"ms\":{},\"readMs\":{},\"parseMs\":{}",
        stats.files,
        stats.nodes,
        stats.statements,
        stats.edges,
        stats.errors,
        stats.conflicts,
        stats.duplicate_titles,
        stats.ms,
        stats.read_ms,
        stats.parse_ms
    ));
    out.push_str("}}");
    (out, stats)
}

fn str_json(out: &mut String, s: &str) {
    out.push('"');
    for c in s.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out.push('"');
}

fn opt_json(out: &mut String, s: &Option<String>) {
    match s {
        Some(v) => str_json(out, v),
        None => out.push_str("null"),
    }
}

fn srs_json(out: &mut String, s: &Srs) {
    out.push('{');
    out.push_str("\"due\":");
    opt_json(out, &s.due);
    out.push_str(",\"snooze\":");
    opt_json(out, &s.snooze);
    out.push_str(&format!(
        ",\"interval\":{},\"ease\":{},\"reps\":{}",
        num(s.interval),
        num(s.ease),
        num(s.reps)
    ));
    out.push('}');
}

/// 数字统一走这里：f64 直接 format 会输出 `2.5` / `0`，Kotlin 侧按 Int/Double 都能接。
fn num(v: f64) -> String {
    if v.fract() == 0.0 {
        format!("{}", v as i64)
    } else {
        format!("{v}")
    }
}

pub fn citation_json(c: &Citation) -> String {
    let mut out = String::new();
    out.push_str("{\"file\":");
    str_json(&mut out, &c.file);
    out.push_str(&format!(",\"line\":{},\"quote\":", c.line));
    str_json(&mut out, &c.quote);
    out.push('}');
    out
}

pub fn history_json(h: &HistoryEntry) -> String {
    let mut out = String::new();
    out.push_str("{\"kind\":");
    str_json(&mut out, h.kind.as_str());
    out.push_str(",\"at\":");
    str_json(&mut out, &h.at);
    out.push_str(",\"content\":");
    str_json(&mut out, &h.content);
    out.push_str(",\"citation\":");
    match &h.citation {
        Some(c) => out.push_str(&citation_json(c)),
        None => out.push_str("null"),
    }
    out.push_str(&format!(",\"depth\":{}}}", h.depth));
    out
}

/// 脚注 JSON。快照与 Web 导出共用——**字段清单只有这份**。
pub fn footnote_json(f: &Footnote) -> String {
    let mut out = String::new();
    out.push_str("{\"id\":");
    str_json(&mut out, &f.id);
    out.push_str(",\"kind\":");
    opt_json(&mut out, &f.kind.map(|k| k.as_str().to_string()));
    out.push_str(",\"at\":");
    opt_json(&mut out, &f.at);
    out.push_str(",\"by\":");
    opt_json(&mut out, &f.by);
    out.push_str(",\"text\":");
    str_json(&mut out, &f.text);
    out.push_str(",\"citations\":[");
    for (i, c) in f.citations.iter().enumerate() {
        if i > 0 {
            out.push(',');
        }
        out.push_str(&citation_json(c));
    }
    out.push_str("],\"history\":[");
    for (i, h) in f.history.iter().enumerate() {
        if i > 0 {
            out.push(',');
        }
        out.push_str(&history_json(h));
    }
    out.push_str("]}");
    out
}

/// 一条构建事件的 JSON。**字段清单只有这一份**：Android 快照与 Web 的 graph.json
/// 都调它。S129 加 `actor/before/after` 时改了两处，正是这份重复的代价——
/// 下次再加字段，只改这里。
pub fn built_json(b: &BuiltEntry) -> String {
    let mut out = String::new();
    out.push_str("{\"by\":");
    str_json(&mut out, &b.by);
    out.push_str(",\"model\":");
    opt_json(&mut out, &b.model);
    out.push_str(",\"at\":");
    str_json(&mut out, &b.at);
    out.push_str(",\"via\":");
    str_json(&mut out, &b.via);
    out.push_str(",\"src\":");
    opt_json(&mut out, &b.src);
    out.push_str(",\"targets\":[");
    for (i, t) in b.targets.iter().enumerate() {
        if i > 0 {
            out.push(',');
        }
        str_json(&mut out, t);
    }
    out.push_str("],\"actor\":");
    opt_json(&mut out, &b.actor.map(|a| a.as_str().to_string()));
    out.push_str(",\"before\":");
    opt_json(&mut out, &b.before);
    out.push_str(",\"after\":");
    opt_json(&mut out, &b.after);
    out.push('}');
    out
}

/// 单个节点的 JSON 对象。快照与冲突合并共用——**字段列表只有一份**，
/// 两处各写一遍的话，加一个字段必然漏掉一处，而漏掉的表现是「界面上某个值突然空了」。
pub fn node_json(n: &CondenseNode) -> String {
    let mut out = String::new();
    write_node(&mut out, n);
    out
}

fn write_node(out: &mut String, n: &CondenseNode) {
    out.push_str("{\"title\":");
    str_json(out, &n.title);
    out.push_str(",\"status\":");
    str_json(out, &n.status);
    out.push_str(",\"aliases\":[");
    for (i, a) in n.aliases.iter().enumerate() {
        if i > 0 {
            out.push(',');
        }
        str_json(out, a);
    }
    out.push_str("],\"srs\":");
    srs_json(out, &n.srs);
    // 细颗粒调度（D19）：陈述级 / 边级。**这两个字段漏过一次**——
    // 快照不输出它们，前端只能置空，于是「复习队列里那些评过分的卡片全部消失」，
    // 而且不报错、不显眼，只有翻复习页才看得出来。加字段时请把这里当唯一清单。
    out.push_str(",\"srsStmt\":{");
    for (i, (k, v)) in n.srs_stmt.iter().enumerate() {
        if i > 0 {
            out.push(',');
        }
        str_json(out, k);
        out.push(':');
        srs_json(out, v);
    }
    out.push_str("},\"srsEdge\":{");
    for (i, (k, v)) in n.srs_edge.iter().enumerate() {
        if i > 0 {
            out.push(',');
        }
        str_json(out, k);
        out.push(':');
        srs_json(out, v);
    }
    out.push_str("},\"edges\":[");
    for (i, e) in n.edges.iter().enumerate() {
        if i > 0 {
            out.push(',');
        }
        out.push_str("{\"type\":");
        str_json(out, &e.r#type);
        out.push_str(",\"to\":");
        str_json(out, &e.to);
        out.push_str(",\"status\":");
        str_json(out, &e.status);
        out.push_str(",\"noteId\":");
        str_json(out, &e.note_id);
        out.push_str(",\"noteText\":");
        str_json(out, &e.note_text);
        out.push('}');
    }
    out.push_str("],\"built\":[");
    for (i, b) in n.built.iter().enumerate() {
        if i > 0 {
            out.push(',');
        }
        // 字段清单在 built_json 里，Web 导出的 graph.json 用的是同一份。
        out.push_str(&built_json(b));
    }
    out.push_str("],\"statements\":[");
    for (i, s) in n.statements.iter().enumerate() {
        if i > 0 {
            out.push(',');
        }
        out.push_str("{\"text\":");
        str_json(out, &s.text);
        out.push_str(",\"footnoteId\":");
        str_json(out, &s.footnote_id);
        out.push('}');
    }
    out.push_str("],\"footnotes\":[");
    for (i, f) in n.footnotes.iter().enumerate() {
        if i > 0 {
            out.push(',');
        }
        out.push_str(&footnote_json(f));
    }
    out.push_str("]}");
}
