//! 对话会话存档（S13）：`<知识库根>/sessions/<id>.json`
//!
//! **为什么在 core 而不是各端自己写**：Web 端 2026-10 就定下了这个格式（D27e），
//! 手机端如果另写一份，就是「同一件事两份实现」——S12-6 刚清掉的那种。更要紧的是：
//! 会话目录跟着知识库走（`repos/<name>/sessions/`），手机聊的电脑上能看到，反之亦然。
//! 两份实现做不到这个，除非格式逐字一致——那不如只有一份。
//!
//! 格式（与 Web 端零差异，字段顺序也照抄，方便逐字对比）：
//!
//! ```json
//! {"id":"abc123","node":"某个节点","created":"2026-10-31T14:00:00+08:00",
//!  "updated":"2026-10-31T14:20:00+08:00","msgs":[{...},{...}]}
//! ```
//!
//! `msgs` 的元素**由调用方序列化好**再交进来：它们是前端的历史消息结构，
//! core 不该认识它的形状。这里只负责「把它拼进外壳、校验、原子落盘」。

use std::path::{Path, PathBuf};

use crate::json_mini::{parse_json, JsonValue};

/// 一个会话的摘要（列表用，不含消息体）。
pub struct SessionMeta {
    pub id: String,
    /// 会话属于哪个节点（节点 title，与 md 里的 title 逐字一致）
    pub node: String,
    pub created: String,
    pub updated: String,
    /// 消息条数。用来在列表里显示「聊了多少轮」，也用来识别空会话。
    pub turns: usize,
}

/// 会话目录：`<知识库根>/sessions`。与 `nodes/` 同级——Web 端 `sessions_dir` 同一约定。
pub fn dir(root: &Path) -> PathBuf {
    root.join("sessions")
}

/// 会话 id 白名单：只允许字母数字，≤32。**防路径穿越**——id 会拼进文件名，
/// 允许 `.` 或 `/` 就能写出 `../../../etc/passwd` 这种事。
fn safe_id(id: &str) -> bool {
    !id.is_empty() && id.len() <= 32 && id.chars().all(|c| c.is_ascii_alphanumeric())
}

/// 全量覆盖写一个会话。前端每轮把完整历史带上，所以天然幂等。
///
/// `msgs_json` 必须是合法的 JSON 数组原文（`[{...},{...}]`）。
/// **落盘前先 parse**：手拼 JSON 写坏了，丢的不是一条记录，是整段对话——
/// Web 端在 goals.json 上栽过一次，这里不再赌。
pub fn save(root: &Path, id: &str, node: &str, msgs_json: &str) -> Result<(), String> {
    if !safe_id(id) {
        return Err(format!("非法会话 id: {id}"));
    }
    let d = dir(root);
    std::fs::create_dir_all(&d).map_err(|e| format!("建会话目录: {e}"))?;
    let p = d.join(format!("{id}.json"));

    // created 只在第一次写时定，之后每次都沿用——否则「这个会话从哪天开始」会一直往后漂，
    // 列表按 created 排的时候看不出「谁先聊的」。
    let created = std::fs::read_to_string(&p)
        .ok()
        .and_then(|s| parse_json(&s).ok())
        .and_then(|j| j.get("created").and_then(|v| v.as_str()).map(str::to_string))
        .unwrap_or_else(crate::extract::now_shanghai);

    let out = format!(
        r#"{{"id":"{}","node":"{}","created":"{}","updated":"{}","msgs":{}}}"#,
        crate::extract::json_escape(id),
        crate::extract::json_escape(node),
        created,
        crate::extract::now_shanghai(),
        msgs_json,
    );
    parse_json(&out).map_err(|e| format!("会话 JSON 非法，拒绝写盘: {e}"))?;
    crate::fsutil::atomic_write(&p, out.as_bytes()).map_err(|e| format!("写会话: {e}"))
}

/// 读一个会话，返回**完整 JSON 原文**。
///
/// 返回原文而不是解析后的结构：`msgs` 的形状由前端定义，core 不该认识它。
pub fn load(root: &Path, id: &str) -> Result<String, String> {
    if !safe_id(id) {
        return Err(format!("非法会话 id: {id}"));
    }
    std::fs::read_to_string(dir(root).join(format!("{id}.json")))
        .map_err(|_| format!("会话不存在: {id}"))
}

/// 列会话摘要，**最近更新的在前**。
///
/// `node` 非空时只列该节点的会话（手机端按节点找「上次聊到哪」就是这个用法）。
/// 坏文件跳过而不是整批失败：一个手改坏的会话不该让整个列表消失。
pub fn list(root: &Path, node: Option<&str>) -> Vec<SessionMeta> {
    let mut out = Vec::new();
    let Ok(rd) = std::fs::read_dir(dir(root)) else {
        return out;
    };
    for e in rd.filter_map(|e| e.ok()) {
        let p = e.path();
        if p.extension().and_then(|x| x.to_str()) != Some("json") {
            continue;
        }
        let Ok(raw) = std::fs::read_to_string(&p) else { continue };
        let Ok(j) = parse_json(&raw) else { continue };
        let s = |k: &str| j.get(k).and_then(|v| v.as_str()).unwrap_or("").to_string();
        let n = s("node");
        if let Some(want) = node {
            if n != want {
                continue;
            }
        }
        let turns = match j.get("msgs") {
            Some(JsonValue::Arr(a)) => a.len(),
            _ => 0,
        };
        out.push(SessionMeta {
            id: s("id"),
            node: n,
            created: s("created"),
            updated: s("updated"),
            turns,
        });
    }
    out.sort_by(|a, b| b.updated.cmp(&a.updated));
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tmp(tag: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("condense-sess-{tag}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    const MSGS: &str = r#"[{"role":"user","content":"一"},{"role":"assistant","content":"二"}]"#;

    #[test]
    fn 存了能读回来且字段一致() {
        let root = tmp("a");
        save(&root, "abc123", "某个节点", MSGS).unwrap();
        let raw = load(&root, "abc123").unwrap();
        assert!(raw.contains(r#""id":"abc123""#));
        assert!(raw.contains(r#""node":"某个节点""#));
        assert!(raw.contains(r#""msgs":[{"role":"user""#));
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn 覆盖写保留_created_但更新_updated() {
        let root = tmp("b");
        save(&root, "s1", "n", MSGS).unwrap();
        let first = load(&root, "s1").unwrap();
        let created1 = first
            .split(r#""created":""#)
            .nth(1)
            .and_then(|x| x.split('"').next())
            .unwrap()
            .to_string();
        // 睡 1 秒让 updated 至少有机会不同；同秒也算通过（只验证 created 不变）
        std::thread::sleep(std::time::Duration::from_millis(1100));
        save(&root, "s1", "n", r#"[{"role":"user","content":"三"}]"#).unwrap();
        let second = load(&root, "s1").unwrap();
        let created2 = second
            .split(r#""created":""#)
            .nth(1)
            .and_then(|x| x.split('"').next())
            .unwrap()
            .to_string();
        assert_eq!(created1, created2, "created 不该被覆盖写改掉");
        assert!(second.contains("三"), "内容应换成新的");
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn 非法_id_被拒_防路径穿越() {
        let root = tmp("c");
        for bad in ["../x", "a/b", "a.b", "", "x".repeat(33).as_str()] {
            assert!(save(&root, bad, "n", MSGS).is_err(), "应拒绝：{bad}");
            assert!(load(&root, bad).is_err(), "应拒绝：{bad}");
        }
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn 非法_msgs_拒绝写盘() {
        let root = tmp("d");
        // 少一个右括号：手拼坏了就不该落盘
        assert!(save(&root, "s1", "n", r#"[{"role":"user""#).is_err());
        assert!(load(&root, "s1").is_err(), "失败时不该留下半截文件");
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn 列表按更新时间倒序且能按节点过滤() {
        let root = tmp("e");
        save(&root, "old1", "甲", MSGS).unwrap();
        std::thread::sleep(std::time::Duration::from_millis(1100));
        save(&root, "new1", "乙", MSGS).unwrap();
        std::thread::sleep(std::time::Duration::from_millis(1100));
        save(&root, "new2", "甲", MSGS).unwrap();

        let all = list(&root, None);
        assert_eq!(all.len(), 3);
        assert_eq!(all[0].id, "new2", "最近更新的在前");
        assert_eq!(all[0].turns, 2);

        let only_jia = list(&root, Some("甲"));
        assert_eq!(only_jia.len(), 2);
        assert!(only_jia.iter().all(|m| m.node == "甲"));
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn 坏文件不拖累整个列表() {
        let root = tmp("f");
        save(&root, "good", "n", MSGS).unwrap();
        std::fs::write(dir(&root).join("broken.json"), "{不是 json").unwrap();
        let l = list(&root, None);
        assert_eq!(l.len(), 1, "坏文件跳过，好文件照列");
        assert_eq!(l[0].id, "good");
        let _ = std::fs::remove_dir_all(&root);
    }
}
