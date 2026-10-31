/**
 * edge_types —— D21a 边类型受控词表（把「机器可读」升级成「强类型」）
 *
 * 词表是数据（data/edge_types.json，每仓库一份），不是硬编码枚举：
 *   - LLM 提取时只能从词表选 type；词表外的新类型照常落盘（数据不丢），
 *     但提取完成后会作为「新类型提名」进质检台——批准才入表，下次提取才可用
 *   - 定义一句话 + 提名带出现次数，审批时有判断依据
 *
 * 零依赖纪律：json_mini 解析，手拼写出（与 compare.rs 同款）。
 */

use std::collections::BTreeMap;
use std::path::Path;

// 这里不用 `use std::fs`：本文件内部一律写全 `std::fs::`，与「数据落盘」有关的调用
// 在代码审查时一眼可见（后面几处都是写用户数据的地方）。
use crate::node_file::is_node_path;
use crate::json_mini::parse_json;
use crate::fsutil::atomic_write;

pub struct EdgeType {
    pub name: String,
    pub definition: String,
}

/// 读词表。文件不存在/坏 JSON → 返回内置默认（5 类，来自 2026-10-17 现有图实测分布）。
pub fn load(path: &Path) -> Vec<EdgeType> {
    let fallback = || {
        [
            ("Child", "层级：A 是 B 的子项/特例"),
            ("Use", "使用/依赖：A 的功能依赖 B"),
            ("Base", "基础：A 建立在 B 之上"),
            ("Mention", "提及：A 的陈述引用了 B 的内容"),
            ("Contradicts", "矛盾：A 与 B 对同一事实说法相左"),
        ]
        .iter()
        .map(|(n, d)| EdgeType { name: n.to_string(), definition: d.to_string() })
        .collect()
    };
    let text = match std::fs::read_to_string(path) {
        Ok(t) => t,
        Err(_) => return fallback(),
    };
    let j = match parse_json(&text) {
        Ok(j) => j,
        Err(_) => return fallback(),
    };
    let Some(arr) = j.get("types").and_then(|v| v.as_arr()) else {
        return fallback();
    };
    let out: Vec<EdgeType> = arr
        .iter()
        .filter_map(|it| {
            Some(EdgeType {
                name: it.get("type")?.as_str()?.to_string(),
                definition: it.get("definition").and_then(|v| v.as_str()).unwrap_or("").to_string(),
            })
        })
        .collect();
    if out.is_empty() { fallback() } else { out }
}

/// 词表内判定（归一化宽口径，与图谱边匹配同口径）
pub fn is_known(vocab: &[EdgeType], t: &str) -> bool {
    let k = crate::extract::normalize_name(t);
    vocab.iter().any(|e| crate::extract::normalize_name(&e.name) == k)
}

/// 渲染 prompt 注入段（仿 known_concepts 段的隔离纪律：只作参考，不是素材）
pub fn vocab_block(vocab: &[EdgeType]) -> String {
    if vocab.is_empty() {
        return String::new();
    }
    let mut s = String::from(
        "\n\n<edge_type_vocab>\n边的 type 必须从下面词表里选（选最贴切的一个）：\n",
    );
    for e in vocab {
        s.push_str(&format!("- {}：{}\n", e.name, e.definition));
    }
    s.push_str(
        "词表里都不贴切时可以用新词，但新词会进审批队列，批准前不保证稳定——\
         优先选词表。这段只是词表参考，不许从中切任何陈述或引文。\n</edge_type_vocab>",
    );
    s
}

/// 提名条目 → 提案 JSON（复用 compare 的 proposals.json 通道，kind=type）
pub fn nomination_to_json(t: &str, count: usize, src: &str, id: &str) -> String {
    let esc = |s: &str| crate::extract::json_escape(s);
    format!(
        r#"{{"kind":"type","new_title":"{}","new_footnote_id":"","old_title":"出现 {} 次","old_footnote_id":null,"rationale":"首次出现于 {}","suggestion":"批准后进入词表，下次提取可用","id":"{}"}}"#,
        esc(t),
        count,
        esc(src),
        esc(id),
    )
}

/// 从 LLM 提取输出（content JSON）里收集本次使用的边 type 及计数
pub fn collect_used_types(content: &str) -> BTreeMap<String, usize> {
    let mut out = BTreeMap::new();
    let Ok(j) = parse_json(content) else { return out };
    let Some(nodes) = j.get("nodes").and_then(|v| v.as_arr()) else { return out };
    for n in nodes {
        let Some(edges) = n.get("edges").and_then(|v| v.as_arr()) else { continue };
        for e in edges {
            if let Some(t) = e.get("type").and_then(|v| v.as_str()) {
                if !t.is_empty() {
                    *out.entry(t.to_string()).or_insert(0) += 1;
                }
            }
        }
    }
    out
}

/// 词表落盘（覆盖写）。手拼 JSON——每类一个 {type, definition}。
pub fn save(path: &Path, vocab: &[EdgeType]) -> Result<(), String> {
    if let Some(parent) = path.parent() {
        std::fs::create_dir_all(parent).map_err(|e| format!("建 {parent:?}: {e}"))?;
    }
    let items: Vec<String> = vocab
        .iter()
        .map(|t| {
            format!(
                r#"{{"type":"{}","definition":"{}"}}"#,
                crate::extract::json_escape(&t.name),
                crate::extract::json_escape(&t.definition)
            )
        })
        .collect();
    let text = format!(r#"{{"types":[{}]}}"#, items.join(","));
    atomic_write(path, text).map_err(|e| format!("写 {}: {e}", path.display()))?;
    Ok(())
}

/* ────────────────── 提名流转：扫描落盘节点 → 词表外 type → proposals.json ────────────────── */

/// 扫描节点目录里词表外的边类型，生成提名并入 proposals.json（同 id 去重）。
/// 在 serve 提取线程里比对报告之后调用；返回本次提名的类型数。
/// 提名只是草稿：批准走 /api/edge_types/approve（写词表），忽略走既有 dismiss。
pub fn scan_and_nominate(
    nodes_dir: &Path,
    vocab_path: &Path,
    proposals_path: &Path,
) -> Result<usize, String> {
    let vocab = load(vocab_path);
    let mut names: Vec<_> = std::fs::read_dir(nodes_dir)
        .map_err(|e| format!("读 {nodes_dir:?}: {e}"))?
        .filter_map(|e| e.ok().map(|e| e.path()))
        .filter(|p| is_node_path(p))
        .collect();
    names.sort();
    // 聚合：type → (边数, 用它的节点列表)
    let mut used: BTreeMap<String, (usize, Vec<String>)> = BTreeMap::new();
    for p in &names {
        let md = std::fs::read_to_string(p).map_err(|e| format!("读 {p:?}: {e}"))?;
        let node = crate::node_file::read_node(&md)
            .map_err(|e| format!("{} 解析失败: {e}", p.display()))?;
        for e in &node.edges {
            if is_known(&vocab, &e.r#type) {
                continue;
            }
            let entry = used.entry(e.r#type.clone()).or_insert((0, Vec::new()));
            entry.0 += 1;
            if !entry.1.contains(&node.title) {
                entry.1.push(node.title.clone());
            }
        }
    }
    if used.is_empty() {
        return Ok(0);
    }
    // 组提案（kind=type），与现有 proposals.json 合并去重
    let (_, mut existing) = crate::compare::read_proposals(proposals_path);
    let mut nominated = 0usize;
    for (t, (count, nodes_using)) in &used {
        let p = crate::compare::Proposal {
            kind: crate::compare::ProposalKind::Type,
            new_title: t.clone(),
            new_footnote_id: String::new(),
            old_title: format!("出现 {count} 次"),
            old_footnote_id: None,
            rationale: format!(
                "提取输出里出现了词表外的边类型「{t}」，用于 {} 等节点（边数 {count}）。词条表里没有它，不批准的话下次提取还会再提名。",
                nodes_using
                    .iter()
                    .take(3)
                    .map(|s| s.as_str())
                    .collect::<Vec<_>>()
                    .join("、")
            ),
            suggestion: "确认这是你想要的语义就批准入表（可以补一句定义）；否则忽略，并考虑在节点里改用词表内类型。".into(),
        };
        let id = p.id();
        let existed = existing.iter().any(|x| x.id() == id);
        existing.retain(|x| x.id() != id);
        existing.push(p);
        if !existed {
            nominated += 1; // 只有真正新增才算——重扫同一词表外类型不算新增（幂等）
        }
    }
    crate::compare::write_proposals(
        proposals_path,
        &crate::extract::now_shanghai(),
        &existing,
    )?;
    Ok(nominated)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn 提名扫描_词表外类型进提案_批准后幂等() {
        let tmp = std::env::temp_dir().join(format!("condense-et-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&tmp);
        std::fs::create_dir_all(tmp.join("nodes")).unwrap();
        let vp = tmp.join("edge_types.json");
        let pp = tmp.join("proposals.json");
        let vocab = load(&vp); // 默认 5 类
        save(&vp, &vocab).unwrap();

        // 造一个节点：1 条已知类型边 + 1 条词表外（Supersedes）
        let md = "---\ntitle: A\nstatus: 正式\nsrs: {due: null, interval: 0, ease: 2.5, reps: 0}\nedges:\n- {type: Use, to: B, status: 正式, note: \"[^e-1]\"}\n- {type: Supersedes, to: C, status: 候选, note: \"[^e-2]\"}\nbuilt:\n- {by: ai, at: 2026-10-17T20:00, via: extract, model: deepseek-flash, src: m.md}\n---\n\n# A\n\n陈述一。[^a-s1]\n\n<!-- ── 脚注区：正文不显示，点角标才展开 ── -->\n\n[^a-s1]: ai_written · 2026-10-17T20:00 · deepseek-flash\n     依据《m.md:1》\n     > x\n\n[^e-1]: 边说明一\n\n[^e-2]: 边说明二\n";
        atomic_write(tmp.join("nodes").join("A.md"), md).unwrap();

        let n = scan_and_nominate(tmp.join("nodes").as_path(), &vp, &pp).unwrap();
        assert_eq!(n, 1, "只有 Supersedes 一个词表外类型");
        let (_, list) = crate::compare::read_proposals(&pp);
        assert_eq!(list.len(), 1);
        assert_eq!(list[0].kind, crate::compare::ProposalKind::Type);
        assert_eq!(list[0].new_title, "Supersedes");
        assert!(list[0].old_title.contains("1 次"));

        // 幂等：重扫不再新增
        assert_eq!(scan_and_nominate(tmp.join("nodes").as_path(), &vp, &pp).unwrap(), 0);

        // 模拟批准：词表加 Supersedes → 再扫零提名
        let mut v2 = vocab;
        v2.push(EdgeType { name: "Supersedes".into(), definition: "取代".into() });
        save(&vp, &v2).unwrap();
        assert_eq!(scan_and_nominate(tmp.join("nodes").as_path(), &vp, &pp).unwrap(), 0);
        std::fs::remove_dir_all(&tmp).unwrap();
    }

    #[test]
    fn 默认词表_校验与prompt段() {
        let v = load(Path::new("/nonexistent/edge_types.json"));
        assert_eq!(v.len(), 5);
        assert!(is_known(&v, "use")); // 归一化宽口径
        assert!(is_known(&v, "Child"));
        assert!(!is_known(&v, "Supersedes"));
        let block = vocab_block(&v);
        assert!(block.contains("<edge_type_vocab>"));
        assert!(block.contains("- Child："));
    }

    #[test]
    fn 收集边类型与提名json() {
        let content = r#"{"nodes":[{"title":"A","statements":[],"edges":[{"type":"Use","to":"B"},{"type":"Use","to":"C"},{"type":"Supersedes","to":"D"}]}]}"#;
        let m = collect_used_types(content);
        assert_eq!(m.get("Use"), Some(&2));
        assert_eq!(m.get("Supersedes"), Some(&1));
        let j = nomination_to_json("Supersedes", 3, "官方-某篇.md", "type|Supersedes");
        assert!(j.contains(r#""kind":"type""#));
        assert!(j.contains(r#""new_title":"Supersedes""#));
        assert!(j.contains(r#""old_title":"出现 3 次""#));
    }
}
