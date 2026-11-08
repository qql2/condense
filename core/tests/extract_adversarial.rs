/**
 * 材料提取的对抗测试（S107）。
 *
 * 出发点：提取是核心体验，它出错的方式不是「崩」，而是**悄悄丢东西**——
 * 一篇材料提完看起来成功，其实节点没写、内容没更新、或者整篇白跑。
 * 所以这里的每条用例都盯着「用户会看到什么」：
 *
 *   1. 两条不同的标题如果净化后撞成同一个文件名，现在会整篇失败（白花钱）
 *   2. 材料内容被同步改过，缓存却还说「已提取」→ 界面不给重提
 *   3. 纯符号标题会不会写出一个没名字的节点
 *   4. 模型常见的尾逗号 JSON 会不会让整篇失败
 *   5. 自环边、重复边会不会污染图
 */

use condense::extract::*;
use condense::materials;
use condense::node_file::plan_filenames;
use std::fs;

fn tmp(tag: &str) -> std::path::PathBuf {
    let p = std::env::temp_dir().join(format!("condense_adv_{tag}_{}", std::process::id()));
    let _ = fs::remove_dir_all(&p);
    fs::create_dir_all(&p).unwrap();
    p
}

/// 1) 长标题在前 80 字节相同 → 截断后撞名。
///
/// 真实现场：模型给的长标题经常共享前缀（「官方文档｜异步组件｜…」），
/// 文件名按字节截断，撞名是常态而不是极端情况。
#[test]
fn 长标题截断后撞名_不该让整篇提取失败() {
    let head = "官方文档｜异步组件的挂载与卸载顺序以及错误边界处理说明";
    let a = format!("{head}（第一部分）");
    let b = format!("{head}（第二部分）");
    let r = plan_filenames(&[a.clone(), b.clone()]);
    match r {
        Ok(names) => {
            assert_eq!(names.len(), 2);
            assert_ne!(names[0], names[1], "撞名必须自动消歧，不能给同一个文件名");
        }
        Err(e) => panic!("两条正常标题不该让整篇提取失败：{e}"),
    }
}

/// 2) 材料内容被改过（同步/编辑器），缓存必须失效，否则界面永远不给重提。
///
/// 这是真实现场：用户在电脑上改正文，微力同步把同名文件推到手机。
/// 缓存键一直是文件名，于是「已提取」永远成立，材料再也不会出现在提取队列里。
#[test]
fn 材料内容改了以后不该还算已提取() {
    let dir = tmp("cache");
    let raw = dir.join("raw");
    let nodes = dir.join("nodes");
    let out = dir.join("out");
    fs::create_dir_all(&raw).unwrap();
    fs::write(raw.join("m.md"), "第一版内容\n第二行").unwrap();
    let llm = r#"{"nodes":[{"title":"A","statements":[{"content":"x","kind":"ai_written","citations":[{"file":"m.md","line":1,"quote":"第一版内容"}]}]}],"edges":[]}"#;
    apply_extraction(&raw, &nodes, Some(&out), "m.md", llm, "m", false).unwrap();

    let before = materials::list(&raw, &out);
    assert!(before[0].extracted, "刚提完应该是已提取");

    fs::write(raw.join("m.md"), "第二版内容，多了很多新东西\n又一行").unwrap();
    let after = materials::list(&raw, &out);
    assert!(
        !after[0].extracted,
        "内容变了还报「已提取」，用户根本没有入口重新提取",
    );

    // 旧缓存（升级前写的、没有指纹）仍然按可用处理，避免升级当天全库被打回未提
    let legacy_out = dir.join("out_legacy");
    fs::create_dir_all(&legacy_out).unwrap();
    materials::write_cache(&legacy_out, "m.md", "{\"nodes\":[]}", "{}").unwrap();
    let legacy = materials::list(&raw, &legacy_out);
    assert!(legacy[0].extracted, "老缓存没有指纹，不能一夜之间全变未提取");
}

/// 3) 纯符号标题：不许写出一个没有名字的节点，也不许 key 为空串。
#[test]
fn 纯符号标题不会生成空名节点() {
    let mut store = NodeStore::new();
    let raw = r#"{"nodes":[{"title":"（）","statements":[{"content":"x","kind":"ai_written","citations":[]}]}],"edges":[]}"#;
    let _ = process_content(&mut store, "m.md", raw, "m", "2026-11-07T00:00", false);
    for (key, n) in &store.nodes {
        assert!(!key.trim().is_empty(), "节点归一化 key 不许为空：{:?}", n.title);
        assert!(!n.title.trim().is_empty(), "节点标题不许为空");
    }
}

/// 4) 模型输出尾逗号（最常见的「合法但不多」），不该整篇失败。
#[test]
fn 宽松解析_尾逗号不该整篇失败() {
    let raw = r#"{"nodes":[{"title":"A","statements":[{"content":"x","kind":"ai_written","citations":[],},],},],"edges":[],}"#;
    let parsed = parse_extraction(raw, "m.md");
    match parsed {
        Ok((nodes, _, _)) => assert_eq!(1, nodes.len(), "尾逗号不该丢节点"),
        Err(e) => panic!("尾逗号是模型常见输出，整篇失败等于白花钱：{e}"),
    }
}

/// 5) 自环边（A→A）不该进图：它会让图上的节点连到自己。
#[test]
fn 自环边不落盘() {
    let dir = tmp("selfloop");
    let nodes = dir.join("nodes");
    let mut store = NodeStore::new();
    // 节点必须有有效陈述才会落盘（空壳节点会被跳过），所以这里给它一条
    let raw = r#"{"nodes":[{"title":"A","statements":[{"content":"x","kind":"ai_written","citations":[{"file":"m.md","line":1,"quote":"x"}]}]}],"edges":[{"from":"A","to":"A","type":"Use"}]}"#;
    process_content(&mut store, "m.md", raw, "m", "2026-11-07T00:00", false).unwrap();
    flush_store(&mut store, &nodes).unwrap();
    let f = fs::read_dir(&nodes).unwrap().next().unwrap().unwrap();
    let text = fs::read_to_string(f.path()).unwrap();
    let node = condense::node_file::read_node(&text).unwrap();
    assert!(
        node.edges.iter().all(|e| e.to != "A"),
        "自环边必须被丢掉，否则图上节点连到自己：\n{text}",
    );
}

/// 6) 材料改过之后重提：该进来的进来、不该重复的别重复、缓存指纹要更新。
///
/// 这一条把前面几条串起来，模拟用户真实动作：改正文 → 同步到手机 → 再点一次提取。
#[test]
fn 材料改了以后重提_新陈述进来_旧陈述不重复() {
    let dir = tmp("reapply");
    let raw = dir.join("raw");
    let nodes = dir.join("nodes");
    let out = dir.join("out");
    fs::create_dir_all(&raw).unwrap();
    fs::write(raw.join("m.md"), "第一行\n第二行").unwrap();

    let v1 = r#"{"nodes":[{"title":"A","statements":[{"content":"陈述一","kind":"ai_written","citations":[]}]}],"edges":[]}"#;
    apply_extraction(&raw, &nodes, Some(&out), "m.md", v1, "m", false).unwrap();

    // 用户改正文（多了一段），同步回手机
    fs::write(raw.join("m.md"), "第一行\n第二行\n新增的第三行").unwrap();
    assert!(!materials::list(&raw, &out)[0].extracted, "改过之后必须回到未提取");

    // 模型这次把没变的那条也照原样输出了一遍，外加一条新的
    let v2 = r#"{"nodes":[{"title":"A","statements":[{"content":"陈述一","kind":"ai_written","citations":[]},{"content":"陈述二","kind":"ai_written","citations":[]}]}],"edges":[]}"#;
    let st = apply_extraction(&raw, &nodes, Some(&out), "m.md", v2, "m", false).unwrap();
    assert_eq!(2, st.statements, "节点上应该只有两条陈述：{}", st.statements);
    assert!(st.skipped.iter().all(|s| !s.contains("重复")), "重复陈述走的是 notes，不进 skipped");
    assert!(materials::list(&raw, &out)[0].extracted, "重提之后回到已提取");

    // 再改一次、再提一次：内容没变的仍然不许翻倍
    fs::write(raw.join("m.md"), "第一行\n第二行\n新增的第三行\n第四行").unwrap();
    let st3 = apply_extraction(&raw, &nodes, Some(&out), "m.md", v2, "m", false).unwrap();
    assert_eq!(2, st3.statements, "同样的内容重提不该把陈述堆成 4 条");
}

/// 7) 重提是**替换**不是叠加：旧版本的陈述必须消失，被删掉的节点不该留壳。
#[test]
fn 改后重提_旧版本贡献被替换() {
    let dir = tmp("revoke");
    let raw = dir.join("raw");
    let nodes = dir.join("nodes");
    let out = dir.join("out");
    fs::create_dir_all(&raw).unwrap();
    fs::write(raw.join("m.md"), "第一版").unwrap();

    let v1 = r#"{"nodes":[
        {"title":"A","statements":[{"content":"陈述一","kind":"ai_written","citations":[]}]},
        {"title":"B","statements":[{"content":"陈述二","kind":"ai_written","citations":[]}]}
    ],"edges":[]}"#;
    apply_extraction(&raw, &nodes, Some(&out), "m.md", v1, "m", false).unwrap();

    // 用户把 B 那一节删了，并把 A 的说法改了
    fs::write(raw.join("m.md"), "第二版：只剩 A，而且说法变了").unwrap();
    let v2 = r#"{"nodes":[{"title":"A","statements":[{"content":"陈述一（新版）","kind":"ai_written","citations":[]}]}],"edges":[]}"#;
    apply_extraction(&raw, &nodes, Some(&out), "m.md", v2, "m", false).unwrap();

    let mut st = NodeStore::new();
    st.load_dir(&nodes).unwrap();
    let a = st.nodes.get(&condense::extract::normalize_name("A")).expect("A 还要在");
    assert_eq!(
        vec!["陈述一（新版）".to_string()],
        a.statements.iter().map(|s| s.text.clone()).collect::<Vec<_>>(),
        "旧版本的陈述必须被替换掉，不许两代内容并存",
    );
    assert!(
        st.nodes.get(&condense::extract::normalize_name("B")).is_none(),
        "被删掉的段落对应的节点不该留一个空壳",
    );
}

/// 8) 撤销只针对**改动的那一份材料**，别把别的材料贡献的陈述一起清掉。
#[test]
fn 撤销只影响改动的那一份材料() {
    let dir = tmp("revoke2");
    let raw = dir.join("raw");
    let nodes = dir.join("nodes");
    let out = dir.join("out");
    fs::create_dir_all(&raw).unwrap();
    fs::write(raw.join("m.md"), "材料甲").unwrap();
    fs::write(raw.join("n.md"), "材料乙").unwrap();

    let a1 = r#"{"nodes":[{"title":"A","statements":[{"content":"甲的说法","kind":"ai_written","citations":[]}]}],"edges":[]}"#;
    let b1 = r#"{"nodes":[{"title":"A","statements":[{"content":"乙的说法","kind":"ai_written","citations":[]}]}],"edges":[]}"#;
    apply_extraction(&raw, &nodes, Some(&out), "m.md", a1, "m", false).unwrap();
    apply_extraction(&raw, &nodes, Some(&out), "n.md", b1, "m", false).unwrap();

    fs::write(raw.join("m.md"), "材料甲（改过）").unwrap();
    let a2 = r#"{"nodes":[{"title":"A","statements":[{"content":"甲的新说法","kind":"ai_written","citations":[]}]}],"edges":[]}"#;
    apply_extraction(&raw, &nodes, Some(&out), "m.md", a2, "m", false).unwrap();

    let mut st = NodeStore::new();
    st.load_dir(&nodes).unwrap();
    let a = st.nodes.get(&condense::extract::normalize_name("A")).unwrap();
    let texts: Vec<&str> = a.statements.iter().map(|s| s.text.as_str()).collect();
    assert!(texts.contains(&"乙的说法"), "另一份材料的贡献不许被清掉：{texts:?}");
    assert!(texts.contains(&"甲的新说法"), "改动那份的新贡献要进来：{texts:?}");
    assert!(!texts.contains(&"甲的说法"), "改动那份的旧贡献要撤掉：{texts:?}");
}

/// 9) 改材料重提：**上一版挂的边也要跟着撤**。
///
/// 边脚注里没有来源字段，来源记在提取缓存的 meta 里（`meta.edges`）。
/// 不撤边的话，删掉的段落对应的关系会永远留在图上——「陈述更新了，关系还是老一版」。
#[test]
fn 改后重提_旧版本的边也要撤掉() {
    let dir = tmp("edgerevoke");
    let raw = dir.join("raw");
    let nodes = dir.join("nodes");
    let out = dir.join("out");
    fs::create_dir_all(&raw).unwrap();
    fs::write(raw.join("m.md"), "第一版：A 用 B").unwrap();

    let v1 = r#"{"nodes":[
        {"title":"A","statements":[{"content":"甲","kind":"ai_written","citations":[]}]},
        {"title":"B","statements":[{"content":"乙","kind":"ai_written","citations":[]}]}
    ],"edges":[{"from":"A","to":"B","type":"Use"}]}"#;
    apply_extraction(&raw, &nodes, Some(&out), "m.md", v1, "m", false).unwrap();

    let mut st = NodeStore::new();
    st.load_dir(&nodes).unwrap();
    assert!(st.has_edge("A", "Use", "B"), "第一版该挂上 A -Use-> B");

    // 用户删掉了「A 用 B」这一层关系
    fs::write(raw.join("m.md"), "第二版：只说 A").unwrap();
    let v2 = r#"{"nodes":[{"title":"A","statements":[{"content":"甲（新版）","kind":"ai_written","citations":[]}]}],"edges":[]}"#;
    apply_extraction(&raw, &nodes, Some(&out), "m.md", v2, "m", false).unwrap();

    let mut st2 = NodeStore::new();
    st2.load_dir(&nodes).unwrap();
    assert!(!st2.has_edge("A", "Use", "B"), "旧版本挂的边必须撤掉");
    assert!(
        st2.nodes.get(&condense::extract::normalize_name("B")).is_none(),
        "边的另一头如果只剩这个关系撑着，节点也该随边一起消失",
    );

    // 第三版又把关系加回来：能挂上，且不会挂两条
    fs::write(raw.join("m.md"), "第三版：A 又用 B 了").unwrap();
    let v3 = r#"{"nodes":[
        {"title":"A","statements":[{"content":"甲（三版）","kind":"ai_written","citations":[]}]},
        {"title":"B","statements":[{"content":"乙（三版）","kind":"ai_written","citations":[]}]}
    ],"edges":[{"from":"A","to":"B","type":"Use"}]}"#;
    apply_extraction(&raw, &nodes, Some(&out), "m.md", v3, "m", false).unwrap();
    let mut st3 = NodeStore::new();
    st3.load_dir(&nodes).unwrap();
    let a = st3.nodes.get(&condense::extract::normalize_name("A")).unwrap();
    let n = a.edges.iter().filter(|e| e.r#type == "Use").count();
    assert_eq!(1, n, "关系只该有一条，实际 {n}");
}

/// 10) 材料名净化：以点开头的名字必须落地成**看得见**的文件。
///
/// `list()` 会跳过 `.` 开头的名字（排除 `.DS_Store` 这类系统文件），
/// 所以材料名一旦以点开头，它就永远不出现在列表里——用户以为没导进去。
#[test]
fn 材料名以点开头要落地成可见文件() {
    for raw in [".md", "..md", ".hidden.md", "...", " .md"] {
        let safe = materials::safe_name(raw);
        assert!(
            !safe.starts_with('.'),
            "「{raw}」净化后是「{safe}」，会变成隐藏文件、从列表里消失",
        );
    }
    // 正常名字不受影响
    assert_eq!("读书笔记.md", materials::safe_name("读书笔记.md"));
    // 路径前缀照旧被剥掉
    assert_eq!("a.md", materials::safe_name("dir/sub/a.md"));
}

/// 11) 空材料在入口就该被拒：收进来之后只会白跑一次提取。
#[test]
fn 空材料不该被收进来() {
    let dir = tmp("emptyput");
    let raw = dir.join("raw");
    fs::create_dir_all(&raw).unwrap();
    for text in ["", "   ", "\n\n\t "] {
        let r = materials::put(&raw, "空.md", text);
        assert!(r.is_err(), "空白正文 {text:?} 不该被收进来");
    }
    // 正常内容仍然可以收
    assert!(materials::put(&raw, "正常.md", "有内容").is_ok());
    // 只有图片占位的材料（有正文）也要收——它不是空的
    assert!(materials::put(&raw, "图.md", "〔图：架构图〕").is_ok());
}

/// 12) **模型这次答废了，不能把上一版的贡献也一起毁掉**（S112）。
///
/// 这是撤销机制（S108）引入的破坏面：`apply_extraction` 是「先撤旧贡献，再灌新结果」。
/// 如果新结果是 0 个节点（模型给了空数组 / 全被字段名判跳过），流程变成
/// 「旧的删了、新的没有」——用户点了重提，结果比提之前更空。
/// 上层只会报一句「这篇没切出任何节点」，用户根本无法把内容找回来。
#[test]
fn 模型这次给零个节点时不能把旧贡献撤掉() {
    let dir = tmp("emptyreplace");
    let raw = dir.join("raw");
    let nodes = dir.join("nodes");
    let out = dir.join("out");
    fs::create_dir_all(&raw).unwrap();
    fs::write(raw.join("m.md"), "第一版正文").unwrap();

    let v1 = r#"{"nodes":[{"title":"A","statements":[{"content":"重要的那句","kind":"ai_written","citations":[]}]}],"edges":[]}"#;
    apply_extraction(&raw, &nodes, Some(&out), "m.md", v1, "m", false).unwrap();

    // 正文改了（触发撤销），但模型这次回了空数组
    fs::write(raw.join("m.md"), "第二版正文，改了").unwrap();
    let empty = r#"{"nodes":[],"edges":[]}"#;
    let st = apply_extraction(&raw, &nodes, Some(&out), "m.md", empty, "m", false).unwrap();
    assert_eq!(0, st.nodes, "这一次确实没切出节点");

    let mut s = NodeStore::new();
    s.load_dir(&nodes).unwrap();
    let a = s
        .nodes
        .get(&normalize_name("A"))
        .expect("模型答废了，旧节点不该跟着消失");
    assert_eq!(
        vec!["重要的那句".to_string()],
        a.statements.iter().map(|x| x.text.clone()).collect::<Vec<_>>(),
        "模型这次没给东西，就不该把上一版的内容撤掉",
    );
    // 也不能把它标成「已提取」：缓存一落，这篇材料就再也不进提取队列了，
    // 而用户刚刚才看到「这篇没切出任何节点」——两个互相矛盾的事实（S112）。
    assert!(
        !materials::list(&raw, &out)[0].extracted,
        "没切出节点就不能标已提取，否则用户没有入口重试",
    );
}

/// 13) 同上，但这次是「节点全被字段名判跳过」——也就是 S52 那个现场。
///
/// 模型把 `title` 写成 `name`，整节点被跳过。这时 `nodes` 解析出来是 0，
/// 内容全在 `skipped` 里。旧贡献同样不能被撤掉。
#[test]
fn 节点字段名不对时不能把旧贡献撤掉() {
    let dir = tmp("skippedreplace");
    let raw = dir.join("raw");
    let nodes = dir.join("nodes");
    let out = dir.join("out");
    fs::create_dir_all(&raw).unwrap();
    fs::write(raw.join("m.md"), "第一版").unwrap();

    let v1 = r#"{"nodes":[{"title":"A","statements":[{"content":"重要的那句","kind":"ai_written","citations":[]}]}],"edges":[]}"#;
    apply_extraction(&raw, &nodes, Some(&out), "m.md", v1, "m", false).unwrap();

    fs::write(raw.join("m.md"), "第二版").unwrap();
    let broken = r#"{"nodes":[{"name":"A","statements":[{"content":"新句子","kind":"ai_written","citations":[]}]}],"edges":[]}"#;
    let st = apply_extraction(&raw, &nodes, Some(&out), "m.md", broken, "m", false).unwrap();
    assert_eq!(0, st.nodes);
    assert!(!st.skipped.is_empty(), "跳过的条目要如实回报");

    let mut s = NodeStore::new();
    s.load_dir(&nodes).unwrap();
    let a = s.nodes.get(&normalize_name("A")).expect("旧节点该还在");
    assert_eq!(
        vec!["重要的那句".to_string()],
        a.statements.iter().map(|x| x.text.clone()).collect::<Vec<_>>(),
        "这次全被跳过，等于没给出新内容，旧内容必须留着",
    );
}

/// 14) 重复边要能被解释成「已存在」，不能报成「模型这次没给关系」（S112）。
///
/// 界面在「0 条关系」时会给一句解释，旧的三选一是：条目被跳过 / 源节点不存在 /
/// 「模型这次没给关系——可以重提一次试试」。但还有第四种：模型给了，全都已存在、
/// 被去重了。这时提示用户「再提一次」是让他白花一次调用。
#[test]
fn 全部重复的边要报成去重而不是没给() {
    let dir = tmp("dupedge");
    let raw = dir.join("raw");
    let nodes = dir.join("nodes");
    let out = dir.join("out");
    fs::create_dir_all(&raw).unwrap();
    fs::write(raw.join("m.md"), "甲用乙").unwrap();

    let v1 = r#"{"nodes":[
        {"title":"A","statements":[{"content":"甲","kind":"ai_written","citations":[]}]},
        {"title":"B","statements":[{"content":"乙","kind":"ai_written","citations":[]}]}
    ],"edges":[{"from":"A","to":"B","type":"Use"}]}"#;
    apply_extraction(&raw, &nodes, Some(&out), "m.md", v1, "m", false).unwrap();

    // 再提一次（同一份材料，内容没变，force 走重新贡献）：边已存在
    let st = apply_extraction(&raw, &nodes, Some(&out), "m.md", v1, "m", true).unwrap();
    assert_eq!(0, st.edges, "边已经存在，这次没有新挂上的");
    assert_eq!(1, st.dup_edges, "要去重 1 条——界面靠这个数解释「0 条关系」");
}
