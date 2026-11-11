/**
 * P0-2 验收测试（cargo test，零依赖）
 *
 * 从 tests/node_file.test.ts 逐条移植，覆盖 task_plan「做完怎么算」：
 *   1. 从 P0-1 探针真实数据写出节点文件，读回拆出每句依据与历史
 *   2. 写→读→写 roundtrip 逐字节相等（幂等）
 *   3. 中间插句 + 新脚注，其余脚注不乱（具名脚注的意义）
 *   4. 引文逐字校验（对 scripts/fixtures/corpus_vue/，即探针当时跑的那批语料）
 *   5. 手改容错：块式 edges、你的理解（含历史与原话）
 *   6. 报错路径：缺脚注、双标记、无法识别行、孤儿脚注
 */

use std::fs;
use std::path::PathBuf;

use condense::json_mini::parse_json;
use condense::node_file::{
    plan_filenames, read_node, title_to_filename, validate_citations, write_node, BuiltEntry,
    Citation, CondenseNode, Edge, Footnote, NodeFileError, SourceKind, Statement, Srs,
};

fn root() -> PathBuf {
    // S12 拆 workspace 后 CARGO_MANIFEST_DIR 是 core/，而语料在仓库根（scripts/）。
    // 上跳一级而不是写死绝对路径：换机器、换 worktree 都还能跑。
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .parent()
        .expect("core/ 的上一级就是仓库根")
        .to_path_buf()
}
/// 引文校验的原材料根目录。
///
/// 用 P0-1 探针当时跑的那 5 份 fixture 语料，不是 data/raw/——
/// 后者是生产语料库，会被后续任务整体换掉（P2-1 就换成了 25 篇官方文档并去掉
/// 数字前缀），行号和文件名一变，P0-2 的引文校验就跟着挂。
/// 测试不该依赖会一直变的目录：它验的是「引文对得上原文」这条逻辑，不是语料本身。
fn raw_root() -> PathBuf {
    root().join("scripts").join("fixtures").join("corpus_vue")
}

fn expect_err<T: std::fmt::Debug>(r: Result<T, NodeFileError>) -> String {
    match r {
        Ok(v) => panic!("期望报错，却得到 Ok({:?})", v),
        Err(e) => e.0,
    }
}

/// 从 P0-1 探针输出构造 ref() 节点（真实提取数据，非手造）
fn real_ref_node() -> CondenseNode {
    let probe_path = root().join("scripts/out/p01_ds64k_full.json");
    let text = fs::read_to_string(&probe_path).expect("读探针输出");
    let probe = parse_json(&text).expect("解析探针 JSON");

    let calls = probe.get("calls").and_then(|v| v.as_arr()).expect("calls");
    let call = calls
        .iter()
        .find(|c| {
            c.get("file")
                .and_then(|v| v.as_str())
                .is_some_and(|s| s.starts_with("04"))
                && c.get("round").and_then(|v| v.as_i64()) == Some(1)
        })
        .expect("找到 04 / round 1 的调用");

    let nodes = call
        .get("extraction")
        .and_then(|e| e.get("nodes"))
        .and_then(|v| v.as_arr())
        .expect("nodes");
    let ext = nodes
        .iter()
        .find(|n| n.get("title").and_then(|v| v.as_str()) == Some("ref()"))
        .expect("找到 ref() 节点");

    let at = "2026-10-13T15:30";
    let stmts = ext
        .get("statements")
        .and_then(|v| v.as_arr())
        .expect("statements");

    let mut footnotes: Vec<Footnote> = Vec::new();
    let mut statements: Vec<Statement> = Vec::new();
    for (i, s) in stmts.iter().enumerate() {
        let id = format!("ref-s{}", i + 1);
        let kind = SourceKind::parse(s.get("kind").and_then(|v| v.as_str()).expect("kind"))
            .expect("kind 合法");
        let citations: Vec<Citation> = s
            .get("citations")
            .and_then(|v| v.as_arr())
            .unwrap_or(&[])
            .iter()
            .map(|c| Citation {
                file: c.get("file").and_then(|v| v.as_str()).expect("file").to_string(),
                line: c.get("line").and_then(|v| v.as_i64()).expect("line") as usize,
                quote: c.get("quote").and_then(|v| v.as_str()).expect("quote").to_string(),
            })
            .collect();
        footnotes.push(Footnote {
            id: id.clone(),
            kind: Some(kind),
            at: Some(at.to_string()),
            by: Some("deepseek-flash".to_string()),
            text: String::new(),
            citations,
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

    CondenseNode {
        title: "ref()".to_string(),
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
            model: Some("deepseek-flash".to_string()),
            at: at.to_string(),
            via: "extract".to_string(),
            src: Some(call.get("file").and_then(|v| v.as_str()).expect("file").to_string()),
            actor: None, before: None, after: None,
        }],
        statements,
        footnotes,
    }
}

#[test]
fn 写读每句的_kind_引文历史完整拆出() {
    let node = real_ref_node();
    let md = write_node(&node).unwrap();
    let back = read_node(&md).unwrap();
    assert_eq!(back.title, "ref()");
    assert_eq!(back.status, "候选");
    assert_eq!(back.statements.len(), 5);
    // 每句都有引文，引文含 file/line/quote
    for st in &back.statements {
        let f = back
            .footnotes
            .iter()
            .find(|f| f.id == st.footnote_id)
            .expect("脚注存在");
        assert_eq!(f.kind, Some(SourceKind::AiWritten));
        assert_eq!(f.by.as_deref(), Some("deepseek-flash"));
        assert!(!f.citations.is_empty());
        assert!(f.citations[0].file.starts_with("04-官方-响应式基础.md"));
        assert!(f.citations[0].quote.chars().count() > 10);
    }
    // 边说明从脚注解析回来
    assert_eq!(back.edges.len(), 1);
    assert_eq!(back.edges[0].note_id, "e-base");
    assert!(back.edges[0].note_text.contains("依赖追踪"));
    // built 历史回读
    assert_eq!(back.built[0].model.as_deref(), Some("deepseek-flash"));
    assert_eq!(back.built[0].via, "extract");
}

#[test]
fn roundtrip_幂等_写读写逐字节相等() {
    let md1 = write_node(&real_ref_node()).unwrap();
    let md2 = write_node(&read_node(&md1).unwrap()).unwrap();
    assert_eq!(md2, md1);
}

#[test]
fn 中间插句和新脚注_其余脚注不乱() {
    let mut node = real_ref_node();
    let before = read_node(&write_node(&node).unwrap()).unwrap();
    node.statements.insert(
        2,
        Statement {
            text: "在组合式 API 中，`ref()` 接收任意类型的值。".to_string(),
            footnote_id: "ref-new".to_string(),
        },
    );
    node.footnotes.push(Footnote {
        id: "ref-new".to_string(),
        kind: Some(SourceKind::AiInferred),
        at: Some("2026-10-14T09:20".to_string()),
        by: Some("deepseek-flash".to_string()),
        text: String::new(),
        citations: Vec::new(),
        history: Vec::new(),
    });
    let md = write_node(&node).unwrap();
    let back = read_node(&md).unwrap();
    assert_eq!(back.statements[2].footnote_id, "ref-new"); // 插进去了
    assert_eq!(back.statements.len(), 6);
    // 原有脚注逐个完好：id、kind、引文 quote 一字不差
    for old in &before.footnotes {
        let now = back
            .footnotes
            .iter()
            .find(|f| f.id == old.id)
            .unwrap_or_else(|| panic!("脚注 {} 丢了", old.id));
        assert_eq!(now.citations, old.citations, "脚注 {} 引文被搅乱", old.id);
        assert_eq!(now.kind, old.kind);
        assert_eq!(now.at, old.at);
    }
    // 再来一轮 roundtrip 确认插入后的文件也幂等
    assert_eq!(write_node(&read_node(&md).unwrap()).unwrap(), md);
}

#[test]
fn 引文校验_真实数据全过_改一个字立刻抓出() {
    let ok = validate_citations(&real_ref_node(), &raw_root());
    assert!(ok.ok, "真实数据应全部命中，实际: {:?}", ok.errors);
    assert!(ok.errors.is_empty());

    let mut bad = real_ref_node();
    bad.footnotes[0].citations[0].quote = "这句引文是编造的，原文没有".to_string();
    let res = validate_citations(&bad, &raw_root());
    assert!(!res.ok);
    assert!(res.errors[0].contains("04-官方-响应式基础.md"));
}

#[test]
fn 手改容错_块式_edges_也能读() {
    let md = "---\ntitle: 响应式对象\nstatus: 正式\nedges:\n  - type: Child\n    to: vue\n    status: 正式\n    note: [^e-child]\n---\n\n# 响应式对象\n\n响应式对象是 Vue 用来追踪数据变化的数据结构。[^resp-def]\n\n<!-- ── 脚注区：正文不显示，点角标才展开 ── -->\n\n[^resp-def]: ai_written · 2026-09-23T13:24 · deepseek-flash\n     依据《04-官方-响应式基础.md:272》\n     > Ref 可以持有任何类型的值，包括深层嵌套的对象、数组或者 JavaScript 内置的数据结构，比如 `Map`。\n\n[^e-child]: 响应式对象是 Vue 的子概念之一\n";
    let node = read_node(md).unwrap();
    assert_eq!(node.edges[0].r#type, "Child");
    assert_eq!(node.edges[0].to, "vue");
    assert_eq!(node.edges[0].note_text, "响应式对象是 Vue 的子概念之一");
    let rt = write_node(&read_node(&write_node(&node).unwrap()).unwrap()).unwrap();
    assert!(rt.starts_with("---"));
}

#[test]
fn 你的理解加历史加原话_user_覆盖场景完整解析() {
    let md = "---\ntitle: ref()\nstatus: 你的\nsrs: {due: 2026-10-16, interval: 3, ease: 2.5, reps: 2}\nedges: []\nbuilt:\n- {by: ai, model: deepseek-flash, at: 2026-10-13T15:30, via: extract, src: 04-官方-响应式基础.md}\n- {by: user, at: 2026-10-14T01:58, via: speak}\n---\n\n# ref()\n\n声明响应式状态就用 ref，模板里不用 .value。[^ref-main]\n\n<!-- ── 脚注区：正文不显示，点角标才展开 ── -->\n\n[^ref-main]: user · 2026-10-14T01:58 · qql2\n     原话「声明响应式状态就用 ref，模板里不用 .value」\n     历史[ai_written · 2026-10-13T15:30]: 由于 reactive() 存在诸多限制，官方建议把 ref() 作为声明响应式状态的主要 API。\n     依据《04-官方-响应式基础.md:417》\n     > 由于这些限制，我们建议使用 `ref()` 作为声明响应式状态的主要 API。\n";
    let node = read_node(md).unwrap();
    assert_eq!(node.status, "你的");
    assert_eq!(node.footnotes[0].kind, Some(SourceKind::User));
    assert_eq!(node.footnotes[0].by.as_deref(), Some("qql2"));
    assert!(node.footnotes[0].text.starts_with("原话「"));
    assert_eq!(node.footnotes[0].history.len(), 1);
    assert_eq!(node.footnotes[0].history[0].kind, SourceKind::AiWritten);
    assert!(node.footnotes[0].history[0]
        .citation
        .as_ref()
        .unwrap()
        .quote
        .contains("建议使用"));
    assert_eq!(node.built.len(), 2);
    assert_eq!(node.built[1].via, "speak");
    // 校验：历史依据也要逐字对上
    let v = validate_citations(&node, &raw_root());
    assert!(v.ok, "历史依据应命中，实际: {:?}", v.errors);
    assert_eq!(
        write_node(&read_node(&write_node(&node).unwrap()).unwrap()).unwrap(),
        write_node(&node).unwrap()
    );
}

#[test]
fn 报错路径_缺脚注_双标记_无法识别行_孤儿脚注() {
    // 缺脚注（陈述引用的 ref-s1 没了）
    let mut n1 = real_ref_node();
    n1.footnotes.retain(|f| f.id != "ref-s1");
    assert!(expect_err(write_node(&n1)).contains("缺失或无 kind"));

    // 孤儿脚注（writer 只输出被引用的脚注，孤儿只能从手写/损坏文件进来——字符串注入测 reader）
    let md_orphan = format!(
        "{}\n[^ref-orphan]: ai_inferred · 2026-01-01 · m\n     无依据\n",
        write_node(&real_ref_node()).unwrap()
    );
    assert!(expect_err(read_node(&md_orphan)).contains("孤儿脚注"));

    // 双标记
    let base = write_node(&real_ref_node()).unwrap();
    let md2: String = base
        .split('\n')
        .map(|l| {
            if l.ends_with("[^ref-s3]") {
                "模板里[^extra]用 ref 不用 .value。[^ref-s3]".to_string()
            } else {
                l.to_string()
            }
        })
        .collect::<Vec<_>>()
        .join("\n");
    assert!(expect_err(read_node(&md2)).contains("只能有一个句尾脚注"));

    // 无法识别行
    let md3 = base.replace("# ref()", "# ref()\n随手写的一句话");
    assert!(expect_err(read_node(&md3)).contains("无法识别的行"));
}

/* ────────────────── 文件名净化（B1）：title 不可信，落盘必须净化 ────────────────── */

#[test]
fn 标题含斜杠_净化成全角_不再拼出子路径() {
    // P2-1 实测崩的就是这两个真实概念名：248 节点只落盘 28
    assert_eq!(title_to_filename("getter / setter"), "getter ／ setter");
    assert_eq!(
        title_to_filename("true-value / false-value attribute"),
        "true-value ／ false-value attribute"
    );
    // 反斜杠（Windows 分隔符）
    assert_eq!(title_to_filename("a\\b"), "a＼b");
}

#[test]
fn 其余文件系统非法字符一并净化() {
    // Windows 非法 + macOS 易误认的 : —— 存量里真有 `:class 绑定对象` 这种标题
    assert_eq!(title_to_filename(":class 绑定对象"), "：class 绑定对象");
    assert_eq!(title_to_filename("a*b?c\"d<e>f|g"), "a＊b？c＂d＜e＞f｜g");
}

#[test]
fn 控制字符丢弃_首尾点空格清掉() {
    assert_eq!(title_to_filename("ref\n()\r"), "ref()");
    assert_eq!(title_to_filename("  v-if  "), "v-if");
    assert_eq!(title_to_filename("..con.."), "con_"); // 顺带命中保留名
    assert_eq!(title_to_filename("   "), "untitled"); // 净化后为空要兜底
}

#[test]
fn windows_保留设备名破功() {
    assert_eq!(title_to_filename("CON"), "CON_");
    assert_eq!(title_to_filename("nul"), "nul_");
    assert_eq!(title_to_filename("com1"), "com1_");
    assert_eq!(title_to_filename("lpt9"), "lpt9_");
    assert_eq!(title_to_filename("concat"), "concat"); // 不该误伤
}

#[test]
fn 超长标题按字节截断且不切断字符() {
    let long: String = "概念".repeat(100); // 600 字节
    let name = title_to_filename(&long);
    assert!(name.len() <= 240, "字节上限失效: {}", name.len());
    assert_eq!(name.chars().count(), 80); // 240 / 3 字节，整字截断
    // 截断后仍是合法 UTF-8（上面 chars().count() 能跑通即证明没切坏）
}

#[test]
fn 净化后撞名报错而非静默覆盖() {
    // 两个不同 title 净化后同名 —— 覆盖等于静默丢一个节点
    let err = plan_filenames(&["a / b".into(), "a ／ b".into()]).unwrap_err();
    let msg = err.0;
    assert!(msg.contains("净化后撞名"), "得到: {msg}");
    assert!(msg.contains("a / b") && msg.contains("a ／ b"), "得到: {msg}");

    // 正常批次不误报
    let ok = plan_filenames(&["ref()".into(), "getter / setter".into(), "CON".into()]).unwrap();
    assert_eq!(ok, vec!["ref()", "getter ／ setter", "CON_"]);
}

#[test]
fn 引文缩进保真_重跑不得吃掉前导空白() {
    // 回归：reader 曾对引文行用 .trim()，把代码块引文的缩进全剥掉。
    // 后果是「重跑一次，34 个文件 63 处引文缩进消失」——引文讲的是逐字，缩进有意义。
    let mut node = real_ref_node();
    let f = node.footnotes.iter_mut().find(|f| f.id == "ref-s1").expect("ref-s1");
    f.citations[0].quote = "  hydrate()\n    // 嵌套更深".to_string();

    let md1 = write_node(&node).unwrap();
    let back = read_node(&md1).unwrap();
    let q = &back.footnotes.iter().find(|f| f.id == "ref-s1").unwrap().citations[0].quote;
    assert_eq!(q, "  hydrate()\n    // 嵌套更深", "读回来缩进要原样");

    let md2 = write_node(&back).unwrap();
    assert_eq!(md1, md2, "写→读→写 必须逐字节相等，否则重跑会扰动数据");
    assert!(md2.contains(">   hydrate()"), "写出仍带缩进: {}", md2);
}

/* ────────────────── D19 细颗粒调度：srs_stmt / srs_edge ────────────────── */

#[test]
fn 细颗粒调度_写入读回往返幂等() {
    let mut node = real_ref_node();
    let sid = node.statements[0].footnote_id.clone();
    node.srs_stmt.insert(
        sid.clone(),
        Srs { due: Some("2026-10-19".into()), snooze: None, interval: 1.0, ease: 2.5, reps: 1.0 },
    );
    let eid = node.footnotes.iter().find(|f| f.id.starts_with("e-")).map(|f| f.id.clone()).unwrap();
    node.srs_edge.insert(
        eid.clone(),
        Srs { due: Some("2026-10-18".into()), snooze: None, interval: 0.0, ease: 2.5, reps: 0.0 },
    );

    let md = write_node(&node).unwrap();
    assert!(md.contains(&format!("srs_stmt.{}: {{due: \"2026-10-19\"", sid)), "陈述调度行: {}", md.lines().find(|l| l.contains("srs_stmt")).unwrap_or("?"));
    assert!(md.contains(&format!("srs_edge.{}: {{due: \"2026-10-18\"", eid)));

    let back = read_node(&md).unwrap();
    assert_eq!(back.srs_stmt.get(&sid).unwrap().due.as_deref(), Some("2026-10-19"));
    assert_eq!(back.srs_stmt.get(&sid).unwrap().reps, 1.0);
    assert_eq!(back.srs_edge.get(&eid).unwrap().due.as_deref(), Some("2026-10-18"));
    assert_eq!(back.srs_edge.get(&eid).unwrap().reps, 0.0);

    // 写→读→写逐字节幂等（BTreeMap 键序稳定）
    assert_eq!(write_node(&back).unwrap(), md);
}

#[test]
fn 细颗粒调度_非法id跳过_空map不写() {
    let mut node = real_ref_node();
    node.srs_stmt.insert("bad:id".into(), Srs::fresh()); // 含冒号 → 顶层键会被解析错切，跳过
    node.srs_stmt.insert("good_id".into(), Srs::fresh());
    let md = write_node(&node).unwrap();
    assert!(!md.contains("srs_stmt.bad:id"), "含冒号的 id 不得落盘");
    assert!(md.contains("srs_stmt.good_id: {due: null"));

    // 无细颗粒记录的节点：一个键都不写，旧文件格式不受影响
    let plain = real_ref_node();
    let md2 = write_node(&plain).unwrap();
    assert!(!md2.contains("srs_stmt."));
    assert!(!md2.contains("srs_edge."));
}

#[test]
fn built_targets_有值写入无值省略_往返一致() {
    use condense::node_file::{read_node, write_node, BuiltEntry, CondenseNode, Edge, Footnote, Srs,
        SourceKind, Statement};
    use std::collections::BTreeMap;

    let mk = |targets: Vec<String>| CondenseNode {
        title: "t".into(),
        status: "候选".into(),
        srs: Srs::fresh(),
        aliases: Vec::new(),
        srs_stmt: BTreeMap::new(),
        srs_edge: BTreeMap::new(),
        edges: vec![Edge {
            r#type: "Base".into(),
            to: "目标".into(),
            status: "候选".into(),
            note_id: "e-1".into(),
            note_text: "说明".into(),
        }],
        built: vec![BuiltEntry {
            by: "ai".into(),
            model: Some("m".into()),
            at: "2026-10-19T10:00".into(),
            via: "extract".into(),
            src: Some("材料.md".into()),
            targets,
            actor: None, before: None, after: None,
        }],
        statements: vec![Statement { text: "一句。".into(), footnote_id: "t-s1".into() }],
        footnotes: vec![
            Footnote {
                id: "t-s1".into(),
                kind: Some(SourceKind::AiWritten),
                at: Some("2026-10-19T10:00".into()),
                by: Some("m".into()),
                text: String::new(),
                citations: vec![],
                history: vec![],
            },
            Footnote {
                id: "e-1".into(),
                kind: None,
                at: None,
                by: None,
                text: "说明".into(),
                citations: vec![],
                history: vec![],
            },
        ],
    };

    // 有 targets：写入带 targets 行，读回一致
    let out = write_node(&mk(vec!["t-s1".into(), "e-1".into()])).unwrap();
    let line = out.lines().find(|l| l.contains("targets: t-s1|e-1")).expect("targets 行");
    assert!(line.contains("targets: t-s1|e-1"));
    let back = read_node(&out).unwrap();
    assert_eq!(back.built[0].targets, vec!["t-s1".to_string(), "e-1".to_string()]);
    assert_eq!(write_node(&back).unwrap(), out, "roundtrip 逐字节一致");

    // 无 targets：不写 targets 行（老文件零扰动）
    let out2 = write_node(&mk(Vec::new())).unwrap();
    assert!(!out2.contains("targets:"), "空 targets 不落盘");
    assert_eq!(write_node(&read_node(&out2).unwrap()).unwrap(), out2);
}

/// v0.9.37 构建历史树：`↳` 前缀 = 层级，读写往返不丢；老文件（无 ↳）逐字节不变。
#[test]
fn 历史树_台阶前缀表层级_读写往返() {
    use condense::node_file::HistoryEntry;

    fn mk(history: Vec<HistoryEntry>) -> CondenseNode {
        CondenseNode {
            title: "历史树".into(),
            status: "你的".into(),
            aliases: vec![],
            srs: Srs::fresh(),
            srs_stmt: std::collections::BTreeMap::new(),
            srs_edge: std::collections::BTreeMap::new(),
            edges: vec![],
            built: vec![],
            statements: vec![Statement { text: "新陈述。".into(), footnote_id: "t-s1".into() }],
            footnotes: vec![Footnote {
                id: "t-s1".into(),
                kind: Some(SourceKind::User),
                at: Some("2026-10-26T10:00".into()),
                by: Some("qql2".into()),
                text: "原话「新陈述。」".into(),
                citations: vec![],
                history,
            }],
        }
    }
    let h = |depth, content: &str| HistoryEntry {
        kind: SourceKind::AiWritten,
        at: "2026-10-20T09:00".into(),
        content: content.into(),
        citation: None,
        depth,
    };

    // 有层级：写出的行带 ↳，读回来层级一致
    let node = mk(vec![h(0, "自己的旧版"), h(1, "被吸收陈述的原文"), h(2, "它更早的版本")]);
    let out = write_node(&node).unwrap();
    assert!(out.contains("历史[ai_written · 2026-10-20T09:00]: 自己的旧版"));
    assert!(out.contains("↳历史[ai_written · 2026-10-20T09:00]: 被吸收陈述的原文"));
    assert!(out.contains("↳↳历史[ai_written · 2026-10-20T09:00]: 它更早的版本"));
    let back = read_node(&out).unwrap();
    assert_eq!(
        back.footnotes[0].history.iter().map(|x| x.depth).collect::<Vec<_>>(),
        vec![0, 1, 2]
    );
    assert_eq!(back.footnotes[0].history[2].content, "它更早的版本");
    assert_eq!(write_node(&back).unwrap(), out, "带 ↳ 的历史读写往返逐字节一致");

    // 手改造出来的「跳级」（0 → 3）要被夹回 1：前端按 depth 缩进时不能悬空
    let broken = out.replace("↳↳历史", "↳↳↳↳历史");
    let got = read_node(&broken).unwrap();
    assert_eq!(
        got.footnotes[0].history.iter().map(|x| x.depth).collect::<Vec<_>>(),
        vec![0, 1, 2],
        "跳级被夹到上一条 +1"
    );

    // 老文件（全 depth=0）：一个 ↳ 都不写
    let flat = mk(vec![h(0, "只有旧版")]);
    let fout = write_node(&flat).unwrap();
    assert!(!fout.contains('↳'), "无子树时不能出现 ↳");
}

/// fused 的历史项要能读回来。以前 parse_hist_anchor 手写 kind 名单漏了 fused，
/// `历史[fused · …]` 解析失败就被当脚注正文吞掉（重跑一次多一行噪声）。
#[test]
fn 历史项_fused_不再被吞成正文() {
    use condense::node_file::HistoryEntry;
    let node = CondenseNode {
        title: "融合史".into(),
        status: "你的".into(),
        aliases: vec![],
        srs: Srs::fresh(),
        srs_stmt: std::collections::BTreeMap::new(),
        srs_edge: std::collections::BTreeMap::new(),
        edges: vec![],
        built: vec![],
        statements: vec![Statement { text: "新陈述。".into(), footnote_id: "t-s1".into() }],
        footnotes: vec![Footnote {
            id: "t-s1".into(),
            kind: Some(SourceKind::User),
            at: Some("2026-10-26T10:00".into()),
            by: Some("qql2".into()),
            text: "原话「新陈述。」".into(),
            citations: vec![],
            history: vec![HistoryEntry {
                kind: SourceKind::Fused,
                at: "2026-10-20T09:00".into(),
                content: "上上一版是融合稿".into(),
                citation: None,
                depth: 0,
            }],
        }],
    };
    let out = write_node(&node).unwrap();
    let back = read_node(&out).unwrap();
    assert_eq!(back.footnotes[0].history.len(), 1, "历史项没被丢");
    assert_eq!(back.footnotes[0].history[0].kind, SourceKind::Fused);
    assert_eq!(back.footnotes[0].text, "原话「新陈述。」", "正文没被历史行污染");
    assert_eq!(write_node(&back).unwrap(), out);
}

#[test]
fn 边说明脚注多行_写出来还能读回来() {
    // 回归：footnote_block 以前对边说明脚注（无 kind 首行）一行拼完，
    // 多出来的行顶格输出 → 重读时 collect_footnotes 见到顶格行当成「下一个脚注」，
    // 于是报「第 N 行不是脚注定义」——写出来的文件自己读不回来。
    let md = "---\ntitle: 多行边说明\nstatus: 正式\nedges:\n- {type: Child, to: vue, status: 正式, note: \"[^e-1]\"}\nbuilt:\n- {by: ai, at: 2026-10-17T20:00, via: extract, model: deepseek-flash, src: m.md}\n---\n\n# 多行边说明\n\n一句陈述。[^m-s1]\n\n<!-- ── 脚注区：正文不显示，点角标才展开 ── -->\n\n[^m-s1]: ai_written · 2026-10-17T20:00 · deepseek-flash\n     依据《m.md:1》\n     > x\n\n[^e-1]: 边说明一\n";
    let mut node = read_node(md).unwrap();
    // 改成多行（手改过 / 外部工具生成的文件里会有）
    node.footnotes
        .iter_mut()
        .find(|f| f.id == "e-1")
        .unwrap()
        .text = "第一行说明\n第二行说明\n第三行说明".to_string();

    let out = write_node(&node).unwrap();
    let back = read_node(&out).unwrap_or_else(|e| panic!("写出来的文件读不回来: {e}\n---\n{out}"));
    let e1 = back.footnotes.iter().find(|f| f.id == "e-1").unwrap();
    assert_eq!(e1.text, "第一行说明\n第二行说明\n第三行说明");
    // 还要能再写一遍且逐字节相等（roundtrip 幂等是硬约束）
    assert_eq!(write_node(&back).unwrap(), out);
}

#[test]
fn 引文跨多行_逐字命中不算错() {
    // 回归：校验以前只取 c.line 那一行去 contains，而 quote 可以是若干 `>` 行拼的
    // 多行引文 → 必然不命中，报「引文不在 file:line」的假错。
    let dir = std::env::temp_dir().join(format!("condense-cit-{}", std::process::id()));
    let _ = fs::remove_dir_all(&dir);
    fs::create_dir_all(&dir).unwrap();
    fs::write(
        dir.join("raw.md"),
        "第一行\n引文开头\n引文结尾\n第四行\n",
    )
    .unwrap();

    let node = read_node(
        "---\ntitle: 多行引文\nstatus: 正式\nedges: []\nbuilt:\n- {by: ai, at: 2026-10-17T20:00, via: extract, model: deepseek-flash, src: raw.md}\n---\n\n# 多行引文\n\n一句陈述。[^c-s1]\n\n<!-- ── 脚注区：正文不显示，点角标才展开 ── -->\n\n[^c-s1]: ai_written · 2026-10-17T20:00 · deepseek-flash\n     依据《raw.md:2》\n     > 引文开头\n     > 引文结尾\n",
    )
    .unwrap();
    let v = validate_citations(&node, &dir);
    assert!(v.ok, "多行引文应当逐字命中，实际报错: {:?}", v.errors);

    // 改一个字还是要被抓出来——不能为了修假错把真校验放水
    let mut bad = node.clone();
    bad.footnotes[0].citations[0].quote = "引文开头\n引文结尾X".to_string();
    let v = validate_citations(&bad, &dir);
    assert!(!v.ok, "改了字必须报错");
    fs::remove_dir_all(&dir).unwrap();
}

/* ────────────────── 同步冲突副本 vs 节点（S7） ────────────────── */

use condense::node_file::{is_conflict_copy, is_node_file_name, is_node_path};

#[test]
fn 各家同步工具的冲突副本都认得出() {
    // Syncthing / 微力同步：<原名>.sync-conflict-<日期>-<时间>-<7位设备ID>.md
    assert!(is_conflict_copy(
        "XREAL SDK 的 Hand Tracking（手部追踪）.sync-conflict-20261029-201500-ABCDEFG.md"
    ));
    // 英文名也一样
    assert!(is_conflict_copy("Planar Reprojection.sync-conflict-20261029-201500-XYZ2345.md"));
    // Dropbox
    assert!(is_conflict_copy("Planar Reprojection (conflicted copy 2026-10-29).md"));
    // 本地化过的（坚果云/部分国內工具）
    assert!(is_conflict_copy("平面重投影（Planar Reprojection）(冲突副本).md"));
}

#[test]
fn 不误伤合法节点名() {
    // 这条最重要：宁可漏判，也不能把用户的真实节点判成垃圾——
    // 判错的代价是「节点凭空消失」，比多一个异常文件严重得多。
    for name in [
        "浏览器重复下载看起来像的那样 2.md",
        "带 sync 字样的节点.md",
        "conflict 研究.md",
        "冲突处理.md",
        "A/B 测试（第二版）.md",
        "标题里有 .md 字样.md",
    ] {
        assert!(!is_conflict_copy(name), "不该判成冲突副本: {name}");
        assert!(is_node_file_name(name), "不该被判成非节点: {name}");
    }
}

#[test]
fn 节点判据三件事一起挡() {
    assert!(is_node_file_name("正常节点.md"));
    // macOS AppleDouble 残留
    assert!(!is_node_file_name("._正常节点.md"));
    // 冲突副本
    assert!(!is_node_file_name("正常节点.sync-conflict-20261029-201500-ABCDEFG.md"));
    // 非 md
    assert!(!is_node_file_name("notes.txt"));
    assert!(!is_node_file_name("正常节点.md.bak"));
    // 原子写的临时文件（扩展名不是 md，扫描不会当节点）
    assert!(!is_node_file_name(".正常节点.md.tmp.lock.42"));
}

#[test]
fn 路径版与文件名版同结论() {
    for name in [
        "正常节点.md",
        "._残留.md",
        "X.sync-conflict-20261029-201500-ABCDEFG.md",
        "材料.txt",
    ] {
        let p = PathBuf::from("/tmp/nodes").join(name);
        assert_eq!(is_node_path(&p), is_node_file_name(name), "{name}");
    }
}
