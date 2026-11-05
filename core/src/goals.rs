/**
 * goals —— D27 学习目标：目标 × 节点 → 记忆权重（3 核心 / 2 相关 / 1 了解）
 *
 * 不同目的要背的知识不一样：目标是知识库的一次投影，每个目标把全部节点
 * 投影成「必背集合 + 三档优先级」。数据落在 data/repos/<repo>/goals.json，
 * 与 nodes/raw 同级，git 版本化同范式（qql2 拍板 A：目标不进图谱——目标是
 * 此刻的意图，不是知识本身；混进节点会让候选/认可语义变糊）。
 *
 * 纪律：AI 起草不算数，认可才落盘（与 organize/结构提案同一条线）；
 *      任何调整都在该目标的 log 里留痕（谁 · 何时 · 改了什么）。
 * 传播：AI 定核心后，一度邻居算「相关」、二度算「了解」——在前端算
 *      （graph.json 已在手，服务端不重复造图遍历）。
 *
 * 序列化手拼 + json_mini 解析（与 extract 同款纪律：格式漂移第一时间报错，
 * 不引 serde 全家桶）。
 */

use crate::extract::{json_escape, now_shanghai};
use crate::json_mini::{parse_json, JsonValue};
use crate::repos::Repo;
use std::fs;
use std::path::PathBuf;
use crate::fsutil::atomic_write;

pub struct GoalLog {
    pub at: String,
    pub by: String,
    pub what: String,
}

pub struct Goal {
    pub id: String,
    pub title: String,
    pub created: String,
    pub note: Option<String>,
    /// title → 权重（3 核心 / 2 相关 / 1 了解），展示按权重降序
    pub nodes: Vec<(String, i64)>,
    pub log: Vec<GoalLog>,
}

#[derive(Default)]
pub struct GoalsFile {
    pub goals: Vec<Goal>,
    pub active: Option<String>,
}

pub fn goals_path(repo: &Repo) -> PathBuf {
    repo.nodes
        .parent()
        .map(|p| p.join("goals.json"))
        .unwrap_or_else(|| PathBuf::from("goals.json"))
}

/// 读 goals.json；没有文件 = 空目标集（首次使用零门槛）。
/// 文件存在但解析失败（历史坏数据）→ 也按空目标集降级并提示——
/// 用户不该被一份坏文件锁死（D27 note 缺引号事故：save 先写盘后响应，坏文件会留下）
pub fn load(repo: &Repo) -> Result<GoalsFile, String> {
    Ok(load_at(&goals_path(repo)))
}

/// 按**文件路径**读（手机端只有库根目录，没有 Repo）。语义与 `load` 完全一致：
/// 没有文件 = 空；有文件但坏 = 降到空并提示，而不是把用户锁死。
pub fn load_at(path: &std::path::Path) -> GoalsFile {
    let p = path;
    match fs::read_to_string(p) {
        Ok(s) => match GoalsFile::parse(&s) {
            Ok(g) => g,
            Err(e) => {
                eprintln!("[goals] {} 解析失败，按空目标集降级: {e}", p.display());
                GoalsFile::default()
            }
        },
        Err(_) => GoalsFile::default(),
    }
}

pub fn save(repo: &Repo, g: &GoalsFile) -> Result<PathBuf, String> {
    let p = goals_path(repo);
    save_at(&p, g)?;
    Ok(p)
}

/// 按文件路径写（手机端入口）。自校验那一步与 `save` 共用，不各写一份。
pub fn save_at(p: &std::path::Path, g: &GoalsFile) -> Result<(), String> {
    let content = g.to_json();
    // 写盘自校验：手拼 JSON 一旦漂移（漏引号/坏转义），当场报错而不是写坏文件
    // 让 GET/前端 JSON.parse 全线炸（D27 note 缺引号事故的教训）
    parse_json(&content).map_err(|e| format!("goals 序列化结果非法，拒绝写盘: {e}"))?;
    if let Some(parent) = p.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("建 {parent:?}: {e}"))?;
    }
    atomic_write(p, &content).map_err(|e| format!("写 {p:?}: {e}"))?;
    Ok(())
}

impl GoalsFile {
    pub fn find_mut(&mut self, id: &str) -> Option<&mut Goal> {
        self.goals.iter_mut().find(|g| g.id == id)
    }

    pub fn parse(s: &str) -> Result<Self, String> {
        let j = parse_json(s).map_err(|e| e.to_string())?;
        let mut out = GoalsFile { active: None, goals: Vec::new() };
        if let Some(JsonValue::Arr(gs)) = j.get("goals").and_then(|v| v.as_arr().map(|_| v)) {
            for g in gs {
                let id = g.get("id").and_then(|v| v.as_str()).unwrap_or_default().to_string();
                if id.is_empty() {
                    continue;
                }
                let mut nodes = Vec::new();
                if let Some(crate::json_mini::JsonValue::Obj(map)) = g.get("nodes") {
                    for (t, w) in map {
                        if let Some(w) = w.as_i64() {
                            nodes.push((t.clone(), w));
                        }
                    }
                    nodes.sort_by(|a, b| b.1.cmp(&a.1).then_with(|| a.0.cmp(&b.0)));
                }
                let log = g
                    .get("log")
                    .and_then(|v| v.as_arr())
                    .map(|ls| {
                        ls.iter()
                            .filter_map(|l| {
                                Some(GoalLog {
                                    at: l.get("at").and_then(|v| v.as_str()).unwrap_or_default().to_string(),
                                    by: l.get("by").and_then(|v| v.as_str()).unwrap_or_default().to_string(),
                                    what: l.get("what").and_then(|v| v.as_str()).unwrap_or_default().to_string(),
                                })
                            })
                            .collect()
                    })
                    .unwrap_or_default();
                out.goals.push(Goal {
                    id,
                    title: g.get("title").and_then(|v| v.as_str()).unwrap_or_default().to_string(),
                    created: g.get("created").and_then(|v| v.as_str()).unwrap_or_default().to_string(),
                    note: g.get("note").and_then(|v| v.as_str()).map(String::from),
                    nodes,
                    log,
                });
            }
        }
        out.active = j.get("active").and_then(|v| v.as_str()).map(String::from);
        Ok(out)
    }

    pub fn to_json(&self) -> String {
        let gs: Vec<String> = self
            .goals
            .iter()
            .map(|g| {
                let nodes: Vec<String> = g
                    .nodes
                    .iter()
                    .map(|(t, w)| format!(r#""{}":{}"#, json_escape(t), w))
                    .collect();
                let log: Vec<String> = g
                    .log
                    .iter()
                    .map(|l| {
                        format!(
                            r#"{{"at":"{}","by":"{}","what":"{}"}}"#,
                            json_escape(&l.at),
                            json_escape(&l.by),
                            json_escape(&l.what)
                        )
                    })
                    .collect();
                let note = match &g.note {
                    Some(n) => format!(r#""{}""#, json_escape(n)),
                    None => "null".into(),
                };
                format!(
                    r#"{{"id":"{}","title":"{}","created":"{}","note":{},"nodes":{{{}}},"log":[{}]}}"#,
                    json_escape(&g.id),
                    json_escape(&g.title),
                    json_escape(&g.created),
                    note,
                    nodes.join(","),
                    log.join(",")
                )
            })
            .collect();
        let active = match &self.active {
            Some(a) => format!(r#""{}""#, json_escape(a)),
            None => "null".into(),
        };
        format!(r#"{{"goals":[{}],"active":{}}}"#, gs.join(","), active)
    }
}

/// 目标事件留痕一行（统一格式，前端直接显示）
/// 调整某节点在目标里的权重：1/2/3 = 设档（核心/相关/了解），**0 = 移出**。
///
/// 纯内存操作（读-改-写由调用方负责），返回给用户看的一句话，调用方拿它写 log。
/// 从 server.rs 的 `/api/goal/adjust` 里搬进来的——手机端的「节点侧权重」要用同一份，
/// 而那段逻辑（排序规则、档位文案、移出语义）本来就该只有一处。
///
/// 排序：权重降序、同权重按标题升序。目标里的节点列表是要给人看的，
/// 换个顺序就显得「我加的东西跑位了」。
pub fn set_weight(
    gf: &mut GoalsFile,
    goal_id: &str,
    node_title: &str,
    weight: i64,
) -> Result<String, String> {
    let goal = gf
        .find_mut(goal_id)
        .ok_or_else(|| format!("目标 {goal_id} 不存在"))?;
    let what = match weight {
        0 => {
            goal.nodes.retain(|(t, _)| t != node_title);
            format!("移出「{node_title}」")
        }
        w if (1..=3).contains(&w) => {
            let label = match w {
                3 => "核心",
                2 => "相关",
                _ => "了解",
            };
            match goal.nodes.iter_mut().find(|(t, _)| t == node_title) {
                Some(entry) => entry.1 = w,
                None => goal.nodes.push((node_title.to_string(), w)),
            }
            goal.nodes
                .sort_by(|a, b| b.1.cmp(&a.1).then_with(|| a.0.cmp(&b.0)));
            format!("「{node_title}」设为{label}")
        }
        _ => return Err("weight 只能是 0/1/2/3".into()),
    };
    goal.log.push(stamp_log(&what));
    Ok(what)
}

/// 保存一个目标：AI 起草你认可 / 手动创建都走这里（PC 的 /api/goal/save 与手机同一个实现）。
///
/// 三条纪律与 PC 端一致：
/// - 权重只收 1/2/3（别的值直接丢，不猜）
/// - 排序权重降序、同权重按标题升序——目标里节点列表是给人看的，换顺序像"我加的东西跑位了"
/// - **新建即激活**：刚建完就去复习，不用再点一次切换
pub fn save_goal_at(
    goals_path: &std::path::Path,
    title: &str,
    mut nodes: Vec<(String, i64)>,
    via: &str,
    note: Option<String>,
) -> Result<GoalsFile, String> {
    let title = title.trim();
    if title.is_empty() {
        return Err("目标名字不能为空".into());
    }
    nodes.retain(|(_, w)| (1..=3).contains(w));
    if nodes.is_empty() {
        return Err("目标里至少要有一个节点".into());
    }
    nodes.sort_by(|a, b| b.1.cmp(&a.1).then_with(|| a.0.cmp(&b.0)));

    let mut gf = load_at(goals_path);
    if gf.goals.iter().any(|g| g.title == title) {
        return Err(format!("已经有叫「{title}」的目标了"));
    }
    let mut log = vec![stamp_log(if via == "draft" {
        "AI 起草，你认可后保存"
    } else {
        "手动创建"
    })];
    if let Some(n) = note.as_ref().filter(|s| !s.is_empty()) {
        log.push(GoalLog {
            at: crate::extract::now_shanghai(),
            by: "你".into(),
            what: format!("目标备注：{n}"),
        });
    }
    gf.goals.push(Goal {
        id: new_goal_id(),
        title: title.to_string(),
        created: crate::extract::now_shanghai(),
        note,
        nodes,
        log,
    });
    gf.active = gf.goals.last().map(|g| g.id.clone());
    save_at(goals_path, &gf)?;
    Ok(gf)
}

pub fn stamp_log(what: &str) -> GoalLog {
    GoalLog { at: now_shanghai(), by: "你".into(), what: what.to_string() }
}

/// 新目标 id：g + 时间戳 36 进制——短、唯一、可读
pub fn new_goal_id() -> String {
    let t = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis())
        .unwrap_or(0);
    format!("g{:x}", t)
}

/// 节点清单 digest：`标题 · 连接数`（出+入），连接数降序——给模型「多枢纽」的直觉。
/// 用于 AI 起草核心集（D27）。读 nodes 目录全量（537 个也就毫秒级）。
pub fn node_digest(repo: &Repo) -> Result<String, String> {
    node_digest_at(&repo.nodes)
}

/// 按目录生成 digest（手机端没有 Repo）。逻辑只有这一份，`node_digest` 委托到它。
pub fn node_digest_at(nodes_dir: &std::path::Path) -> Result<String, String> {
    use crate::node_file::{is_node_path, read_node};
    let mut ns = Vec::new();
    let rd = fs::read_dir(nodes_dir).map_err(|e| format!("读 nodes 目录: {e}"))?;
    for p in rd.filter_map(|e| e.ok().map(|e| e.path())) {
        if is_node_path(&p) {
            let md = fs::read_to_string(&p).map_err(|e| format!("读 {:?}: {e}", p))?;
            let n = read_node(&md).map_err(|e| format!("解析 {:?}: {e}", p.display()))?;
            ns.push((n.title, n.edges.len()));
        }
    }
    // 入度：出边被谁指
    let mut ind: std::collections::HashMap<String, usize> = std::collections::HashMap::new();
    // 出度已经在 ns 里，入度需要再扫一遍边——但边在节点文件里，上面已经读过；
    // 为了不再读一轮，把 (title, 出边列表) 也带上太重——直接第二遍轻扫即可。
    for p in fs::read_dir(nodes_dir).map_err(|e| format!("读 nodes 目录: {e}"))?.filter_map(|e| e.ok().map(|e| e.path())) {
        if is_node_path(&p) {
            if let Ok(md) = fs::read_to_string(&p) {
                if let Ok(n) = read_node(&md) {
                    for e in &n.edges {
                        *ind.entry(e.to.clone()).or_insert(0) += 1;
                    }
                }
            }
        }
    }
    ns.sort_by(|a, b| {
        let da = a.1 + ind.get(&a.0).copied().unwrap_or(0);
        let db = b.1 + ind.get(&b.0).copied().unwrap_or(0);
        db.cmp(&da).then_with(|| a.0.cmp(&b.0))
    });
    Ok(ns
        .into_iter()
        .map(|(t, deg)| format!("{} · {}", t, deg + ind.get(&t).copied().unwrap_or(0)))
        .collect::<Vec<_>>()
        .join("\n"))
}

#[cfg(test)]
mod save_goal_tests {
    use super::*;

    fn tmp(name: &str) -> std::path::PathBuf {
        let d = std::env::temp_dir().join(format!("condense-goals-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d.join("goals.json")
    }

    #[test]
    fn 保存时丢掉非法权重并降序排列() {
        let p = tmp("order");
        let gf = save_goal_at(
            &p,
            "本月目标",
            vec![
                ("低".into(), 1),
                ("核心".into(), 3),
                ("坏的".into(), 9),
                ("相关".into(), 2),
            ],
            "draft",
            None,
        )
        .expect("应当保存成功");
        let g = &gf.goals[0];
        let titles: Vec<&str> = g.nodes.iter().map(|(t, _)| t.as_str()).collect();
        assert_eq!(titles, vec!["核心", "相关", "低"]);
        assert_eq!(gf.active.as_deref(), Some(g.id.as_str()));
        assert!(g.log[0].what.contains("AI 起草"));
        // 落盘后能被读回（序列化没漂）
        let back = load_at(&p);
        assert_eq!(back.goals.len(), 1);
        assert_eq!(back.goals[0].nodes.len(), 3);
    }

    #[test]
    fn 重名与空节点都被拒绝() {
        let p = tmp("dup");
        save_goal_at(&p, "重名", vec![("甲".into(), 3)], "manual", None).unwrap();
        assert!(save_goal_at(&p, "重名", vec![("乙".into(), 3)], "manual", None).is_err());
        assert!(save_goal_at(&p, "空", vec![], "manual", None).is_err());
        // 权重全非法 = 空
        assert!(save_goal_at(&p, "全非法", vec![("丙".into(), 7)], "manual", None).is_err());
    }
}
