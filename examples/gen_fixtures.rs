/**
 * 生成 Rust ↔ Kotlin 的**共享 fixture**（`tests/fixtures/node_*.md`）。
 *
 *     cargo run --example gen_fixtures
 *
 * 为什么需要它：`node_file` 有两份实现（Rust 与 Android Kotlin）。同一份 md，
 * 一份读出 3 条陈述、另一份读出 4 条，谁都不报错，但用户的手机和电脑显示的是
 * 两个知识库。单元测试证明不了这件事——它只证明「我按我以为的规则实现了」。
 *
 * 所以用 Rust 的 `write_node` 生成 canonical 文件，两边各自跑 `read → write`，
 * 都必须逐字节还原。**任何一边改了格式规则，另一边立刻红。**
 *
 * 为什么不让手写：手写出来的「我以为的格式」很可能是错的，而错的那份一旦进仓库，
 * 就变成「测试认可的错误格式」。生成出来的文件天然是 Rust 的 canonical 输出。
 *
 * 生成前自己先验一遍「读→写→读→写」逐字节相等，不相等直接 panic，
 * 绝不把不自洽的 fixture 落盘。
 */
use condense::node_file::{
    read_node, write_node, BuiltEntry, Citation, CondenseNode, Edge, Footnote, HistoryEntry,
    SourceKind, Statement, Srs,
};
use std::collections::BTreeMap;
use std::path::Path;

fn st(text: &str, id: &str) -> Statement {
    Statement {
        text: text.to_string(),
        footnote_id: id.to_string(),
    }
}

fn cit(file: &str, line: usize, quote: &str) -> Citation {
    Citation {
        file: file.to_string(),
        line,
        quote: quote.to_string(),
    }
}

fn base(title: &str, status: &str) -> CondenseNode {
    CondenseNode {
        title: title.to_string(),
        status: status.to_string(),
        aliases: Vec::new(),
        srs: Srs {
            due: None,
            snooze: None,
            interval: 0.0,
            ease: 2.5,
            reps: 0.0,
        },
        srs_stmt: BTreeMap::new(),
        srs_edge: BTreeMap::new(),
        edges: Vec::new(),
        built: Vec::new(),
        statements: Vec::new(),
        footnotes: Vec::new(),
    }
}

/** 基础形状：多句陈述、多行引文、一条边、built 带 targets。最像真实语料。 */
fn f_basic() -> CondenseNode {
    let mut n = base("NRSDK 的 Raycast 交点检测", "候选");
    n.statements = vec![
        st(
            "Raycast 用于查找与虚拟几何体的交点。",
            "nrsdk的raycast交点检测-s1",
        ),
        st(
            "交点结果可以用于放置物体或做遮挡判断。",
            "nrsdk的raycast交点检测-s2",
        ),
    ];
    n.footnotes = vec![
        Footnote {
            id: "nrsdk的raycast交点检测-s1".into(),
            kind: Some(SourceKind::AiWritten),
            at: Some("2026-10-22T21:32".into()),
            by: Some("deepseek-flash".into()),
            text: "问「NRSDK 的 Raycast 用来查找与什么对象的交点？」".into(),
            citations: vec![cit(
                "Overview.md",
                16,
                "- How to use Raycast to find intersections with virtual geometry",
            )],
            history: Vec::new(),
        },
        Footnote {
            id: "nrsdk的raycast交点检测-s2".into(),
            kind: Some(SourceKind::AiInferred),
            at: Some("2026-10-22T21:33".into()),
            by: Some("deepseek-flash".into()),
            text: String::new(),
            // 多行引文：写出去是两行 `> `，读回来必须用 \n 拼成一个 quote
            citations: vec![cit(
                "PlaneDetector.md",
                42,
                "Placement requires a plane.\nUse the hit pose to align the object.",
            )],
            history: Vec::new(),
        },
        Footnote {
            id: "e-plane".into(),
            kind: None,
            at: None,
            by: None,
            text: "两者都在求解「平面在哪」：一个给点，一个给区域。".into(),
            citations: Vec::new(),
            history: Vec::new(),
        },
    ];
    n.edges = vec![Edge {
        r#type: "Related".into(),
        to: "NRSDK 的 PlaneDetector".into(),
        status: "候选".into(),
        note_id: "e-plane".into(),
        note_text: String::new(), // 读的时候从脚注回填，写的时候不用
    }];
    n.built = vec![BuiltEntry {
        by: "ai".into(),
        model: Some("deepseek-flash".into()),
        at: "2026-10-22T21:32".into(),
        via: "extract".into(),
        src: Some("Overview.md".into()),
        targets: vec![
            "nrsdk的raycast交点检测-s1".into(),
            "nrsdk的raycast交点检测-s2".into(),
        ],
        actor: None, before: None, after: None,
    }];
    n
}

/** 历史树：depth 0/1/2 + 历史项自己的引文。真实语料还没有这种形状，全靠它兜住。 */
fn f_history() -> CondenseNode {
    let mut n = base("ref() 的读写触发", "正式");
    n.statements = vec![st(
        "ref 的 getter 会追踪依赖，setter 会触发更新。",
        "ref-s1",
    )];
    n.footnotes = vec![Footnote {
        id: "ref-s1".into(),
        kind: Some(SourceKind::User),
        at: Some("2026-10-27T09:10".into()),
        by: Some("me".into()),
        text: "原话「读的时候记一笔，写的时候通知」。".into(),
        citations: vec![cit("04-官方-响应式基础.md", 118, "track() / trigger()")],
        history: vec![
            HistoryEntry {
                kind: SourceKind::AiWritten,
                at: "2026-10-20T11:02".into(),
                content: "ref 把值包装成带 getter/setter 的对象。".into(),
                citation: Some(cit("04-官方-响应式基础.md", 90, "ref() 返回一个响应式对象")),
                depth: 0,
            },
            HistoryEntry {
                kind: SourceKind::AiInferred,
                at: "2026-10-21T08:30".into(),
                content: "依赖收集发生在渲染期间。".into(),
                citation: None,
                depth: 1,
            },
            HistoryEntry {
                kind: SourceKind::Fused,
                at: "2026-10-22T19:45".into(),
                content: "两处说法合并：追踪发生在 getter，触发发生在 setter。".into(),
                citation: Some(cit("04-官方-响应式基础.md", 121, "setter 里调用 trigger")),
                depth: 2,
            },
            HistoryEntry {
                kind: SourceKind::User,
                at: "2026-10-27T09:10".into(),
                content: "我用自己的话说了一遍。".into(),
                citation: None,
                depth: 0,
            },
        ],
    }];
    n
}

/** 元数据：aliases / snooze / srs_stmt / srs_edge / 无边。 */
fn f_meta() -> CondenseNode {
    let mut n = base("虚拟 DOM", "你的");
    n.aliases = vec!["virtual dom".into(), "vdom".into()];
    n.srs = Srs {
        due: Some("2026-10-30".into()), // 裸日期 → 写出时必须加引号
        snooze: Some("2026-11-02T08:00".into()),
        interval: 3.5,
        ease: 2.36,
        reps: 4.0,
    };
    n.statements = vec![st("虚拟 DOM 是真实 DOM 的轻量描述。", "vdom-s1")];
    n.footnotes = vec![Footnote {
        id: "vdom-s1".into(),
        kind: Some(SourceKind::AiWritten),
        at: Some("2026-10-18T14:00".into()),
        by: Some("deepseek-flash".into()),
        text: String::new(),
        citations: vec![cit("05-渲染机制.md", 7, "virtual DOM 是 UI 的 JS 对象表示")],
        history: Vec::new(),
    }];
    n.srs_stmt.insert(
        "vdom-s1".into(),
        Srs {
            due: Some("2026-10-29".into()),
            snooze: None,
            interval: 1.0,
            ease: 2.5,
            reps: 1.0,
        },
    );
    n.srs_edge.insert(
        "e-dom".into(),
        Srs {
            due: Some("2026-11-05".into()),
            snooze: None,
            interval: 0.0,
            ease: 2.5,
            reps: 0.0,
        },
    );
    n
}

/** 需要引号的边界：title 含 ": "、alias 以 `#` 开头、脚注正文含 `, `。 */
fn f_quoting() -> CondenseNode {
    let mut n = base("观测: 空间计算的输入", "候选");
    n.aliases = vec!["#1 优先".into()];
    n.statements = vec![st("输入的维度决定了可用的交互。", "obs-s1")];
    n.footnotes = vec![Footnote {
        id: "obs-s1".into(),
        kind: Some(SourceKind::AiInferred),
        at: Some("2026-10-24T10:00".into()),
        by: Some("deepseek-flash".into()),
        text: "说明：视线，手势, 头部姿态都算输入。".into(),
        citations: vec![cit("03-交互.md", 5, "gaze, gesture, head pose")],
        history: Vec::new(),
    }];
    n
}

/** 多行边说明 + 空引文（`> ` 只有前缀没有内容）。 */
fn f_edge_multiline() -> CondenseNode {
    let mut n = base("依赖追踪的响应式系统", "候选");
    n.statements = vec![st("依赖追踪是 ref 与 reactive 的共同地基。", "dep-s1")];
    n.footnotes = vec![
        Footnote {
            id: "dep-s1".into(),
            kind: Some(SourceKind::AiWritten),
            at: Some("2026-10-19T16:20".into()),
            by: Some("deepseek-flash".into()),
            text: String::new(),
            citations: vec![cit("04-官方-响应式基础.md", 33, "")],
            history: Vec::new(),
        },
        Footnote {
            id: "e-ref".into(),
            kind: None,
            at: None,
            by: None,
            text: "ref 是它的一个入口。\nreactive 是另一个入口。".into(),
            citations: Vec::new(),
            history: Vec::new(),
        },
    ];
    n.edges = vec![Edge {
        r#type: "Base".into(),
        to: "ref() 的读写触发".into(),
        status: "正式".into(),
        note_id: "e-ref".into(),
        note_text: String::new(),
    }];
    n
}

fn main() {
    let dir = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/fixtures");
    std::fs::create_dir_all(&dir).unwrap();

    let cases: Vec<(&str, CondenseNode)> = vec![
        ("node_basic.md", f_basic()),
        ("node_history.md", f_history()),
        ("node_meta.md", f_meta()),
        ("node_quoting.md", f_quoting()),
        ("node_edge_multiline.md", f_edge_multiline()),
    ];

    for (name, node) in cases {
        let md = write_node(&node).expect("write");
        // 落盘前自检：读回来再写，必须逐字节相等（否则 fixture 本身不自洽）
        let back = read_node(&md).expect("read back");
        let md2 = write_node(&back).expect("write back");
        assert_eq!(md, md2, "{name} 读→写不是恒等的，拒绝落盘");
        // 字段级自检：写回去的 title 必须等于原来
        assert_eq!(back.title, node.title);

        let p = dir.join(name);
        std::fs::write(&p, &md).unwrap();
        println!("写 {} ({} 字节)", p.display(), md.len());
    }
}
