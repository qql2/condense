/**
 * writeback —— 节点文件的**写入层**（用户的动作落到 md 上）
 *
 * 到 P0 为止，格式层只有 reader 和 writer 两个「搬运工」：extract 负责建，export 负责读。
 * 用户的动作（认可、对话修订）一直没有落点——UI 是只读的，P0-4 的写回走「口述 + AI 改 md」。
 * 这里把「改一个节点」变成一条正式的代码路径，供 CLI 与后续的 HTTP 接口共用。
 *
 * 两条硬约束：
 *   1. **只改要改的字段**，其余靠 read→改→write 的 roundtrip 保真（node_file 的
 *      write(read(x)) == x 是 896 句实测过的）。所以这里绝不能自己拼 Markdown。
 *   2. **动作必须幂等**，且**不能被重跑 extract 冲掉**——认可了就是认可了。
 *      候选→正式是一次性的；正式再认一次是无操作，不是报错。
 *
 * 状态机见 core-design §3.3：候选 ──[认可]──→ 正式 ──[对话修订]──→ 你的（终态）。
 */

use std::fs;
use std::path::Path;

use crate::extract::{now_shanghai, slug};
use crate::node_file::{
    read_node, title_to_filename, write_node, BuiltEntry, Footnote, HistoryEntry, NodeFileError,
    SourceKind, Statement,
};

pub const STATUS_CANDIDATE: &str = "候选";
pub const STATUS_FORMAL: &str = "正式";
pub const STATUS_YOURS: &str = "你的";

/// 认可的结果。`AlreadyFormal` / `AlreadyYours` 是**无操作**，不是错误——
/// 重复认可不该报错，报了 UI 就得处理一堆假失败。
#[derive(Debug, PartialEq, Eq)]
pub enum ApproveOutcome {
    /// 候选 → 正式，顺带认了几条边
    Approved { edges: usize },
    AlreadyFormal,
    /// 已是「你的」——终态且优于正式，不能再认（认了等于降级）
    AlreadyYours,
}

impl ApproveOutcome {
    pub fn edges_approved(&self) -> usize {
        match self {
            ApproveOutcome::Approved { edges } => *edges,
            _ => 0,
        }
    }
}

fn node_path(dir: &Path, title: &str) -> std::path::PathBuf {
    dir.join(format!("{}.md", title_to_filename(title)))
}

/// 认可一个节点：候选 → 正式，并把它连出去的边一起认了（core-design §3.3：
/// 「认可」是节点级 + 边级的同一个动作）。
///
/// 只动这个节点自己的边，不顺着边去认别人——那是另一个节点的事。
pub fn approve_node(dir: &Path, title: &str) -> Result<ApproveOutcome, NodeFileError> {
    let p = node_path(dir, title);
    if !p.exists() {
        return Err(NodeFileError(format!("找不到节点文件（title={title}）: {}", p.display())));
    }
    let md = fs::read_to_string(&p).map_err(|e| NodeFileError(format!("读 {} 失败: {e}", p.display())))?;
    let mut node = read_node(&md)?;

    match node.status.as_str() {
        STATUS_CANDIDATE => {}
        STATUS_FORMAL => return Ok(ApproveOutcome::AlreadyFormal),
        STATUS_YOURS => return Ok(ApproveOutcome::AlreadyYours),
        other => {
            return Err(NodeFileError(format!(
                "节点 {title} 的 status 是未知值「{other}」（只认 候选/正式/你的）"
            )))
        }
    }

    node.status = STATUS_FORMAL.to_string();
    let mut edges = 0;
    for e in &mut node.edges {
        if e.status == STATUS_CANDIDATE {
            e.status = STATUS_FORMAL.to_string();
            edges += 1;
        }
    }

    let out = write_node(&node)?;
    fs::write(&p, out).map_err(|e| NodeFileError(format!("写 {} 失败: {e}", p.display())))?;
    Ok(ApproveOutcome::Approved { edges })
}

/// 口述写回的结果。
#[derive(Debug, PartialEq, Eq)]
pub struct SpeakOutcome {
    /// 新陈述用的脚注 id（`{slug}-s{N}`，与陈述编号连排）
    pub footnote_id: String,
    /// 追加后节点的陈述总数
    pub statements: usize,
}

/// 口述：把用户**确认过**的话追加为一条 user 陈述，节点转「你的」（core-design §3.3）。
///
/// 与 approve 同两条硬约束：只走 read→改→write；动作幂等可重入。
/// 差异在语义：approve 改状态，speak 加内容——**append 不替换**，不销毁任何
/// 已有陈述。已定决策 #6 的「覆盖 + 旧段进历史」需要 per-statement 的目标 UI
/// （P1-2b），MVP 先保证「你的理解」进得了正文。
///
/// text 是用户在 UI 上确认过的最终文本（organize 只产草稿，不进这里）。
pub fn speak(dir: &Path, title: &str, text: &str, by: &str) -> Result<SpeakOutcome, NodeFileError> {
    // 一段一句：换行会把陈述行切成两半，reader 下次就把下半句当孤儿行——格式直接坏
    let text = text.trim();
    if text.is_empty() {
        return Err(NodeFileError("陈述不能为空".into()));
    }
    if text.contains('\n') {
        return Err(NodeFileError(
            "陈述不能含换行（一段一句；想分多条就分多次说）".into(),
        ));
    }
    if text.contains("[^") {
        return Err(NodeFileError(
            "陈述不能含 [^ （会跟脚注标记混，读者会拆错）".into(),
        ));
    }

    let p = node_path(dir, title);
    if !p.exists() {
        return Err(NodeFileError(format!("找不到节点文件（title={title}）: {}", p.display())));
    }
    let md = fs::read_to_string(&p).map_err(|e| NodeFileError(format!("读 {} 失败: {e}", p.display())))?;
    let mut node = read_node(&md)?;

    let at = now_shanghai();
    let base = slug(title);
    // 下一个陈述脚注编号：现存 {slug}-s{N} 的最大 N + 1；撞上已存在的 id（孤儿脚注
    // 会留这种坑）就继续往后让，绝不复用——复用 = 两条陈述共用一个脚注，依据全乱
    let mut n = node
        .statements
        .iter()
        .filter_map(|s| {
            s.footnote_id
                .strip_prefix(&format!("{base}-s"))
                .and_then(|v| v.parse::<usize>().ok())
        })
        .max()
        .unwrap_or(0)
        + 1;
    let mut fid = format!("{base}-s{n}");
    while node.footnotes.iter().any(|f| f.id == fid) {
        n += 1;
        fid = format!("{base}-s{n}");
    }

    node.statements.push(Statement {
        text: text.to_string(),
        footnote_id: fid.clone(),
    });
    node.footnotes.push(Footnote {
        id: fid.clone(),
        kind: Some(SourceKind::User),
        at: Some(at.clone()),
        by: Some(by.to_string()),
        text: format!("原话「{text}」"),
        citations: Vec::new(),
        history: Vec::new(),
    });
    node.built.push(BuiltEntry {
        by: "user".into(),
        model: None,
        at,
        via: "speak".into(),
        src: None,
    });
    // 「你的」是终态（§3.3）：候选/正式口述过都转过来；已是你的就继续追加，不报错
    node.status = STATUS_YOURS.to_string();

    let out = write_node(&node)?;
    fs::write(&p, out).map_err(|e| NodeFileError(format!("写 {} 失败: {e}", p.display())))?;
    Ok(SpeakOutcome {
        footnote_id: fid,
        statements: node.statements.len(),
    })
}

/// 替换写回的结果。
#[derive(Debug, PartialEq, Eq)]
pub enum ReplaceOutcome {
    /// 替换成功：旧段（连旧引文）进了历史，`old_kind` 是旧版本的来源
    Replaced { old_kind: SourceKind },
    /// 无操作：目标陈述已经是你的原话且文本相同（防重复提交/双击）
    AlreadyYours,
}

/// 替换：把节点里**某一条**陈述换成用户自己的话，旧段连旧引文一起进历史
/// （决策 #6，core-design §3.3「对话修订」）。与 speak 同两条硬约束
/// （read→改→write；不被重跑 extract 冲掉），差异在语义：speak 是 append，
/// replace 是**原位覆盖**——槽位（footnote id）不变，只换内容。
///
/// target 用 footnote_id 指认：陈述在文件里的身份就是它的脚注 id，index 会漂它不会。
///
/// 旧脚注的处置（「旧段进历史」的落地形状，task_plan D8）：
///   - 旧陈述文本 → 历史项 content，旧 kind/at 原样留痕；
///   - 旧引文 → 挂在该历史项上（`依据《file:line》` + 逐字 quote 一个字节不动，
///     可核对链条不断）；
///   - 旧脚注多条引文 → **每条引文各一条历史项**（内容相同）。格式层一个历史项
///     只挂一条引文，丢依据不可接受，宁可内容重复；
///   - 旧脚注无引文（ai_inferred）→ 一条无引文历史项；
///   - 旧脚注自带的历史 → 原样保留，新项追加在后面（「替换你的旧话」同路）。
///
/// text 是用户在 UI 上确认过的最终文本（organize 只产草稿，不进这里）——与 speak 同门。
pub fn replace(
    dir: &Path,
    title: &str,
    footnote_id: &str,
    text: &str,
    by: &str,
) -> Result<ReplaceOutcome, NodeFileError> {
    // 与 speak 同款校验：一段一句；换行会把陈述行切成两半，reader 下次就把
    // 下半句当孤儿行；[^ 会跟脚注标记混，读者会拆错
    let text = text.trim();
    if text.is_empty() {
        return Err(NodeFileError("陈述不能为空".into()));
    }
    if text.contains('\n') {
        return Err(NodeFileError(
            "陈述不能含换行（一段一句；想分多条就分多次说）".into(),
        ));
    }
    if text.contains("[^") {
        return Err(NodeFileError(
            "陈述不能含 [^ （会跟脚注标记混，读者会拆错）".into(),
        ));
    }

    let p = node_path(dir, title);
    if !p.exists() {
        return Err(NodeFileError(format!("找不到节点文件（title={title}）: {}", p.display())));
    }
    let md = fs::read_to_string(&p).map_err(|e| NodeFileError(format!("读 {} 失败: {e}", p.display())))?;
    let mut node = read_node(&md)?;

    // 目标陈述（id 指认）与它的脚注；reader 已保证陈述脚注必有 kind，这里再防一层
    let st_idx = node
        .statements
        .iter()
        .position(|s| s.footnote_id == footnote_id)
        .ok_or_else(|| {
            NodeFileError(format!("节点「{title}」里没有脚注为 [^{footnote_id}] 的陈述"))
        })?;
    let f_idx = node
        .footnotes
        .iter()
        .position(|f| f.id == footnote_id)
        .ok_or_else(|| NodeFileError(format!("脚注 [^{footnote_id}] 不存在（文件不完整）")))?;
    let old = &node.footnotes[f_idx];
    let old_kind = old.kind.ok_or_else(|| {
        NodeFileError(format!(
            "脚注 [^{footnote_id}] 没有 kind 首行（不是陈述脚注，不能替换）"
        ))
    })?;

    // 幂等：这条已经是你的原话、文本也没变 → 无操作（防重复提交/双击），
    // 与 approve 的 AlreadyFormal 同门——重复动作不该报错，也不该扰动文件
    if old_kind == SourceKind::User && node.statements[st_idx].text == text {
        return Ok(ReplaceOutcome::AlreadyYours);
    }

    let at = now_shanghai();
    // 旧脚注降级进历史：旧文本 + 旧引文（每条引文一条历史项，不丢依据）
    let old_at = old.at.clone().unwrap_or_else(|| at.clone());
    let old_text = node.statements[st_idx].text.clone();
    let mut history = old.history.clone();
    if old.citations.is_empty() {
        history.push(HistoryEntry {
            kind: old_kind,
            at: old_at.clone(),
            content: old_text.clone(),
            citation: None,
        });
    } else {
        for c in &old.citations {
            history.push(HistoryEntry {
                kind: old_kind,
                at: old_at.clone(),
                content: old_text.clone(),
                citation: Some(c.clone()),
            });
        }
    }

    // 新脚注：与 speak 同形（user · now · by + 原话），无引文
    node.footnotes[f_idx] = Footnote {
        id: footnote_id.to_string(),
        kind: Some(SourceKind::User),
        at: Some(at.clone()),
        by: Some(by.to_string()),
        text: format!("原话「{text}」"),
        citations: Vec::new(),
        history,
    };
    // 陈述原位替换，id 不变
    node.statements[st_idx].text = text.to_string();
    node.built.push(BuiltEntry {
        by: "user".into(),
        model: None,
        at,
        via: "replace".into(),
        src: None,
    });
    // 与 speak 一致：替换过就是终态「你的」
    node.status = STATUS_YOURS.to_string();

    let out = write_node(&node)?;
    fs::write(&p, out).map_err(|e| NodeFileError(format!("写 {} 失败: {e}", p.display())))?;
    Ok(ReplaceOutcome::Replaced { old_kind })
}
