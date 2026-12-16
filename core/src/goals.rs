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
    /// 节点标题 → **进这次目标的条目 id 集合**（陈述脚注 id / 边 note id）
    ///
    /// ## S75b：从「三档」降成「二分」
    ///
    /// S75 把粒度下沉到条目时还带着三档（核心/相关/了解），那是节点级 D27 的遗留：
    /// 3 档是在**500 个概念里挑十几个**时做粗分的工具。粒度到了句子，用户已经逐句
    /// 决定「这句要不要」，再让他回答「多重要」是在一个已经筛过的小集合里做二次排序。
    ///
    /// 更硬的事实：三档只有**两种行为**——进队列 / 不进队列（`了解` 和「没标」
    /// 行为完全一样，只差一枚灰色胶囊）。而核心与相关都进队列，只差排序先后。
    /// 实际数据也印证了：qql2 的库 6 个月 289 条标注里，「了解」一次都没用过。
    ///
    /// 所以这里就是「在 / 不在」。排序回到最朴素的口径：新卡 → 最早到期。
    ///
    /// 用 BTreeMap 而不是 Vec：写出来的 JSON 键序稳定（diff 才看得懂）。
    /// 值用 Vec<String> 而不是 Set：保持文件里的顺序，界面上「第几条」才对得上正文。
    pub items: BTreeMap<String, Vec<String>>,
    /// 旧文件里的节点档（`nodes` 字段）。**只读、只在迁移时用，正常写侧不产出**
    ///
    /// 但有**一个例外**（S197 补）：界面上的「+ 目标」只给节点级信息（没有条目 id），
    /// 这时会先记成待展开的 legacy；如果这个目标已经有 `items`，两边会同时非空。
    ///
    /// 老实现的处理是「items 非空就把 legacy 整个丢掉」——那等于用户刚点完加入，
    /// 下一个写盘周期它就消失了（真机上就这么丢了一个节点）。
    /// 现在的口径：**两边都写，读回时按标题去重**（同一个节点既在 items 又在 legacy，
    /// 以 items 为准）。两个来源的「真相冲突」只可能发生在同一个标题上，
    /// 不同标题的两条记录不是冲突，是两条不同的东西。
    pub legacy_nodes: Vec<(String, i64)>,
    /// S196：**用户手动**移出过的整节点 —— 永久排除，AI 补目标不再建议它。
    ///
    /// 为什么需要：移出只从 `items` 里删，下次补目标它又回到候选池，
    /// AI 会把一条用户已经明确否决过的节点再推一遍。用户点过一次「不要」，
    /// 就是一次确定的判断，不该被模型反复挑战。
    ///
    /// **只记用户动作**（界面 chip / 复习页改归属）。AI 细粒度挑剩的条目不记——
    /// 那是模型这次的判断，不是用户的裁决；记下来等于把模型的误差永久化。
    pub excluded_nodes: Vec<String>,
    /// 同上，条目级：节点 → 用户手动移出过的条目 id（陈述脚注 id / 边 note id）
    pub excluded_items: BTreeMap<String, Vec<String>>,
    /// S254：条目**归属来源状态**（目标 × 节点 × 条目 id）。
    ///
    /// 缺省（没有记录）= 未看过：AI 没判定过，用户也没决定过。
    /// 记录值见 [MARK_AI_IN] / [MARK_AI_OUT] / [MARK_AI_OUT_USER_IN] / [MARK_USER_IN] / [MARK_USER_OUT]。
    ///
    /// 为什么要有：以前只有「在 items / 不在 items」这个结果，谁做的决定查不到。
    /// 于是 AI 每次补目标都从零看起（把用户亲手加回来的又当没看见），用户也无法
    /// 在界面上确认「这条到底是谁判的」。有了来源，AI 只处理没看过的，用户裁决永远优先。
    pub marks: BTreeMap<String, BTreeMap<String, String>>,
    pub log: Vec<GoalLog>,
}

/// 条目归属来源（S254）。缺省 = 未看过；其余五种是**最后一次决定性动作**。
pub const MARK_AI_IN: &str = "ai_in";
pub const MARK_AI_OUT: &str = "ai_out";
/// AI 判定排除过，用户又手动把它归入目标（用户覆盖了 AI 的判断）。
pub const MARK_AI_OUT_USER_IN: &str = "ai_out_user_in";
/// 用户手动归入（AI 没判定过，或判定过加入）。
pub const MARK_USER_IN: &str = "user_in";
/// 用户手动移出（不管 AI 之前怎么判）。
pub const MARK_USER_OUT: &str = "user_out";

fn valid_mark(s: &str) -> bool {
    matches!(s, MARK_AI_IN | MARK_AI_OUT | MARK_AI_OUT_USER_IN | MARK_USER_IN | MARK_USER_OUT)
}

impl Goal {
    /// 这个节点有句子在目标里吗（界面：标题 chip、脑图淡出都问它）
    ///
    /// S254：**待展开的节点（legacy_nodes）也算在目标内**。以前只看 items，
    /// 界面「+ 目标」刚点完的节点（只写进 nodes）读回来就像没加过一样。
    pub fn in_goal(&self, node: &str) -> bool {
        self.items.get(node).is_some_and(|v| !v.is_empty())
            || self.legacy_nodes.iter().any(|(t, w)| t == node && *w >= 2)
    }

    /// 这条的归属来源。`None` = 未看过（AI 没判过、用户没操作过）。
    pub fn mark_of(&self, node: &str, item: &str) -> Option<&str> {
        self.marks.get(node).and_then(|m| m.get(item)).map(String::as_str)
    }

    /// 这条还是「未看过」的白纸吗（AI 只处理这些）。
    pub fn is_item_untouched(&self, node: &str, item: &str) -> bool {
        self.mark_of(node, item).is_none()
    }

    fn set_mark(&mut self, node: &str, item: &str, state: &str) {
        let m = self.marks.entry(node.to_string()).or_default();
        m.insert(item.to_string(), state.to_string());
    }

    /// 记一次归属判定（S254）。`by_user` 决定写进用户态还是 AI 态。
    ///
    /// 铁律：**AI 永远不覆盖用户裁决**（user_in / user_out / ai_out_user_in）；
    /// 用户手动归入一条被 AI 排除过的条目 → 记成 [MARK_AI_OUT_USER_IN]（「AI 说不要、你加回来」）。
    fn apply_mark_judgment(&mut self, node: &str, item: &str, in_goal: bool, by_user: bool) {
        let prev = self.mark_of(node, item).map(str::to_string);
        let next = if by_user {
            if in_goal {
                if matches!(prev.as_deref(), Some(MARK_AI_OUT) | Some(MARK_AI_OUT_USER_IN)) {
                    MARK_AI_OUT_USER_IN
                } else {
                    MARK_USER_IN
                }
            } else {
                MARK_USER_OUT
            }
        } else {
            match prev.as_deref() {
                Some(MARK_USER_IN) | Some(MARK_USER_OUT) | Some(MARK_AI_OUT_USER_IN) => return,
                _ => {
                    if in_goal { MARK_AI_IN } else { MARK_AI_OUT }
                }
            }
        };
        self.set_mark(node, item, next);
    }

    /// 这一条在不在目标里
    pub fn has_item(&self, node: &str, item: &str) -> bool {
        self.items.get(node).is_some_and(|v| v.iter().any(|x| x == item))
    }

    /// 某节点下有几条在目标里
    pub fn item_count(&self, node: &str) -> usize {
        self.items.get(node).map(|v| v.len()).unwrap_or(0)
    }

    /// 目标里的节点标题，按「条数降序 → 标题升序」。
    /// 条数最多的那个通常就是这次的主战场；同数按标题排，保证顺序稳定
    /// （清单顺序会变的话，人会觉得「我加的东西跑位了」）。
    pub fn node_titles(&self) -> Vec<&str> {
        let mut v: Vec<&str> = self.items.keys().map(String::as_str).collect();
        v.sort_by(|a, b| {
            self.item_count(b)
                .cmp(&self.item_count(a))
                .then_with(|| a.cmp(b))
        });
        v
    }

    /// 这个目标一共标了多少条（界面显示规模用）
    pub fn item_total(&self) -> usize {
        self.items.values().map(|v| v.len()).sum()
    }

    /* ── S196 排除列表：用户手动移出过的东西 ── */

    /// 用户手动移出过这个节点吗（整节点）
    pub fn is_node_excluded(&self, node: &str) -> bool {
        self.excluded_nodes.iter().any(|t| t == node)
    }

    /// 用户手动移出过这条吗
    pub fn is_item_excluded(&self, node: &str, item: &str) -> bool {
        self.excluded_items
            .get(node)
            .is_some_and(|v| v.iter().any(|x| x == item))
    }

    /// 用户手动排除了这个节点下的几条
    pub fn excluded_items_of(&self, node: &str) -> &[String] {
        self.excluded_items.get(node).map(Vec::as_slice).unwrap_or(&[])
    }

    fn exclude_node(&mut self, node: &str) {
        if !self.is_node_excluded(node) {
            self.excluded_nodes.push(node.to_string());
        }
    }

    fn include_node(&mut self, node: &str) {
        self.excluded_nodes.retain(|t| t != node);
    }

    fn exclude_item(&mut self, node: &str, item: &str) {
        let v = self.excluded_items.entry(node.to_string()).or_default();
        if !v.iter().any(|x| x == item) {
            v.push(item.to_string());
        }
    }

    fn include_item(&mut self, node: &str, item: &str) {
        if let Some(v) = self.excluded_items.get_mut(node) {
            v.retain(|x| x != item);
            if v.is_empty() {
                self.excluded_items.remove(node);
            }
        }
        // 条目被明确要回来，说明整个节点也不是「不要」了
        self.include_node(node);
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
                // 条目集合（S75b 二分）。**两种写法都认**：
                //   新：`"items":{"编码":["编码-s1","编码-s3"]}`
                //   S75 中途版：`"items":{"编码":{"编码-s1":3,"编码-s2":2}}`
                // 数字版里 >=2（核心/相关）算「在」，1（了解）算「不在」——
                // 它本来就不进队列，二分之后「不在」才是不骗人的说法。
                let mut items: BTreeMap<String, Vec<String>> = BTreeMap::new();
                if let Some(JsonValue::Obj(nodes)) = g.get("items") {
                    for (node, m) in nodes {
                        let mut one: Vec<String> = Vec::new();
                        match m {
                            JsonValue::Arr(ids) => {
                                for v in ids {
                                    if let Some(id) = v.as_str().filter(|s| !s.is_empty()) {
                                        if !one.iter().any(|x| x == id) {
                                            one.push(id.to_string());
                                        }
                                    }
                                }
                            }
                            JsonValue::Obj(map) => {
                                for (item, w) in map {
                                    if w.as_i64().is_some_and(|w| w >= 2) && !one.iter().any(|x| x == item) {
                                        one.push(item.clone());
                                    }
                                }
                            }
                            _ => continue,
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
                // 两个来源同时存在时**按标题去重**：同一个节点以条目为准，
                // 其余标题各算各的（S197：以前是「items 非空就整个丢掉」，真机上丢过节点）。
                if !items.is_empty() {
                    legacy_nodes.retain(|(t, _)| !items.contains_key(t));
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
                // S196 排除列表：老文件没有这一段，缺字段就是「没有排除过任何东西」，
                // 不能因为升级把所有历史节点当成用户否决过。
                let mut excluded_nodes: Vec<String> = Vec::new();
                let mut excluded_items: BTreeMap<String, Vec<String>> = BTreeMap::new();
                if let Some(ex) = g.get("excluded") {
                    if let Some(JsonValue::Arr(ns)) = ex.get("nodes") {
                        for v in ns {
                            if let Some(t) = v.as_str().filter(|s| !s.is_empty()) {
                                if !excluded_nodes.iter().any(|x| x == t) {
                                    excluded_nodes.push(t.to_string());
                                }
                            }
                        }
                    }
                    if let Some(JsonValue::Obj(map)) = ex.get("items") {
                        for (node, v) in map {
                            let mut one: Vec<String> = Vec::new();
                            if let JsonValue::Arr(ids) = v {
                                for id in ids {
                                    if let Some(id) = id.as_str().filter(|s| !s.is_empty()) {
                                        if !one.iter().any(|x| x == id) {
                                            one.push(id.to_string());
                                        }
                                    }
                                }
                            }
                            if !one.is_empty() {
                                excluded_items.insert(node.clone(), one);
                            }
                        }
                    }
                }
                // S254 归属状态表。缺字段/坏条目都按「没记录」处理，不认识的状态跳过
                // （文件是手改过的概率不低，读不出来不该让整个目标消失）。
                let mut marks: BTreeMap<String, BTreeMap<String, String>> = BTreeMap::new();
                if let Some(JsonValue::Obj(map)) = g.get("marks") {
                    for (node, v) in map {
                        if let JsonValue::Obj(m) = v {
                            let mut one: BTreeMap<String, String> = BTreeMap::new();
                            for (item, st) in m {
                                if let Some(st) = st.as_str().filter(|x| valid_mark(x)) {
                                    one.insert(item.clone(), st.to_string());
                                }
                            }
                            if !one.is_empty() {
                                marks.insert(node.clone(), one);
                            }
                        }
                    }
                }
                out.goals.push(Goal {
                    id,
                    title: g.get("title").and_then(|v| v.as_str()).unwrap_or_default().to_string(),
                    created: g.get("created").and_then(|v| v.as_str()).unwrap_or_default().to_string(),
                    note: g.get("note").and_then(|v| v.as_str()).map(String::from),
                    items,
                    legacy_nodes,
                    excluded_nodes,
                    excluded_items,
                    marks,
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
                // 写侧的主产物是 `items`；**还没展开的旧节点档**要原样写回 `nodes`，
                // 否则「读一次 + 存一次」就会把用户的档位悄悄抹掉。
                // S197：两段可以同时出现（界面「+ 目标」只给节点级信息 → 先记 legacy），
                // 所以这里拼在一起，不再二选一。
                let mut parts: Vec<String> = Vec::new();
                if !g.items.is_empty() {
                    // 条目写成**数组**：`"编码":["编码-s1","编码-s3"]`。
                    // 比 `{"id":3}` 少一层嵌套，也让「在/不在」一眼看得出
                    // ——文件是给人看的（会进 git、会被手改）。
                    let nodes: Vec<String> = g
                        .items
                        .iter()
                        .map(|(node, ids)| {
                            let one: Vec<String> =
                                ids.iter().map(|i| format!(r#""{}""#, json_escape(i))).collect();
                            format!(r#""{}":[{}]"#, json_escape(node), one.join(","))
                        })
                        .collect();
                    parts.push(format!(r#""items":{{{}}}"#, nodes.join(",")));
                }
                if !g.legacy_nodes.is_empty() {
                    let nodes: Vec<String> = g
                        .legacy_nodes
                        .iter()
                        .map(|(t, w)| format!(r#""{}":{}"#, json_escape(t), w))
                        .collect();
                    parts.push(format!(r#""nodes":{{{}}}"#, nodes.join(",")));
                }
                // 两头都空（空目标）也要占一个字段位：这里后面紧跟 `,"log"`，
                // 少一段就成了 `,,`——文件立刻不是 JSON。
                if parts.is_empty() {
                    parts.push(r#""items":{}"#.to_string());
                }
                let weights = parts.join(",");
                // S196 排除列表：**只在有内容时写**。老目标不该因为升级凭空多出一个
                // 空字段（文件是给人看、会进 git 的），没排除过就当作没有这一段。
                let excluded = if g.excluded_nodes.is_empty() && g.excluded_items.is_empty() {
                    String::new()
                } else {
                    let ns: Vec<String> = g
                        .excluded_nodes
                        .iter()
                        .map(|t| format!(r#""{}""#, json_escape(t)))
                        .collect();
                    let its: Vec<String> = g
                        .excluded_items
                        .iter()
                        .map(|(node, ids)| {
                            let one: Vec<String> =
                                ids.iter().map(|i| format!(r#""{}""#, json_escape(i))).collect();
                            format!(r#""{}":[{}]"#, json_escape(node), one.join(","))
                        })
                        .collect();
                    format!(r#","excluded":{{"nodes":[{}],"items":{{{}}}}}"#, ns.join(","), its.join(","))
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
                // S254：归属状态表。没有记录就不写这一段（与 excluded 同一条纪律）。
                let marks = if g.marks.is_empty() {
                    String::new()
                } else {
                    let nodes: Vec<String> = g
                        .marks
                        .iter()
                        .filter(|(_, m)| !m.is_empty())
                        .map(|(node, m)| {
                            let one: Vec<String> = m
                                .iter()
                                .map(|(item, st)| {
                                    format!(r#""{}":"{}""#, json_escape(item), json_escape(st))
                                })
                                .collect();
                            format!(r#""{}":{{{}}}"#, json_escape(node), one.join(","))
                        })
                        .collect();
                    if nodes.is_empty() { String::new() }
                    else { format!(r#","marks":{{{}}}"#, nodes.join(",")) }
                };
                format!(
                    r#"{{"id":"{}","title":"{}","created":"{}","note":{},{},"log":[{}]{}{}}}"#,
                    json_escape(&g.id),
                    json_escape(&g.title),
                    json_escape(&g.created),
                    note,
                    weights,
                    log.join(","),
                    excluded,
                    marks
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
/// 把**一条**加入 / 移出这次目标（S75b：二分，没有档位）。
///
/// 纯内存操作（读-改-写由调用方负责），返回给用户看的一句话，调用方拿它写 log。
/// 节点的条目清空时顺手把节点也删掉——留着一个「里面一条也没有」的节点，
/// 界面上会出现一行点不开的空节点。
pub fn set_item(
    gf: &mut GoalsFile,
    goal_id: &str,
    node_title: &str,
    item_id: &str,
    in_goal: bool,
) -> Result<String, String> {
    set_item_by(gf, goal_id, node_title, item_id, in_goal, true)
}

/// [set_item] 的带来源版本（S196）。`by_user = true` 才把「移出」记进排除列表。
///
/// AI 细粒度挑剩的条目走 `by_user = false`：那是模型这次的判断，不是用户的裁决。
/// 若也记账，模型漏挑一次就等于用户永远失去这条——错误被永久化，还查不出来。
pub fn set_item_by(
    gf: &mut GoalsFile,
    goal_id: &str,
    node_title: &str,
    item_id: &str,
    in_goal: bool,
    by_user: bool,
) -> Result<String, String> {
    if item_id.trim().is_empty() {
        return Err("条目 id 不能为空".into());
    }
    let goal = gf
        .find_mut(goal_id)
        .ok_or_else(|| format!("目标 {goal_id} 不存在"))?;
    // 还没迁移的旧目标不能直接写条目：那样会凭空多出一个 items，
    // 而 nodes 里那条还在（两个真相）。先迁移（expand），再写。
    if goal.items.is_empty() && !goal.legacy_nodes.is_empty() {
        return Err("这个目标还是旧的节点粒度，先跑一次迁移（goals_expand）".into());
    }
    // S254：AI 判定永远不覆盖用户裁决（user_in / user_out / 覆盖态）。
    // 用户亲手移出的，AI 再加回来等于白点；用户亲手加入的，AI 也不能撤掉。
    if !by_user {
        if let Some(prev) = goal.mark_of(node_title, item_id) {
            if matches!(prev, MARK_USER_IN | MARK_USER_OUT | MARK_AI_OUT_USER_IN) {
                return Ok(format!("「{node_title}」这条由你手动决定过，保持不动"));
            }
        }
    }
    let what = if in_goal {
        {
            let v = goal.items.entry(node_title.to_string()).or_default();
            if !v.iter().any(|x| x == item_id) {
                v.push(item_id.to_string());
            }
        }
        // 明确要回来 = 撤销之前的否决（S196）：排除列表必须可逆，
        // 否则用户改主意之后 AI 永远不会再提这条。
        goal.include_item(node_title, item_id);
        format!(
            "「{node_title}」加了一条进目标（共 {} 条）",
            goal.item_count(node_title)
        )
    } else {
        if let Some(v) = goal.items.get_mut(node_title) {
            v.retain(|x| x != item_id);
            if v.is_empty() {
                goal.items.remove(node_title);
            }
        }
        if by_user {
            goal.exclude_item(node_title, item_id);
        }
        format!("「{node_title}」移出一条")
    };
    // S254：记录这次判定的来源（AI / 用户）。用户态永不被 AI 覆盖。
    goal.apply_mark_judgment(node_title, item_id, in_goal, by_user);
    goal.log.push(stamp_log(&what));
    Ok(what)
}

/// 把**整个节点**加进 / 移出这次目标（整节点批量动作）。
///
/// 存在的理由：AI 起草和手动新建目标只知道「哪些概念重要」，其条目还没细到句子
/// （模型的输入仍是「标题 · 连接数」）；用户想「这个概念整体先过一遍」时，
/// 逐条点 15 下也没有意义。
pub fn set_node_items(
    gf: &mut GoalsFile,
    goal_id: &str,
    node_title: &str,
    in_goal: bool,
    item_ids: &[String],
) -> Result<String, String> {
    set_node_items_by(gf, goal_id, node_title, in_goal, item_ids, true)
}

/// [set_node_items] 的带来源版本（S196）。规则的落点：
/// - **加入**：跳过用户此前手动排除的条目（不吃掉他的否决），并撤销「整节点排除」
/// - **移出**：用户手动移出 → 整个节点进排除列表，AI 不再建议它
pub fn set_node_items_by(
    gf: &mut GoalsFile,
    goal_id: &str,
    node_title: &str,
    in_goal: bool,
    item_ids: &[String],
    by_user: bool,
) -> Result<String, String> {
    let goal = gf
        .find_mut(goal_id)
        .ok_or_else(|| format!("目标 {goal_id} 不存在"))?;
    let what = if in_goal {
        let kept: Vec<String> = item_ids
            .iter()
            .filter(|i| !goal.is_item_excluded(node_title, i))
            .cloned()
            .collect();
        if kept.is_empty() {
            return Err(if item_ids.is_empty() {
                format!("「{node_title}」里一条可标的条目都没有")
            } else {
                format!("「{node_title}」的条目都被你移出过，整节点加进来也是空的")
            });
        }
        let skipped = item_ids.len() - kept.len();
        goal.items.insert(node_title.to_string(), kept.clone());
        goal.include_node(node_title);
        // S254：整节点加入的每条都记来源（用户手动 / AI 补齐）。
        for id in &kept {
            goal.apply_mark_judgment(node_title, id, true, by_user);
        }
        if skipped > 0 {
            format!(
                "「{node_title}」整个加进目标（{} 条，跳过你移出过的 {} 条）",
                kept.len(),
                skipped
            )
        } else {
            format!("「{node_title}」整个加进目标（{} 条）", kept.len())
        }
    } else {
        // S254：整节点移出前先把涉及的条目记成「排除」——否则下次 AI 又把它挑回来。
        let prev_ids: Vec<String> = goal.items.get(node_title).cloned().unwrap_or_default();
        let all: Vec<String> = prev_ids.iter().chain(item_ids.iter()).cloned().collect();
        for id in &all {
            goal.apply_mark_judgment(node_title, id, false, by_user);
        }
        goal.items.remove(node_title);
        goal.legacy_nodes.retain(|(t, _)| t != node_title);
        if by_user {
            goal.exclude_node(node_title);
        }
        format!("「{node_title}」移出目标")
    };
    goal.log.push(stamp_log(&what));
    Ok(what)
}

/// 旧入口（PC `/api/goal/adjust`、Web 的 GoalChip）——带数字的档位。
///
/// 二分之后没有档位了，但外部调用还在传 0/1/2/3。翻译规则：
/// - **0 或 1 → 移出**（`1` 旧义是「了解」，它本来就不进队列，二分后就是「不在」）
/// - **2 或 3 → 加入**（原先的 核心/相关 都属于「这次要背」）
///
/// 这条映射是单向的：写回去不会再有档位，只会变成「在」。老客户端继续能用，
/// 但它表达的精度会降到二分——这是这次简化接受的代价。
pub fn set_weight(
    gf: &mut GoalsFile,
    goal_id: &str,
    node_title: &str,
    weight: i64,
) -> Result<String, String> {
    set_weight_by(gf, goal_id, node_title, weight, true)
}

/// [set_weight] 的带来源版本（S196）。与 [set_item_by] 同一个理由：
/// 只有用户的动作才进排除列表，AI 批量剔除不算。
pub fn set_weight_by(
    gf: &mut GoalsFile,
    goal_id: &str,
    node_title: &str,
    weight: i64,
    by_user: bool,
) -> Result<String, String> {
    let in_goal = weight >= 2;
    // 已有的条目就按「整节点」处理（不新增条目：凭空补条目等于替用户决定他哪些句子要背）
    let existing: Vec<String> = gf
        .find_mut(goal_id)
        .ok_or_else(|| format!("目标 {goal_id} 不存在"))?
        .items
        .get(node_title)
        .cloned()
        .unwrap_or_default();
    if existing.is_empty() && in_goal {
        // 目标里还没有这个节点、调用方也只给了节点级信息 → 记成 legacy，
        // 由迁移（expand_legacy_at）在能读到 nodes/ 时展开成条目
        let goal = gf
            .find_mut(goal_id)
            .ok_or_else(|| format!("目标 {goal_id} 不存在"))?;
        goal.legacy_nodes.retain(|(t, _)| t != node_title);
        goal.legacy_nodes.push((node_title.to_string(), 2));
        goal.include_node(node_title);
        let what = format!("「{node_title}」加进目标（待展开成条目）");
        goal.log.push(stamp_log(&what));
        return Ok(what);
    }
    set_node_items_by(gf, goal_id, node_title, in_goal, &existing, by_user)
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
        // S197：以前是「有 items 就整条跳过」——界面「+ 目标」加进来的待展开节点
        // 就永远等不到展开（真机上它在下一次写盘时还丢过一次）。现在只看 legacy 有没有。
        if g.legacy_nodes.is_empty() {
            continue;
        }
        let legacy = std::mem::take(&mut g.legacy_nodes);
        let mut any = false;
        for (title, w) in legacy {
            // 二分之后：旧档位 >=2（核心/相关）→ 「在」，1（了解）→ 「不在」。
            // 不了解也是一种答案：它本来就不进队列，不该在迁移里被偷偷升级成「要背」。
            if w < 2 {
                continue;
            }
            match item_ids_at(nodes_dir, &title) {
                Ok(ids) if !ids.is_empty() => {
                    nodes_hit += 1;
                    items_hit += ids.len();
                    // S254：节点级加入是用户动作（界面「+ 目标」/ 整个节点加进来），
                    // 展开出的每条都记成 user_in。
                    for id in &ids {
                        g.apply_mark_judgment(&title, id, true, true);
                    }
                    g.items.insert(title, ids);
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
    let mut items: BTreeMap<String, Vec<String>> = BTreeMap::new();
    let mut all_ok = nodes_dir.is_some();
    if let Some(dir) = nodes_dir.as_ref() {
        for (t, w) in &nodes {
            // 二分（S75b）：旧档位 >=2 才进；1（了解）不进。调用方还在传数字，
            // 这里做最后一次翻译，写出去的只有「在」。
            if *w < 2 {
                continue;
            }
            match item_ids_at(dir, t) {
                Ok(ids) if !ids.is_empty() => {
                    items.insert(t.clone(), ids);
                }
                _ => {
                    all_ok = false;
                    break;
                }
            }
        }
    }
    if !all_ok {
        items.clear();
    }

    gf.goals.push(Goal {
        id: new_goal_id(),
        title: title.to_string(),
        created: crate::extract::now_shanghai(),
        note,
        items,
        legacy_nodes: if all_ok { Vec::new() } else { nodes },
        excluded_nodes: Vec::new(),
        excluded_items: BTreeMap::new(),
        log,
            marks: Default::default(),
});
    gf.active = gf.goals.last().map(|g| g.id.clone());
    save_at(goals_path, &gf)?;
    Ok(gf)
}

/// 目标改名（S84）。只改 `Goal.title` —— `active` 按 id 引用、`items` 是节点→条目 id，
/// 目标又不进图谱，所以**没有任何级联**要跟：一次读-改-写 goals.json 就够了。
///
/// 对比 `writeback::rename`（节点改名）要级联更新所有指向它的边与文件：目标是
/// 一层筛选，不是图谱实体，改名碰不到任何节点。这也是它值得单独做、又很便宜的原因。
///
/// 与 `save_goal_at` / 手机端 `goal_create` 同一套纪律：trim、非空、按 title 查重、
/// 序列化先自校验再原子写（都在 [save_at] 里）。改名写一条 log，历史可追溯。
///
/// 返回 `(旧名, 新名)`。改成自己现在的名字是**无操作**：返回 ok，但不写盘、不记 log
/// ——误触一次不该在历史里留一条假改动。
pub fn rename_goal_at(
    goals_path: &std::path::Path,
    id: &str,
    new_title: &str,
) -> Result<(String, String), String> {
    let new_title = new_title.trim();
    if new_title.is_empty() {
        return Err("目标名字不能为空".into());
    }
    let mut gf = load_at(goals_path);
    let old = gf
        .goals
        .iter()
        .find(|g| g.id == id)
        .map(|g| g.title.clone())
        .ok_or_else(|| "没有这个目标".to_string())?;
    if old == new_title {
        return Ok((old.clone(), old));
    }
    // 按 title 查重要**排除自己**：名字唯一由内核保证，改名时自己不算撞名。
    if gf.goals.iter().any(|g| g.id != id && g.title == new_title) {
        return Err(format!("已经有叫「{new_title}」的目标了"));
    }
    let g = gf.find_mut(id).expect("上面已确认 id 存在");
    g.title = new_title.to_string();
    g.log.push(stamp_log(&format!("改名：「{old}」→「{new_title}」")));
    save_at(goals_path, &gf)?;
    Ok((old, new_title.to_string()))
}

/// 切换「当前目标」（S239）。`id` 为空 = 取消激活（回到「全部」）。
///
/// **为什么需要它**：`goals.json.active` 原来只在新建目标时被改写，而 UI 里点「切换」
/// 只写手机本地偏好（`review_goal`）。于是 Agent 认的当前目标与用户看到的那一个
/// 可以是两个不同的目标——同一句话「补齐目标」，人以为在补 A，AI 补的是 B。
/// 对话式管理目标必须先把这两份状态对齐，否则卡片上一切到底。
///
/// 幂等：已经是这个 id 就不写盘、不记 log。
pub fn set_active_at(goals_path: &std::path::Path, id: &str) -> Result<Option<String>, String> {
    let mut gf = load_at(goals_path);
    let want = if id.trim().is_empty() { None } else { Some(id.trim()) };
    if let Some(w) = want {
        if gf.goals.iter().all(|g| g.id != w) {
            return Err("没有这个目标".into());
        }
    }
    if gf.active.as_deref() == want {
        return Ok(gf.active.clone());
    }
    gf.active = want.map(|s| s.to_string());
    // 只在目标自己的 log 里记一笔：切到「全部」没有归属目标，不写。
    if let Some(w) = want {
        if let Some(g) = gf.find_mut(w) {
            g.log.push(stamp_log("设为当前目标"));
        }
    }
    save_at(goals_path, &gf)?;
    Ok(gf.active.clone())
}

/// AI 维护**已有目标**时给模型的上下文（S85）：目标已覆盖什么、还有哪些候选没进目标。
///
/// 候选按「目标建立之后新增」优先、再按连接数降序——知识库随时摄入新知识，
/// 维护时最该先看的就是这批。`limit` 是给上下文窗口留的闸门，截断会明确说出来，
/// 不静默丢一半清单让模型以为看全了。
pub struct MaintainDigest {
    pub goal_title: String,
    pub in_goal: String,
    pub candidates: String,
    pub candidate_total: usize,
    pub truncated: bool,
}

/// 只认 `YYYY-MM-DD…` 形状的 ISO 时间；历史脏数据 / 测试里的短串一律不算「新增」，
/// 免得把老节点全标成新知识，反而把真正新摄入的淹掉。
fn is_after(node_at: &str, goal_created: &str) -> bool {
    let a: String = node_at.chars().take(16).collect();
    let b: String = goal_created.chars().take(16).collect();
    let date_ok = |s: &str| {
        let v = s.as_bytes();
        v.len() >= 10 && v[4] == b'-' && v[7] == b'-'
    };
    if !date_ok(&a) || !date_ok(&b) {
        return false;
    }
    a > b
}

pub fn maintain_digest_at(
    goals_path: &std::path::Path,
    nodes_dir: &std::path::Path,
    goal_id: &str,
    limit: usize,
) -> Result<MaintainDigest, String> {
    use crate::node_file::{is_node_path, read_node};
    let gf = load_at(goals_path);
    let goal = gf
        .goals
        .iter()
        .find(|g| g.id == goal_id)
        .ok_or_else(|| "没有这个目标".to_string())?;
    let goal_title = goal.title.clone();
    let created = goal.created.clone();
    let in_titles: std::collections::BTreeSet<String> = goal.items.keys().cloned().collect();

    // 已在目标内：AI 主要需要知道「别重复建议」，太长就截断（内核写入时本来也会幂等跳过）
    let mut in_lines: Vec<String> = goal
        .items
        .iter()
        .map(|(t, ids)| format!("{t} · {} 条", ids.len()))
        .collect();
    let in_total = in_lines.len();
    if in_lines.len() > 60 {
        in_lines.truncate(60);
        in_lines.push(format!("…还有 {} 个节点已在目标内（未列出）", in_total - 60));
    }

    // 两遍：一遍收节点 + 出边，一遍算入度（与 node_digest_at 同款，不重复实现排序口径）
    let mut ind: std::collections::HashMap<String, usize> = std::collections::HashMap::new();
    // S196：用户手动否决过的节点/条目不再当候选。raw 多带一列「还剩几条没被否决」——
    // 一条可用条目都没有的节点，建议了也加不进去（加了也是空节点），干脆不列。
    let excluded_nodes = goal.excluded_nodes.clone();
    let excluded_items = goal.excluded_items.clone();
    let mut raw: Vec<(String, usize, bool, usize)> = Vec::new();
    let rd = fs::read_dir(nodes_dir).map_err(|e| format!("读 nodes 目录: {e}"))?;
    for p in rd.filter_map(|e| e.ok().map(|e| e.path())) {
        if !is_node_path(&p) {
            continue;
        }
        let Ok(md) = fs::read_to_string(&p) else { continue };
        let Ok(n) = read_node(&md) else { continue };
        for e in &n.edges {
            *ind.entry(e.to.clone()).or_insert(0) += 1;
        }
        let earliest = n.built.iter().map(|b| b.at.as_str()).min().unwrap_or("");
        // S254：「可用条目」= 既没被用户否决、也还没被任何人判定过（未看过）。
        // AI 只补这些白纸条目——看过/用户操作过的会被去重掉。
        let usable = n
            .statements
            .iter()
            .map(|s| s.footnote_id.as_str())
            .chain(n.edges.iter().map(|e| e.note_id.as_str()))
            .filter(|id| !id.is_empty())
            .filter(|id| {
                !excluded_items
                    .get(&n.title)
                    .is_some_and(|v| v.iter().any(|x| x == id))
            })
            .filter(|id| goal.mark_of(&n.title, id).is_none())
            .count();
        raw.push((n.title, n.edges.len(), is_after(earliest, &created), usable));
    }
    let mut cand: Vec<(String, usize, bool)> = raw
        .into_iter()
        .filter(|(t, _, _, usable)| !in_titles.contains(t) && *usable > 0)
        .filter(|(t, _, _, _)| !excluded_nodes.iter().any(|x| x == t))
        .map(|(t, out, fresh, _)| {
            let deg = out + ind.get(&t).copied().unwrap_or(0);
            (t, deg, fresh)
        })
        .collect();
    // 新摄入的排前面，其次按连接数降序，最后按标题稳住顺序
    cand.sort_by(|a, b| {
        b.2.cmp(&a.2)
            .then_with(|| b.1.cmp(&a.1))
            .then_with(|| a.0.cmp(&b.0))
    });
    let candidate_total = cand.len();
    let mut lines: Vec<String> = cand
        .iter()
        .take(limit)
        .map(|(t, deg, fresh)| {
            format!(
                "{}{} · {}",
                if *fresh { "* " } else { "" },
                t,
                deg
            )
        })
        .collect();
    let truncated = candidate_total > limit;
    if truncated {
        lines.push(format!("…还有 {} 个节点未列出", candidate_total - limit));
    }
    Ok(MaintainDigest {
        goal_title,
        in_goal: in_lines.join("\n"),
        candidates: lines.join("\n"),
        candidate_total,
        truncated,
    })
}

/// 把 AI 建议的节点**增量**加进已有目标。只增不减：绝不碰用户已经标好的条目。
///
/// AI 可能编造标题、也可能建议一个已在目标里的节点；这两种都跳过并记账，
/// 而不是整批失败。找不到可标条目的节点同样跳过。一次写盘，中途不落半成品。
#[derive(Debug)]
pub struct ApplyReport {
    pub added: Vec<String>,
    pub skipped: Vec<(String, String)>,
    pub items_added: usize,
}

pub fn apply_additions_at(
    goals_path: &std::path::Path,
    nodes_dir: &std::path::Path,
    goal_id: &str,
    titles: &[String],
) -> Result<ApplyReport, String> {
    let mut gf = load_at(goals_path);
    {
        let goal = gf
            .find_mut(goal_id)
            .ok_or_else(|| "没有这个目标".to_string())?;
        if goal.items.is_empty() && !goal.legacy_nodes.is_empty() {
            return Err("这个目标还是旧的节点粒度，先跑一次迁移（goals_expand）".into());
        }
    }
    let mut added: Vec<String> = Vec::new();
    let mut skipped: Vec<(String, String)> = Vec::new();
    let mut items_added = 0usize;
    let mut seen = std::collections::BTreeSet::new();
    for raw in titles {
        let t = raw.trim();
        if t.is_empty() || !seen.insert(t.to_string()) {
            continue;
        }
        if gf
            .find_mut(goal_id)
            .expect("上面已确认 id 存在")
            .in_goal(t)
        {
            skipped.push((t.to_string(), "已经在目标里".into()));
            continue;
        }
        match item_ids_at(nodes_dir, t) {
            Ok(ids) if !ids.is_empty() => {
                // S196：用户手动移出过的条目不吃回来——「只增不减」管的是 AI 不覆盖用户的判断，
                // 而排除列表就是用户最明确的那次判断。
                let excl: Vec<String> = gf
                    .goals
                    .iter()
                    .find(|g| g.id == goal_id)
                    .map(|g| g.excluded_items_of(t).to_vec())
                    .unwrap_or_default();
                let kept: Vec<String> =
                    ids.iter().filter(|i| !excl.iter().any(|x| x == *i)).cloned().collect();
                if kept.is_empty() {
                    skipped.push((
                        t.to_string(),
                        format!("它的 {} 条条目都被你移出过，加进来也是空的", excl.len()),
                    ));
                    continue;
                }
                // 复用整节点展开（新建目标走的也是它），不发明第二套写盘逻辑。
                // S254：这里 by_user=false —— 是 AI 选中整节点补进来的，来源记 ai_in。
                set_node_items_by(&mut gf, goal_id, t, true, &kept, false)?;
                items_added += kept.len();
                added.push(t.to_string());
            }
            _ => skipped.push((t.to_string(), "库里没这个节点，或它没有可标条目".into())),
        }
    }
    if !added.is_empty() {
        save_at(goals_path, &gf)?;
    }
    Ok(ApplyReport { added, skipped, items_added })
}

/// S254：AI 看完某节点的条目清单后落**判定留痕**（不增删 items、不写 log）。
///
/// 规则：
/// - `add` 里的记 `ai_in`（AI 决定加入）；
/// - `drop` 里的记 `ai_out`（AI 决定移出）；
/// - 其余**未判定**的默认条目也按当前是否在目标记 `ai_in` / `ai_out`——
///   AI 已经看完整张清单，没挑中就是「看过并判定不要」，下次不再重复判；
/// - 已有记录的（AI 判过 / 用户定过）不碰；用户态永不被覆盖（`apply_mark_judgment` 保证）。
///
/// 返回实际改了状态的条目数。给 `goal.items.add/drop` 提案执行收尾用。
pub fn record_ai_review_at(
    goals_path: &std::path::Path,
    nodes_dir: &std::path::Path,
    goal_id: &str,
    node_title: &str,
    add: &[String],
    drop: &[String],
) -> Result<usize, String> {
    let all = item_ids_at(nodes_dir, node_title)?;
    let mut gf = load_at(goals_path);
    let goal = gf
        .find_mut(goal_id)
        .ok_or_else(|| format!("目标 {goal_id} 不存在"))?;
    if goal.items.is_empty() && !goal.legacy_nodes.is_empty() {
        return Err("这个目标还是旧的节点粒度，先跑一次迁移（goals_expand）".into());
    }
    let mut changed = 0usize;
    for id in &all {
        let decision: Option<bool> = if add.iter().any(|x| x == id) {
            Some(true)
        } else if drop.iter().any(|x| x == id) {
            Some(false)
        } else if goal.mark_of(node_title, id).is_none() {
            // 看完整张清单没挑中：按当前位置记一个 AI 判定（在目标里 = 判应留，不在 = 判不要）
            Some(goal.has_item(node_title, id))
        } else {
            None
        };
        let Some(in_goal) = decision else { continue };
        let before = goal.mark_of(node_title, id).map(str::to_string);
        goal.apply_mark_judgment(node_title, id, in_goal, false);
        if goal.mark_of(node_title, id) != before.as_deref() {
            changed += 1;
        }
    }
    if changed > 0 {
        save_at(goals_path, &gf)?;
    }
    Ok(changed)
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
    fn 条目二分_读写往返() {
        let p = tmp("items-roundtrip");
        let mut gf = GoalsFile::default();
        gf.goals.push(Goal {
            id: "g1".into(),
            title: "搞懂编码".into(),
            created: "2026-11-06T13:00".into(),
            note: None,
            items: BTreeMap::new(),
            legacy_nodes: Vec::new(),
            excluded_nodes: Vec::new(),
            excluded_items: BTreeMap::new(),
            marks: Default::default(),
            log: Vec::new(),
        });
        set_item(&mut gf, "g1", "编码", "编码-s1", true).unwrap();
        set_item(&mut gf, "g1", "编码", "编码-s2", true).unwrap();
        set_item(&mut gf, "g1", "编码", "编码-s3", true).unwrap();
        // 重复加不该出现两条
        set_item(&mut gf, "g1", "编码", "编码-s1", true).unwrap();
        set_item(&mut gf, "g1", "编码", "编码-s3", false).unwrap();
        save_at(&p, &gf).unwrap();

        let back = load_at(&p);
        let g = &back.goals[0];
        assert_eq!(g.items["编码"], vec!["编码-s1", "编码-s2"], "s3 移出、s1 不重复");
        assert!(g.has_item("编码", "编码-s2"));
        assert!(!g.has_item("编码", "编码-s3"));
        assert_eq!(g.item_count("编码"), 2);
        assert_eq!(g.item_total(), 2);
        assert!(g.in_goal("编码"));
        assert!(g.legacy_nodes.is_empty(), "写条目之后不该再有节点档");
        // 落盘是一个数组，不是数字表
        let raw = fs::read_to_string(&p).unwrap();
        assert!(raw.contains(r#""items":{"编码":["编码-s1","编码-s2"]}"#), "实际：{raw}");
    }

    #[test]
    fn 条目被清空时节点也跟着消失() {
        let p = tmp("items-empty");
        let mut gf = GoalsFile::default();
        gf.goals.push(Goal {
            id: "g1".into(), title: "t".into(), created: "".into(), note: None,
            items: BTreeMap::new(), legacy_nodes: Vec::new(),
            excluded_nodes: Vec::new(), excluded_items: BTreeMap::new(), log: Vec::new(),
            marks: Default::default(),
});
        set_item(&mut gf, "g1", "编码", "编码-s1", true).unwrap();
        assert!(gf.goals[0].in_goal("编码"));
        set_item(&mut gf, "g1", "编码", "编码-s1", false).unwrap();
        assert!(gf.goals[0].items.is_empty(), "最后一条移出后节点不该留空壳");
        assert!(!gf.goals[0].in_goal("编码"));
        let _ = p;
    }

    #[test]
    fn 旧的数字档位文件也能读_了解不算在() {
        // S75 中途版：items 里是 {"id":3} 这种数字表。>=2 算在，1 算不在。
        let p = tmp("numpad");
        fs::write(
            &p,
            r#"{"goals":[{"id":"g1","title":"旧","created":"","note":null,"items":{"编码":{"编码-s1":3,"编码-s2":2,"编码-s3":1}},"log":[]}],"active":null}"#,
        )
        .unwrap();
        let g = load_at(&p).goals.remove(0);
        assert_eq!(g.items["编码"], vec!["编码-s1", "编码-s2"], "了解(1)不进二分");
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
        assert_eq!(g.items["编码"].len(), 3, "0 条陈述 + 关系说明全部进来了");
        assert!(g.in_goal("编码"));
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
        assert!(g.in_goal("编码"));
        assert_eq!(g.items["编码"].len(), 1);
    }

    /* ────────────────── S84：目标改名 ────────────────── */

    fn seed_goals(p: &std::path::Path) -> GoalsFile {
        let mut gf = GoalsFile::default();
        for (i, t) in ["本月目标", "另一个目标"].iter().enumerate() {
            let mut items = BTreeMap::new();
            if i == 0 {
                items.insert("编码".to_string(), vec!["编码-s1".to_string()]);
            }
            gf.goals.push(Goal {
                id: format!("g{i}"),
                title: (*t).to_string(),
                created: "2026-11-06T00:00".into(),
                note: None,
                items,
                legacy_nodes: Vec::new(),
            excluded_nodes: Vec::new(),
            excluded_items: BTreeMap::new(),
            marks: Default::default(),
                log: vec![stamp_log("种子")],
            });
        }
        gf.active = Some("g0".into());
        save_at(p, &gf).unwrap();
        gf
    }

    #[test]
    fn 改名只动标题_id_激活项_条目全不动() {
        let p = tmp("rename-basic");
        let before = seed_goals(&p);
        let (old, new) = rename_goal_at(&p, "g0", "  搞懂渲染管线  ").unwrap();
        assert_eq!(old, "本月目标");
        assert_eq!(new, "搞懂渲染管线", "前后空格要 trim 掉");

        let back = load_at(&p);
        assert_eq!(back.goals.len(), 2);
        assert_eq!(back.goals[0].id, "g0");
        assert_eq!(back.goals[0].title, "搞懂渲染管线");
        assert_eq!(back.active.as_deref(), Some("g0"), "active 按 id 引用，不该被改名牵动");
        assert_eq!(back.goals[0].items, before.goals[0].items, "条目集合一个字都不该动");
        assert_eq!(back.goals[1].title, "另一个目标", "别的目标不受影响");
        assert!(back.goals[0].log.last().unwrap().what.contains("改名"));
        assert!(!back.goals.iter().any(|g| g.title == "本月目标"));
    }

    #[test]
    fn 改名被拒时文件逐字节不变() {
        let p = tmp("rename-reject");
        seed_goals(&p);
        let before = fs::read(&p).unwrap();

        assert!(rename_goal_at(&p, "g0", "  ").is_err(), "空名");
        assert!(rename_goal_at(&p, "g0", "另一个目标").is_err(), "撞别人的名字");
        assert!(rename_goal_at(&p, "g999", "随便").is_err(), "id 不存在");
        assert_eq!(fs::read(&p).unwrap(), before, "被拒的三种情况都不能落盘");
    }

    #[test]
    fn 改成同名是无操作_不写盘不记日志() {
        let p = tmp("rename-noop");
        seed_goals(&p);
        let before = fs::read(&p).unwrap();
        let (old, new) = rename_goal_at(&p, "g0", "本月目标").unwrap();
        assert_eq!(old, new);
        assert_eq!(fs::read(&p).unwrap(), before, "无操作不该重写文件");
        assert_eq!(load_at(&p).goals[0].log.len(), 1, "不该多一条假改动");
    }

    #[test]
    fn 连续改名后读回仍是最后一次的名字() {
        let p = tmp("rename-twice");
        seed_goals(&p);
        rename_goal_at(&p, "g0", "中间名").unwrap();
        rename_goal_at(&p, "g0", "最终名").unwrap();
        let g = &load_at(&p).goals[0];
        assert_eq!(g.title, "最终名");
        assert_eq!(g.id, "g0");
        assert_eq!(g.log.iter().filter(|l| l.what.contains("改名")).count(), 2);
        // 中间名让出来之后可以再用（唯一性只针对现存目标）
        assert!(rename_goal_at(&p, "g1", "中间名").is_ok());
    }

    /* ────────────────── S239：切换当前目标 ────────────────── */

    #[test]
    fn 切当前目标写进active_再读回就是它() {
        let p = tmp("active-switch");
        let before = seed_goals(&p); // 种子里 active = g0
        let id = set_active_at(&p, "g1").unwrap();
        assert_eq!(id.as_deref(), Some("g1"));
        let back = load_at(&p);
        assert_eq!(back.active.as_deref(), Some("g1"), "Agent 读的是 active，必须真写盘");
        assert!(back.goals[1].log.last().unwrap().what.contains("当前目标"));
        assert_eq!(back.goals[0].items, before.goals[0].items, "切目标不能动条目");
        assert_eq!(back.goals[1].items, before.goals[1].items);
    }

    #[test]
    fn 切成已经是当前的那个是无操作_不写盘() {
        let p = tmp("active-noop");
        seed_goals(&p);
        let before = fs::read(&p).unwrap();
        assert_eq!(set_active_at(&p, "g0").unwrap().as_deref(), Some("g0"));
        assert_eq!(fs::read(&p).unwrap(), before, "同一个 id 不该重写文件");
        assert_eq!(load_at(&p).goals[0].log.len(), 1, "也不该多一条假 log");
    }

    #[test]
    fn 空串表示回到全部_active清空() {
        let p = tmp("active-clear");
        seed_goals(&p);
        assert_eq!(set_active_at(&p, "  ").unwrap(), None);
        assert_eq!(load_at(&p).active, None);
        assert_eq!(load_at(&p).goals[0].log.len(), 1, "「全部」没有归属目标，不写 log");
    }

    #[test]
    fn 切到不存在的目标被拒_文件逐字节不变() {
        let p = tmp("active-reject");
        seed_goals(&p);
        let before = fs::read(&p).unwrap();
        assert!(set_active_at(&p, "g999").is_err());
        assert_eq!(fs::read(&p).unwrap(), before);
    }

    /* ────────────────── S85：已有目标的 AI 维护 ────────────────── */

    fn seed_maintain(name: &str) -> (std::path::PathBuf, std::path::PathBuf) {
        let p = tmp(name);
        let root = p.parent().unwrap().to_path_buf();
        write_node(&root, "编码", &["编码是注意加上用旧知识理解新东西。"], "");
        write_node(&root, "新概念甲", &["甲是后来摄入的知识。"], "");
        write_node(&root, "新概念乙", &["乙也是后来摄入的知识。"], "");
        seed_goals(&p); // g0 的 items 里已有「编码」
        (p, root.join("nodes"))
    }

    #[test]
    fn 维护上下文分两段_已在目标内的不进候选() {
        let (p, nodes) = seed_maintain("maintain-digest");
        let d = maintain_digest_at(&p, &nodes, "g0", 100).unwrap();
        assert_eq!(d.goal_title, "本月目标");
        assert!(d.in_goal.contains("编码"), "已覆盖的要列出来，AI 才知道别重复建议");
        assert!(d.candidates.contains("新概念甲"));
        assert!(d.candidates.contains("新概念乙"));
        assert!(!d.candidates.contains("编码"), "不能把已有节点当候选");
        assert_eq!(d.candidate_total, 2);
        assert!(!d.truncated);
    }

    #[test]
    fn 候选被截断时要明说_不假装看全了() {
        let (p, nodes) = seed_maintain("maintain-trunc");
        let d = maintain_digest_at(&p, &nodes, "g0", 1).unwrap();
        assert!(d.truncated);
        assert_eq!(d.candidate_total, 2);
        assert!(d.candidates.contains("未列出"));
    }

    #[test]
    fn 增量应用_只增不减_脏标题跳过并记账() {
        let (p, nodes) = seed_maintain("maintain-apply");
        let before = load_at(&p);
        let r = apply_additions_at(
            &p,
            &nodes,
            "g0",
            &["新概念甲".into(), "编造的节点".into(), "编码".into()],
        )
        .unwrap();
        assert_eq!(r.added, vec!["新概念甲"]);
        assert!(r.items_added > 0);
        assert!(r.skipped.iter().any(|(t, why)| t == "编造的节点" && why.contains("没这个节点")));
        assert!(r.skipped.iter().any(|(t, why)| t == "编码" && why.contains("已经在目标里")));

        let back = load_at(&p);
        assert_eq!(back.goals[0].items["编码"], before.goals[0].items["编码"], "已有标注一条都不许动");
        assert!(back.goals[0].items.contains_key("新概念甲"));
        assert_eq!(back.active.as_deref(), Some("g0"));
        assert_eq!(back.goals[0].id, "g0");
    }

    #[test]
    fn 增量应用是幂等的_再跑一次不写盘() {
        let (p, nodes) = seed_maintain("maintain-idem");
        apply_additions_at(&p, &nodes, "g0", &["新概念甲".into()]).unwrap();
        let before = fs::read(&p).unwrap();
        let r = apply_additions_at(&p, &nodes, "g0", &["新概念甲".into()]).unwrap();
        assert!(r.added.is_empty());
        assert!(r.skipped.iter().any(|(_, why)| why.contains("已经在目标里")));
        assert_eq!(fs::read(&p).unwrap(), before, "没有新增就不该重写文件");
    }

    #[test]
    fn 空建议不写盘_旧格式目标被拒() {
        let (p, nodes) = seed_maintain("maintain-empty");
        let before = fs::read(&p).unwrap();
        let r = apply_additions_at(&p, &nodes, "g0", &[]).unwrap();
        assert!(r.added.is_empty());
        assert_eq!(fs::read(&p).unwrap(), before);

        // 手工造一个还是节点档（legacy）的目标
        let mut gf = GoalsFile::default();
        gf.goals.push(Goal {
            id: "old".into(),
            title: "旧目标".into(),
            created: "2026-11-06T00:00".into(),
            note: None,
            items: BTreeMap::new(),
            legacy_nodes: vec![("编码".into(), 2)],
            excluded_nodes: Vec::new(), excluded_items: BTreeMap::new(),
            log: Vec::new(),
            marks: Default::default(),
});
        save_at(&p, &gf).unwrap();
        assert!(apply_additions_at(&p, &nodes, "old", &["新概念甲".into()])
            .unwrap_err()
            .contains("先跑一次迁移"));
    }
}

#[cfg(test)]
mod goal_exclude_tests {
    use super::*;

    fn tmp(name: &str) -> std::path::PathBuf {
        let p = std::env::temp_dir().join(format!("condense-goalex-{name}"));
        let _ = fs::remove_dir_all(&p);
        fs::create_dir_all(&p).unwrap();
        p.join("goals.json")
    }

    fn node(dir: &std::path::Path, title: &str, stmts: &[&str]) {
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
            r#"{{"nodes":[{{"title":"{title}","statements":[{}]}}],"edges":[]}}"#,
            st.join(",")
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

    /// 一个目标 + 两个节点：甲（3 条陈述，都在目标里）、乙（1 条，候选）
    fn seed(name: &str) -> (std::path::PathBuf, std::path::PathBuf) {
        let p = tmp(name);
        let root = p.parent().unwrap().to_path_buf();
        node(&root, "甲", &["甲一", "甲二", "甲三"]);
        node(&root, "乙", &["乙一"]);
        let mut gf = GoalsFile::default();
        gf.goals.push(Goal {
            id: "g1".into(),
            title: "目标".into(),
            created: "2026-11-01T10:00".into(),
            note: None,
            items: BTreeMap::new(),
            legacy_nodes: Vec::new(),
            excluded_nodes: Vec::new(),
            excluded_items: BTreeMap::new(),
            marks: Default::default(),
            log: Vec::new(),
        });
        let ids = item_ids_at(&root.join("nodes"), "甲").unwrap();
        set_node_items(&mut gf, "g1", "甲", true, &ids).unwrap();
        save_at(&p, &gf).unwrap();
        (p, root.join("nodes"))
    }

    #[test]
    fn 用户移出整节点后不再当候选_加回来又出现() {
        let (p, nodes) = seed("node");
        let mut gf = load_at(&p);
        set_weight_by(&mut gf, "g1", "乙", 0, true).unwrap();
        save_at(&p, &gf).unwrap();
        assert_eq!(load_at(&p).goals[0].excluded_nodes, vec!["乙"]);

        let d = maintain_digest_at(&p, &nodes, "g1", 100).unwrap();
        assert!(!d.candidates.contains("乙"), "用户否决过的节点不许再当候选：{}", d.candidates);
        assert_eq!(d.candidate_total, 0);

        // 改主意加回来 → 排除撤销，候选恢复
        let mut gf = load_at(&p);
        set_weight_by(&mut gf, "g1", "乙", 2, true).unwrap();
        save_at(&p, &gf).unwrap();
        assert!(load_at(&p).goals[0].excluded_nodes.is_empty(), "加回来必须撤销否决");
        let d = maintain_digest_at(&p, &nodes, "g1", 100).unwrap();
        assert!(d.candidates.contains("乙"), "撤销之后要恢复候选：{}", d.candidates);
    }

    #[test]
    fn 条目全被用户移出后节点不列候选_也不被_ai_加回() {
        let (p, nodes) = seed("items");
        let ids = item_ids_at(&nodes, "乙").unwrap();
        let mut gf = load_at(&p);
        // 用户把乙的唯一一条移出（节点被整节点移出）
        set_weight_by(&mut gf, "g1", "乙", 0, true).unwrap();
        save_at(&p, &gf).unwrap();

        // 就算排除列表允许它回来，条目级否决也不许被 AI 吃掉
        let mut gf = load_at(&p);
        for i in &ids {
            set_item_by(&mut gf, "g1", "乙", i, true, true).unwrap();
            set_item_by(&mut gf, "g1", "乙", i, false, true).unwrap();
        }
        gf.goals[0].excluded_nodes.clear(); // 模拟只否决了条目、没否决节点
        save_at(&p, &gf).unwrap();

        let d = maintain_digest_at(&p, &nodes, "g1", 100).unwrap();
        assert!(!d.candidates.contains("乙"), "一条可用条目都没有的节点不该当候选");

        let r = apply_additions_at(&p, &nodes, "g1", &["乙".into()]).unwrap();
        assert!(r.added.is_empty(), "不该把用户剔干净的节点加进来");
        assert!(r.skipped.iter().any(|(t, why)| t == "乙" && why.contains("移出过")), "{:?}", r.skipped);
    }

    #[test]
    fn ai_剔除不进排除列表() {
        let (p, nodes) = seed("byai");
        // AI 只处理未看过的条目（S254）：对已经被用户加进目标的 甲 不越权，
        // 这里用未看过的 乙 来验证「AI 剔除只记 ai_out，不进排除列表」。
        let yi = item_ids_at(&nodes, "乙").unwrap();
        let mut gf = load_at(&p);
        set_item_by(&mut gf, "g1", "乙", &yi[0], false, false).unwrap();
        save_at(&p, &gf).unwrap();
        let g = &load_at(&p).goals[0];
        assert!(g.excluded_items.is_empty(), "AI 的判断不许变成用户的否决");
        assert!(!g.has_item("乙", &yi[0]), "条目本身还是移出了");
        assert_eq!(g.mark_of("乙", &yi[0]), Some(MARK_AI_OUT), "AI 的判定要留痕（ai_out）");

        // 用户手动移出才记账
        let ids = item_ids_at(&nodes, "甲").unwrap();
        let mut gf = load_at(&p);
        set_item_by(&mut gf, "g1", "甲", &ids[1], false, true).unwrap();
        save_at(&p, &gf).unwrap();
        let g = &load_at(&p).goals[0];
        assert_eq!(g.excluded_items["甲"], vec![ids[1].clone()]);
        assert_eq!(g.mark_of("甲", &ids[1]), Some(MARK_USER_OUT), "用户手动移出 → user_out");
    }

    #[test]
    fn 排除列表能落盘读回_且不缺省写空字段() {
        let (p, nodes) = seed("roundtrip");
        let raw0 = fs::read_to_string(&p).unwrap();
        assert!(!raw0.contains("excluded"), "没排除过就不该凭空多出字段：{raw0}");

        let mut gf = load_at(&p);
        set_weight_by(&mut gf, "g1", "乙", 0, true).unwrap();
        save_at(&p, &gf).unwrap();
        let raw = fs::read_to_string(&p).unwrap();
        assert!(raw.contains(r#""excluded":{"nodes":["乙"],"items":{}}"#), "实际：{raw}");

        let back = load_at(&p);
        assert_eq!(back.goals[0].excluded_nodes, vec!["乙"]);
        let _ = nodes;
    }
}

#[cfg(test)]
mod goal_legacy_mix_tests {
    use super::*;

    fn node(dir: &std::path::Path, title: &str) {
        use crate::extract::{process_content, NodeStore};
        use crate::node_file::{title_to_filename, write_node as wn};
        let nodes_dir = dir.join("nodes");
        fs::create_dir_all(&nodes_dir).unwrap();
        let json = format!(
            r#"{{"nodes":[{{"title":"{title}","statements":[{{"content":"{title}一","kind":"ai_written","citations":[{{"file":"m.md","line":1,"quote":"{title}一"}}]}}]}}],"edges":[]}}"#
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

    /// 目标已经有条目时，「+ 目标」这种只带节点名的加入**必须能落盘**
    ///
    /// 真机复现过：点完「+ 目标」，log 记了「加进目标（待展开成条目）」，
    /// 但下一次写盘它就从 goals.json 里消失了——因为写侧只在 items 为空时才写 legacy。
    #[test]
    fn 已有条目时节点级加入不被写盘丢掉_重启能展开() {
        let dir = std::env::temp_dir().join("condense-legacymix");
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        let p = dir.join("goals.json");
        node(&dir, "甲");
        node(&dir, "乙");
        let nodes_dir = dir.join("nodes");

        let mut gf = GoalsFile::default();
        gf.goals.push(Goal {
            id: "g1".into(),
            title: "目标".into(),
            created: "2026-11-01T10:00".into(),
            note: None,
            items: BTreeMap::new(),
            legacy_nodes: Vec::new(),
            excluded_nodes: Vec::new(),
            excluded_items: BTreeMap::new(),
            marks: Default::default(),
            log: Vec::new(),
        });
        let ids = item_ids_at(&nodes_dir, "甲").unwrap();
        set_node_items(&mut gf, "g1", "甲", true, &ids).unwrap();
        save_at(&p, &gf).unwrap();

        // 节点级加入（没有条目 id）→ 进 legacy
        let mut gf = load_at(&p);
        set_weight(&mut gf, "g1", "乙", 2).unwrap();
        save_at(&p, &gf).unwrap();

        let raw = fs::read_to_string(&p).unwrap();
        assert!(raw.contains(r#""nodes":{"乙":2}"#), "节点级加入没落盘：{raw}");
        assert!(raw.contains(r#""items":{"甲""#), "原有条目被写丢了：{raw}");

        let back = load_at(&p);
        assert!(back.goals[0].items.contains_key("甲"));
        assert_eq!(back.goals[0].legacy_nodes, vec![("乙".to_string(), 2)]);

        // 启动时的展开把待展开的乙补成条目，甲原样不动
        assert!(expand_legacy_at(&p, &nodes_dir).unwrap().is_some());
        let after = load_at(&p);
        assert!(after.goals[0].items.contains_key("乙"), "展开后应进 items");
        assert!(after.goals[0].items.contains_key("甲"), "展开不该动已有条目");
        assert!(after.goals[0].legacy_nodes.is_empty(), "展开完 legacy 应清空");
    }
}

/// S254：条目归属来源状态（marks）——AI 判定 / 用户裁决的记账与优先级。
mod goal_mark_tests {
    use super::*;

    fn tmp(name: &str) -> std::path::PathBuf {
        let p = std::env::temp_dir().join(format!("condense-goalmark-{name}"));
        let _ = fs::remove_dir_all(&p);
        fs::create_dir_all(&p).unwrap();
        p.join("goals.json")
    }

    fn node(dir: &std::path::Path, title: &str, stmts: &[&str]) {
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
            r#"{{"nodes":[{{"title":"{title}","statements":[{}]}}],"edges":[]}}"#,
            st.join(",")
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

    fn seed(name: &str) -> (std::path::PathBuf, std::path::PathBuf, Vec<String>) {
        let p = tmp(name);
        let root = p.parent().unwrap().to_path_buf();
        node(&root, "甲", &["甲一", "甲二"]);
        node(&root, "乙", &["乙一"]);
        let mut gf = GoalsFile::default();
        gf.goals.push(Goal {
            id: "g1".into(),
            title: "目标".into(),
            created: "2026-12-01T10:00".into(),
            note: None,
            items: BTreeMap::new(),
            legacy_nodes: Vec::new(),
            excluded_nodes: Vec::new(),
            excluded_items: BTreeMap::new(),
            marks: BTreeMap::new(),
            log: Vec::new(),
        });
        save_at(&p, &gf).unwrap();
        let ids = item_ids_at(&root.join("nodes"), "甲").unwrap();
        (p, root.join("nodes"), ids)
    }

    #[test]
    fn 缺省未看过_白纸不写_marks_字段() {
        let (p, nodes, _) = seed("default");
        let raw = fs::read_to_string(&p).unwrap();
        assert!(!raw.contains("\"marks\""), "没有记录不该凭空多出 marks 字段：{raw}");
        assert!(apply_additions_at(&p, &nodes, "g1", &["乙".into()]).is_ok());
        let g = &load_at(&p).goals[0];
        let yids = item_ids_at(&nodes, "乙").unwrap();
        assert_eq!(g.mark_of("乙", &yids[0]), Some(MARK_AI_IN), "AI 补齐整节点 → ai_in");
    }

    #[test]
    fn 状态往返读写_并只认已知取值() {
        let (p, _nodes, _) = seed("roundtrip");
        let mut gf = load_at(&p);
        {
            let g = gf.find_mut("g1").unwrap();
            g.set_mark("甲", "a-1", MARK_AI_IN);
            g.set_mark("甲", "a-2", MARK_USER_OUT);
            g.set_mark("甲", "a-3", MARK_AI_OUT_USER_IN);
            g.set_mark("乙", "b-1", MARK_AI_OUT);
        }
        save_at(&p, &gf).unwrap();
        let raw = fs::read_to_string(&p).unwrap();
        assert!(raw.contains(r#""marks":{"#), "marks 段该落盘：{raw}");
        assert!(raw.contains(r#""a-1":"ai_in""#));
        assert!(raw.contains(r#""a-2":"user_out""#));
        assert!(raw.contains(r#""a-3":"ai_out_user_in""#));
        let back = load_at(&p);
        let g = &back.goals[0];
        assert_eq!(g.mark_of("甲", "a-1"), Some(MARK_AI_IN));
        assert_eq!(g.mark_of("甲", "a-2"), Some(MARK_USER_OUT));
        assert_eq!(g.mark_of("甲", "a-3"), Some(MARK_AI_OUT_USER_IN));
        assert_eq!(g.mark_of("乙", "b-1"), Some(MARK_AI_OUT));
        assert_eq!(g.mark_of("乙", "没看过"), None);

        // 手改成不认识的值 → 当没记录（不崩、不猜）
        let bad = raw.replace("\"ai_in\"", "\"wat\"");
        let parsed = GoalsFile::parse(&bad).unwrap();
        assert_eq!(parsed.goals[0].mark_of("甲", "a-1"), None);
    }

    #[test]
    fn AI_不覆盖用户裁决_用户加回被AI排除的记覆盖态() {
        let (p, _nodes, ids) = seed("prio");
        let mut gf = load_at(&p);
        let g = gf.find_mut("g1").unwrap();
        let id0 = &ids[0];
        let id1 = &ids[1];

        // AI 先判定加入、又判定排除某条
        set_item_by(&mut gf, "g1", "甲", id0, true, false).unwrap();
        assert_eq!(gf.goals[0].mark_of("甲", id0), Some(MARK_AI_IN));
        set_item_by(&mut gf, "g1", "甲", id0, false, false).unwrap();
        assert_eq!(gf.goals[0].mark_of("甲", id0), Some(MARK_AI_OUT));
        assert!(!gf.goals[0].has_item("甲", id0));

        // 用户亲手加回 → 记 ai_out_user_in
        set_item_by(&mut gf, "g1", "甲", id0, true, true).unwrap();
        assert_eq!(gf.goals[0].mark_of("甲", id0), Some(MARK_AI_OUT_USER_IN));
        assert!(gf.goals[0].has_item("甲", id0));

        // 之后 AI 再怎么判都不许改用户态（用户优先）
        set_item_by(&mut gf, "g1", "甲", id0, false, false).unwrap();
        set_item_by(&mut gf, "g1", "甲", id0, true, false).unwrap();
        assert_eq!(
            gf.goals[0].mark_of("甲", id0),
            Some(MARK_AI_OUT_USER_IN),
            "AI 不得覆盖用户裁决"
        );

        // 用户手动移出 → user_out
        set_item_by(&mut gf, "g1", "甲", id0, false, true).unwrap();
        assert_eq!(gf.goals[0].mark_of("甲", id0), Some(MARK_USER_OUT));
        // AI 再想加回：状态不动、items 里也不该出现（AI 不覆盖用户裁决）
        set_item_by(&mut gf, "g1", "甲", id0, true, false).unwrap();
        assert_eq!(gf.goals[0].mark_of("甲", id0), Some(MARK_USER_OUT));
        assert!(!gf.goals[0].has_item("甲", id0), "AI 不能把用户移出的条目再加回来");

        // 另一条：用户直接加入（AI 没判过）→ user_in
        set_item_by(&mut gf, "g1", "甲", id1, true, true).unwrap();
        assert_eq!(gf.goals[0].mark_of("甲", id1), Some(MARK_USER_IN));
        // AI 想撤掉用户手动加的 → 不做（用户优先）
        set_item_by(&mut gf, "g1", "甲", id1, false, false).unwrap();
        assert_eq!(gf.goals[0].mark_of("甲", id1), Some(MARK_USER_IN));
        assert!(gf.goals[0].has_item("甲", id1), "AI 不能撤掉用户手动加入的条目");
        let _ = p;
    }

    #[test]
    fn 整节点迭代也记来源_全判过的节点不再进候选() {
        let (p, nodes, ids) = seed("node-mark");
        // 甲整节点由用户加进来 → 每条 user_in
        let mut gf = load_at(&p);
        set_node_items(&mut gf, "g1", "甲", true, &ids).unwrap();
        for id in &ids {
            assert_eq!(gf.goals[0].mark_of("甲", id), Some(MARK_USER_IN));
        }
        save_at(&p, &gf).unwrap();

        // 乙（单条）被 AI 补齐 → ai_in；此时两个节点都不该出现在候选池
        apply_additions_at(&p, &nodes, "g1", &["乙".into()]).unwrap();
        let d = maintain_digest_at(&p, &nodes, "g1", 100).unwrap();
        assert_eq!(d.candidate_total, 0, "已判过的节点不该再当候选：{}", d.candidates);
        assert!(d.candidates.is_empty());

        // 加一个新节点丙（未判过）→ 仍能当候选
        let root = p.parent().unwrap();
        node(root, "丙", &["丙一"]);
        let d2 = maintain_digest_at(&p, &nodes, "g1", 100).unwrap();
        assert!(d2.candidates.contains("丙"), "没看过的节点应照常候选：{}", d2.candidates);

        // 整节点移出（用户）→ 每条 user_out，从 items 消失
        let mut gf = load_at(&p);
        set_node_items(&mut gf, "g1", "甲", false, &ids).unwrap();
        assert!(gf.goals[0].items.get("甲").is_none());
        for id in &ids {
            assert_eq!(gf.goals[0].mark_of("甲", id), Some(MARK_USER_OUT));
        }
    }

    #[test]
    fn 待展开节点算在目标内() {
        let (_p, _nodes, _) = seed("legacy-ingoal");
        let mut g = Goal {
            id: "g".into(),
            title: "t".into(),
            created: "2026-12-01".into(),
            note: None,
            items: BTreeMap::new(),
            legacy_nodes: vec![("节点甲".into(), 2), ("旧档".into(), 1)],
            excluded_nodes: Vec::new(),
            excluded_items: BTreeMap::new(),
            marks: BTreeMap::new(),
            log: Vec::new(),
        };
        assert!(g.in_goal("节点甲"), "待展开节点（待展开档位 >=2）在目标内");
        assert!(!g.in_goal("旧档"), "档位 1 旧义是「了解」= 不在");
        g.items.insert("节点乙".into(), vec!["i1".into()]);
        assert!(g.in_goal("节点乙"));
        assert!(!g.in_goal("不存在"));
    }

    #[test]
    fn 展开待展开节点时记成用户加入() {
        let (p, nodes, _) = seed("legacy-expand-mark");
        let mut gf = load_at(&p);
        set_weight(&mut gf, "g1", "乙", 2).unwrap(); // 节点级加入 → legacy
        save_at(&p, &gf).unwrap();
        assert!(expand_legacy_at(&p, &nodes).unwrap().is_some());
        let back = load_at(&p);
        let g = &back.goals[0];
        let yids = item_ids_at(&nodes, "乙").unwrap();
        assert_eq!(g.mark_of("乙", &yids[0]), Some(MARK_USER_IN), "界面整节点加入是用户动作");
    }

    #[test]
    fn AI_整清单复看_挑中的记判定_其余默认也记_不覆盖用户且不写日志() {
        let (p, nodes, ids) = seed("ai-review");
        let log_before = load_at(&p).goals[0].log.len();
        // 用户先手动加入 id[0] → user_in
        let mut gf = load_at(&p);
        set_item_by(&mut gf, "g1", "甲", &ids[0], true, true).unwrap();
        save_at(&p, &gf).unwrap();
        // AI 复看整张清单：明确挑中 id[1]（记 ai_in）
        let changed = record_ai_review_at(
            &p, &nodes, "g1", "甲", &[ids[1].clone()], &[],
        ).unwrap();
        assert_eq!(changed, 1, "只有 id[1] 从白纸变成 ai_in；用户态不该被改");
        let g = &load_at(&p).goals[0];
        assert_eq!(g.mark_of("甲", &ids[0]), Some(MARK_USER_IN), "用户态永不被 AI 覆盖");
        assert_eq!(g.mark_of("甲", &ids[1]), Some(MARK_AI_IN));
        assert_eq!(g.log.len(), log_before + 1, "review 不另写 log（用户那次写盘之外）");

        // 乙整节点都没看过：review 时不挑任何条 → 全部记 ai_out（看过并判定不要）
        record_ai_review_at(&p, &nodes, "g1", "乙", &[], &[]).unwrap();
        let g = &load_at(&p).goals[0];
        let yids = item_ids_at(&nodes, "乙").unwrap();
        assert_eq!(g.mark_of("乙", &yids[0]), Some(MARK_AI_OUT), "看完整张清单没挑中 = ai_out");
        assert!(!g.has_item("乙", &yids[0]), "留痕不改成员");

        // 再跑一次幂等：全都有记录，不该改任何东西
        let changed2 = record_ai_review_at(&p, &nodes, "g1", "乙", &[], &[]).unwrap();
        assert_eq!(changed2, 0);
        let _ = p;
    }
}
