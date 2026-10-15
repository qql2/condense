/**
 * P1-3 写回层测试（认可：候选 → 正式）
 *
 * 最关键的一条是「重跑 extract 不能把认可冲掉」——用户认过的节点被流水线
 * 悄悄打回候选，比没做认可功能还糟（他以为认过了）。这条必须钉死。
 */

use condense::extract::{process_content, NodeStore};
use condense::node_file::{read_node, write_node};
use condense::writeback::{approve_node, ApproveOutcome, STATUS_FORMAL, STATUS_YOURS};
use std::fs;

fn llm_json(title: &str, stmt: &str, quote: &str, line: i64, edges: &str) -> String {
    format!(
        r#"{{"nodes":[{{"title":"{title}","statements":[{{"content":"{stmt}","kind":"ai_written","citations":[{{"file":"m.md","line":{line},"quote":"{quote}"}}]}}]}}],"edges":[{edges}]}}"#
    )
}

/// 造一个带 2 条边的候选节点，落盘到临时目录，返回目录
fn make_node(title: &str) -> std::path::PathBuf {
    let tmp = std::env::temp_dir().join(format!("condense-wb-{}-{}", title.replace('/', "_"), std::process::id()));
    let _ = fs::remove_dir_all(&tmp);
    fs::create_dir_all(&tmp).unwrap();
    let c = llm_json(
        title,
        "这是一个陈述。",
        "这是一个陈述。",
        1,
        r#"{"from":"__T__","to":"邻居甲","type":"Base","note":"甲的关系说明。"},
           {"from":"__T__","to":"邻居乙","type":"Use","note":"乙的关系说明。"}"#,
    )
    .replace("__T__", title);
    let mut store = NodeStore::new();
    process_content(&mut store, "m.md", &c, "deepseek-flash", "t", false).unwrap();
    store.apply_edges();
    for node in store.nodes.values() {
        let p = tmp.join(format!("{}.md", condense::node_file::title_to_filename(&node.title)));
        fs::write(&p, write_node(node).unwrap()).unwrap();
    }
    tmp
}

fn status_of(dir: &std::path::Path, title: &str) -> (String, Vec<String>) {
    let p = dir.join(format!("{}.md", condense::node_file::title_to_filename(title)));
    let n = read_node(&fs::read_to_string(&p).unwrap()).unwrap();
    (n.status.clone(), n.edges.iter().map(|e| e.status.clone()).collect())
}

#[test]
fn 认可_节点与边一起转正() {
    let dir = make_node("认可测试");
    assert_eq!(status_of(&dir, "认可测试").0, "候选");

    let out = approve_node(&dir, "认可测试").unwrap();
    assert_eq!(out, ApproveOutcome::Approved { edges: 2 }, "2 条边一起认");

    let (st, es) = status_of(&dir, "认可测试");
    assert_eq!(st, STATUS_FORMAL);
    assert_eq!(es, vec![STATUS_FORMAL, STATUS_FORMAL], "边的状态也要转正");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 认可幂等_再认一次是无操作_不是报错() {
    let dir = make_node("幂等测试");
    approve_node(&dir, "幂等测试").unwrap();
    let before = fs::read_to_string(dir.join("幂等测试.md")).unwrap();

    assert_eq!(approve_node(&dir, "幂等测试").unwrap(), ApproveOutcome::AlreadyFormal);
    let after = fs::read_to_string(dir.join("幂等测试.md")).unwrap();
    assert_eq!(before, after, "重复认可不得改动文件（逐字节）");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 你的_是终态_不再认可() {
    let dir = make_node("终态测试");
    // 手工把状态改成「你的」（对话修订的产物，目前只由 AI 改 md 产生）
    let p = dir.join("终态测试.md");
    let mut n = read_node(&fs::read_to_string(&p).unwrap()).unwrap();
    n.status = STATUS_YOURS.to_string();
    fs::write(&p, write_node(&n).unwrap()).unwrap();

    assert_eq!(approve_node(&dir, "终态测试").unwrap(), ApproveOutcome::AlreadyYours);
    assert_eq!(status_of(&dir, "终态测试").0, STATUS_YOURS, "不得降级成正式");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 认可后重跑extract_不得被打回候选() {
    // 最关键的一条：流水线重跑时 load_dir 读回节点再写，状态必须保住
    let dir = make_node("重跑测试");
    approve_node(&dir, "重跑测试").unwrap();
    assert_eq!(status_of(&dir, "重跑测试").0, STATUS_FORMAL);

    // 模拟 extract 的写文件阶段：load_dir → 逐个 write_node
    let mut store = NodeStore::new();
    store.load_dir(&dir).unwrap();
    for node in store.nodes.values() {
        let p = dir.join(format!("{}.md", condense::node_file::title_to_filename(&node.title)));
        fs::write(&p, write_node(node).unwrap()).unwrap();
    }

    let (st, es) = status_of(&dir, "重跑测试");
    assert_eq!(st, STATUS_FORMAL, "重跑不得把认可打回候选");
    assert!(es.iter().all(|s| s == STATUS_FORMAL), "边的认可也要保住: {es:?}");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 标题含斜杠也能认可() {
    // B1 之后文件名是净化过的，按 title 找也能对上
    let dir = make_node("getter / setter");
    let p = dir.join("getter ／ setter.md");
    assert!(p.exists(), "文件名应是净化后的全角斜杠");

    assert_eq!(
        approve_node(&dir, "getter / setter").unwrap(),
        ApproveOutcome::Approved { edges: 2 }
    );
    assert_eq!(status_of(&dir, "getter / setter").0, STATUS_FORMAL);
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 节点不存在_报错且说清是哪个() {
    let dir = make_node("存在测试");
    let e = approve_node(&dir, "根本没这个节点").unwrap_err();
    assert!(e.0.contains("找不到节点文件") && e.0.contains("根本没这个节点"), "得到: {}", e.0);
    let _ = fs::remove_dir_all(&dir);
}
