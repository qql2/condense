/**
 * S165：陈述与关系的冗余——「关系里已经说清的，陈述不再抄一遍」
 *
 * 真实现场（网络工程知识库，节点「USB线」）：
 *
 *   陈述  usb线-s2  需要用 USB 转串口的转换线才能实现 Console 功能。
 *   关系  USB线 ──Mention──▶ 串口线（Console线）
 *         note: USB 线本身不能配置交换机，需经 USB 转串口转换线才能实现与 Console 线相同的带外管理功能。
 *
 * 同一件事说了两遍。关系是更合适的位置（它把「谁对谁、是什么关系」说全了），
 * 陈述那一条只是抄了一遍。
 *
 * 这里测的是**提取这一步**（模型输出解析后、写节点文件前）的机器判定：
 *   - 冗余的那条不进库，但要在 built 账本与报告里看得见；
 *   - 讲「本概念自身属性」的陈述不许被删（节点必须孤立可读）；
 *   - 关系说明本身一条不许少；
 *   - 材料级幂等不许破（重跑不能多记一条冗余账）。
 */

use condense::extract::*;
use condense::node_file::{read_node, validate_citations, write_node};
use std::fs;
use std::path::Path;

/// 真实语料里那条 USB 线的原始模型输出（节点 + 关系，缩到只剩相关部分）。
const USB_RAW: &str = r#"{"nodes":[
  {"title":"串口线（Console线）","statements":[
    {"content":"串口线即 Console 线，用于连接电脑串口或 USB 转串口与设备的 Console 口。","kind":"ai_written","citations":[{"file":"m.md","line":1,"quote":"串口线即Console线，连接电脑串口或USB转串口与设备Console口，提供带外管理通道。网络不通时仍可登录设备。"}]}
  ]},
  {"title":"USB线","statements":[
    {"content":"USB 线是通用数据线，不能直接用来配置交换机。","kind":"ai_written","citations":[{"file":"m.md","line":2,"quote":"USB线是通用数据线，不能直接配置交换机，需USB转串口转换线实现Console功能。"}]},
    {"content":"需要用 USB 转串口的转换线才能实现 Console 功能。","kind":"ai_written","citations":[{"file":"m.md","line":2,"quote":"USB线是通用数据线，不能直接配置交换机，需USB转串口转换线实现Console功能。"}]}
  ]}
],"edges":[
  {"from":"USB线","to":"串口线（Console线）","type":"Mention","note":"USB 线本身不能配置交换机，需经 USB 转串口转换线才能实现与 Console 线相同的带外管理功能。"}
]}"#;

/// 冗余的那句（会被判掉）。
const REDUNDANT: &str = "需要用 USB 转串口的转换线才能实现 Console 功能。";
/// 讲 USB 线自身属性的那句（必须留下）。
const OWN_FACT: &str = "USB 线是通用数据线，不能直接用来配置交换机。";
/// 关系说明（必须原样保留）。
const EDGE_NOTE: &str =
    "USB 线本身不能配置交换机，需经 USB 转串口转换线才能实现与 Console 线相同的带外管理功能。";

fn tmp(tag: &str) -> std::path::PathBuf {
    let p = std::env::temp_dir().join(format!(
        "condense-redundancy-{}-{}-{}",
        tag,
        std::process::id(),
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_millis()
    ));
    let _ = fs::remove_dir_all(&p);
    fs::create_dir_all(&p).unwrap();
    p
}

fn raw_dir_with_material(d: &Path) {
    let raw = d.join("raw");
    fs::create_dir_all(&raw).unwrap();
    fs::write(
        raw.join("m.md"),
        "串口线即Console线，连接电脑串口或USB转串口与设备Console口，提供带外管理通道。网络不通时仍可登录设备。\n\
         USB线是通用数据线，不能直接配置交换机，需USB转串口转换线实现Console功能。\n",
    )
    .unwrap();
}

#[test]
fn 关系已说清的陈述不进库_关系说明原样保留() {
    let mut store = NodeStore::new();
    process_content(&mut store, "m.md", USB_RAW, "deepseek-flash", "t", false).unwrap();
    store.apply_edges();

    let node = store.nodes.get(&normalize_name("USB线")).expect("USB线 节点");
    let texts: Vec<&str> = node.statements.iter().map(|s| s.text.as_str()).collect();
    assert_eq!(texts.len(), 1, "冗余那条应被剔除，只剩自身属性那一条：{texts:?}");
    assert_eq!(texts[0], OWN_FACT, "留下的必须是讲 USB 线自身属性的那条");
    assert!(
        !texts.iter().any(|t| t.contains("转串口")),
        "冗余陈述不许留在库里：{texts:?}"
    );

    // 关系说明一条不许少
    assert_eq!(node.edges.len(), 1, "关系必须保留");
    assert_eq!(node.edges[0].r#type, "Mention");
    assert_eq!(node.edges[0].to, "串口线（Console线）");
    assert_eq!(node.edges[0].note_text, EDGE_NOTE, "关系说明必须逐字保留");
    // edges 两半缺一不可：边脚注在、note_id 对得上
    assert!(
        node.footnotes.iter().any(|f| f.id == node.edges[0].note_id),
        "边脚注必须在"
    );
}

#[test]
fn 冗余的陈述要报账_数量与原文都在() {
    let mut store = NodeStore::new();
    process_content(&mut store, "m.md", USB_RAW, "deepseek-flash", "t", false).unwrap();

    let red = &store.notes.redundant;
    assert_eq!(red.len(), 1, "应报出 1 条冗余：{red:?}");
    assert_eq!(red[0].node, "USB线");
    assert_eq!(red[0].text, REDUNDANT, "冗余报告里要有原文");
    assert_eq!(red[0].covered_by, EDGE_NOTE, "要说明是被哪条关系覆盖的");
    assert!(red[0].ratio >= condense::redundancy::COVER_RATIO);
}

#[test]
fn 冗余的陈述进built账本_不留痕就查不到出处() {
    let mut store = NodeStore::new();
    process_content(&mut store, "m.md", USB_RAW, "deepseek-flash", "t", false).unwrap();

    let node = store.nodes.get(&normalize_name("USB线")).unwrap();
    let ev = node
        .built
        .iter()
        .find(|b| b.via == "extract_dedup")
        .expect("必须有 extract_dedup 事件");
    assert_eq!(ev.src.as_deref(), Some("m.md"), "要记是哪份材料提的");
    let before = ev.before.as_deref().unwrap_or("");
    assert!(before.contains(REDUNDANT), "before 必须记原文：{before}");
    assert!(
        ev.after.as_deref().unwrap_or("").contains("1 条"),
        "after 要记条数：{:?}",
        ev.after
    );
    // 事件里的原文不许被凭空编造
    assert_eq!(before, REDUNDANT);
}

#[test]
fn 材料级幂等_重跑不重复记冗余账() {
    let mut store = NodeStore::new();
    process_content(&mut store, "m.md", USB_RAW, "deepseek-flash", "t", false).unwrap();
    let first = store.nodes.get(&normalize_name("USB线")).unwrap().built.len();
    // 同一份材料再来一次：材料级幂等，整体跳过
    process_content(&mut store, "m.md", USB_RAW, "deepseek-flash", "t", false).unwrap();
    let node = store.nodes.get(&normalize_name("USB线")).unwrap();
    assert_eq!(node.built.len(), first, "幂等重跑不许多记事件");
    assert_eq!(
        node.built.iter().filter(|b| b.via == "extract_dedup").count(),
        1,
        "幂等重跑不许多记冗余账"
    );
    assert_eq!(node.statements.len(), 1, "陈述不许翻倍");
}

#[test]
fn 落盘后逐字节幂等_引文校验仍全绿() {
    let d = tmp("apply");
    let (raw, nodes, out) = (d.join("raw"), d.join("nodes"), d.join("out"));
    fs::create_dir_all(&raw).unwrap();
    fs::create_dir_all(&out).unwrap();
    raw_dir_with_material(&d);

    let st = apply_extraction(
        &raw,
        &nodes,
        Some(&out),
        "m.md",
        USB_RAW,
        "deepseek-flash",
        false,
    )
    .unwrap();
    assert_eq!(st.redundant.len(), 1, "报告里要有冗余条目");
    assert_eq!(st.redundant[0].text, REDUNDANT);

    let p = nodes.join(format!("{}.md", condense::node_file::title_to_filename("USB线")));
    let text = fs::read_to_string(&p).unwrap();
    let node = read_node(&text).unwrap();
    // 冗余那句**不进陈述**。
    //
    // 断言不能拿整份文件去 `contains`：那句原文会作为 `extract_dedup` 的 `before`
    // 留在 front matter 的构建账本里（S165 的反面要求——被剔掉的必须查得到出处）。
    // 「进正文」指的是进陈述，所以判据落在解析后的 statements 上。
    assert!(
        !node.statements.iter().any(|s| s.text == REDUNDANT),
        "冗余陈述不许进陈述：{:?}",
        node.statements.iter().map(|s| &s.text).collect::<Vec<_>>()
    );
    assert!(
        text.contains(REDUNDANT),
        "但它必须留在构建账本里（before），否则「模型写了却没进库」查不清"
    );
    // 关系说明在正文里（边的两半）
    assert!(text.contains("串口线（Console线）"), "关系必须落盘");
    assert_eq!(node.edges.len(), 1);
    assert_eq!(node.edges[0].note_text, EDGE_NOTE);

    // 引文逐字校验仍通过
    let v = validate_citations(&node, &raw);
    assert!(v.ok, "引文校验必须全绿：{:?}", v.errors);

    // 读回重写逐字节一致
    let again = write_node(&node).unwrap();
    assert_eq!(again, text, "read→write 必须逐字节一致");

    let _ = fs::remove_dir_all(&d);
}

#[test]
fn 讲本概念自身属性的陈述不删() {
    // 没有关系说明的同一条陈述：留
    let raw = r#"{"nodes":[{"title":"USB线","statements":[
      {"content":"需要用 USB 转串口的转换线才能实现 Console 功能。","kind":"ai_written","citations":[{"file":"m.md","line":1,"quote":"x"}]}
    ]}],"edges":[]}"#;
    let mut store = NodeStore::new();
    process_content(&mut store, "m.md", raw, "deepseek-flash", "t", false).unwrap();
    let node = store.nodes.get(&normalize_name("USB线")).unwrap();
    assert_eq!(node.statements.len(), 1, "没有关系就没有冗余可判");
    assert!(store.notes.redundant.is_empty());
}

#[test]
fn 关系说A陈述说A的反面_不许删() {
    // 关系说明说「需经转接线才能实现」，陈述说「不用转接线也能实现」——矛盾，不能删
    let raw = r#"{"nodes":[{"title":"USB线","statements":[
      {"content":"USB 线不用 USB 转串口转换线也能实现 Console 功能。","kind":"ai_written","citations":[{"file":"m.md","line":1,"quote":"x"}]}
    ]}],"edges":[
      {"from":"USB线","to":"串口线（Console线）","type":"Mention","note":"USB 线本身不能配置交换机，需经 USB 转串口转换线才能实现与 Console 线相同的带外管理功能。"}
    ]}"#;
    let mut store = NodeStore::new();
    process_content(&mut store, "m.md", raw, "deepseek-flash", "t", false).unwrap();
    let node = store.nodes.get(&normalize_name("USB线")).unwrap();
    assert_eq!(node.statements.len(), 1, "矛盾的陈述不许删");
    assert!(store.notes.redundant.is_empty());
}

#[test]
fn 关系覆盖不到的关系不删() {
    // 陈述里多出一个关系说明没有的内容词（「直接」）→ 不许删
    let raw = r#"{"nodes":[{"title":"USB线","statements":[
      {"content":"USB 线不能直接用 USB 转串口转换线实现 Console 功能。","kind":"ai_written","citations":[{"file":"m.md","line":1,"quote":"x"}]}
    ]}],"edges":[
      {"from":"USB线","to":"串口线（Console线）","type":"Mention","note":"USB 线本身不能配置交换机，需经 USB 转串口转换线才能实现与 Console 线相同的带外管理功能。"}
    ]}"#;
    let mut store = NodeStore::new();
    process_content(&mut store, "m.md", raw, "deepseek-flash", "t", false).unwrap();
    let node = store.nodes.get(&normalize_name("USB线")).unwrap();
    assert_eq!(node.statements.len(), 1, "有新增内容的陈述不许删");
}

#[test]
fn 库里已有的关系也算数_关系优先() {
    // 第一遍：只建节点 + 关系（没有冗余陈述）
    let first = r#"{"nodes":[{"title":"USB线","statements":[
      {"content":"USB 线是通用数据线。","kind":"ai_written","citations":[{"file":"m.md","line":1,"quote":"x"}]}
    ]}],"edges":[
      {"from":"USB线","to":"串口线（Console线）","type":"Mention","note":"USB 线本身不能配置交换机，需经 USB 转串口转换线才能实现与 Console 线相同的带外管理功能。"}
    ]}"#;
    let mut store = NodeStore::new();
    process_content(&mut store, "m1.md", first, "deepseek-flash", "t", false).unwrap();
    store.apply_edges();

    // 第二遍：另一份材料又送来一条被关系说清的陈述 → 关系已经有了，就不该再存
    let second = r#"{"nodes":[{"title":"USB线","statements":[
      {"content":"需要用 USB 转串口的转换线才能实现 Console 功能。","kind":"ai_written","citations":[{"file":"m.md","line":1,"quote":"x"}]}
    ]}],"edges":[]}"#;
    process_content(&mut store, "m2.md", second, "deepseek-flash", "t", false).unwrap();
    let node = store.nodes.get(&normalize_name("USB线")).unwrap();
    assert_eq!(node.statements.len(), 1, "被既有关系覆盖的陈述不该入库");
    assert_eq!(store.notes.redundant.len(), 1);
    assert_eq!(store.notes.redundant[0].text, REDUNDANT);
}
