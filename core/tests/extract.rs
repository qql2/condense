/**
 * P0-3 流水线测试（不烧 token：LLM 响应用写死的内容模拟）
 *
 * 覆盖：
 *   1. Cortex 检索原语：短名整词边界（ref 不污染 preference）、覆盖率准入、上限截断记账
 *   2. <known_concepts> 渲染契约：空清单省略 / 隔离标注 / 纪律锚点
 *   3. 宽松解析：围栏包裹的响应也能拆
 *   4. 同名合并（D6=A）：跨材料同 title → 单文件，脚注 id 续号，built 追加
 *   5. 边分配：from 命中 → 挂对文件；悬空边告警；(type,to) 去重
 *   6. 整链：模拟两次提取 → 写出 → read 回读 → 引文校验全绿
 */

use condense::extract::*;
use condense::node_file::{read_node, title_to_filename, validate_citations, write_node};
use std::fs;

fn material(dir: &std::path::Path, name: &str, lines: &[&str]) {
    fs::write(dir.join(name), lines.join("\n")).unwrap();
}

/// 模拟 LLM 输出（引文必须逐字命中材料才过校验）
fn llm_json(title: &str, stmt: &str, quote: &str, line: i64, edges: &str) -> String {
    format!(
        r#"{{"nodes":[{{"title":"{title}","statements":[{{"content":"{stmt}","kind":"ai_written","citations":[{{"file":"m.md","line":{line},"quote":"{quote}"}}]}}]}}],"edges":[{edges}]}}"#
    )
}

#[test]
fn 短名只认整词边界() {
    let doc = "我们在 preference 里配置 ref；Vue 的 SSR 也是。";
    let (known, dropped) = select_known_concepts(doc, &["ref".into(), "preference".into(), "SSR".into(), "响应式系统".into()]);
    let names: Vec<_> = known.iter().map(|s| s.as_str()).collect();
    assert!(names.contains(&"ref"), "ref 整词命中: {names:?}");
    assert!(names.contains(&"preference"), "preference 完整出现应命中: {names:?}");
    assert_eq!(dropped, 0);
    // 反面：文档只有 preference、没有独立的 ref——ref 不许被 preference 内部子串污染命中
    let doc2 = "我们在 preference 里配置路由。";
    let (known2, _) = select_known_concepts(doc2, &["ref".into(), "preference".into()]);
    assert!(!known2.contains(&"ref".to_string()), "ref 短名只认整词边界");
}

#[test]
fn 覆盖率准入与截断记账() {
    let doc = "本文讲虚拟DOM的渲染路径与响应式系统。".repeat(3);
    let titles: Vec<String> = (0..70).map(|i| format!("虚拟DOM候选{i}")).collect();
    let (known, dropped) = select_known_concepts(&doc, &titles);
    assert!(known.len() <= MAX_KNOWN);
    assert_eq!(dropped, titles.len() - known.len(), "截断必须记账");
}

#[test]
fn known_concepts渲染契约() {
    let no_srcs = std::collections::HashMap::new();
    assert_eq!(render_known_concepts(&[], &no_srcs, 0), "", "空清单整段省略");
    let s = render_known_concepts(&["ref()".into()], &no_srcs, 3);
    assert!(s.contains("<known_concepts>"));
    assert!(s.contains("ref()"));
    assert!(s.contains("不是可截取素材"), "隔离标注锚点");
    assert!(s.contains("逐字等于规范名"), "纪律①锚点");
    assert!(s.contains("3 个候选因上限截断"), "截断记账进渲染");
}

#[test]
fn known_concepts_同名消歧_来源标注与纪律可见() {
    let mut srcs = std::collections::HashMap::new();
    srcs.insert("异步组件".to_string(), "官方-异步组件.md".to_string());
    let s = render_known_concepts(&["异步组件".into()], &srcs, 0);
    assert!(s.contains("异步组件（已收材料：官方-异步组件.md）"), "来源标注让模型看得出技术栈归属");
    assert!(s.contains("限定定语"), "消歧纪律④进渲染块");
    assert!(s.contains("绝不复用旧名"), "同名不同物不许并");
    // 无来源的概念退化为裸名（用户口述建的节点没有 via_src）
    let s2 = render_known_concepts(&["手工概念".into()], &srcs, 0);
    assert!(s2.contains("\n- 手工概念\n"), "无来源 → 不硬造标注");
}

#[test]
fn 系统提示词_消歧规则在位() {
    let p = EXTRACTION_SYSTEM_PROMPT;
    assert!(p.contains("同名消歧"), "规则 7 在系统提示词里");
    assert!(p.contains("React 异步组件"), "正例带定语");
    assert!(p.contains("互相污染"), "反例说清后果");
    assert!(p.contains("宁拆勿并"), "tie-break：判断不了就加定语新建");
}

#[test]
fn 宽松解析_围栏与杂质() {
    let raw = "好的，以下是结果：\n```json\n{\"nodes\":[],\"edges\":[]}\n```\n以上。";
    let (nodes, edges, skipped) = parse_extraction(raw, "t.md").unwrap();
    assert_eq!(skipped.len(), 0);
    assert_eq!(nodes.len(), 0);
    assert_eq!(edges.len(), 0);
}

#[test]
fn 同名合并_脚注续号_built追加() {
    let mut store = NodeStore::new();
    let a = llm_json("ref()", "ref 用于声明响应式状态。", "用 ref 声明状态。", 1, "");
    let b = llm_json("Ref()", "ref 在模板里自动解包。", "模板中自动解包。", 2, "");
    process_content(&mut store, "a.md", &a, "deepseek-flash", "2026-10-14T12:00", false).unwrap();
    process_content(&mut store, "b.md", &b, "deepseek-flash", "2026-10-14T12:30", false).unwrap();
    assert_eq!(store.nodes.len(), 1, "归一化后同名必须合并");
    let node = store.nodes.values().next().unwrap();
    assert_eq!(node.statements.len(), 2);
    let ids: Vec<_> = node.footnotes.iter().map(|f| f.id.as_str()).collect();
    assert!(ids.contains(&"ref-s1") && ids.contains(&"ref-s2"), "脚注 id 续号: {ids:?}");
    assert_eq!(node.built.len(), 2, "built 追加两条");
    assert_eq!(node.built[1].src.as_deref(), Some("b.md"));
    assert_eq!(store.notes.merged_titles.len(), 1);
}

#[test]
fn 边分配_命中_去重_悬空() {
    let mut store = NodeStore::new();
    // 主节点 ref() 建起来，边 from=ref() 应挂到 ref().md
    let a = llm_json("ref()", "ref 用于声明状态。", "用 ref 声明。", 1,
        r#"{"from":"ref()","to":"响应式系统","type":"Base","note":"ref 建立在响应式系统上。"},
           {"from":"ref()","to":"响应式系统","type":"Base","note":"重复边。"},
           {"from":"不存在的概念","to":"ref()","type":"Mention","note":"悬空。"}"#);
    process_content(&mut store, "a.md", &a, "deepseek-flash", "t", false).unwrap();
    store.apply_edges();
    let node = store.nodes.values().next().unwrap();
    assert_eq!(node.edges.len(), 1, "(type,to) 去重");
    assert_eq!(node.edges[0].note_text, "ref 建立在响应式系统上。");
    assert!(node.footnotes.iter().any(|f| f.id == "e-1" && f.kind.is_none()), "边说明脚注");
    assert_eq!(store.notes.dangling_edges.len(), 1, "悬空边告警");
    assert_eq!(store.notes.dup_edges, 1);
}

/// S51 回归：模型常在 edges 里只写简称，节点 title 却带括号补充。
/// 实测形状：「信息」→「信息（外部符号与载体）」。
/// 归一化只去 ASCII 标点、保留中文括号，所以这种边以前全被判悬空，
/// 用户看到的就是「一条关系都没有」。
#[test]
fn 边分配_from用简称_挂到唯一带括号的节点上() {
    let mut store = NodeStore::new();
    let a = llm_json(
        "信息（外部符号与载体）", "信息是外部符号与其载体。", "信息是什么？", 1,
        r#"{"from":"信息","to":"知识","type":"Base","note":"知识以信息为材料。"}"#,
    );
    let b = llm_json("知识", "知识是组织后的信息。", "知识是什么？", 2, "");
    process_content(&mut store, "a.md", &a, "deepseek-flash", "t", false).unwrap();
    process_content(&mut store, "b.md", &b, "deepseek-flash", "t", false).unwrap();
    store.apply_edges();
    let key = normalize_name("信息（外部符号与载体）");
    let node = store.nodes.get(&key).expect("节点应在");
    assert_eq!(node.edges.len(), 1, "简称该挂到那个唯一带括号的节点上");
    assert_eq!(node.edges[0].r#type, "Base");
    assert_eq!(store.notes.dangling_edges.len(), 0, "不该再有悬空边: {:?}", store.notes.dangling_edges);
    assert_eq!(store.notes.edges_applied, 1, "落边计数要准");
}

/// 反面：去掉括号后撞上多个节点，宁可按悬空记账，也不能猜一个挂上去。
#[test]
fn 边分配_去括号后撞名_不瞎挂() {
    let mut store = NodeStore::new();
    let a = llm_json("信息（外部符号）", "甲。", "甲？", 1, "");
    let b = llm_json("信息（神经活动）", "乙。", "乙？", 2, "");
    process_content(&mut store, "a.md", &a, "m", "t", false).unwrap();
    process_content(&mut store, "b.md", &b, "m", "t", false).unwrap();
    store.raw_edges.push(RawEdge {
        from: "信息".into(), to: "知识".into(), etype: "Base".into(), note: "x".into(),
        src: "a.md".into(),
    });
    store.apply_edges();
    assert_eq!(store.notes.edges_applied, 0, "撞名时不许瞎挂");
    assert_eq!(store.notes.dangling_edges.len(), 1);
}

/// S52 回归：模型把边的 from/to 写成 source/target 时，整批边不能丢。
/// 实测一篇笔记输出 30 条边全用 source/target，解析只认 from/to → 全部跳过 →
/// 用户看到「一条关系都没有」。
#[test]
fn 边解析_认_source_target_别名() {
    let mut store = NodeStore::new();
    let a = r#"{"nodes":[{"title":"学习","statements":[{"content":"学习分编码、巩固、提取三步。","kind":"ai_written","citations":[{"file":"m.md","line":1,"quote":"学习分三步"}]}]}],
"edges":[{"source":"学习","target":"编码","type":"Use","note":"编码是第一步。"}]}"#.to_string();
    let b = llm_json("编码", "编码是第一步。", "编码是第几步？", 2, "");
    process_content(&mut store, "a.md", &a, "m", "t", false).unwrap();
    process_content(&mut store, "b.md", &b, "m", "t", false).unwrap();
    store.apply_edges();
    assert_eq!(store.notes.edges_applied, 1, "source/target 也要认");
    assert!(store.notes.dangling_edges.is_empty(), "{:?}", store.notes.dangling_edges);
}

/// S55 回归：模型给节点 `id`（snake_case），边用 id 引用而不是 title。
/// 实测三篇共 170 条边、70 条因「只认 title」被判悬空，占 41%。
#[test]
fn 边解析_用节点id引用时先换成title() {
    let a = r#"{"nodes":[
        {"id":"info","title":"信息","statements":[{"content":"信息是外部符号。","kind":"ai_written","citations":[{"file":"m.md","line":1,"quote":"信息是外部符号"}]}]},
        {"id":"knowledge","title":"知识","statements":[{"content":"知识是组织后的信息。","kind":"ai_written","citations":[{"file":"m.md","line":2,"quote":"知识是组织后的信息"}]}]}
    ],"edges":[{"source":"info","target":"knowledge","type":"Base","note":"知识以信息为材料。"}]}"#;
    let (nodes, edges, skipped) = parse_extraction(a, "x.md").expect("解析");
    assert_eq!(nodes.len(), 2);
    assert_eq!(edges.len(), 1);
    assert_eq!(edges[0].from, "信息", "id 应换成 title");
    assert_eq!(edges[0].to, "知识", "target 也要换");
    assert!(skipped.is_empty(), "{skipped:?}");
}

/// 反面：边直接用 title 时不受伤（没有 id 或 id 对不上时原样保留）。
#[test]
fn 边解析_直接用title时不受id映射影响() {
    let a = r#"{"nodes":[{"id":"x1","title":"甲","statements":[]}],
        "edges":[{"from":"乙","to":"甲","type":"Use","note":"n"}]}"#;
    let (_, edges, _) = parse_extraction(a, "x.md").expect("解析");
    assert_eq!(edges[0].from, "乙", "对不上的端点保持原样，交给后续当悬空记账");
    assert_eq!(edges[0].to, "甲");
}

#[test]
fn 整链_两次提取_写出可读回_引文全绿() {
    let tmp = std::env::temp_dir().join(format!("condense-test-{}", std::process::id()));
    let raw = tmp.join("raw");
    let nodes = tmp.join("nodes");
    let _ = fs::remove_dir_all(&tmp);
    fs::create_dir_all(&raw).unwrap();
    material(&raw, "m.md", &["用 ref() 声明响应式状态。", "模板里 ref 自动解包。"]);

    let mut store = NodeStore::new();
    fs::create_dir_all(&nodes).unwrap();
    store.load_dir(&nodes).unwrap(); // 空目录不炸
    let c1 = llm_json("ref()", "ref 用于声明响应式状态。", "用 ref() 声明响应式状态。", 1,
        r#"{"from":"ref()","to":"模板解包","type":"Use","note":"模板里自动解包。"}"#);
    process_content(&mut store, "m.md", &c1, "deepseek-flash", "t1", false).unwrap();
    let c2 = llm_json("模板解包", "模板里使用 ref 不用 .value。", "模板里 ref 自动解包。", 2, "");
    process_content(&mut store, "m.md", &c2, "deepseek-flash", "t1", false).unwrap();
    store.apply_edges();

    fs::create_dir_all(&nodes).unwrap();
    for node in store.nodes.values() {
        fs::write(nodes.join(format!("{}.md", node.title)), write_node(node).unwrap()).unwrap();
    }
    // 回读 + 校验
    let md = fs::read_to_string(nodes.join("ref().md")).unwrap();
    let node = read_node(&md).unwrap();
    assert_eq!(node.statements.len(), 1);
    assert_eq!(node.edges.len(), 1, "边挂在 from 节点");
    assert_eq!(validate_citations(&node, &raw), condense::node_file::ValidateResult { ok: true, errors: vec![], warnings: vec![] });
    let md2 = fs::read_to_string(nodes.join("模板解包.md")).unwrap();
    let node2 = read_node(&md2).unwrap();
    assert_eq!(validate_citations(&node2, &raw), condense::node_file::ValidateResult { ok: true, errors: vec![], warnings: vec![] });
    let _ = fs::remove_dir_all(&tmp);
}

#[test]
fn 材料级幂等_同一材料重跑不重复追加陈述() {
    // 回归：带崩时残留的节点文件重跑，陈述从 896 翻到 1792。
    // 缓存省的是 LLM 的钱，不代表内容没合并过——所以幂等要按材料判，不能按缓存判。
    let mut store = NodeStore::new();
    let c = llm_json("ref()", "ref 用于声明响应式状态。", "用 ref 声明状态。", 1, "");

    process_content(&mut store, "m.md", &c, "deepseek-flash", "t1", false).unwrap();
    let n1 = store.nodes.values().next().unwrap().statements.len();
    assert_eq!(n1, 1, "首次贡献 1 句");

    // 同一材料再跑一次（模拟缓存命中 + 存量节点已含该材料）
    process_content(&mut store, "m.md", &c, "deepseek-flash", "t2", false).unwrap();
    let node = store.nodes.values().next().unwrap();
    assert_eq!(node.statements.len(), 1, "重跑不得重复追加");
    assert_eq!(node.built.len(), 1, "built 也不得重复追加");
    assert_eq!(store.notes.skipped_contrib.len(), 1, "跳过要记账");
    assert!(store.notes.skipped_contrib[0].contains("m.md"), "记账要写清是哪份材料");

    // 换一份材料 → 正常合并（幂等不能误伤跨材料合并）
    let c2 = llm_json("Ref()", "ref 在模板里自动解包。", "模板中自动解包。", 2, "");
    process_content(&mut store, "n.md", &c2, "deepseek-flash", "t3", false).unwrap();
    let node = store.nodes.values().next().unwrap();
    assert_eq!(node.statements.len(), 2, "新材料的贡献要照常进来");
    assert_eq!(node.built.len(), 2);
}

#[test]
fn 材料级幂等_force_可绕过() {
    // --force 语义：允许同一材料重复贡献（显式重提取）。默认路径不许。
    let mut store = NodeStore::new();
    let c = llm_json("ref()", "ref 用于声明响应式状态。", "用 ref 声明状态。", 1, "");
    process_content(&mut store, "m.md", &c, "deepseek-flash", "t1", false).unwrap();
    process_content(&mut store, "m.md", &c, "deepseek-flash", "t2", true).unwrap();
    let node = store.nodes.values().next().unwrap();
    // force 绕的是**材料级**幂等（built 会再记一条，说明这次真的走了合并），
    // 但**陈述级**去重仍然生效：正文一字不差的陈述写两遍对读图没有任何价值，
    // 只会在节点里堆出两条一样的句子（S107）。
    assert_eq!(node.built.len(), 2, "force 下允许重新贡献（built 记两条）");
    assert_eq!(node.statements.len(), 1, "内容相同的陈述不许写两遍");
    assert!(
        store.notes.skipped_contrib.iter().any(|x| x.contains("重复陈述")),
        "被去重的陈述要记账：{:?}",
        store.notes.skipped_contrib,
    );
}

#[test]
fn 进度回调_逐篇触发且累计正确() {
    use std::cell::RefCell;
    let d = std::env::temp_dir().join(format!(
        "condense-prog-{}-{}",
        std::process::id(),
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_millis()
    ));
    let (raw, nodes, cache) = (d.join("raw"), d.join("nodes"), d.join("cache"));
    fs::create_dir_all(&raw).unwrap();
    fs::create_dir_all(&cache).unwrap();
    fs::create_dir_all(&nodes).unwrap(); // run_extract 读存量目录，缺了会报错
    material(&raw, "甲.md", &["甲的内容一句话"]);
    material(&raw, "乙.md", &["乙的内容一句话"]);
    let mk = |title: &str, stmt: &str, quote: &str, file: &str| {
        format!(
            r#"{{"nodes":[{{"title":"{title}","statements":[{{"content":"{stmt}","kind":"ai_written","citations":[{{"file":"{file}","line":1,"quote":"{quote}"}}]}}]}}],"edges":[]}}"#
        )
    };
    // 预写缓存（不触网）：形状与 run_extract 落盘一致 {"meta":…,"content":"…"}
    let esc = |s: &str| s.replace('\\', "\\\\").replace('"', "\\\"");
    for (name, body) in [
        ("甲.md.json", mk("甲", "甲是测试概念。", "甲的内容一句话", "甲.md")),
        ("乙.md.json", mk("乙", "乙是测试概念。", "乙的内容一句话", "乙.md")),
    ] {
        fs::write(cache.join(name), format!(r#"{{"meta":{{}},"content":"{}"}}"#, esc(&body))).unwrap();
    }
    let events: RefCell<Vec<ExtractProgress>> = RefCell::new(Vec::new());
    let sink = |p: ExtractProgress| events.borrow_mut().push(p);
    let rep = run_extract(&raw, &nodes, &cache, "k", "test-model", false, Some(&sink)).unwrap();
    let ev = events.into_inner();
    assert_eq!(ev.len(), 2, "每篇回调一次");
    assert_eq!(ev[0].done, 1);
    assert_eq!(ev[1].done, 2);
    assert_eq!(ev[1].total, 2);
    assert!(ev.iter().all(|e| e.cached), "预填缓存 → 全部 cached");
    assert_eq!(ev[1].nodes, rep.nodes_written, "累计节点与最终报告一致");
    assert_eq!(ev[1].statements, rep.statements, "累计陈述与最终报告一致");
    let _ = fs::remove_dir_all(&d);
}

/* ────────────────── D20 别名闭环 ────────────────── */

#[test]
fn 别名命中即合并_新称呼自动扩充() {
    let tmp = std::env::temp_dir().join(format!("condense-alias-{}", std::process::id()));
    let _ = fs::remove_dir_all(&tmp);
    fs::create_dir_all(&tmp).unwrap();

    // 第一份材料建节点「透传 Attributes」
    let c1 = llm_json(
        "透传 Attributes",
        "透传的 attribute 会落到子组件根元素上。",
        "透传的 attribute 会落到子组件根元素上。",
        1,
        r#"{"nodes":[]}"#,
    );
    let mut store = NodeStore::new();
    process_content(&mut store, "m1.md", &c1, "deepseek-flash", "t", false).unwrap();
    store.apply_edges();

    // 模拟别名已存在（qql2 口述或改名留下）
    let key = normalize_name("透传 Attributes");
    store
        .nodes
        .get_mut(&key)
        .unwrap()
        .aliases
        .push("透传属性".into());

    // 第二份材料用了另一种称呼「透传属性」——归一化不同、别名命中
    let c2 = llm_json(
        "透传属性",
        "被透传的属性会自动合并进子组件的 class 和 style。",
        "被透传的属性会自动合并进子组件的 class 和 style。",
        5,
        r#"{"nodes":[]}"#,
    );
    let _written = process_content(&mut store, "m2.md", &c2, "deepseek-flash", "t", false).unwrap();
    store.apply_edges();

    assert_eq!(store.nodes.len(), 1, "别名命中应合并，不得新建节点");
    let host = store.nodes.get(&key).unwrap();
    assert_eq!(host.title, "透传 Attributes");
    assert!(
        host.aliases.iter().any(|a| a == "透传属性"),
        "新称呼应自动扩充为别名"
    );
    assert_eq!(host.statements.len(), 2, "两份材料的陈述都在宿主节点");
    // 落盘核对
    for node in store.nodes.values() {
        let p = tmp.join(format!("{}.md", title_to_filename(&node.title)));
        fs::write(&p, write_node(node).unwrap()).unwrap();
    }
    let back = read_node(&fs::read_to_string(
        tmp.join(format!("{}.md", title_to_filename("透传 Attributes"))),
    ).unwrap()).unwrap();
    assert!(back.aliases.contains(&"透传属性".to_string()));
    fs::remove_dir_all(&tmp).unwrap();
}

/// 2026-12-02 用户要求：提取的思考**写死开，开到最大级**。
///
/// 这条断言守的是「请求形状」而不是行为——真行为的证据在 findings 30：
/// 本网关只认 `type`，enabled 就是最大级（budget_tokens / reasoning_effort 实测是噪声）。
/// 所以这里连「不许塞假旋钮」一起钉住。
#[test]
fn 提取请求必须显式开思考且不塞假旋钮() {
    let with_schema = extract_body("deepseek-flash", "原材料", true);
    let plain = extract_body("deepseek-flash", "原材料", false);
    for (name, b) in [("json_schema", &with_schema), ("fallback_plain", &plain)] {
        assert!(
            b.contains(r#""thinking":{"type":"enabled"}"#),
            "{name} 这条路必须显式开思考（不靠「不传=默认开」）：{b}"
        );
        assert!(
            !b.contains("budget_tokens") && !b.contains("reasoning_effort"),
            "{name} 不许塞网关不认的档位参数（假旋钮）：{b}"
        );
        assert!(
            b.contains(&format!("\"max_tokens\":{MAX_TOKENS}")),
            "{name} 的配额要顶到渠道上限：{b}"
        );
    }
    // 两条路只差 response_format：降级那条靠 FORMAT_ANCHOR 收口
    assert!(with_schema.contains("json_schema"));
    assert!(!plain.contains("json_schema"));
}

/// S170：模型漏边时，陈述里提到另一个节点要能补出一条 Mention，避免孤立节点。
#[test]
fn 漏边时用陈述提及补孤立节点() {
    let raw = r#"{"nodes":[
      {"title":"三层交换机","statements":[{"content":"三层交换机使用路由表转发。","kind":"ai_inferred","citations":[]}]},
      {"title":"路由表","statements":[{"content":"路由表保存路由。","kind":"ai_inferred","citations":[]}]}
    ],"edges":[]}"#;
    let mut store = NodeStore::new();
    process_content(&mut store, "m.md", raw, "model", "2026-12-04T00:00", true).expect("解析");
    store.complete_isolated_edges(&["三层交换机".to_string(), "路由表".to_string()]);
    store.apply_edges();
    let n = store.nodes.values().find(|n| n.title == "三层交换机").expect("节点");
    assert!(
        n.edges.iter().any(|e| e.to == "路由表" && e.r#type == "Mention"),
        "陈述提到「路由表」却没补边：{:?}",
        n.edges
    );
}
