/**
 * 三方合并：基线 + 我这边 + 对方（同步工具造的冲突副本）。
 *
 * 与 Android 端 `ThreeWayMerge.kt` **同口径**——两边合出来的内容必须一致，
 * 否则「手机上合完传回电脑，电脑又觉得是改动」会再产一轮冲突副本。
 *
 * 为什么能做得比文本合并好：节点是**结构化**的。`status`、每条陈述的复习排期
 * （`srs_stmt.<id>`）、每条边各自独立，所以「手机认可了节点 + 电脑复习了其中一条」
 * 根本不是冲突，两个字段各归各的。文件级比对会把这类全判成冲突，条目级只剩
 * 「两边动了同一条陈述」这一种真冲突。
 *
 * 判断规则对每个字段都是同一套：
 *
 * | 我方 | 对方 | 结果 |
 * |---|---|---|
 * | 没动 | 没动 | 保留 |
 * | 改了 | 没动 | 用我的 |
 * | 没动 | 改了 | 用对方的 |
 * | 都改了且相同 | | 保留（不算冲突） |
 * | 都改了且不同 | | **冲突**，摆出来 |
 */
use crate::node_file::{CondenseNode, Edge, Footnote, Statement, Srs};
use std::collections::{BTreeMap, BTreeSet};

/// 人需要裁决的一处冲突。
#[derive(Debug, Clone, PartialEq)]
pub enum Conflict {
    /// 标量字段（标题这种）两边都改了且不同
    Scalar { field: String, base: String, mine: String, theirs: String },
    /// 条目级（一条陈述 / 一条边 / 一张卡的排期）。None 表示那一侧把它删了
    Item { field: String, key: String, mine: Option<String>, theirs: Option<String> },
}

impl Conflict {
    /// 稳定标识（`scalar:标题` / `item:陈述:s1`）。**不能用下标**：
    /// 列表顺序会随合并过程变，用下标记选择会错位到别的行上。
    pub fn id(&self) -> String {
        match self {
            Conflict::Scalar { field, .. } => format!("scalar:{field}"),
            Conflict::Item { field, key, .. } => format!("item:{field}:{key}"),
        }
    }

    pub fn field(&self) -> &str {
        match self {
            Conflict::Scalar { field, .. } => field,
            Conflict::Item { field, .. } => field,
        }
    }
}

pub struct MergeResult {
    /// 合并结果。有冲突时冲突处按「我方优先」（或 `prefer_theirs`）填，**别直接落盘**
    pub merged: CondenseNode,
    pub conflicts: Vec<Conflict>,
    /// 自动处理掉的、值得说一声的地方（如「认可程度取了更高的正式」）
    pub notes: Vec<String>,
}

impl MergeResult {
    pub fn clean(&self) -> bool {
        self.conflicts.is_empty()
    }
}

/// 合并。[`prefer_theirs`] 是 CLI 的 `--theirs`：所有冲突都用对方那版。
///
/// 逐条裁决（手机收件箱那种）不在这里做——CLI 的场景是「批量自动合，剩下的
/// 列出来人看着办」，全局偏置够用；真要逐条选，去手机或（以后的）Web 端。
pub fn merge(
    base: &CondenseNode,
    mine: &CondenseNode,
    theirs: &CondenseNode,
    prefer_theirs: bool,
) -> MergeResult {
    merge_with(base, mine, theirs, &|_| prefer_theirs)
}

/// 同上，但**逐条裁决**：`decide` 返回 true 表示这一处用对方那版。
///
/// 为什么做成回调而不是「事后在 merged 上改值」：合并的每一步（标量 / 增删 / 改值）
/// 都有「取哪边」的分岔，事后改还要重新处理「一边删了」的情形，比在这里一次判清更绕。
/// 手机收件箱和 Web 收件箱都走这条路。
pub fn merge_with(
    base: &CondenseNode,
    mine: &CondenseNode,
    theirs: &CondenseNode,
    decide: &dyn Fn(&Conflict) -> bool,
) -> MergeResult {
    let mut conflicts: Vec<Conflict> = Vec::new();
    let mut notes: Vec<String> = Vec::new();

    let title = merge_scalar("标题", &base.title, &mine.title, &theirs.title, decide, &mut conflicts);

    // 认可程度是**有序**的（候选 < 正式 < 你的），所以「一边正式一边你的」不该算冲突：
    // 取更高的那个就是正确答案，问人只会让人烦。这是唯一一条业务规则压过严格三路的地方。
    let status = max_status(&[&base.status, &mine.status, &theirs.status]).to_string();
    if status != mine.status {
        notes.push(format!("认可程度取了更高的「{status}」（对方那一版更高）"));
    }

    // 节点级 srs：D19 之后细颗粒是唯一调度，这个字段基本不用了。严格三路。
    let srs = if mine.srs == theirs.srs {
        mine.srs.clone()
    } else if mine.srs == base.srs {
        theirs.srs.clone()
    } else if theirs.srs == base.srs {
        mine.srs.clone()
    } else {
        let c = Conflict::Item {
            field: "节点级复习排期".into(),
            key: "srs".into(),
            mine: Some(srs_text(&mine.srs)),
            theirs: Some(srs_text(&theirs.srs)),
        };
        let use_theirs = decide(&c);
        conflicts.push(c);
        if use_theirs { theirs.srs.clone() } else { mine.srs.clone() }
    };

    // 复习排期：两边都给同一张卡评过分时取**进度更靠前**的那次（reps 大的）。
    // 复习是单调推进的动作，「复习了两次」比「复习了一次」信息量更大，不算冲突。
    let srs_stmt = merge_map(
        &base.srs_stmt, &mine.srs_stmt, &theirs.srs_stmt, "复习排期",
        srs_text, |m, t| Some(if m.reps >= t.reps { m.clone() } else { t.clone() }),
        decide, &mut conflicts,
    );
    let srs_edge = merge_map(
        &base.srs_edge, &mine.srs_edge, &theirs.srs_edge, "边复习排期",
        srs_text, |m, t| Some(if m.reps >= t.reps { m.clone() } else { t.clone() }),
        decide, &mut conflicts,
    );

    // 边：键是 (type, to) —— 同一个类型指向同一个节点，业务上就是同一条边。
    // 两边都改了同一条边时按字段合：说明取有内容的，认可状态取更高的。
    let mine_edges = edges_by_key(&mine.edges);
    let theirs_edges = edges_by_key(&theirs.edges);
    let base_edges = edges_by_key(&base.edges);
    let (_, merged_edges) = merge_ordered(
        &base_edges, &mine_edges, &theirs_edges, "关系", edge_text,
        |m, t| {
            let (note_text, note_id) = if !m.note_text.is_empty() {
                (m.note_text.clone(), m.note_id.clone())
            } else {
                (t.note_text.clone(), t.note_id.clone())
            };
            Some(Edge {
                r#type: m.r#type.clone(),
                to: m.to.clone(),
                status: max_edge_status(&m.status, &t.status).to_string(),
                note_id,
                note_text,
            })
        },
        decide, &mut conflicts,
    );
    let edges: Vec<Edge> = merged_edges.values().cloned().collect();

    // 陈述：键是脚注 id（具名脚注是稳定标识，序号会漂）。
    // 同一条陈述两边改了不同内容 —— **这是唯一剩下的真冲突**，必须问人。
    let st = |n: &CondenseNode| -> Vec<(String, Statement)> {
        n.statements.iter().map(|s| (s.footnote_id.clone(), s.clone())).collect()
    };
    let (_, merged_st) = merge_ordered(
        &st(base), &st(mine), &st(theirs), "陈述", |s| s.text.clone(),
        |m, t| if m.text == t.text { Some(m.clone()) } else { None },
        decide, &mut conflicts,
    );
    let statements: Vec<Statement> = merged_st.values().cloned().collect();

    let footnotes = merge_footnotes(mine, theirs, &statements, &edges);

    let aliases = union_unique(&mine.aliases, &theirs.aliases);
    let built = union_unique(&mine.built, &theirs.built);

    MergeResult {
        merged: CondenseNode {
            title,
            status,
            aliases,
            srs,
            srs_stmt,
            srs_edge,
            edges,
            built,
            statements,
            footnotes,
        },
        conflicts,
        notes,
    }
}

/**
 * 从冲突副本名反推主文件名。
 *
 * 三种命名都见过：
 * - Syncthing / 微力：`原名.md.sync-conflict-<日期>-<时间>-<设备ID>.md`
 *   （原名本身已经带 `.md`，截断后不用再补）
 * - Dropbox：`原名 (conflicted copy 2026-10-29).md`
 * - 本地化：`原名 (冲突副本).md`
 *
 * 与 Android 端 `ConflictResolver.baseNameOf` 同规则——两边算出的主文件名不一样，
 * 手机合完电脑会去改另一个文件。
 */
pub fn base_name_of(conflict_name: &str) -> String {
    let cut = if let Some(i) = conflict_name.find(".sync-conflict-") {
        &conflict_name[..i]
    } else if let Some(i) = conflict_name.find("(conflicted copy") {
        conflict_name[..i].trim_end()
    } else if let Some(i) = conflict_name.find("(冲突副本") {
        conflict_name[..i].trim_end()
    } else {
        conflict_name.strip_suffix(".md").unwrap_or(conflict_name)
    };
    if cut.ends_with(".md") { cut.to_string() } else { format!("{cut}.md") }
}

/* ────────────────── 内部 ────────────────── */

fn merge_scalar(
    field: &str,
    base: &str,
    mine: &str,
    theirs: &str,
    decide: &dyn Fn(&Conflict) -> bool,
    conflicts: &mut Vec<Conflict>,
) -> String {
    if mine == theirs {
        mine.to_string()
    } else if mine == base {
        theirs.to_string()
    } else if theirs == base {
        mine.to_string()
    } else {
        let c = Conflict::Scalar {
            field: field.into(),
            base: base.into(),
            mine: mine.into(),
            theirs: theirs.into(),
        };
        let use_theirs = decide(&c);
        conflicts.push(c);
        if use_theirs { theirs.to_string() } else { mine.to_string() }
    }
}

/// 有序的键值表：`order` 决定写回时的行序，`map` 负责查找。
///
/// **为什么不上 BTreeMap 了事**：按 key 排序会把 `s1, s2, s10` 排成 `s1, s10, s2`，
/// 而陈述的先后是阅读顺序。更要命的是手机端用插入顺序（LinkedHashMap），
/// 两边写出的行序不同 → 同一内容被对方看成「改动」→ 每次同步都造新冲突副本。
/// 顺序也是一致性的一部分。
type OrderedMap<V> = (Vec<String>, BTreeMap<String, V>);

fn edges_by_key(edges: &[Edge]) -> Vec<(String, Edge)> {
    edges.iter().map(|e| (format!("{}|{}", e.r#type, e.to), e.clone())).collect()
}

/// 通用的按键三路合并（按 `mine → theirs → base` 的键顺序输出）。
fn merge_map<V: Clone + PartialEq>(
    base: &BTreeMap<String, V>,
    mine: &BTreeMap<String, V>,
    theirs: &BTreeMap<String, V>,
    field: &str,
    render: impl Fn(&V) -> String,
    on_both: impl Fn(&V, &V) -> Option<V>,
    decide: &dyn Fn(&Conflict) -> bool,
    conflicts: &mut Vec<Conflict>,
) -> BTreeMap<String, V> {
    let mine_pairs: Vec<(String, V)> = mine.iter().map(|(k, v)| (k.clone(), v.clone())).collect();
    let theirs_pairs: Vec<(String, V)> = theirs.iter().map(|(k, v)| (k.clone(), v.clone())).collect();
    let base_pairs: Vec<(String, V)> = base.iter().map(|(k, v)| (k.clone(), v.clone())).collect();
    let (order, out) = merge_ordered(
        &base_pairs, &mine_pairs, &theirs_pairs, field, render, on_both, decide, conflicts,
    );
    // BTreeMap 的调用方不在意顺序（srs 是 map），这里只把值交出去
    let _ = order;
    out.iter().map(|(k, v)| (k.clone(), v.clone())).collect()
}

/// 有序版本：返回带 `order` 的表。
fn merge_ordered<V: Clone + PartialEq>(
    base: &[(String, V)],
    mine: &[(String, V)],
    theirs: &[(String, V)],
    field: &str,
    render: impl Fn(&V) -> String,
    on_both: impl Fn(&V, &V) -> Option<V>,
    decide: &dyn Fn(&Conflict) -> bool,
    conflicts: &mut Vec<Conflict>,
) -> OrderedMap<V> {
    let bmap: BTreeMap<&str, &V> = base.iter().map(|(k, v)| (k.as_str(), v)).collect();
    let mmap: BTreeMap<&str, &V> = mine.iter().map(|(k, v)| (k.as_str(), v)).collect();
    let tmap: BTreeMap<&str, &V> = theirs.iter().map(|(k, v)| (k.as_str(), v)).collect();

    let mut order: Vec<String> = Vec::new();
    let mut seen: BTreeSet<String> = BTreeSet::new();
    for (k, _) in mine.iter().chain(theirs.iter()).chain(base.iter()) {
        if seen.insert(k.clone()) {
            order.push(k.clone());
        }
    }

    let mut out: BTreeMap<String, V> = BTreeMap::new();
    for k in &order {
        let b = bmap.get(k.as_str());
        let m = mmap.get(k.as_str());
        let t = tmap.get(k.as_str());
        match (m, t) {
            // 两边一样（含都删）
            (Some(mv), Some(tv)) if mv == tv => {
                out.insert(k.clone(), (*mv).clone());
            }
            (None, None) => {}
            // 只有对方改
            (mv, Some(tv)) if mv == b => {
                let _ = mv;
                out.insert(k.clone(), (*tv).clone());
            }
            // 只有我改
            (Some(mv), tv) if tv == b => {
                let _ = tv;
                out.insert(k.clone(), (*mv).clone());
            }
            // 两边都改了：**先试字段级合并**（边能合说明+状态，陈述文本相同时也算合上），
            // 合不了才是真冲突。少了这一步，所有「两边都动过同一条边」都会被报成冲突。
            (Some(mv), Some(tv)) => {
                match on_both(mv, tv) {
                    Some(v) => {
                        out.insert(k.clone(), v);
                    }
                    None => {
                        let c = Conflict::Item {
                            field: field.into(),
                            key: k.clone(),
                            mine: Some(render(mv)),
                            theirs: Some(render(tv)),
                        };
                        let use_theirs = decide(&c);
                        conflicts.push(c);
                        let pick = if use_theirs { tv } else { mv };
                        out.insert(k.clone(), (*pick).clone());
                    }
                }
            }
            // 一边删一边改：删掉会丢对方改动，留着会无视我的删除，只能问人
            (mv, tv) => {
                let c = Conflict::Item {
                    field: field.into(),
                    key: k.clone(),
                    mine: mv.map(|v| render(*v)),
                    theirs: tv.map(|v| render(*v)),
                };
                let use_theirs = decide(&c);
                conflicts.push(c);
                let pick = if use_theirs { tv } else { mv };
                if let Some(v) = pick {
                    out.insert(k.clone(), (*v).clone());
                }
            }
        }
    }
    (order, out)
}

/// 脚注按「合并后的陈述」重建。
///
/// 为什么不能直接合并脚注列表：陈述和脚注是一对一绑定的。陈述用了我方版本、
/// 脚注取了对方版本，就会出现「正文说的是 A、引文是 B」。所以脚注跟着陈述走。
///
/// 另外两条：
/// - **边的 note_id 也要有脚注**，否则那条边指向一个不存在的说明（孤儿引用）；
/// - **history 取并集**：两边各自改过一次就都留着，历史只能累加不能丢。
fn merge_footnotes(
    mine: &CondenseNode,
    theirs: &CondenseNode,
    statements: &[Statement],
    edges: &[Edge],
) -> Vec<Footnote> {
    let mine_fn: BTreeMap<&str, &Footnote> =
        mine.footnotes.iter().map(|f| (f.id.as_str(), f)).collect();
    let theirs_fn: BTreeMap<&str, &Footnote> =
        theirs.footnotes.iter().map(|f| (f.id.as_str(), f)).collect();

    let mut needed: Vec<String> = Vec::new();
    let mut seen: BTreeSet<String> = BTreeSet::new();
    for s in statements {
        if seen.insert(s.footnote_id.clone()) {
            needed.push(s.footnote_id.clone());
        }
    }
    for e in edges {
        if !e.note_id.is_empty() && seen.insert(e.note_id.clone()) {
            needed.push(e.note_id.clone());
        }
    }

    needed
        .iter()
        .filter_map(|id| {
            let m = mine_fn.get(id.as_str());
            let t = theirs_fn.get(id.as_str());
            match (m, t) {
                (None, None) => None,
                (Some(m), None) => Some((*m).clone()),
                (None, Some(t)) => Some((*t).clone()),
                (Some(m), Some(t)) => {
                    let mut history = m.history.clone();
                    for h in &t.history {
                        if !history.contains(h) {
                            history.push(h.clone());
                        }
                    }
                    Some(Footnote { history, ..(*m).clone() })
                }
            }
        })
        .collect()
}

fn union_unique<T: Clone + PartialEq>(a: &[T], b: &[T]) -> Vec<T> {
    let mut out = a.to_vec();
    for x in b {
        if !out.contains(x) {
            out.push(x.clone());
        }
    }
    out
}

pub(crate) fn status_rank(s: &str) -> u8 {
    match s {
        "你的" => 3,
        "正式" => 2,
        "候选" => 1,
        _ => 0,
    }
}

fn max_status<'a>(xs: &[&'a str]) -> &'a str {
    let mut best = "";
    let mut best_rank = 0u8;
    for x in xs {
        let r = status_rank(x);
        if r > best_rank {
            best = x;
            best_rank = r;
        }
    }
    // 全都是未知值时返回第一个，别把 status 清空
    if best.is_empty() { xs[0] } else { best }
}

fn max_edge_status<'a>(a: &'a str, b: &'a str) -> &'a str {
    if status_rank(a) >= status_rank(b) { a } else { b }
}

fn srs_text(s: &Srs) -> String {
    format!("复习过 {} 次 · 下次 {}", s.reps as i64, s.due.clone().unwrap_or_else(|| "未排".into()))
}

fn edge_text(e: &Edge) -> String {
    if e.note_text.is_empty() {
        format!("{} → {}（{}）", e.r#type, e.to, e.status)
    } else {
        format!("{} → {}（{}）：{}", e.r#type, e.to, e.status, e.note_text)
    }
}
