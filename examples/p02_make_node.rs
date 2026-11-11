/**
 * p02_make_node —— P0-2 验收演示：从 P0-1 探针真实输出生成第一个节点文件
 *
 * 用法：cargo run --example p02_make_node
 * 产出：data/nodes/ref().md（写出后立刻 read_node 回读 + 引文校验）
 *
 * 移植自 scripts/p02_make_node.ts（TypeScript 版）。
 */

use std::fs;
use std::path::PathBuf;

use condense::json_mini::parse_json;
use condense::node_file::{
    read_node, validate_citations, write_node, BuiltEntry, Citation, CondenseNode, Edge, Footnote,
    SourceKind, Statement,
};

fn root() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
}

fn main() {
    let at = "2026-10-13T15:30"; // 65536 全量重跑 r1/04 的提取时间窗
    let by = "deepseek-flash";

    let probe_path = root().join("scripts/out/p01_ds64k_full.json");
    let text = fs::read_to_string(&probe_path).expect("读探针输出");
    let probe = parse_json(&text).expect("解析探针 JSON");

    let call = probe
        .get("calls")
        .and_then(|v| v.as_arr())
        .expect("calls")
        .iter()
        .find(|c| {
            c.get("file")
                .and_then(|v| v.as_str())
                .is_some_and(|s| s.starts_with("04"))
                && c.get("round").and_then(|v| v.as_i64()) == Some(1)
        })
        .expect("找到 04 / round 1 的调用");

    let ext = call
        .get("extraction")
        .and_then(|e| e.get("nodes"))
        .and_then(|v| v.as_arr())
        .expect("nodes")
        .iter()
        .find(|n| n.get("title").and_then(|v| v.as_str()) == Some("ref()"))
        .expect("找到 ref() 节点");

    let title = ext.get("title").and_then(|v| v.as_str()).expect("title");
    let stmts = ext
        .get("statements")
        .and_then(|v| v.as_arr())
        .expect("statements");

    let mut footnotes: Vec<Footnote> = Vec::new();
    let mut statements: Vec<Statement> = Vec::new();
    for (i, s) in stmts.iter().enumerate() {
        let id = format!("ref-s{}", i + 1);
        footnotes.push(Footnote {
            id: id.clone(),
            kind: Some(
                SourceKind::parse(s.get("kind").and_then(|v| v.as_str()).expect("kind")).expect("kind"),
            ),
            at: Some(at.to_string()),
            by: Some(by.to_string()),
            text: String::new(),
            citations: s
                .get("citations")
                .and_then(|v| v.as_arr())
                .unwrap_or(&[])
                .iter()
                .map(|c| Citation {
                    file: c.get("file").and_then(|v| v.as_str()).expect("file").to_string(),
                    line: c.get("line").and_then(|v| v.as_i64()).expect("line") as usize,
                    quote: c.get("quote").and_then(|v| v.as_str()).expect("quote").to_string(),
                })
                .collect(),
            history: Vec::new(),
        });
        statements.push(Statement {
            text: s.get("content").and_then(|v| v.as_str()).expect("content").to_string(),
            footnote_id: id,
        });
    }
    footnotes.push(Footnote {
        id: "e-base".to_string(),
        kind: None,
        at: None,
        by: None,
        text: "ref 之所以能在被读改写时精确触发组件更新，是因为它建立在基于依赖追踪的响应式系统之上：getter 中追踪、setter 中触发。".to_string(),
        citations: Vec::new(),
        history: Vec::new(),
    });

    let node = CondenseNode {
        title: title.to_string(),
        status: "候选".to_string(),
        srs: condense::Srs {
            snooze: None,
            due: None,
            interval: 0.0,
            ease: 2.5,
            reps: 0.0,
        },
        aliases: Vec::new(),
        srs_stmt: std::collections::BTreeMap::new(),
        srs_edge: std::collections::BTreeMap::new(),
        edges: vec![Edge {
            r#type: "Base".to_string(),
            to: "依赖追踪的响应式系统".to_string(),
            status: "候选".to_string(),
            note_id: "e-base".to_string(),
            note_text: "ref 之所以能在被读改写时精确触发组件更新，是因为它建立在基于依赖追踪的响应式系统之上：getter 中追踪、setter 中触发。".to_string(),
        }],
        built: vec![BuiltEntry {
            targets: Vec::new(),
            by: "ai".to_string(),
            model: Some(by.to_string()),
            at: at.to_string(),
            via: "extract".to_string(),
            src: Some("04-官方-响应式基础.md".to_string()),
            actor: None, before: None, after: None,
        }],
        statements,
        footnotes,
    };

    let md = write_node(&node).expect("写节点");
    let out_path = root().join("data").join("nodes").join("ref().md");
    fs::write(&out_path, &md).expect("写文件");

    // 闭环验证：写出 → 读回 → 引文逐字校验
    let back = read_node(&md).expect("读回");
    let v = validate_citations(&back, &root().join("data").join("raw"));
    println!("写出 data/nodes/ref().md");
    println!(
        "读回：{} 句 / {} 脚注 / {} 边 / built {} 条",
        back.statements.len(),
        back.footnotes.len(),
        back.edges.len(),
        back.built.len()
    );
    println!("引文校验：{}", if v.ok { "全部逐字命中" } else { "失败" });
    if !v.ok {
        for e in &v.errors {
            eprintln!("  {}", e);
        }
        std::process::exit(1);
    }
    println!(
        "roundtrip：{}",
        if write_node(&read_node(&md).expect("读回")).expect("重写") == md {
            "逐字节相等 ✓"
        } else {
            "不一致 ✗"
        }
    );
}
