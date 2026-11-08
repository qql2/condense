//! 原材料目录（`raw/`）：列清单、收一篇、归档。
//!
//! 与提取缓存（`out/<材料名>.json`）是同一件事的两半：
//! **「这篇提取过没有」只有一个判据——缓存文件在不在、读不读得出。**
//! 之前手机端另立了一个标记文件（`raw/.extracted/<名>`），PC 端用缓存，
//! 于是同一条材料在两台机器上「已提取」状态不一致：手机说提过、电脑又提一遍，
//! 白花一次模型调用，还因为材料级幂等而写不进去任何东西——事后极难解释。

use std::path::{Path, PathBuf};

/// 单篇上限 2MB：和 Web 端一致（提示词要塞下全文，模型也读不完更大的）。
pub const MAX_BYTES: usize = 2 * 1024 * 1024;

pub const ARCHIVE_DIR: &str = ".archive";

/// 一篇材料。`extracted` 由缓存文件判定，不由标记文件。
pub struct Material {
    pub name: String,
    pub bytes: u64,
    pub extracted: bool,
}

/// 文件名只做最小净化：去掉路径分隔符与控制字符。**不改扩展名、不改大小写**——
/// 文件名是材料的身份，改名等于换了一篇材料（引文全靠它对齐）。
pub fn safe_name(name: &str) -> String {
    let base = name.rsplit('/').next().unwrap_or(name);
    let cleaned: String = base
        .chars()
        .filter(|c| !c.is_control() && *c != '/' && *c != '\\')
        .collect();
    // 开头的点 = 隐藏文件，而 `list()` 明确跳过 `.` 开头的名字（排除 .DS_Store 之类）。
    // 于是「材料名以点开头」会变成一份永远显示不出来的材料——用户以为没导进去（S110）。
    let trimmed = cleaned.trim().trim_start_matches('.').trim().to_string();
    if trimmed.is_empty() { "material.md".to_string() } else { trimmed }
}

/// 提取缓存路径（`out/<材料名>.json`）。与 CLI 的 `--out` 同一约定。
pub fn cache_path(out_dir: &Path, name: &str) -> PathBuf {
    out_dir.join(format!("{name}.json"))
}

/// 材料正文的指纹（FNV-1a 64 位，无依赖）。
///
/// 缓存键一直是**材料文件名**，这有个致命后果：用户在电脑上改了正文、同步回手机，
/// 文件名没变 → 缓存还在 → 界面仍显示「已提取」，而且没有人能重新提它。
/// 所以缓存里记一份正文指纹，比对不上就判失效（S107）。
pub fn content_hash(bytes: &[u8]) -> u64 {
    let mut h: u64 = 0xcbf2_9ce4_8422_2325;
    for b in bytes {
        h ^= *b as u64;
        h = h.wrapping_mul(0x0000_0100_0000_01b3);
    }
    h
}

/// 读材料正文算指纹；读不到（文件没了）返回 None。
///
/// 存成 16 位十六进制字符串而不是数字：u64 超过 i64::MAX 时，
/// 数字形式在解析器里会掉精度/被判非法，字符串没有这个问题。
pub fn src_hash_of(raw_dir: &Path, name: &str) -> Option<String> {
    std::fs::read(raw_dir.join(name))
        .ok()
        .map(|b| format!("{:016x}", content_hash(&b)))
}

/// 缓存可用 = 文件存在且能解析出非空 content。
///
/// 与 `run_extract` 里那段判据**必须一致**：中断写坏的、被截断的空响应混在里面，
/// 会让每次重跑都撞同一条死路（解析失败），而用户只看到「提取没反应」。
pub fn cache_usable(raw_dir: &Path, out_dir: &Path, name: &str) -> bool {
    let p = cache_path(out_dir, name);
    let raw = match std::fs::read_to_string(&p) {
        Ok(r) => r,
        Err(_) => return false,
    };
    let j = match crate::json_mini::parse_json(&raw) {
        Ok(j) => j,
        Err(_) => return false,
    };
    if !j
        .get("content")
        .and_then(|c| c.as_str())
        .map(|c| !c.trim().is_empty())
        .unwrap_or(false)
    {
        return false;
    }
    // 正文改过 ⇒ 缓存作废。老缓存没记指纹（升级前的），只能按「可用」处理，
    // 否则升级当天全库的材料都会被打回未提取，用户以为数据丢了。
    if let Some(old) = j
        .get("meta")
        .and_then(|m| m.get("src_hash"))
        .and_then(|h| h.as_str())
    {
        if let Some(now) = src_hash_of(raw_dir, name) {
            return now == old;
        }
    }
    true
}

/// 一份材料贡献过的边（from 节点 key / 类型 / 目标标题）。
pub type EdgeTriple = (String, String, String);

/// 读缓存 meta 里记录的「这份材料挂上的边」。
///
/// 边脚注里没有来源字段（apply_edges 拿不到 src 上下文），要给「改材料重提」提供
/// 撤销依据，只能把来源记在**缓存**里——缓存是私有产物，不碰节点文件的共享格式（S109）。
pub fn read_cache_edges(out_dir: &Path, name: &str) -> Vec<EdgeTriple> {
    let raw = match std::fs::read_to_string(cache_path(out_dir, name)) {
        Ok(r) => r,
        Err(_) => return Vec::new(),
    };
    let j = match crate::json_mini::parse_json(&raw) {
        Ok(j) => j,
        Err(_) => return Vec::new(),
    };
    let Some(list) = j.get("meta").and_then(|m| m.get("edges")).and_then(|e| e.as_arr()) else {
        return Vec::new();
    };
    let mut out = Vec::new();
    for item in list {
        let Some(xs) = item.as_arr() else { continue };
        if xs.len() != 3 { continue; }
        let (Some(a), Some(b), Some(c)) = (xs[0].as_str(), xs[1].as_str(), xs[2].as_str()) else { continue };
        out.push((a.to_string(), b.to_string(), c.to_string()));
    }
    out
}

/// 序列化成 meta 里的紧凑数组：`[["from","类型","to"], …]`。
pub fn edges_json(edges: &[EdgeTriple]) -> String {
    let items: Vec<String> = edges
        .iter()
        .map(|(a, b, c)| format!("[\"{}\",\"{}\",\"{}\"]", escape(a), escape(b), escape(c)))
        .collect();
    format!("[{}]", items.join(","))
}

fn escape(s: &str) -> String {
    crate::extract::json_escape(s)
}

/// 缓存里的指纹和现在的正文对不上 = 材料改过了（没有指纹的老缓存不算改过）。
pub fn cache_stale(raw_dir: &Path, out_dir: Option<&Path>, name: &str) -> bool {
    let Some(out) = out_dir else { return false };
    let raw = match std::fs::read_to_string(cache_path(out, name)) {
        Ok(r) => r,
        Err(_) => return false,     // 没有缓存 = 第一次提，谈不上「改过」
    };
    let j = match crate::json_mini::parse_json(&raw) {
        Ok(j) => j,
        Err(_) => return false,
    };
    let Some(old) = j.get("meta").and_then(|m| m.get("src_hash")).and_then(|h| h.as_str()) else {
        return false;
    };
    match src_hash_of(raw_dir, name) {
        Some(now) => now != old,
        None => false,
    }
}

/// 写提取缓存（`out/<材料名>.json`）。格式与 CLI 完全一致——手机与电脑共用同一份缓存，
/// 谁先提过，另一边重跑就直接命中，不重复花模型的钱。
pub fn write_cache(out_dir: &Path, name: &str, content: &str, meta_json: &str) -> Result<(), String> {
    std::fs::create_dir_all(out_dir).map_err(|e| format!("建不了 out 目录：{e}"))?;
    let body = format!(
        "{{\"meta\":{meta_json},\"content\":\"{}\"}}",
        crate::extract::json_escape(content)
    );
    crate::fsutil::atomic_write(&cache_path(out_dir, name), body.as_bytes())
        .map_err(|e| format!("写缓存失败：{e}"))
}

/// 列材料。只认 `.md` / `.txt`：其余文件（`.DS_Store`、用户的草稿 docx）不是材料，
/// 列出来只会让人以为「导入漏了」。
pub fn list(raw_dir: &Path, out_dir: &Path) -> Vec<Material> {
    let mut names: Vec<String> = std::fs::read_dir(raw_dir)
        .map(|rd| {
            rd.filter_map(|e| e.ok())
                .filter(|e| e.path().is_file())
                .map(|e| e.file_name().to_string_lossy().to_string())
                .filter(|n| (n.ends_with(".md") || n.ends_with(".txt")) && !n.starts_with('.'))
                .collect()
        })
        .unwrap_or_default();
    names.sort();
    names
        .into_iter()
        .map(|n| {
            let bytes = std::fs::metadata(raw_dir.join(&n)).map(|m| m.len()).unwrap_or(0);
            let extracted = cache_usable(raw_dir, out_dir, &n);
            Material { name: n, bytes, extracted }
        })
        .collect()
}

/// 收一篇材料。返回落盘用的文件名（已净化）。
///
/// **同名跳过不覆盖**：覆盖等于悄悄换掉别人已经提取过的依据，那一批节点的引文会集体失效，
/// 而节点还在库里——这是最难查的一类数据损坏。
pub fn put(raw_dir: &Path, name: &str, text: &str) -> Result<String, String> {
    let safe = safe_name(name);
    if !(safe.ends_with(".md") || safe.ends_with(".txt")) {
        return Err(format!("{safe} 不是 .md/.txt"));
    }
    if text.trim().is_empty() {
        // 空材料收进来只有一个后果：用户点提取、模型对着空正文硬想、最后报
        // 「这篇没切出任何节点」，还白付一次调用。在入口就拒掉（S110）。
        return Err("内容是空的".to_string());
    }
    if text.len() > MAX_BYTES {
        return Err("超过 2MB".to_string());
    }
    std::fs::create_dir_all(raw_dir).map_err(|e| format!("建不了目录：{e}"))?;
    let target = raw_dir.join(&safe);
    if target.exists() {
        return Err("已有同名材料".to_string());
    }
    crate::fsutil::atomic_write(&target, text.as_bytes()).map_err(|e| format!("写 {safe} 失败：{e}"))?;
    Ok(safe)
}

/// 归档一份材料（移到 `raw/.archive/`）。**归档不删除**：和清除图谱同一条纪律，可找回。
pub fn archive(raw_dir: &Path, name: &str) -> Result<(), String> {
    let from = raw_dir.join(name);
    if !from.is_file() {
        return Err("文件不在了".to_string());
    }
    let arch = raw_dir.join(ARCHIVE_DIR);
    std::fs::create_dir_all(&arch).map_err(|e| format!("建不了归档目录：{e}"))?;
    std::fs::rename(&from, arch.join(name)).map_err(|e| format!("移动失败：{e}"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn 文件名净化不碰扩展名与大小写() {
        assert_eq!(safe_name("Material One.MD"), "Material One.MD");
        assert_eq!(safe_name("../../etc/passwd"), "passwd");
        assert_eq!(safe_name("a\u{0}b.md"), "ab.md");
        assert_eq!(safe_name("   "), "material.md");
    }

    #[test]
    fn 同名重复收取被拒() {
        let dir = std::env::temp_dir().join(format!("condense-mat-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        assert_eq!(put(&dir, "a.md", "一").unwrap(), "a.md");
        assert!(put(&dir, "a.md", "二").unwrap_err().contains("同名"));
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn 已提取由缓存判定() {
        let root = std::env::temp_dir().join(format!("condense-mat2-{}", std::process::id()));
        let raw = root.join("raw");
        let out = root.join("out");
        let _ = std::fs::remove_dir_all(&root);
        put(&raw, "b.md", "正文").unwrap();
        assert!(!list(&raw, &out)[0].extracted);
        std::fs::create_dir_all(&out).unwrap();
        // 坏缓存（空 content）不算已提取——否则重跑永远撞同一条死路
        std::fs::write(cache_path(&out, "b.md"), "{\"content\":\"\"}").unwrap();
        assert!(!list(&raw, &out)[0].extracted);
        std::fs::write(cache_path(&out, "b.md"), "{\"content\":\"{}\"}").unwrap();
        assert!(list(&raw, &out)[0].extracted);
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn 只列_md_与_txt_隐藏文件不列() {
        let root = std::env::temp_dir().join(format!("condense-mat3-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&root);
        std::fs::create_dir_all(&root).unwrap();
        for n in [".md", "a.md", "b.txt", "c.docx", ".DS_Store", ".hidden.md"] {
            std::fs::write(root.join(n), "x").unwrap();
        }
        let names: Vec<String> = list(&root, &root.join("out")).into_iter().map(|m| m.name).collect();
        // 隐藏文件连 .md 后缀都不算：同步残留与系统垃圾不该出现在材料列表里
        assert_eq!(names, vec!["a.md", "b.txt"]);
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn 归档是移动不是删除() {
        let root = std::env::temp_dir().join(format!("condense-mat4-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&root);
        put(&root, "c.md", "正文").unwrap();
        archive(&root, "c.md").unwrap();
        assert!(!root.join("c.md").exists());
        // 原文还在，只是搬进了 .archive ——「可找回」不是一句口号
        assert_eq!(std::fs::read_to_string(root.join(ARCHIVE_DIR).join("c.md")).unwrap(), "正文");
        // 归档后不该再列出来，否则界面会一直显示一堆已归档的材料
        assert!(list(&root, &root.join("out")).is_empty());
        assert!(archive(&root, "c.md").is_err());
        let _ = std::fs::remove_dir_all(&root);
    }
}
