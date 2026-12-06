//! S80：AI 提取的健壮性探针。
//!
//! 这些形状都是**真实模型会吐、但现有用例没覆盖**的：
//! - 陈述少了 `kind`（模型漏字段是常态）
//! - 节点 `statements` 为空（模型只给了标题）
//! - 输出里有两段代码围栏 / 结尾带解释性大括号
//!
//! 这些不是"解析器写得不好"，而是**外部输入的分布**。每一条都对应一种用户可见的坏结果：
//! 句子丢了、库里多出一个空节点、整篇提取失败。

use condense::extract::{loose_object, parse_extraction, process_content, NodeStore};

fn nodes_dir() -> std::path::PathBuf {
    let d = std::env::temp_dir().join(format!("condense-s80-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&d);
    std::fs::create_dir_all(&d).unwrap();
    d
}

/// 陈述缺 `kind` 时不能把这句话丢掉——kind 是出处标记，不是内容。
#[test]
fn 陈述缺_kind_不丢句子() {
    let raw = r#"{"nodes":[{"title":"学习","statements":[
        {"content":"学习是经验引起的持久改变。","citations":[]}
    ]}],"edges":[]}"#;
    let (nodes, _, skipped) = parse_extraction(raw, "m.md").expect("解析");
    assert_eq!(nodes.len(), 1);
    assert_eq!(
        nodes[0].statements.len(),
        1,
        "缺 kind 的陈述被整条丢掉了（skipped={skipped:?}）"
    );
    assert_eq!(nodes[0].statements[0].content, "学习是经验引起的持久改变。");
}

/// 模型把 kind 写成别的词（written / AI / 抄录）时也别丢句子。
#[test]
fn 陈述_kind_写了别词_不丢句子() {
    let raw = r#"{"nodes":[{"title":"学习","statements":[
        {"content":"学习是经验引起的持久改变。","kind":"written","citations":[]}
    ]}],"edges":[]}"#;
    let (nodes, _, _) = parse_extraction(raw, "m.md").expect("解析");
    assert_eq!(nodes[0].statements.len(), 1, "kind 不认识就丢掉 = 丢知识");
}

/// 只给标题、没有 statements 的节点不该进库（空壳节点）。
#[test]
fn 没有陈述的节点不落库() {
    let dir = nodes_dir();
    let mut store = NodeStore::new();
    store.load_dir(&dir).unwrap();
    let raw = r#"{"nodes":[
        {"title":"空壳","statements":[]},
        {"title":"学习","statements":[{"content":"学习是经验引起的持久改变。","kind":"ai_written","citations":[]}]}
    ],"edges":[]}"#;
    let p = process_content(&mut store, "m.md", raw, "m", "2026-11-06T00:00", false).expect("处理");
    assert_eq!(p.nodes, 1, "只该收下有条目的那个节点");
    assert!(
        !store.nodes.values().any(|n| n.title == "空壳"),
        "空壳节点进了库：{:?}",
        store.nodes.keys().collect::<Vec<_>>()
    );
}

/// 两段围栏：只取第一段 JSON，不该把两段连同中间的 ``` 一起切出来。
#[test]
fn 两段代码围栏_只取第一段() {
    let content = "这是第一段：\n```json\n{\"nodes\":[],\"edges\":[]}\n```\n\n补充说明：\n```json\n{\"note\":\"另一段\"}\n```\n";
    let obj = loose_object(content).expect("应当能取到 JSON");
    assert_eq!(obj, r#"{"nodes":[],"edges":[]}"#, "取到的是：{obj}");
}

/// 结尾的解释文字里出现 `}` 时，不能把解释也算进 JSON。
#[test]
fn 结尾带大括号的说明文字不乱切() {
    let content = "结果如下：\n{\"nodes\":[],\"edges\":[]}\n\n（说明：这里 {花括号} 只是举例）";
    let obj = loose_object(content).expect("应当能取到 JSON");
    assert_eq!(obj, r#"{"nodes":[],"edges":[]}"#, "取到的是：{obj}");
}

/// max_tokens 掐断：没有收尾 `}`。整篇丢光是最贵的结果——前面已经写好的
/// 那些节点是模型真的算过的，能补多少救多少。
#[test]
fn 输出被截断_保住已经写完的陈述() {
    let content = r#"```json
{"nodes":[{"title":"学习","statements":[{"content":"学习是经验引起的持久改变。","kind":"ai_written","citations":[]},{"content":"第二条写到一半被掐"#;
    let obj = loose_object(content).expect("截断也该救回一段");
    let (nodes, _, _) = parse_extraction(&obj, "m.md").expect("补出来的必须是合法 JSON：{obj}");
    assert_eq!(nodes.len(), 1, "已写完的节点不该丢：{obj}");
    assert_eq!(nodes[0].statements.len(), 1, "完整那条要保住，半截那条丢掉：{obj}");
    assert_eq!(nodes[0].statements[0].content, "学习是经验引起的持久改变。");
}

/// 说明文字里先出现一段完整花括号，不能抢走后面真正的结果对象。
#[test]
fn 说明里的假对象不抢主结果() {
    let content = "说明 {\"假\": 1} 一下：\n{\"nodes\":[],\"edges\":[]}";
    let obj = loose_object(content).expect("应当能取到 JSON");
    assert!(obj.contains("\"nodes\""), "取到的是：{obj}");
    let (nodes, edges, _) = parse_extraction(&obj, "m.md").expect("合法 JSON：{obj}");
    assert!(nodes.is_empty() && edges.is_empty());
}

/// 转义引号里的 `}` 是内容，不是结构闭合。
#[test]
fn 字符串里的引号和括号不算结构() {
    let content = r#"{"nodes":[],"edges":[],"memo":"他说 \"}\" 只是引号"}"#;
    let obj = loose_object(content).expect("应当能取到 JSON");
    assert_eq!(obj, content, "不该被字符串里的大括号提前切断：{obj}");
    let _ = parse_extraction(&obj, "m.md").expect("合法 JSON：{obj}");
}

/// S170：模型把顶层键写成 `concepts`、节点正文写成 `content`、边写成 `relations`。
/// 2026-12-04 真机两次踩到：一次整篇 0 节点，一次 2 节点被当空壳、4 条边悬空。
#[test]
fn 字段别名_concepts_content_relations_都要认() {
    let raw = r#"{
      "concepts":[{"title":"甲","content":[
        {"content":"甲是什么。","kind":"ai_written","citations":[]}
      ]}],
      "relations":[{"from":"甲","to":"乙","relation":"Mention","note":"甲提到乙。"}]
    }"#;
    let (nodes, edges, skipped) = parse_extraction(raw, "m.md").expect("别名必须能解析");
    assert_eq!(1, nodes.len(), "concepts 没被当成 nodes：skipped={skipped:?}");
    assert_eq!(1, nodes[0].statements.len(), "content 没被当成 statements");
    assert_eq!(1, edges.len(), "relations 没被当成 edges");
    assert_eq!("Mention", edges[0].etype);
}
