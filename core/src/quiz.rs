//! 考试模式（D18）：AI 出题 / 判卷，外加出题缓存（D24）。
//!
//! **为什么下沉到 core**：Web 的 `/api/quiz/ask` 和手机端的「AI 考我」必须是同一份东西。
//! 提示词差一句话，两边的判卷标准就不一样；缓存指纹算错，就会拿旧题考新内容。
//! 原来这段逻辑整个写在 `desktop/server.rs` 里（约 60 行），手机端要用就只能抄一遍——
//! 那正是 S12 一路在收掉的「同一件事两份实现」。
//!
//! 分工：
//! - 提示词、模型调用 → `dialogue`（它已经有一份）
//! - 这儿只管**上下文从哪来、缓存怎么存、指纹怎么算**
//! - 网络/鉴权失败原样往上抛，不在这里翻译成人话（各端说法不一样）

use std::fs;
use std::hash::{Hash, Hasher};
use std::path::{Path, PathBuf};

use crate::dialogue;
use crate::extract::now_shanghai;
use crate::fsutil::atomic_write;
use crate::json_mini::parse_json;
use crate::node_file::{read_node, title_to_filename, CondenseNode};

/// 出题结果。`cached = true` 表示这次没花模型调用（命中缓存）。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AskOut {
    pub question: String,
    pub cached: bool,
}

fn node_path(root: &Path, title: &str) -> PathBuf {
    root.join("nodes").join(format!("{}.md", title_to_filename(title)))
}

/// 缓存文件：`<知识库根>/quiz/<title>.json`（与 Web 端同一位置、同一形状）。
fn cache_path(root: &Path, title: &str) -> PathBuf {
    root.join("quiz").join(format!("{}.json", title))
}

pub fn load_node(root: &Path, title: &str) -> Result<CondenseNode, String> {
    let p = node_path(root, title);
    if !p.exists() {
        return Err(format!("找不到节点「{title}」（{}）", p.display()));
    }
    let md = fs::read_to_string(&p).map_err(|e| format!("读 {} 失败: {e}", p.display()))?;
    read_node(&md).map_err(|e| format!("{}: {}", p.display(), e.0))
}

/// 缓存指纹 = 陈述条数 + 每条陈述文本。
///
/// 只认文本不认状态/时间：**内容变了旧题就该作废**，而「把候选认成正式」不该让题目白作废一次。
/// 宁可重花一次调用，也不出一张考旧内容的题。
pub fn fingerprint(node: &CondenseNode) -> String {
    let mut h = std::collections::hash_map::DefaultHasher::new();
    node.statements.len().hash(&mut h);
    for s in &node.statements {
        s.text.hash(&mut h);
    }
    format!("{:016x}", h.finish())
}

/// 读缓存，只在「文件存在 + 指纹对得上 + 题目非空」时算命中。
fn read_cache(root: &Path, title: &str, fp: &str) -> Option<String> {
    let txt = fs::read_to_string(cache_path(root, title)).ok()?;
    let j = parse_json(&txt).ok()?;
    let q = j.get("question")?.as_str()?.trim().to_string();
    if q.is_empty() {
        return None;
    }
    if j.get("statements_fp")?.as_str()? != fp {
        return None;
    }
    Some(q)
}

/// 写缓存。**失败不挡返回**：题目照常给用户，只是下次还得再花一次调用。
fn write_cache(root: &Path, title: &str, fp: &str, question: &str) {
    let p = cache_path(root, title);
    if let Some(dir) = p.parent() {
        if fs::create_dir_all(dir).is_err() {
            return;
        }
    }
    let body = format!(
        r#"{{"question":"{}","statements_fp":"{}","generated_at":"{}"}}"#,
        crate::extract::json_escape(question),
        fp,
        now_shanghai()
    );
    // 先自校验再落盘：手拼 JSON 出过一次问题（server.rs 的教训）
    if parse_json(&body).is_err() {
        return;
    }
    let _ = atomic_write(&p, body.as_bytes());
}

/// 出一道题。`force = true` 跳过缓存（用户点「换一题」）。
pub fn ask(
    root: &Path,
    title: &str,
    api_key: &str,
    model: &str,
    force: bool,
) -> Result<AskOut, String> {
    let node = load_node(root, title)?;
    let fp = fingerprint(&node);
    if !force {
        if let Some(q) = read_cache(root, title, &fp) {
            return Ok(AskOut { question: q, cached: true });
        }
    }
    let ctx = dialogue::build_context(&node, None, &[]);
    let question = dialogue::quiz_ask(api_key, model, &ctx)?;
    let question = question.trim().to_string();
    if question.is_empty() {
        return Err("模型没返回题目（返回内容为空）".into());
    }
    write_cache(root, title, &fp, &question);
    Ok(AskOut { question, cached: false })
}

/// 判卷。返回（feedback, 评分建议?）。**建议只是建议**——落不落分由学生自己点（确认门）。
pub fn grade(
    root: &Path,
    title: &str,
    api_key: &str,
    model: &str,
    question: &str,
    answer: &str,
) -> Result<(String, Option<String>), String> {
    if question.trim().is_empty() {
        return Err("question 不能为空".into());
    }
    if answer.trim().is_empty() {
        return Err("answer 不能为空（还没作答呢）".into());
    }
    let node = load_node(root, title)?;
    let ctx = dialogue::build_context(&node, None, &[]);
    dialogue::quiz_grade(api_key, model, &ctx, question, answer)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn node_with(texts: &[&str]) -> CondenseNode {
        let mut n = CondenseNode {
            title: "测试节点".into(),
            status: "正式".into(),
            aliases: Vec::new(),
            srs: crate::node_file::Srs::fresh(),
            srs_stmt: Default::default(),
            srs_edge: Default::default(),
            edges: Vec::new(),
            built: Vec::new(),
            statements: Vec::new(),
            footnotes: Vec::new(),
        };
        n.statements = texts
            .iter()
            .enumerate()
            .map(|(i, t)| crate::node_file::Statement {
                footnote_id: format!("s{}", i + 1),
                text: (*t).to_string(),
            })
            .collect();
        n
    }

    #[test]
    fn 指纹随陈述内容变化() {
        let a = node_with(&["甲", "乙"]);
        let b = node_with(&["甲", "乙"]);
        let c = node_with(&["甲", "丙"]);
        assert_eq!(fingerprint(&a), fingerprint(&b), "同样内容必须同指纹");
        assert_ne!(fingerprint(&a), fingerprint(&c), "改一个字旧题就该作废");
    }

    #[test]
    fn 缓存读写与指纹校验() {
        let dir = std::env::temp_dir().join(format!("quiz-cache-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(dir.join("nodes")).unwrap();

        write_cache(&dir, "测试节点", "abc", "第一题");
        assert_eq!(read_cache(&dir, "测试节点", "abc").as_deref(), Some("第一题"));
        assert_eq!(read_cache(&dir, "测试节点", "def"), None, "指纹不符必须视为未命中");

        write_cache(&dir, "测试节点", "abc", "第二题");
        assert_eq!(read_cache(&dir, "测试节点", "abc").as_deref(), Some("第二题"));

        let bad = dir.join("quiz").join("坏缓存.json");
        fs::write(&bad, "{ 这不是 JSON").unwrap();
        assert_eq!(read_cache(&dir, "坏缓存", "abc"), None, "坏缓存不能把功能拖死");

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn 缺节点时给出可读错误() {
        let dir = std::env::temp_dir().join(format!("quiz-miss-{}", std::process::id()));
        fs::create_dir_all(dir.join("nodes")).unwrap();
        let e = load_node(&dir, "不存在的节点").unwrap_err();
        assert!(e.contains("找不到节点"), "{e}");
        let _ = fs::remove_dir_all(&dir);
    }
}
