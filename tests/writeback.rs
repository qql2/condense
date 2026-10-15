/**
 * P1-3 写回层测试（认可：候选 → 正式）
 *
 * 最关键的一条是「重跑 extract 不能把认可冲掉」——用户认过的节点被流水线
 * 悄悄打回候选，比没做认可功能还糟（他以为认过了）。这条必须钉死。
 */

use condense::extract::{process_content, NodeStore};
use condense::node_file::{
    read_node, write_node, CondenseNode, Footnote, SourceKind, Statement, Srs,
};
use condense::writeback::{
    approve_node, date_plus_days, replace, review, schedule_srs, speak, ApproveOutcome, Rating,
    ReplaceOutcome, STATUS_FORMAL, STATUS_YOURS,
};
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

/* ────────────────── 替换写回（P1-2b，决策 #6）：你的版本覆盖 AI 的，旧段进历史 ────────────────── */

/// 取节点第一条陈述的脚注 id（替换的目标）
fn first_fid(dir: &std::path::Path, title: &str) -> String {
    let p = dir.join(format!("{}.md", condense::node_file::title_to_filename(title)));
    read_node(&fs::read_to_string(&p).unwrap()).unwrap().statements[0].footnote_id.clone()
}

/// 手工造一个 ai_inferred（无引文）节点——extract 管线造不出这种，直接搭结构体
fn make_inferred_node(title: &str) -> std::path::PathBuf {
    let tmp = std::env::temp_dir().join(format!("condense-wb-inf-{}-{}", title, std::process::id()));
    let _ = fs::remove_dir_all(&tmp);
    fs::create_dir_all(&tmp).unwrap();
    let node = CondenseNode {
        title: title.into(),
        status: "候选".into(),
        srs: Srs { due: None, interval: 0.0, ease: 2.5, reps: 0.0 },
        edges: vec![],
        built: vec![],
        statements: vec![Statement { text: "AI 猜的一句，没有依据。".into(), footnote_id: format!("{title}-s1") }],
        footnotes: vec![Footnote {
            id: format!("{title}-s1"),
            kind: Some(SourceKind::AiInferred),
            at: Some("2026-10-14T10:00".into()),
            by: Some("deepseek-flash".into()),
            text: String::new(),
            citations: vec![],
            history: vec![],
        }],
    };
    fs::write(tmp.join(format!("{title}.md")), write_node(&node).unwrap()).unwrap();
    tmp
}

/// 手工造一个旧脚注带**两条**引文的节点（多引文是格式层的边界情况）
fn make_multicit_node(title: &str) -> std::path::PathBuf {
    let tmp = std::env::temp_dir().join(format!("condense-wb-mc-{}-{}", title, std::process::id()));
    let _ = fs::remove_dir_all(&tmp);
    fs::create_dir_all(&tmp).unwrap();
    let node = CondenseNode {
        title: title.into(),
        status: "正式".into(),
        srs: Srs { due: None, interval: 0.0, ease: 2.5, reps: 0.0 },
        edges: vec![],
        built: vec![],
        statements: vec![Statement { text: "一句有两处依据的陈述。".into(), footnote_id: format!("{title}-s1") }],
        footnotes: vec![Footnote {
            id: format!("{title}-s1"),
            kind: Some(SourceKind::AiWritten),
            at: Some("2026-10-14T11:00".into()),
            by: Some("deepseek-flash".into()),
            text: String::new(),
            citations: vec![
                condense::node_file::Citation { file: "a.md".into(), line: 3, quote: "第一处依据原文".into() },
                condense::node_file::Citation { file: "b.md".into(), line: 8, quote: "第二处依据原文".into() },
            ],
            history: vec![],
        }],
    };
    fs::write(tmp.join(format!("{title}.md")), write_node(&node).unwrap()).unwrap();
    tmp
}

#[test]
fn 替换_原位换成你的话_旧段连旧引文进历史() {
    let dir = make_node("替换测试");
    approve_node(&dir, "替换测试").unwrap(); // 正式节点上替换，真实路径
    let p = dir.join("替换测试.md");
    let before = read_node(&fs::read_to_string(&p).unwrap()).unwrap();
    let fid = before.statements[0].footnote_id.clone();
    let old_text = before.statements[0].text.clone();
    let old_at = before.footnotes[0].at.clone().unwrap();
    let old_cit = before.footnotes[0].citations[0].clone();

    let out = replace(&dir, "替换测试", &fid, "我的说法：ref 就是把值包进盒子的语法糖。", "qql2").unwrap();
    assert!(matches!(out, ReplaceOutcome::Replaced { old_kind: SourceKind::AiWritten }));

    let n = read_node(&fs::read_to_string(&p).unwrap()).unwrap();
    assert_eq!(n.status, STATUS_YOURS, "替换过就是终态");
    assert_eq!(n.statements.len(), 1, "原位替换，不增不减");
    assert_eq!(n.statements[0].text, "我的说法：ref 就是把值包进盒子的语法糖。");
    assert_eq!(n.statements[0].footnote_id, fid, "id 不变，槽位稳定");

    let f = n.footnotes.iter().find(|f| f.id == fid).unwrap();
    assert_eq!(f.kind, Some(SourceKind::User));
    assert_eq!(f.by.as_deref(), Some("qql2"));
    assert!(f.at.is_some(), "要记时间");
    assert!(f.citations.is_empty(), "你的话不用核对，不带引文");
    assert_eq!(f.history.len(), 1, "旧段进历史");
    let h = &f.history[0];
    assert_eq!(h.kind, SourceKind::AiWritten, "旧 kind 留痕");
    assert_eq!(h.at, old_at, "旧时间留痕");
    assert_eq!(h.content, old_text, "旧文本原样进历史");
    let c = h.citation.as_ref().expect("旧引文要挂在历史项上");
    assert_eq!(c.file, old_cit.file);
    assert_eq!(c.line, old_cit.line);
    assert_eq!(c.quote, old_cit.quote, "逐字引文一个字节不动");

    let b = n.built.last().unwrap();
    assert_eq!((b.by.as_str(), b.via.as_str()), ("user", "replace"), "built 要记账");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 替换_roundtrip幂等_重读重写逐字节一致() {
    // 与 speak/approve 同一条铁律：落盘产物必须 read→write 原样回来
    let dir = make_node("替换幂等验");
    let fid = first_fid(&dir, "替换幂等验");
    replace(&dir, "替换幂等验", &fid, "替换后的一句话。", "qql2").unwrap();
    let p = dir.join("替换幂等验.md");
    let once = fs::read_to_string(&p).unwrap();
    let twice = write_node(&read_node(&once).unwrap()).unwrap();
    assert_eq!(once, twice, "write(read(x)) == x：替换后的文件也要 roundtrip 保真");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 替换_ai_inferred_历史项无引文() {
    let dir = make_inferred_node("推断替换");
    let out = replace(&dir, "推断替换", "推断替换-s1", "我查了文档，这句是对的。", "qql2").unwrap();
    assert!(matches!(out, ReplaceOutcome::Replaced { old_kind: SourceKind::AiInferred }));
    let n = read_node(&fs::read_to_string(dir.join("推断替换.md")).unwrap()).unwrap();
    let f = &n.footnotes[0];
    assert_eq!(f.kind, Some(SourceKind::User));
    assert_eq!(f.history.len(), 1);
    assert_eq!(f.history[0].kind, SourceKind::AiInferred, "AI 推断也留痕");
    assert_eq!(f.history[0].content, "AI 猜的一句，没有依据。");
    assert!(f.history[0].citation.is_none(), "没有旧引文就不造引文");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 替换_旧脚注多条引文_一条都不丢() {
    // 格式层一个历史项只挂一条引文——多引文时每条引文各一条历史项，内容相同，
    // 依据一条不丢（宁可内容重复，这是设计里钉死的）
    let dir = make_multicit_node("多引文替换");
    replace(&dir, "多引文替换", "多引文替换-s1", "我合并了两处理解。", "qql2").unwrap();
    let n = read_node(&fs::read_to_string(dir.join("多引文替换.md")).unwrap()).unwrap();
    let f = &n.footnotes[0];
    assert_eq!(f.history.len(), 2, "两条旧引文 → 两条历史项");
    assert_eq!(f.history[0].content, "一句有两处依据的陈述。");
    assert_eq!(f.history[1].content, f.history[0].content, "内容相同，引文各挂各的");
    assert_eq!(f.history[0].citation.as_ref().unwrap().file, "a.md");
    assert_eq!(f.history[1].citation.as_ref().unwrap().file, "b.md");
    assert_eq!(f.history[0].citation.as_ref().unwrap().quote, "第一处依据原文");
    assert_eq!(f.history[1].citation.as_ref().unwrap().quote, "第二处依据原文");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 替换幂等_同文本再换是无操作_文件逐字节不变() {
    let dir = make_node("替换幂等");
    let fid = first_fid(&dir, "替换幂等");
    replace(&dir, "替换幂等", &fid, "同一句话。", "qql2").unwrap();
    let before = fs::read_to_string(dir.join("替换幂等.md")).unwrap();

    assert_eq!(
        replace(&dir, "替换幂等", &fid, "同一句话。", "qql2").unwrap(),
        ReplaceOutcome::AlreadyYours,
        "重复提交/双击不该报错，只该无操作"
    );
    let after = fs::read_to_string(dir.join("替换幂等.md")).unwrap();
    assert_eq!(before, after, "无操作不得改动文件（逐字节）");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 替换后重跑extract_你的话不丢_旧段还在() {
    // 与「口述后重跑」「认可后重跑」同一条硬规则：用户的内容不能被流水线悄悄冲掉
    let dir = make_node("替换重跑");
    let fid = first_fid(&dir, "替换重跑");
    replace(&dir, "替换重跑", &fid, "替换后的我的话，重跑也不许丢。", "qql2").unwrap();

    // 模拟 extract 的写文件阶段：load_dir → 逐个 write_node
    let mut store = NodeStore::new();
    store.load_dir(&dir).unwrap();
    for node in store.nodes.values() {
        let p = dir.join(format!("{}.md", condense::node_file::title_to_filename(&node.title)));
        fs::write(&p, write_node(node).unwrap()).unwrap();
    }

    let n = read_node(&fs::read_to_string(dir.join("替换重跑.md")).unwrap()).unwrap();
    assert_eq!(n.statements[0].text, "替换后的我的话，重跑也不许丢。");
    assert_eq!(n.footnotes[0].kind, Some(SourceKind::User), "替换结果不许被打回");
    assert_eq!(n.footnotes[0].history.len(), 1, "旧段还在");
    assert_eq!(n.status, STATUS_YOURS, "重跑不得把「你的」打回候选");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 替换拒绝换行_空文本_脚注标记_不存在的目标() {
    let dir = make_node("替换拒绝");
    let fid = first_fid(&dir, "替换拒绝");
    let e = replace(&dir, "替换拒绝", &fid, "第一行\n第二行", "qql2").unwrap_err();
    assert!(e.0.contains("不能含换行"), "得到: {}", e.0);
    let e = replace(&dir, "替换拒绝", &fid, "看这里[^替换拒绝-s1]", "qql2").unwrap_err();
    assert!(e.0.contains("[^"), "得到: {}", e.0);
    let e = replace(&dir, "替换拒绝", &fid, "   ", "qql2").unwrap_err();
    assert!(e.0.contains("不能为空"), "得到: {}", e.0);
    let e = replace(&dir, "替换拒绝", "根本没有的脚注", "文本", "qql2").unwrap_err();
    assert!(e.0.contains("没有脚注为") && e.0.contains("根本没有的脚注"), "说清是哪个脚注: {}", e.0);
    // 都没写进去
    let n = read_node(&fs::read_to_string(dir.join("替换拒绝.md")).unwrap()).unwrap();
    assert_eq!(n.statements.len(), 1, "被拒的都不能落盘");
    assert_eq!(n.statements[0].text, "这是一个陈述。", "原句原样");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 替换自己的旧话_旧版也进历史() {
    // 「改自己的话」走同一条路：旧 user 版本降级进历史，kind 也留痕
    let dir = make_node("改自己的话");
    speak(&dir, "改自己的话", "第一版理解。", "qql2").unwrap();
    replace(&dir, "改自己的话", "改自己的话-s2", "第二版理解，更准了。", "qql2").unwrap();

    let n = read_node(&fs::read_to_string(dir.join("改自己的话.md")).unwrap()).unwrap();
    assert_eq!(n.statements.len(), 2, "不动别人的陈述");
    assert_eq!(n.statements[1].text, "第二版理解，更准了。");
    let f = n.footnotes.iter().find(|f| f.id == "改自己的话-s2").unwrap();
    assert_eq!(f.kind, Some(SourceKind::User));
    assert_eq!(f.history.len(), 1, "第一版进历史");
    assert_eq!(f.history[0].kind, SourceKind::User, "旧版是你的话，kind 也留痕");
    assert_eq!(f.history[0].content, "第一版理解。");
    assert!(f.history[0].citation.is_none());
    let _ = fs::remove_dir_all(&dir);
}

// ───────────────────────── P1-4 复习（D9） ─────────────────────────

use condense::writeback::ReviewOutcome;

fn new_srs() -> Srs {
    Srs { due: None, interval: 0.0, ease: 2.5, reps: 0.0 }
}

#[test]
fn 日期加天_跨月跨年闰年() {
    assert_eq!(date_plus_days("2026-10-15", 1), "2026-10-16");
    assert_eq!(date_plus_days("2026-12-31", 1), "2027-01-01", "跨年");
    assert_eq!(date_plus_days("2026-10-31", 1), "2026-11-01", "跨月");
    assert_eq!(date_plus_days("2028-02-28", 1), "2028-02-29", "闰年");
    assert_eq!(date_plus_days("2026-02-28", 1), "2026-03-01", "平年 2 月");
    assert_eq!(date_plus_days("2026-10-15", 18), "2026-11-02", "「记得」路径 1→3→7→18");
}

#[test]
fn 调度_新卡首评四档() {
    // 新卡 {due:null, interval:0, ease:2.5}：D9 表首评——记得 1 天 / 太简单 4 天 / 有点难 1 天 / 忘了明天
    let out = schedule_srs(&new_srs(), Rating::Good, "2026-10-15");
    assert_eq!(out.interval, 1.0);
    assert_eq!(out.due.as_deref(), Some("2026-10-16"));
    assert_eq!(out.ease, 2.5, "记得不动 ease");
    assert_eq!(out.reps, 1.0);

    let out = schedule_srs(&new_srs(), Rating::Easy, "2026-10-15");
    assert_eq!(out.interval, 4.0, "太简单首评 4 天");
    assert_eq!(out.due.as_deref(), Some("2026-10-19"));
    assert_eq!(out.ease, 2.65);

    let out = schedule_srs(&new_srs(), Rating::Hard, "2026-10-15");
    assert_eq!(out.interval, 1.0);
    assert_eq!(out.ease, 2.35);

    let out = schedule_srs(&new_srs(), Rating::Forgot, "2026-10-15");
    assert_eq!(out.interval, 0.0, "忘了：间隔重置");
    assert_eq!(out.due.as_deref(), Some("2026-10-16"), "但明天就来");
    assert_eq!(out.ease, 2.3);
}

#[test]
fn 调度_老卡路径与ease边界() {
    // 老卡 interval=3, ease=2.5
    let old = Srs { due: Some("2026-10-15".into()), interval: 3.0, ease: 2.5, reps: 2.0 };
    let out = schedule_srs(&old, Rating::Good, "2026-10-15");
    assert_eq!(out.interval, 8.0, "round(3×2.5)=8");
    assert_eq!(out.due.as_deref(), Some("2026-10-23"));

    let out = schedule_srs(&old, Rating::Easy, "2026-10-15");
    assert_eq!(out.interval, 10.0, "round(3×2.5×1.3)=10");
    assert_eq!(out.ease, 2.65);

    let out = schedule_srs(&old, Rating::Hard, "2026-10-15");
    assert_eq!(out.interval, 4.0, "round(3×1.2)=4");

    let out = schedule_srs(&old, Rating::Forgot, "2026-10-15");
    assert_eq!(out.interval, 0.0);
    assert_eq!(out.reps, 3.0, "reps 只加不减");

    // ease 边界：下限 1.3、上限 3.0
    let floor = Srs { due: None, interval: 3.0, ease: 1.35, reps: 9.0 };
    assert_eq!(schedule_srs(&floor, Rating::Forgot, "2026-10-15").ease, 1.3, "下限 1.3");
    let ceil = Srs { due: None, interval: 3.0, ease: 2.95, reps: 9.0 };
    assert_eq!(schedule_srs(&ceil, Rating::Easy, "2026-10-15").ease, 3.0, "上限 3.0");

    // 「记得」长跑：1 → 3 → 8 → 20 天（ease 2.5 不变时 ×2.5 取整）
    let s1 = schedule_srs(&new_srs(), Rating::Good, "2026-10-15");
    let s2 = schedule_srs(&s1, Rating::Good, "2026-10-16");
    let s3 = schedule_srs(&s2, Rating::Good, "2026-10-19");
    let s4 = schedule_srs(&s3, Rating::Good, "2026-10-27");
    assert_eq!((s1.interval, s2.interval, s3.interval, s4.interval), (1.0, 3.0, 8.0, 20.0));
}

#[test]
fn 复习_只动srs行_其余逐字节不动() {
    let dir = make_node("复习保真");
    approve_node(&dir, "复习保真").unwrap();
    let p = dir.join("复习保真.md");
    let before = fs::read_to_string(&p).unwrap();
    let body_before = before.split("---").last().unwrap().to_string();
    let built_before = read_node(&before).unwrap().built.len();

    let out = review(&dir, "复习保真", Rating::Good).unwrap();
    assert_eq!(out.status, STATUS_FORMAL, "复习不改状态");
    assert_eq!(out.srs.interval, 1.0);

    let after = fs::read_to_string(&p).unwrap();
    let body_after = after.split("---").last().unwrap();
    assert_eq!(body_after, body_before, "正文+脚注区逐字节不变");

    let n = read_node(&after).unwrap();
    assert_eq!(n.srs.interval, 1.0);
    assert_eq!(n.srs.due, out.srs.due);
    assert_eq!(n.srs.reps, 1.0);
    assert_eq!(n.built.len(), built_before, "复习不进 built——行为不是内容变更");
    assert_eq!(n.statements[0].text, "这是一个陈述。");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 复习_连续评分按间隔推进() {
    let dir = make_node("复习连评");
    approve_node(&dir, "复习连评").unwrap();

    // 今天评「记得」（1 天）→ 没到期还能再评（重复评分允许：改主意就改 srs）
    review(&dir, "复习连评", Rating::Good).unwrap();
    let n = read_node(&fs::read_to_string(dir.join("复习连评.md")).unwrap()).unwrap();
    assert_eq!(n.srs.reps, 1.0);

    // 再评「太简单」：此时 interval=1 已是老卡，round(1×2.65×1.3)=3
    let out = review(&dir, "复习连评", Rating::Easy).unwrap();
    assert_eq!(out.srs.reps, 2.0);
    assert_eq!(out.srs.interval, 3.0);
    assert_eq!(out.srs.ease, 2.65, "第一次记得没动 ease，这次太简单 +0.15");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 复习_候选拒绝() {
    let dir = make_node("复习拒绝");
    let e = review(&dir, "复习拒绝", Rating::Good).unwrap_err();
    assert!(e.0.contains("候选"), "得到: {}", e.0);
    // 没写进去
    let n = read_node(&fs::read_to_string(dir.join("复习拒绝.md")).unwrap()).unwrap();
    assert_eq!(n.srs.reps, 0.0, "被拒的评分不落盘");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 复习_找不到节点() {
    let dir = make_node("复习不存在");
    let e = review(&dir, "根本没有这个节点", Rating::Good).unwrap_err();
    assert!(e.0.contains("找不到"), "得到: {}", e.0);
    let _ = fs::remove_dir_all(&dir);
}
