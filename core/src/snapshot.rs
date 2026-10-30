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

use crate::node_file::{read_node, Citation, CondenseNode, Footnote, HistoryEntry, Srs};

pub struct SnapshotStats {
    pub files: usize,
    pub nodes: usize,
    pub statements: usize,
    pub edges: usize,
    pub errors: usize,
    pub ms: u128,
}

/// 读整库。坏文件**不中断**：进 errors 数组，其余照常返回（一个坏节点不该让库打不开）。
pub fn snapshot_json(dir: &Path) -> (String, SnapshotStats) {
    let t0 = Instant::now();
    let mut names: Vec<String> = std::fs::read_dir(dir)
        .map(|rd| {
            rd.filter_map(|e| e.ok())
                .map(|e| e.file_name().to_string_lossy().to_string())
                .filter(|n| n.ends_with(".md") && !n.starts_with("._") && !n.contains(".sync-conflict"))
                .collect()
        })
        .unwrap_or_default();
    names.sort();

    let mut nodes: Vec<CondenseNode> = Vec::with_capacity(names.len());
    let mut errors: Vec<(String, String)> = Vec::new();
    for name in &names {
        match std::fs::read_to_string(dir.join(name)) {
            Ok(text) => match read_node(&text) {
                Ok(n) => nodes.push(n),
                Err(e) => errors.push((name.clone(), e.0)),
            },
            Err(e) => errors.push((name.clone(), format!("读不出来：{e}"))),
        }
    }

    let statements = nodes.iter().map(|n| n.statements.len()).sum::<usize>();
    let edges = nodes.iter().map(|n| n.edges.len()).sum::<usize>();
    let stats = SnapshotStats {
        files: names.len(),
        nodes: nodes.len(),
        statements,
        edges,
        errors: errors.len(),
        ms: t0.elapsed().as_millis(),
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
    out.push_str("],\"stats\":{");
    out.push_str(&format!(
        "\"files\":{},\"nodes\":{},\"statements\":{},\"edges\":{},\"errors\":{},\"ms\":{}",
        stats.files, stats.nodes, stats.statements, stats.edges, stats.errors, stats.ms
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

fn citation_json(out: &mut String, c: &Citation) {
    out.push_str("{\"file\":");
    str_json(out, &c.file);
    out.push_str(&format!(",\"line\":{},\"quote\":", c.line));
    str_json(out, &c.quote);
    out.push('}');
}

fn history_json(out: &mut String, h: &HistoryEntry) {
    out.push_str("{\"kind\":");
    str_json(out, h.kind.as_str());
    out.push_str(",\"at\":");
    str_json(out, &h.at);
    out.push_str(",\"content\":");
    str_json(out, &h.content);
    out.push_str(",\"citation\":");
    match &h.citation {
        Some(c) => citation_json(out, c),
        None => out.push_str("null"),
    }
    out.push_str(&format!(",\"depth\":{}}}", h.depth));
}

fn footnote_json(out: &mut String, f: &Footnote) {
    out.push_str("{\"id\":");
    str_json(out, &f.id);
    out.push_str(",\"kind\":");
    opt_json(out, &f.kind.map(|k| k.as_str().to_string()));
    out.push_str(",\"at\":");
    opt_json(out, &f.at);
    out.push_str(",\"by\":");
    opt_json(out, &f.by);
    out.push_str(",\"text\":");
    str_json(out, &f.text);
    out.push_str(",\"citations\":[");
    for (i, c) in f.citations.iter().enumerate() {
        if i > 0 {
            out.push(',');
        }
        citation_json(out, c);
    }
    out.push_str("],\"history\":[");
    for (i, h) in f.history.iter().enumerate() {
        if i > 0 {
            out.push(',');
        }
        history_json(out, h);
    }
    out.push_str("]}");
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
    out.push_str(",\"edges\":[");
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
        out.push_str("{\"by\":");
        str_json(out, &b.by);
        out.push_str(",\"model\":");
        opt_json(out, &b.model);
        out.push_str(",\"at\":");
        str_json(out, &b.at);
        out.push_str(",\"via\":");
        str_json(out, &b.via);
        out.push_str(",\"src\":");
        opt_json(out, &b.src);
        out.push_str(",\"targets\":[");
        for (j, t) in b.targets.iter().enumerate() {
            if j > 0 {
                out.push(',');
            }
            str_json(out, t);
        }
        out.push_str("]}");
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
        footnote_json(out, f);
    }
    out.push_str("]}");
}
