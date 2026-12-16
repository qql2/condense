//! 安卓封装（S12-3 探针）。
//!
//! 这一层**只做三件事**：字符串进、字符串出、panic 不许穿过 JNI 边界。
//! 任何业务逻辑写在这里都是分层错误——它应该在内核里，两端共用。
//!
//! 边界形状是 JSON 字符串（见 docs/kernel-architecture.md §四）：
//! - 好处：出问题能直接在 `adb logcat` 里看到内容，没有 ABI 版本这类隐形契约；
//! - 代价：Kotlin 侧要自己解析（项目已有 kotlinx.serialization）。

use std::panic::{catch_unwind, AssertUnwindSafe};

/// 内核版本标识：探针里用它确认「跑的是哪一份代码」。
pub fn version_string() -> String {
    format!("condense-core {}", env!("CARGO_PKG_VERSION"))
}

/// 读 → 写 往返。逐字节相同才算通过（md 是唯一真相源，写错就是把用户的库改坏）。
pub fn node_roundtrip(md: &str) -> Result<String, String> {
    let node = condense::node_file::read_node(md).map_err(|e| e.0)?;
    condense::node_file::write_node(&node).map_err(|e| e.0)
}

/// 整库快照：一次调用把 `nodes/` 全读成 JSON（见 core/src/snapshot.rs）。
/// 这是**第一个业务接口**，形状定成「一次整库」——按节点调用会把 10ms 变成 100ms。
pub fn snapshot(dir: &str) -> Result<String, String> {
    let d = std::path::Path::new(dir);
    if !d.is_dir() {
        return Err(format!("目录不存在：{dir}"));
    }
    Ok(condense::snapshot::snapshot_json(d).0)
}

/// title → 文件名（`.md`）。文件名规则属于格式的一部分，**必须只有一份**：
/// 前端自己拼一遍等于又开了一条会分叉的路径（全角冒号、控制字符、Windows 保留名都在规则里）。
pub fn filename_for_title(title: &str) -> String {
    format!("{}.md", condense::node_file::title_to_filename(title))
}

/// 提取第 1 段：构造提示词。返回 `{"system":"…","user":"…","knownDropped":N}`。
///
/// **为什么分成两段而不是让内核直接发 HTTP**：手机已有能用的网络栈（ChatApi，
/// 带代理/证书/用户自填端点），内核里再养一套 ureq + TLS 只会在 NDK 上多一类坑。
/// 分段的代价是调用方要负责「发请求」，收益是提示词与判据仍然只有一份。
pub fn extract_prompt(raw_dir: &str, nodes_dir: &str, name: &str) -> Result<String, String> {
    let p = condense::extract::prepare_prompt(
        std::path::Path::new(raw_dir),
        std::path::Path::new(nodes_dir),
        name,
    )?;
    prompt_reply(&p)
}

/// 提取第 1 段（分段版，S192）：正文由调用方给，用于把长材料切段后逐段提取。
///
/// 返回形状与 [`extract_prompt`] 完全一致——切段只是「材料换小了」，
/// 判据、known_concepts、行号都还是同一条 `prompt_parts`。
pub fn extract_prompt_text(
    raw_dir: &str,
    nodes_dir: &str,
    name: &str,
    text: &str,
) -> Result<String, String> {
    let p = condense::extract::prepare_prompt_for_text(
        std::path::Path::new(raw_dir),
        std::path::Path::new(nodes_dir),
        name,
        text,
    )?;
    prompt_reply(&p)
}

fn prompt_reply(p: &condense::extract::PreparedPrompt) -> Result<String, String> {
    Ok(format!(
        "{{\"system\":{},\"user\":{},\"knownDropped\":{}}}",
        jstr(&p.system),
        jstr(&p.user),
        p.known_dropped
    ))
}

/// 提取第 2 段：把模型返回的内容落进库里，返回统计。
pub fn extract_apply(
    raw_dir: &str,
    nodes_dir: &str,
    out_dir: &str,
    name: &str,
    content: &str,
    model: &str,
) -> Result<String, String> {
    let st = condense::extract::apply_extraction(
        std::path::Path::new(raw_dir),
        std::path::Path::new(nodes_dir),
        // 空串 = 不写缓存（探针用）。正常调用一定给 out/：
        // 「已提取」靠缓存判定，不写就等于每次都当作没提取过。
        if out_dir.is_empty() { None } else { Some(std::path::Path::new(out_dir)) },
        name,
        content,
        model,
        false,
    )?;
    let mut out = String::from("{\"ok\":true");
    out.push_str(&format!(",\"nodes\":{}", st.nodes));
    out.push_str(&format!(",\"newNodes\":{}", st.new_nodes));
    out.push_str(&format!(",\"statements\":{}", st.statements));
    out.push_str(&format!(",\"inferred\":{}", st.inferred));
    out.push_str(&format!(",\"written\":{}", st.written));
    out.push_str(",\"renamed\":[");
    for (i, n) in st.renamed.iter().enumerate() {
        if i > 0 { out.push(','); }
        out.push_str(&jstr(n));
    }
    out.push_str("],\"citationErrors\":[");
    for (i, n) in st.citation_errors.iter().enumerate() {
        if i > 0 { out.push(','); }
        out.push_str(&jstr(n));
    }
    // S51：边也要报账。以前只报节点/陈述/引文，手机端看不到「落了几条边、丢了几条」，
    // 用户报「一条关系都没有」时只能靠猜——桌面端早就在打印这些了。
    out.push_str(&format!("],\"edges\":{},\"dupEdges\":{}", st.edges, st.dup_edges));
    out.push_str(",\"dangling\":[");
    for (i, n) in st.dangling_edges.iter().enumerate() {
        if i > 0 { out.push(','); }
        out.push_str(&jstr(n));
    }
    // S52：解析阶段跳过的条目也要报。这些是「模型给了、但字段名/取值不对」的实物，
    // 以前只 eprintln! 到 stderr（vivo 屏蔽第三方 logcat），等于没记。
    out.push_str("],\"skipped\":[");
    for (i, n) in st.skipped.iter().enumerate() {
        if i > 0 { out.push(','); }
        out.push_str(&jstr(n));
    }
    // S165：被本节点关系说明覆盖、因而没有入库的陈述。
    // 它不是「丢了」——信息在关系说明里；但必须报出来，否则「模型明明写了却没进库」查不清。
    // 字段：node（挂在谁身上）/ text（原文）/ coveredBy（被哪条关系覆盖）/ ratio（诊断用）
    out.push_str("],\"redundant\":[");
    for (i, r) in st.redundant.iter().enumerate() {
        if i > 0 { out.push(','); }
        out.push_str("{\"node\":");
        out.push_str(&jstr(&r.node));
        out.push_str(",\"text\":");
        out.push_str(&jstr(&r.text));
        out.push_str(",\"coveredBy\":");
        out.push_str(&jstr(&r.covered_by));
        out.push_str(&format!(",\"ratio\":{:.2}}}", r.ratio));
    }
    out.push_str("]}");
    Ok(out)
}

/// JSON 字符串字面量（含引号）。边界上只传可打印文本，转义规则集中在这里一处。
fn jstr(s: &str) -> String {
    let mut out = String::with_capacity(s.len() + 2);
    out.push('"');
    for c in s.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => out.push(' '),
            c => out.push(c),
        }
    }
    out.push('"');
    out
}

/// 写操作（S12-5 第一步）：先只开「认可」一个口子。
///
/// **不一次把所有写操作放出来**：写是改用户数据的路径，每个 op 都要先有对账，
/// 否则「两个实现都改了文件」时根本分不清是谁改的。认可最简单（无参数、幂等），
/// 拿它把「写路径能通」这件事验掉，再逐个加。
///
/// 返回 `{"ok":true,"kind":"approved","edges":3}` 这种形状：
/// 前端不该去猜 enum 的顺序，也不该靠字符串包含判断。
pub fn approve(dir: &str, title: &str) -> Result<String, String> {
    use condense::writeback::ApproveOutcome;
    let d = std::path::Path::new(dir);
    if !d.is_dir() {
        return Err(format!("目录不存在：{dir}"));
    }
    match condense::writeback::approve_node(d, title) {
        Ok(ApproveOutcome::Approved { edges }) => {
            Ok(format!("{{\"ok\":true,\"kind\":\"approved\",\"edges\":{edges}}}"))
        }
        Ok(ApproveOutcome::AlreadyFormal) => {
            Ok("{\"ok\":true,\"kind\":\"already_formal\",\"edges\":0}".to_string())
        }
        Ok(ApproveOutcome::AlreadyYours) => {
            Ok("{\"ok\":true,\"kind\":\"already_yours\",\"edges\":0}".to_string())
        }
        Err(e) => Err(e.0),
    }
}

/// 冲突副本列表（S12-6）。只读目录名，不解析内容——列出比解析便宜得多，
/// 而且「有 3 个副本等你处理」在解析失败时也必须能说出来。
pub fn conflict_list(dir: &str) -> Result<String, String> {
    let names = condense::sync_merge::list_conflicts(std::path::Path::new(dir));
    let mut out = String::from("{\"names\":[");
    for (i, n) in names.iter().enumerate() {
        if i > 0 { out.push(','); }
        out.push_str(&jstr(n));
    }
    out.push_str("]}");
    Ok(out)
}

/// 冲突副本 → 主文件名 的映射。前端要它来「跳过有副本的文件刷基线」。
///
/// 规则（三种同步工具的命名）只有 `merge::base_name_of` 一份，
/// 前端不许自己再实现一遍——两处规则一旦分叉，就会出现「明明有副本却当它不存在」。
pub fn conflict_map(dir: &str) -> Result<String, String> {
    let names = condense::sync_merge::list_conflicts(std::path::Path::new(dir));
    let mut out = String::from("{\"map\":{");
    for (i, n) in names.iter().enumerate() {
        if i > 0 { out.push(','); }
        out.push_str(&jstr(n));
        out.push(':');
        out.push_str(&jstr(&condense::merge::base_name_of(n)));
    }
    out.push_str("}}");
    Ok(out)
}

/// 分析一个冲突副本：三方 + 合并结果 + 逐条冲突，全部给前端。
pub fn conflict_analyze(dir: &str, base_dir: &str, name: &str) -> Result<String, String> {
    let d = std::path::Path::new(dir);
    let b = std::path::Path::new(base_dir);
    if !d.is_dir() {
        return Err(format!("目录不存在：{dir}"));
    }
    let p = condense::sync_merge::analyze(d, b, name)?;
    Ok(pending_json(&p))
}

/// 应用裁决。`decisions` 必须覆盖**每一处**冲突——少一处就是替用户做了决定。
pub fn conflict_apply(
    dir: &str,
    base_dir: &str,
    backup_dir: &str,
    name: &str,
    decisions: &std::collections::BTreeMap<String, bool>,
) -> Result<String, String> {
    let d = std::path::Path::new(dir);
    let b = std::path::Path::new(base_dir);
    let bk = std::path::Path::new(backup_dir);
    let a = condense::sync_merge::apply(d, b, bk, name, decisions)?;
    let remaining = condense::sync_merge::list_conflicts(d)
        .iter()
        .filter(|n| **n != name)
        .count();
    let mut absorbed = String::from("[");
    for (i, n) in a.absorbed.iter().enumerate() {
        if i > 0 {
            absorbed.push(',');
        }
        absorbed.push_str(&jstr(n));
    }
    absorbed.push(']');
    Ok(format!(
        "{{\"ok\":true,\"nodeName\":{},\"conflicts\":{},\"archived\":{},\"absorbed\":{},\"remaining\":{},\"written\":{}}}",
        jstr(&a.node_name),
        a.conflicts,
        match &a.archived {
            Some(p) => jstr(&p.file_name().map(|x| x.to_string_lossy().to_string()).unwrap_or_default()),
            None => "null".to_string(),
        },
        absorbed,
        remaining,
        // 把写下去的节点一并带回：界面要立刻显示合并结果，而自己再读一遍文件
        // 就是第二套读法（读出来的可能已经是下一次同步写过的内容）。
        condense::snapshot::node_json(&a.written)
    ))
}

/// Pending → JSON。字段名与 Kotlin 侧的 Pending 对齐（冲突合并那次迁移不再有第二套读法）。
fn pending_json(p: &condense::sync_merge::Pending) -> String {
    use condense::merge::Conflict;
    let mut out = String::from("{\"conflictName\":");
    out.push_str(&jstr(&p.conflict_name));
    out.push_str(",\"nodeName\":");
    out.push_str(&jstr(&p.node_name));
    out.push_str(",\"title\":");
    out.push_str(&jstr(&p.title));
    out.push_str(&format!(",\"hasBase\":{}", p.has_base));
    out.push_str(&format!(",\"mineMissing\":{}", p.mine_missing));
    out.push_str(",\"mine\":");
    out.push_str(&condense::snapshot::node_json(&p.mine));
    out.push_str(",\"theirs\":");
    out.push_str(&condense::snapshot::node_json(&p.theirs));
    out.push_str(",\"base\":");
    out.push_str(&condense::snapshot::node_json(&p.base));
    out.push_str(",\"merged\":");
    out.push_str(&condense::snapshot::node_json(&p.merged));
    out.push_str(",\"conflicts\":[");
    for (i, c) in p.conflicts.iter().enumerate() {
        if i > 0 { out.push(','); }
        out.push_str("{\"id\":");
        out.push_str(&jstr(&c.id()));
        out.push_str(",\"field\":");
        out.push_str(&jstr(c.field()));
        match c {
            Conflict::Scalar { base, mine, theirs, .. } => {
                out.push_str(",\"kind\":\"scalar\",\"base\":");
                out.push_str(&jstr(base));
                out.push_str(",\"mine\":");
                out.push_str(&jstr(mine));
                out.push_str(",\"theirs\":");
                out.push_str(&jstr(theirs));
            }
            Conflict::Item { key, mine, theirs, .. } => {
                out.push_str(",\"kind\":\"item\",\"key\":");
                out.push_str(&jstr(key));
                out.push_str(",\"mine\":");
                out.push_str(&opt_str(mine));
                out.push_str(",\"theirs\":");
                out.push_str(&opt_str(theirs));
            }
        }
        out.push('}');
    }
    out.push_str("],\"notes\":[");
    for (i, n) in p.notes.iter().enumerate() {
        if i > 0 { out.push(','); }
        out.push_str(&jstr(n));
    }
    out.push_str("]}");
    out
}

/// `Option<String>` → JSON（None 是 null，不是空串：界面要区分「删了」和「清空了」）。
fn opt_str(v: &Option<String>) -> String {
    match v {
        Some(s) => jstr(s),
        None => "null".to_string(),
    }
}

/// 写操作总入口（S12-5）：`op(dir, name, argsJson) -> JSON`。
///
/// **一个函数多个 op**，而不是每个 op 一个 JNI 方法：
/// 加操作时只改这里，Kotlin 侧一个 `runCatching` 就够；符号表也不会越堆越长。
/// 代价是参数要走 JSON——但参数本来就该是数据，不是签名。
/// 会话目录的根：`nodesDir` 的父目录（`<库根>`），与 Web 端 `sessions_dir` 同一约定。
fn session_root(dir: &str) -> &std::path::Path {
    let p = std::path::Path::new(dir);
    p.parent().unwrap_or(p)
}

pub fn op(dir: &str, name: &str, args: &str) -> Result<String, String> {
    use condense::json_mini::parse_json;
    use condense::writeback::{self, Rating, ReplaceOutcome, ReviewItem};

    let d = std::path::Path::new(dir);
    if !d.is_dir() {
        return Err(format!("目录不存在：{dir}"));
    }
    let a = parse_json(args).map_err(|e| format!("参数不是 JSON：{}", e.0))?;
    // S129：动作主体由调用方声明，没给就按「用户手动」。Agent 确认执行 AI 提案时传 actor=ai。
    // RAII 作用域包住整个 op：内核里嵌套的 AI 写入结束后会自动恢复这一层的 actor。
    let actor = a
        .get("actor")
        .and_then(|v| v.as_str())
        .and_then(condense::node_file::Actor::parse)
        .unwrap_or(condense::node_file::Actor::User);
    let _actor_scope = writeback::actor_scope(actor);
    let str_arg = |k: &str| -> Result<String, String> {
        a.get(k)
            .and_then(|v| v.as_str())
            .map(|s| s.to_string())
            .ok_or_else(|| format!("缺少参数 {k}"))
    };
    // 可选参数：缺 / 空串都当「没给」。用于 session_list 的 node 过滤
    let opt_str_arg = |k: &str| -> Option<String> {
        a.get(k)
            .and_then(|v| v.as_str())
            .filter(|s| !s.is_empty())
            .map(|s| s.to_string())
    };
    // S196：这个动作是不是**用户手动**做的（决定「移出」要不要进排除列表）。
    // 缺省 true：老调用方全是界面上的手动路径（chip / 复习页），AI 批量剔除必须显式传 by=ai。
    let by_user = |a: &condense::json_mini::JsonValue| -> bool {
        !matches!(a.get("by").and_then(|v| v.as_str()), Some("ai"))
    };

    match name {
        // 知识库布局（S25）：**规则住内核**（condense::repo_layout），这里只做参数转换。
        // 手机端自己那套 Kotlin 实现已经删掉——两端各写一套的后果不是重复代码，
        // 是「PC 的默认库在根上、手机在 repos/default」这种语义分叉。
        // 微力同步指引（S26）：文案住内核，两端各自渲染。
        "sync_guide" => {
            let g = condense::sync_guide::guide(condense::sync_guide::Platform::Phone);
            let steps: Vec<String> = g
                .steps
                .iter()
                .map(|s| format!("{{\"title\":{},\"body\":{}}}", jstr(s.title), jstr(&s.body)))
                .collect();
            let cautions: Vec<String> = g.cautions.iter().map(|c| jstr(c)).collect();
            Ok(format!(
                "{{\"ok\":true,\"intro\":{},\"steps\":[{}],\"cautions\":[{}]}}",
                jstr(g.intro),
                steps.join(","),
                cautions.join(",")
            ))
        }
        "library_list" => {
            let base_arg = str_arg("base")?;
            let base = std::path::Path::new(&base_arg);
            let items: Vec<String> = condense::repo_layout::list(base)
                .into_iter()
                .map(|r| {
                    format!(
                        "{{\"name\":{},\"root\":{},\"isDefault\":{}}}",
                        jstr(&r.name),
                        jstr(&r.root.to_string_lossy()),
                        r.is_default
                    )
                })
                .collect();
            Ok(format!("{{\"ok\":true,\"repos\":[{}]}}", items.join(",")))
        }
        "library_ensure" => {
            // 迁移 + 保证默认库存在。extras 是手机端自己的辅助目录（PC 是 cache/archive）。
            let base_arg = str_arg("base")?;
            let base = std::path::Path::new(&base_arg);
            let extras = ["quiz", "backup", "goals.json", "proposals.json"];
            let report = condense::repo_layout::migrate_legacy(base, &extras)?;
            // 只有在「一个库都没有」时才建默认库：用户把默认库改名之后，
            // 这里再造一个空的「默认」出来会凭空多出一个空库。
            if condense::repo_layout::list(base).is_empty() {
                condense::repo_layout::ensure_default(base)?;
            }
            Ok(format!(
                "{{\"ok\":true,\"moved\":{},\"skipped\":{},\"cleaned\":{}}}",
                jstr(&report.moved.join(",")),
                report.skipped,
                report.cleaned
            ))
        }
        "library_rename" => {
            let base_arg = str_arg("base")?;
            let base = std::path::Path::new(&base_arg);
            let old = str_arg("old")?;
            let new = str_arg("new")?;
            let to = condense::repo_layout::rename(base, &old, &new)?;
            Ok(format!(
                "{{\"ok\":true,\"root\":{}}}",
                jstr(&to.to_string_lossy())
            ))
        }
        "library_create" => {
            let base_arg = str_arg("base")?;
            let base = std::path::Path::new(&base_arg);
            let raw = str_arg("name")?;
            let name = condense::repo_layout::validate_name(&raw)?;
            let dir = condense::repo_layout::repo_dir(base, &name);
            if dir.exists() {
                return Err(format!("已经有叫「{name}」的知识库了"));
            }
            let nodes = condense::repo_layout::nodes_dir(&dir);
            std::fs::create_dir_all(&nodes).map_err(|e| format!("建不了目录：{e}"))?;
            Ok(format!(
                "{{\"ok\":true,\"root\":{}}}",
                jstr(&dir.to_string_lossy())
            ))
        }
        // 考试模式（D18）：AI 出题 / 判卷。提示词、上下文、缓存都在 core（condense::quiz），
        // Web 端 /api/quiz/* 调的是同一份——手机端不另写一份 prompt。
        "quiz_ask" => {
            let root = session_root(dir);
            let title = str_arg("title")?;
            let key = str_arg("key")?;
            let model = opt_str_arg("model").unwrap_or_else(|| "deepseek-chat".to_string());
            let force = a.get("force").and_then(|v| v.as_bool()).unwrap_or(false);
            let out = condense::quiz::ask(root, &title, &key, &model, force)?;
            Ok(format!(
                "{{\"ok\":true,\"question\":{},\"cached\":{}}}",
                jstr(&out.question),
                out.cached
            ))
        }
        "quiz_grade" => {
            let root = session_root(dir);
            let title = str_arg("title")?;
            let key = str_arg("key")?;
            let model = opt_str_arg("model").unwrap_or_else(|| "deepseek-chat".to_string());
            let question = str_arg("question")?;
            let answer = str_arg("answer")?;
            let (fb, sug) = condense::quiz::grade(root, &title, &key, &model, &question, &answer)?;
            let sug_json = match sug {
                Some(s) => jstr(&s),
                None => "null".to_string(),
            };
            Ok(format!(
                "{{\"ok\":true,\"feedback\":{},\"suggested\":{}}}",
                jstr(&fb),
                sug_json
            ))
        }
        "approve" => approve(dir, &str_arg("title")?),
        "replace" => {
            let title = str_arg("title")?;
            let note = str_arg("noteId")?;
            let text = str_arg("text")?;
            match writeback::replace(d, &title, &note, &text, "你", None) {
                Ok(ReplaceOutcome::Replaced { old_kind }) => Ok(format!(
                    "{{\"ok\":true,\"kind\":\"replaced\",\"oldKind\":\"{}\"}}",
                    old_kind.as_str()
                )),
                Ok(ReplaceOutcome::AlreadyYours) => {
                    Ok("{\"ok\":true,\"kind\":\"already_yours\"}".to_string())
                }
                Err(e) => Err(e.0),
            }
        }
        "review" => {
            let title = str_arg("title")?;
            let id = str_arg("itemId")?;
            let item = match str_arg("itemKind")?.as_str() {
                "edge" => ReviewItem::Edge(id),
                _ => ReviewItem::Statement(id),
            };
            let rating = match str_arg("rating")?.as_str() {
                "forgot" => Rating::Forgot,
                "hard" => Rating::Hard,
                "easy" => Rating::Easy,
                _ => Rating::Good,
            };
            match writeback::review_item(d, &title, &item, rating) {
                // 回**完整** srs：只回 due 的话，前端拿到的 Srs 其余字段是默认值，
                // 显示「明天 · 记得」时会把 interval/ease 显示成 0/2.5，一眼假。
                Ok((srs, status)) => Ok(format!(
                    "{{\"ok\":true,\"kind\":\"reviewed\",\"due\":{},\"interval\":{},\"ease\":{},\"reps\":{},\"status\":\"{}\"}}",
                    match &srs.due {
                        Some(v) => format!("\"{v}\""),
                        None => "null".to_string(),
                    },
                    srs.interval,
                    srs.ease,
                    srs.reps,
                    status
                )),
                Err(e) => Err(e.0),
            }
        }
        "rename" => {
            let old_title = str_arg("title")?;
            let new_title = str_arg("newTitle")?;
            match writeback::rename(d, &old_title, &new_title, "你") {
                Ok(o) => Ok(format!(
                    "{{\"ok\":true,\"kind\":\"renamed\",\"edgesUpdated\":{}}}",
                    o.edges_updated
                )),
                Err(e) => Err(e.0),
            }
        }
        "edge_add" => {
            let from = str_arg("title")?;
            let to = str_arg("to")?;
            let t = str_arg("type")?;
            let note = str_arg("note")?;
            match writeback::add_edge(d, &from, &to, &t, &note, "你") {
                Ok(writeback::EdgeOutcome::Added { note_id }) => Ok(format!(
                    "{{\"ok\":true,\"kind\":\"edge_added\",\"noteId\":\"{note_id}\"}}"
                )),
                Ok(_) => Ok("{\"ok\":true,\"kind\":\"edge_added\",\"noteId\":\"\"}".to_string()),
                Err(e) => Err(e.0),
            }
        }
        "edge_remove" => {
            let from = str_arg("title")?;
            let note = str_arg("noteId")?;
            match writeback::remove_edge(d, &from, &note, "你") {
                Ok(_) => Ok("{\"ok\":true,\"kind\":\"edge_removed\"}".to_string()),
                Err(e) => Err(e.0),
            }
        }
        "edge_edit" => {
            let from = str_arg("title")?;
            let note = str_arg("noteId")?;
            let new_type = a.get("type").and_then(|v| v.as_str());
            let new_note = a.get("note").and_then(|v| v.as_str());
            match writeback::edit_edge(d, &from, &note, new_type, new_note, "你", None) {
                Ok(_) => Ok("{\"ok\":true,\"kind\":\"edge_edited\"}".to_string()),
                Err(e) => Err(e.0),
            }
        }
        "import_node" => {
            // 只收「凝结认识的节点文件」：解析不了就不写（内核里同样先解析再写），
            // 半信半疑地写进去，库里会多一条打不开的脏数据。
            // 读-解析-追加导入事件-写回的业务在 writeback::import_node，
            // JNI 这层只做参数转换 + JSON 回执（S130 下沉）。
            let text = str_arg("text")?;
            match writeback::import_node(d, &text, "你") {
                Ok(title) => Ok(format!(
                    "{{\"ok\":true,\"kind\":\"imported\",\"title\":{}}}",
                    jstr(&title)
                )),
                Err(e) => Err(e.0),
            }
        }
        "aliases_set" => {
            // S203：补别名。并集语义在内核（见 writeback::set_aliases），
            // 这里只做「数组参数 → Vec<String> → JSON 回执」。
            let title = str_arg("title")?;
            let aliases: Vec<String> = a
                .get("aliases")
                .and_then(|v| v.as_arr())
                .map(|arr| arr.iter().filter_map(|x| x.as_str().map(str::to_string)).collect())
                .unwrap_or_default();
            let by = opt_str_arg("by").unwrap_or_else(|| "你".to_string());
            match writeback::set_aliases(d, &title, &aliases, &by) {
                Ok(list) => {
                    let mut out = String::from("{\"ok\":true,\"aliases\":[");
                    for (i, x) in list.iter().enumerate() {
                        if i > 0 {
                            out.push(',');
                        }
                        out.push_str(&jstr(x));
                    }
                    out.push_str("]}");
                    Ok(out)
                }
                Err(e) => Err(e.0),
            }
        }
        "node_raw" => {
            // S204：跨库复制要源文件原文。文件名规则在内核，Kotlin 不重写一遍。
            let title = str_arg("title")?;
            match writeback::node_markdown(d, &title) {
                Ok(text) => Ok(format!(
                    "{{\"ok\":true,\"title\":{},\"text\":{}}}",
                    jstr(&title),
                    jstr(&text)
                )),
                Err(e) => Err(e.0),
            }
        }
        "material_list" => {
            let out = str_arg("outDir")?;
            let items = condense::materials::list(
                std::path::Path::new(dir),
                std::path::Path::new(&out),
            );
            let mut out_json = String::from("{\"materials\":[");
            for (i, m) in items.iter().enumerate() {
                if i > 0 { out_json.push(','); }
                out_json.push_str("{\"name\":");
                out_json.push_str(&jstr(&m.name));
                out_json.push_str(&format!(",\"bytes\":{},\"extracted\":{}}}", m.bytes, m.extracted));
            }
            out_json.push_str("]}");
            Ok(out_json)
        }
        "material_put" => {
            let name = str_arg("name")?;
            let text = str_arg("text")?;
            match condense::materials::put(std::path::Path::new(dir), &name, &text) {
                Ok(saved) => Ok(format!("{{\"ok\":true,\"name\":{}}}", jstr(&saved))),
                Err(e) => Err(e),
            }
        }
        "material_archive" => {
            let name = str_arg("name")?;
            condense::materials::archive(std::path::Path::new(dir), &name)
                .map(|_| "{\"ok\":true}".to_string())
        }
        "delete_stmt" => {
            // S122：Agent 要能"真的删掉一条陈述"。内核早就实现了，安卓一直没接。
            //
            // via_ai 传 false，这是个需要解释的决定：
            // 内核里 via_ai=true 表示「AI 自己提的、自动执行的」，那种情况拒绝删 user 陈述
            // （学生的话 AI 不碰）。而这里每一张卡都要用户点「确认执行」——
            // **动作的主体是用户，AI 只是提议**。要是传 true，用户会看到"删除失败：
            // 这是你自己的话"，而他刚刚亲手点了确认，莫名其妙。
            // 提案卡上已经把"这是你的原话"写出来了，判断权在用户手里。
            let title = str_arg("title")?;
            let fid = str_arg("footnoteId")?;
            let by = opt_str_arg("by").unwrap_or_else(|| "你".to_string());
            match writeback::delete_stmt(d, &title, &fid, &by, false) {
                Ok(kind) => Ok(format!(r#"{{"ok":true,"kind":"{}"}}"#, kind.as_str())),
                Err(e) => Err(e.0),
            }
        }
        "move_stmt" => {
            // 挪陈述：源节点摘出、挂到另一个已存在的节点，脚注 id 与依据原样带走。
            // 这是"合并两个节点"唯一安全的做法——不新建、不删除，只搬家。
            let from = str_arg("from")?;
            let fid = str_arg("footnoteId")?;
            let to = str_arg("to")?;
            let by = opt_str_arg("by").unwrap_or_else(|| "你".to_string());
            match writeback::move_stmt(d, &from, &fid, &to, &by) {
                Ok(kind) => Ok(format!(r#"{{"ok":true,"kind":"{}"}}"#, kind.as_str())),
                Err(e) => Err(e.0),
            }
        }
        "delete_node" => {
            // 删整个节点：文件删掉 + 全图指向它的边一起清（内核做）。
            // 内核会拒绝含 user 陈述的节点——这条不放宽，那是产品底线。
            let title = str_arg("title")?;
            let by = opt_str_arg("by").unwrap_or_else(|| "你".to_string());
            match writeback::delete_node(d, &title, &by) {
                Ok(n) => Ok(format!(r#"{{"ok":true,"kind":"node_deleted","edges":{n}}}"#)),
                Err(e) => Err(e.0),
            }
        }
        "speak" => {
            // 口述入正文。Web 端在对话里「整理成陈述」后调 /api/speak，手机端直接用同一份实现。
            // absorbs 为空 = 纯追加（不动任何旧陈述）；非空 = 覆盖（旧陈述离场，历史挂到新陈述下）。
            let title = str_arg("title")?;
            let text = str_arg("text")?;
            let by = opt_str_arg("by").unwrap_or_else(|| "me".to_string());
            // 复习问句（S74）：AI 把学生的话整理成陈述时必须同时给一条问句，
            // 否则这张卡在复习里没有题目可露（折叠态显示的就是脚注第一行的 问「…」）。
            let question = opt_str_arg("question");
            let absorbs: Vec<String> = a
                .get("absorbs")
                .and_then(|v| v.as_arr())
                .map(|arr| arr.iter().filter_map(|x| x.as_str().map(str::to_string)).collect())
                .unwrap_or_default();
            if absorbs.is_empty() {
                let o = writeback::speak_q(d, &title, &text, question.as_deref(), &by)
                    .map_err(|e| e.0)?;
                Ok(format!(
                    r#"{{"ok":true,"kind":"spoken","footnoteId":{},"statements":{},"absorbed":0}}"#,
                    jstr(&o.footnote_id),
                    o.statements
                ))
            } else {
                match writeback::absorb_q(d, &title, &text, question.as_deref(), &absorbs, &by)
                    .map_err(|e| e.0)? {
                    writeback::AbsorbOutcome::Absorbed { footnote_id, statements, absorbed } => Ok(format!(
                        r#"{{"ok":true,"kind":"absorbed","footnoteId":{},"statements":{},"absorbed":{}}}"#,
                        jstr(&footnote_id),
                        statements,
                        absorbed
                    )),
                    // 无操作也是成功：这几条早就不在正文里、正文已有同样的话。
                    // 报成错误会让界面弹一个假的「失败」。
                    _ => Ok(r#"{"ok":true,"kind":"noop","footnoteId":"","statements":0,"absorbed":0}"#.to_string()),
                }
            }
        }
        "proposal_dismiss" => {
            // 质检台的「忽略」：从 proposals.json 删掉这条（不是标记）。
            // 实现在 core（compare::dismiss），Web 端 /api/proposals/dismiss 用的是同一份。
            let root = session_root(dir);
            let id = str_arg("id")?;
            match condense::compare::dismiss(&root.join("proposals.json"), &id) {
                Ok(n) => Ok(format!("{{\"ok\":true,\"remaining\":{n}}}")),
                Err(e) => Err(e),
            }
        }
        "goal_set_weight" => {
            // 节点侧权重：把某个节点放进目标并设档（3 核心 / 2 相关 / 1 了解），0 = 移出。
            // 逻辑在 core（goals::set_weight），Web 端 /api/goal/adjust 用的是同一份。
            let root = session_root(dir);
            let goal_id = str_arg("goalId")?;
            let node_title = str_arg("title")?;
            let weight = a.get("weight").and_then(|v| v.as_i64()).unwrap_or(0);
            let p = root.join("goals.json");
            let mut gf = std::fs::read_to_string(&p)
                .ok()
                .and_then(|s| condense::goals::GoalsFile::parse(&s).ok())
                .unwrap_or_default();
            let what = condense::goals::set_weight_by(
                &mut gf,
                &goal_id,
                &node_title,
                weight,
                by_user(&a),
            )?;
            let content = gf.to_json();
            condense::json_mini::parse_json(&content)
                .map_err(|e| format!("goals 序列化非法，拒绝写盘: {e}"))?;
            condense::fsutil::atomic_write(&p, content.as_bytes())
                .map_err(|e| format!("写 goals: {e}"))?;
            Ok(format!("{{\"ok\":true,\"what\":{}}}", jstr(&what)))
        }
        "goal_set_item_weight" => {
            // 条目侧权重（S75）：把**一条陈述/一条边说明**放进目标并设档，
            // 0 = 这条移出。逻辑在 core（goals::set_item_weight），与 PC 共用同一份。
            //
            // 与 goal_set_weight 的分工：那个是「整个节点一个档」（新建目标/AI 起草还在用），
            // 这个是抽屉里逐条标注用的——目标粒度下沉后，主要入口是它。
            let root = session_root(dir);
            let goal_id = str_arg("goalId")?;
            let node_title = str_arg("title")?;
            let item_id = str_arg("itemId")?;
            // `in` 是二分之后的写法（true = 进这次目标）。老调用方还在传 weight，
            // 兼容翻译：>=2 算在。两个字段都没有 → 按「不在」处理，不猜。
            let in_goal = match a.get("in").and_then(|v| v.as_bool()) {
                Some(b) => b,
                None => a.get("weight").and_then(|v| v.as_i64()).unwrap_or(0) >= 2,
            };
            let p = root.join("goals.json");
            let mut gf = std::fs::read_to_string(&p)
                .ok()
                .and_then(|s| condense::goals::GoalsFile::parse(&s).ok())
                .unwrap_or_default();
            let what = condense::goals::set_item_by(
                &mut gf,
                &goal_id,
                &node_title,
                &item_id,
                in_goal,
                by_user(&a),
            )?;
            let content = gf.to_json();
            condense::json_mini::parse_json(&content)
                .map_err(|e| format!("goals 序列化非法，拒绝写盘: {e}"))?;
            condense::fsutil::atomic_write(&p, content.as_bytes())
                .map_err(|e| format!("写 goals: {e}"))?;
            Ok(format!("{{\"ok\":true,\"what\":{}}}", jstr(&what)))
        }
        "goal_expand_legacy" => {
            // 旧目标（节点档）展开成条目档（S75）。启动时跑一次，幂等。
            // 返回 `changed=false` 表示没做事（本来就没有旧目标）——界面别弹提示。
            let root = session_root(dir);
            let msg = condense::goals::expand_legacy_at(&root.join("goals.json"), &root.join("nodes"))?;
            Ok(match msg {
                Some(m) => format!("{{\"ok\":true,\"changed\":true,\"msg\":{}}}", jstr(&m)),
                None => r#"{"ok":true,"changed":false,"msg":""}"#.to_string(),
            })
        }
        "goal_draft_prompt" => {
            // AI 起草目标：手机端自己发请求，内核只负责**说什么**。
            // 与 extract_prompt 同一个分法（手机已有可用的网络栈，内核不养第二套 HTTP）。
            // 提示词与节点清单拼法来自 core（PC 的 /api/goal/draft 用同一份），
            // 两边同一句话必须挑出同一批核心节点。
            let root = session_root(dir);
            let desc = str_arg("description")?.trim().to_string();
            if desc.is_empty() {
                return Err("先说一句你想学什么".into());
            }
            let digest = condense::goals::node_digest_at(&root.join("nodes"))?;
            let (system, user) = condense::dialogue::goal_draft_messages(&digest, &desc);
            Ok(format!("{{\"system\":{},\"user\":{}}}", jstr(&system), jstr(&user)))
        }
        "goal_maintain_prompt" => {
            // AI 维护**已有目标**（S85）：只产提示词，手机端自己发请求（与 goal_draft_prompt 同款分工）。
            // 两段清单在 core 拼：已覆盖的别重复建议 + 候选（新摄入优先）。
            let root = session_root(dir);
            let goal_id = str_arg("goalId")?;
            let note = opt_str_arg("note").unwrap_or_default();
            let d = condense::goals::maintain_digest_at(
                &root.join("goals.json"),
                &root.join("nodes"),
                &goal_id,
                240,
            )?;
            let (system, user) = condense::dialogue::goal_maintain_messages(
                &d.goal_title,
                &d.in_goal,
                &d.candidates,
                &note,
            );
            Ok(format!(
                "{{\"system\":{},\"user\":{},\"candidates\":{},\"truncated\":{}}}",
                jstr(&system),
                jstr(&user),
                d.candidate_total,
                d.truncated
            ))
        }
        "goal_apply_additions" => {
            // 学生勾选之后才写盘（提议与执行分开）。core 只增不减、跳过脏标题并记账。
            let root = session_root(dir);
            let goal_id = str_arg("goalId")?;
            let titles: Vec<String> = a
                .get("nodes")
                .and_then(|v| v.as_arr())
                .map(|arr| {
                    arr.iter()
                        .filter_map(|x| x.as_str().map(String::from))
                        .collect()
                })
                .unwrap_or_default();
            let r = condense::goals::apply_additions_at(
                &root.join("goals.json"),
                &root.join("nodes"),
                &goal_id,
                &titles,
            )?;
            let added = r.added.iter().map(|t| jstr(t)).collect::<Vec<_>>().join(",");
            let skipped = r
                .skipped
                .iter()
                .map(|(t, why)| format!("{{\"title\":{},\"why\":{}}}", jstr(t), jstr(why)))
                .collect::<Vec<_>>()
                .join(",");
            Ok(format!(
                "{{\"ok\":true,\"added\":[{added}],\"skipped\":[{skipped}],\"items\":{}}}",
                r.items_added
            ))
        }
        "goal_ai_review" => {
            // S254：AI 看完某节点的条目清单后落判定留痕（ai_in / ai_out），
            // 不改成员、不写 log；用户裁决和已有记录不覆盖。见 core goals::record_ai_review_at。
            let root = session_root(dir);
            let goal_id = str_arg("goalId")?;
            let title = str_arg("title")?;
            let arr = |k: &str| -> Vec<String> {
                a.get(k)
                    .and_then(|v| v.as_arr())
                    .map(|xs| xs.iter().filter_map(|x| x.as_str().map(String::from)).collect())
                    .unwrap_or_default()
            };
            let add = arr("add");
            let drop = arr("drop");
            let n = condense::goals::record_ai_review_at(
                &root.join("goals.json"),
                &root.join("nodes"),
                &goal_id,
                &title,
                &add,
                &drop,
            )?;
            Ok(format!("{{\"ok\":true,\"marked\":{n}}}"))
        }
        "goal_save" => {
            // 保存目标（AI 起草你认可 / 手动建都走这里）。
            // 逻辑在 core（goals::save_goal_at）：校验、排序、新建即激活、日志文案都只有一处，
            // PC 的 /api/goal/save 用的是同一份。
            let root = session_root(dir);
            let title = str_arg("title")?;
            let via = opt_str_arg("via").unwrap_or_else(|| "manual".into());
            let nodes = a
                .get("nodes")
                .and_then(|v| v.as_arr())
                .map(|arr| {
                    arr.iter()
                        .filter_map(|e| {
                            let t = e.get("title")?.as_str()?.to_string();
                            let w = e.get("weight").and_then(|v| v.as_i64()).unwrap_or(3);
                            Some((t, w))
                        })
                        .collect::<Vec<_>>()
                })
                .unwrap_or_default();
            let gf = condense::goals::save_goal_at(
                &root.join("goals.json"),
                &title,
                nodes,
                &via,
                None,
            )?;
            let id = gf.active.clone().unwrap_or_default();
            Ok(format!(
                "{{\"ok\":true,\"id\":{},\"count\":{}}}",
                jstr(&id),
                gf.goals.len()
            ))
        }
        "goal_create" => {
            // 手机端新建学习目标。不写 Repo（那要整个仓库上下文），
            // 直接读-改-写 <库根>/goals.json，与 goals::save 同一套纪律：
            // 序列化结果先 parse 再落盘（坏的 goals.json 会让整个 App 读不出目标）。
            let root = session_root(dir);
            let title = str_arg("title")?.trim().to_string();
            if title.is_empty() {
                return Err("目标名字不能为空".into());
            }
            let p = root.join("goals.json");
            let mut gf = std::fs::read_to_string(&p)
                .ok()
                .and_then(|s| condense::goals::GoalsFile::parse(&s).ok())
                .unwrap_or_default();
            if gf.goals.iter().any(|g| g.title == title) {
                return Err(format!("已经有叫「{title}」的目标了"));
            }
            gf.goals.push(condense::goals::Goal {
                id: condense::goals::new_goal_id(),
                title: title.clone(),
                created: condense::extract::now_shanghai(),
                note: None,
                items: std::collections::BTreeMap::new(),
                legacy_nodes: Vec::new(),
                excluded_nodes: Vec::new(),
                excluded_items: std::collections::BTreeMap::new(),
                marks: std::collections::BTreeMap::new(),
                log: vec![condense::goals::stamp_log("手机端新建")],
            });
            let content = gf.to_json();
            condense::json_mini::parse_json(&content)
                .map_err(|e| format!("goals 序列化非法，拒绝写盘: {e}"))?;
            condense::fsutil::atomic_write(&p, content.as_bytes())
                .map_err(|e| format!("写 goals: {e}"))?;
            Ok(format!("{{\"ok\":true,\"title\":{}}}", jstr(&title)))
        }
        "goal_delete" => {
            let root = session_root(dir);
            let id = str_arg("id")?;
            let p = root.join("goals.json");
            let mut gf = std::fs::read_to_string(&p)
                .ok()
                .and_then(|s| condense::goals::GoalsFile::parse(&s).ok())
                .unwrap_or_default();
            let before = gf.goals.len();
            gf.goals.retain(|g| g.id != id);
            if gf.goals.len() == before {
                return Err("没有这个目标".into());
            }
            // 删掉的正好是 active：清空，不然前端会指向一个不存在的 id
            if gf.active.as_deref() == Some(id.as_str()) {
                gf.active = None;
            }
            let content = gf.to_json();
            condense::json_mini::parse_json(&content)
                .map_err(|e| format!("goals 序列化非法，拒绝写盘: {e}"))?;
            condense::fsutil::atomic_write(&p, content.as_bytes())
                .map_err(|e| format!("写 goals: {e}"))?;
            Ok(format!("{{\"ok\":true,\"remaining\":{}}}", gf.goals.len()))
        }
        "goal_rename" => {
            // 目标改名（S84）：逻辑在 core（goals::rename_goal_at），校验/查重/log/原子写
            // 只有那一份。目标名没有引用方，这里不用碰 active / items / 任何节点文件。
            let root = session_root(dir);
            let id = str_arg("id")?;
            let title = str_arg("title")?;
            let (old, new) = condense::goals::rename_goal_at(
                &root.join("goals.json"),
                &id,
                &title,
            )?;
            Ok(format!(
                "{{\"ok\":true,\"id\":{},\"old\":{},\"title\":{}}}",
                jstr(&id),
                jstr(&old),
                jstr(&new)
            ))
        }
        "goal_set_active" => {
            // 切「当前目标」（S239）。逻辑在 core（goals::set_active_at）。
            // 空 id = 回到「全部」。
            //
            // **存在的理由**：UI 里点切换原来只写手机本地偏好，`goals.json.active`
            // 一直停在新建时那个——Agent 与用户认的不是同一个目标。对话式管理目标
            // 靠的就是这个字段，两份状态必须先对齐。
            let root = session_root(dir);
            let id = str_arg("id").unwrap_or_default();
            let active = condense::goals::set_active_at(&root.join("goals.json"), &id)?;
            Ok(match active {
                Some(a) => format!("{{\"ok\":true,\"active\":{}}}", jstr(&a)),
                None => "{\"ok\":true,\"active\":null}".to_string(),
            })
        }
        "proposals_list" => {
            // 质检台：读 <库根>/proposals.json（AI 比对报告）。没有文件 = 空提案，不是错误。
            let root = session_root(dir);
            let (generated_at, list) = condense::compare::read_proposals(&root.join("proposals.json"));
            let mut out = String::from("{\"generatedAt\":");
            out.push_str(&generated_at.map(|s| jstr(&s)).unwrap_or_else(|| "null".to_string()));
            out.push_str(",\"proposals\":[");
            for (i, p) in list.iter().enumerate() {
                if i > 0 { out.push(','); }
                out.push_str(&p.to_json());
            }
            out.push_str("]}");
            Ok(out)
        }
        "compare_run" => {
            // S256：质检台的比对流水线（D20）。core 早就有 `compare::run_compare`，
            // 但 Android 从来没调过它——proposals.json 一直是开工前那份，
            // 于是「裁决台没有消息」不是「没问题」，是**这条路根本没接上**。
            // since = "" 表示全库；正常由界面传「最新一批陈述的时间」。
            let root = session_root(dir);
            let since = opt_str_arg("since").unwrap_or_default();
            let api_key = str_arg("apiKey")?;
            let model = str_arg("model")?;
            let user = opt_str_arg("user").unwrap_or_else(|| "你".to_string());
            let (new_count, total) = condense::compare::run_compare(
                &root.join("nodes"),
                &since,
                &api_key,
                &model,
                &user,
                &root.join("proposals.json"),
            )?;
            Ok(format!(
                "{{\"ok\":true,\"newStatements\":{},\"proposals\":{}}}",
                new_count, total
            ))
        }
        "session_list" => {
            // dir 传进来的是 nodesDir；会话目录是它的**兄弟**（`<库根>/sessions`）。
            // 少了 parent() 就会去找 `nodes/sessions`——文件一直都在，只是永远读不到。
            let root = session_root(dir);
            let filter = opt_str_arg("node");
            let items = condense::session::list(root, filter.as_deref());
            let mut out = String::from("{\"sessions\":[");
            for (i, m) in items.iter().enumerate() {
                if i > 0 { out.push(','); }
                out.push_str("{\"id\":");
                out.push_str(&jstr(&m.id));
                out.push_str(",\"node\":");
                out.push_str(&jstr(&m.node));
                out.push_str(",\"created\":");
                out.push_str(&jstr(&m.created));
                out.push_str(",\"updated\":");
                out.push_str(&jstr(&m.updated));
                out.push_str(&format!(",\"turns\":{}}}", m.turns));
            }
            out.push_str("]}");
            Ok(out)
        }
        "session_load" => {
            let id = str_arg("id")?;
            condense::session::load(session_root(dir), &id)
        }
        "session_save" => {
            let id = str_arg("id")?;
            let node = str_arg("node")?;
            // msgs 是「已序列化好的消息数组」原文：core 不认识消息结构，只负责拼外壳与落盘
            let msgs = str_arg("msgs")?;
            match condense::session::save(session_root(dir), &id, &node, &msgs) {
                Ok(()) => Ok(format!("{{\"ok\":true,\"id\":{}}}", jstr(&id))),
                Err(e) => Err(e),
            }
        }
        "conflict_list" => conflict_list(dir),
        "conflict_map" => conflict_map(dir),
        "conflict_analyze" => {
            let base = str_arg("baseDir")?;
            conflict_analyze(dir, &base, &str_arg("name")?)
        }
        "conflict_apply" => {
            let base = str_arg("baseDir")?;
            let backup = str_arg("backupDir")?;
            let name = str_arg("name")?;
            let mut decisions: std::collections::BTreeMap<String, bool> = Default::default();
            match a.get("decisions") {
                Some(condense::json_mini::JsonValue::Obj(m)) => {
                    for (k, v) in m {
                        decisions.insert(k.clone(), v.as_bool().unwrap_or(false));
                    }
                }
                _ => return Err("decisions 必须是 {冲突id: bool} 对象".into()),
            }
            conflict_apply(dir, &base, &backup, &name, &decisions)
        }
        "snooze" => {
            let title = str_arg("title")?;
            match writeback::snooze(d, &title) {
                Ok(until) => Ok(format!(
                    "{{\"ok\":true,\"kind\":\"snoozed\",\"until\":\"{until}\"}}"
                )),
                Err(e) => Err(e.0),
            }
        }
        other => Err(format!("未知 op：{other}")),
    }
}

/// 所有 JNI 入口都从这里过：**panic 跨 JNI = 进程直接死**，没有任何 Kotlin 侧 catch 能救。
fn guarded<F: FnOnce() -> Result<String, String>>(f: F) -> String {
    match catch_unwind(AssertUnwindSafe(f)) {
        Ok(Ok(s)) => s,
        Ok(Err(e)) => format!("ERR:{e}"),
        Err(_) => "ERR:panic".to_string(),
    }
}

/// 原样返回。**只用于基准**：把「跨语言拷贝」的成本从「解析计算」里剥出来，
/// 否则量出来的是 read + write 的耗时，很容易被误当成边界开销。
pub fn echo(s: &str) -> String {
    s.to_string()
}

// **故意不加 `#[cfg(target_os = "android")]`**：加了之后宿主编出来的 .dylib 里
// 一个 JNI 符号都没有，于是「边界通不通」这条判据只能等 NDK 就位才能验。
// 而 JNI 符号表在链接期不依赖 libjvm（运行时才通过 JNIEnv 拿到函数表），
// 所以宿主也能编、也能被 JVM 加载——这让探针可以拆成两段：先验边界（本机），再验装机（模拟器）。
mod jni_bridge {
    use super::*;
    use jni::objects::{JClass, JString};
    use jni::sys::jstring;
    use jni::JNIEnv;

    fn to_jstring(env: &mut JNIEnv, s: String) -> jstring {
        match env.new_string(s) {
            Ok(js) => js.into_raw(),
            Err(_) => std::ptr::null_mut(),
        }
    }

    // Rust 2024：导出符号要写成 unsafe(no_mangle)
    #[unsafe(no_mangle)]
    pub extern "system" fn Java_com_qql2_condense_core_CoreBridge_nativeVersion(
        mut env: JNIEnv,
        _class: JClass,
    ) -> jstring {
        to_jstring(&mut env, guarded(|| Ok(version_string())))
    }

    // Rust 2024：导出符号要写成 unsafe(no_mangle)
    #[unsafe(no_mangle)]
    pub extern "system" fn Java_com_qql2_condense_core_CoreBridge_nativeExtractPrompt(
        mut env: JNIEnv,
        _class: JClass,
        raw_dir: JString,
        nodes_dir: JString,
        name: JString,
    ) -> jstring {
        let r: String = match env.get_string(&raw_dir) { Ok(v) => v.into(), Err(_) => return to_jstring(&mut env, "ERR:路径不是合法 UTF-8".into()) };
        let n: String = match env.get_string(&nodes_dir) { Ok(v) => v.into(), Err(_) => return to_jstring(&mut env, "ERR:路径不是合法 UTF-8".into()) };
        let f: String = match env.get_string(&name) { Ok(v) => v.into(), Err(_) => return to_jstring(&mut env, "ERR:材料名不是合法 UTF-8".into()) };
        to_jstring(&mut env, guarded(|| extract_prompt(&r, &n, &f)))
    }

    /// S192：分段提示词（正文由 Kotlin 传进来）。
    #[unsafe(no_mangle)]
    pub extern "system" fn Java_com_qql2_condense_core_CoreBridge_nativeExtractPromptText(
        mut env: JNIEnv,
        _class: JClass,
        raw_dir: JString,
        nodes_dir: JString,
        name: JString,
        text: JString,
    ) -> jstring {
        let r: String = match env.get_string(&raw_dir) { Ok(v) => v.into(), Err(_) => return to_jstring(&mut env, "ERR:路径不是合法 UTF-8".into()) };
        let n: String = match env.get_string(&nodes_dir) { Ok(v) => v.into(), Err(_) => return to_jstring(&mut env, "ERR:路径不是合法 UTF-8".into()) };
        let f: String = match env.get_string(&name) { Ok(v) => v.into(), Err(_) => return to_jstring(&mut env, "ERR:材料名不是合法 UTF-8".into()) };
        let t: String = match env.get_string(&text) { Ok(v) => v.into(), Err(_) => return to_jstring(&mut env, "ERR:正文不是合法 UTF-8".into()) };
        to_jstring(&mut env, guarded(|| extract_prompt_text(&r, &n, &f, &t)))
    }

    #[unsafe(no_mangle)]
    pub extern "system" fn Java_com_qql2_condense_core_CoreBridge_nativeExtractApply(
        mut env: JNIEnv,
        _class: JClass,
        raw_dir: JString,
        nodes_dir: JString,
        out_dir: JString,
        name: JString,
        content: JString,
        model: JString,
    ) -> jstring {
        let r: String = match env.get_string(&raw_dir) { Ok(v) => v.into(), Err(_) => return to_jstring(&mut env, "ERR:路径不是合法 UTF-8".into()) };
        let n: String = match env.get_string(&nodes_dir) { Ok(v) => v.into(), Err(_) => return to_jstring(&mut env, "ERR:路径不是合法 UTF-8".into()) };
        let o: String = match env.get_string(&out_dir) { Ok(v) => v.into(), Err(_) => return to_jstring(&mut env, "ERR:路径不是合法 UTF-8".into()) };
        let f: String = match env.get_string(&name) { Ok(v) => v.into(), Err(_) => return to_jstring(&mut env, "ERR:材料名不是合法 UTF-8".into()) };
        let c: String = match env.get_string(&content) { Ok(v) => v.into(), Err(_) => return to_jstring(&mut env, "ERR:模型返回不是合法 UTF-8".into()) };
        let m: String = match env.get_string(&model) { Ok(v) => v.into(), Err(_) => return to_jstring(&mut env, "ERR:模型名不是合法 UTF-8".into()) };
        to_jstring(&mut env, guarded(|| extract_apply(&r, &n, &o, &f, &c, &m)))
    }

    #[unsafe(no_mangle)]
    pub extern "system" fn Java_com_qql2_condense_core_CoreBridge_nativeOp(
        mut env: JNIEnv,
        _class: JClass,
        dir: JString,
        name: JString,
        args: JString,
    ) -> jstring {
        let d: String = match env.get_string(&dir) {
            Ok(v) => v.into(),
            Err(_) => return to_jstring(&mut env, "ERR:路径不是合法 UTF-8".to_string()),
        };
        let n: String = match env.get_string(&name) {
            Ok(v) => v.into(),
            Err(_) => return to_jstring(&mut env, "ERR:op 名不是合法 UTF-8".to_string()),
        };
        let a: String = match env.get_string(&args) {
            Ok(v) => v.into(),
            Err(_) => return to_jstring(&mut env, "ERR:参数不是合法 UTF-8".to_string()),
        };
        to_jstring(&mut env, guarded(|| op(&d, &n, &a)))
    }

    #[unsafe(no_mangle)]
    pub extern "system" fn Java_com_qql2_condense_core_CoreBridge_nativeFilenameForTitle(
        mut env: JNIEnv,
        _class: JClass,
        title: JString,
    ) -> jstring {
        let t: String = match env.get_string(&title) {
            Ok(v) => v.into(),
            Err(_) => return to_jstring(&mut env, "ERR:标题不是合法 UTF-8".to_string()),
        };
        to_jstring(&mut env, filename_for_title(&t))
    }

    #[unsafe(no_mangle)]
    pub extern "system" fn Java_com_qql2_condense_core_CoreBridge_nativeApprove(
        mut env: JNIEnv,
        _class: JClass,
        dir: JString,
        title: JString,
    ) -> jstring {
        let d: String = match env.get_string(&dir) {
            Ok(v) => v.into(),
            Err(_) => return to_jstring(&mut env, "ERR:路径不是合法 UTF-8".to_string()),
        };
        let t: String = match env.get_string(&title) {
            Ok(v) => v.into(),
            Err(_) => return to_jstring(&mut env, "ERR:标题不是合法 UTF-8".to_string()),
        };
        to_jstring(&mut env, guarded(|| approve(&d, &t)))
    }

    #[unsafe(no_mangle)]
    pub extern "system" fn Java_com_qql2_condense_core_CoreBridge_nativeSnapshot(
        mut env: JNIEnv,
        _class: JClass,
        dir: JString,
    ) -> jstring {
        let input: String = match env.get_string(&dir) {
            Ok(v) => v.into(),
            Err(_) => return to_jstring(&mut env, "ERR:路径不是合法 UTF-8".to_string()),
        };
        to_jstring(&mut env, guarded(|| snapshot(&input)))
    }

    #[unsafe(no_mangle)]
    pub extern "system" fn Java_com_qql2_condense_core_CoreBridge_nativeEcho(
        mut env: JNIEnv,
        _class: JClass,
        s: JString,
    ) -> jstring {
        let input: String = match env.get_string(&s) {
            Ok(v) => v.into(),
            Err(_) => return to_jstring(&mut env, "ERR:入参不是合法 UTF-8".to_string()),
        };
        to_jstring(&mut env, echo(&input))
    }

    #[unsafe(no_mangle)]
    pub extern "system" fn Java_com_qql2_condense_core_CoreBridge_nativeRoundtrip(
        mut env: JNIEnv,
        _class: JClass,
        md: JString,
    ) -> jstring {
        let input: String = match env.get_string(&md) {
            Ok(s) => s.into(),
            Err(_) => return to_jstring(&mut env, "ERR:入参不是合法 UTF-8".to_string()),
        };
        to_jstring(&mut env, guarded(|| node_roundtrip(&input)))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// 探针判据：用**共享 fixture**（和内核测试同一批文件）跑 read → write，
    /// 逐字节必须相同。手写的小样例不行——它不含 srs/edges/built 这些段，
    /// 写出来必然「多出几行」，那验的是样例不是往返。
    #[test]
    fn 共享fixture往返逐字节一致() {
        let dir = std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("../../core/tests/fixtures");
        let mut checked = 0;
        for e in std::fs::read_dir(&dir).expect("找不到 core/tests/fixtures") {
            let p = e.expect("读目录").path();
            if p.extension().is_none_or(|x| x != "md") {
                continue;
            }
            let md = std::fs::read_to_string(&p).expect("读 fixture");
            let out = node_roundtrip(&md).unwrap_or_else(|e| panic!("{}: {e}", p.display()));
            assert_eq!(out, md, "{}: 读→写必须逐字节一致", p.display());
            checked += 1;
        }
        assert!(checked >= 5, "fixture 太少（{checked}），探针不算过");
    }

    #[test]
    fn 解析失败返回错误而不是崩溃() {
        let e = node_roundtrip("没有 frontmatter").unwrap_err();
        assert!(!e.is_empty());
    }

    #[test]
    fn 崩溃被拦住() {
        let s = guarded(|| panic!("故意炸"));
        assert_eq!(s, "ERR:panic");
    }

    /// S122：删 / 挪 / 删节点三个 op 必须真的接进 JNI 分发。
    ///
    /// 判据不是"返回成功"（那得造一套节点文件），而是**错误来自 writeback**：
    /// 喂一个不存在的节点，能走到「找不到节点文件」就说明分支注册了、
    /// 参数名对得上、内核函数也调到了。未知 op 的错误必须明显不同。
    #[test]
    fn 删与挪的_op_都接进分发了() {
        let d = std::env::temp_dir().to_string_lossy().into_owned();
        let cases = [
            (
                "delete_stmt",
                r#"{"title":"__s122_missing__","footnoteId":"x"}"#,
            ),
            (
                "move_stmt",
                r#"{"from":"__s122_missing__","footnoteId":"x","to":"__other__"}"#,
            ),
            ("delete_node", r#"{"title":"__s122_missing__"}"#),
        ];
        for (name, args) in cases {
            let e = op(&d, name, args).expect_err("节点不存在时应当报错");
            assert!(
                e.contains("找不到节点"),
                "{name} 没走到 writeback（可能是 op 没注册或参数名不对）：{e}"
            );
        }
        let unknown = op(&d, "__no_such_op__", "{}").expect_err("未知 op 应当报错");
        assert!(
            !unknown.contains("找不到节点"),
            "未知 op 不该走到写回分支：{unknown}"
        );
    }
}
