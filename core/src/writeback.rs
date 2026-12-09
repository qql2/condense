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

use std::collections::BTreeMap;
use std::fs;
use std::path::Path;

use crate::extract::{normalize_name, now_shanghai, shanghai_in_hours, slug};
use crate::fsutil::atomic_write;
use crate::node_file::{
    read_node, title_to_filename, write_node, Actor, BuiltEntry, CondenseNode, Edge, Footnote,
    HistoryEntry, NodeFileError, SourceKind, Srs, Statement,
};

/* ────────────────── 写入串行锁 ────────────────── */

/// 进程内把所有「改节点」的动作串成一条线。
///
/// 为什么需要：服务是每请求一线程，而每个写动作都是「读 md → 改内存 → 写回」。
/// 两个请求同时改同一个节点（双击、重发、两个标签页）就是经典的 lost update：
/// 后写的覆盖先写的，先那次改的陈述/边凭空消失，而且两边都返回 200——
/// 成功提示是真的，改动却是假的。原子写（fsutil）只保证**单个文件**不写坏，
/// 保证不了「读到的还是不是刚才那个版本」。
///
/// 为什么是一把全局锁而不是按 title 分片：单人自用的工具，写操作是
/// 「一次认可 / 一次口述」这种低频动作，抢锁的概率可以忽略；
/// 分片锁要多维护一张 title → 锁的映射，还得处理 rename 期间换名，不值。
///
/// 覆盖不到的：另一个进程（比如 CLI 同时敲 condense approve）不在这把锁里。
/// 真有那天再换文件锁（flock），现在没有这个场景。
static NODE_WRITE: std::sync::Mutex<()> = std::sync::Mutex::new(());

/// 取写锁。锁被污染（曾有线程持锁时 panic）时照样拿回来——理由同 repos::lock_recover。
fn write_guard() -> std::sync::MutexGuard<'static, ()> {
    NODE_WRITE.lock().unwrap_or_else(|e| e.into_inner())
}

/* ────────────── S129 · 溯源：actor 作用域 + 唯一记账入口 ────────────── */

thread_local! {
    /// 当前写操作的发起方。None = 老调用路径（CLI / 单测 / 桌面端）没声明，
    /// 落盘时留空——不知道就写「不知道」，不猜。
    static OP_ACTOR: std::cell::Cell<Option<Actor>> =
        const { std::cell::Cell::new(None) };
}

/// RAII 作用域：内层 AI 写入结束后自动恢复外层 actor。
/// 只在边界（JNI `op` / AI 内部写入 / CLI）设置，writeback 的函数签名一概不动。
pub struct ActorGuard {
    prev: Option<Actor>,
}

impl Drop for ActorGuard {
    fn drop(&mut self) {
        OP_ACTOR.with(|c| c.set(self.prev));
    }
}

pub fn actor_scope(actor: Actor) -> ActorGuard {
    let prev = OP_ACTOR.with(|c| {
        let p = c.get();
        c.set(Some(actor));
        p
    });
    ActorGuard { prev }
}

/// frontmatter 是单行的流式 YAML：真换行会把文件写坏。
/// 审计快照用可见的 ` ⏎ ` 代替换行，语义不丢。
fn one_line(s: impl Into<String>) -> String {
    s.into().replace('\r', "").replace('\n', " ⏎ ")
}

/// 受控动作清单（S130）。所有 `built.via` 的取值都在这里登记。
///
/// 为什么需要：`via` 是自由字符串，新增动作时前端文案表、分析脚本、审计规则
/// 都可能不知道它存在。`Event::new` 在 debug 构建里断言，忘登记会在 `cargo test`
/// 当场炸——而不是等用户在界面上看到「未知动作」。
pub const KNOWN_VIAS: &[&str] = &[
    "extract",
    "extract_edge",
    // S165：提取时把「已由本节点关系说明覆盖」的陈述剔掉——那条陈述没进库，
    // 但账要留：before 记原文，after 记条数。界面文案待补（先原样显示 via）。
    "extract_dedup",
    "speak",
    "absorb",
    "reflow",
    "replace",
    "merge",
    "delete_stmt",
    "create_node",
    "delete_node",
    "delete_node_cascade",
    "move_stmt",
    "split_stmt",
    "rename",
    "rename_cascade",
    "add_edge",
    "remove_edge",
    "edit_edge",
    "approve",
    "revoke_source",
    "revoke_edges",
    "import_node",
    // S203：补/改别名。别名是隐式提及（S202）的匹配源，也是检索的另一种入口。
    "alias",
    "sync_merge",
];

/// 一条构建事件。**所有**写盘动作只能经它记账。
///
/// 以前每个函数各自 `built.push(BuiltEntry { … })`，于是 approve、改名级联、导入、
/// 冲突合并陆续漏记——本次自检八条缺口里六条是这个成因。收敛到一个入口后，
/// 新增写路径想不留痕都难：不调 Event 就写不出 built。
pub struct Event {
    by: String,
    via: String,
    at: String,
    src: Option<String>,
    targets: Vec<String>,
    model: Option<String>,
    before: Option<String>,
    after: Option<String>,
    actor: Option<Actor>,
}

impl Event {
    pub fn new(by: &str, via: &str) -> Self {
        debug_assert!(
            KNOWN_VIAS.contains(&via),
            "未登记的 via「{via}」：先加进 KNOWN_VIAS，再补前端文案"
        );
        Self {
            by: by.to_string(),
            via: via.to_string(),
            at: now_shanghai(),
            src: None,
            targets: Vec::new(),
            model: None,
            before: None,
            after: None,
            actor: OP_ACTOR.with(|c| c.get()),
        }
    }
    /// 与陈述脚注共用一个时间戳，避免「脚注 10:01 / 事件 10:02」这类假差异。
    pub fn at(mut self, at: &str) -> Self {
        self.at = at.to_string();
        self
    }
    pub fn src(mut self, s: impl Into<String>) -> Self {
        self.src = Some(one_line(s));
        self
    }
    pub fn src_opt(mut self, s: Option<String>) -> Self {
        self.src = s.map(one_line);
        self
    }
    pub fn targets(mut self, t: Vec<String>) -> Self {
        self.targets = t;
        self
    }
    pub fn target(mut self, id: &str) -> Self {
        self.targets.push(id.to_string());
        self
    }
    pub fn model(mut self, m: impl Into<String>) -> Self {
        self.model = Some(m.into());
        self
    }
    pub fn before(mut self, s: impl Into<String>) -> Self {
        self.before = Some(one_line(s));
        self
    }
    pub fn after(mut self, s: impl Into<String>) -> Self {
        self.after = Some(one_line(s));
        self
    }
    pub fn actor(mut self, a: Actor) -> Self {
        self.actor = Some(a);
        self
    }
    pub fn entry(self) -> BuiltEntry {
        BuiltEntry {
            by: self.by,
            model: self.model,
            at: self.at,
            via: self.via,
            src: self.src,
            targets: self.targets,
            actor: self.actor,
            before: self.before,
            after: self.after,
        }
    }
    pub fn push(self, node: &mut CondenseNode) {
        node.built.push(self.entry());
    }
}

/// 边没有 `kind` 首行，历史项得知道「被换掉的旧说明是谁写的」：
/// 从这条边最早一条 built 事件的 actor 推断；老数据没有 actor 时沿用以前融合分支的口径。
fn edge_history_kind(node: &CondenseNode, note_id: &str) -> SourceKind {
    match node
        .built
        .iter()
        .find(|b| b.targets.iter().any(|t| t == note_id))
        .and_then(|b| b.actor)
    {
        Some(Actor::Ai) => SourceKind::AiWritten,
        Some(Actor::User) => SourceKind::User,
        None => SourceKind::AiWritten,
    }
}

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
    let _write = write_guard();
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
    let mut targets = Vec::new();
    for e in &mut node.edges {
        if e.status == STATUS_CANDIDATE {
            e.status = STATUS_FORMAL.to_string();
            // S129：认可把节点与它连出去的关系一起转正。以前这一动作在盘上零留痕，
            // 「谁在什么时候认可了这条关系」查不到；现在把边 note_id 写进 targets。
            targets.push(e.note_id.clone());
            edges += 1;
        }
    }
    Event::new("你", "approve")
        .targets(targets)
        .before(STATUS_CANDIDATE)
        .after(STATUS_FORMAL)
        .actor(Actor::User)
        .push(&mut node);

    let out = write_node(&node)?;
    atomic_write(&p, out).map_err(|e| NodeFileError(format!("写 {} 失败: {e}", p.display())))?;
    Ok(ApproveOutcome::Approved { edges })
}

/// 导入一份外部节点文件，返回写入后的 title（S130 从 JNI 层下沉）。
///
/// 为什么在内核：这是「读 md → 解析 → 追加导入事件 → 写盘」的完整业务。
/// 放封装层会让 PC 端无法复用，core 测试也覆盖不到；JNI 只该做参数转换。
///
/// 代价：`write_node` 会把非 canonical 的外部 md 规范化（语义不变，空行/缩进可能重排）。
/// 换来的是「谁在什么时候把这份东西带进来」在盘上可查。
pub fn import_node(dir: &Path, text: &str, by: &str) -> Result<String, NodeFileError> {
    let _write = write_guard();
    let mut node = read_node(text)?;
    if node.title.trim().is_empty() {
        return Err(NodeFileError("没有 title".into()));
    }
    let target = node_path(dir, &node.title);
    if target.exists() {
        return Err(NodeFileError(format!("已有同名节点「{}」", node.title)));
    }
    let title = node.title.clone();
    Event::new(by, "import_node")
        .after(&title)
        .src(format!("外部文件 · {title}"))
        .actor(Actor::User)
        .push(&mut node);
    let out = write_node(&node)?;
    atomic_write(&target, out)
        .map_err(|e| NodeFileError(format!("写 {} 失败: {e}", target.display())))?;
    Ok(title)
}

/// 读一个节点文件的**原文**（S204）。
///
/// 跨库复制要先拿到源文件的字节，而「标题 → 文件名」的转义规则只有内核这一处
/// （`title_to_filename`）。Kotlin 侧自己拼一遍，遇到 `:`、`/`、控制字符这些转义就会指错文件。
pub fn node_markdown(dir: &Path, title: &str) -> Result<String, NodeFileError> {
    let p = node_path(dir, title);
    if !p.exists() {
        return Err(NodeFileError(format!("找不到节点文件（title={title}）: {}", p.display())));
    }
    fs::read_to_string(&p).map_err(|e| NodeFileError(format!("读 {} 失败: {e}", p.display())))
}

/// 给节点补别名（S203），返回写盘后的完整别名表。
///
/// **并集而不是覆盖**：节点上除了用户/AI 补的别名，还有提取时自动收进来的旧名（D20，
/// 改名时旧名自动进 aliases）。用覆盖语义会把那一批静默删掉——而那些旧名正是别处
/// 检索/引用这个节点时用的词。所以这里只增不减；要删别名是另一个动作（还没做）。
///
/// 与标题相同的词、空白词、重复词（大小写不敏感）一律跳过。没有新增时不写盘，
/// 免得给「什么都没改」的确认卡留一条假账。
pub fn set_aliases(
    dir: &Path,
    title: &str,
    aliases: &[String],
    by: &str,
) -> Result<Vec<String>, NodeFileError> {
    let _write = write_guard();
    let p = node_path(dir, title);
    if !p.exists() {
        return Err(NodeFileError(format!("找不到节点文件（title={title}）: {}", p.display())));
    }
    let md = fs::read_to_string(&p)
        .map_err(|e| NodeFileError(format!("读 {} 失败: {e}", p.display())))?;
    let mut node = read_node(&md)?;
    let before = node.aliases.len();
    for raw in aliases {
        let a = raw.trim();
        if a.is_empty() || a == node.title {
            continue;
        }
        let key = a.to_lowercase();
        if node.aliases.iter().any(|x| x.to_lowercase() == key) {
            continue;
        }
        node.aliases.push(a.to_string());
    }
    if node.aliases.len() != before {
        Event::new(by, "alias")
            .after(&node.title)
            .src("补别名")
            .push(&mut node);
        let out = write_node(&node)?;
        atomic_write(&p, out).map_err(|e| NodeFileError(format!("写 {} 失败: {e}", p.display())))?;
    }
    Ok(node.aliases.clone())
}

/// 口述写回的结果。
#[derive(Debug, PartialEq, Eq)]
pub struct SpeakOutcome {
    /// 新陈述用的脚注 id（`{slug}-s{N}`，与陈述编号连排）
    pub footnote_id: String,
    /// 追加后节点的陈述总数
    pub statements: usize,
}

/// 脚注正文：`问「…」` 一行 + `原话「…」` 一行（S74）。
///
/// 问句**必须排在前面**：复习卡的折叠态取的是脚注文本的**第一行**
/// （`ReviewScreen.ReviewItemCard` 那句 `lineSequence().firstOrNull()`），
/// 排在后面等于没有。`node_file::question_of` 是全行扫描，但它不是唯一读者。
///
/// 换行与 `」` 要清掉：脚注正文是**按行**解析的自由文本，问句里夹一个换行
/// 会把一行拆成两行，夹一个 `」` 会提前结束匹配（用户从模型那里复制来的问句里
/// 这两种都可能出现）。
fn footnote_text(question: Option<&str>, text: &str) -> String {
    let q = question
        .map(str::trim)
        .filter(|q| !q.is_empty())
        .map(|q| q.replace(['\n', '\r'], " ").replace('」', "』"))
        .map(|q| q.trim().to_string());
    match q {
        Some(q) if !q.is_empty() => format!("问「{q}」\n原话「{text}」"),
        _ => format!("原话「{text}」"),
    }
}

/// 陈述原文入正文（不带问句的旧入口）。PC 端 `/api/speak` 走这条，行为逐字节不变。
pub fn speak(dir: &Path, title: &str, text: &str, by: &str) -> Result<SpeakOutcome, NodeFileError> {
    speak_q(dir, title, text, None, by)
}

/// 口述：把用户**确认过**的话追加为一条 user 陈述，节点转「你的」（core-design §3.3）。
///
/// `question` 是这条陈述的复习问句（S74）——**必须和陈述一起进来**，不能事后补：
/// 复习卡片折叠态露的就是这一句（`node_file::question_of` 读脚注里的 `问「…」` 行）。
/// 没有它，这条陈述在复习时只能显示「这条没有问句，展开自己核对」，等于把答案
/// 直接摊在题目上。extract 早就这么写了（D22），speak 之前一直漏。
///
/// 与 approve 同两条硬约束：只走 read→改→write；动作幂等可重入。
/// 差异在语义：approve 改状态，speak 加内容——**append 不替换**，不销毁任何
/// 已有陈述。已定决策 #6 的「覆盖 + 旧段进历史」需要 per-statement 的目标 UI
/// （P1-2b），MVP 先保证「你的理解」进得了正文。
///
/// text 是用户在 UI 上确认过的最终文本（organize 只产草稿，不进这里）。
pub fn speak_q(
    dir: &Path,
    title: &str,
    text: &str,
    question: Option<&str>,
    by: &str,
) -> Result<SpeakOutcome, NodeFileError> {
    let _write = write_guard();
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

    // 幂等：正文里已有**逐字相同**的 user 陈述 → 无操作，返回 statements=0。
    //
    // 上一行注释一直写着「动作幂等可重入」，但实现从来没检查过——探针一测就露了：
    // 同一句话连说两遍会多出一条陈述。Web 端那句「这句已经入过正文了（无操作）」
    // 因为这条检查不存在，从来没被触发过。
    //
    // 只认「逐字相同 + kind 是 user」：换句话表达同一个意思应当都保留（那是两次思考），
    // 重复点击/重放才该无操作。
    if let Some(existing) = node.statements.iter().find(|x| x.text == text) {
        let is_user = node
            .footnotes
            .iter()
            .any(|f| f.id == existing.footnote_id && f.kind == Some(SourceKind::User));
        if is_user {
            return Ok(SpeakOutcome {
                footnote_id: existing.footnote_id.clone(),
                statements: 0,
            });
        }
    }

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
        text: footnote_text(question, text),
        citations: Vec::new(),
        history: Vec::new(),
    });
    // 落款用调用方给的 by（可能是 me / qql1 / 模型名）；S129 之前这里硬编码 "user"，
    // 同一份数据两个落款，built 里查不到口述是谁说的。
    Event::new(by, "speak").at(&at).target(&fid).push(&mut node);
    // 「你的」是终态（§3.3）：候选/正式口述过都转过来；已是你的就继续追加，不报错
    node.status = STATUS_YOURS.to_string();

    let out = write_node(&node)?;
    atomic_write(&p, out).map_err(|e| NodeFileError(format!("写 {} 失败: {e}", p.display())))?;
    Ok(SpeakOutcome {
        footnote_id: fid,
        statements: node.statements.len(),
    })
}

/// 口述去重（吸收）的结果。
#[derive(Debug, PartialEq, Eq)]
pub enum AbsorbOutcome {
    /// 真的吸收了
    Absorbed {
        /// 新陈述用的脚注 id
        footnote_id: String,
        /// 吸收后节点的陈述总数
        statements: usize,
        /// 被并进来的旧陈述条数
        absorbed: usize,
    },
    /// 无操作：这几条早就不在正文里了，而正文里已经有同样的话
    /// （双击 / 重发 / 用户切页回来又点了一次）
    AlreadyAbsorbed,
}

/// 口述去重（v0.9.37）：用户的这段理解**覆盖**了 N 条已有陈述——
/// 新陈述进正文占住第一条旧陈述的位置，那 N 条从正文离场，
/// 它们各自**连同自己的构建历史**挂成新陈述历史树里的子树（depth ≥ 1）。
///
/// 与 speak / replace 的分工：
///   - speak   = 纯追加，什么都不销毁（旧行为，仍然保留）；
///   - replace = 原位覆盖**一条**，旧段进历史（「用我的话说」走它）；
///   - absorb  = 追加一条 + 吸收**多条**，被吸收者的历史一并接过来（本条）。
///
/// 为什么新陈述是 `User` 而不是 `Fused`：`Fused` 的语义是「LLM 起草的融合稿，
/// 用户还没认可」（见 replace 的 merged_from 分支，它会顺手把节点打回候选）。
/// 这里正相反——话是用户自己说的，已经算认可，节点该转「你的」。
/// 可追溯性由历史树承担，不需要靠 kind 表达。
///
/// 边界：只吸收**同节点**的陈述。跨节点归并走 compare::apply_merge（质检台那条路），
/// 它还要连带处理「旧节点只剩这一条就连节点删」，两者的清理规则不同，不能混。
pub fn absorb(
    dir: &Path,
    title: &str,
    text: &str,
    absorbs: &[String],
    by: &str,
) -> Result<AbsorbOutcome, NodeFileError> {
    absorb_q(dir, title, text, None, absorbs, by)
}

/// 带复习问句的吸收（S74）。`question` 语义与 [speak_q] 完全相同——
/// 吸收后的新陈述同样是复习里的一条，没问句就等于没题目。
pub fn absorb_q(
    dir: &Path,
    title: &str,
    text: &str,
    question: Option<&str>,
    absorbs: &[String],
    by: &str,
) -> Result<AbsorbOutcome, NodeFileError> {
    let _write = write_guard();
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
    if absorbs.is_empty() {
        return Err(NodeFileError("没说要吸收哪几条".into()));
    }

    let p = node_path(dir, title);
    if !p.exists() {
        return Err(NodeFileError(format!("找不到节点文件（title={title}）: {}", p.display())));
    }
    let md = fs::read_to_string(&p).map_err(|e| NodeFileError(format!("读 {} 失败: {e}", p.display())))?;
    let mut node = read_node(&md)?;

    // 去重保序：同一 id 说两遍不该被吸收两次
    let mut ids: Vec<String> = Vec::new();
    for id in absorbs {
        if !ids.iter().any(|x| x == id) {
            ids.push(id.clone());
        }
    }

    // 幂等：一条都不在了、但正文里已经有同样的话 = 上一轮吸收过了（双击/重发）。
    // 不该报错——重复动作无操作，与 approve 的 AlreadyFormal 同门。
    let gone: Vec<&String> = ids
        .iter()
        .filter(|id| !node.statements.iter().any(|s| &s.footnote_id == *id))
        .collect();
    if gone.len() == ids.len() {
        if node.statements.iter().any(|s| s.text == text) {
            return Ok(AbsorbOutcome::AlreadyAbsorbed);
        }
        return Err(NodeFileError(format!(
            "这几条陈述已经不在正文里了（可能刚被别处改过），刷新后再试：{}",
            gone.iter().map(|s| format!("[^{s}]")).collect::<Vec<_>>().join("、")
        )));
    }
    if let Some(id) = gone.first() {
        return Err(NodeFileError(format!(
            "陈述 [^{id}] 已经不在正文里了（可能刚被别处改过），刷新后再试"
        )));
    }

    let at = now_shanghai();
    // 新陈述站在第一条被吸收陈述的位置上：正文阅读顺序不变，
    // 否则「替代那三条」的话会跳到末尾，读起来像是又追加了一条（正是要治的毛病）。
    let first_idx = node
        .statements
        .iter()
        .position(|s| ids.iter().any(|id| *id == s.footnote_id))
        .unwrap_or(node.statements.len());

    // 子树：被吸收陈述自己 (depth 1) + 它自己的历史整体下移一层。
    // 多引文的旧脚注 → 每条引文一条（沿用 replace 的约定：宁可内容重复，也不丢依据）。
    let mut history: Vec<HistoryEntry> = Vec::new();
    for id in &ids {
        let st_text = node
            .statements
            .iter()
            .find(|s| &s.footnote_id == id)
            .map(|s| s.text.clone())
            .unwrap_or_default();
        let f = node
            .footnotes
            .iter()
            .find(|f| &f.id == id)
            .ok_or_else(|| NodeFileError(format!("陈述 [^{id}] 的脚注不存在（文件不完整）")))?;
        let kind = f
            .kind
            .ok_or_else(|| NodeFileError(format!("脚注 [^{id}] 没有 kind 首行（不是陈述脚注）")))?;
        let old_at = f.at.clone().unwrap_or_else(|| at.clone());
        if f.citations.is_empty() {
            history.push(HistoryEntry {
                kind,
                at: old_at.clone(),
                content: st_text.clone(),
                citation: None,
                depth: 1,
            });
        } else {
            for c in &f.citations {
                history.push(HistoryEntry {
                    kind,
                    at: old_at.clone(),
                    content: st_text.clone(),
                    citation: Some(c.clone()),
                    depth: 1,
                });
            }
        }
        for h in &f.history {
            // +2 而不是 +1：根这一层是「被吸收的那条陈述」，它自己的旧版本属于
            // **根的下一层**。若只 +1，旧版本会跟根同级，读起来像「同时吸了两条」。
            let mut sub = h.clone();
            sub.depth = sub.depth.saturating_add(2);
            history.push(sub);
        }
    }
    // 收尾归一：写出的树必须是**没有跳级**的（每条最多比上一条深 1 层），
    // 否则 reader 解析时会夹一次、再写出来的字节就跟磁盘上的不一样了
    // ——「写→读→写逐字节相等」是这个项目的硬约束，不能靠运气。
    let mut prev = 0u8;
    for h in history.iter_mut() {
        h.depth = h.depth.min(prev + 1);
        prev = h.depth;
    }
    let absorbed = ids.len();

    // 旧陈述离场：正文、脚注、陈述级排期三处一起清。
    // built.targets 不动——那是历史事件，改写它等于篡改审计记录。
    node.statements.retain(|s| !ids.iter().any(|id| *id == s.footnote_id));
    node.footnotes.retain(|f| !ids.iter().any(|id| *id == f.id));
    for id in &ids {
        node.srs_stmt.remove(id);
    }

    // 新陈述的脚注 id：沿用 speak 的取号规则（最大 N + 1，撞上就继续往后让）
    let base = slug(title);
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

    node.statements.insert(
        first_idx.min(node.statements.len()),
        Statement { text: text.to_string(), footnote_id: fid.clone() },
    );
    node.footnotes.push(Footnote {
        id: fid.clone(),
        kind: Some(SourceKind::User),
        at: Some(at.clone()),
        by: Some(by.to_string()),
        text: footnote_text(question, text),
        citations: Vec::new(),
        history,
    });
    // via=absorb：构建链里一眼看出「这条是归并来的，并了谁」
    Event::new(by, "absorb")
        .at(&at)
        .target(&fid)
        .src(format!(
            "并入{}",
            ids.iter().map(|i| format!("[^{i}]")).collect::<Vec<_>>().join("、")
        ))
        .push(&mut node);
    node.status = STATUS_YOURS.to_string();

    let out = write_node(&node)?;
    atomic_write(&p, out).map_err(|e| NodeFileError(format!("写 {} 失败: {e}", p.display())))?;
    Ok(AbsorbOutcome::Absorbed {
        footnote_id: fid,
        statements: node.statements.len(),
        absorbed,
    })
}

/// 外部讨论回流（qql2 2026-10-21）：用户在外部大模型讨论完，把结论粘回对话框，
/// 系统 AI 提炼成提案、用户确认后从这里落盘。
/// kind=ai_written（AI 起草，用户审核带回来的）；built via="reflow" 留痕，
/// src 记「外部讨论总结」——构建链里能看出这条陈述是从外部讨论带回来的。
/// 与 speak 同款硬约束：一段一句、不含 [^、read→改→write；**不改节点状态**
/// （候选节点加了外部结论仍是候选，认可节奏归用户）。
pub fn add_stmt_reflow(
    dir: &Path,
    title: &str,
    text: &str,
    by: &str,
    src_note: &str,
) -> Result<String, NodeFileError> {
    let _write = write_guard();
    let text = text.trim();
    if text.is_empty() {
        return Err(NodeFileError("陈述不能为空".into()));
    }
    if text.contains('\n') {
        return Err(NodeFileError("陈述不能含换行（一段一句；想分多条就提多个提案）".into()));
    }
    if text.contains("[^") {
        return Err(NodeFileError("陈述不能含 [^".into()));
    }
    let p = node_path(dir, title);
    if !p.exists() {
        return Err(NodeFileError(format!("找不到节点文件（title={title}）: {}", p.display())));
    }
    let md = fs::read_to_string(&p).map_err(|e| NodeFileError(format!("读 {} 失败: {e}", p.display())))?;
    let mut node = read_node(&md)?;

    let at = now_shanghai();
    let base = slug(title);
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
        kind: Some(SourceKind::AiWritten),
        at: Some(at.clone()),
        by: Some(by.to_string()),
        text: format!("来自外部讨论总结：{src_note}"),
        citations: Vec::new(),
        history: Vec::new(),
    });
    Event::new(by, "reflow")
        .at(&at)
        .target(&fid)
        .src(src_note.to_string())
        .push(&mut node);

    let out = write_node(&node)?;
    atomic_write(&p, out).map_err(|e| NodeFileError(format!("写 {} 失败: {e}", p.display())))?;
    Ok(fid)
}

/// 替换写回的结果。
#[derive(Debug, PartialEq, Eq)]
pub enum ReplaceOutcome {
    /// 替换成功：旧段（连旧引文）进了历史，`old_kind` 是旧版本的来源
    Replaced { old_kind: SourceKind },
    /// 无操作：目标陈述已经是你的原话且文本相同（防重复提交/双击）
    AlreadyYours,
}

/// 融合来源（D20 融合历史·A 最小方案，qql2 2026-10-20 拍板）：
/// replace 时声明「新内容融合自哪些陈述」，built 写 via=merge 事件可追溯。
/// text（可选）= 来源原句快照——执行融合会删掉旧条，指针留着但原句已不在
/// 图谱，快照进 src 才能永远列出来（qql2：两句原文都要摆出来）。
#[derive(Debug, Clone)]
pub struct MergeRef {
    pub node: String,
    pub footnote_id: String,
    pub text: Option<String>,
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
///
/// merged_from（可选，D20 融合历史 A 方案，qql2 2026-10-20 拍板）：带上就是
/// 「融合」语义——built 记 via=merge，src 记「融合自『节点』[^脚注]…」（多来源
/// 顿号连接）。不带则维持 via=replace（普通替换），老调用方零感知。
/// B 方案（被并入侧写痕 + 质检台历史区）暂不做；『』[^] 模式先按可解析留好。
pub fn replace(
    dir: &Path,
    title: &str,
    footnote_id: &str,
    text: &str,
    by: &str,
    merged_from: Option<&[MergeRef]>,
) -> Result<ReplaceOutcome, NodeFileError> {
    let _write = write_guard();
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

    // 幂等：这条已经是你的原话/融合稿、文本也没变 → 无操作（防重复提交/双击），
    // 与 approve 的 AlreadyFormal 同门——重复动作不该报错，也不该扰动文件
    if matches!(old_kind, SourceKind::User | SourceKind::Fused) && node.statements[st_idx].text == text {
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
            depth: 0,
        });
    } else {
        for c in &old.citations {
            history.push(HistoryEntry {
                kind: old_kind,
                at: old_at.clone(),
                content: old_text.clone(),
                citation: Some(c.clone()),
                depth: 0,
            });
        }
    }

    // 新脚注：与 speak 同形（user · now · by + 原话），无引文。
    // 融合语义（D20 融合历史，qql2 拍板）：kind=Fused（徽章常驻）+ text 记
    // 归并稿——认可（approve）只转正节点，kind 不动，来源看构建链
    let is_merge = merged_from.map(|m| !m.is_empty()).unwrap_or(false);
    node.footnotes[f_idx] = Footnote {
        id: footnote_id.to_string(),
        kind: Some(if is_merge { SourceKind::Fused } else { SourceKind::User }),
        at: Some(at.clone()),
        by: Some(by.to_string()),
        text: if is_merge { format!("融合「{text}」") } else { format!("原话「{text}」") },
        citations: Vec::new(),
        history,
    };
    // 陈述原位替换，id 不变
    node.statements[st_idx].text = text.to_string();
    // via/src 按融合语义分支：merged_from 非空 → via=merge + src 记来源
    // （『』[^] 模式，将来 B 方案可解析成跳转）；空 → 普通替换，老样子
    let (via, src) = match merged_from {
        Some(refs) if !refs.is_empty() => {
            let from = refs
                .iter()
                .map(|r| match &r.text {
                    Some(t) => format!("『{}』[^{}]：{}", r.node, r.footnote_id, t),
                    None => format!("『{}』[^{}]", r.node, r.footnote_id),
                })
                .collect::<Vec<_>>()
                .join("、");
            ("merge".to_string(), Some(format!("融合自{from}")))
        }
        _ => ("replace".to_string(), None),
    };
    Event::new(by, &via)
        .at(&at)
        .target(footnote_id)
        .src_opt(src)
        .push(&mut node);
    // 状态：普通替换过就是终态「你的」（与 speak 一致）；融合是新材料归并——
    // 内容回候选待审（qql2 拍板：用户再次认可才转正），认可走 approve
    node.status = if is_merge { STATUS_CANDIDATE.to_string() } else { STATUS_YOURS.to_string() };

    let out = write_node(&node)?;
    atomic_write(&p, out).map_err(|e| NodeFileError(format!("写 {} 失败: {e}", p.display())))?;
    Ok(ReplaceOutcome::Replaced { old_kind })
}

/// 删除陈述（D15，qql2 2026-10-17）：陈述行 + 它的脚注块一起删，不留孤儿脚注。
/// 规则：
///   - 节点至少保留一条陈述（全删了节点就空了；删节点是另一个操作，还没做）
///   - status 不动（改内容是改内容，认可是认可——与 P1-5 边编辑同一条）
///   - built 记 {via: delete_stmt, src: 脚注id}（留痕；删掉的内容 git 里有底，图谱也可由缓存再生）
///   - via_ai=true 时拒绝删 user 陈述：学生自己的话 AI 不碰（手动删除不受限——数据是用户自己的）
/// 返回被删陈述的 kind（UI 提示用）。
pub fn delete_stmt(
    dir: &Path,
    title: &str,
    footnote_id: &str,
    by: &str,
    via_ai: bool,
) -> Result<SourceKind, NodeFileError> {
    let _write = write_guard();
    let p = node_path(dir, title);
    if !p.exists() {
        return Err(NodeFileError(format!(
            "找不到节点文件（title={title}）: {}",
            p.display()
        )));
    }
    let md = fs::read_to_string(&p).map_err(|e| NodeFileError(format!("读 {} 失败: {e}", p.display())))?;
    let mut node = read_node(&md)?;

    if node.statements.len() <= 1 {
        return Err(NodeFileError(
            "节点至少要保留一条陈述；想清空整个节点请用「清空工作数据」重建".into(),
        ));
    }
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
    let kind = node.footnotes[f_idx].kind.ok_or_else(|| {
        NodeFileError(format!(
            "脚注 [^{footnote_id}] 没有 kind 首行（不是陈述脚注，不能删）"
        ))
    })?;
    if via_ai && kind == SourceKind::User {
        return Err(NodeFileError(
            "这是你自己的话，AI 不替你删；确要删请用陈述旁的「删」按钮自己来".into(),
        ));
    }

    // S129：删掉的内容必须留在盘上。以前只记脚注 id，靠「git 里有底」兜，
    // 但手机端并不逐次提交——那条兜底在真机上不存在。
    let removed_text = format!(
        "{}｜脚注：{}",
        node.statements[st_idx].text,
        node.footnotes[f_idx].text
    );
    node.statements.remove(st_idx);
    node.footnotes.remove(f_idx);
    Event::new(by, "delete_stmt")
        .target(footnote_id)
        .src(footnote_id)
        .before(removed_text)
        .push(&mut node);

    let out = write_node(&node)?;
    atomic_write(&p, out).map_err(|e| NodeFileError(format!("写 {} 失败: {e}", p.display())))?;
    Ok(kind)
}

/* ───── 结构操作四件套（D16，AI 提案专用）───── */

/// 新建空候选节点。空陈述是合法状态（学生以后往里说、或让 AI 挪陈述进来）。
/// 同名（净化后同文件）已存在 → 拒绝。
pub fn create_node(dir: &Path, title: &str, by: &str) -> Result<String, NodeFileError> {
    let _write = write_guard();
    let title = title.trim();
    if title.is_empty() {
        return Err(NodeFileError("节点名不能为空".into()));
    }
    let p = node_path(dir, title);
    if p.exists() {
        return Err(NodeFileError(format!(
            "节点「{title}」已存在（同名或净化后同文件）"
        )));
    }
    let node = CondenseNode {
        title: title.to_string(),
        status: STATUS_CANDIDATE.to_string(),
        srs: Srs::fresh(),
        aliases: Vec::new(),
        srs_stmt: BTreeMap::new(),
        srs_edge: BTreeMap::new(),
        edges: vec![],
        built: vec![Event::new(by, "create_node").entry()],
        statements: vec![],
        footnotes: vec![],
    };
    let out = write_node(&node)?;
    atomic_write(&p, out).map_err(|e| NodeFileError(format!("写 {} 失败: {e}", p.display())))?;
    Ok(title.to_string())
}

/// 删除整个节点：文件删掉 + 全图指向它的边连带清理（边的说明脚注一起清，不留孤儿）。
/// 节点里有学生自己的话（user 陈述）→ 拒绝：AI 不碰学生的话，先挪走或用清空。
/// 返回清理掉的「别的节点指向它」的边数。
pub fn delete_node(dir: &Path, title: &str, by: &str) -> Result<usize, NodeFileError> {
    let _write = write_guard();
    let p = node_path(dir, title);
    if !p.exists() {
        return Err(NodeFileError(format!(
            "找不到节点文件（title={title}）: {}",
            p.display()
        )));
    }
    let md = fs::read_to_string(&p).map_err(|e| NodeFileError(format!("读 {} 失败: {e}", p.display())))?;
    let node = read_node(&md)?;
    if node.footnotes.iter().any(|f| f.kind == Some(SourceKind::User)) {
        return Err(NodeFileError(
            "节点里有你自己的话（user 陈述），AI 不删；先把它们挪到别的节点，或用「清空工作数据」".into(),
        ));
    }
    let mut cleaned = 0usize;
    let entries =
        fs::read_dir(dir).map_err(|e| NodeFileError(format!("读 {} 失败: {e}", dir.display())))?;
    for e in entries {
        let ep = match e {
            Ok(e) => e.path(),
            Err(_) => continue,
        };
        if ep.extension().map_or(true, |x| x != "md") || ep == p {
            continue;
        }
        let m = match fs::read_to_string(&ep) {
            Ok(m) => m,
            Err(_) => continue,
        };
        let mut other = match read_node(&m) {
            Ok(n) => n,
            Err(_) => continue, // 手改坏的文件不挡路，质检台看得见
        };
        let removed_notes: Vec<String> = other
            .edges
            .iter()
            .filter(|e| e.to == title)
            .map(|e| e.note_id.clone())
            .collect();
        if removed_notes.is_empty() {
            continue;
        }
        other.edges.retain(|e| e.to != title);
        other.footnotes.retain(|f| !removed_notes.contains(&f.id));
        Event::new(by, "delete_node_cascade")
            .targets(removed_notes.clone())
            .src(title)
            .push(&mut other);
        let out = write_node(&other)?;
        atomic_write(&ep, out).map_err(|e| NodeFileError(format!("写 {} 失败: {e}", ep.display())))?;
        cleaned += removed_notes.len();
    }
    fs::remove_file(&p).map_err(|e| NodeFileError(format!("删 {} 失败: {e}", p.display())))?;
    Ok(cleaned)
}

/// 挪陈述：从 from 摘出（陈述行 + 脚注块原样），挂到已存在的 to。
/// 脚注 id 不变（稳定标识，D2），依据引文与历史原样带走——可核对链不断。
/// 学生自己的话可以挪（内容原样保留，不是删除）。源节点至少留一条陈述。
pub fn move_stmt(
    dir: &Path,
    from: &str,
    footnote_id: &str,
    to: &str,
    by: &str,
) -> Result<SourceKind, NodeFileError> {
    let _write = write_guard();
    if from == to {
        return Err(NodeFileError("源节点和目标节点是同一个".into()));
    }
    let pf = node_path(dir, from);
    if !pf.exists() {
        return Err(NodeFileError(format!(
            "找不到节点文件（title={from}）: {}",
            pf.display()
        )));
    }
    let pt = node_path(dir, to);
    if !pt.exists() {
        return Err(NodeFileError(format!(
            "目标节点「{to}」不存在（可先让 AI 建一个）"
        )));
    }
    let md = fs::read_to_string(&pf).map_err(|e| NodeFileError(format!("读 {} 失败: {e}", pf.display())))?;
    let mut src = read_node(&md)?;
    if src.statements.len() <= 1 {
        return Err(NodeFileError("源节点至少要保留一条陈述".into()));
    }
    let st_idx = src
        .statements
        .iter()
        .position(|s| s.footnote_id == footnote_id)
        .ok_or_else(|| {
            NodeFileError(format!("节点「{from}」里没有脚注为 [^{footnote_id}] 的陈述"))
        })?;
    let f_idx = src
        .footnotes
        .iter()
        .position(|f| f.id == footnote_id)
        .ok_or_else(|| NodeFileError(format!("脚注 [^{footnote_id}] 不存在（文件不完整）")))?;
    if src.footnotes[f_idx].kind.is_none() {
        return Err(NodeFileError(format!(
            "脚注 [^{footnote_id}] 没有 kind 首行（不是陈述脚注，不能挪）"
        )));
    }
    let st = src.statements.remove(st_idx);
    let footnote = src.footnotes.remove(f_idx);
    let kind = footnote.kind.clone().ok_or_else(|| {
        NodeFileError(format!("脚注 [^{footnote_id}] 没有 kind（不是陈述脚注）"))
    })?;
    Event::new(by, "move_stmt")
        .target(footnote_id)
        .src(format!("{to}#{footnote_id}"))
        .push(&mut src);
    let out = write_node(&src)?;
    atomic_write(&pf, out).map_err(|e| NodeFileError(format!("写 {} 失败: {e}", pf.display())))?;

    let mdt =
        fs::read_to_string(&pt).map_err(|e| NodeFileError(format!("读 {} 失败: {e}", pt.display())))?;
    let mut dst = read_node(&mdt)?;
    dst.statements.push(st);
    dst.footnotes.push(footnote);
    Event::new(by, "move_stmt")
        .target(footnote_id)
        .src(format!("{from}#{footnote_id}"))
        .push(&mut dst);
    let out = write_node(&dst)?;
    atomic_write(&pt, out).map_err(|e| NodeFileError(format!("写 {} 失败: {e}", pt.display())))?;
    Ok(kind)
}

/// 拆陈述：把它挪进一个新建的独立节点（new_title），源节点至少留一条。
/// 新节点候选；脚注 id 与依据原样保留；双向 built 留痕（{from}#{脚注id}）。
pub fn split_stmt(
    dir: &Path,
    from: &str,
    footnote_id: &str,
    new_title: &str,
    by: &str,
) -> Result<String, NodeFileError> {
    let _write = write_guard();
    let new_title = new_title.trim();
    if new_title.is_empty() {
        return Err(NodeFileError("新节点名不能为空".into()));
    }
    if new_title == from {
        return Err(NodeFileError("新节点名和源节点一样".into()));
    }
    let pn = node_path(dir, new_title);
    if pn.exists() {
        return Err(NodeFileError(format!(
            "节点「{new_title}」已存在（同名或净化后同文件）；要挪进现有节点用挪陈述"
        )));
    }
    let pf = node_path(dir, from);
    if !pf.exists() {
        return Err(NodeFileError(format!(
            "找不到节点文件（title={from}）: {}",
            pf.display()
        )));
    }
    let md = fs::read_to_string(&pf).map_err(|e| NodeFileError(format!("读 {} 失败: {e}", pf.display())))?;
    let mut src = read_node(&md)?;
    if src.statements.len() <= 1 {
        return Err(NodeFileError("源节点至少要保留一条陈述".into()));
    }
    let st_idx = src
        .statements
        .iter()
        .position(|s| s.footnote_id == footnote_id)
        .ok_or_else(|| {
            NodeFileError(format!("节点「{from}」里没有脚注为 [^{footnote_id}] 的陈述"))
        })?;
    let f_idx = src
        .footnotes
        .iter()
        .position(|f| f.id == footnote_id)
        .ok_or_else(|| NodeFileError(format!("脚注 [^{footnote_id}] 不存在（文件不完整）")))?;
    if src.footnotes[f_idx].kind.is_none() {
        return Err(NodeFileError(format!(
            "脚注 [^{footnote_id}] 没有 kind 首行（不是陈述脚注，不能拆）"
        )));
    }
    let st = src.statements.remove(st_idx);
    let footnote = src.footnotes.remove(f_idx);
    Event::new(by, "split_stmt")
        .target(footnote_id)
        .src(format!("{new_title}#{footnote_id}"))
        .push(&mut src);
    let out = write_node(&src)?;
    atomic_write(&pf, out).map_err(|e| NodeFileError(format!("写 {} 失败: {e}", pf.display())))?;

    let fresh = CondenseNode {
        title: new_title.to_string(),
        status: STATUS_CANDIDATE.to_string(),
        srs: Srs::fresh(),
        aliases: Vec::new(),
        srs_stmt: BTreeMap::new(),
        srs_edge: BTreeMap::new(),
        edges: vec![],
        built: vec![
            Event::new(by, "split_stmt")
                .target(footnote_id)
                .src(format!("{from}#{footnote_id}"))
                .entry(),
        ],
        statements: vec![st],
        footnotes: vec![footnote],
    };
    let out = write_node(&fresh)?;
    atomic_write(&pn, out).map_err(|e| NodeFileError(format!("写 {} 失败: {e}", pn.display())))?;
    Ok(new_title.to_string())
}

/// 埋卡（D17 补充，RemNote 同款跳过的后端实现）：srs.snooze = 现在 + SNOOZE_HOURS 小时。
/// 只动 snooze 字段——due/interval/ease/reps/status/built 一概不碰（队列行为，不是调度事件）。
/// 评分时 schedule_srs 返回 fresh，snooze 自然清空。返回埋到几点。
pub const SNOOZE_HOURS: i64 = 4;

pub fn snooze(dir: &Path, title: &str) -> Result<String, NodeFileError> {
    let _write = write_guard();
    let p = node_path(dir, title);
    if !p.exists() {
        return Err(NodeFileError(format!(
            "找不到节点文件（title={title}）: {}",
            p.display()
        )));
    }
    let md = fs::read_to_string(&p).map_err(|e| NodeFileError(format!("读 {} 失败: {e}", p.display())))?;
    let mut node = read_node(&md)?;
    let until = shanghai_in_hours(SNOOZE_HOURS);
    node.srs.snooze = Some(until.clone());
    let out = write_node(&node)?;
    atomic_write(&p, out).map_err(|e| NodeFileError(format!("写 {} 失败: {e}", p.display())))?;
    Ok(until)
}

/**
 * 复习（P1-4，D9）：Anki 同款间隔重复，天粒度简化 SM-2。
 *
 * 与 approve/speak/replace 的本质差异：**复习是行为不是内容变更**——
 * 只动 frontmatter 的 srs 行，正文/脚注/边/built 一概不碰，status 也不动
 * （不进 built：built 记「这段内容怎么来的」，复习不产生内容）。
 *
 * 调度参数就写在 D9 的表里（task_plan），不满意单点调：
 *   忘了   ease−0.20（下限 1.3）  interval 重置 0      due=明天
 *   有点难 ease−0.15（下限 1.3）  interval=max(1,×1.2) due=今天+interval
 *   记得   ease 不变              interval=max(1,×ease)（首评 1）
 *   太简单 ease+0.15（上限 3.0）  interval=max(1,×ease×1.3)（首评 4）
 */

/// 四档评分（Anki 同款）。
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Rating {
    Forgot, // 忘了
    Hard,   // 有点难
    Good,   // 记得
    Easy,   // 太简单
}

impl Rating {
    /// API 层的字符串 → 评分。未知值返回 None（HTTP 400）。
    pub fn parse(s: &str) -> Option<Rating> {
        match s {
            "forgot" => Some(Rating::Forgot),
            "hard" => Some(Rating::Hard),
            "good" => Some(Rating::Good),
            "easy" => Some(Rating::Easy),
            _ => None,
        }
    }
}

/// 复习写回的结果。
#[derive(Debug, PartialEq)]
pub struct ReviewOutcome {
    pub srs: Srs,
    pub status: String,
}

/// days_from_civil：civil 日期 → 自 1970-01-01 的天数（Howard Hinnant 算法，
/// 与 extract::now_shanghai 同源；这里是它的逆运算配对，天粒度排程够用）。
fn days_from_civil(y: i64, m: i64, d: i64) -> i64 {
    let y = if m <= 2 { y - 1 } else { y };
    let era = if y >= 0 { y } else { y - 399 } / 400;
    let yoe = y - era * 400; // [0, 399]
    let doy = (153 * (if m > 2 { m - 3 } else { m + 9 }) + 2) / 5 + d - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146097 + doe - 719468
}

/// civil_from_days：days_from_civil 的逆运算（同源 Hinnant）。
fn civil_from_days(z: i64) -> (i64, i64, i64) {
    let z = z + 719468;
    let era = if z >= 0 { z } else { z - 146096 } / 146097;
    let doe = z - era * 146097;
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    (y + if m <= 2 { 1 } else { 0 }, m, d)
}

/// YYYY-MM-DD 加 N 天（跨月/跨年/闰年由 civil 历法保证）。
/// 解析失败原样返回——宁可 due 不动，也不要把节点文件写坏。
pub fn date_plus_days(date: &str, days: i64) -> String {
    let parts: Vec<i64> = date.split('-').filter_map(|p| p.parse().ok()).collect();
    let (y, m, d) = match parts.as_slice() {
        [y, m, d] => (*y, *m, *d),
        _ => return date.to_string(),
    };
    let (y2, m2, d2) = civil_from_days(days_from_civil(y, m, d) + days);
    format!("{y2:04}-{m2:02}-{d2:02}")
}

/// now_shanghai()（"YYYY-MM-DDTHH:MM"）的日期部分。
fn today_date(now: &str) -> String {
    now.split('T').next().unwrap_or(now).to_string()
}

/// 调度核心（纯函数，D9 表的直接翻译）。today 只用于算 due。
pub fn schedule_srs(srs: &Srs, rating: Rating, today: &str) -> Srs {
    let mut ease = srs.ease;
    let interval: f64 = match rating {
        Rating::Forgot => {
            ease = (ease - 0.20).max(1.3);
            0.0
        }
        Rating::Hard => {
            ease = (ease - 0.15).max(1.3);
            if srs.interval < 1.0 { 1.0 } else { (srs.interval * 1.2).round() }
        }
        Rating::Good => {
            if srs.interval < 1.0 { 1.0 } else { (srs.interval * srs.ease).round() }
        }
        Rating::Easy => {
            ease = (ease + 0.15).min(3.0);
            if srs.interval < 1.0 { 4.0 } else { (srs.interval * srs.ease * 1.3).round() }
        }
    };
    // 「忘了」interval 归零但明天就来（Anki 的 lapse：间隔重置，快速再测）；
    // 其余三档 due = 今天 + interval（首评 1/4 天落在表里）
    let days = match rating {
        Rating::Forgot => 1,
        _ => interval.max(1.0) as i64,
    };
    Srs {
        due: Some(date_plus_days(today, days)),
        snooze: None, // 真评分清掉埋卡——调度事件覆盖队列行为
        interval,
        ease,
        reps: srs.reps + 1.0,
    }
}

/// 复习：给节点打一次分，srs 按调度表推进，其余一个字节不动。
///
/// 候选拒绝评分（core-design ③：候选没过你的眼，不算数，不进复习队列）——
/// 排队规则在前端按 status 过滤，这里是最后一道闸。
pub fn review(dir: &Path, title: &str, rating: Rating) -> Result<ReviewOutcome, NodeFileError> {
    let _write = write_guard();
    let p = node_path(dir, title);
    if !p.exists() {
        return Err(NodeFileError(format!("找不到节点文件（title={title}）: {}", p.display())));
    }
    let md =
        fs::read_to_string(&p).map_err(|e| NodeFileError(format!("读 {} 失败: {e}", p.display())))?;
    let mut node = read_node(&md)?;

    if node.status == STATUS_CANDIDATE {
        return Err(NodeFileError(format!(
            "节点「{title}」还是候选——候选不进复习队列，先在图谱里认可它"
        )));
    }

    let today = today_date(&now_shanghai());
    node.srs = schedule_srs(&node.srs, rating, &today);

    let out = write_node(&node)?;
    atomic_write(&p, out).map_err(|e| NodeFileError(format!("写 {} 失败: {e}", p.display())))?;
    Ok(ReviewOutcome {
        srs: node.srs.clone(),
        status: node.status,
    })
}

/* ────────────────── D19 细颗粒复习：陈述 / 边说明独立调度 ──────────────────
 *
 * 调度记在节点 frontmatter 的扁平键里（srs_stmt.<id> / srs_edge.<id>），
 * 只存评过分的条目——无条目 = 未排期。评分表与节点级共用 schedule_srs。
 */

/// 细颗粒复习目标：一条陈述（脚注 id）或一条边的人话说明（note 脚注 id）。
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ReviewItem {
    Statement(String),
    Edge(String),
}

/// 细颗粒复习：给节点内的某条陈述/边说明打一次分，该条 srs 独立推进，其余分毫不动。
/// 返回 (该条的 srs, 节点 status)——status 与节点级 review 对齐，前端刷新用。
///
/// 校验：id 必须真实存在于该节点（防幽灵 id 写出孤儿调度）；候选拒绝（与节点级同闸）。
pub fn review_item(
    dir: &Path,
    title: &str,
    item: &ReviewItem,
    rating: Rating,
) -> Result<(Srs, String), NodeFileError> {
    let _write = write_guard();
    let p = node_path(dir, title);
    if !p.exists() {
        return Err(NodeFileError(format!(
            "找不到节点文件（title={title}）: {}",
            p.display()
        )));
    }
    let md =
        fs::read_to_string(&p).map_err(|e| NodeFileError(format!("读 {} 失败: {e}", p.display())))?;
    let mut node = read_node(&md)?;

    if node.status == STATUS_CANDIDATE {
        return Err(NodeFileError(format!(
            "节点「{title}」还是候选——候选不进复习队列，先在图谱里认可它"
        )));
    }

    let (id, map) = match item {
        ReviewItem::Statement(id) => {
            if !node.statements.iter().any(|s| &s.footnote_id == id) {
                return Err(NodeFileError(format!(
                    "节点「{title}」没有陈述脚注 [{id}]"
                )));
            }
            (id, &mut node.srs_stmt)
        }
        ReviewItem::Edge(id) => {
            if !node.edges.iter().any(|e| &e.note_id == id) {
                return Err(NodeFileError(format!("节点「{title}」没有边说明 [{id}]")));
            }
            (id, &mut node.srs_edge)
        }
    };

    let today = today_date(&now_shanghai());
    let entry = map.entry(id.clone()).or_insert_with(Srs::fresh);
    let srs = schedule_srs(entry, rating, &today);
    *entry = srs.clone();

    let out = write_node(&node)?;
    atomic_write(&p, out).map_err(|e| NodeFileError(format!("写 {} 失败: {e}", p.display())))?;
    Ok((srs, node.status))
}

/* ────────────────── 结构写回（P1-5 / D10）：改名 + 边增删改 ──────────────────
 *
 * AI 建的是「大致结构」，用户要能改它。到 P1-4 为止用户只能改**内容**
 * （replace 改陈述、speak 加陈述），title 和边一律动不了——这里补上。
 *
 * 关键：title 不是普通字段。D1「title 即身份」——edges[].to 引用的就是它，
 * 所以改名必须**级联**改掉全图指向旧名的边，否则那些边会变成悬空引用。
 */

/// 改名的结果。`edges_updated` 是**别的节点**里指向旧名的边被同步改掉的条数。
#[derive(Debug, PartialEq, Eq)]
pub struct RenameOutcome {
    pub edges_updated: usize,
}

/// 改节点名。
///
/// 三条纪律：
///   1. **脚注 id 不动**——具名脚注是稳定标识，重排会把正文 `[^id]` 引用全打断
///   2. **级联改边**——不改就是悬空引用
///   3. 撞名报错——身份不能撞车
pub fn rename(dir: &Path, old: &str, new: &str, by: &str) -> Result<RenameOutcome, NodeFileError> {
    let _write = write_guard();
    let new = new.trim();
    if new.is_empty() {
        return Err(NodeFileError("新名字不能为空".into()));
    }
    if new.contains('\n') {
        return Err(NodeFileError("新名字不能含换行".into()));
    }
    if new == old {
        return Err(NodeFileError("新名字和现在一样".into()));
    }

    let old_p = node_path(dir, old);
    if !old_p.exists() {
        return Err(NodeFileError(format!("没有节点「{old}」")));
    }
    let new_p = node_path(dir, new);
    if new_p.exists() {
        return Err(NodeFileError(format!("已经有一个节点叫「{new}」了")));
    }

    let raw = fs::read_to_string(&old_p)
        .map_err(|e| NodeFileError(format!("读 {} 失败: {e}", old_p.display())))?;
    let mut node = read_node(&raw)?;
    node.title = new.to_string();
    // D20 别名闭环：旧名自动进 aliases——别处对旧名的检索/引用不断，别名越改越全
    if !node.aliases.iter().any(|a| a == old) {
        node.aliases.push(old.to_string());
    }
    Event::new(by, "rename")
        .before(old)
        .after(new)
        .src(old)
        .push(&mut node);
    let out = write_node(&node)?;
    atomic_write(&new_p, out)
        .map_err(|e| NodeFileError(format!("写 {} 失败: {e}", new_p.display())))?;
    fs::remove_file(&old_p).map_err(|e| NodeFileError(format!("删旧文件失败: {e}")))?;

    // 级联：别的节点里指向旧名的边
    let mut edges_updated = 0;
    let entries = fs::read_dir(dir).map_err(|e| NodeFileError(format!("读目录失败: {e}")))?;
    for ent in entries {
        let p = ent
            .map_err(|e| NodeFileError(format!("读目录项失败: {e}")))?
            .path();
        if p.extension().map_or(true, |x| x != "md") || p == new_p {
            continue;
        }
        let raw = fs::read_to_string(&p)
            .map_err(|e| NodeFileError(format!("读 {} 失败: {e}", p.display())))?;
        let mut n = read_node(&raw)?;
        let mut changed = false;
        let mut touched = Vec::new();
        for e in &mut n.edges {
            if e.to == old {
                e.to = new.to_string();
                // S129：级联改掉的 `e.to` 也是关系变更。以前只在被改名的那个节点记一笔，
                // 持有这些边的节点里什么都看不到，关系的这次变更就断了线。
                touched.push(e.note_id.clone());
                changed = true;
                edges_updated += 1;
            }
        }
        if changed {
            Event::new(by, "rename_cascade")
                .targets(touched)
                .before(old)
                .after(new)
                .push(&mut n);
            let out = write_node(&n)?;
            atomic_write(&p, out)
                .map_err(|e| NodeFileError(format!("写 {} 失败: {e}", p.display())))?;
        }
    }

    Ok(RenameOutcome { edges_updated })
}

/* ────────────────── 边：加 / 删 / 改 ────────────────── */

#[derive(Debug, PartialEq, Eq)]
pub enum EdgeOutcome {
    Added { note_id: String },
    Removed,
    Edited,
}

/// 边的五种类型（core-design：写不出具体关系就别建边）
pub const EDGE_TYPES: [&str; 5] = ["Base", "Child", "Use", "Mention", "Contradicts"];

/// 边说明脚注续号：e-{现有最大 N + 1}（与陈述脚注 s-N 互不干扰）
fn next_edge_note_id(node: &CondenseNode) -> String {
    let mut max = 0usize;
    for f in &node.footnotes {
        if let Some(rest) = f.id.strip_prefix("e-") {
            if let Ok(n) = rest.parse::<usize>() {
                max = max.max(n);
            }
        }
    }
    for e in &node.edges {
        if let Some(rest) = e.note_id.strip_prefix("e-") {
            if let Ok(n) = rest.parse::<usize>() {
                max = max.max(n);
            }
        }
    }
    format!("e-{}", max + 1)
}

fn load_node(dir: &Path, title: &str) -> Result<(std::path::PathBuf, CondenseNode), NodeFileError> {
    let p = node_path(dir, title);
    if !p.exists() {
        return Err(NodeFileError(format!("没有节点「{title}」")));
    }
    let raw = fs::read_to_string(&p)
        .map_err(|e| NodeFileError(format!("读 {} 失败: {e}", p.display())))?;
    let node = read_node(&raw)?;
    Ok((p, node))
}

/// 加一条边（本节点 → to）。关系说明存为具名脚注 e-N（边脚注无来源标记）。
pub fn add_edge(
    dir: &Path,
    from: &str,
    to: &str,
    edge_type: &str,
    note: &str,
    by: &str,
) -> Result<EdgeOutcome, NodeFileError> {
    let _write = write_guard();
    let note = note.trim();
    if note.is_empty() {
        return Err(NodeFileError("关系说明不能为空".into()));
    }
    if note.contains('\n') || note.contains("[^") {
        return Err(NodeFileError("关系说明不能含换行或脚注标记 [^".into()));
    }
    if !EDGE_TYPES.contains(&edge_type) {
        return Err(NodeFileError(format!(
            "边类型只能是 {} 之一",
            EDGE_TYPES.join(" / ")
        )));
    }
    if from == to {
        return Err(NodeFileError("不能连到自己".into()));
    }
    if !node_path(dir, to).exists() {
        return Err(NodeFileError(format!(
            "目标节点「{to}」不存在——先建它，或换个目标"
        )));
    }

    let (p, mut node) = load_node(dir, from)?;
    // S171：同一条边（type + to）只能有一条。真机实测 Agent 一次提 6 条，
    // 其中两条完全相同，逐条落盘时互不可见，结果同一节点出现两条 Use→医保码。
    if node.edges.iter().any(|e| {
        e.r#type == edge_type && normalize_name(&e.to) == normalize_name(to)
    }) {
        return Err(NodeFileError(format!(
            "「{from}」已经有 {edge_type} →「{to}」这条关系，不重复添加"
        )));
    }
    let note_id = next_edge_note_id(&node);
    node.edges.push(Edge {
        r#type: edge_type.to_string(),
        to: to.to_string(),
        status: STATUS_CANDIDATE.to_string(),
        note_id: note_id.clone(),
        note_text: note.to_string(),
    });
    node.footnotes.push(Footnote {
        id: note_id.clone(),
        kind: None, // 边说明脚注没有来源标记（node_file 的约定）
        at: None,
        by: None,
        text: note.to_string(),
        citations: vec![],
        history: vec![],
    });
    Event::new(by, "add_edge")
        .target(&note_id)
        .src(to)
        .after(note)
        .push(&mut node);
    let out = write_node(&node)?;
    atomic_write(&p, out).map_err(|e| NodeFileError(format!("写 {} 失败: {e}", p.display())))?;
    Ok(EdgeOutcome::Added { note_id })
}

/// 删一条边（连带删它的说明脚注，不留孤儿脚注）
pub fn remove_edge(
    dir: &Path,
    from: &str,
    note_id: &str,
    by: &str,
) -> Result<EdgeOutcome, NodeFileError> {
    let _write = write_guard();
    let (p, mut node) = load_node(dir, from)?;
    // S129：删关系要把被删的那条留下来，否则「这条关系曾经存在过」在盘上消失。
    let removed = node
        .edges
        .iter()
        .find(|e| e.note_id == note_id)
        .map(|e| format!("{} → {}：{}", e.r#type, e.to, e.note_text))
        .unwrap_or_default();
    let before = node.edges.len();
    node.edges.retain(|e| e.note_id != note_id);
    if node.edges.len() == before {
        return Err(NodeFileError(format!(
            "这个节点没有脚注为 {note_id} 的边"
        )));
    }
    node.footnotes.retain(|f| f.id != note_id);
    Event::new(by, "remove_edge")
        .target(note_id)
        .src(note_id)
        .before(removed)
        .push(&mut node);
    let out = write_node(&node)?;
    atomic_write(&p, out).map_err(|e| NodeFileError(format!("写 {} 失败: {e}", p.display())))?;
    Ok(EdgeOutcome::Removed)
}

/// 改一条边的类型 / 关系说明（可只改其一）。
/// **不动 status**——改内容是改内容，认可是认可，两码事。
/// 改边（P1-5）：改类型/改说明。merged_from（可选，D20 边融合，qql2 2026-10-20
/// 拍板）：带上 = 新材料细化了这条边说明——边回候选待审 + built 记 via=merge +
/// src「融合自『节点』[^id]…」（与 replace 的融合语义同款）。
pub fn edit_edge(
    dir: &Path,
    from: &str,
    note_id: &str,
    new_type: Option<&str>,
    new_note: Option<&str>,
    by: &str,
    merged_from: Option<&[MergeRef]>,
) -> Result<EdgeOutcome, NodeFileError> {
    let _write = write_guard();
    if new_type.is_none() && new_note.is_none() {
        return Err(NodeFileError("没有要改的内容".into()));
    }
    if let Some(t) = new_type {
        if !EDGE_TYPES.contains(&t) {
            return Err(NodeFileError(format!(
                "边类型只能是 {} 之一",
                EDGE_TYPES.join(" / ")
            )));
        }
    }
    let note = match new_note {
        Some(n) => {
            let n = n.trim();
            if n.is_empty() {
                return Err(NodeFileError("关系说明不能为空".into()));
            }
            if n.contains('\n') || n.contains("[^") {
                return Err(NodeFileError("关系说明不能含换行或脚注标记 [^".into()));
            }
            Some(n.to_string())
        }
        None => None,
    };

    let (p, mut node) = load_node(dir, from)?;
    let edge = node
        .edges
        .iter_mut()
        .find(|e| e.note_id == note_id)
        .ok_or_else(|| NodeFileError(format!("这个节点没有脚注为 {note_id} 的边")))?;
    // S129：改关系也要留下「改前 / 改后」。以前普通改边只有一条事件，旧说明直接消失。
    let edge_type_before = edge.r#type.clone();
    let edge_to_before = edge.to.clone();
    let edge_note_before = edge.note_text.clone();
    let is_merge = merged_from.map(|m| !m.is_empty()).unwrap_or(false);
    if let Some(t) = new_type {
        edge.r#type = t.to_string();
    }
    if let Some(n) = &note {
        edge.note_text = n.clone();
    }
    // 融合时回候选待审（认可走 approve，边候选一起转正）
    if is_merge {
        edge.status = STATUS_CANDIDATE.to_string();
    }
    let after_text = format!("{} → {}：{}", edge.r#type, edge.to, edge.note_text);
    // 边说明实际存在脚注里，两边要一起改
    if let Some(n) = &note {
        if let Some(f) = node.footnotes.iter_mut().find(|f| f.id == note_id) {
            f.text = n.clone();
        }
    }
    let src_text = match merged_from {
        Some(refs) if !refs.is_empty() => {
            let from = refs
                .iter()
                .map(|r| match &r.text {
                    Some(t) => format!("『{}』[^{}]：{}", r.node, r.footnote_id, t),
                    None => format!("『{}』[^{}]", r.node, r.footnote_id),
                })
                .collect::<Vec<_>>()
                .join("、");
            format!("融合自{from}")
        }
        // 融合语义与 replace 同款：via=merge + src 记来源；普通改边维持原样
        _ => note_id.to_string(),
    };
    let at = now_shanghai();
    Event::new(by, if is_merge { "merge" } else { "edit_edge" })
        .at(&at)
        .target(note_id)
        .src(src_text)
        .before(format!(
            "{} → {}：{}",
            edge_type_before, edge_to_before, edge_note_before
        ))
        .after(after_text)
        .push(&mut node);

    // 旧说明降级进边脚注 history。S129 之前只有「融合」分支写，普通改边不留；
    // 现在关系与陈述共用同一套历史树，界面上能回看每一次改边的原话。
    let hist_kind = edge_history_kind(&node, note_id);
    if let Some(f) = node.footnotes.iter_mut().find(|f| f.id == note_id) {
        f.history.push(HistoryEntry {
            kind: hist_kind,
            at,
            content: format!("旧说明：{}", edge_note_before),
            citation: None,
            depth: 0,
        });
    }
    let out = write_node(&node)?;
    atomic_write(&p, out).map_err(|e| NodeFileError(format!("写 {} 失败: {e}", p.display())))?;
    Ok(EdgeOutcome::Edited)
}

/// 按**目标节点名**找一条边的 note_id。
///
/// AI 提案和用户的说法都是「指向那个节点的边」，note_id 是内部标识，不该暴露给模型——
/// 所以让双方都用 to（+可选的 type 消歧）来指认，这里翻译成 note_id。
pub fn find_edge_note_id(
    dir: &Path,
    title: &str,
    to: &str,
    ty: Option<&str>,
) -> Result<String, NodeFileError> {
    let (_p, node) = load_node(dir, title)?;
    node.edges
        .iter()
        .find(|e| e.to == to && ty.map_or(true, |t| e.r#type == t))
        .map(|e| e.note_id.clone())
        .ok_or_else(|| NodeFileError(format!("「{title}」没有指向「{to}」的边")))
}

/* ────────────────── D23：跳过**一条**（细颗粒度是唯一调度，跳过也要按条） ────────────────── */

/// 跳过一条陈述 / 边说明——与整卡 snooze 同语义：只写 snooze 字段，
/// due/interval/ease/reps/status/built 一概不碰（队列行为，不是调度事件），4 小时后自动回来。
///
/// 条目可能从没评过分（srs_stmt / srs_edge 里没有它）——埋卡也要能生效，
/// 所以用 fresh 建一条只带 snooze 的记录；评分时 schedule_srs 会把它整条换掉（snooze 自然清空）。
pub fn snooze_item(dir: &Path, title: &str, item: &ReviewItem) -> Result<String, NodeFileError> {
    let _write = write_guard();
    let p = node_path(dir, title);
    if !p.exists() {
        return Err(NodeFileError(format!(
            "找不到节点文件（title={title}）: {}",
            p.display()
        )));
    }
    let md =
        fs::read_to_string(&p).map_err(|e| NodeFileError(format!("读 {} 失败: {e}", p.display())))?;
    let mut node = read_node(&md)?;

    let (id, map) = match item {
        ReviewItem::Statement(id) => {
            if !node.statements.iter().any(|s| &s.footnote_id == id) {
                return Err(NodeFileError(format!(
                    "节点「{title}」没有陈述脚注 [{id}]"
                )));
            }
            (id, &mut node.srs_stmt)
        }
        ReviewItem::Edge(id) => {
            if !node.edges.iter().any(|e| &e.note_id == id) {
                return Err(NodeFileError(format!("节点「{title}」没有边说明 [{id}]")));
            }
            (id, &mut node.srs_edge)
        }
    };

    let until = shanghai_in_hours(SNOOZE_HOURS);
    let entry = map.entry(id.clone()).or_insert_with(Srs::fresh);
    entry.snooze = Some(until.clone());

    let out = write_node(&node)?;
    atomic_write(&p, out).map_err(|e| NodeFileError(format!("写 {} 失败: {e}", p.display())))?;
    Ok(until)
}
