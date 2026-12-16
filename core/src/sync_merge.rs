/**
 * 冲突副本的处理流程：分析 → 裁决 → 写回 → 归档。
 *
 * 抽出来的原因：CLI（`condense merge`）和服务端（`/api/sync/…` 那几个接口）要跑**同一套**
 * 逻辑。两份代码各写一遍，一定会有一条先改、另一条忘，然后「命令行说能合、
 * 网页说不能合」——这种不一致比功能缺失更难查。
 *
 * 顺序不能反：**先写主文件成功，再动副本**。反过来的话写失败时副本已被移走，
 * 等于把对方那一版藏起来，用户连手工合的机会都没有。
 */
use crate::merge::{base_name_of, merge_with, status_rank, Conflict};
use crate::node_file::{is_conflict_copy, read_node, write_node, CondenseNode, Srs};
use std::collections::BTreeMap;
use std::path::{Path, PathBuf};

/// 一份冲突副本的分析结果。CLI 直接打印，Web 直接序列化成 JSON。
#[derive(Debug, Clone)]
pub struct Pending {
    /// 冲突副本的文件名
    pub conflict_name: String,
    /// 对应的主文件（通常是 `<原名>.md`，去掉同步工具加的后缀）
    pub node_name: String,
    pub title: String,
    /// 有没有基线。没有就退化成两路合并（拿主文件当基线），宁可多留不丢
    pub has_base: bool,
    /// 主文件不存在（对方新增、本机还没有这个节点）
    pub mine_missing: bool,
    pub conflicts: Vec<Conflict>,
    /// 自动处理掉的、值得说一声的地方
    pub notes: Vec<String>,
    /// 三方原文与「按我方优先」的临时结果。前端要靠它们渲染差异，
    /// 所以一并带出来——否则界面为了显示差异还得自己再读一遍三个文件，
    /// 而「读法」一旦和这里不一致，看到的差异就不是实际会写下去的东西。
    pub mine: CondenseNode,
    pub theirs: CondenseNode,
    pub base: CondenseNode,
    pub merged: CondenseNode,
}

impl Pending {
    /// 能不能一键合（没有需要人裁决的地方）
    pub fn clean(&self) -> bool {
        self.conflicts.is_empty()
    }
}

/// 处理结果。
#[derive(Debug)]
pub struct Applied {
    pub node_name: String,
    pub written: CondenseNode,
    /// 归档后的副本路径（None = 归档失败，副本还留在 nodes/ 里）
    pub archived: Option<PathBuf>,
    /// 处理时实际有几处冲突被裁决
    pub conflicts: usize,
    /// 同一节点下**内容已经被这次合并覆盖**的其他冲突副本（已一并归档）
    ///
    /// 同步器一轮冲突常给同一个节点留下两份副本（时间戳不同、内容后者是前者的增量）。
    /// 主文件已经包含了它们，再让用户对同一节点点一次「合并」只会看到一张一模一样的修复卡。
    pub absorbed: Vec<String>,
}

/// 列出目录下所有冲突副本名（已排序）。
pub fn list_conflicts(nodes_dir: &Path) -> Vec<String> {
    let mut names: Vec<String> = std::fs::read_dir(nodes_dir)
        .map(|rd| {
            rd.filter_map(|e| e.ok())
                .map(|e| e.file_name().to_string_lossy().to_string())
                .filter(|n| is_conflict_copy(n))
                .collect()
        })
        .unwrap_or_default();
    names.sort();
    names
}

/// 读三方、算出合并方案。不改任何文件。
pub fn analyze(nodes_dir: &Path, base_dir: &Path, conflict_name: &str) -> Result<Pending, String> {
    let node_name = base_name_of(conflict_name);
    let theirs_md = std::fs::read_to_string(nodes_dir.join(conflict_name))
        .map_err(|e| format!("读不了副本：{e}"))?;
    let theirs = read_node(&theirs_md).map_err(|e| format!("副本不是合法节点：{e}"))?;

    let mine_path = nodes_dir.join(&node_name);
    let mine_missing = !mine_path.is_file();
    let mine = if mine_missing {
        empty_like(&theirs)
    } else {
        let md = std::fs::read_to_string(&mine_path).map_err(|e| format!("读不了主文件：{e}"))?;
        read_node(&md).map_err(|e| format!("主文件不是合法节点：{e}"))?
    };

    let base_text = std::fs::read_to_string(base_dir.join(&node_name)).ok();
    let has_base = base_text.is_some();
    let base = base_text
        .and_then(|s| read_node(&s).ok())
        .unwrap_or_else(|| mine.clone());

    let r = merge_with(&base, &mine, &theirs, &|_| false);

    Ok(Pending {
        conflict_name: conflict_name.to_string(),
        node_name,
        title: if theirs.title.is_empty() { mine.title.clone() } else { theirs.title.clone() },
        has_base,
        mine_missing,
        conflicts: r.conflicts,
        notes: r.notes,
        mine,
        theirs,
        base,
        merged: r.merged,
    })
}

/// 批量分析。坏掉的单独报，不拖垮其他——一批里有一个格式坏了，
/// 不该让人连能处理的也处理不了。
pub fn analyze_all(
    nodes_dir: &Path,
    base_dir: &Path,
    conflict_names: &[String],
) -> (Vec<Pending>, Vec<(String, String)>) {
    let mut ok = Vec::new();
    let mut bad = Vec::new();
    for name in conflict_names {
        match analyze(nodes_dir, base_dir, name) {
            Ok(p) => ok.push(p),
            Err(e) => bad.push((name.clone(), e)),
        }
    }
    (ok, bad)
}

/// 按人的裁决合并并写回。
///
/// [`decisions`] 必须覆盖分析出的**每一处**冲突（`id` → 是否用对方那版）。
/// 不覆盖就直接拒绝——少一处就是替用户做了决定，而他可能正想留对方那一版。
pub fn apply(
    nodes_dir: &Path,
    base_dir: &Path,
    backup_dir: &Path,
    conflict_name: &str,
    decisions: &BTreeMap<String, bool>,
) -> Result<Applied, String> {
    // 重新分析：从「看到清单」到「点合并」之间可能隔了很久，期间同步工具可能又写了一版。
    // 裁决是按 field+key 记的，不依赖内容，所以重新读是安全的。
    let pending = analyze(nodes_dir, base_dir, conflict_name)?;
    let missing: Vec<String> = pending
        .conflicts
        .iter()
        .filter(|c| !decisions.contains_key(&c.id()))
        .map(|c| format!("{}「{}」", c.field(), key_of(c)))
        .collect();
    if !missing.is_empty() {
        return Err(format!("还有 {} 处没选：{}", missing.len(), missing.join("、")));
    }

    let node_name = pending.node_name.clone();
    let theirs_md = std::fs::read_to_string(nodes_dir.join(conflict_name))
        .map_err(|e| format!("读不了副本：{e}"))?;
    let theirs = read_node(&theirs_md).map_err(|e| format!("副本不是合法节点：{e}"))?;
    let mine_path = nodes_dir.join(&node_name);
    let mine = if mine_path.is_file() {
        std::fs::read_to_string(&mine_path)
            .ok()
            .and_then(|s| read_node(&s).ok())
            .unwrap_or_else(|| empty_like(&theirs))
    } else {
        empty_like(&theirs)
    };
    let base = std::fs::read_to_string(base_dir.join(&node_name))
        .ok()
        .and_then(|s| read_node(&s).ok())
        .unwrap_or_else(|| mine.clone());

    let mut r = merge_with(&base, &mine, &theirs, &|c| decisions.get(&c.id()) == Some(&true));

    // S129：冲突合并也是一次写盘。以前只把两边 built 取并集，合并这个动作本身零留痕，
    // 「这份内容是本机改的还是同步合出来的」事后查不到。
    crate::writeback::Event::new("你", "sync_merge")
        .before(format!(
            "本机 {} 陈述 / {} 关系",
            mine.statements.len(),
            mine.edges.len()
        ))
        .after(format!(
            "合并后 {} 陈述 / {} 关系",
            r.merged.statements.len(),
            r.merged.edges.len()
        ))
        .src(conflict_name)
        .actor(crate::node_file::Actor::User)
        .push(&mut r.merged);

    // 先序列化：写坏了在落盘前抛，不留半截文件
    let out = write_node(&r.merged).map_err(|e| format!("序列化失败：{e}"))?;
    crate::fsutil::atomic_write(&mine_path, &out).map_err(|e| format!("写回失败：{e}"))?;
    // 基线跟上新内容，否则下次冲突拿过期基线去合
    if base_dir.is_dir() || std::fs::create_dir_all(base_dir).is_ok() {
        let _ = crate::fsutil::atomic_write(base_dir.join(&node_name), &out);
    }
    let archived = archive(nodes_dir, backup_dir, conflict_name);

    // 同步器给同一个节点留下的其他副本：如果内容**已经全在主文件里**，随这次合并一起
    // 归档到 backup/。否则收件箱里会再冒出一张同标题的卡，让用户把同一件事再点一遍。
    let mut absorbed = Vec::new();
    for other in list_conflicts(nodes_dir) {
        if base_name_of(&other) != node_name {
            continue;
        }
        let Ok(text) = std::fs::read_to_string(nodes_dir.join(&other)) else { continue };
        let Ok(copy) = read_node(&text) else { continue };
        if covered_by(&r.merged, &copy) && archive(nodes_dir, backup_dir, &other).is_some() {
            absorbed.push(other);
        }
    }

    Ok(Applied {
        node_name,
        written: r.merged,
        archived,
        conflicts: r.conflicts.len(),
        absorbed,
    })
}

/// `main` 是否已经包含了 `copy` 的**全部**内容（多一份副本合不出新东西）。
///
/// 保守判据：任何一处「副本有、主文件没有或不一样」都算没覆盖——宁可让用户多合一次，
/// 也不能把还没进主文件的内容归档掉。理由常见于同步器两轮冲突：后一版副本 = 前一版
/// 副本 + 后来补的别名/边，旧副本就是新副本的真子集。
fn covered_by(main: &CondenseNode, copy: &CondenseNode) -> bool {
    if main.title != copy.title {
        return false;
    }
    if status_rank(&main.status) < status_rank(&copy.status) {
        return false;
    }
    if !copy.aliases.iter().all(|a| main.aliases.contains(a)) {
        return false;
    }
    if !srs_covers(&main.srs, &copy.srs) {
        return false;
    }
    if !srs_map_covers(&main.srs_stmt, &copy.srs_stmt)
        || !srs_map_covers(&main.srs_edge, &copy.srs_edge)
    {
        return false;
    }
    // 陈述：同脚注 id 且文本一致（id 是陈述的稳定标识）
    if !copy
        .statements
        .iter()
        .all(|s| main.statements.iter().any(|m| m.footnote_id == s.footnote_id && m.text == s.text))
    {
        return false;
    }
    // 边：同 (type, to)，说明一致，认可程度不低
    for e in &copy.edges {
        let Some(m) = main.edges.iter().find(|m| m.r#type == e.r#type && m.to == e.to) else {
            return false;
        };
        if m.note_text != e.note_text || status_rank(&m.status) < status_rank(&e.status) {
            return false;
        }
    }
    // 构建留痕：副本里的每条都要在主文件里（追得到「这份内容是哪来的」）
    if !copy.built.iter().all(|b| main.built.contains(b)) {
        return false;
    }
    true
}

fn srs_covers(main: &Srs, copy: &Srs) -> bool {
    main == copy || (main.reps > copy.reps && main.interval >= copy.interval)
}

fn srs_map_covers(main: &BTreeMap<String, Srs>, copy: &BTreeMap<String, Srs>) -> bool {
    copy.iter().all(|(k, c)| main.get(k).is_some_and(|m| srs_covers(m, c)))
}

fn key_of(c: &Conflict) -> String {
    match c {
        Conflict::Scalar { field, .. } => field.clone(),
        Conflict::Item { key, .. } => key.clone(),
    }
}

/// 把冲突副本移进 `backup/`，**不删**。
///
/// 为什么不留一份在 nodes/：它会一直被当成冲突报出来。
/// 为什么不直接删：合并是有损的（两边改了同一条陈述时只能留一个），
/// 而被丢掉的那一版只存在于这个副本里。
pub fn archive(nodes_dir: &Path, backup_dir: &Path, conflict_name: &str) -> Option<PathBuf> {
    let src = nodes_dir.join(conflict_name);
    if !src.is_file() {
        return None;
    }
    if !backup_dir.is_dir() && std::fs::create_dir_all(backup_dir).is_err() {
        return None;
    }
    let stamp = stamp_now();
    let mut dst = backup_dir.join(format!("{conflict_name}.{stamp}.conflict"));
    let mut n = 2;
    while dst.exists() {
        dst = backup_dir.join(format!("{conflict_name}.{stamp}-{n}.conflict"));
        n += 1;
    }
    if std::fs::rename(&src, &dst).is_ok() {
        return Some(dst);
    }
    // 跨分区时 rename 会失败，退回复制 + 删
    if std::fs::copy(&src, &dst).is_ok() && std::fs::remove_file(&src).is_ok() {
        return Some(dst);
    }
    None
}

/// 主文件不存在时，造一个「什么都没有」的基线：合并结果就等于对方那一版。
fn empty_like(theirs: &CondenseNode) -> CondenseNode {
    CondenseNode {
        title: theirs.title.clone(),
        status: "候选".into(),
        aliases: Vec::new(),
        srs: crate::node_file::Srs::fresh(),
        srs_stmt: BTreeMap::new(),
        srs_edge: BTreeMap::new(),
        edges: Vec::new(),
        built: Vec::new(),
        statements: Vec::new(),
        footnotes: Vec::new(),
    }
}

/// `YYYYmmdd-HHMMSS`（UTC，粗到秒——归档件不参与排序，够用）
fn stamp_now() -> String {
    let now = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    let days = (now / 86_400) as i64;
    let secs = now % 86_400;
    let (y, m, d) = civil_from_days(days);
    format!("{y:04}{m:02}{d:02}-{:02}{:02}{:02}", secs / 3600, (secs % 3600) / 60, secs % 60)
}

/// 天数（1970-01-01 起）→ 公历年月日。Hinnant 算法。
fn civil_from_days(z: i64) -> (i64, u32, u32) {
    let z = z + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = (z - era * 146_097) as u64;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let y = yoe as i64 + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = (doy - (153 * mp + 2) / 5 + 1) as u32;
    let m = if mp < 10 { mp + 3 } else { mp - 9 } as u32;
    (if m <= 2 { y + 1 } else { y }, m, d)
}
