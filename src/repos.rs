/**
 * repos —— 多仓库（P2-4，D14）
 *
 * 仓库 = 一套独立目录：nodes / raw / cache / archive / snapshot，数据互不影响。
 * 落位：新仓库 data/repos/<名字>/；default 仓库沿用旧布局（data/nodes 等）——存量零迁移，git 照常跟踪。
 * 注册表 data/repos.json 只记 {current, repos:[名字]}，路径按规则推导；文件缺失/损坏回退 default。
 * 旧 CLI 旗标（--nodes/--raw/…）走不落盘的匿名单仓库：回归与脚本零影响，但创建/切换被拒。
 * 提取任务（job/progress）归仓库所有——切走仓库，正在跑的任务继续写它自己的目录。
 */

use crate::extract::ExtractProgress;
use crate::node_file::title_to_filename;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, MutexGuard, RwLock};
use crate::fsutil::atomic_write;

/// 取锁；锁被「污染」（曾有线程持锁时 panic）时把锁拿回来继续用。
///
/// 为什么不一看到 PoisonError 就放弃：本进程装了 panic 钩子（`obslog`）但不重启，
/// 一个线程 panic 之后这把锁会**永久**返回 Err。按以前的写法后果是：
///   - `repo.rebuild` 取不到 → 快照重建的串行化彻底失效 → 并发写 graph.json
///     → 前端拿到半截 JSON 白屏，而这正是那把锁唯一要防的事故；
///   - `repo.job` 取不到 → `running` 被当成 false → 放行「清空数据/移除原材料」，
///     与后台提取线程抢同一批文件。
/// 也就是说：**锁污染之后，退化行为比继续用这把锁危险得多**。
///
/// 污染只说明「上一个持锁者没走完」，不说明数据一定坏了——本文件里这些锁保护的
/// 都是「可从磁盘重新推导」的状态（快照指纹、任务进度），拿回来接着用是对的。
pub fn lock_recover<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

/* ── 提取任务状态（从 server 迁来：任务归仓库所有）── */

#[derive(Debug, Default)]
pub struct JobState {
    pub running: bool,
    pub started_at: Option<String>,
    pub last: Option<JobOutcome>,
}

#[derive(Clone, Debug)]
pub struct JobOutcome {
    pub ok: bool,
    pub finished_at: String,
    pub seconds: f64,
    pub files: usize,
    pub skipped: usize,
    pub nodes_written: usize,
    pub statements: usize,
    pub ai_inferred: usize,
    /// 单篇失败的材料（"材料名：原因"）——解析/内容问题跳过该篇继续，不拖累整批
    pub failed: Vec<String>,
    pub citation_errors: Vec<String>,
    pub error: Option<String>,
}

impl JobState {
    pub fn new() -> Self {
        Self::default()
    }
}

/// 提取进度的事件累积（D12）：一次任务一份，新任务开始清空。
#[derive(Debug, Default)]
pub struct ExtractProgressState {
    pub total: usize,
    pub done: usize,
    pub events: Vec<ExtractProgress>,
}

/* ── 仓库 ── */

#[derive(Debug)]
pub struct Repo {
    pub name: String,
    pub nodes: PathBuf,
    pub raw: PathBuf,
    pub cache: PathBuf,
    pub archive: PathBuf,
    pub snapshot: PathBuf,
    pub job: Mutex<JobState>,
    pub progress: Mutex<Option<ExtractProgressState>>,
    /// 上次建快照时 `nodes/` 的指纹（v0.9.40）。
    /// 外部编辑器改 md、`git pull`、手工 mv 都不会经过本程序，靠它判断「要不要重扫」。
    pub node_fp: Mutex<Option<NodeFingerprint>>,
    /// 重建快照的串行锁（v0.9.40）。服务是每请求一线程，两个页面同时刷新时
    /// 会同时发现「过期」并各写一遍 graph.json——写一半被读走就是损坏的 JSON。
    /// 只在真的要重建时抢它，正常读快照不碰。
    pub rebuild: Mutex<()>,
}

/// `nodes/*.md` 的指纹：文件名 + mtime + 大小。
///
/// 为什么不只比 mtime：`git checkout` 恢复旧版本时 mtime 会比「上次建快照」更新，
/// 但内容其实退回去了——这种情况本来就该重建（快照得跟着退）。加上 size 是为了
/// 避开「同一秒内改了两次、mtime 粒度不够」的漏判（HFS+ 是秒级）。
///
/// 507 个文件全扫一遍是几毫秒（本地 stat），而全量解析重建是 0.4 秒——
/// 用前者去决定要不要做后者，是这个设计唯一的理由。
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct NodeFingerprint(pub Vec<(String, i64, u64)>);

impl Repo {
    /// 基础目录存在性兜底：缺目录会让 export 与提取直接报错
    pub fn ensure_dirs(&self) {
        // cache 也要建：否则外部往 cache 拷文件（缓存预热）会因目录不存在静默失败
        for d in [&self.nodes, &self.raw, &self.cache] {
            let _ = fs::create_dir_all(d);
        }
    }

    /// 扫一遍 `nodes/`，产出当前指纹。读不了目录时返回空指纹（宁可当作「变了」）。
    pub fn scan_nodes(&self) -> NodeFingerprint {
        let mut v: Vec<(String, i64, u64)> = fs::read_dir(&self.nodes)
            .map(|rd| {
                rd.filter_map(|e| e.ok())
                    .filter(|e| e.path().extension().map_or(false, |x| x == "md"))
                    .filter_map(|e| {
                        let name = e.file_name().to_string_lossy().to_string();
                        let meta = e.metadata().ok()?;
                        let mtime = meta
                            .modified()
                            .ok()
                            .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
                            .map(|d| d.as_nanos() as i64)
                            .unwrap_or(0);
                        Some((name, mtime, meta.len()))
                    })
                    .collect()
            })
            .unwrap_or_default();
        v.sort();
        NodeFingerprint(v)
    }

    /// 磁盘上的节点是不是比快照更新（= 该重建）。
    /// 没记过指纹（刚启动 / 换仓库）一律当作「过期」——第一次总是要建一次。
    pub fn snapshot_stale(&self) -> bool {
        if !self.snapshot.exists() {
            return true;
        }
        let now = self.scan_nodes();
        let known = (*lock_recover(&self.node_fp)).clone();
        match known {
            Some(old) => old != now,
            None => true,
        }
    }

    /// 扫完/建完后调用：把「此刻磁盘长什么样」记下来。
    /// 失败路径也要调——见 `refresh_snapshot_locked` 的注释（坏文件不能每请求重试）。
    pub fn mark_nodes_scanned(&self) {
        let mut g = lock_recover(&self.node_fp);
        *g = Some(self.scan_nodes());
    }
}

pub struct RepoInfo {
    pub name: String,
    pub nodes_count: usize,
    pub raw_count: usize,
    pub extracting: bool,
    pub is_current: bool,
}

pub const REGISTRY_FILE: &str = "repos.json";
pub const DEFAULT_REPO: &str = "default";

/// 旧布局路径（default 仓库沿用；旧 CLI 旗标也落到这里）
#[derive(Clone)]
pub struct LegacyLayout {
    pub nodes: PathBuf,
    pub raw: PathBuf,
    pub cache: PathBuf,
    pub archive: PathBuf,
    pub snapshot: PathBuf,
}

fn count_md(dir: &Path) -> usize {
    fs::read_dir(dir)
        .map(|rd| {
            rd.filter_map(|e| e.ok())
                .filter(|e| e.path().extension().map_or(false, |x| x == "md"))
                .count()
        })
        .unwrap_or(0)
}

fn build_repo(root: &Path, legacy: &LegacyLayout, name: &str) -> Repo {
    if name == DEFAULT_REPO {
        Repo {
            name: name.to_string(),
            nodes: legacy.nodes.clone(),
            raw: legacy.raw.clone(),
            cache: legacy.cache.clone(),
            archive: legacy.archive.clone(),
            snapshot: legacy.snapshot.clone(),
            job: Mutex::new(JobState::new()),
            progress: Mutex::new(None),
            node_fp: Mutex::new(None),
            rebuild: Mutex::new(()),
        }
    } else {
        let base = root.join(name);
        Repo {
            name: name.to_string(),
            nodes: base.join("nodes"),
            raw: base.join("raw"),
            cache: base.join("cache"),
            archive: base.join("archive"),
            snapshot: base.join("graph.json"),
            job: Mutex::new(JobState::new()),
            progress: Mutex::new(None),
            node_fp: Mutex::new(None),
            rebuild: Mutex::new(()),
        }
    }
}

pub struct RepoRegistry {
    root: PathBuf,
    legacy: LegacyLayout,
    entries: RwLock<Vec<Arc<Repo>>>,
    current: RwLock<String>,
    pub legacy_mode: bool,
}

impl RepoRegistry {
    /// 注册表模式：读 data/repos.json；缺失/损坏回退 default；root 下未登记的仓库目录自动补登记。
    pub fn load(root: PathBuf, legacy: LegacyLayout, start: Option<String>) -> Self {
        let reg = root.join(REGISTRY_FILE);
        let (mut names, mut current) = match fs::read_to_string(&reg)
            .ok()
            .and_then(|s| crate::json_mini::parse_json(&s).ok())
        {
            Some(j) => {
                let names = j
                    .get("repos")
                    .and_then(|v| v.as_arr())
                    .map(|a| {
                        a.iter()
                            .filter_map(|x| x.as_str().map(String::from))
                            .collect::<Vec<_>>()
                    })
                    .unwrap_or_else(|| vec![DEFAULT_REPO.into()]);
                let cur = j
                    .get("current")
                    .and_then(|v| v.as_str())
                    .unwrap_or(DEFAULT_REPO)
                    .to_string();
                (names, cur)
            }
            None => (vec![DEFAULT_REPO.into()], DEFAULT_REPO.into()),
        };
        if !names.iter().any(|n| n == DEFAULT_REPO) {
            names.insert(0, DEFAULT_REPO.into()); // default 永远在列
        }
        // 磁盘上有目录但没登记的仓库自动补登记（手工拷进来也能被认出来）
        if let Ok(rd) = fs::read_dir(&root) {
            for e in rd.filter_map(|e| e.ok()) {
                if e.path().is_dir() {
                    if let Some(n) = e.file_name().to_str() {
                        if n != DEFAULT_REPO && !names.iter().any(|x| x == n) {
                            names.push(n.to_string());
                        }
                    }
                }
            }
        }
        if let Some(s) = start {
            if names.iter().any(|n| n == &s) {
                current = s;
            }
        }
        if !names.iter().any(|n| n == &current) {
            current = DEFAULT_REPO.into();
        }
        let entries = names
            .iter()
            .map(|n| Arc::new(build_repo(&root, &legacy, n)))
            .collect();
        Self {
            root,
            legacy,
            entries: RwLock::new(entries),
            current: RwLock::new(current),
            legacy_mode: false,
        }
    }

    /// 旧 CLI 旗标模式：不落盘的匿名单仓库
    pub fn single_anonymous(layout: LegacyLayout) -> Self {
        let repo = Repo {
            name: "cli".into(),
            nodes: layout.nodes.clone(),
            raw: layout.raw.clone(),
            cache: layout.cache.clone(),
            archive: layout.archive.clone(),
            snapshot: layout.snapshot.clone(),
            job: Mutex::new(JobState::new()),
            progress: Mutex::new(None),
            node_fp: Mutex::new(None),
            rebuild: Mutex::new(()),
        };
        Self {
            root: PathBuf::new(),
            legacy: layout,
            entries: RwLock::new(vec![Arc::new(repo)]),
            current: RwLock::new("cli".into()),
            legacy_mode: true,
        }
    }

    fn entries(&self) -> std::sync::RwLockReadGuard<'_, Vec<Arc<Repo>>> {
        self.entries.read().unwrap_or_else(|e| e.into_inner())
    }

    pub fn current(&self) -> Arc<Repo> {
        let cur = self
            .current
            .read()
            .unwrap_or_else(|e| e.into_inner())
            .clone();
        let entries = self.entries();
        entries
            .iter()
            .find(|r| r.name == cur)
            .cloned()
            .unwrap_or_else(|| entries[0].clone())
    }

    pub fn list(&self) -> Vec<RepoInfo> {
        let cur = self
            .current
            .read()
            .unwrap_or_else(|e| e.into_inner())
            .clone();
        self.entries()
            .iter()
            .map(|r| RepoInfo {
                name: r.name.clone(),
                nodes_count: count_md(&r.nodes),
                raw_count: count_md(&r.raw),
                extracting: lock_recover(&r.job).running,
                is_current: r.name == cur,
            })
            .collect()
    }

    /// 新建仓库并切换过去（qql2 的用法：建好就去导新材料）。from 给定时复制其原材料（同批材料跑对照），图从零开始。
    pub fn create(&self, name: &str, from: Option<&Repo>) -> Result<Arc<Repo>, String> {
        if self.legacy_mode {
            return Err("旧式 --nodes 模式不支持多仓库（去掉 --nodes/--raw 旗标重启即启用）".into());
        }
        let clean = title_to_filename(name);
        if clean.is_empty() || clean == "untitled" {
            return Err("仓库名净化后为空，换个名字".into());
        }
        {
            let mut entries = self.entries.write().unwrap_or_else(|e| e.into_inner());
            if entries.iter().any(|r| r.name == clean) {
                return Err(format!("仓库「{clean}」已存在"));
            }
            if self.root.join(&clean).exists() {
                return Err(format!("目录 data/repos/{clean} 已存在，换个名字或手工登记"));
            }
            let repo = Arc::new(build_repo(&self.root, &self.legacy, &clean));
            repo.ensure_dirs();
            if let Some(src) = from {
                if let Ok(rd) = fs::read_dir(&src.raw) {
                    fs::create_dir_all(&repo.raw)
                        .map_err(|e| format!("建 {} 失败: {e}", repo.raw.display()))?;
                    for e in rd.filter_map(|e| e.ok()) {
                        let p = e.path();
                        if p.extension().map_or(false, |x| x == "md") {
                            if let Some(fname) = p.file_name() {
                                let dst = repo.raw.join(fname);
                                fs::copy(&p, &dst)
                                    .map_err(|e| format!("复制 {} 失败: {e}", p.display()))?;
                            }
                        }
                    }
                }
            }
            entries.push(Arc::clone(&repo));
        } // 写锁在此离开作用域
        self.switch(&clean)?;
        Ok(self.current())
    }

    pub fn switch(&self, name: &str) -> Result<Arc<Repo>, String> {
        if self.legacy_mode {
            return Err("旧式 --nodes 模式不支持切换仓库".into());
        }
        let repo = {
            let entries = self.entries.read().unwrap_or_else(|e| e.into_inner());
            entries
                .iter()
                .find(|r| r.name == name)
                .cloned()
                .ok_or_else(|| format!("找不到仓库「{name}」"))?
        };
        repo.ensure_dirs();
        *self.current.write().unwrap_or_else(|e| e.into_inner()) = repo.name.clone();
        self.persist();
        Ok(repo)
    }

    fn persist(&self) {
        let cur = self
            .current
            .read()
            .unwrap_or_else(|e| e.into_inner())
            .clone();
        let names: Vec<String> = self
            .entries()
            .iter()
            .map(|r| r.name.clone())
            .collect();
        let body = format!(
            "{{\"current\":\"{}\",\"repos\":[{}]}}",
            cur,
            names
                .iter()
                .map(|n| format!("\"{n}\""))
                .collect::<Vec<_>>()
                .join(",")
        );
        if let Err(e) = atomic_write(self.root.join(REGISTRY_FILE), body) {
            eprintln!("[repos] 写注册表失败（不影响本次运行）: {e}");
        }
    }
}
