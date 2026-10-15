/**
 * P1-3 写回层测试（认可：候选 → 正式）
 *
 * 最关键的一条是「重跑 extract 不能把认可冲掉」——用户认过的节点被流水线
 * 悄悄打回候选，比没做认可功能还糟（他以为认过了）。这条必须钉死。
 */

use condense::extract::{process_content, NodeStore};
use condense::node_file::{read_node, write_node};
use condense::writeback::{approve_node, speak, ApproveOutcome, STATUS_FORMAL, STATUS_YOURS};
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

/* ────────────────── 口述写回（P1-2）：你的话进正文，节点转「你的」 ────────────────── */

#[test]
fn 口述_追加user陈述_节点转你的() {
    let dir = make_node("口述测试");
    let out = speak(&dir, "口述测试", "我的理解：ref 就是个带 .value 的盒子。", "qql2").unwrap();

    let p = dir.join("口述测试.md");
    let n = read_node(&fs::read_to_string(&p).unwrap()).unwrap();
    assert_eq!(n.status, STATUS_YOURS, "口述过就是终态");
    assert_eq!(n.statements.len(), 2, "原 1 条 + 新 1 条");
    assert_eq!(out.statements, 2);
    assert_eq!(out.footnote_id, "口述测试-s2", "编号连着现有陈述排，不复用");

    let st = n.statements.last().unwrap();
    assert_eq!(st.text, "我的理解：ref 就是个带 .value 的盒子。");
    let f = n.footnotes.iter().find(|f| f.id == out.footnote_id).unwrap();
    assert_eq!(f.kind, Some(condense::node_file::SourceKind::User));
    assert_eq!(f.by.as_deref(), Some("qql2"));
    assert!(f.at.is_some(), "要记时间");
    assert_eq!(f.text, "原话「我的理解：ref 就是个带 .value 的盒子。」");
    assert!(f.citations.is_empty(), "你的理解不用核对，不带引文");

    let b = n.built.last().unwrap();
    assert_eq!((b.by.as_str(), b.via.as_str()), ("user", "speak"), "built 要记账");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 口述多次_编号连排不复用_都在() {
    let dir = make_node("连排测试");
    let a = speak(&dir, "连排测试", "第一句我的理解。", "qql2").unwrap();
    let b = speak(&dir, "连排测试", "第二句我的理解。", "qql2").unwrap();
    assert_eq!(a.footnote_id, "连排测试-s2");
    assert_eq!(b.footnote_id, "连排测试-s3", "第二次接着排，不复用 s2");

    let n = read_node(&fs::read_to_string(dir.join("连排测试.md")).unwrap()).unwrap();
    assert_eq!(n.statements.len(), 3);
    assert_eq!(n.footnotes.iter().filter(|f| f.kind == Some(condense::node_file::SourceKind::User)).count(), 2);
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 口述后重跑extract_你的和口述都不丢() {
    // 与认可同一条硬规则：用户的内容不能被流水线悄悄冲掉
    let dir = make_node("冲掉测试");
    speak(&dir, "冲掉测试", "这是我的话，重跑也不许丢。", "qql2").unwrap();

    let mut store = NodeStore::new();
    store.load_dir(&dir).unwrap();
    for node in store.nodes.values() {
        let p = dir.join(format!("{}.md", condense::node_file::title_to_filename(&node.title)));
        fs::write(&p, write_node(node).unwrap()).unwrap();
    }

    let n = read_node(&fs::read_to_string(dir.join("冲掉测试.md")).unwrap()).unwrap();
    assert_eq!(n.status, STATUS_YOURS, "重跑不得把「你的」打回候选");
    assert_eq!(n.statements.len(), 2, "口述的陈述不许被冲掉");
    assert!(n.statements.iter().any(|s| s.text == "这是我的话，重跑也不许丢。"));
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 口述拒绝换行_空文本_脚注标记() {
    let dir = make_node("拒绝测试");
    // 换行会把陈述行切成两半，reader 下次就把下半句当孤儿行
    let e = speak(&dir, "拒绝测试", "第一行\n第二行", "qql2").unwrap_err();
    assert!(e.0.contains("不能含换行"), "得到: {}", e.0);
    // [^ 会跟脚注标记混
    let e = speak(&dir, "拒绝测试", "看这里[^ref-s1]", "qql2").unwrap_err();
    assert!(e.0.contains("[^"), "得到: {}", e.0);
    // 空
    let e = speak(&dir, "拒绝测试", "   ", "qql2").unwrap_err();
    assert!(e.0.contains("不能为空"), "得到: {}", e.0);
    // 都没写进去
    let n = read_node(&fs::read_to_string(dir.join("拒绝测试.md")).unwrap()).unwrap();
    assert_eq!(n.statements.len(), 1, "被拒的都不能落盘");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 含斜杠标题也能口述() {
    // 标题故意跟「标题含斜杠也能认可」错开——临时目录按 title 建，并行跑会撞
    let dir = make_node("口述 / 斜杠");
    speak(&dir, "口述 / 斜杠", "getter 管读，setter 管写。", "qql2").unwrap();
    let n = read_node(&fs::read_to_string(dir.join("口述 ／ 斜杠.md")).unwrap()).unwrap();
    assert_eq!(n.status, STATUS_YOURS);
    assert_eq!(n.statements.last().unwrap().footnote_id, "口述斜杠-s2", "slug 去掉斜杠后排");
    let _ = fs::remove_dir_all(&dir);
}
