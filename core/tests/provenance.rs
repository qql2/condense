/**
 * S129 · 溯源闭环回归
 *
 * 用户要求：所有 AI 改动与用户手动改动都具备历史可追溯性，陈述和关系都要覆盖。
 * 这里逐条钉死修复后的行为，防止以后新增写路径时又悄悄漏一条：
 *   格式层：老文件幂等 / 新字段 roundtrip / 边脚注历史
 *   写入层：actor 可区分 / 删除留改前 / 认可留事件 / 改名级联 / 撤销不抹历史
 *   AI 侧：建边有出身 / 普通改边旧说明进 history
 */

use std::collections::BTreeMap;
use std::fs;
use std::path::{Path, PathBuf};

use condense::extract::{process_content, run_export, NodeStore};
use condense::node_file::{
    read_node, title_to_filename, write_node, Actor, BuiltEntry, Citation, CondenseNode, Edge,
    Footnote, HistoryEntry, SourceKind, Statement, Srs,
};
use condense::snapshot::{built_json, footnote_json};
use condense::writeback::{
    self, add_edge, approve_node, delete_stmt, edit_edge, import_node, remove_edge, rename, speak,
    KNOWN_VIAS,
};

fn tmp(tag: &str) -> PathBuf {
    let p = std::env::temp_dir().join(format!("condense-s129-{tag}-{}", std::process::id()));
    let _ = fs::remove_dir_all(&p);
    fs::create_dir_all(&p).unwrap();
    p
}

fn load(dir: &Path, title: &str) -> CondenseNode {
    let p = dir.join(format!("{}.md", title_to_filename(title)));
    read_node(&fs::read_to_string(&p).unwrap()).unwrap()
}

/// 造一个带 2 条陈述 + 1 条边的候选节点（AI 提取路径，和真机写盘同款）
fn seed(tag: &str, title: &str) -> PathBuf {
    let dir = tmp(tag);
    let json = format!(
        r#"{{"nodes":[{{"title":"{title}","statements":[
            {{"content":"第一句。","kind":"ai_written","citations":[{{"file":"m.md","line":1,"quote":"第一句。"}}]}},
            {{"content":"第二句。","kind":"ai_written","citations":[{{"file":"m.md","line":2,"quote":"第二句。"}}]}}
        ]}}],"edges":[{{"from":"{title}","to":"邻居甲","type":"Base","note":"甲的关系说明。"}}]}}"#
    );
    let mut store = NodeStore::new();
    process_content(&mut store, "m.md", &json, "deepseek-flash", "t", false).unwrap();
    store.apply_edges();
    for node in store.nodes.values() {
        let p = dir.join(format!("{}.md", title_to_filename(&node.title)));
        fs::write(&p, write_node(node).unwrap()).unwrap();
    }
    dir
}

fn legacy_node() -> CondenseNode {
    CondenseNode {
        title: "老节点".into(),
        status: "正式".into(),
        aliases: Vec::new(),
        srs: Srs::fresh(),
        srs_stmt: BTreeMap::new(),
        srs_edge: BTreeMap::new(),
        edges: vec![Edge {
            r#type: "Child".into(),
            to: "邻居".into(),
            status: "正式".into(),
            note_id: "e-1".into(),
            note_text: "边说明".into(),
        }],
        built: vec![BuiltEntry {
            by: "ai".into(),
            model: Some("deepseek-flash".into()),
            at: "2026-10-13T15:30".into(),
            via: "extract".into(),
            src: Some("m.md".into()),
            targets: vec!["s1".into()],
            actor: None,
            before: None,
            after: None,
        }],
        statements: vec![Statement { text: "一句陈述。".into(), footnote_id: "s1".into() }],
        footnotes: vec![
            Footnote {
                id: "s1".into(),
                kind: Some(SourceKind::AiWritten),
                at: Some("2026-10-13T15:30".into()),
                by: Some("deepseek-flash".into()),
                text: String::new(),
                citations: vec![],
                history: vec![],
            },
            Footnote {
                id: "e-1".into(),
                kind: None,
                at: None,
                by: None,
                text: "边说明".into(),
                citations: vec![],
                history: vec![],
            },
        ],
    }
}

#[test]
fn 老built逐字节幂等_新字段不污染旧文件() {
    let md = write_node(&legacy_node()).unwrap();
    assert!(!md.contains("actor:"), "老格式不该凭空多出新字段");
    assert_eq!(write_node(&read_node(&md).unwrap()).unwrap(), md);
    let n = read_node(&md).unwrap();
    assert!(n.built.iter().all(|b| b.actor.is_none()));
    assert!(n.built.iter().all(|b| b.before.is_none() && b.after.is_none()));
}

#[test]
fn 新字段roundtrip_含会触发引号的文本() {
    let mut n = legacy_node();
    n.built.push(BuiltEntry {
        by: "你".into(),
        model: None,
        at: "2026-11-11T20:00".into(),
        via: "edit_edge".into(),
        src: None,
        targets: vec!["e-1".into()],
        actor: Some(Actor::User),
        before: Some("旧说明 · 带 # 注释, 还有: 冒号".into()),
        after: Some("新说明".into()),
    });
    let md = write_node(&n).unwrap();
    assert!(md.contains("actor: user"));
    let back = read_node(&md).unwrap();
    let b = back.built.last().unwrap();
    assert_eq!(b.actor, Some(Actor::User));
    assert_eq!(b.before.as_deref(), Some("旧说明 · 带 # 注释, 还有: 冒号"));
    assert_eq!(b.after.as_deref(), Some("新说明"));
    assert_eq!(write_node(&back).unwrap(), md, "写→读→写要逐字节稳定");
}

#[test]
fn 边脚注历史roundtrip_关系与陈述共用同一套() {
    let mut n = legacy_node();
    n.footnotes[1].history.push(HistoryEntry {
        kind: SourceKind::User,
        at: "2026-11-11T19:00".into(),
        content: "旧说明：换掉之前的说法".into(),
        citation: None,
        depth: 0,
    });
    let md = write_node(&n).unwrap();
    assert!(md.contains("历史[user · 2026-11-11T19:00]"));
    let back = read_node(&md).unwrap();
    let f = back.footnotes.iter().find(|f| f.id == "e-1").unwrap();
    assert_eq!(f.kind, None, "边脚注仍没有 kind 首行");
    assert_eq!(f.text, "边说明", "历史锚点不该被吞进说明正文");
    assert_eq!(f.history.len(), 1);
    assert_eq!(f.history[0].kind, SourceKind::User);
    assert_eq!(write_node(&back).unwrap(), md);
}

#[test]
fn ai建边有出身_材料与模型都记下() {
    let dir = seed("ai-edge", "AI建边");
    let n = load(&dir, "AI建边");
    let ev = n
        .built
        .iter()
        .find(|b| b.via == "extract_edge")
        .expect("AI 建的边必须有 built 事件");
    assert_eq!(ev.actor, Some(Actor::Ai));
    assert_eq!(ev.src.as_deref(), Some("m.md"));
    assert_eq!(ev.model.as_deref(), Some("deepseek-flash"));
    assert_eq!(ev.targets, vec![n.edges[0].note_id.clone()]);
    assert!(ev.after.as_deref().unwrap().contains("甲的关系说明"));
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn ai与手动各改一次_actor可区分() {
    let dir = seed("actor", "主体区分");
    let note_id = load(&dir, "主体区分").edges[0].note_id.clone();

    {
        let _ai = writeback::actor_scope(Actor::Ai);
        edit_edge(&dir, "主体区分", &note_id, None, Some("AI 改的说明"), "你", None).unwrap();
    }
    {
        let _user = writeback::actor_scope(Actor::User);
        edit_edge(&dir, "主体区分", &note_id, None, Some("我手改的说明"), "你", None).unwrap();
    }
    let n = load(&dir, "主体区分");
    let edits: Vec<_> = n.built.iter().filter(|b| b.via == "edit_edge").collect();
    assert_eq!(edits.len(), 2);
    assert_eq!(edits[0].actor, Some(Actor::Ai));
    assert_eq!(edits[1].actor, Some(Actor::User));
    assert_eq!(edits[0].targets, vec![note_id.clone()], "关系变更要指得到边");
    assert!(edits[1].before.as_deref().unwrap().contains("AI 改的说明"));
    assert!(edits[1].after.as_deref().unwrap().contains("我手改的说明"));
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 普通改边也把旧说明写进history() {
    let dir = seed("edge-hist", "改边历史");
    let note_id = load(&dir, "改边历史").edges[0].note_id.clone();
    let _user = writeback::actor_scope(Actor::User);
    edit_edge(&dir, "改边历史", &note_id, None, Some("新说明"), "你", None).unwrap();
    let n = load(&dir, "改边历史");
    let f = n.footnotes.iter().find(|f| f.id == note_id).unwrap();
    assert_eq!(f.history.len(), 1, "普通改边以前不写 history");
    assert!(f.history[0].content.contains("甲的关系说明"));
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 删陈述与删边都留下改前内容() {
    let dir = seed("delete", "删除留痕");
    let n = load(&dir, "删除留痕");
    let fid = n.statements[0].footnote_id.clone();
    let note_id = n.edges[0].note_id.clone();
    let text = n.statements[0].text.clone();

    delete_stmt(&dir, "删除留痕", &fid, "你", false).unwrap();
    let n = load(&dir, "删除留痕");
    assert!(n.built.last().unwrap().before.as_deref().unwrap().contains(&text));

    remove_edge(&dir, "删除留痕", &note_id, "你").unwrap();
    let n = load(&dir, "删除留痕");
    let b = n.built.last().unwrap();
    assert_eq!(b.via, "remove_edge");
    assert_eq!(b.targets, vec![note_id]);
    assert!(b.before.as_deref().unwrap().contains("邻居甲"));
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 认可留事件_且能追到被转正的关系() {
    let dir = seed("approve", "认可留痕");
    let before = load(&dir, "认可留痕");
    let note_id = before.edges[0].note_id.clone();
    approve_node(&dir, "认可留痕").unwrap();
    let n = load(&dir, "认可留痕");
    let b = n.built.last().unwrap();
    assert_eq!(b.via, "approve");
    assert_eq!(b.actor, Some(Actor::User));
    assert_eq!(b.targets, vec![note_id]);
    assert_eq!(b.before.as_deref(), Some("候选"));
    assert_eq!(b.after.as_deref(), Some("正式"));
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 改名级联在持有关系的那个节点里留痕() {
    let dir = tmp("rename-cascade");
    // 两个节点：被改名的 A，以及持有一条指向 A 的边的 B
    for (title, edge_to) in [("甲A", ""), ("乙B", "甲A")] {
        let edge = if edge_to.is_empty() {
            "".to_string()
        } else {
            format!(
                r#"{{"from":"{title}","to":"{edge_to}","type":"Base","note":"指向甲的关系。"}}"#
            )
        };
        let json = format!(
            r#"{{"nodes":[{{"title":"{title}","statements":[{{"content":"一句。","kind":"ai_written","citations":[{{"file":"m.md","line":1,"quote":"一句。"}}]}}]}}],"edges":[{edge}]}}"#
        );
        let mut store = NodeStore::new();
        process_content(&mut store, "m.md", &json, "deepseek-flash", "t", false).unwrap();
        store.apply_edges();
        for node in store.nodes.values() {
            let p = dir.join(format!("{}.md", title_to_filename(&node.title)));
            fs::write(&p, write_node(node).unwrap()).unwrap();
        }
    }
    let b_note = load(&dir, "乙B").edges[0].note_id.clone();
    let _user = writeback::actor_scope(Actor::User);
    rename(&dir, "甲A", "甲A2", "你").unwrap();
    let n = load(&dir, "乙B");
    let ev = n
        .built
        .iter()
        .find(|b| b.via == "rename_cascade")
        .expect("级联改掉的 e.to 也要在被改的节点里留痕");
    assert_eq!(ev.targets, vec![b_note]);
    assert_eq!(ev.before.as_deref(), Some("甲A"));
    assert_eq!(ev.after.as_deref(), Some("甲A2"));
    assert_eq!(n.edges[0].to, "甲A2");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 撤销材料贡献不抹掉extract历史() {
    let json = r#"{"nodes":[{"title":"撤销测试","statements":[
        {"content":"旧版陈述。","kind":"ai_written","citations":[{"file":"m.md","line":1,"quote":"旧版陈述。"}]}
    ]}],"edges":[{"from":"撤销测试","to":"邻居","type":"Base","note":"一条边。"}]}"#;
    let mut store = NodeStore::new();
    process_content(&mut store, "m.md", json, "deepseek-flash", "t", false).unwrap();
    store.apply_edges(); // 留一条边，节点才不会被「撤空即删」清掉
    let key = store.nodes.keys().next().unwrap().clone();
    store.revoke_source("m.md");
    let n = store.nodes.get(&key).expect("节点不该被删掉");
    assert!(
        n.built.iter().any(|b| b.via == "extract"),
        "老实现 retain 掉 extract 事件，等于撤销动作抹掉了构建史"
    );
    let ev = n.built.iter().find(|b| b.via == "revoke_source").unwrap();
    assert_eq!(ev.actor, Some(Actor::Ai));
    assert!(ev.before.as_deref().unwrap().contains("旧版陈述"));
    assert!(n.statements.is_empty());
}

#[test]
fn 新增关系也记事件_导入路径之外无漏网() {
    let dir = seed("add-edge", "加关系");
    let _user = writeback::actor_scope(Actor::User);
    // 目标节点必须存在
    let target = CondenseNode {
        title: "邻居乙".into(),
        status: "候选".into(),
        ..legacy_node()
    };
    fs::write(
        dir.join(format!("{}.md", title_to_filename("邻居乙"))),
        write_node(&target).unwrap(),
    )
    .unwrap();
    let r = add_edge(&dir, "加关系", "邻居乙", "Use", "用到邻居乙", "你").unwrap();
    let new_id = match r {
        condense::writeback::EdgeOutcome::Added { note_id } => note_id,
        _ => panic!("加边应返回 Added"),
    };
    let n = load(&dir, "加关系");
    let ev = n.built.last().unwrap();
    assert_eq!(ev.via, "add_edge");
    assert_eq!(ev.actor, Some(Actor::User));
    assert_eq!(ev.targets, vec![new_id]);
    assert!(ev.after.as_deref().unwrap().contains("用到邻居乙"));
    let _ = fs::remove_dir_all(&dir);
}

/* ────────────── S130：该进内核的东西，以及「只有一份」的数据形状 ────────────── */

#[test]
fn built_json字段清单只有一份() {
    let b = BuiltEntry {
        by: "你".into(),
        model: None,
        at: "2026-11-11T20:00".into(),
        via: "edit_edge".into(),
        src: None,
        targets: vec!["e-1".into(), "e-2".into()],
        actor: Some(Actor::User),
        before: Some("旧".into()),
        after: Some("新".into()),
    };
    assert_eq!(
        built_json(&b),
        r#"{"by":"你","model":null,"at":"2026-11-11T20:00","via":"edit_edge","src":null,"targets":["e-1","e-2"],"actor":"user","before":"旧","after":"新"}"#
    );
}

#[test]
fn footnote_json与快照同构() {
    let f = Footnote {
        id: "s1".into(),
        kind: Some(SourceKind::User),
        at: Some("2026-11-11T20:00".into()),
        by: Some("me".into()),
        text: "原话".into(),
        citations: vec![Citation { file: "m.md".into(), line: 2, quote: "引文".into() }],
        history: vec![HistoryEntry {
            kind: SourceKind::AiWritten,
            at: "2026-11-10T10:00".into(),
            content: "旧".into(),
            citation: None,
            depth: 1,
        }],
    };
    assert_eq!(
        footnote_json(&f),
        r#"{"id":"s1","kind":"user","at":"2026-11-11T20:00","by":"me","text":"原话","citations":[{"file":"m.md","line":2,"quote":"引文"}],"history":[{"kind":"ai_written","at":"2026-11-10T10:00","content":"旧","citation":null,"depth":1}]}"#
    );
}

#[test]
fn 导入走内核_留痕且拒绝同名() {
    let dir = tmp("import");
    let md = write_node(&legacy_node()).unwrap();
    let title = import_node(&dir, &md, "你").unwrap();
    assert_eq!(title, "老节点");
    let n = load(&dir, "老节点");
    let b = n.built.last().unwrap();
    assert_eq!(b.via, "import_node");
    assert_eq!(b.actor, Some(Actor::User));
    assert_eq!(b.after.as_deref(), Some("老节点"));
    // 规范化写回后仍然幂等
    assert_eq!(
        fs::read_to_string(dir.join(format!("{}.md", title_to_filename("老节点")))).unwrap(),
        write_node(&n).unwrap()
    );
    assert!(import_node(&dir, &md, "你").is_err(), "同名必须拒绝");
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 读节点原文用内核的文件名规则_不存在就报错() {
    let dir = seed("node-md", "原文节点");
    let md = writeback::node_markdown(&dir, "原文节点").unwrap();
    assert!(md.starts_with("---"), "应是完整 frontmatter：{md}");
    assert!(md.contains("title: 原文节点"));
    assert!(writeback::node_markdown(&dir, "没有这个").is_err());
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 补别名是并集_跳过标题重复与空串_且幂等不记假账() {
    let dir = tmp("alias");
    let md = write_node(&legacy_node()).unwrap();
    import_node(&dir, &md, "你").unwrap();

    let got = writeback::set_aliases(
        &dir,
        "老节点",
        &["旧称".to_string(), "老节点".to_string(), "旧称".to_string(), "  ".to_string()],
        "你",
    )
    .unwrap();
    assert_eq!(got, vec!["旧称".to_string()]);
    let n = load(&dir, "老节点");
    assert_eq!(n.aliases, vec!["旧称".to_string()]);
    assert_eq!(n.built.last().unwrap().via, "alias");

    // 重复提交同一批：别名不变，**不再记一笔账**（否则构建历史里全是空动作）
    let before = n.built.len();
    let again = writeback::set_aliases(&dir, "老节点", &["旧称".to_string()], "你").unwrap();
    assert_eq!(again, vec!["旧称".to_string()]);
    assert_eq!(load(&dir, "老节点").built.len(), before);
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn 口述落款用调用方的by_不再硬编码user() {
    let dir = seed("speak-by", "口述落款");
    let _u = writeback::actor_scope(Actor::User);
    speak(&dir, "口述落款", "我自己的话。", "qql1").unwrap();
    let n = load(&dir, "口述落款");
    let b = n
        .built
        .iter()
        .rev()
        .find(|b| b.via == "speak")
        .expect("口述必须留事件");
    assert_eq!(b.by, "qql1", "落款应是调用方给的，不是硬编码的 user");
    assert_eq!(b.actor, Some(Actor::User));
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn via受控清单无重复且覆盖已知动作() {
    let mut seen = std::collections::HashSet::new();
    for v in KNOWN_VIAS {
        assert!(seen.insert(*v), "via 重复登记：{v}");
    }
    for v in [
        "extract",
        "extract_edge",
        "speak",
        "absorb",
        "replace",
        "merge",
        "delete_stmt",
        "add_edge",
        "remove_edge",
        "edit_edge",
        "approve",
        "rename",
        "rename_cascade",
        "import_node",
        "alias",
        "sync_merge",
        "revoke_source",
        "revoke_edges",
    ] {
        assert!(KNOWN_VIAS.contains(&v), "via 漏登记：{v}");
    }
}

#[test]
fn 网页导出与手机快照共用同一份字段清单() {
    let dir = seed("export", "导出节点");
    let out = dir.join("graph.json");
    run_export(&dir, &dir, &out).unwrap();
    let json = fs::read_to_string(&out).unwrap();
    // AI 建边的三个 S129 字段必须出现在 Web 导出里（它和快照调的是同一个函数）
    assert!(json.contains(r#""via":"extract_edge""#));
    assert!(json.contains(r#""actor":"ai""#));
    assert!(json.contains(r#""before":"#) || json.contains(r#""after":"#));
    let _ = fs::remove_dir_all(&dir);
}
