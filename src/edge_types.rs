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

use crate::json_mini::{parse_json, JsonValue};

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

#[cfg(test)]
mod tests {
    use super::*;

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
