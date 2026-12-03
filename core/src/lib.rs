/**
 * condense —— 凝结的后端库（Rust）
 *
 * 模块：
 *   repos      —— 多仓库：注册表/目录约定/切换（P2-4，D14）
 *   node_file  —— 节点文件（Markdown + 具名脚注）的读写与引文校验（P0-2）
 *   writeback  —— 用户动作（认可/口述）落到 md 的写入层（P1-3 地基）
 *   dialogue   —— 对话·费曼：节点上下文 + 教练/整理两份提示词 + 调模型（P1-2）
 *   compare    —— D20 摄入后比对报告：倒排召回候选 + 提案解析（质检台的数据源）
 *   extract    —— P0-3 图谱构建流水线：原材料 → 模型提取 → 同名合并 → 引文校验
 *   redundancy —— S165 陈述/关系冗余判定：关系里说清的，陈述不再抄一遍
 *   goals      —— D27 学习目标：目标 × 节点 → 记忆权重（3 核心 / 2 相关 / 1 了解）
 *   edge_types —— D21a 边类型受控词表（词表是数据，词表外类型进质检台提名）
 *   data_mgmt  —— 数据自助管理：归档式清空 / 导入原材料 / 概况盘点（P2-3，D11）
 *
 * **不在这个 crate 里的**：HTTP 服务（`desktop/src/server.rs`）、CLI（`desktop/src/main.rs`）。
 * 内核不认识前端——这是 S12 拆分立的规矩。
 *   yaml_mini  —— frontmatter 的 YAML 子集解析器（手写，零依赖）
 *   json_mini  —— 极简 JSON 解析器（手写，零依赖；读 P0-1 探针输出用）
 *   fsutil     —— 落盘的唯一入口：原子写（临时文件 + fsync + rename）
 *   obslog     —— 可观测日志：请求/模型调用/panic/前端上报落盘（手写，零依赖）
 *
 * 格式规范的唯一事实源是 docs/core-design.md §五；本库是它的可执行版本。
 */

pub mod compare;
pub mod data_mgmt;
pub mod dialogue;
pub mod repo_layout;
pub mod repos;
pub mod edge_types;
pub mod extract;
pub mod fsutil;
pub mod goals;
pub mod json_mini;
pub mod merge;
pub mod materials;
pub mod node_file;
pub mod obslog;
pub mod quiz;
pub mod redundancy;
pub mod session;
pub mod snapshot;
pub mod sync_guide;
pub mod sync_merge;
pub mod writeback;
pub mod yaml_mini;

pub use extract::ExtractProgress;
pub use repos::{ExtractProgressState, JobOutcome, JobState, Repo, RepoInfo, RepoRegistry};
pub use node_file::{
    read_node, validate_citations, write_node, BuiltEntry, Citation, CondenseNode, Edge, Footnote,
    HistoryEntry, NodeFileError, SourceKind, Statement, Srs, ValidateResult,
};
