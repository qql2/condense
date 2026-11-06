/**
 * goals —— D27 学习目标：目标 × 条目 → 记忆权重（3 核心 / 2 相关 / 1 了解）
 *
 * 不同目的要背的知识不一样：目标是知识库的一次投影，每个目标把全部节点
 * 投影成「必背集合 + 三档优先级」。数据落在 data/repos/<repo>/goals.json，
 * 与 nodes/raw 同级，git 版本化同范式（qql2 拍板 A：目标不进图谱——目标是
 * 此刻的意图，不是知识本身；混进节点会让候选/认可语义变糊）。
 *
 * ## S75：粒度从「节点」下沉到「条目」
 *
 * 复习调度（D19）早就是条目级（一条陈述一张卡），只有目标还停在节点级——
 * 于是用户手上唯一的优先级工具，精度比调度器粗一整层：想背的那 3 句和垫底的
 * 8 句被绑在同一个档位上一起进队列。
 *
 * 现在权重写在**条目**上（陈述的 footnoteId / 边的 noteId），节点档是**派生值**
 * （= 该节点条目里的最高档），不再可编辑、不再落盘。
 *
 * ## 旧目标的零损失迁移
 *
 * 旧文件的 `nodes:{标题:档位}` 仍然能读，读进 [Goal::legacy_nodes]；真正的迁移由
 * [expand_legacy_at] 做：按节点档把该节点下**每一条**陈述和边展开成条目。
 * 展开后队列结果与迁移前**逐条等价**（同节点条目同档 = 整节点仍是原档），
 * 所以这一步不改任何人的学习行为，只把数据结构换到正确的粒度上。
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
use std::collections::BTreeMap;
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
    /// 节点标题 → (条目 id → 档位 1/2/3)。**S75 起这是唯一的权重来源**
    ///
    /// 用 BTreeMap 而不是 Vec：写出来的 JSON 键序稳定（diff 才看得懂），
    /// 而且「按条目 id 查档位」是界面每一帧都在做的事，不该线性扫。
    pub items: BTreeMap<String, BTreeMap<String, i64>>,
    /// 旧文件里的节点档（`nodes` 字段）。**只读、只在迁移时用，写侧不再产出**
    ///
    /// 解析时如果 `items` 非空，这里会被清空——两个来源同时存在的话，
    /// 「以哪个为准」迟早会变成一个谁也说不清的问题。
    pub legacy_nodes: Vec<(String, i64)>,
    pub log: Vec<GoalLog>,
}

impl Goal {
    /// 节点档 = **派生值**（该节点条目里的最高档）。没有条目 = 不在目标里。
    pub fn node_weight(&self, node: &str) -> Option<i64> {
        self.items.get(node).and_then(|m| m.values().max().copied())
    }

    pub fn item_weight(&self, node: &str, item: &str) -> Option<i64> {
        self.items.get(node).and_then(|m| m.get(item)).copied()
    }

    /// 某节点下三档各几条：(核心, 相关, 了解)。界面拿它说「这个节点里 3 条要背」。
    pub fn counts(&self, node: &str) -> (usize, usize, usize) {
        let mut c = (0, 0, 0);
        if let Some(m) = self.items.get(node) {
            for w in m.values() {
                match w {
                    3 => c.0 += 1,
                    2 => c.1 += 1,
                    1 => c.2 += 1,
                    _ => {}
                }
            }
        }
        c
    }

    /// 目标里的节点标题，按「最高档降序 → 标题升序」。
    /// 排序规则与旧版 `nodes` 一致：这是给人看的清单，换个顺序就像「我加的东西跑位了」。
    pub fn node_titles(&self) -> Vec<&str> {
        let mut v: Vec<&str> = self.items.keys().map(String::as_str).collect();
        v.sort_by(|a, b| {
            let wa = self.node_weight(a).unwrap_or(0);
            let wb = self.node_weight(b).unwrap_or(0);
            wb.cmp(&wa).then_with(|| a.cmp(b))
        });
        v
    }

    /// 这个目标一共标了多少条（界面显示规模用）
    pub fn item_total(&self) -> usize {
        self.items.values().map(|m| m.len()).sum()
    }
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
                // 条目级权重（S75）
                let mut items: BTreeMap<String, BTreeMap<String, i64>> = BTreeMap::new();
                if let Some(JsonValue::Obj(nodes)) = g.get("items") {
                    for (node, m) in nodes {
                        let JsonValue::Obj(map) = m else { continue };
                        let mut one = BTreeMap::new();
                        for (item, w) in map {
                            // 只收 1/2/3：别的值直接丢，不猜（与 save 的纪律同一条）
                            if let Some(w) = w.as_i64().filter(|w| (1..=3).contains(w)) {
                                one.insert(item.clone(), w);
                            }
                        }
                        if !one.is_empty() {
                            items.insert(node.clone(), one);
                        }
                    }
                }
                let mut legacy_nodes = Vec::new();
                if let Some(JsonValue::Obj(map)) = g.get("nodes") {
                    for (t, w) in map {
                        if let Some(w) = w.as_i64() {
                            legacy_nodes.push((t.clone(), w));
                        }
                    }
                    legacy_nodes.sort_by(|a, b| b.1.cmp(&a.1).then_with(|| a.0.cmp(&b.0)));
                }
                // 两个来源同时存在时**以条目为准**，旧节点档直接丢掉：
                // 留着它就等于留着第二个真相，迟早会有人问「到底听谁的」。
                if !items.is_empty() {
                    legacy_nodes.clear();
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
                    items,
                    legacy_nodes,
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
                // 写侧只产出 `items`；但**还没迁移的旧目标**要原样写回 `nodes`，
                // 否则「读一次 + 存一次」就会把用户的档位悄悄抹掉。
                // 迁移跑过之后 legacy_nodes 就是空的，这个分支自然消失。
                let weights = if g.items.is_empty() {
                    let nodes: Vec<String> = g
                        .legacy_nodes
                        .iter()
                        .map(|(t, w)| format!(r#""{}":{}"#, json_escape(t), w))
                        .collect();
                    format!(r#""nodes":{{{}}}"#, nodes.join(","))
                } else {
                    let nodes: Vec<String> = g
                        .items
                        .iter()
                        .map(|(node, m)| {
                            let one: Vec<String> = m
                                .iter()
                                .map(|(item, w)| format!(r#""{}":{}"#, json_escape(item), w))
                                .collect();
                            format!(r#""{}":{{{}}}"#, json_escape(node), one.join(","))
                        })
                        .collect();
                    format!(r#""items":{{{}}}"#, nodes.join(","))
                };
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
                    r#"{{"id":"{}","title":"{}","created":"{}","note":{},{},"log":[{}]}}"#,
                    json_escape(&g.id),
                    json_escape(&g.title),
                    json_escape(&g.created),
                    note,
                    weights,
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
/// 档位 → 人能读的标签（与 Web `LEVEL_LABEL`、Kotlin `levelLabel` 同值）
fn level_label(w: i64) -> &'static str {
    match w {
        3 => "核心",
        2 => "相关",
        _ => "了解",
    }
}

/// 调整**单个条目**在目标里的档位：1/2/3 = 设档，**0 = 移出**（S75）。
///
/// 纯内存操作（读-改-写由调用方负责），返回给用户看的一句话，调用方拿它写 log。
///
/// 节点的条目表被清空时顺手把节点也删掉——留着一个「里面一条也没有」的节点，
/// 界面上会出现一行点不开的空节点，而且它的档位（派生值）本来就是空的。
pub fn set_item_weight(
    gf: &mut GoalsFile,
    goal_id: &str,
    node_title: &str,
    item_id: &str,
    weight: i64,
) -> Result<String, String> {
    if item_id.trim().is_empty() {
        return Err("条目 id 不能为空".into());
    }
    let goal = gf
        .find_mut(goal_id)
        .ok_or_else(|| format!("目标 {goal_id} 不存在"))?;
    // 还没迁移的旧目标不能直接写条目：那样会凭空多出一个 items，
    // 而 nodes 里那条更大的档位还在（两个真相）。先迁移（expand），再写。
    if goal.items.is_empty() && !goal.legacy_nodes.is_empty() {
        return Err("这个目标还是旧的节点粒度，先跑一次迁移（goals_expand）".into());
    }
    let what = match weight {
        0 => {
            if let Some(m) = goal.items.get_mut(node_title) {
                m.remove(item_id);
                if m.is_empty() {
                    goal.items.remove(node_title);
                }
            }
            format!("「{node_title}」的 {item_id} 移出目标")
        }
        w if (1..=3).contains(&w) => {
            goal.items
                .entry(node_title.to_string())
                .or_default()
                .insert(item_id.to_string(), w);
            format!("「{node_title}」的 {item_id} 设为{}", level_label(w))
        }
        _ => return Err("weight 只能是 0/1/2/3".into()),
    };
    goal.log.push(stamp_log(&what));
    Ok(what)
}

/// 把**整个节点**设成同一档：该节点下这些条目（`item_ids`）全部写同一个权重，
/// 0 = 整个节点移出。
///
/// 存在的理由有两个，都不是过渡包袱：
///  1. AI 起草 / 手动新建目标时只知道「哪些节点重要」，模型的输入还没有细到条目
///     （S75 的决定 4 会把这条也下沉，但在那之前这是唯一的写法）；
///  2. 用户想「这个节点先整体背下来」时，逐条点 15 下没有意义。
///
/// 已有条目会被**覆盖**：这是「整节点同档」的语义，不是合并。
pub fn set_node_weight(
    gf: &mut GoalsFile,
    goal_id: &str,
    node_title: &str,
    weight: i64,
    item_ids: &[String],
) -> Result<String, String> {
    let goal = gf
        .find_mut(goal_id)
        .ok_or_else(|| format!("目标 {goal_id} 不存在"))?;
    let what = match weight {
        0 => {
            goal.items.remove(node_title);
            goal.legacy_nodes.retain(|(t, _)| t != node_title);
            format!("移出「{node_title}」")
        }
        w if (1..=3).contains(&w) => {
            if item_ids.is_empty() {
                return Err(format!("「{node_title}」里一条可标的条目都没有"));
            }
            let m = goal.items.entry(node_title.to_string()).or_default();
            m.clear();
            for id in item_ids {
                m.insert(id.clone(), w);
            }
            format!("「{node_title}」的 {} 条设为{}", item_ids.len(), level_label(w))
        }
        _ => return Err("weight 只能是 0/1/2/3".into()),
    };
    goal.log.push(stamp_log(&what));
    Ok(what)
}

/// 旧入口（PC `/api/goal/adjust`、手机端节点侧 chip）——**节点级**设档。
///
/// 目标已经是条目粒度时，「节点级设档」= 把它现有的每一条改到同一档
/// （不新增条目：凭空补条目等于替用户决定他哪些句子要背）。
/// 还是旧文件时就写 legacy_nodes，等迁移去展开。
pub fn set_weight(
    gf: &mut GoalsFile,
    goal_id: &str,
    node_title: &str,
    weight: i64,
) -> Result<String, String> {
    let has_items = gf
        .find_mut(goal_id)
        .ok_or_else(|| format!("目标 {goal_id} 不存在"))?
        .items
        .get(node_title)
        .is_some_and(|m| !m.is_empty());
    if has_items {
        let ids: Vec<String> = gf
            .find_mut(goal_id)
            .and_then(|g| g.items.get(node_title))
            .map(|m| m.keys().cloned().collect())
            .unwrap_or_default();
        return set_node_weight(gf, goal_id, node_title, weight, &ids);
    }
    let goal = gf
        .find_mut(goal_id)
        .ok_or_else(|| format!("目标 {goal_id} 不存在"))?;
    let what = match weight {
        0 => {
            goal.legacy_nodes.retain(|(t, _)| t != node_title);
            format!("移出「{node_title}」")
        }
        w if (1..=3).contains(&w) => {
            match goal.legacy_nodes.iter_mut().find(|(t, _)| t == node_title) {
                Some(entry) => entry.1 = w,
                None => goal.legacy_nodes.push((node_title.to_string(), w)),
            }
            goal.legacy_nodes
                .sort_by(|a, b| b.1.cmp(&a.1).then_with(|| a.0.cmp(&b.0)));
            format!("「{node_title}」设为{}", level_label(w))
        }
        _ => return Err("weight 只能是 0/1/2/3".into()),
    };
    goal.log.push(stamp_log(&what));
    Ok(what)
}

/// 一个节点里所有可标条目的 id：陈述的脚注 id + 边的 note id（S75）。
///
/// 顺序就是它们在文件里的顺序（陈述在上、关系在下）——展开成条目后界面上
/// 的顺序要和正文一致，否则「第 3 条」到底指哪句会说不清。
pub fn item_ids_at(nodes_dir: &std::path::Path, title: &str) -> Result<Vec<String>, String> {
    use crate::node_file::{read_node, title_to_filename};
    let p = nodes_dir.join(format!("{}.md", title_to_filename(title)));
    let md = fs::read_to_string(&p).map_err(|e| format!("读 {}: {e}", p.display()))?;
    let n = read_node(&md).map_err(|e| format!("{}: {}", p.display(), e.0))?;
    let mut out: Vec<String> = n
        .statements
        .iter()
        .map(|s| s.footnote_id.clone())
        .filter(|s| !s.is_empty())
        .collect();
    out.extend(n.edges.iter().map(|e| e.note_id.clone()).filter(|s| !s.is_empty()));
    Ok(out)
}

/// 把旧目标（节点档）展开成条目档 —— **一次性、幂等、零损失**（S75）。
///
/// 规则：节点档 w → 该节点下**每一条**陈述和边都给 w。于是
/// 「目标内/目标外」「先背哪个节点」与迁移前完全一致，变的只是数据结构。
///
/// 返回给人看的一句话（给启动页显示），没做事就是 None：
/// 用户有权知道自己的 goals.json 被改过，而不是某天发现文件长变了。
///
/// 读不到节点文件时**不猜**：那个节点整条跳过并计入 `missed`，绝不写一个
/// 「有节点名但一条条目都没有」的目标（那会让节点永远进不了复习队列）。
pub fn expand_legacy_at(
    goals_path: &std::path::Path,
    nodes_dir: &std::path::Path,
) -> Result<Option<String>, String> {
    let mut gf = load_at(goals_path);
    let mut goals_hit = 0usize;
    let mut nodes_hit = 0usize;
    let mut items_hit = 0usize;
    let mut missed: Vec<String> = Vec::new();

    for g in &mut gf.goals {
        if !g.items.is_empty() || g.legacy_nodes.is_empty() {
            continue;
        }
        let legacy = std::mem::take(&mut g.legacy_nodes);
        let mut any = false;
        for (title, w) in legacy {
            match item_ids_at(nodes_dir, &title) {
                Ok(ids) if !ids.is_empty() => {
                    nodes_hit += 1;
                    items_hit += ids.len();
                    let m = g.items.entry(title).or_default();
                    for id in ids {
                        m.insert(id, w);
                    }
                    any = true;
                }
                // 节点没了 / 一条条目都没有 → 跳过，记名字
                _ => missed.push(title),
            }
        }
        if any {
            goals_hit += 1;
            g.log.push(stamp_log(&format!(
                "目标粒度下沉到条目：{nodes_hit} 个节点展开成 {items_hit} 条"
            )));
        }
    }

    if goals_hit == 0 {
        return Ok(None);
    }
    save_at(goals_path, &gf)?;
    let mut msg = format!(
        "已把 {goals_hit} 个目标展开到条目：{nodes_hit} 个节点 → {items_hit} 条（复习范围不变）"
    );
    if !missed.is_empty() {
        msg.push_str(&format!(
            "；{} 个节点读不到已跳过：{}",
            missed.len(),
            missed.join("、")
        ));
    }
    Ok(Some(msg))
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
    // 新建时就展开成条目（S75）——不让「旧格式」再有新的产出。
    //
    // **要么全展开、要么全不展开**：只展开一半会留下一份 items + 一份 nodes 的混合目标，
    // 而解析时 items 会覆盖 nodes，没展开的那几个节点就静默消失了。
    // goals.json 与 nodes/ 同级，所以这里能自己找到节点目录。
    let nodes_dir = goals_path.parent().map(|p| p.join("nodes"));
    let mut items: BTreeMap<String, BTreeMap<String, i64>> = BTreeMap::new();
    let mut all_ok = nodes_dir.is_some();
    if let Some(dir) = nodes_dir.as_ref() {
        for (t, w) in &nodes {
            match item_ids_at(dir, t) {
                Ok(ids) if !ids.is_empty() => {
                    let m = items.entry(t.clone()).or_default();
                    for id in ids {
                        m.insert(id, *w);
                    }
                }
                _ => {
                    all_ok = false;
                    break;
                }
            }
        }
    }
    if all_ok {
        items.retain(|_, m| !m.is_empty());
    } else {
        items.clear();
    }

    gf.goals.push(Goal {
        id: new_goal_id(),
        title: title.to_string(),
        created: crate::extract::now_shanghai(),
        note,
        items,
        legacy_nodes: if all_ok { Vec::new() } else { nodes },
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

    /// 造一个节点文件（借 extract 的正规写法，别手拼 md）
    fn write_node(dir: &std::path::Path, title: &str, stmts: &[&str], edges: &str) {
        use crate::extract::{process_content, NodeStore};
        use crate::node_file::{title_to_filename, write_node as wn};
        let nodes_dir = dir.join("nodes");
        fs::create_dir_all(&nodes_dir).unwrap();
        let st: Vec<String> = stmts
            .iter()
            .map(|s| {
                format!(
                    r#"{{"content":"{s}","kind":"ai_written","citations":[{{"file":"m.md","line":1,"quote":"{s}"}}]}}"#
                )
            })
            .collect();
        let json = format!(
            r#"{{"nodes":[{{"title":"{title}","statements":[{}]}}],"edges":[{}]}}"#,
            st.join(","),
            edges.replace("__T__", title)
        );
        let mut store = NodeStore::new();
        process_content(&mut store, "m.md", &json, "m", "t", false).unwrap();
        store.apply_edges();
        for n in store.nodes.values() {
            fs::write(
                nodes_dir.join(format!("{}.md", title_to_filename(&n.title))),
                wn(n).unwrap(),
            )
            .unwrap();
        }
    }

    #[test]
    fn 保存时丢掉非法权重并降序排列() {
        let p = tmp("order");
        // 没有 nodes/ 目录 → 走旧格式（legacy_nodes），排序规则照旧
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
        let titles: Vec<&str> = g.legacy_nodes.iter().map(|(t, _)| t.as_str()).collect();
        assert_eq!(titles, vec!["核心", "相关", "低"]);
        assert_eq!(gf.active.as_deref(), Some(g.id.as_str()));
        assert!(g.log[0].what.contains("AI 起草"));
        // 落盘后能被读回（序列化没漂）
        let back = load_at(&p);
        assert_eq!(back.goals.len(), 1);
        assert_eq!(back.goals[0].legacy_nodes.len(), 3);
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

    /* ────────────────── S75：条目粒度 ────────────────── */

    #[test]
    fn 条目权重_读写往返与派生节点档() {
        let p = tmp("items-roundtrip");
        let mut gf = GoalsFile::default();
        gf.goals.push(Goal {
            id: "g1".into(),
            title: "搞懂编码".into(),
            created: "2026-11-06T13:00".into(),
            note: None,
            items: BTreeMap::new(),
            legacy_nodes: Vec::new(),
            log: Vec::new(),
        });
        // 手写几条：核心 1、相关 1、了解 1，外加一条要移出的
        set_item_weight(&mut gf, "g1", "编码", "编码-s1", 3).unwrap();
        set_item_weight(&mut gf, "g1", "编码", "编码-s2", 2).unwrap();
        set_item_weight(&mut gf, "g1", "编码", "编码-s3", 1).unwrap();
        set_item_weight(&mut gf, "g1", "编码", "编码-s4", 2).unwrap();
        set_item_weight(&mut gf, "g1", "编码", "编码-s4", 0).unwrap();
        save_at(&p, &gf).unwrap();

        let back = load_at(&p);
        let g = &back.goals[0];
        assert_eq!(g.items["编码"].len(), 3, "s4 被移出，剩 3 条");
        assert_eq!(g.item_weight("编码", "编码-s2"), Some(2));
        assert_eq!(g.item_weight("编码", "编码-s4"), None);
        assert_eq!(g.node_weight("编码"), Some(3), "节点档 = 条目里的最高档");
        assert_eq!(g.counts("编码"), (1, 1, 1));
        assert_eq!(g.item_total(), 3);
        assert!(g.legacy_nodes.is_empty(), "写条目之后不该再有节点档");
    }

    #[test]
    fn 条目被清空时节点也跟着消失() {
        let p = tmp("items-empty");
        let mut gf = GoalsFile::default();
        gf.goals.push(Goal {
            id: "g1".into(), title: "t".into(), created: "".into(), note: None,
            items: BTreeMap::new(), legacy_nodes: Vec::new(), log: Vec::new(),
        });
        set_item_weight(&mut gf, "g1", "编码", "编码-s1", 3).unwrap();
        assert_eq!(gf.goals[0].node_weight("编码"), Some(3));
        set_item_weight(&mut gf, "g1", "编码", "编码-s1", 0).unwrap();
        assert!(gf.goals[0].items.is_empty(), "最后一条移出后节点不该留空壳");
        let _ = p;
    }

    #[test]
    fn 旧目标零损失展开_队列范围不变() {
        let dir = tmp("expand");
        let root = dir.parent().unwrap().to_path_buf();
        write_node(
            &root,
            "编码",
            &["编码是注意加上用旧知识理解新东西。", "编码发生在感觉登记之后。"],
            r#"{"from":"__T__","to":"感觉登记","type":"Base","note":"编码的上一环节。"}"#,
        );
        // 旧格式目标：只有节点档
        fs::write(
            &dir,
            r#"{"goals":[{"id":"g1","title":"旧目标","created":"2026-10-23T23:45","note":null,"nodes":{"编码":2},"log":[]}],"active":"g1"}"#,
        )
        .unwrap();

        let msg = expand_legacy_at(&dir, &root.join("nodes")).unwrap().expect("应当迁移");
        assert!(msg.contains("1 个节点"), "要说人话：{msg}");

        let g = &load_at(&dir).goals[0];
        assert!(g.legacy_nodes.is_empty(), "迁移后不再有节点档");
        // 2 条陈述 + 1 条边说明，全部继承节点档 2 → 与迁移前「整节点相关」逐条等价
        assert_eq!(g.items["编码"].len(), 3);
        assert!(g.items["编码"].values().all(|w| *w == 2));
        assert_eq!(g.node_weight("编码"), Some(2));
        // 落盘的是 items，不是 nodes
        let raw = fs::read_to_string(&dir).unwrap();
        assert!(raw.contains(r#""items""#) && !raw.contains(r#""nodes""#));

        // 幂等：再跑一次什么都不做
        assert!(expand_legacy_at(&dir, &root.join("nodes")).unwrap().is_none());
    }

    #[test]
    fn 读不到节点文件时跳过并说明() {
        let dir = tmp("expand-miss");
        let root = dir.parent().unwrap().to_path_buf();
        fs::create_dir_all(root.join("nodes")).unwrap();
        fs::write(
            &dir,
            r#"{"goals":[{"id":"g1","title":"旧","created":"","note":null,"nodes":{"不存在的节点":3},"log":[]}],"active":null}"#,
        )
        .unwrap();
        let msg = expand_legacy_at(&dir, &root.join("nodes")).unwrap();
        assert!(msg.is_none(), "一条都没展开成功就不该说「已迁移」");
        // 文件不能被改坏：节点档还在，等节点回来再迁
        let g = &load_at(&dir).goals[0];
        assert_eq!(g.legacy_nodes.len(), 1);
    }

    #[test]
    fn 新建目标时直接展开成条目() {
        let p = tmp("save-expand");
        let root = p.parent().unwrap().to_path_buf();
        write_node(&root, "编码", &["编码是注意加上用旧知识理解新东西。"], "");
        let gf = save_goal_at(&p, "新目标", vec![("编码".into(), 3)], "manual", None).unwrap();
        let g = &gf.goals[0];
        assert!(g.legacy_nodes.is_empty(), "有节点目录就该直接写条目");
        assert_eq!(g.node_weight("编码"), Some(3));
        assert_eq!(g.items["编码"].len(), 1);
    }
}
