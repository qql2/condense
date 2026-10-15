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

use crate::node_file::{read_node, title_to_filename, write_node, NodeFileError};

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
