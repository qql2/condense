//! 知识库（仓库）的目录规则 —— 多端共用一份。
//!
//! **为什么要有这个模块**：目录布局这件事本来就跨端（PC 的 `data/repos/`、手机的
//! `<Documents>/Condense/repos/`），各端各写一套的后果不是「代码重复」那么轻——
//! 是「PC 的库名叫 default 在根上、手机的在 repos/default」这类**语义分叉**，
//! 同步过去之后两边指向不同目录，用户看到的是数据「丢了一半」。
//!
//! 这里只放**纯路径与纯文件操作**：不读环境变量、不碰 Context、不知道 SharedPreferences。
//! 各端自己决定 base 在哪（手机可能是 /sdcard 也可能是私有目录），规则一致。
//!
//! 约定：
//! ```text
//! <base>/repos/<name>/nodes     所有库，包括默认库（default）
//! <base>/repos/<name>/raw       原材料
//! <base>/repos/<name>/...       各端自己的辅助目录（quiz/backup/cache/archive）
//! ```
//! 默认库也叫 `default`，**不再躺在 base 根上**（S24 之前是两套位置）。

use std::fs;
use std::path::{Path, PathBuf};

use crate::node_file::is_node_path;

/// 所有库的容器目录名。
pub const REPOS_DIR: &str = "repos";

/// 默认库的目录名。
pub const DEFAULT_REPO: &str = "default";

/// 库名长度上限（会拼进路径，太长在文件系统上会被截断或报错）。
const MAX_NAME_LEN: usize = 32;

pub fn repos_dir(base: &Path) -> PathBuf {
    base.join(REPOS_DIR)
}

/// 某个库的根：`<base>/repos/<name>`。
pub fn repo_dir(base: &Path, name: &str) -> PathBuf {
    repos_dir(base).join(name)
}

pub fn default_repo_dir(base: &Path) -> PathBuf {
    repo_dir(base, DEFAULT_REPO)
}

/// 库里的节点目录。
pub fn nodes_dir(repo_root: &Path) -> PathBuf {
    repo_root.join("nodes")
}

/// 库名校验：建库与改名共用。
///
/// 名字会拼进路径，所以这不是审美问题：`..`、`/`、`.` 一律拒绝。
/// 只允许字母、数字、汉字、`-`、`_`，长度 1~32。
pub fn validate_name(raw: &str) -> Result<String, String> {
    let name = raw.trim();
    if name.is_empty() {
        return Err("名字不能为空".into());
    }
    if name.chars().count() > MAX_NAME_LEN {
        return Err(format!("名字最多 {MAX_NAME_LEN} 个字"));
    }
    if !name
        .chars()
        .all(|c| c.is_alphanumeric() || c == '-' || c == '_')
    {
        return Err("名字只能用字母、数字、汉字、- 和 _".into());
    }
    Ok(name.to_string())
}

/// 一个库的登记信息。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RepoEntry {
    pub name: String,
    pub root: PathBuf,
    pub is_default: bool,
}

/// 列出 `base` 下的所有库 = `repos/*` 里带 `nodes/` 的目录。
///
/// 只认带 `nodes/` 的：一个空目录不是库，列出来只会让人点进去看到空白。
pub fn list(base: &Path) -> Vec<RepoEntry> {
    let mut out = Vec::new();
    let Ok(rd) = fs::read_dir(repos_dir(base)) else {
        return out;
    };
    for e in rd.filter_map(|e| e.ok()) {
        let p = e.path();
        if !p.is_dir() || !nodes_dir(&p).is_dir() {
            continue;
        }
        let name = match p.file_name().and_then(|s| s.to_str()) {
            Some(s) => s.to_string(),
            None => continue,
        };
        let is_default = name == DEFAULT_REPO;
        out.push(RepoEntry { name, root: p, is_default });
    }
    // 默认库排最前，其余按名字
    out.sort_by(|a, b| b.is_default.cmp(&a.is_default).then_with(|| a.name.cmp(&b.name)));
    out
}

/// 默认库不存在时建一个空的。
pub fn ensure_default(base: &Path) -> Result<PathBuf, String> {
    let def = default_repo_dir(base);
    let nodes = nodes_dir(&def);
    if !nodes.is_dir() {
        fs::create_dir_all(&nodes).map_err(|e| format!("建 {} 失败: {e}", nodes.display()))?;
    }
    Ok(def)
}

/// 改名：**改的是目录名**，库的身份就是目录。
pub fn rename(base: &Path, old: &str, raw_new: &str) -> Result<PathBuf, String> {
    let new = validate_name(raw_new)?;
    if old == new {
        return Err("名字没变".into());
    }
    let from = repo_dir(base, old);
    if !from.is_dir() {
        return Err(format!("找不到库「{old}」"));
    }
    let to = repo_dir(base, &new);
    if to.exists() {
        return Err(format!("已经有叫「{new}」的知识库了"));
    }
    move_path(&from, &to).map_err(|e| format!("改名失败：{e}"))?;
    Ok(to)
}

/// 迁移结果。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MigrateReport {
    /// 真被搬过去的条目（`nodes` / `raw` / …）
    pub moved: Vec<String>,
    /// 没有需要搬的（全新安装，或早就搬过）
    pub skipped: bool,
    /// 清理掉的旧残件（只可能是「新位置已有同名副本」的那类）
    pub cleaned: bool,
}

/// 老布局 → 平行布局：把 `base/<item>` 搬进 `base/repos/default/<item>`。
///
/// `extras` 是各端自己的辅助目录（手机：quiz/backup/goals.json/proposals.json；
/// PC：cache/archive/graph.json）。**nodes 与 raw 是共用约定，不用传**。
///
/// 四条纪律（和 S6 的迁移一致，都是踩出来的）：
/// 1. 幂等：目标已有 `nodes/` 就跳过，不搬第二次、不覆盖；
/// 2. 要么全成要么全退：任何一项搬不动就把已搬的搬回去，老布局保持可用；
/// 3. 搬完对数：节点数前后必须相等，否则回滚——「文件少了一半」不会报错，只会静默丢；
/// 4. 目标位置已有同名条目时不覆盖（那是用户/同步放进来的新数据）。
///
/// 残留清理：上一次可能「只复制没删源」（FUSE 上目录 rename 会退化成复制，
/// 而 copy/delete 失败时返回 false 不抛异常）。判据是「每个老文件在新位置都有同名副本，
/// 且副本不比老的旧」，不满足就一个都不删。
pub fn migrate_legacy(
    base: &Path,
    extras: &[&str],
) -> Result<MigrateReport, String> {
    let dest = default_repo_dir(base);
    let legacy_nodes = nodes_dir(base);
    if !legacy_nodes.is_dir() {
        return Ok(MigrateReport { moved: Vec::new(), skipped: true, cleaned: false });
    }
    if nodes_dir(&dest).is_dir() {
        let cleaned = cleanup_leftover(&legacy_nodes, &nodes_dir(&dest));
        return Ok(MigrateReport { moved: Vec::new(), skipped: true, cleaned });
    }

    let before = count_nodes(&legacy_nodes);
    fs::create_dir_all(&dest).map_err(|e| format!("建 {} 失败: {e}", dest.display()))?;

    let mut items: Vec<String> = vec!["nodes".into(), "raw".into()];
    items.extend(extras.iter().map(|s| s.to_string()));

    let mut moved: Vec<String> = Vec::new();
    for name in items {
        let from = base.join(&name);
        if !from.exists() {
            continue;
        }
        let to = dest.join(&name);
        if to.exists() {
            continue;
        }
        if let Err(e) = move_path(&from, &to) {
            rollback(&dest, base, &moved);
            return Err(format!("搬不动 {name}：{e}"));
        }
        moved.push(name);
    }

    let after = count_nodes(&nodes_dir(&dest));
    if after != before {
        rollback(&dest, base, &moved);
        return Err(format!("节点数对不上（{before} → {after}），已退回原处"));
    }
    Ok(MigrateReport { moved, skipped: false, cleaned: false })
}

fn count_nodes(dir: &Path) -> usize {
    fs::read_dir(dir)
        .map(|rd| rd.filter_map(|e| e.ok()).filter(|e| is_node_path(&e.path())).count())
        .unwrap_or(0)
}

/// 只删「确实是旧残件」的那份：每个老文件在新位置都有同名副本，且副本不比老的旧。
fn cleanup_leftover(legacy: &Path, new: &Path) -> bool {
    let Ok(rd) = fs::read_dir(legacy) else { return false };
    let old: Vec<PathBuf> = rd
        .filter_map(|e| e.ok())
        .map(|e| e.path())
        .filter(|p| is_node_path(p))
        .collect();
    if old.is_empty() {
        return false;
    }
    for p in &old {
        let Some(name) = p.file_name() else { return false };
        let target = new.join(name);
        if !target.is_file() {
            return false;
        }
        let newer_or_equal = match (fs::metadata(&target), fs::metadata(p)) {
            (Ok(a), Ok(b)) => match (a.modified().ok(), b.modified().ok()) {
                (Some(ta), Some(tb)) => ta >= tb,
                _ => false,
            },
            _ => false,
        };
        if !newer_or_equal {
            return false;
        }
    }
    // 先删文件再删目录：delete_dir_all 遇到一个失败就整体停，自己循环能跳过失败项
    for p in &old {
        let _ = fs::remove_file(p);
    }
    let _ = fs::remove_dir(legacy);
    true
}

/// 移动一盘东西：先试 rename；**FUSE 上 rename 目录会「假装成功」**，
/// 所以一律再确认源是否真消失，没消失就退化成「复制 + 删源 + 再确认」。
///
/// 两个坑都在这一个函数里：
/// - `rename` 返回 true 不代表搬走了；
/// - `copy_dir_all` / `remove_dir_all` 失败时返回 Err（标准库）但调用方常见写法是
///   `runCatching{...}.isSuccess`——只能靠「搬完源没了」这个事实判定。
fn move_path(from: &Path, to: &Path) -> Result<(), String> {
    // Path 没有 rename；File 的 rename 才是标准库那一个
    let renamed = match to.parent() {
        Some(p) => fs::create_dir_all(p).is_ok() && fs::rename(from, to).is_ok(),
        None => fs::rename(from, to).is_ok(),
    };
    if renamed && !from.exists() {
        return Ok(());
    }
    // 已经复制了一部分：不能直接覆盖，先清掉半成品再整份复制
    if to.exists() {
        let _ = if to.is_dir() { fs::remove_dir_all(to) } else { fs::remove_file(to) };
    }
    copy_dir_all(from, to)?;
    fs::remove_dir_all(from).map_err(|e| {
        // 复制成功但源删不掉：把源留着（数据不丢），但要让调用方知道
        format!("已复制到 {}，但删不掉原目录：{e}", to.display())
    })?;
    if from.exists() {
        return Err(format!("搬完源目录还在：{}", from.display()));
    }
    Ok(())
}

fn copy_dir_all(from: &Path, to: &Path) -> Result<(), String> {
    if from.is_file() {
        if let Some(p) = to.parent() {
            fs::create_dir_all(p).map_err(|e| format!("建 {} 失败: {e}", p.display()))?;
        }
        fs::copy(from, to).map_err(|e| format!("复制 {} 失败: {e}", from.display()))?;
        return Ok(());
    }
    fs::create_dir_all(to).map_err(|e| format!("建 {} 失败: {e}", to.display()))?;
    let rd = fs::read_dir(from).map_err(|e| format!("读 {} 失败: {e}", from.display()))?;
    for e in rd.filter_map(|e| e.ok()) {
        let src = e.path();
        let dst = to.join(e.file_name());
        if src.is_dir() {
            copy_dir_all(&src, &dst)?;
        } else {
            fs::copy(&src, &dst).map_err(|e| format!("复制 {} 失败: {e}", src.display()))?;
        }
    }
    Ok(())
}

fn rollback(dest: &Path, base: &Path, moved: &[String]) {
    for name in moved.iter().rev() {
        let _ = move_path(&dest.join(name), &base.join(name));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tmp(tag: &str) -> PathBuf {
        let p = std::env::temp_dir().join(format!("repo-layout-{tag}-{}", std::process::id()));
        let _ = fs::remove_dir_all(&p);
        fs::create_dir_all(&p).unwrap();
        p
    }

    fn node(dir: &Path, name: &str) {
        fs::create_dir_all(dir).unwrap();
        fs::write(dir.join(format!("{name}.md")), format!("title: {name}\n")).unwrap();
    }

    #[test]
    fn 迁移把老布局整体搬进_repos_default() {
        let base = tmp("mig");
        node(&nodes_dir(&base), "甲");
        node(&nodes_dir(&base), "乙");
        fs::create_dir_all(base.join("raw")).unwrap();
        fs::write(base.join("goals.json"), "{}").unwrap();

        let r = migrate_legacy(&base, &["goals.json"]).unwrap();

        assert!(!r.skipped);
        assert_eq!(r.moved, vec!["nodes", "raw", "goals.json"]);
        let def = default_repo_dir(&base);
        assert_eq!(count_nodes(&nodes_dir(&def)), 2);
        assert!(def.join("goals.json").is_file());
        assert!(!nodes_dir(&base).exists(), "老位置必须搬空");
    }

    #[test]
    fn 迁移是幂等的() {
        let base = tmp("idem");
        node(&nodes_dir(&base), "甲");
        migrate_legacy(&base, &[]).unwrap();
        let again = migrate_legacy(&base, &[]).unwrap();
        assert!(again.skipped);
        assert!(again.moved.is_empty());
        assert_eq!(count_nodes(&nodes_dir(&default_repo_dir(&base))), 1);
    }

    #[test]
    fn 目标已有节点时不覆盖() {
        let base = tmp("nocover");
        node(&nodes_dir(&base), "旧的");
        node(&nodes_dir(&default_repo_dir(&base)), "新的");

        let r = migrate_legacy(&base, &[]).unwrap();

        assert!(r.skipped, "目标已有 nodes 就整份跳过");
        assert!(nodes_dir(&base).join("旧的.md").is_file(), "老数据原地不动");
    }

    #[test]
    fn 残留清理只删确认是旧副本的那份() {
        let base = tmp("leftover");
        let def_nodes = nodes_dir(&default_repo_dir(&base));
        node(&nodes_dir(&base), "甲");
        node(&def_nodes, "甲"); // 新位置已有同名副本，且更新时间不早于老的

        let r = migrate_legacy(&base, &[]).unwrap();

        assert!(r.cleaned, "应识别为迁移残件并清理");
        assert!(!nodes_dir(&base).exists());
        assert_eq!(count_nodes(&def_nodes), 1);
    }

    #[test]
    fn 列表只认带_nodes_的目录_默认库排最前() {
        let base = tmp("list");
        fs::create_dir_all(nodes_dir(&default_repo_dir(&base))).unwrap();
        fs::create_dir_all(repo_dir(&base, "demo/nodes")).unwrap();
        fs::create_dir_all(repo_dir(&base, "空壳")).unwrap(); // 没有 nodes，不算库

        let names: Vec<String> = list(&base).into_iter().map(|r| r.name).collect();
        assert_eq!(names, vec!["default", "demo"]);
        assert!(list(&base)[0].is_default);
    }

    #[test]
    fn 改名改目录_且挡住非法名与重名() {
        let base = tmp("rename");
        fs::create_dir_all(nodes_dir(&repo_dir(&base, "demo"))).unwrap();
        fs::create_dir_all(nodes_dir(&repo_dir(&base, "other"))).unwrap();

        let new = rename(&base, "demo", "demo2").unwrap();
        assert!(new.ends_with("repos/demo2"));
        assert!(!repo_dir(&base, "demo").exists());

        assert!(rename(&base, "demo2", "../x").is_err());
        assert!(rename(&base, "demo2", "other").is_err());
        assert!(rename(&base, "不存在", "x").is_err());
    }

    #[test]
    fn 名字校验挡住路径穿越与空名() {
        for bad in ["", "  ", "..", "a/b", "x".repeat(33).as_str()] {
            assert!(validate_name(bad).is_err(), "「{bad}」必须被拒绝");
        }
        assert_eq!(validate_name("  我的库-1  ").unwrap(), "我的库-1");
    }
}
