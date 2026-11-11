/**
 * compare —— D20 摄入后比对报告：新材料陈述 × 已有图谱的候选召回 + 提案解析
 *
 * 两段式（Cortex 哲学同构：「检索只做高召回，不做合并判定」）：
 *   1. 倒排召回（本文件，纯本地、毫秒级）：新陈述的 bigram 查陈述级倒排索引，
 *      按重叠度取 top-k 候选对——闸门故意宽松，只负责「别漏」。
 *   2. LLM 精判（dialogue::compare）：候选对打包送模型，产出三类提案
 *      （⚠️矛盾 / 🔗融合 / ➕新关系）——AI 只起草，落盘全走确认门。
 *
 * 参照 _cortex_ref/crates/cortex-store/src/name_index.rs：
 *   - 归一化宽口径（小写去空白标点）只承担「撞得上」，不承担「同一实体」
 *   - 索引是派生数据：不动文件格式、不加依赖；启动/提取后构建，内存里活
 *   - 短名（<4 字符）不做特判——陈述级查询单位是整句 bigram 集合，不是单个短名
 */

use std::collections::HashMap;

use crate::node_file::{read_node, CondenseNode, is_node_path};
use crate::fsutil::atomic_write;

/// 候选对的最小重叠：交集 bigram 数（太少的一对就算 overlap 高也是噪音）
pub const MIN_OVERLAP_COUNT: usize = 2;
/// 候选对的最小重叠率：交集 / min(两侧 bigram 数)——比例阈值，不是魔数调参点，宽松即可
pub const MIN_OVERLAP_RATIO: f64 = 0.2;
/// 每条新陈述最多带几个旧候选进 LLM（控提示词体积）
pub const TOP_K: usize = 3;
/// 每次调用打包的新陈述条数——实测 30 条全量（25KB payload）15 分钟不返回，
/// 6 条一批（~6KB）4 分钟内高质量返回；比对是后台任务，串行多批可接受
pub const BATCH_SIZE: usize = 6;

/// Cortex 同款宽口径归一：小写 + 去空白 + 去 ASCII 标点。只求「写形差异撞得上」。
pub fn normalize_name(name: &str) -> String {
    name.to_lowercase()
        .chars()
        .filter(|c| !c.is_whitespace() && !c.is_ascii_punctuation())
        .collect()
}

/// 字符 bigram（单字名退化为空集——整条查询就没候选，与 Cortex 同态度：不硬凑）
pub fn bigrams(s: &str) -> std::collections::HashSet<String> {
    let c: Vec<char> = s.chars().collect();
    if c.len() < 2 {
        return std::collections::HashSet::new();
    }
    (0..c.len() - 1).map(|i| format!("{}{}", c[i], c[i + 1])).collect()
}

/// 倒排索引里的一条陈述（所属节点 + 脚注 id + 原文）
#[derive(Debug, Clone, PartialEq)]
pub struct StmtRef {
    pub title: String,
    pub footnote_id: String,
    pub text: String,
    /// 该陈述归一化后的 bigram 数（算重叠率用，避免查询时重算）
    bg_count: usize,
}

/// 陈述级 bigram 倒排索引：bigram → 命中的陈述
#[derive(Debug, Default)]
pub struct StmtIndex {
    postings: HashMap<String, Vec<usize>>,
    stmts: Vec<StmtRef>,
}

impl StmtIndex {
    /// 从整张图谱构建（全部状态都进索引——候选节点也可能有真矛盾，裁决时人看得见状态）。
    /// 自融合 bug（qql2 2026-10-20）的正确修法是**查询处排除自身**（同节点同脚注），
    /// 而不是把同批陈述赶出索引——qql2 2026-10-21 报：两篇一起导入一次提取，
    /// 质检台零提案——同批不同条的比对是**正路**（同时导入两篇讲同一主题就该出提案）。
    pub fn build(nodes: &[CondenseNode]) -> StmtIndex {
        let mut idx = StmtIndex::default();
        for n in nodes {
            for st in &n.statements {
                let norm = normalize_name(&st.text);
                let bg = bigrams(&norm);
                let bg_count = bg.len();
                if bg_count == 0 {
                    continue;
                }
                let i = idx.stmts.len();
                idx.stmts.push(StmtRef {
                    title: n.title.clone(),
                    footnote_id: st.footnote_id.clone(),
                    text: st.text.clone(),
                    bg_count,
                });
                for b in bg {
                    idx.postings.entry(b).or_default().push(i);
                }
            }
        }
        idx
    }

    pub fn len(&self) -> usize {
        self.stmts.len()
    }

    pub fn is_empty(&self) -> bool {
        self.stmts.is_empty()
    }

    /// 查询：一条新陈述 → top-k 候选旧陈述（按重叠率降序）。
    /// 闸门：交集 ≥ MIN_OVERLAP_COUNT 且 overlap = 交集/min(两侧) ≥ MIN_OVERLAP_RATIO。
    /// 高召回故意宽松——漏掉的矛盾永远没人看见，多一个错候选只多花一点 token。
    pub fn candidates(&self, text: &str, topk: usize) -> Vec<(&StmtRef, f64)> {
        let qb = bigrams(&normalize_name(text));
        if qb.is_empty() {
            return Vec::new();
        }
        let mut hits: HashMap<usize, usize> = HashMap::new();
        for b in &qb {
            if let Some(lst) = self.postings.get(b) {
                for &i in lst {
                    *hits.entry(i).or_default() += 1;
                }
            }
        }
        let mut out: Vec<(&StmtRef, f64)> = hits
            .into_iter()
            .filter_map(|(i, cnt)| {
                if cnt < MIN_OVERLAP_COUNT {
                    return None;
                }
                let s = &self.stmts[i];
                let denom = qb.len().min(s.bg_count).max(1) as f64;
                let overlap = cnt as f64 / denom;
                if overlap < MIN_OVERLAP_RATIO {
                    return None;
                }
                Some((s, overlap))
            })
            .collect();
        out.sort_by(|a, b| b.1.partial_cmp(&a.1).unwrap_or(std::cmp::Ordering::Equal));
        out.truncate(topk);
        out
    }
}

/* ────────────────────────── 提案类型与解析 ────────────────────────── */

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ProposalKind {
    Conflict,
    Merge,
    Relation,
    /// D21a：新边类型提名（词表外首次出现，批准才入词表）
    Type,
}

impl ProposalKind {
    pub fn as_str(&self) -> &'static str {
        match self {
            ProposalKind::Conflict => "conflict",
            ProposalKind::Merge => "merge",
            ProposalKind::Relation => "relation",
            ProposalKind::Type => "type",
        }
    }
    pub fn parse(s: &str) -> Option<ProposalKind> {
        match s {
            "conflict" => Some(ProposalKind::Conflict),
            "merge" => Some(ProposalKind::Merge),
            "relation" => Some(ProposalKind::Relation),
            "type" => Some(ProposalKind::Type),
            _ => None,
        }
    }
}

/// 一条比对提案（AI 起草的草稿——不是图谱的一部分，裁决后即销毁或转正）
#[derive(Debug, Clone, PartialEq)]
pub struct Proposal {
    pub kind: ProposalKind,
    /// 新材料侧：节点 + 陈述脚注 id
    pub new_title: String,
    pub new_footnote_id: String,
    /// 图谱侧命中（relation 类允许只指到节点）
    pub old_title: String,
    pub old_footnote_id: Option<String>,
    /// AI 的人话解释（为什么判定矛盾/融合/该连边）
    pub rationale: String,
    /// 建议的裁决动作描述（人看得懂的选项说明）
    pub suggestion: String,
}

impl Proposal {
    /// 稳定 id（忽略/引用用）：kind + 双侧定位拼串
    pub fn id(&self) -> String {
        // 方向规范化：全量索引下 A↔B 与 B↔A 都会被查到——同对两侧各出一条提案
        // 是重复，id 里两侧按字典序排，proposals 合并去重时自然归一（qql2 2026-10-21）
        let s1 = (self.new_title.as_str(), self.new_footnote_id.as_str());
        let s2 = (self.old_title.as_str(), self.old_footnote_id.as_deref().unwrap_or(""));
        let (a, b) = if s1 <= s2 { (s1, s2) } else { (s2, s1) };
        format!("{}|{}|{}|{}|{}", self.kind.as_str(), a.0, a.1, b.0, b.1)
    }

    /// 手拼 JSON（项目零依赖纪律：json_mini 只有解析器）。字段全是字符串。
    pub fn to_json(&self) -> String {
        let esc = |s: &str| crate::extract::json_escape(s);
        format!(
            r#"{{"kind":"{}","new_title":"{}","new_footnote_id":"{}","old_title":"{}","old_footnote_id":{},"rationale":"{}","suggestion":"{}","id":"{}"}}"#,
            self.kind.as_str(),
            esc(&self.new_title),
            esc(&self.new_footnote_id),
            esc(&self.old_title),
            self.old_footnote_id
                .as_ref()
                .map(|x| format!(r#""{}""#, esc(x)))
                .unwrap_or_else(|| "null".into()),
            esc(&self.rationale),
            esc(&self.suggestion),
            esc(&self.id()),
        )
    }
}

/* ────────────────── 编排与持久化（serve 侧调用） ────────────────── */

/// 读提案文件。格式 {"generated_at":"…","proposals":[…]}；不存在/坏文件 = 空。
pub fn read_proposals(path: &std::path::Path) -> (Option<String>, Vec<Proposal>) {
    let text = match std::fs::read_to_string(path) {
        Ok(t) => t,
        Err(_) => return (None, Vec::new()),
    };
    let j = match crate::json_mini::parse_json(&text) {
        Ok(j) => j,
        Err(_) => return (None, Vec::new()),
    };
    let generated_at = j.get("generated_at").and_then(|v| v.as_str()).map(String::from);
    let list = j
        .get("proposals")
        .and_then(|v| v.as_arr())
        .map(|arr| {
            arr.iter()
                .flat_map(|item| {
                    // 复用解析：把单条包回**数组壳**再走 parse_proposals（字段白名单同一套）
                    let s = serde_like(item);
                    parse_proposals(&format!("[{s}]"))
                })
                .collect()
        })
        .unwrap_or_default();
    (generated_at, list)
}

/// 单条 JsonValue → 原始 JSON 文本（手拼，只拼白名单字段；缺字段给 null）
fn serde_like(item: &crate::json_mini::JsonValue) -> String {
    let g = |k: &str| {
        item.get(k)
            .and_then(|v| v.as_str())
            .map(|s| format!(r#""{}""#, crate::extract::json_escape(s)))
            .unwrap_or_else(|| "null".into())
    };
    format!(
        r#"{{"kind":{},"new_title":{},"new_footnote_id":{},"old_title":{},"old_footnote_id":{},"rationale":{},"suggestion":{}}}"#,
        g("kind"),
        g("new_title"),
        g("new_footnote_id"),
        g("old_title"),
        g("old_footnote_id"),
        g("rationale"),
        g("suggestion"),
    )
}

/// 提案落盘（覆盖写；调用方保证已合并）。返回写入条数。
/// 忽略一条提案：从 `proposals.json` 里删掉它，返回剩余条数。
///
/// **是删不是标记**：这份文件是「这一次比对得出的待办清单」，处理完就该减少。
/// 加个 `ignored` 字段会让它只增不减——下次比对重新生成时又要筛一遍，
/// 而且要区分「这次又出现了」和「上次忽略过的」，那套状态机没人维护得起。
///
/// 删掉的提案如果确实是真问题，下次比对会重新出现——那时它是一条**新**的提案，
/// 该重新看一遍。这就是「比对报告」该有的语义。
pub fn dismiss(path: &std::path::Path, id: &str) -> Result<usize, String> {
    let (gen_at, list) = read_proposals(path);
    let before = list.len();
    let rest: Vec<Proposal> = list.into_iter().filter(|p| p.id() != id).collect();
    if rest.len() == before {
        return Err("提案不存在或已处理".into());
    }
    write_proposals(path, &gen_at.unwrap_or_else(crate::extract::now_shanghai), &rest)
}

pub fn write_proposals(
    path: &std::path::Path,
    generated_at: &str,
    list: &[Proposal],
) -> Result<usize, String> {
    if let Some(parent) = path.parent() {
        std::fs::create_dir_all(parent).map_err(|e| format!("建 {parent:?}: {e}"))?;
    }
    let items: Vec<String> = list.iter().map(|p| p.to_json()).collect();
    let text = format!(
        r#"{{"generated_at":"{}","proposals":[{}]}}"#,
        crate::extract::json_escape(generated_at),
        items.join(",")
    );
    atomic_write(path, text).map_err(|e| format!("写 {}: {e}", path.display()))?;
    Ok(list.len())
}

/// D20 编排入口：提取完成后比对。`since` = 本次提取开始时间（脚注 at ≥ since 的陈述 = 新摄入）。
/// 新陈述查倒排候选 → 打包送 LLM → **融合提案当场自动执行**（qql2 2026-10-21 拍板：
/// 用户打开节点时融合应该已经发生，质检台只做聚合显示）→ 其余提案落盘待人工。
/// 返回（本次新陈述数, 提案总数）。失败只报错给日志，不影响提取结果。
pub fn run_compare(
    nodes_dir: &std::path::Path,
    since: &str,
    api_key: &str,
    model: &str,
    user: &str,
    proposals_path: &std::path::Path,
) -> Result<(usize, usize), String> {
    let mut names: Vec<_> = std::fs::read_dir(nodes_dir)
        .map_err(|e| format!("读 {nodes_dir:?}: {e}"))?
        .filter_map(|e| e.ok().map(|e| e.path()))
        .filter(|p| is_node_path(p))
        .collect();
    names.sort();
    let mut nodes = Vec::new();
    for p in &names {
        let md = std::fs::read_to_string(p).map_err(|e| format!("读 {p:?}: {e}"))?;
        nodes.push(read_node(&md).map_err(|e| format!("{} 解析失败: {e}", p.display()))?);
    }
    let idx = StmtIndex::build(&nodes);

    let mut new_count = 0usize;
    let mut blocks = String::new();
    for n in &nodes {
        for st in &n.statements {
            let at = n
                .footnotes
                .iter()
                .find(|f| f.id == st.footnote_id)
                .and_then(|f| f.at.as_deref())
                .unwrap_or("");
            if at < since {
                continue;
            }
            new_count += 1;
            // 自融合 bug 的正解：候选里排除自己（同节点同脚注），其余照常比对
            let cands: Vec<_> = idx
                .candidates(&st.text, TOP_K)
                .into_iter()
                .filter(|(hit, _)| !(hit.title == n.title && hit.footnote_id == st.footnote_id))
                .collect();
            if cands.is_empty() {
                // 没有可比对的旧陈述（首摄入/孤立主题）——不进批次也不计数：
                // 送 LLM 只会得到幻觉提案，这就是自融合 bug 的另一半温床
                continue;
            }
            blocks.push_str(&format!(
                "[N{new_count}] 节点「{}」 陈述 {}：{}\n",
                n.title, st.footnote_id, st.text
            ));
            for (hit, ov) in &cands {
                blocks.push_str(&format!(
                    "[N{new_count}] ↔ 节点「{}」 陈述 {}（重叠 {ov:.2}）：{}\n",
                    hit.title, hit.footnote_id, hit.text
                ));
            }
        }
    }
    if new_count == 0 {
        return Ok((0, 0));
    }
    // 全部新陈述都无可比对的旧陈述（首摄入/孤立主题）——不送 LLM：空对只会
    // 得到幻觉提案（自融合 bug 的另一半），这里直接零提案返回
    if blocks.is_empty() {
        return Ok((new_count, 0));
    }
    // 分批调用：每批 BATCH_SIZE 条新陈述（含各自候选）——全量 25KB 实测超时不返回，
    // 6 条一批（~6KB）实测 4 分钟内返回且质量高（小样本 11 提案人工核验）
    let lines: Vec<&str> = blocks.lines().collect();
    let mut fresh: Vec<Proposal> = Vec::new();
    let mut batch = String::from("新摄入的陈述：\n");
    let mut emitted = 0usize; // 已入批的新陈述数
    for line in &lines {
        // 新陈述的起始行（[N..] 节点「…」 陈述 …，非 ↔ 候选行）
        let is_new_stmt = line.starts_with("[N") && line.contains("] 节点「") && !line.contains("↔");
        if is_new_stmt && emitted > 0 && emitted % BATCH_SIZE == 0 {
            let raw = crate::dialogue::compare(api_key, model, &format!("{batch}\n逐对判断，输出 JSON。"))?;
            fresh.extend(parse_proposals(&raw));
            batch = String::from("新摄入的陈述：\n");
        }
        batch.push_str(line);
        batch.push('\n');
        if is_new_stmt {
            emitted += 1;
        }
    }
    // 收尾批
    if batch != "新摄入的陈述：\n" {
        let raw = crate::dialogue::compare(api_key, model, &format!("{batch}\n逐对判断，输出 JSON。"))?;
        fresh.extend(parse_proposals(&raw));
    }
    // relation 提案按节点对去重：边是节点级的，同一对节点间多条建议是噪音
    let mut seen_pairs = std::collections::HashSet::new();
    fresh.retain(|p| {
        p.kind != ProposalKind::Relation
            || seen_pairs.insert(format!("{}|{}", p.new_title, p.old_title))
    });

    // 融合提案当场自动执行（qql2 2026-10-21 拍板）：用户打开节点时融合已发生。
    // 执行成功的不进提案文件（结果在节点里，review.fused 聚合区等认可）；
    // 失败的照常落盘兜底（双向重复「已不在」的静默丢弃——那条已被另一方向融合）。
    let mut auto_merged = 0usize;
    let mut auto_failed = 0usize;
    fresh.retain(|p| {
        if p.kind != ProposalKind::Merge {
            return true;
        }
        match draft_merge(api_key, model, nodes_dir, p).and_then(|d| apply_merge(nodes_dir, user, p, &d)) {
            Ok(_) => {
                auto_merged += 1;
                false
            }
            Err(e) if e.contains("已不在图谱") => {
                auto_failed += 1;
                eprintln!("[compare] 融合提案自动执行跳过（{}）: {e}", p.id());
                false
            }
            Err(e) => {
                auto_failed += 1;
                eprintln!("[compare] 融合提案自动执行失败（留待人工）: {e}");
                true
            }
        }
    });
    if auto_merged + auto_failed > 0 {
        eprintln!(
            "[compare] 融合自动执行: 成功 {auto_merged} 条，失败 {auto_failed} 条（失败者落盘待人工）"
        );
    }

    // 合并：同 id 的旧提案被新提案覆盖（同对重新判定以最新为准），其余保留
    let (_gen_at, existing) = read_proposals(proposals_path);
    let merged = merge_proposals(existing, fresh);
    let now = crate::extract::now_shanghai();
    let total = write_proposals(proposals_path, &now, &merged)?;
    Ok((new_count, total))
}

/// 融合编排·第一步：LLM 起草融合稿（两条原句 → 一句）。
pub fn draft_merge(
    api_key: &str,
    model: &str,
    nodes_dir: &std::path::Path,
    prop: &Proposal,
) -> Result<String, String> {
    let stmt_text = |title: &str, fid: &str| -> Option<String> {
        let p = nodes_dir.join(format!("{}.md", crate::node_file::title_to_filename(title)));
        let md = std::fs::read_to_string(p).ok()?;
        let n = crate::node_file::read_node(&md).ok()?;
        n.statements
            .iter()
            .find(|s| s.footnote_id == fid)
            .map(|s| s.text.clone())
    };
    let new_text = stmt_text(&prop.new_title, &prop.new_footnote_id).ok_or_else(|| {
        format!(
            "陈述「{}」{} 已不在图谱（可能已手动处理）",
            prop.new_title, prop.new_footnote_id
        )
    })?;
    let old_text = prop
        .old_footnote_id
        .as_ref()
        .and_then(|fid| stmt_text(&prop.old_title, fid))
        .unwrap_or_default();
    crate::dialogue::merge_draft(api_key, model, &new_text, &old_text, &prop.suggestion)
}

/// 融合编排·第二步：把融合稿写进图谱（纯写盘，可单测）——
/// replace 记 merged_from（kind=fused+节点回候选+融合历史）→ 删被并入旧陈述
/// （同节点删一条留融合稿；旧节点只剩它连节点删，qql2 拍板）。
pub fn apply_merge(
    nodes_dir: &std::path::Path,
    user: &str,
    prop: &Proposal,
    draft: &str,
) -> Result<(), String> {
    if draft.trim().is_empty() {
        return Err("融合稿起草为空（模型没说话）".into());
    }
    // S129：融合稿由模型起草、系统当场自动执行，动作主体是 AI（用户没有逐条确认）。
    // 以前走 replace(…, user) → built 全记成用户，盘上看不出这是 AI 改的。
    let _ai = crate::writeback::actor_scope(crate::node_file::Actor::Ai);
    let from = match prop.old_footnote_id.clone() {
        Some(fid) => vec![crate::writeback::MergeRef {
            node: prop.old_title.clone(),
            footnote_id: fid,
            text: None,
        }],
        None => Vec::new(),
    };
    crate::writeback::replace(nodes_dir, &prop.new_title, &prop.new_footnote_id, draft, user, Some(&from))
        .map_err(|e| format!("归并失败: {}", e.0))?;
    if let Some(old_fid) = prop.old_footnote_id.as_deref() {
        if let Err(e) =
            crate::writeback::delete_stmt(nodes_dir, &prop.old_title, old_fid, user, false)
        {
            if e.0.contains("没有脚注为") {
                // 陈旧提案：同一条旧陈述被多对融合共享，另一对先执行时已删——
                // 错误带「已不在图谱」标记，调用方（自动执行）据此静默跳过
                return Err(format!(
                    "旧陈述「{}」{} 已不在图谱（陈旧提案，另一融合已处理）",
                    prop.old_title, old_fid
                ));
            }
            if e.0.contains("至少保留一条") && prop.old_title != prop.new_title {
                crate::writeback::delete_node(nodes_dir, &prop.old_title, user)
                    .map_err(|e2| format!("旧节点清理失败: {}", e2.0))?;
            } else if !e.0.contains("至少保留一条") {
                return Err(format!("旧陈述删除失败: {}", e.0));
            }
        }
    }
    Ok(())
}

/// 提案合并：同 id 以 fresh 为准（同一对重新判定，最新结论覆盖旧结论），不同 id 追加。
pub fn merge_proposals(existing: Vec<Proposal>, fresh: Vec<Proposal>) -> Vec<Proposal> {
    let mut out = existing;
    for p in fresh {
        out.retain(|x| x.id() != p.id());
        out.push(p);
    }
    out
}

/// 解析 LLM 返回的提案 JSON 数组（白名单字段，坏条目丢弃不炸）。
/// 期望形态：[{"kind":"conflict","new_title":"…","new_footnote_id":"…",
///           "old_title":"…","old_footnote_id":"…|null","rationale":"…","suggestion":"…"}]
pub fn parse_proposals(text: &str) -> Vec<Proposal> {
    let j = match crate::json_mini::parse_json(text) {
        Ok(j) => j,
        Err(_) => return Vec::new(),
    };
    let arr = match j.get("proposals").and_then(|v| v.as_arr()) {
        Some(a) => a,
        // 容忍直接返回裸数组（不包 {"proposals": …} 壳）
        None => match j.as_arr() {
            Some(a) => a,
            None => return Vec::new(),
        },
    };
    let s = |v: &crate::json_mini::JsonValue| v.as_str().unwrap_or("").to_string();
    arr.iter()
        .filter_map(|item| {
            let kind = ProposalKind::parse(&s(item.get("kind")?))?;
            let new_title = s(item.get("new_title")?);
            let new_footnote_id = s(item.get("new_footnote_id")?);
            let old_title = s(item.get("old_title")?);
            if new_title.is_empty() || old_title.is_empty() {
                return None;
            }
            let old_footnote_id = match item.get("old_footnote_id") {
                Some(v) => {
                    let x = s(v);
                    if x.is_empty() || x == "null" { None } else { Some(x) }
                }
                None => None,
            };
            Some(Proposal {
                kind,
                new_title,
                new_footnote_id,
                old_title,
                old_footnote_id,
                rationale: s(item.get("rationale")?),
                suggestion: s(item.get("suggestion")?),
            })
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn node(title: &str, stmts: &[&str]) -> CondenseNode {
        CondenseNode {
            title: title.into(),
            status: "正式".into(),
            aliases: Vec::new(),
            srs: crate::node_file::Srs::fresh(),
            srs_stmt: Default::default(),
            srs_edge: Default::default(),
            edges: vec![],
            built: vec![],
            statements: stmts
                .iter()
                .enumerate()
                .map(|(i, t)| crate::node_file::Statement {
                    text: t.to_string(),
                    footnote_id: format!("{}-s{}", crate::extract::slug(title), i + 1),
                })
                .collect(),
            footnotes: stmts
                .iter()
                .enumerate()
                .map(|(i, _)| crate::node_file::Footnote {
                    id: format!("{}-s{}", crate::extract::slug(title), i + 1),
                    kind: Some(crate::node_file::SourceKind::AiWritten),
                    at: Some("2020-01-01T00:00".into()),
                    by: Some("ai".into()),
                    text: String::new(),
                    citations: Vec::new(),
                    history: Vec::new(),
                })
                .collect(),
        }
    }

    #[test]
    fn 倒排召回_语义相近的陈述撞得上() {
        let idx = StmtIndex::build(&[node(
            "Boolean 类型转换",
            &["要传入 false，即使它是静态值也必须使用 v-bind，因为 false 是 JavaScript 表达式而不是字符串。"],
        )]);
        // 名字不重叠、但 bigram 大量重叠的查询（同一主题换说法）
        let hits = idx.candidates("静态的 false 传值必须走 v-bind，字符串不会转布尔", 3);
        assert_eq!(hits.len(), 1, "应召回旧陈述: {:?}", hits);
        assert!(hits[0].1 > 0.2);
    }

    #[test]
    fn 倒排召回_无关陈述不撞() {
        let idx = StmtIndex::build(&[node(
            "Boolean 类型转换",
            &["要传入 false，即使它是静态值也必须使用 v-bind。"],
        )]);
        let hits = idx.candidates("动画过渡用 transition 组件包裹插入删除的元素", 3);
        assert!(hits.is_empty(), "不相关内容不应产生候选: {:?}", hits);
    }

    #[test]
    fn 提案解析_白名单坏条目丢弃() {
        let j = r#"{"proposals":[
            {"kind":"conflict","new_title":"A","new_footnote_id":"a-s1","old_title":"B","old_footnote_id":"b-s2","rationale":"说法相左","suggestion":"留旧或换新"},
            {"kind":"bad_kind","new_title":"A"},
            {"kind":"merge","new_title":"","old_title":"B"},
            {"kind":"relation","new_title":"A","new_footnote_id":"a-s2","old_title":"C","old_footnote_id":null,"rationale":"暗示连边","suggestion":"建边"}
        ]}"#;
        let p = parse_proposals(j);
        assert_eq!(p.len(), 2, "bad_kind 与空 new_title 应丢弃");
        assert_eq!(p[0].kind, ProposalKind::Conflict);
        assert_eq!(p[0].old_footnote_id.as_deref(), Some("b-s2"));
        assert_eq!(p[1].kind, ProposalKind::Relation);
        assert_eq!(p[1].old_footnote_id, None);
        assert!(p[0].id().starts_with("conflict|A|a-s1|B|b-s2"));
    }

    #[test]
    fn 提案解析_裸数组与坏json容忍() {
        let bare = r#"[{"kind":"merge","new_title":"A","new_footnote_id":"a-s1","old_title":"B","old_footnote_id":null,"rationale":"r","suggestion":"s"}]"#;
        assert_eq!(parse_proposals(bare).len(), 1);
        assert!(parse_proposals("模型输出了无关内容").is_empty());
        assert!(parse_proposals("").is_empty());
    }

    #[test]
    fn 提案持久化_读写往返与合并去重() {
        let tmp = std::env::temp_dir().join(format!("condense-cmp-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&tmp);
        std::fs::create_dir_all(&tmp).unwrap();
        let path = tmp.join("proposals.json");
        let mk = |kind: ProposalKind, nt: &str, ot: &str, r: &str| Proposal {
            kind,
            new_title: nt.into(),
            new_footnote_id: format!("{}-s1", nt.to_lowercase()),
            old_title: ot.into(),
            old_footnote_id: None,
            rationale: r.into(),
            suggestion: "建议动作".into(),
        };
        let p1 = mk(ProposalKind::Conflict, "A", "B", "旧理由");
        assert_eq!(write_proposals(&path, "2026-10-17T15:00", &[p1.clone()]).unwrap(), 1);
        let (at, list) = read_proposals(&path);
        assert_eq!(at.as_deref(), Some("2026-10-17T15:00"));
        assert_eq!(list, vec![p1.clone()]);

        // 同 id 覆盖（p1 的新结论）+ 不同 id 追加（p2/p3）
        let p1b = Proposal { rationale: "最新结论".into(), ..p1.clone() };
        let p2 = mk(ProposalKind::Merge, "C", "D", "融合");
        let merged = merge_proposals(vec![p1], vec![p1b, p2]);
        assert_eq!(merged.len(), 2);
        assert_eq!(merged[0].rationale, "最新结论", "同 id 以 fresh 为准");
        assert_eq!(merged[0].kind, ProposalKind::Conflict);
        assert_eq!(merged[1].kind, ProposalKind::Merge);
        write_proposals(&path, "2026-10-17T15:10", &merged).unwrap();
        let (_, list2) = read_proposals(&path);
        assert_eq!(list2.len(), 2);
        std::fs::remove_dir_all(&tmp).unwrap();
    }

    #[test]
    fn 倒排召回_同节点对也算候选_未排期陈述无关() {
        let nodes = vec![
            node("缓存", &["v-bind 缓存的 props 在变更后失效", "另一条无关陈述"]),
            node("重渲染", &["props 变化触发组件重渲染"]),
        ];
        let idx = StmtIndex::build(&nodes);
        // 查询句与「缓存」节点第一条高重叠，与「重渲染」第一条也有共同 bigram
        let hits = idx.candidates("v-bind 缓存的 props 在变更后失效", 5);
        assert_eq!(hits[0].0.title, "缓存");
        assert_eq!(hits[0].0.footnote_id, "缓存-s1");
        assert!(hits[0].1 > 0.99, "同句 overlap 应为 1.0：{}", hits[0].1);
        // top-k 生效
        assert!(idx.candidates("完全无关的一句话内容", 3).is_empty());
    }

    #[test]
    fn 自融合修复_排除自身_同批别人照常召回() {
        // qql2 2026-10-20 报：全是「两边相同」的提案——根因是自己跟自己配对
        // （重叠 100%）。**正确修法是排除自身**（同节点同脚注），不是把同批
        // 赶出索引——2026-10-21 报：两篇一起导入零提案，同批不同条必须能比。
        let nodes = vec![node(
            "侦听器",
            &["watch 侦听器用于响应数据变化。", "watch 第一个参数可以是 getter。"],
        )];
        let idx = StmtIndex::build(&nodes);
        // run_compare 的查询过滤（排除自身）在这层模拟：
        let filtered = |text: &str| -> Vec<_> {
            idx.candidates(text, 3)
                .into_iter()
                .filter(|(h, _)| !(h.title == "侦听器" && h.footnote_id == "侦听器-s1"))
                .collect()
        };
        // 自己查自己：过滤后不该有 s1（自融合 bug 的形状）
        let self_hits = filtered("watch 侦听器用于响应数据变化。");
        assert!(!self_hits.iter().any(|(h, _)| h.footnote_id == "侦听器-s1"),
            "自己不该出现在自己的候选里——自融合 bug 的形状");
        // 同批另一条（s2）：高重叠（watch 侦听器开头）→ 召回 ✓ 合法比对
        assert!(!self_hits.is_empty(),
            "同批不同条的比对是正路（qql2 2026-10-21：两篇一起导入要能出提案）");
    }

    #[test]
    fn 提案id_方向规范化_同对双向归一() {
        let mk = |nt: &str, nf: &str, ot: &str, of: &str| Proposal {
            kind: ProposalKind::Merge,
            new_title: nt.into(),
            new_footnote_id: nf.into(),
            old_title: ot.into(),
            old_footnote_id: Some(of.into()),
            rationale: "r".into(),
            suggestion: "s".into(),
        };
        // A 查到 B（new=A old=B）与 B 查到 A（new=B old=A）——同对双方向
        let ab = mk("A", "a-s1", "B", "b-s1");
        let ba = mk("B", "b-s1", "A", "a-s1");
        assert_eq!(ab.id(), ba.id(), "同对双向应同 id（合并去重归一）");
    }
}
