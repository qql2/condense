/**
 * P1-3 写回层测试（认可：候选 → 正式）
 *
 * 最关键的一条是「重跑 extract 不能把认可冲掉」——用户认过的节点被流水线
 * 悄悄打回候选，比没做认可功能还糟（他以为认过了）。这条必须钉死。
 */

use condense::extract::{process_content, slug, NodeStore};
use condense::node_file::{
    read_node, write_node, CondenseNode, Edge, Footnote, SourceKind, Statement, Srs,
};
use condense::writeback::{
    absorb, add_edge, approve_node, create_node, date_plus_days, delete_node, delete_stmt, edit_edge,
    move_stmt, remove_edge, rename, replace, review, review_item, schedule_srs, snooze,
    snooze_item, split_stmt, speak, speak_q, AbsorbOutcome, ApproveOutcome, EdgeOutcome, MergeRef,
    Rating, ReplaceOutcome, ReviewItem, STATUS_CANDIDATE, STATUS_FORMAL, STATUS_YOURS,
};
use std::collections::BTreeMap;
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
    // S130：`by` 回到落款语义（与脚注一致），动作主体由 `actor` 承担。
    assert_eq!((b.by.as_str(), b.via.as_str()), ("qql2", "speak"), "built 要记账");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 口述带问句_问句排在脚注第一行且能被读回() {
    // S74：复习卡的折叠态只露脚注文本的**第一行**。问句排到「原话」后面
    // 等于没有题目——这条测试就是钉死顺序。
    let dir = make_node("问句测试");
    let out = speak_q(
        &dir,
        "问句测试",
        "编码由注意和用旧知识理解新东西两部分构成。",
        Some("编码这一步由哪两种心理活动构成？"),
        "qql2",
    )
    .unwrap();

    let n = read_node(&fs::read_to_string(dir.join("问句测试.md")).unwrap()).unwrap();
    let f = n.footnotes.iter().find(|f| f.id == out.footnote_id).unwrap();
    assert_eq!(
        f.text,
        "问「编码这一步由哪两种心理活动构成？」\n原话「编码由注意和用旧知识理解新东西两部分构成。」",
    );
    assert_eq!(
        f.text.lines().next(),
        Some("问「编码这一步由哪两种心理活动构成？」"),
        "第一行必须是问句（复习卡只读第一行）",
    );
    assert_eq!(
        condense::node_file::question_of(f).as_deref(),
        Some("编码这一步由哪两种心理活动构成？"),
    );

    // 写→读→写逐字节相等：脚注正文多了一行，roundtrip 不能被破坏
    let again = write_node(&n).unwrap();
    assert_eq!(again, fs::read_to_string(dir.join("问句测试.md")).unwrap());
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 口述问句里的换行和右书名号要清掉() {
    // 问句来自模型，带换行会把脚注的一行拆成两行；带「」会提前结束匹配
    let dir = make_node("问句清洗");
    let out = speak_q(
        &dir,
        "问句清洗",
        "这是一条陈述。",
        Some("第一行\n第二行」残留"),
        "qql2",
    )
    .unwrap();
    let n = read_node(&fs::read_to_string(dir.join("问句清洗.md")).unwrap()).unwrap();
    let f = n.footnotes.iter().find(|f| f.id == out.footnote_id).unwrap();
    assert_eq!(f.text.lines().count(), 2, "问句必须压成一行");
    assert!(!f.text.lines().next().unwrap()[..].contains('\n'));
    assert_eq!(
        condense::node_file::question_of(f).as_deref(),
        Some("第一行 第二行』残留"),
    );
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
        srs: Srs::fresh(),
        aliases: Vec::new(),
        srs_stmt: BTreeMap::new(),
        srs_edge: BTreeMap::new(),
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
/// D15：造一个 3 陈述节点（AI 有据×2 + 学生自己的话×1），测删除
fn make_3stmt_node(title: &str) -> std::path::PathBuf {
    let tmp = std::env::temp_dir().join(format!(
        "condense-wb-d15-{}-{}",
        title.replace('/', "_"),
        std::process::id()
    ));
    let _ = fs::remove_dir_all(&tmp);
    fs::create_dir_all(&tmp).unwrap();
    let node = CondenseNode {
        title: title.into(),
        status: STATUS_FORMAL.into(),
        srs: Srs::fresh(),
        aliases: Vec::new(),
        srs_stmt: BTreeMap::new(),
        srs_edge: BTreeMap::new(),
        edges: vec![],
        built: vec![],
        statements: vec![
            Statement { text: "AI 有据的第一句。".into(), footnote_id: format!("{title}-s1") },
            Statement { text: "AI 有据的第二句。".into(), footnote_id: format!("{title}-s2") },
            Statement { text: "学生自己的话。".into(), footnote_id: format!("{title}-s3") },
        ],
        footnotes: vec![
            Footnote {
                id: format!("{title}-s1"),
                kind: Some(SourceKind::AiWritten),
                at: Some("2026-10-14T10:00".into()),
                by: Some("deepseek-flash".into()),
                text: String::new(),
                citations: vec![],
                history: vec![],
            },
            Footnote {
                id: format!("{title}-s2"),
                kind: Some(SourceKind::AiWritten),
                at: Some("2026-10-14T10:00".into()),
                by: Some("deepseek-flash".into()),
                text: String::new(),
                citations: vec![],
                history: vec![],
            },
            Footnote {
                id: format!("{title}-s3"),
                kind: Some(SourceKind::User),
                at: Some("2026-10-15T10:00".into()),
                by: Some("qql2".into()),
                text: "原话「学生自己的话。」".into(),
                citations: vec![],
                history: vec![],
            },
        ],
    };
    fs::write(tmp.join(format!("{title}.md")), write_node(&node).unwrap()).unwrap();
    tmp
}

fn make_multicit_node(title: &str) -> std::path::PathBuf {
    let tmp = std::env::temp_dir().join(format!("condense-wb-mc-{}-{}", title, std::process::id()));
    let _ = fs::remove_dir_all(&tmp);
    fs::create_dir_all(&tmp).unwrap();
    let node = CondenseNode {
        title: title.into(),
        status: "正式".into(),
        srs: Srs::fresh(),
        aliases: Vec::new(),
        srs_stmt: BTreeMap::new(),
        srs_edge: BTreeMap::new(),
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

    let out = replace(&dir, "替换测试", &fid, "我的说法：ref 就是把值包进盒子的语法糖。", "qql2", None).unwrap();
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
    // S130：落款与脚注一致；是不是 AI 改的看 actor，不再混在 by 里。
    assert_eq!((b.by.as_str(), b.via.as_str()), ("qql2", "replace"), "built 要记账");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 替换_roundtrip幂等_重读重写逐字节一致() {
    // 与 speak/approve 同一条铁律：落盘产物必须 read→write 原样回来
    let dir = make_node("替换幂等验");
    let fid = first_fid(&dir, "替换幂等验");
    replace(&dir, "替换幂等验", &fid, "替换后的一句话。", "qql2", None).unwrap();
    let p = dir.join("替换幂等验.md");
    let once = fs::read_to_string(&p).unwrap();
    let twice = write_node(&read_node(&once).unwrap()).unwrap();
    assert_eq!(once, twice, "write(read(x)) == x：替换后的文件也要 roundtrip 保真");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 替换_带融合来源_built记merge事件() {
    // D20 融合历史 A 方案（qql2 2026-10-20 拍板）：merged_from 声明来源 →
    // built 记 via=merge + src「融合自『节点』[^id]、…」；普通替换（不带）仍是
    // via=replace——老用例已覆盖。这条钉死融合事件的形状。
    let dir = make_node("融合载体");
    approve_node(&dir, "融合载体").unwrap();
    let fid = first_fid(&dir, "融合载体");
    let from = vec![
        MergeRef { node: "watch 基础".into(), footnote_id: "watch基础-s1".into(), text: Some("watch 第一个参数可以是 getter。".into()) },
        MergeRef { node: "ref 属性".into(), footnote_id: "ref属性-s1".into(), text: None },
    ];
    let out = replace(
        &dir,
        "融合载体",
        &fid,
        "watch 侦听器响应数据变化，数据源可以是 getter 形式。",
        "qql2",
        Some(&from),
    )
    .unwrap();
    assert!(matches!(out, ReplaceOutcome::Replaced { .. }));

    let n = read_node(&fs::read_to_string(dir.join("融合载体.md")).unwrap()).unwrap();
    let ev = n.built.last().unwrap();
    assert_eq!(ev.via, "merge", "带来源就是融合事件");
    assert_eq!(
        ev.src.as_deref(),
        Some("融合自『watch 基础』[^watch基础-s1]：watch 第一个参数可以是 getter。、『ref 属性』[^ref属性-s1]"),
        "多来源顿号连接；带原句快照（删了也列得出），『』[^] 模式可解析（B 方案升级用）"
    );
    assert_eq!(ev.targets, vec![fid.clone()], "目标仍是本条脚注");
    assert_eq!(ev.by, "qql2", "落款跟调用方走（S130）");

    // 融合语义（qql2 拍板）：节点回候选待审 + kind=fused（徽章常驻）+ 旧文进历史
    assert_eq!(n.status, STATUS_CANDIDATE, "融合后回候选，等用户再认可");
    let f = n.footnotes.iter().find(|f| f.id == n.statements[0].footnote_id).unwrap();
    assert_eq!(f.kind, Some(SourceKind::Fused), "融合陈述标注 kind=fused");
    assert!(f.text.starts_with("融合「"), "脚注文本记归并稿: {}", f.text);
    assert!(!f.history.is_empty(), "旧段连旧引文照常进历史");

    // 认可走 approve：节点转正，kind 保留（徽章常驻——来源看构建链）
    approve_node(&dir, "融合载体").unwrap();
    let n = read_node(&fs::read_to_string(dir.join("融合载体.md")).unwrap()).unwrap();
    assert_eq!(n.status, STATUS_FORMAL, "认可后转正");
    let f = n.footnotes.iter().find(|f| f.id == n.statements[0].footnote_id).unwrap();
    assert_eq!(f.kind, Some(SourceKind::Fused), "认可不动 kind——徽章常驻");

    // 幂等不破：同文本再来一次（带不带来源都一样）→ 无操作，不重复写事件
    let built_len = n.built.len();
    assert_eq!(
        replace(&dir, "融合载体", &fid, "watch 侦听器响应数据变化，数据源可以是 getter 形式。", "qql2", Some(&from)).unwrap(),
        ReplaceOutcome::AlreadyYours
    );
    let n2 = read_node(&fs::read_to_string(dir.join("融合载体.md")).unwrap()).unwrap();
    assert_eq!(n2.built.len(), built_len, "幂等路径不新增构建事件");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 替换_ai_inferred_历史项无引文() {
    let dir = make_inferred_node("推断替换");
    let out = replace(&dir, "推断替换", "推断替换-s1", "我查了文档，这句是对的。", "qql2", None).unwrap();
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
    replace(&dir, "多引文替换", "多引文替换-s1", "我合并了两处理解。", "qql2", None).unwrap();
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
    replace(&dir, "替换幂等", &fid, "同一句话。", "qql2", None).unwrap();
    let before = fs::read_to_string(dir.join("替换幂等.md")).unwrap();

    assert_eq!(
        replace(&dir, "替换幂等", &fid, "同一句话。", "qql2", None).unwrap(),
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
    replace(&dir, "替换重跑", &fid, "替换后的我的话，重跑也不许丢。", "qql2", None).unwrap();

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
    let e = replace(&dir, "替换拒绝", &fid, "第一行\n第二行", "qql2", None).unwrap_err();
    assert!(e.0.contains("不能含换行"), "得到: {}", e.0);
    let e = replace(&dir, "替换拒绝", &fid, "看这里[^替换拒绝-s1]", "qql2", None).unwrap_err();
    assert!(e.0.contains("[^"), "得到: {}", e.0);
    let e = replace(&dir, "替换拒绝", &fid, "   ", "qql2", None).unwrap_err();
    assert!(e.0.contains("不能为空"), "得到: {}", e.0);
    let e = replace(&dir, "替换拒绝", "根本没有的脚注", "文本", "qql2", None).unwrap_err();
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
    replace(&dir, "改自己的话", "改自己的话-s2", "第二版理解，更准了。", "qql2", None).unwrap();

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


fn new_srs() -> Srs {
    Srs::fresh()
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
    let old = Srs { snooze: None, due: Some("2026-10-15".into()), interval: 3.0, ease: 2.5, reps: 2.0 };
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
    let floor = Srs { snooze: None, due: None, interval: 3.0, ease: 1.35, reps: 9.0 };
    assert_eq!(schedule_srs(&floor, Rating::Forgot, "2026-10-15").ease, 1.3, "下限 1.3");
    let ceil = Srs { snooze: None, due: None, interval: 3.0, ease: 2.95, reps: 9.0 };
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

/* ────────────────── 结构写回（P1-5 / D10）：改名 + 边增删改 ────────────────── */

/// 造一个「有条边指向 target」的节点（手工搭——extract 管线不造悬空边，但改名级联测的就是这个）
fn make_pointer(dir: &std::path::Path, title: &str, target: &str) {
    let s = slug(title);
    let node = CondenseNode {
        title: title.into(),
        status: STATUS_CANDIDATE.into(),
        srs: Srs::fresh(),
        aliases: Vec::new(),
        srs_stmt: BTreeMap::new(),
        srs_edge: BTreeMap::new(),
        edges: vec![condense::node_file::Edge {
            r#type: "Base".into(),
            to: target.into(),
            status: STATUS_CANDIDATE.into(),
            note_id: format!("{s}-e1"),
            note_text: format!("{title} 建立在 {target} 之上。"),
        }],
        built: vec![],
        statements: vec![Statement {
            text: "一句陈述。".into(),
            footnote_id: format!("{s}-s1"),
        }],
        footnotes: vec![
            Footnote {
                id: format!("{s}-s1"),
                kind: Some(SourceKind::AiWritten),
                at: Some("2026-10-14T10:00".into()),
                by: Some("deepseek-flash".into()),
                text: String::new(),
                citations: vec![],
                history: vec![],
            },
            // 边说明脚注（kind 为空是 node_file 的约定）；缺了 write_node 会拒
            Footnote {
                id: format!("{s}-e1"),
                kind: None,
                at: None,
                by: None,
                text: format!("{title} 建立在 {target} 之上。"),
                citations: vec![],
                history: vec![],
            },
        ],
    };
    let p = dir.join(format!("{}.md", condense::node_file::title_to_filename(title)));
    fs::write(&p, write_node(&node).unwrap()).unwrap();
}

/// 造一个孤立节点（无边）——给 make_node 自带的邻居占位，避免全图扫描误报
fn make_stub(dir: &std::path::Path, title: &str) {
    let s = slug(title);
    let node = CondenseNode {
        title: title.into(),
        status: STATUS_CANDIDATE.into(),
        srs: Srs::fresh(),
        aliases: Vec::new(),
        srs_stmt: BTreeMap::new(),
        srs_edge: BTreeMap::new(),
        edges: vec![],
        built: vec![],
        statements: vec![Statement {
            text: "占位陈述。".into(),
            footnote_id: format!("{s}-s1"),
        }],
        footnotes: vec![Footnote {
            id: format!("{s}-s1"),
            kind: Some(SourceKind::AiWritten),
            at: Some("2026-10-14T10:00".into()),
            by: Some("deepseek-flash".into()),
            text: String::new(),
            citations: vec![],
            history: vec![],
        }],
    };
    let p = dir.join(format!("{}.md", condense::node_file::title_to_filename(title)));
    fs::write(&p, write_node(&node).unwrap()).unwrap();
}

fn load(dir: &std::path::Path, title: &str) -> CondenseNode {
    let p = dir.join(format!("{}.md", condense::node_file::title_to_filename(title)));
    read_node(&fs::read_to_string(&p).unwrap()).unwrap()
}

/// 全图扫一遍：不允许有指向不存在节点的悬空边
fn assert_no_dangling(dir: &std::path::Path) {
    for f in fs::read_dir(dir).unwrap() {
        let fp = f.unwrap().path();
        if fp.extension().map_or(true, |x| x != "md") {
            continue;
        }
        let n = read_node(&fs::read_to_string(&fp).unwrap()).unwrap();
        for e in &n.edges {
            assert!(
                dir.join(format!("{}.md", condense::node_file::title_to_filename(&e.to))).exists(),
                "悬空边：{} → {}（目标不存在）",
                n.title,
                e.to
            );
        }
    }
}

#[test]
fn 改名_级联更新指向它的边_不留悬空() {
    let dir = make_node("被改名");
    make_pointer(&dir, "指向者", "被改名");
    // make_node 自带 2 条边指向 邻居甲/乙——先把它们建出来，
    // 否则全图扫描会把脚手架自带的悬空算到「改名没级联」头上
    make_stub(&dir, "邻居甲");
    make_stub(&dir, "邻居乙");

    let out = rename(&dir, "被改名", "改后的名", "qql2").unwrap();
    assert_eq!(out.edges_updated, 1, "指向者那条边要被同步");

    assert!(!dir.join("被改名.md").exists(), "旧文件要删掉");
    assert!(dir.join("改后的名.md").exists(), "新文件要在");
    assert_eq!(load(&dir, "指向者").edges[0].to, "改后的名", "边要指到新名");
    assert_no_dangling(&dir);

    let n = load(&dir, "改后的名");
    assert_eq!(n.title, "改后的名");
    assert!(n.built.last().unwrap().via == "rename", "built 要记账");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 改名_脚注id不变_正文引用不断() {
    // 具名脚注是稳定标识：重排会把正文 [^id] 引用全打断
    let dir = make_node("改名脚注");
    let before = load(&dir, "改名脚注");
    let old_fid = before.statements[0].footnote_id.clone();
    let old_eid = before.edges[0].note_id.clone();

    rename(&dir, "改名脚注", "改名之后", "qql2").unwrap();

    let n = load(&dir, "改名之后");
    assert_eq!(n.statements[0].footnote_id, old_fid, "陈述脚注 id 不该跟着改名");
    assert_eq!(n.edges[0].note_id, old_eid, "边脚注 id 不该跟着改名");
    assert!(n.footnotes.iter().any(|f| f.id == old_fid), "脚注定义要还在");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 改名_roundtrip幂等() {
    let dir = make_node("改名幂等");
    rename(&dir, "改名幂等", "新名", "qql2").unwrap();
    let once = fs::read_to_string(dir.join("新名.md")).unwrap();
    let twice = write_node(&read_node(&once).unwrap()).unwrap();
    assert_eq!(once, twice, "write(read(x)) == x");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 改名_拒绝空名_同名_撞名_且不改文件() {
    let dir = make_node("改名拒绝");
    make_pointer(&dir, "已存在", "改名拒绝");

    let e = rename(&dir, "改名拒绝", "   ", "qql2").unwrap_err();
    assert!(e.0.contains("不能为空"), "得到: {}", e.0);
    let e = rename(&dir, "改名拒绝", "改名拒绝", "qql2").unwrap_err();
    assert!(e.0.contains("一样"), "得到: {}", e.0);
    let e = rename(&dir, "改名拒绝", "已存在", "qql2").unwrap_err();
    assert!(e.0.contains("已经有一个节点叫"), "说清撞了谁: {}", e.0);

    assert!(dir.join("改名拒绝.md").exists(), "被拒的都不能落盘");
    assert!(dir.join("已存在.md").exists());
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 加边_续号与脚注一起落盘() {
    let dir = make_node("加边测试");
    make_pointer(&dir, "加边的目标", "加边测试");

    let out = add_edge(&dir, "加边测试", "加边的目标", "Use", "用到了它。", "qql2").unwrap();
    assert_eq!(
        out,
        EdgeOutcome::Added { note_id: "e-3".into() },
        "已有 e-1/e-2，续到 e-3"
    );

    let n = load(&dir, "加边测试");
    assert_eq!(n.edges.len(), 3);
    let e = n.edges.iter().find(|e| e.note_id == "e-3").unwrap();
    assert_eq!((e.r#type.as_str(), e.to.as_str()), ("Use", "加边的目标"));
    assert!(
        n.footnotes.iter().any(|f| f.id == "e-3" && f.text == "用到了它。"),
        "边说明要落进具名脚注"
    );
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 加边_拒绝空说明_非法类型_连自己_目标不存在() {
    let dir = make_node("加边拒绝");
    let e = add_edge(&dir, "加边拒绝", "邻居甲", "Base", "  ", "qql2").unwrap_err();
    assert!(e.0.contains("不能为空"), "得到: {}", e.0);
    let e = add_edge(&dir, "加边拒绝", "邻居甲", "Related", "说明", "qql2").unwrap_err();
    assert!(e.0.contains("边类型只能是"), "得到: {}", e.0);
    let e = add_edge(&dir, "加边拒绝", "加边拒绝", "Base", "说明", "qql2").unwrap_err();
    assert!(e.0.contains("不能连到自己"), "得到: {}", e.0);
    let e = add_edge(&dir, "加边拒绝", "根本不存在的节点", "Base", "说明", "qql2").unwrap_err();
    assert!(e.0.contains("不存在"), "悬空边要挡住: {}", e.0);
    assert_eq!(load(&dir, "加边拒绝").edges.len(), 2, "被拒的一条都不许加");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 删边_连带删脚注_不留孤儿() {
    let dir = make_node("删边测试");
    let eid = load(&dir, "删边测试").edges[0].note_id.clone();

    assert_eq!(remove_edge(&dir, "删边测试", &eid, "qql2").unwrap(), EdgeOutcome::Removed);

    let n = load(&dir, "删边测试");
    assert_eq!(n.edges.len(), 1);
    assert!(!n.footnotes.iter().any(|f| f.id == eid), "边脚注要跟着删");
    let raw = fs::read_to_string(dir.join("删边测试.md")).unwrap();
    assert!(!raw.contains(&format!("[^{eid}]")), "正文/边里不许残留对它的引用");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 改边_只动目标边_且不动认可状态() {
    let dir = make_node("改边测试");
    approve_node(&dir, "改边测试").unwrap(); // 先认可：两条边都转正
    let before = load(&dir, "改边测试");
    let eid = before.edges[0].note_id.clone();
    let other_type = before.edges[1].r#type.clone();

    edit_edge(
        &dir,
        "改边测试",
        &eid,
        Some("Contradicts"),
        Some("其实是矛盾关系。"),
        "qql2",
        None,
    )
    .unwrap();

    let n = load(&dir, "改边测试");
    assert_eq!(n.edges[0].r#type, "Contradicts");
    assert_eq!(n.edges[0].note_text, "其实是矛盾关系。");
    assert_eq!(n.edges[0].status, STATUS_FORMAL, "改内容不该把认可打回去");
    assert_eq!(n.edges[1].r#type, other_type, "第二条边不许被碰");
    assert!(
        n.footnotes.iter().any(|f| f.id == eid && f.text == "其实是矛盾关系。"),
        "脚注文本要同步改"
    );
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 改边_拒绝空说明与非法类型_不存在的边() {
    let dir = make_node("改边拒绝");
    let eid = load(&dir, "改边拒绝").edges[0].note_id.clone();
    let e = edit_edge(&dir, "改边拒绝", &eid, None, Some(" "), "qql2", None).unwrap_err();
    assert!(e.0.contains("不能为空"), "得到: {}", e.0);
    let e = edit_edge(&dir, "改边拒绝", &eid, Some("Nope"), None, "qql2", None).unwrap_err();
    assert!(e.0.contains("边类型只能是"), "得到: {}", e.0);
    let e = edit_edge(&dir, "改边拒绝", "e-99", Some("Use"), None, "qql2", None).unwrap_err();
    assert!(e.0.contains("没有脚注为"), "得到: {}", e.0);
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 改结构后重跑extract_用户加的边不丢() {
    // 与「认可后重跑」「口述后重跑」同一条硬规则：用户的东西不能被流水线悄悄冲掉
    let dir = make_node("结构重跑");
    make_pointer(&dir, "指向它的", "结构重跑");
    add_edge(&dir, "结构重跑", "指向它的", "Use", "用户自己加的边。", "qql2").unwrap();

    let mut store = NodeStore::new();
    store.load_dir(&dir).unwrap();
    for node in store.nodes.values() {
        let p = dir.join(format!("{}.md", condense::node_file::title_to_filename(&node.title)));
        fs::write(&p, write_node(node).unwrap()).unwrap();
    }

    let n = load(&dir, "结构重跑");
    assert_eq!(n.edges.len(), 3, "用户加的边不能丢");
    assert!(
        n.footnotes.iter().any(|f| f.text == "用户自己加的边。"),
        "边的说明脚注也要在"
    );
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 删陈述_陈述与脚注一起消失_其余不乱() {
    let dir = make_3stmt_node("删陈述甲");
    let kind = delete_stmt(&dir, "删陈述甲", "删陈述甲-s1", "qql2", false).unwrap();
    assert!(kind == SourceKind::AiWritten);
    let node = read_node(&fs::read_to_string(dir.join("删陈述甲.md")).unwrap()).unwrap();
    assert_eq!(node.statements.len(), 2);
    assert!(node.statements.iter().all(|s| s.footnote_id != "删陈述甲-s1"));
    assert!(
        node.footnotes.iter().all(|f| f.id != "删陈述甲-s1"),
        "脚注块一起删，不留孤儿"
    );
    // 其余陈述/脚注 id 不变（具名脚注稳定性）
    assert!(node.statements.iter().any(|s| s.footnote_id == "删陈述甲-s2"));
    assert!(node.statements.iter().any(|s| s.footnote_id == "删陈述甲-s3"));
    assert!(node.footnotes.iter().any(|f| f.id == "删陈述甲-s3"));
    // built 留痕
    assert!(node
        .built
        .iter()
        .any(|b| b.via == "delete_stmt" && b.src.as_deref() == Some("删陈述甲-s1")));
    // roundtrip 幂等
    let out = write_node(&node).unwrap();
    let node2 = read_node(&out).unwrap();
    assert_eq!(write_node(&node2).unwrap(), out);
    // status 不动（改内容是改内容，认可是认可）
    assert_eq!(node.status, STATUS_FORMAL);
    fs::remove_dir_all(&dir).unwrap();
}

#[test]
fn 删陈述_最后一条拒绝() {
    let dir = make_node("删陈述乙");
    let err = delete_stmt(&dir, "删陈述乙", "删陈述乙-s1", "qql2", false).unwrap_err();
    assert!(err.0.contains("至少"), "{err}");
    fs::remove_dir_all(&dir).unwrap();
}

#[test]
#[allow(non_snake_case)] // 中文测试名是项目约定，这里的 AI 是大写缩写
fn 删陈述_AI不删学生的话_手动可以() {
    let dir = make_3stmt_node("删陈述丙");
    let err = delete_stmt(&dir, "删陈述丙", "删陈述丙-s3", "ai", true).unwrap_err();
    assert!(err.0.contains("你自己的话"), "{err}");
    let kind = delete_stmt(&dir, "删陈述丙", "删陈述丙-s3", "qql2", false).unwrap();
    assert!(kind == SourceKind::User);
    fs::remove_dir_all(&dir).unwrap();
}

#[test]
fn 删陈述_目标不存在报错() {
    let dir = make_3stmt_node("删陈述丁");
    let err = delete_stmt(&dir, "删陈述丁", "删陈述丁-s9", "qql2", false).unwrap_err();
    assert!(err.0.contains("没有脚注"), "{err}");
    fs::remove_dir_all(&dir).unwrap();
}

#[test]
fn 建节点_空节点合法且可读回() {
    let dir = make_node("建节点甲");
    let name = create_node(&dir, "全新概念", "qql2").unwrap();
    assert_eq!(name, "全新概念");
    let node = read_node(&fs::read_to_string(dir.join("全新概念.md")).unwrap()).unwrap();
    assert_eq!(node.statements.len(), 0, "空陈述是合法状态（D16）");
    assert_eq!(node.status, STATUS_CANDIDATE);
    assert!(node.built.iter().any(|b| b.via == "create_node"));
    assert!(create_node(&dir, "全新概念", "qql2").is_err(), "同名拒绝");
    fs::remove_dir_all(&dir).unwrap();
}

#[test]
fn 挪陈述_脚注与引文原样搬迁_id不变() {
    let dir = make_3stmt_node("挪陈述甲");
    create_node(&dir, "新家", "qql2").unwrap();
    let kind = move_stmt(&dir, "挪陈述甲", "挪陈述甲-s1", "新家", "qql2").unwrap();
    assert!(kind == SourceKind::AiWritten);
    // 源：少一条，built 留痕
    let src = read_node(&fs::read_to_string(dir.join("挪陈述甲.md")).unwrap()).unwrap();
    assert_eq!(src.statements.len(), 2);
    assert!(src.statements.iter().all(|s| s.footnote_id != "挪陈述甲-s1"));
    assert!(src.built.iter().any(|b| b.via == "move_stmt" && b.src.as_deref() == Some("新家#挪陈述甲-s1")));
    // 目标：原样收到（id 与 kind 不变）
    let dst = read_node(&fs::read_to_string(dir.join("新家.md")).unwrap()).unwrap();
    assert_eq!(dst.statements.len(), 1);
    assert_eq!(dst.statements[0].footnote_id, "挪陈述甲-s1", "脚注 id 稳定");
    assert_eq!(dst.statements[0].text, "AI 有据的第一句。");
    assert!(dst.footnotes.iter().any(|f| f.id == "挪陈述甲-s1" && f.kind == Some(SourceKind::AiWritten)));
    assert!(dst.built.iter().any(|b| b.via == "move_stmt" && b.src.as_deref() == Some("挪陈述甲#挪陈述甲-s1")));
    fs::remove_dir_all(&dir).unwrap();
}

#[test]
fn 挪陈述_源至少留一条_目标不存在_自身拒绝() {
    let dir = make_node("挪陈述乙"); // 只有 1 条陈述
    create_node(&dir, "新家", "qql2").unwrap();
    assert!(move_stmt(&dir, "挪陈述乙", "挪陈述乙-s1", "新家", "qql2")
        .unwrap_err()
        .0
        .contains("至少"));
    assert!(move_stmt(&dir, "挪陈述乙", "挪陈述乙-s1", "不存在的节点", "qql2").is_err());
    assert!(move_stmt(&dir, "挪陈述乙", "挪陈述乙-s1", "挪陈述乙", "qql2").is_err(), "自己挪给自己拒绝");
    fs::remove_dir_all(&dir).unwrap();
}

#[test]
fn 拆陈述_新节点候选_源少一条_双向留痕() {
    let dir = make_3stmt_node("拆陈述甲");
    let nt = split_stmt(&dir, "拆陈述甲", "拆陈述甲-s2", "拆出来的独立概念", "qql2").unwrap();
    assert_eq!(nt, "拆出来的独立概念");
    let src = read_node(&fs::read_to_string(dir.join("拆陈述甲.md")).unwrap()).unwrap();
    assert_eq!(src.statements.len(), 2);
    assert!(src.built.iter().any(|b| b.via == "split_stmt" && b.src.as_deref() == Some("拆出来的独立概念#拆陈述甲-s2")));
    let fresh = read_node(&fs::read_to_string(dir.join("拆出来的独立概念.md")).unwrap()).unwrap();
    assert_eq!(fresh.status, STATUS_CANDIDATE, "新节点候选");
    assert_eq!(fresh.statements.len(), 1);
    assert_eq!(fresh.statements[0].footnote_id, "拆陈述甲-s2", "脚注 id 稳定");
    assert!(fresh.built.iter().any(|b| b.via == "split_stmt" && b.src.as_deref() == Some("拆陈述甲#拆陈述甲-s2")));
    assert!(split_stmt(&dir, "拆陈述甲", "拆陈述甲-s1", "拆出来的独立概念", "qql2").is_err(), "撞名拒绝");
    fs::remove_dir_all(&dir).unwrap();
}

#[test]
fn 删节点_文件与指向它的边连带清理_有学生话拒绝() {
    let dir = make_3stmt_node("删节点甲"); // 里面有 user 陈述
    // 邻居节点带着指向它的边
    let nb = CondenseNode {
        title: "邻居".into(),
        status: STATUS_CANDIDATE.into(),
        srs: Srs::fresh(),
        aliases: Vec::new(),
        srs_stmt: BTreeMap::new(),
        srs_edge: BTreeMap::new(),
        edges: vec![Edge {
            r#type: "Base".into(),
            to: "删节点甲".into(),
            status: "候选".into(),
            note_id: "e-1".into(),
            note_text: "指向它的说明。".into(),
        }],
        built: vec![],
        statements: vec![Statement { text: "邻居的陈述。".into(), footnote_id: "邻居-s1".into() }],
        footnotes: vec![
            Footnote {
                id: "邻居-s1".into(),
                kind: Some(SourceKind::AiWritten),
                at: Some("t".into()),
                by: Some("ai".into()),
                text: String::new(),
                citations: vec![],
                history: vec![],
            },
            Footnote {
                id: "e-1".into(),
                kind: None,
                at: None,
                by: None,
                text: String::new(),
                citations: vec![],
                history: vec![],
            },
        ],
    };
    fs::write(dir.join("邻居.md"), write_node(&nb).unwrap()).unwrap();

    // 有学生的话 → 拒绝
    let err = delete_node(&dir, "删节点甲", "qql2").unwrap_err();
    assert!(err.0.contains("你自己的话"), "{err}");
    assert!(dir.join("删节点甲.md").exists());

    // 换一个没有学生话的节点：建 → 删 → 边连带清
    create_node(&dir, "临时节点", "qql2").unwrap();
    let n = delete_node(&dir, "临时节点", "qql2").unwrap();
    assert_eq!(n, 0, "没有指向它的边");
    assert!(!dir.join("临时节点.md").exists(), "文件已删");
    fs::remove_dir_all(&dir).unwrap();
}

#[test]
fn 埋卡_snooze写入_评分清除_无该字段文件重写字节不变() {
    let dir = make_3stmt_node("埋卡测试");
    let until = snooze(&dir, "埋卡测试").unwrap();
    assert!(until.contains("T"), "时间戳形如 2026-10-17T23:59: {until}");
    let node = read_node(&fs::read_to_string(dir.join("埋卡测试.md")).unwrap()).unwrap();
    assert_eq!(node.srs.snooze.as_deref(), Some(until.as_str()));
    // 落盘文件里有 snooze 行
    let md = fs::read_to_string(dir.join("埋卡测试.md")).unwrap();
    assert!(md.contains("snooze:"), "srs 块带 snooze 字段");
    // 评分（真调度）清掉埋卡
    review(&dir, "埋卡测试", Rating::Good).unwrap();
    let node = read_node(&fs::read_to_string(dir.join("埋卡测试.md")).unwrap()).unwrap();
    assert!(node.srs.snooze.is_none(), "评分 = 调度事件，覆盖埋卡");
    // 无 snooze 的文件重写逐字节不变（老文件零扰动）
    let md2 = fs::read_to_string(dir.join("埋卡测试.md")).unwrap();
    assert_eq!(write_node(&read_node(&md2).unwrap()).unwrap(), md2);
    fs::remove_dir_all(&dir).unwrap();
}

/* ────────────────── D19 细颗粒复习：review_item ────────────────── */

#[test]
fn 细颗粒评分_陈述推进且节点级不受影响() {
    let dir = make_node("细颗粒评分测试");
    // 候选拒绝（与节点级同闸）
    let probe = read_node(&fs::read_to_string(
        dir.join(format!("{}.md", condense::node_file::title_to_filename("细颗粒评分测试"))),
    ).unwrap()).unwrap();
    let sid = probe.statements[0].footnote_id.clone();
    let _eid = probe.edges[0].note_id.clone();

    let err = review_item(&dir, "细颗粒评分测试", &ReviewItem::Statement(sid.clone()), Rating::Good).unwrap_err();
    assert!(err.0.contains("候选"), "候选节点应拒绝细颗粒评分: {}", err.0);

    approve_node(&dir, "细颗粒评分测试").unwrap();
    let (srs, status) = review_item(&dir, "细颗粒评分测试", &ReviewItem::Statement(sid.clone()), Rating::Good).unwrap();
    assert_eq!(status, STATUS_FORMAL);
    assert_eq!(srs.reps, 1.0, "首评「记得」reps=1");
    assert!(srs.due.is_some());

    let back = read_node(&fs::read_to_string(
        dir.join(format!("{}.md", condense::node_file::title_to_filename("细颗粒评分测试"))),
    ).unwrap()).unwrap();
    // 该条有条目且推进；节点级 srs 与另一条陈述/另一条边不产生条目
    assert_eq!(back.srs_stmt.get(&sid).unwrap().reps, 1.0);
    assert_eq!(back.statements.len(), probe.statements.len());
    assert_eq!(back.srs_stmt.len(), 1, "只有评分过的陈述有条目");
    assert!(back.srs_edge.is_empty(), "边未评分不应有条目");
    assert_eq!(back.srs.reps, 0.0, "节点级 srs 不受细颗粒评分影响");
    fs::remove_dir_all(&dir).unwrap();
}

#[test]
fn 细颗粒评分_边说明独立推进_幽灵id拒绝() {
    let dir = make_node("细颗粒边测试");
    approve_node(&dir, "细颗粒边测试").unwrap();
    let probe = read_node(&fs::read_to_string(
        dir.join(format!("{}.md", condense::node_file::title_to_filename("细颗粒边测试"))),
    ).unwrap()).unwrap();
    let eid = probe.edges[1].note_id.clone();

    let (srs, _) = review_item(&dir, "细颗粒边测试", &ReviewItem::Edge(eid.clone()), Rating::Hard).unwrap();
    assert_eq!(srs.reps, 1.0);
    assert_eq!(srs.interval, 1.0, "hard 首评间隔 1 天（调度表：interval<1 → 1.0）");
    assert!((srs.ease - 2.35).abs() < 1e-9, "hard ease 降 0.15");

    let err = review_item(&dir, "细颗粒边测试", &ReviewItem::Edge("e-99".into()), Rating::Good).unwrap_err();
    assert!(err.0.contains("没有边说明"), "幽灵 id 应拒绝: {}", err.0);
    let err2 = review_item(&dir, "细颗粒边测试", &ReviewItem::Statement("ghost-s1".into()), Rating::Good).unwrap_err();
    assert!(err2.0.contains("没有陈述脚注"), "幽灵陈述 id 应拒绝: {}", err2.0);
    fs::remove_dir_all(&dir).unwrap();
}

#[test]
fn 改名_旧名自动进别名() {
    let dir = make_node("改名别名测试");
    approve_node(&dir, "改名别名测试").unwrap();
    rename(&dir, "改名别名测试", "属性透传机制", "qql2").unwrap();
    let back = read_node(&fs::read_to_string(
        dir.join(format!("{}.md", condense::node_file::title_to_filename("属性透传机制"))),
    ).unwrap()).unwrap();
    assert_eq!(back.title, "属性透传机制");
    assert!(back.aliases.contains(&"改名别名测试".to_string()), "旧名应进 aliases");
    fs::remove_dir_all(&dir).unwrap();
}

/* ────────────────── D23：条目级埋卡（跳过一条）────────────────── */

fn load_srs_stmt(dir: &std::path::Path, title: &str, id: &str) -> condense::node_file::Srs {
    let p = dir.join(format!("{}.md", condense::node_file::title_to_filename(title)));
    let n = read_node(&fs::read_to_string(&p).unwrap()).unwrap();
    n.srs_stmt.get(id).cloned().expect("条目级 srs 记录要存在")
}

#[test]
fn 条目级埋卡_只写snooze_不动排期也碰节点级() {
    let dir = make_node("条目埋卡");
    approve_node(&dir, "条目埋卡").unwrap(); // 候选不进复习，先认可
    let n = load(&dir, "条目埋卡");
    let fid = n.statements[0].footnote_id.clone();
    let node_due_before = n.srs.due.clone();

    let until = snooze_item(&dir, "条目埋卡", &ReviewItem::Statement(fid.clone())).unwrap();
    assert!(!until.is_empty(), "要返回埋到几点");

    let srs = load_srs_stmt(&dir, "条目埋卡", &fid);
    assert_eq!(srs.snooze.as_deref(), Some(until.as_str()), "要记埋卡时间");
    assert!(srs.due.is_none(), "埋卡不动排期：due 不该被设出来");
    assert_eq!(srs.reps, 0.0, "埋卡不算复习过一次");

    let n2 = load(&dir, "条目埋卡");
    assert!(n2.srs.snooze.is_none(), "不该碰节点级 snooze（整卡与逐条互不干扰）");
    assert_eq!(n2.srs.due, node_due_before, "节点级 due 也不该动");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 条目级埋卡后评分_snooze被清掉() {
    // 埋卡是临时的：真评分了就说明这一条今天过了，不该再压着
    let dir = make_node("埋卡后评分");
    approve_node(&dir, "埋卡后评分").unwrap();
    let fid = load(&dir, "埋卡后评分").statements[0].footnote_id.clone();

    snooze_item(&dir, "埋卡后评分", &ReviewItem::Statement(fid.clone())).unwrap();
    assert!(load_srs_stmt(&dir, "埋卡后评分", &fid).snooze.is_some());

    review_item(
        &dir,
        "埋卡后评分",
        &ReviewItem::Statement(fid.clone()),
        Rating::Good,
    )
    .unwrap();

    let srs = load_srs_stmt(&dir, "埋卡后评分", &fid);
    assert!(srs.snooze.is_none(), "评分后 snooze 要清空");
    assert!(srs.due.is_some(), "评分要真的排期");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 条目级埋卡_边也能埋_拒绝幽灵id() {
    let dir = make_node("边埋卡");
    approve_node(&dir, "边埋卡").unwrap();
    let eid = load(&dir, "边埋卡").edges[0].note_id.clone();

    let until = snooze_item(&dir, "边埋卡", &ReviewItem::Edge(eid.clone())).unwrap();
    let p = dir.join("边埋卡.md");
    let n = read_node(&fs::read_to_string(&p).unwrap()).unwrap();
    assert_eq!(
        n.srs_edge.get(&eid).and_then(|s| s.snooze.clone()).as_deref(),
        Some(until.as_str()),
        "边说明也要能埋"
    );

    let e = snooze_item(&dir, "边埋卡", &ReviewItem::Statement("e-99".into())).unwrap_err();
    assert!(e.0.contains("没有陈述脚注"), "说清是哪个 id: {}", e.0);
    let e = snooze_item(&dir, "边埋卡", &ReviewItem::Edge("s-1".into())).unwrap_err();
    assert!(e.0.contains("没有边说明"), "说清是哪个 id: {}", e.0);

    // 被拒的一个都不该落盘
    let n = read_node(&fs::read_to_string(&p).unwrap()).unwrap();
    assert_eq!(n.srs_stmt.len(), 0, "幽灵 id 不许建出孤儿调度");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 条目级埋卡_roundtrip幂等() {
    let dir = make_node("埋卡幂等");
    approve_node(&dir, "埋卡幂等").unwrap();
    let fid = load(&dir, "埋卡幂等").statements[0].footnote_id.clone();
    snooze_item(&dir, "埋卡幂等", &ReviewItem::Statement(fid)).unwrap();
    let p = dir.join("埋卡幂等.md");
    let once = fs::read_to_string(&p).unwrap();
    let twice = write_node(&read_node(&once).unwrap()).unwrap();
    assert_eq!(once, twice, "write(read(x)) == x");
    let _ = fs::remove_dir_all(&dir);
}

/* ───────────── v0.9.37 口述去重：新陈述进正文，被覆盖陈述的历史挂成子树 ───────────── */

/// 造一个节点：1 条 AI 陈述（带引文）+ 2 条用户口述，返回 (目录, 三条的脚注 id)。
fn make_three_stmt(title: &str) -> (std::path::PathBuf, String, String, String) {
    let dir = make_node(title);
    let n = read_node(&fs::read_to_string(dir.join(format!("{}.md", condense::node_file::title_to_filename(title)))).unwrap()).unwrap();
    let s1 = n.statements[0].footnote_id.clone();
    let s2 = speak(&dir, title, "甲的理解。", "qql2").unwrap().footnote_id;
    let s3 = speak(&dir, title, "乙的理解。", "qql2").unwrap().footnote_id;
    (dir, s1, s2, s3)
}

/// 取出「真的吸收了」的三元组；幂等分支直接炸（测试里不该走到）
fn absorbed_ok(out: AbsorbOutcome) -> (String, usize, usize) {
    match out {
        AbsorbOutcome::Absorbed { footnote_id, statements, absorbed } => (footnote_id, statements, absorbed),
        AbsorbOutcome::AlreadyAbsorbed => panic!("期望真的吸收了，却是 AlreadyAbsorbed"),
    }
}

fn read_title(dir: &std::path::Path, title: &str) -> CondenseNode {
    let p = dir.join(format!("{}.md", condense::node_file::title_to_filename(title)));
    read_node(&fs::read_to_string(&p).unwrap()).unwrap()
}

#[test]
fn 吸收_新陈述进正文_旧陈述离场_历史挂成子树() {
    let title = "吸收基本";
    let (dir, s1, s2, s3) = make_three_stmt(title);
    let old1 = read_title(&dir, title).statements[0].text.clone();

    let out = absorb(&dir, title, "甲乙两条合成一句更准的话。", &[s1.clone(), s2.clone()], "qql2").unwrap();
    let (fid, statements, absorbed) = absorbed_ok(out);
    assert_eq!(statements, 2, "1 条留存 + 1 条新的");
    assert_eq!(absorbed, 2);

    let n = read_title(&dir, title);
    assert_eq!(n.status, STATUS_YOURS, "自己的话 → 你的");
    // 正文顺序：新陈述站在第一条被吸收陈述的位置上，s3 仍在其后
    assert_eq!(n.statements[0].footnote_id, fid);
    assert_eq!(n.statements[1].footnote_id, s3);
    assert!(!n.statements.iter().any(|s| s.footnote_id == s1 || s.footnote_id == s2), "旧的两条真的没了");
    assert!(!n.footnotes.iter().any(|f| f.id == s1 || f.id == s2), "旧脚注也没了");

    let f = n.footnotes.iter().find(|x| x.id == fid).unwrap();
    assert_eq!(f.kind, Some(SourceKind::User));
    // 子树根 = 被吸收陈述本身（原文一字不差），带旧引文
    assert_eq!(f.history[0].depth, 1);
    assert_eq!(f.history[0].content, old1, "被吸收陈述的原文进子树");
    assert_eq!(f.history[0].kind, SourceKind::AiWritten);
    assert_eq!(f.history[0].citation.as_ref().unwrap().file, "m.md", "旧引文跟着走");
    assert_eq!(f.history[1].depth, 1);
    assert_eq!(f.history[1].content, "甲的理解。");

    // 构建链留痕：via=absorb + 并入了谁
    let b = n.built.last().unwrap();
    assert_eq!(b.via, "absorb");
    assert_eq!(b.targets, vec![fid.clone()]);
    assert!(b.src.as_deref().unwrap().contains(&format!("[^{s1}]")));

    // md 里真的写成了树（前端和人都靠这个读）
    let md = fs::read_to_string(dir.join(format!("{}.md", condense::node_file::title_to_filename(title)))).unwrap();
    assert!(md.contains("↳历史["), "被吸收的历史写成子树：\n{md}");
    assert_eq!(write_node(&n).unwrap(), md, "往返逐字节一致");
}

#[test]
fn 吸收_旧陈述自己的历史整体下移一层() {
    let title = "吸收深树";
    let (dir, s1, _s2, _s3) = make_three_stmt(title);
    // 先让 s1 自己有一条历史（原位替换一次 → 旧版进 depth 0）
    replace(&dir, title, &s1, "s1 的新版。", "qql2", None).unwrap();
    let n0 = read_title(&dir, title);
    assert_eq!(n0.footnotes.iter().find(|f| f.id == s1).unwrap().history[0].depth, 0);

    absorb(&dir, title, "把 s1 概括掉。", &[s1.clone()], "qql2").unwrap();
    let n = read_title(&dir, title);
    let f = n.footnotes.iter().find(|f| f.kind == Some(SourceKind::User) && f.history.len() >= 2).unwrap();
    // 根（被吸收陈述本身）depth 1；它自己的旧版本落在**根的下一层** = 2。
    // 若只 +1，旧版本会跟根同级，读起来像「同时吸了两条」——那是错的。
    let depths: Vec<u8> = f.history.iter().map(|h| h.depth).collect();
    assert_eq!(depths, vec![1, 2], "根 1、根自己的旧版 2：{depths:?}");
    assert_eq!(f.history[0].content, "s1 的新版。", "根是被吸收陈述的当前正文");
    assert_eq!(f.history[1].content, "这是一个陈述。", "它的上一版挂在下一层");
}

#[test]
fn 吸收幂等_重复提交不报错也不重复吸() {
    let title = "吸收幂等";
    let (dir, s1, s2, _s3) = make_three_stmt(title);
    absorb(&dir, title, "合成一句。", &[s1.clone(), s2.clone()], "qql2").unwrap();
    let before = fs::read_to_string(dir.join(format!("{}.md", condense::node_file::title_to_filename(title)))).unwrap();

    // 双击/重发：旧 id 已经不在了，但正文里已经有这句话 → 无操作、不报错
    let again = absorb(&dir, title, "合成一句。", &[s1, s2], "qql2").unwrap();
    assert_eq!(again, AbsorbOutcome::AlreadyAbsorbed);
    let after = fs::read_to_string(dir.join(format!("{}.md", condense::node_file::title_to_filename(title)))).unwrap();
    assert_eq!(before, after, "幂等：文件一个字节都不动");
}

#[test]
fn 吸收_幽灵id报错且不动文件() {
    let title = "吸收幽灵";
    let (dir, s1, _s2, _s3) = make_three_stmt(title);
    let p = dir.join(format!("{}.md", condense::node_file::title_to_filename(title)));
    let before = fs::read_to_string(&p).unwrap();

    let e = absorb(&dir, title, "新话。", &[s1, "不存在的id".into()], "qql2").unwrap_err();
    assert!(e.0.contains("不存在的id"), "报错要点名是哪条：{}", e.0);
    assert_eq!(fs::read_to_string(&p).unwrap(), before, "报错不落盘");

    // 全都不在、正文里也没有这句话 → 也是报错（不是静默成功）
    let e2 = absorb(&dir, title, "新话。", &["不存在".into()], "qql2").unwrap_err();
    assert!(e2.0.contains("已经不在正文里"), "{}", e2.0);
}

#[test]
fn 吸收全部陈述_正文只留新的一条_排期一起清() {
    let title = "吸收全部";
    let (dir, s1, s2, s3) = make_three_stmt(title);
    // 给 s2 造一条陈述级排期，确认吸收会一起清掉（否则留下指向幽灵 id 的排期）
    let p = dir.join(format!("{}.md", condense::node_file::title_to_filename(title)));
    let mut n = read_title(&dir, title);
    n.srs_stmt.insert(s2.clone(), Srs::fresh());
    fs::write(&p, write_node(&n).unwrap()).unwrap();

    let (fid, statements, absorbed) = absorbed_ok(
        absorb(&dir, title, "三句话合成一条。", &[s1, s2.clone(), s3], "qql2").unwrap(),
    );
    assert_eq!(statements, 1);
    assert_eq!(absorbed, 3);

    let n = read_title(&dir, title);
    assert_eq!(n.statements.len(), 1);
    assert_eq!(n.statements[0].footnote_id, fid);
    assert!(n.srs_stmt.is_empty(), "被吸收陈述的排期要一起清");
    // 三条的原文都在子树里（0 条丢失）
    let f = n.footnotes.iter().find(|x| x.id == fid).unwrap();
    let texts: Vec<&str> = f.history.iter().map(|h| h.content.as_str()).collect();
    assert!(texts.contains(&"甲的理解。") && texts.contains(&"乙的理解。"), "{texts:?}");
    assert_eq!(f.history.iter().filter(|h| h.depth == 1).count(), 3, "三条各成一个子树根");
}

/// 并发安全：8 个线程同时给同一个节点口述，一条都不能丢。
///
/// 加写锁之前这是典型的 lost update：所有线程读到同一份 md，各自在内存里
/// 追加一条，然后依次覆盖写回——最后盘上只剩最后一个线程的那一条，
/// 而 8 个请求全都返回 200，成功提示是真的，改动大半是假的。
#[test]
fn 并发口述_八条各写各的_一条都不丢() {
    let dir = std::env::temp_dir().join(format!("condense-conc-{}", std::process::id()));
    let _ = fs::remove_dir_all(&dir);
    fs::create_dir_all(&dir).unwrap();
    let title = "并发节点";
    let p = dir.join(format!("{}.md", condense::node_file::title_to_filename(title)));
    fs::write(
        &p,
        "---\ntitle: 并发节点\nstatus: 正式\nedges: []\nbuilt:\n- {by: ai, at: 2026-10-20T10:00, via: extract, model: m, src: s.md}\n---\n\n# 并发节点\n\n起始陈述。[^c-s1]\n\n<!-- ── 脚注区 ── -->\n\n[^c-s1]: ai_written · 2026-10-20T10:00 · m\n",
    )
    .unwrap();

    let dir = std::sync::Arc::new(dir);
    let mut hs = Vec::new();
    for i in 0..8 {
        let d = std::sync::Arc::clone(&dir);
        hs.push(std::thread::spawn(move || {
            speak(&d, title, &format!("第 {} 条并发陈述。", i), "并发").unwrap();
        }));
    }
    for h in hs {
        h.join().expect("并发线程不能 panic");
    }

    let n = read_title(&dir, title);
    assert_eq!(n.statements.len(), 9, "起始 1 条 + 并发 8 条，一条都不能丢");
    for i in 0..8 {
        assert!(
            n.statements.iter().any(|s| s.text == format!("第 {} 条并发陈述。", i)),
            "第 {i} 条丢了"
        );
    }
    fs::remove_dir_all(std::sync::Arc::try_unwrap(dir).unwrap()).unwrap();
}

/// S171：同一 (type,to) 不能重复加。Agent 批量提案里两条相同，逐条落盘会变成双份。
#[test]
fn 加边_重复的同类同目标要拒绝() {
    let dir = make_node("加边去重");
    make_pointer(&dir, "去重目标", "加边去重");
    add_edge(&dir, "加边去重", "去重目标", "Use", "第一次。", "qql2").unwrap();
    let e = add_edge(&dir, "加边去重", "去重目标", "Use", "第二次。", "qql2").unwrap_err();
    assert!(e.0.contains("已经有"), "得到: {}", e.0);
    let n = load(&dir, "加边去重");
    assert_eq!(
        1,
        n.edges.iter().filter(|e| e.r#type == "Use" && e.to == "去重目标").count(),
        "同类同目标只能一条"
    );
    let _ = fs::remove_dir_all(&dir);
}
