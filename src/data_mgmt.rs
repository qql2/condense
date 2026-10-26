/**
 * data_mgmt —— 数据自助管理（P2-3，D11）：清空（归档式）/ 导入原材料 / 概况盘点。
 *
 * 全部是纯文件操作，不碰 HTTP——server.rs 只做接线，这里全部可测。
 * 纪律（D11-1）：清空 = 归档不删除。先归档成功才动原位；归档失败即中止，
 * 已搬走的留在归档目录里，整体 mv 回来即回滚。
 * 纪律（D11-2）：文件名 = via_src 材料身份（材料级幂等的记账键），同名跳过不覆盖。
 */

use crate::extract::now_shanghai;
use crate::node_file::title_to_filename;
use std::path::Path;
use crate::fsutil::atomic_write;

/// 单文件导入上限（文本）：再大 LLM 上下文也装不下，多半是传错了文件。
pub const IMPORT_MAX_BYTES: usize = 2 * 1024 * 1024;

/// 归档目录名：上海时间滤掉文件系统不友好字符 → 20261016T2152。
pub fn archive_stamp() -> String {
    now_shanghai().chars().filter(|c| c.is_ascii_alphanumeric()).collect()
}

pub struct RawEntry {
    pub name: String,
    pub bytes: u64,
    pub extracted: bool,
}

pub struct DataSummary {
    pub raw: Vec<RawEntry>,
    pub nodes_count: usize,
    pub cache_count: usize,
    pub archives: Vec<String>,
}

/// 导入一批原材料（D11-2）。返回（成功名, 跳过（原名, 原因））。
/// stem 过 title_to_filename 净化；统一 .md 后缀；同名已存在跳过，绝不静默覆盖。
pub fn import_files(
    raw_dir: &Path,
    files: &[(String, String)],
) -> Result<(Vec<String>, Vec<(String, String)>), String> {
    std::fs::create_dir_all(raw_dir)
        .map_err(|e| format!("建 {} 失败: {e}", raw_dir.display()))?;
    let mut imported = Vec::new();
    let mut skipped: Vec<(String, String)> = Vec::new();
    for (name, content) in files {
        if content.trim().is_empty() {
            skipped.push((name.clone(), "内容为空".into()));
            continue;
        }
        if content.len() > IMPORT_MAX_BYTES {
            skipped.push((name.clone(), format!("超过 {}MB 上限", IMPORT_MAX_BYTES / 1024 / 1024)));
            continue;
        }
        let stem = name.strip_suffix(".md").unwrap_or(name);
        let clean = title_to_filename(stem);
        if clean.is_empty() || clean == "untitled" {
            skipped.push((name.clone(), "文件名净化后为空".into()));
            continue;
        }
        let final_name = format!("{clean}.md");
        let dst = raw_dir.join(&final_name);
        if dst.exists() {
            skipped.push((name.clone(), format!("同名原材料已存在：{final_name}")));
            continue;
        }
        atomic_write(&dst, content).map_err(|e| format!("写 {} 失败: {e}", dst.display()))?;
        imported.push(final_name);
    }
    Ok((imported, skipped))
}

/// 清空工作数据（D11-1）：归档后原位重建空目录。
/// 顺序：建归档目录 → mv nodes → mv cache →（可选）mv raw → 重建空目录。
/// 任何一步失败即中止；快照刷新由调用方负责（本函数不碰 graph.json）。
pub fn archive_data(
    nodes_dir: &Path,
    cache_dir: &Path,
    raw_dir: &Path,
    include_raw: bool,
    archive_root: &Path,
    proposals_path: &Path,
) -> Result<String, String> {
    if !nodes_dir.exists() {
        return Err(format!(
            "nodes 目录不存在（{}），无需清空",
            nodes_dir.display()
        ));
    }
    // 同一分钟内两次清空会算出同一个时间戳——已存在的归档自动加序号（-2、-3…），不打架
    let stamp = archive_stamp();
    let mut dst_root = archive_root.join(&stamp);
    let mut n = 2;
    while dst_root.exists() {
        dst_root = archive_root.join(format!("{stamp}-{n}"));
        n += 1;
    }
    let dst_nodes = dst_root.join("nodes");
    let dst_cache = dst_root.join("cache");
    let dst_raw = dst_root.join("raw");
    std::fs::create_dir_all(&dst_nodes)
        .map_err(|e| format!("建 {} 失败: {e}", dst_nodes.display()))?;
    if cache_dir.exists() {
        std::fs::create_dir_all(&dst_cache)
            .map_err(|e| format!("建 {} 失败: {e}", dst_cache.display()))?;
    }
    if include_raw && raw_dir.exists() {
        std::fs::create_dir_all(&dst_raw)
            .map_err(|e| format!("建 {} 失败: {e}", dst_raw.display()))?;
    }

    move_dir(nodes_dir, &dst_nodes)?;
    if cache_dir.exists() {
        move_dir(cache_dir, &dst_cache)?;
    }
    if include_raw && raw_dir.exists() {
        move_dir(raw_dir, &dst_raw)?;
    }
    // D20 比对提案也是工作数据（qql2 2026-10-20 报的 bug：清空后质检台还
    // 挂着旧提案——节点清零提案没清）。一并挪进归档，不硬删。
    if proposals_path.exists() {
        std::fs::rename(proposals_path, dst_root.join("proposals.json"))
            .map_err(|e| format!("归档 {} 失败: {e}", proposals_path.display()))?;
    }

    // 原位重建空目录：快照刷新与后续提取都要求目录存在（缺目录会让 export 直接报错）
    std::fs::create_dir_all(nodes_dir)
        .map_err(|e| format!("重建 {} 失败: {e}", nodes_dir.display()))?;
    std::fs::create_dir_all(cache_dir)
        .map_err(|e| format!("重建 {} 失败: {e}", cache_dir.display()))?;
    if include_raw {
        std::fs::create_dir_all(raw_dir)
            .map_err(|e| format!("重建 {} 失败: {e}", raw_dir.display()))?;
    }
    Ok(dst_root.display().to_string())
}

fn move_dir(src: &Path, dst: &Path) -> Result<(), String> {
    std::fs::rename(src, dst)
        .map_err(|e| format!("移动 {} → {} 失败: {e}", src.display(), dst.display()))
}

/// 移除一份未提取的原材料（P2-3 补充，qql2 2026-10-17）。不硬删——整体挪进归档目录，可随时搬回。
/// 「已提取」的判据是语义真值：任何节点的 built 里记了这份材料贡献过（via_src）→ 拒绝。
/// 不用缓存判据——缓存可能与节点不同步（手工搭的仓库、只清了缓存的场景），via_src 才是引文链的真账本。
pub fn remove_raw(
    raw_dir: &Path,
    nodes_dir: &Path,
    archive_root: &Path,
    name: &str,
) -> Result<String, String> {
    if name.is_empty() || name.contains('/') || name.contains('\\') || name.contains("..") {
        return Err("非法的文件名".into());
    }
    let src = raw_dir.join(name);
    if !src.exists() {
        return Err(format!("原材料「{name}」不存在"));
    }
    let mut store = crate::extract::NodeStore::new();
    if nodes_dir.exists() && store.load_dir(nodes_dir).is_ok() {
        let contributed = store.nodes.values().any(|n| {
            n.built
                .iter()
                .any(|b| b.via == "extract" && b.src.as_deref() == Some(name))
        });
        if contributed {
            return Err(
                "该材料已贡献过图谱内容（有节点的引文链挂在它上面），不支持移除；确要清理请用「清空工作数据」".into(),
            );
        }
    }
    let stamp = archive_stamp();
    let mut dst_dir = archive_root.join(format!("removed-raw-{stamp}"));
    let mut n = 2;
    while dst_dir.exists() {
        dst_dir = archive_root.join(format!("removed-raw-{stamp}-{n}"));
        n += 1;
    }
    std::fs::create_dir_all(&dst_dir).map_err(|e| format!("建 {} 失败: {e}", dst_dir.display()))?;
    let dst = dst_dir.join(name);
    std::fs::rename(&src, &dst).map_err(|e| format!("移动 {} 失败: {e}", src.display()))?;
    Ok(dst.display().to_string())
}

/// 缓存是否**可用**：文件在 且 能解析出非空的 content。
///
/// 只看「文件在不在」会误报成已提取——中断写坏的、被 token 上限截断的空响应
/// 都会留下一个文件（截断那个 content 是空串），于是界面显示「已提取」、
/// 图谱里却一个节点都没有。
fn cache_usable(cache_dir: &Path, name: &str) -> bool {
    let p = cache_dir.join(format!("{name}.json"));
    std::fs::read_to_string(&p)
        .ok()
        .and_then(|raw| crate::json_mini::parse_json(&raw).ok())
        .and_then(|j| j.get("content").and_then(|c| c.as_str()).map(str::to_string))
        .map_or(false, |c| !c.trim().is_empty())
}

/// 概况盘点（GET /api/data/list 的数据面）。
/// extracted 判定：缓存里有**可用的**响应（见 cache_usable）。
pub fn summarize(
    nodes_dir: &Path,
    cache_dir: &Path,
    raw_dir: &Path,
    archive_root: &Path,
) -> Result<DataSummary, String> {
    let mut raw: Vec<RawEntry> = Vec::new();
    if let Ok(rd) = std::fs::read_dir(raw_dir) {
        for e in rd.filter_map(|e| e.ok()) {
            let p = e.path();
            if p.extension().map_or(false, |x| x == "md") {
                let name = p
                    .file_name()
                    .map(|s| s.to_string_lossy().to_string())
                    .unwrap_or_default();
                let bytes = e.metadata().map(|m| m.len()).unwrap_or(0);
                let extracted = cache_usable(cache_dir, &name);
                raw.push(RawEntry { name, bytes, extracted });
            }
        }
    }
    raw.sort_by(|a, b| a.name.cmp(&b.name));

    let count = |dir: &Path, only_md: bool| -> usize {
        std::fs::read_dir(dir)
            .map(|rd| {
                rd.filter_map(|e| e.ok())
                    .filter(|e| {
                        let p = e.path();
                        if only_md {
                            p.extension().map_or(false, |x| x == "md")
                        } else {
                            p.is_file()
                        }
                    })
                    .count()
            })
            .unwrap_or(0)
    };

    let mut archives: Vec<String> = std::fs::read_dir(archive_root)
        .map(|rd| {
            rd.filter_map(|e| e.ok())
                .filter(|e| e.path().is_dir())
                .filter_map(|e| e.file_name().into_string().ok())
                .collect()
        })
        .unwrap_or_default();
    archives.sort();
    archives.reverse(); // 最新在前

    Ok(DataSummary {
        raw,
        nodes_count: count(nodes_dir, true),
        cache_count: count(cache_dir, false),
        archives,
    })
}
