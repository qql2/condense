/**
 * extract —— P0-3 图谱构建流水线
 *
 * 原材料（data/raw 下每个 .md，带行号喂给模型）→ deepseek-flash 提取 → 同名合并 →
 * 节点文件（data/nodes/<title>.md）+ 引文逐字校验报告。
 *
 * 提取 prompt 逐字移植自 P0-1 探针（scripts/p01_model_probe.py，15/15、缺引文 0/348 的
 * 验证版），一行不改——它是被实测验证过的，重写就是无谓回归。
 *
 * 去重设计参照 Cortex（_cortex_ref/docs/core-design.md §3.1「源头归一」）：
 *   ① 提取前：已有节点名 → 候选清单投喂进 prompt（<known_concepts> 段，纪律①
 *      逐字用规范名），源头避免异名分叉；
 *   ② 提取后：同名（归一化后相等）→ 合并进同一节点文件（qql2 拍板 D6=A）；
 *   ③ 近重复：bigram 候选对**只告警不合并**——Cortex 明确「检索只做高召回，
 *      不做合并判定」，Condense 封箱清单同款态度（自动去重待观察）。
 *   与 Cortex 的差异：v0.1 格式无 aliases，别名回流闭环不做；清单只投 canonical。
 */

use std::collections::{BTreeMap, HashSet};
use std::fs;
use std::path::Path;
use std::time::{SystemTime, UNIX_EPOCH};

use crate::json_mini::parse_json;
use crate::node_file::{plan_filenames, question_of, read_node, validate_citations, write_node, Actor,
    CondenseNode, Citation, Edge, Footnote, SourceKind, Statement, Srs, is_node_path};
use crate::writeback::{Event, STATUS_CANDIDATE};
use crate::fsutil::atomic_write;

/// 默认网关（S232 换域名）。Packycode 在 2026-12-13 把请求域名从
/// `www.packyapi.ai` 换成了 `slb-v1.api.fan`，老域名实测已连不上
/// （`curl -m 12` 拿不到任何响应，`http=000`）。
///
/// 这个常量只是**兜底**：真正的端点由封装层用 [set_api_base] 注入（桌面端读
/// `CONDENSE_API_BASE`，手机端读用户设置）。但手机端目前还没接注入，所以出题/判卷
/// 实际用的就是这里——换域名时它必须跟着换，否则那条路会静默全挂。
pub const BASE_URL: &str = "https://slb-v1.api.fan/v1/chat/completions";
pub const DEFAULT_MODEL: &str = "deepseek-flash"; // P0-1 关账定档（findings §七）
pub const MAX_TOKENS: i64 = 65536; // P0-1 实测渠道上限（16384 会截断）
/// 单次模型调用的总时长上限。ureq 的 .timeout() 是整次调用（连接+发送+读完），
/// 不是读空闲——v3 提示词输出大（单篇 15-20 节点的 JSON），大文档生成远超 3 分钟，
/// 180s 会把「正在正常生成」的大文档掐死（23:40 全量重跑实测：10/25 反复栽在同一类文档）。
pub const TIMEOUT_SECS: u64 = 900;

/// 端点：默认官方，**由封装层注入**（S12-2）。
///
/// 内核不读环境变量——这是分层的第一条硬律。桌面端在启动时读 `CONDENSE_API_BASE`
/// 再调 [set_api_base]；手机端从「对话设置」里读用户填的地址。两边都不需要内核知道
/// 「环境变量」或「SharedPreferences」是什么东西。
///
/// 为什么用全局开关而不是把它塞进每个函数参数：端点是一个**进程级**的部署选择
/// （官方 / 镜像 / 本地 mock），它不随一次调用变化。给它加参数会把 20 多个
/// `call_model(api_key, model, …)` 变成 `call_model(cfg, …)`，收益只是好看一点。
static API_BASE: std::sync::RwLock<Option<String>> = std::sync::RwLock::new(None);

/// 设置端点。传 `None` 回到官方地址（测试与「恢复默认」都用它）。
pub fn set_api_base(base: Option<String>) {
    *API_BASE.write().expect("端点锁被毒化") = base.filter(|s| !s.trim().is_empty());
}

fn api_base() -> String {
    API_BASE
        .read()
        .expect("端点锁被毒化")
        .clone()
        .unwrap_or_else(|| BASE_URL.to_string())
}

/* ── Cortex §3.1 检索参数（原值移植） ── */
/// 短名阈值：归一化后 < 4 字符（ref / Vue / SSR）只认整词边界命中，
/// 否则 ref 会污染 preference。
pub const SHORT_NAME_CHARS: usize = 4;
/// 准入覆盖率：名字的 bigram 至少一半出现在文档里才算候选（比例而非绝对数，理由见 Cortex）。
pub const MIN_COVERAGE: f64 = 0.5;
/// 清单上限（控提示词体积；截断必须记账）。
pub const MAX_KNOWN: usize = 64;

pub const EXTRACTION_SYSTEM_PROMPT: &str = r#"你是知识图谱编译引擎（切片工，不是作者）。从原材料里切出概念节点，并给出概念间的关系边。

硬规则（违反任何一条即为废品）：
1. 陈述（content）的主语必须是本概念本身，独立成立。原文的逐字摘抄不许放进 content——摘抄只能作为引文支撑陈述。
2. 每条陈述必须标 kind：
   - "ai_written"：材料里有依据。citations 必须非空，每条引文给出 file（文件名）、line（行号）、quote（从原文逐字复制，含标点，不许改写删节）。
   - "ai_inferred"：材料里没有、来自你的训练知识。citations 必须为空数组。这类陈述要克制，宁缺毋滥。
3. 边的 type 只能是五类之一：Base（概念基础）/ Child（上下级）/ Use（使用）/ Mention（提及）/ Contradicts（矛盾）。
   note 必须用一句话说清这两个概念具体是什么关系，禁止「两者相关」「有关联」这类空话——写不出具体关系就别建这条边。
   3.5 **边覆盖率（硬要求）**：除了材料里完全独立、不与其他任何概念发生关系的概念，每个节点至少要有 1 条边。
   你的某条陈述如果提到了另一个节点（「A 使用 B」「A 属于 B」「A 与 B 相反」），edges 里必须有一条对应关系；
   只把关系写进陈述、不建边，等于图上留下孤立节点。输出前自检：扫一遍 nodes，凡是与其他概念有明确关系的，edges 里都要有它。
4. 不许编造材料里没有的引文。line 是该句在原文件中的行号（原文带行号提供）。
5. 只输出符合 schema 的 JSON。
6. 粒度（图谱好不好用全看这一条，违反即废品）：
   - 覆盖率优先：材料里讲到的每个独立事实都必须落到某个节点上。粒度变细 = 节点更多更聚焦，**不是**陈述更少——漏提同样算废品。
   - 一个节点只装一个概念：它的全部陈述必须关于同一件事。发现「其实在讲 A 和 B 两件事」，就把 B 拆出去单建节点。
   - 一条陈述只讲一件事：不许用「并且 / 同时 / 此外 / 也可以」把两个事实缝成一句，缝了就拆成两条。
   - 关系里的另一个概念要建节点：一条陈述若在讲「本概念 与 X」是什么关系，X 必须单独成节点（要有它自己的陈述），本节点只留「本概念本身是什么 / 怎么样」，两者关系写进 edges 的 note。不许把跨概念的关系堆在本节点的陈述里。
   - **关系优先，同一件事只存一处**：与别的概念的关系只写进 edges 的 note；本节点的陈述只留「本概念本身是什么 / 怎么样」。
     同一个信息不许同时出现在本节点的陈述和本节点某条关系的 note 里——note 已经说清的，陈述里就不要再抄一遍。
     · 正例：本节点与 X 的关系写进 note；本节点只留「本节点自己是什么 / 怎么样」。
     · 反例：note 写「需经 USB 转串口转换线才能实现 Console 功能」，陈述又写一遍「需要用 USB 转串口的转换线才能实现 Console 功能」——同一句话说两遍，冗余。
     · 只有 edges 里**没有**这条关系时，才把「本概念与 X 的关系」写进陈述——同时要在 edges 里补上这条关系。
   - 每个节点 1-5 条陈述。超过 5 条 = 混进了别的概念，那就**拆**（拆不是删：拆走的每一条都必须在它自己的新节点里出现，不许为了减少条数而省略材料里的事实）。
   - 别碎成渣：拆出来的节点必须能独立成立（写得出「X 是什么 / 怎么样」）。纯参数名、枚举值、属性清单不单建节点，留在所属概念的陈述里，但一条陈述只讲一个。
   - 孤立可读（硬要求）：把节点标题和它的陈述单独抽出来、**不参照任何其他节点**，读者也必须看得懂。
     ① 标题自带所属语境：写「defineModel 的 default 值导致父子不同步」，不写「default 值导致的父子不同步」——
        脱离所属概念就不知道在说谁的，标题一律带上它的概念前缀。
     ② 带不上语境的（或带上前缀后标题已不像一个概念），说明它压根不是独立概念——**别拆**，
        留在所属概念的陈述里，用一条陈述讲清楚。
7. 同名消歧（跨技术栈防混锅，违反即废品）：
   - <known_concepts> 里每个规范名标了它已收的材料。与你手里的「原材料文件」对比：不同技术栈/库/生态（例如图谱里的「异步组件」收的是 Vue 官方文档，你手里是 React 文档），同名即不同物。
   - 新概念的 title 必须带限定定语：「React 异步组件」「Vue 的 Suspense」，绝不复用旧名——旧节点里的 Vue 陈述会和你的 React 陈述混在一个节点里，互相污染拆不干净。
   - 判断不了同不同：加定语新建。宁拆勿并——拆开的节点各自干净，顶多多一个节点；混并的节点两种框架的陈述交错，拆不回来。
   - 正例：清单有「异步组件（已收材料：官方-异步组件.md）」，你切的是 React-异步组件.md → 新建「React 异步组件」，它和「异步组件」之间想建立关系就建 Mention/Contradicts 边。
   - 反例：把 React 的陈述直接写进「异步组件」——两种框架的定义互相污染。
8. 每条陈述必须配一个**问题**（question）——复习时它是卡片正面，陈述本身是背面答案。
   - 问题要自足：单独看也知道在问什么（带上主语，别写「它怎么样」）。
   - 不许是是非题（答案只有对/错）或选择题，要让人真的回忆得出一段内容。
   - **不许在问题里泄露答案的关键词**：问「v-model 用在组件上会展开成什么？」，
     别问「v-model 是不是展开成 modelValue prop？」。"#;

pub const FORMAT_ANCHOR: &str = "\n\n输出要求：只输出一个 JSON 对象，禁止 markdown 代码围栏和任何解释文字。结构：\
{\"nodes\":[{\"title\":\"概念名\",\"statements\":[{\"content\":\"…\",\"question\":\"卡片正面要问的话\",\"kind\":\"ai_written 或 ai_inferred\",\
\"citations\":[{\"file\":\"文件名\",\"line\":行号,\"quote\":\"逐字原文\"}]}]}],\
\"edges\":[{\"from\":\"概念A\",\"to\":\"概念B\",\"type\":\"Base|Child|Use|Mention|Contradicts\",\"note\":\"一句话具体关系\"}]}\
\n\
边的 from/to 必须与 nodes 里某个 title **逐字相同**（连括号、书名号、标点都一样）。\
也可以写它在 nodes 里的 id（两种都认），但必须与被引用的那个节点一致。\
只写简称或另起一个名字，这条边会被整条丢掉——宁可把 title 抄全，也不要缩写。\
字段名固定是 from / to / type / note，不许写成 source / target——换了名字同样会被丢掉。";

/* ────────────────────────── Cortex §3.1 检索原语 ────────────────────────── */

/// Cortex 同款归一：小写 + 去空白 + 去 ASCII 标点（检索侧宽口径，不承担同实体判定）。
pub fn normalize_name(name: &str) -> String {
    name.to_lowercase()
        .chars()
        .filter(|c| !c.is_whitespace() && !c.is_ascii_punctuation())
        .collect()
}

/// 字符 bigram（单字名退化为空集——只能靠整词路径命中）。
fn bigrams(s: &str) -> HashSet<String> {
    let cs: Vec<char> = s.chars().collect();
    let mut out = HashSet::new();
    for w in cs.windows(2) {
        out.insert(w.iter().collect::<String>());
    }
    out
}

/// 短名整词边界命中检查（在原文里找 `name` 的独立词出现）。
///
/// 两条实测修正（S126）：
/// - **大小写不敏感**：`name` 是归一化过的（小写），原文却是原样大小写。
///   拿 `vue` 去 `Vue 的响应式…` 里 find 永远找不到，规范名进不了 known_concepts。
/// - **汉字不算 word char**：中文正文没有空格，「响应式」后面紧跟「系」是正常句子。
///   用 `is_alphanumeric()` 判边界时汉字也算词内字符，中文短名几乎永远命中不了。
///   边界只对 ASCII 词（ref / preference 这类）有意义，那才是要防的子串污染。
fn word_boundary_hit(doc: &str, name: &str) -> bool {
    if name.is_empty() {
        return false;
    }
    let hay = doc.to_lowercase();
    let needle = name.to_lowercase();
    let is_word = |c: char| c.is_ascii_alphanumeric() || c == '_';
    let mut from = 0;
    while let Some(pos) = hay[from..].find(&needle) {
        let a = from + pos;
        let b = a + needle.len();
        let before = hay[..a].chars().next_back();
        let after = hay[b..].chars().next();
        let ok = before.map_or(true, |c| !is_word(c)) && after.map_or(true, |c| !is_word(c));
        if ok {
            return true;
        }
        from = b;
    }
    false
}

/// 提取前消费者：文档正文 → 候选已有节点（源头归一）。
/// 返回 (选中的规范名列表, 因上限被截断的条数——截断必须记账)。
pub fn select_known_concepts(doc_text: &str, existing_titles: &[String]) -> (Vec<String>, usize) {
    let norm_doc = normalize_name(doc_text);
    let mut scored: Vec<(usize, String)> = Vec::new();
    for t in existing_titles {
        let n = normalize_name(t);
        if n.is_empty() {
            continue;
        }
        if n.chars().count() < SHORT_NAME_CHARS {
            if word_boundary_hit(doc_text, &n) {
                scored.push((usize::MAX, t.clone())); // 整词命中优先
            }
            continue;
        }
        let nb = bigrams(&n);
        if nb.is_empty() {
            continue;
        }
        let hit = nb.iter().filter(|b| norm_doc.contains(b.as_str())).count();
        if (hit as f64) / (nb.len() as f64) >= MIN_COVERAGE {
            scored.push((hit, t.clone()));
        }
    }
    scored.sort_by(|a, b| b.0.cmp(&a.0).then(a.1.cmp(&b.1))); // 命中数降序，平手按名稳定
    let dropped = scored.len().saturating_sub(MAX_KNOWN);
    (
        scored.into_iter().take(MAX_KNOWN).map(|(_, t)| t).collect(),
        dropped,
    )
}

/// 渲染 `<known_concepts>` 段（Cortex 契约：空清单整段省略；隔离标注；纪律锚点）。
pub fn render_known_concepts(
    known: &[String],
    srcs: &std::collections::HashMap<String, String>,
    dropped: usize,
) -> String {
    if known.is_empty() {
        return String::new();
    }
    let mut s = String::from("\n\n<known_concepts>\n下面是知识图谱里已经存在的概念名（规范名）及各自已收的材料。\n\
        纪律：① 如果你要切的实体与其中某个是同一个东西，该节点的 title 必须逐字等于规范名，不许用文档里的另一种叫法另起名字；\n\
        ② 如果讲的是不同的东西，就照常新建，不要硬凑；\n\
        ③ 这段清单只是名字参考，不是可截取素材——不许从这段里切任何陈述或引文；\n\
        ④ 消歧：对比规范名已收的材料与你手里的「原材料文件」——不同技术栈/库/生态则同名即不同物，新概念 title 必须带限定定语（如「React 异步组件」），绝不复用旧名。\n规范名：");
    for k in known {
        match srcs.get(k) {
            Some(v) => s.push_str(&format!("\n- {k}（已收材料：{v}）")),
            None => s.push_str(&format!("\n- {k}")),
        }
    }
    if dropped > 0 {
        s.push_str(&format!("\n（另有 {dropped} 个候选因上限截断未列出）"));
    }
    s.push_str("\n</known_concepts>");
    s
}

/* ────────────────────────── 提取调用与宽松解析 ────────────────────────── */

pub fn numbered_text(text: &str) -> String {
    text.lines()
        .enumerate()
        .map(|(i, l)| format!("{}|{}", i + 1, l))
        .collect::<Vec<_>>()
        .join("\n")
}

/// JSON 字符串转义（拼请求体用；json_mini 只管解析）。
pub fn json_escape(s: &str) -> String {
    let mut out = String::with_capacity(s.len() + 8);
    for c in s.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            '\u{08}' => out.push_str("\\b"),
            '\u{0c}' => out.push_str("\\f"),
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out
}

/// Cortex 实测教训：deepseek 系 400 "does not support json_schema"——不用结构化路径，
/// 宽松解析兜底。
///
/// ## 为什么不是「找第一个 { 、最后一个 }」
///
/// 那两行在五种真实输出上都会切错（S80 实测，前三种会让**整篇提取失败**）：
/// 1. 模型把 JSON 分两段围栏写（`…{json}… 补充说明 …{另一段}`）→ 切出两段拼一起；
/// 2. JSON 后面跟一句解释，解释里有花括号（「这里 {花括号} 只是举例」）→ 尾巴被算进 JSON；
/// 3. 被 max_tokens 截断 → 没有收尾的 `}` → 直接报错，一句都拿不到；
/// 4. 正文先写一句带花括号的说明 → 首个 `{` 根本不是结果对象；
/// 5. 网关在外面包一层 `{"result": …}` → 取到外壳，解析出 0 个节点却一声不吭。
///
/// 现在的做法：
/// - **括号配平扫描**（跳过字符串字面量与转义）切出每一个候选对象，而不是按首尾下标硬截；
/// - **挑顶层 `nodes`/`edges` 是数组的那个**：提取结果的形状认得出，说明里的假对象、
///   计数摘要、网关多包的一层外壳都让位；
/// - 有代码围栏时**先在第一个围栏里找**，那通常就是模型放 JSON 的地方；
/// - 全都配不平说明被截断，退一步修补——切到最后一个字符串之外的 `}`，补齐没闭合的括号。
///   修补能救回"前面已经写好的那些节点"，比整篇丢光好得多。
///
/// S80 补测又逼出两种形状，一并记在这里：正文先写一句带花括号的说明（首个 `{` 根本不是
/// 结果对象）、以及网关把结果包在 `{"result": ...}` 里（旧代码取到外壳，解析出 0 个节点
/// 却一声不吭）。静默拿到 0 个节点，比直接报错更难查。
///
/// S126 又补一条：光看「有没有 `"nodes"` 这个子串」**修不好外壳**——外壳本身也含内层
/// 的 `"nodes"`。必须真的把对象解析开，看顶层 `nodes`/`edges` 是不是数组（[looks_like_extraction]）。
pub fn loose_object(content: &str) -> Result<String, String> {
    let text = content.trim();
    // 候选区域：先只看第一个代码围栏，再整篇。围栏优先不是优化，是正确性——
    // 围栏外那句「我按 {节点, 边} 的结构给你」不带 JSON，不该参与竞争。
    let mut regions: Vec<&str> = Vec::new();
    if let Some(a) = text.find("```") {
        let after = &text[a + 3..];
        let after = after.trim_start_matches("json").trim_start();
        let end = after.find("```").unwrap_or(after.len());
        regions.push(&after[..end]);
    }
    regions.push(text);

    // 两种兜底分开记：截断修补出来的（真结果）优先于「完整但形状不对」的假对象。
    // 合成一个 fallback 时，说明里的假对象先占坑，截断修补就永远没机会（S126 实测）。
    let mut plain: Option<String> = None;
    let mut repaired: Option<String> = None;
    for region in regions {
        let mut from = 0usize;
        while let Some(rel) = region.get(from..).and_then(|s| s.find('{')) {
            let start = from + rel;
            let body = &region[start..];
            if let Some(obj) = balanced_prefix(body) {
                if looks_like_extraction(&obj) {
                    return Ok(obj);
                }
                // 认不出就先留着当最低兜底，继续往后找——别急着把假对象当结果交出去。
                if plain.is_none() {
                    plain = Some(obj);
                }
            } else {
                // 配不平 = 截断，或者说明里有个没闭合的括号。修补只作兜底；
                // **不 break** —— 后面可能还跟着一个完整的结果对象，它比修补结果可靠。
                if repaired.is_none() {
                    let r = repair_truncated(body);
                    if r.as_deref().is_some_and(looks_like_extraction) {
                        return Ok(r.unwrap());
                    }
                    repaired = r;
                }
            }
            from = start + 1;
        }
    }
    repaired.or(plain).ok_or_else(|| "响应里没有完整 JSON 对象".into())
}

/// 提取结果的形状：顶层 `nodes` 或 `edges` 得是**数组**。
///
/// 只看「字符串里有没有 `"nodes"`」不够：网关外壳 `{"result":{…}}`、说明里的
/// `{"nodes":2,"edges":1}` 都含这个子串，却都不是结果——把它们交出去就是
/// 「解析成功、0 个节点」这种最难查的静默失败（S126）。
fn looks_like_extraction(obj: &str) -> bool {
    let Ok(v) = parse_json(obj) else { return false };
    // S170：网关/模型换字段名是常态。实测有整篇回 `concepts` 而不是 `nodes`
    // （2026-12-04 09:45，直接导致「没切出任何节点」）。形状判定必须认别名，
    // 否则内核会把它当成「说明里的假对象」丢掉。
    ["nodes", "concepts", "edges", "relations", "links"]
        .iter()
        .any(|k| v.get(k).and_then(|x| x.as_arr()).is_some())
}

/// 从 `{` 起做括号配平，配平到 0 就切出这个对象。字符串里的括号与转义引号都不算结构。
fn balanced_prefix(body: &str) -> Option<String> {
    let mut depth = 0i32;
    let mut in_str = false;
    let mut esc = false;
    for (i, c) in body.char_indices() {
        if in_str {
            if esc {
                esc = false;
            } else if c == '\\' {
                esc = true;
            } else if c == '"' {
                in_str = false;
            }
            continue;
        }
        match c {
            '"' => in_str = true,
            '{' | '[' => depth += 1,
            '}' | ']' => {
                depth -= 1;
                if depth == 0 {
                    return Some(body[..i + c.len_utf8()].to_string());
                }
            }
            _ => {}
        }
    }
    None
}

/// 截断修补：切到最后一个「字符串之外」的 `}`，再把没闭合的括号补齐。
/// 半截的那条陈述丢掉，前面写完整的那些保住。
fn repair_truncated(body: &str) -> Option<String> {
    let mut in_str = false;
    let mut esc = false;
    let mut last_close: Option<usize> = None;
    for (i, c) in body.char_indices() {
        if in_str {
            if esc {
                esc = false;
            } else if c == '\\' {
                esc = true;
            } else if c == '"' {
                in_str = false;
            }
            continue;
        }
        match c {
            '"' => in_str = true,
            '}' => last_close = Some(i),
            _ => {}
        }
    }
    let cut = last_close?;
    let mut prefix = body[..=cut].trim_end_matches([' ', '\n', '\r', '\t', ',']).to_string();
    // 补上 prefix 里没闭合的括号（栈顶先补）
    let mut stack: Vec<char> = Vec::new();
    let mut in_str = false;
    let mut esc = false;
    for c in prefix.chars() {
        if in_str {
            if esc {
                esc = false;
            } else if c == '\\' {
                esc = true;
            } else if c == '"' {
                in_str = false;
            }
            continue;
        }
        match c {
            '"' => in_str = true,
            '{' => stack.push('}'),
            '[' => stack.push(']'),
            '}' | ']' => {
                stack.pop();
            }
            _ => {}
        }
    }
    while let Some(closer) = stack.pop() {
        prefix.push(closer);
    }
    if prefix.is_empty() {
        return None;
    }
    Some(prefix)
}

pub struct RawStatement {
    pub content: String,
    /// 复习卡片的正面（D22）：大模型把这条陈述改写成的问题；没有就退化成「陈述 N」
    pub question: Option<String>,
    pub kind: SourceKind,
    pub citations: Vec<Citation>,
}
pub struct RawNode {
    pub title: String,
    pub statements: Vec<RawStatement>,
}
pub struct RawEdge {
    pub from: String,
    pub to: String,
    pub etype: String,
    pub note: String,
    /// S129：这条边来自哪份材料。以前 `apply_edges` 拿不到 src 上下文，
    /// 于是 AI 建的边在节点里没有出处，改材料重提时也只能靠缓存 meta 猜。
    pub src: String,
}

/// 引文行号：schema 要求整数，但宽松输出里模型常写成 `"line":"3"`（字符串），
/// 偶尔带空格或负数。以前只认 JSON number → 落成 0 → 引文逐字校验必然报
/// 「对不上原文」，而原文其实一个字都没错——用户会以为材料被篡改了（S126）。
fn citation_line(v: &crate::json_mini::JsonValue) -> Option<i64> {
    if let Some(n) = v.as_i64() {
        return Some(n.max(0));
    }
    v.as_str()?.trim().parse::<i64>().ok().map(|n| n.max(0))
}

/// 解析模型输出（宽松）→ 节点与边。
/// 单条目缺字段/非法值：跳过并记账进第三个返回值，不整体失败（P0-1 宽松哲学）。
pub fn parse_extraction(content: &str, src_file: &str) -> Result<(Vec<RawNode>, Vec<RawEdge>, Vec<String>), String> {
    let obj = parse_json(&loose_object(content)?).map_err(|e| format!("JSON 解析失败: {e}"))?;
    let mut skipped = Vec::new();
    let mut skip = |ctx: String| skipped.push(ctx);
    let mut nodes = Vec::new();
    // S55：模型常给每个节点一个 snake_case 的 `id`，edges 里用 id 引用而不是 title。
    // 实测三篇共 170 条边，70 条（41%）因为只认 title 被判悬空——它们写的全是 id。
    // 这里先建 id → title 的映射，解析边时先把 id 换回 title。
    let mut id_to_title: BTreeMap<String, String> = BTreeMap::new();
    // S170：顶层 `concepts` 是 `nodes` 的常见别名（实测 2026-12-04 09:45）。
    let node_arr = obj.get("nodes").or_else(|| obj.get("concepts"));
    if let Some(arr) = node_arr.and_then(|v| v.as_arr()) {
        for (i, n) in arr.iter().enumerate() {
            let ctx = format!("{src_file} nodes[{i}]");
            let Some(title) = n.get("title").and_then(|x| x.as_str()) else {
                skip(format!("{ctx} 缺 title，整节点跳过")); continue;
            };
            let title = title.to_string();
            if let Some(id) = n.get("id").and_then(|x| x.as_str()) {
                let k = normalize_name(id);
                if !k.is_empty() {
                    id_to_title.insert(k, title.clone());
                }
            }
            let mut statements = Vec::new();
            // S170：节点正文的键也可能是 `content`（实测第二段回复整篇这么写，
            // 导致 2 个节点被当成空壳跳过、4 条边悬空）。只在它是数组时认。
            let stmt_arr = n.get("statements").or_else(|| n.get("content"));
            if let Some(ss) = stmt_arr.and_then(|v| v.as_arr()) {
                for (j, s) in ss.iter().enumerate() {
                    let sctx = format!("{ctx} statements[{j}]");
                    // S80：kind 是**出处标记**，不是内容。模型漏这个字段是常态
                    // （schema 里 required 归 required，token 紧张时先丢的就是它），
                    // 以前缺 kind 就整条 `continue` —— 用户看到的后果是「提取少了句子」，
                    // 而少的那句往往正是他要背的。缺/认不出 → 按 ai_written 收下：
                    // 模型写下来的句子，就是它写的，这是最保守的推断。
                    let kind = match s.get("kind").and_then(|x| x.as_str()) {
                        Some("ai_written") => SourceKind::AiWritten,
                        Some("ai_inferred") => SourceKind::AiInferred,
                        _ => SourceKind::AiWritten,
                    };
                    let Some(content) = s.get("content").and_then(|x| x.as_str()) else {
                        skip(format!("{sctx} 缺 content，跳过")); continue;
                    };
                    let mut citations = Vec::new();
                    if let Some(cs) = s.get("citations").and_then(|v| v.as_arr()) {
                        for (k, c) in cs.iter().enumerate() {
                            let cctx = format!("{sctx} citations[{k}]");
                            let (Some(file), Some(quote)) = (
                                c.get("file").and_then(|x| x.as_str()),
                                c.get("quote").and_then(|x| x.as_str()),
                            ) else {
                                skip(format!("{cctx} 缺 file/quote，跳过")); continue;
                            };
                            citations.push(Citation {
                                file: file.to_string(),
                                line: c.get("line").and_then(citation_line).unwrap_or(0) as usize,
                                quote: quote.to_string(),
                            });
                        }
                    }
                    let question = s
                        .get("question")
                        .and_then(|x| x.as_str())
                        .map(|x| x.trim().to_string())
                        .filter(|x| !x.is_empty());
                    statements.push(RawStatement {
                        content: content.to_string(),
                        question,
                        kind,
                        citations,
                    });
                }
            }
            // S80：只给了标题、一条陈述都没有的节点**不收**。
            // 以前会落库成一个空壳：脑图上有个节点、点开一句话没有，复习队列里它永远不出现，
            // 用户完全不知道它是来路不明还是自己弄坏了。空壳没有任何信息可学。
            if statements.is_empty() {
                skip(format!("{ctx} 没有有效陈述，整节点跳过（否则库里多一个空壳）"));
                continue;
            }
            nodes.push(RawNode { title, statements });
        }
    }
    let mut edges = Vec::new();
    // 端点先过一道 id → title：模型用 id 引用时在这里换成 title，
    // 后续 apply_edges 的匹配逻辑一行不用改。
    let resolve = |v: &str| -> String {
        id_to_title
            .get(&normalize_name(v))
            .cloned()
            .unwrap_or_else(|| v.to_string())
    };
    // S170：边的容器名也认 `relations` / `links`；字段则是 type / relation / kind。
    let edge_arr = obj
        .get("edges")
        .or_else(|| obj.get("relations"))
        .or_else(|| obj.get("links"));
    if let Some(arr) = edge_arr.and_then(|v| v.as_arr()) {
        for (i, e) in arr.iter().enumerate() {
            let ctx = format!("{src_file} edges[{i}]");
            // S52：模型经常把 from/to 写成 source/target。
            // 实测一篇笔记输出 30 条边全用 source/target，而解析只认 from/to，
            // 于是 30 条全被跳过——用户看到的就是「一条关系都没有」。
            // 这里是**外部输入**，宽容读取比让整篇丢关系划算：优先 from/to，退回 source/target。
            let from = e.get("from").and_then(|x| x.as_str())
                .or_else(|| e.get("source").and_then(|x| x.as_str()));
            let to = e.get("to").and_then(|x| x.as_str())
                .or_else(|| e.get("target").and_then(|x| x.as_str()));
            let etype = e
                .get("type")
                .or_else(|| e.get("relation"))
                .or_else(|| e.get("kind"))
                .and_then(|x| x.as_str());
            let (Some(from), Some(to), Some(etype)) = (from, to, etype) else {
                skip(format!("{ctx} 缺 from/to/type（也没有 source/target），跳过"));
                continue;
            };
            edges.push(RawEdge {
                from: resolve(from),
                to: resolve(to),
                etype: etype.to_string(),
                note: e.get("note").and_then(|x| x.as_str()).unwrap_or("").to_string(),
                src: src_file.to_string(),
            });
        }
    }
    Ok((nodes, edges, skipped))
}

/// P0-1 探针同款 schema（packyapi 实测接受 json_schema；400 时降级 FORMAT_ANCHOR）。
pub const EXTRACTION_SCHEMA: &str = r#"{"type":"object","properties":{"nodes":{"type":"array","items":{"type":"object","properties":{"title":{"type":"string"},"statements":{"type":"array","items":{"type":"object","properties":{"content":{"type":"string"},"question":{"type":"string"},"kind":{"type":"string","enum":["ai_written","ai_inferred"]},"citations":{"type":"array","items":{"type":"object","properties":{"file":{"type":"string"},"line":{"type":"integer"},"quote":{"type":"string"}},"required":["file","line","quote"]}}},"required":["content","question","kind","citations"]}}},"required":["title","statements"]}},"edges":{"type":"array","items":{"type":"object","properties":{"from":{"type":"string"},"to":{"type":"string"},"type":{"type":"string","enum":["Base","Child","Use","Mention","Contradicts"]},"note":{"type":"string"}},"required":["from","to","type","note"]}}},"required":["nodes","edges"]}"#;

pub struct CallResult {
    pub content: String,
    pub finish_reason: String,
    pub reasoning_tokens: i64,
    pub completion_tokens: i64,
    pub schema_path: String,
}

/// 调 deepseek（OpenAI 兼容协议）。D5=B：ureq，唯一一个外部 crate。
/// P0-1 同款两级策略：json_schema(strict) 优先，400 降级 FORMAT_ANCHOR 文本锚点。
/// D24 修复：ureq 的 .timeout() 只管到响应头——body 读取（into_string）挂死时
/// 900s 超时永远不触发，提取线程就此僵死（2026-10-22 实测：连接 CLOSE-WAIT 挂 20+ 分钟）。
/// 看门狗：调用丢进子线程，recv_timeout 兜底；超时即报错交还给重试层（15s 后自动续跑）。
/// 泄漏一根挂死线程换流水线活下去：每份最多 4 次重试，进程级可接受。
fn post_with_watchdog(api_key: &str, body: &str) -> Result<String, String> {
    eprintln!("[extract] 看门狗接管调用：body {}B", body.len());
    let (tx, rx) = std::sync::mpsc::channel();
    let key = api_key.to_string();
    let body = body.to_string();
    std::thread::spawn(move || {
        let r = post_once(&key, &body)
            .and_then(|resp| resp.into_string().map_err(|e| format!("读响应失败: {e}")));
        let _ = tx.send(r);
    });
    match rx.recv_timeout(std::time::Duration::from_secs(TIMEOUT_SECS)) {
        Ok(r) => r,
        Err(_) => Err(format!(
            "调用挂起看门狗超时（{}s）——响应体读取挂死，交还重试层",
            TIMEOUT_SECS
        )),
    }
}

/// 提取请求体——**唯一**的构造点，两条路（json_schema / 降级纯文本）都从这里出。
///
/// ## 为什么把 `thinking` 写死成 enabled
///
/// 2026-12-02 用户要求：提取这条路的思考**写死开，开到最大级**。
///
/// - **不靠「不传 = 默认开」**：`dialogue.rs` 早就按这条纪律写（模型/网关换代时默认值
///   会静默变，而提取质量掉下来，用户只会看到「这次提得差」，看不出是开关变了）。
/// - **最大级就是 enabled，没有第二档**：实测（findings 30 复测，同一提示词同一材料，
///   reasoning_tokens）——不传 4455 / enabled 4282 / enabled+budget_tokens:32768 → 3628 /
///   enabled+reasoning_effort:high → 4457。后两个是噪声，网关只认 `type`。
///   所以这里**不塞** budget_tokens / reasoning_effort：那是给用户看的假旋钮，
///   代码里留一个装样子的参数，下次排查只会多一层误导。
/// - 配额已经顶到渠道上限（`MAX_TOKENS` = 65536，16384 实测会截断）；思考与正文共用它。
pub fn extract_body(model: &str, user: &str, structured: bool) -> String {
    let response_format = if structured {
        format!(
            ",\"response_format\":{{\"type\":\"json_schema\",\"json_schema\":{{\"name\":\"graph_extraction\",\"strict\":true,\"schema\":{}}}}}",
            EXTRACTION_SCHEMA
        )
    } else {
        String::new()
    };
    format!(
        "{{\"model\":\"{}\",\"messages\":[{{\"role\":\"system\",\"content\":\"{}\"}},\
         {{\"role\":\"user\",\"content\":\"{}\"}}],\"temperature\":0,\"max_tokens\":{},\
         \"thinking\":{{\"type\":\"enabled\"}}{}}}",
        json_escape(model),
        json_escape(EXTRACTION_SYSTEM_PROMPT),
        json_escape(user),
        MAX_TOKENS,
        response_format,
    )
}

pub fn call_model(api_key: &str, model: &str, doc_name: &str, numbered: &str, known_section: &str) -> Result<CallResult, String> {
    let user = format!("原材料文件：{doc_name}\n（每行行号|原文）\n\n{}{}", numbered, known_section);
    let mut schema_path = "json_schema".to_string();
    let mut body_try = extract_body(model, &user, true);
    let mut text = post_with_watchdog(api_key, &body_try);
    if let Err(e) = &text {
        if e.starts_with("HTTP 400") {
            // P0-1 实测：400 = 不支持 json_schema → 降级无结构化路径
            schema_path = "fallback_plain".into();
            body_try = extract_body(model, &format!("{user}{FORMAT_ANCHOR}"), false);
            text = post_with_watchdog(api_key, &body_try);
        }
    }
    let text = text?;
    let j = parse_json(&text).map_err(|e| format!("响应 JSON 解析失败: {e}"))?;
    let content = j
        .get("choices")
        .and_then(|c| c.as_arr())
        .and_then(|c| c.first())
        .and_then(|c| c.get("message"))
        .and_then(|m| m.get("content"))
        .and_then(|c| c.as_str())
        .ok_or("响应缺 choices[0].message.content")?
        .to_string();
    let finish_reason = j
        .get("choices")
        .and_then(|c| c.as_arr())
        .and_then(|c| c.first())
        .and_then(|c| c.get("finish_reason"))
        .and_then(|x| x.as_str())
        .unwrap_or("")
        .to_string();
    let usage = j.get("usage");
    Ok(CallResult {
        content,
        finish_reason,
        reasoning_tokens: usage
            .and_then(|u| u.get("completion_tokens_details"))
            .and_then(|d| d.get("reasoning_tokens"))
            .and_then(|x| x.as_i64())
            .unwrap_or(0),
        completion_tokens: usage.and_then(|u| u.get("completion_tokens")).and_then(|x| x.as_i64()).unwrap_or(0),
        schema_path,
    })
}

pub fn post_once(api_key: &str, body: &str) -> Result<ureq::Response, String> {
    ureq::post(&api_base())
        .timeout(std::time::Duration::from_secs(TIMEOUT_SECS))
        .set("Authorization", &format!("Bearer {api_key}"))
        .set("Content-Type", "application/json")
        .send_string(body)
        .map_err(|e| match e {
            ureq::Error::Status(code, r) => {
                let b = r.into_string().unwrap_or_default();
                format!("HTTP {code}: {b}")
            }
            other => format!("HTTP 调用失败: {other}"),
        })
}

/* ────────────────────────── 同名合并（D6=A）与边分配 ────────────────────────── */

/// 节点名 → 脚注 id 前缀（保留字母数字/CJK，其余剥掉）。
pub fn slug(title: &str) -> String {
    let s: String = title.chars().filter(|c| c.is_alphanumeric()).collect::<String>().to_lowercase();
    if s.is_empty() { "n".into() } else { s }
}

pub fn now_shanghai() -> String {
    let secs = SystemTime::now().duration_since(UNIX_EPOCH).unwrap().as_secs() as i64 + 8 * 3600;
    shanghai_from_secs(secs)
}

/// 上海时间 + hours 小时（埋卡 snooze 用：now + 4h）
pub fn shanghai_in_hours(hours: i64) -> String {
    let secs = SystemTime::now().duration_since(UNIX_EPOCH).unwrap().as_secs() as i64
        + 8 * 3600
        + hours * 3600;
    shanghai_from_secs(secs)
}

fn shanghai_from_secs(secs: i64) -> String {
    let days = secs.div_euclid(86400) as i64;
    let (h, m) = ((secs.rem_euclid(86400) / 3600), ((secs.rem_euclid(86400) % 3600) / 60));
    // Howard Hinnant civil_from_days
    let z = days + 719468;
    let era = z.div_euclid(146097);
    let doe = z.rem_euclid(146097);
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let mo = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = if mo <= 2 { y + 1 } else { y };
    format!("{y:04}-{mo:02}-{d:02}T{h:02}:{m:02}")
}

pub struct MergeNote {
    pub merged_titles: Vec<String>,   // 发生同名合并的 title
    pub dangling_edges: Vec<String>,  // 悬空边（from 节点不存在）
    pub dup_edges: usize,             // 合并时去重掉的边
    pub skipped_contrib: Vec<String>, // 材料级幂等：「<材料> → <节点>」已贡献过，本次跳过
    /// 本次**真的挂到节点上**的边数（S51）。
    ///
    /// 以前只统计「丢了什么」，不统计「成了什么」——手机端因此只能看着
    /// 「一条关系都没有」发死，分不清是模型没给、还是全被判成悬空。
    pub edges_applied: usize,
    /// 本次真的挂上节点的边（from, type, to）。撤销某份材料时要按它反查（S109）。
    pub applied_edges: Vec<(String, String, String)>,
    /// **被关系说明覆盖而没有入库**的陈述（S165）。
    ///
    /// 冗余不是「丢了」：同一条信息已经在本节点自己的关系说明（edge note）里，
    /// 陈述再抄一遍只是增加冗余度。这份账要报出来——用户得看见「这次省掉了什么、
    /// 为什么省」，否则「模型明明写了却没进库」就成了查不清的玄学。
    pub redundant: Vec<crate::redundancy::Covered>,
}

pub struct NodeStore {
    pub nodes: BTreeMap<String, CondenseNode>, // key = normalize_name(title)
    pub raw_edges: Vec<RawEdge>,
    pub notes: MergeNote,
    /// S129：本轮提取用的模型，给 AI 建边事件当 model 用（老调用路径不设 = 不写该字段）。
    pub edge_model: Option<String>,
    /// 本篇模型提的节点标题（还没建节点时用）。
    ///
    /// 冗余判定要在节点建起来**之前**知道「这条边是不是指向本节点」，
    /// 而那时节点还不在 `nodes` 里。单独记一份标题清单，判据与
    /// [`NodeStore::resolve_owner`] 同源（归一化精确 → 去括号补充唯一命中）。
    pub raw_titles: Vec<String>,
}

impl NodeStore {
    pub fn new() -> Self {
        NodeStore { nodes: BTreeMap::new(), raw_edges: Vec::new(), notes: MergeNote { merged_titles: Vec::new(), dangling_edges: Vec::new(), dup_edges: 0, skipped_contrib: Vec::new(), edges_applied: 0, applied_edges: Vec::new(), redundant: Vec::new() }, edge_model: None, raw_titles: Vec::new() }
    }

    pub fn load_dir(&mut self, dir: &Path) -> Result<(), String> {
        let mut names: Vec<_> = fs::read_dir(dir).map_err(|e| format!("读 {dir:?}: {e}"))?
            .filter_map(|e| e.ok().map(|e| e.path()))
            .filter(|p| is_node_path(p))
            .collect();
        names.sort();
        for p in names {
            let md = fs::read_to_string(&p).map_err(|e| format!("读 {p:?}: {e}"))?;
            let node = read_node(&md).map_err(|e| format!("{} 解析失败: {e}", p.display()))?;
            self.nodes.insert(normalize_name(&node.title), node);
        }
        Ok(())
    }

    pub fn existing_titles(&self) -> Vec<String> {
        // D20 别名闭环：title + aliases 都进已知概念清单——文档撞上别名时
        // 提示词里出现的是规范名，从源头减少异名分叉
        let mut out = Vec::new();
        for n in self.nodes.values() {
            out.push(n.title.clone());
            out.extend(n.aliases.iter().cloned());
        }
        out
    }

    /// 冗余判定：这条边的 `from` 是不是指向「本节点」。
    ///
    /// 判据与 [`NodeStore::resolve_owner`] 同源（归一化精确命中 → 去括号补充唯一命中），
    /// 只是**候选集合多了本篇还没建起来的节点**（`raw_titles`）——
    /// 判定发生在建节点之前，那时节点还不在 `nodes` 里。
    ///
    /// 故意**不改** `resolve_owner` 本身：`apply_edges` 用它决定边挂到哪个节点，
    /// 往里塞「还不存在的节点」会让边挂到一个空 key 上被静默丢掉。
    fn resolve_dedup_owner(&self, from: &str) -> Option<String> {
        let k = normalize_name(from);
        if self.nodes.contains_key(&k) {
            return Some(k);
        }
        if self.raw_titles.iter().any(|t| normalize_name(t) == k) {
            return Some(k);
        }
        let target = normalize_name(strip_paren_suffix(from));
        if target.is_empty() {
            return None;
        }
        let mut hits: Vec<String> = Vec::new();
        for (key, n) in self.nodes.iter() {
            if normalize_name(strip_paren_suffix(&n.title)) == target {
                hits.push(key.clone());
            }
        }
        for t in self.raw_titles.iter() {
            let tk = normalize_name(t);
            if normalize_name(strip_paren_suffix(t)) == target && !hits.contains(&tk) {
                hits.push(tk);
            }
        }
        if hits.len() == 1 { hits.pop() } else { None }
    }

    /// 本节点自己的关系说明（冗余判定的对照材料）。
    ///
    /// 两个来源都要算：
    /// - **库里已有的关系**：这个节点以前就有的边（上一份材料提的）。
    /// - **本篇新提的关系**：边还没落到节点上（`apply_edges` 在落盘那一步才做），
    ///   但模型这次已经给了——「关系里已经有了」正是要判的那件事。
    ///
    /// 只取**指向本节点**的边（`from` 落到本节点）。别人指向本节点的边不算：
    /// 那条边写在别人的文件里，是别人的关系说明。
    fn relations_of(&self, keys: &[String]) -> Vec<crate::redundancy::Relation> {
        let mut out = Vec::new();
        for key in keys {
            if let Some(n) = self.nodes.get(key) {
                for e in &n.edges {
                    out.push(crate::redundancy::Relation::new(e.to.clone(), e.note_text.clone()));
                }
            }
        }
        for e in self.raw_edges.iter() {
            let owner = self.resolve_dedup_owner(&e.from);
            if let Some(o) = owner {
                if keys.iter().any(|k| *k == o) {
                    out.push(crate::redundancy::Relation::new(e.to.clone(), e.note.clone()));
                }
            }
        }
        out
    }

    /// 同名合并核心：归一化后同 key 即同一节点（D6=A）。返回是否发生合并。
    ///
    /// `allow_recontrib`：是否允许同一份材料对同一节点**重复贡献**。默认 false——
    /// 材料级幂等：节点 built 里已记了 `via_src`，这份材料已经贡献过就跳过。
    /// 否则带着上次的落盘结果重跑，陈述会翻倍（实测 896 → 1792）——缓存省的是
    /// LLM 的钱，不代表内容没合并过。只有 `--force` 才允许重复贡献。
    pub fn merge_node(
        &mut self,
        raw: RawNode,
        model: &str,
        via_src: &str,
        at: &str,
        allow_recontrib: bool,
    ) -> Result<bool, String> {
        let mut raw = raw;
        let raw_key = normalize_name(&raw.title);
        let mut key = raw_key.clone();
        // D20 别名闭环：精确归一化不中时查已有节点的 aliases——同一物的另一种称呼
        // 撞上别名即合并进宿主节点，并把本次的新称呼自动扩充为该节点的别名
        let mut new_title_is_alias = false;
        if !self.nodes.contains_key(&key) {
            if let Some((host_key, _)) = self
                .nodes
                .iter()
                .find(|(_, n)| n.aliases.iter().any(|a| normalize_name(a) == key))
            {
                key = host_key.clone();
                new_title_is_alias = true;
            }
        }
        let base = slug(&raw.title);
        // 材料级幂等：这份材料已经给这个节点贡献过 → 跳过，不重复追加
        if !allow_recontrib {
            let already = self.nodes.get(&key).is_some_and(|ex| {
                ex.built
                    .iter()
                    .any(|b| b.via == "extract" && b.src.as_deref() == Some(via_src))
            });
            if already {
                let title = self.nodes[&key].title.clone();
                self.notes.skipped_contrib.push(format!("{via_src} → {title}"));
                return Ok(false);
            }
        }
        // ★ S165 冗余剔除：同一份信息已经写进**本节点自己的关系说明**里了，
        //   陈述就别再抄一遍。判据在 `redundancy` 模块（机器可判定、宁可漏判不要错删）。
        //
        //   放在幂等检查**之后**：材料级重跑时这次贡献整体被跳过，
        //   若在这里记账就会凭空多出一条 `extract_dedup` 事件——幂等就破了。
        //
        //   `keys` 给了两个：合并后的真实 key，和本篇的原始标题 key
        //   （别名合并时两者不同，两边都认，判据才不漏）。
        let relation_keys: Vec<String> = if key == raw_key {
            vec![key.clone()]
        } else {
            vec![key.clone(), raw_key.clone()]
        };
        let relations = self.relations_of(&relation_keys);
        let mut dropped: Vec<crate::redundancy::Covered> = Vec::new();
        if !relations.is_empty() {
            let mut kept: Vec<RawStatement> = Vec::new();
            for st in raw.statements.drain(..) {
                match crate::redundancy::find_covered(&raw.title, &st.content, &relations) {
                    Some(c) => dropped.push(c),
                    None => kept.push(st),
                }
            }
            raw.statements = kept;
        }
        // 续号：陈述脚注 {base}-sN / 边脚注 e-N，都取现有最大号往后排
        let mut next_st = match self.nodes.get(&key) {
            Some(ex) => {
                let sbase = slug(&ex.title);
                let ns = ex.footnotes.iter()
                    .filter(|f| f.id.starts_with(&format!("{sbase}-s")))
                    .filter_map(|f| f.id.rsplit('-').next().and_then(|x| x.strip_prefix('s')).and_then(|x| x.parse::<usize>().ok()))
                    .max().unwrap_or(0);
                ns
            }
            None => 0,
        };
        let mut statements = Vec::new();
        let mut new_footnotes = Vec::new();
        // 陈述级去重（S107）：材料改了内容之后重提，模型往往把没变的那些陈述
        // 原样再输出一遍。以前会整段追加，同一个节点于是出现两条一模一样的陈述。
        // 这里按正文比对，已有的直接跳过（重复陈述对读图没有任何价值）。
        let existing_stmt: std::collections::HashSet<String> = self
            .nodes
            .get(&key)
            .map(|n| n.statements.iter().map(|x| x.text.trim().to_string()).collect())
            .unwrap_or_default();
        for st in raw.statements {
            if existing_stmt.contains(st.content.trim()) {
                self.notes
                    .skipped_contrib
                    .push(format!("{via_src} → 重复陈述：{}", st.content.chars().take(20).collect::<String>()));
                continue;
            }
            next_st += 1;
            let id = format!("{base}-s{}", next_st);
            // D22：问题写进脚注的文本行——格式里本来就有「原话『…』」这类自由文本行，
            // 旧节点没有这一行就等于没提问，既不破坏 roundtrip 也不用给结构加字段
            let qtext = st
                .question
                .as_deref()
                .map(|q| format!("问「{}」", q))
                .unwrap_or_default();
            new_footnotes.push(Footnote {
                id: id.clone(),
                kind: Some(st.kind),
                at: Some(at.to_string()),
                by: Some(model.to_string()),
                text: qtext,
                citations: st.citations,
                history: Vec::new(),
            });
            statements.push(Statement { text: st.content, footnote_id: id });
        }
        let new_ids: Vec<String> = new_footnotes.iter().map(|f| f.id.clone()).collect();
        let built = Event::new("ai", "extract")
            .targets(new_ids)
            .model(model)
            .at(at)
            .src(via_src)
            .actor(Actor::Ai)
            .entry();
        // ★ S165：被判定冗余（已由关系说明覆盖）的陈述**不许凭空消失**。
        //   它们没有进库（没有脚注、没有陈述行），但必须留痕：
        //   `before` 记原文、`after` 记条数，`src` 记是哪份材料提的。
        //   这样「模型明明写了却没进库」查得到出处，也不用编造历史。
        let dedup_event = if dropped.is_empty() {
            None
        } else {
            let texts: Vec<String> = dropped.iter().map(|d| d.text.clone()).collect();
            Some(
                Event::new("ai", "extract_dedup")
                    .model(model)
                    .at(at)
                    .src(via_src)
                    .before(texts.join("；"))
                    .after(format!("{} 条陈述已由本节点的关系说明覆盖，未入库", dropped.len()))
                    .actor(Actor::Ai)
                    .entry(),
            )
        };
        if let Some(existing) = self.nodes.get_mut(&key) {
            if new_title_is_alias
                && !existing
                    .aliases
                    .iter()
                    .any(|a| normalize_name(a) == normalize_name(&raw.title))
            {
                existing.aliases.push(raw.title.clone()); // 别名自动扩充（D20）
            }
            existing.statements.extend(statements);
            existing.footnotes.extend(new_footnotes);
            existing.built.push(built);
            if let Some(ev) = dedup_event {
                existing.built.push(ev);
            }
            self.notes.merged_titles.push(existing.title.clone());
            self.notes.redundant.extend(dropped);
            return Ok(true);
        }
        let mut node = CondenseNode {
            title: raw.title,
            status: "候选".into(),
            srs: Srs::fresh(),
            aliases: Vec::new(),
            srs_stmt: BTreeMap::new(),
            srs_edge: BTreeMap::new(),
            edges: Vec::new(),
            built: vec![built],
            statements,
            footnotes: new_footnotes,
        };
        if let Some(ev) = dedup_event {
            node.built.push(ev);
        }
        self.notes.redundant.extend(dropped);
        self.nodes.insert(key, node);
        Ok(false)
    }

    /// 撤销某份材料贡献的边（S109）。
    ///
    /// 边脚注本身没有来源字段（`apply_edges` 拿不到 src 上下文），所以来源记在
    /// **提取缓存的 meta 里**：`out/<材料>.json` 的 `meta.edges` 就是这份材料挂上的边。
    /// 这样既不碰节点文件的共享格式，又能把「上一版贡献的边」精确撤掉。
    /// 这条边现在还在不在图上（撤销后要判断「旧边是不是被新版又挂上了」）。
    pub fn has_edge(&self, from: &str, etype: &str, to: &str) -> bool {
        let Some(key) = self.resolve_owner(from) else { return false };
        self.nodes
            .get(&key)
            .map(|n| {
                n.edges
                    .iter()
                    .any(|e| e.r#type == etype && normalize_name(&e.to) == normalize_name(to))
            })
            .unwrap_or(false)
    }

    pub fn revoke_edges(&mut self, edges: &[(String, String, String)]) -> usize {
        let mut n = 0;
        for (from, etype, to) in edges {
            let Some(key) = self.resolve_owner(from) else { continue };
            let Some(node) = self.nodes.get_mut(&key) else { continue };
            let mut note_ids = Vec::new();
            let mut removed = Vec::new();
            let before = node.edges.len();
            node.edges.retain(|e| {
                let hit = e.r#type == *etype && normalize_name(&e.to) == normalize_name(to);
                if hit {
                    note_ids.push(e.note_id.clone());
                    // S129：被撤掉的关系要在盘上留下原件，否则「这条边曾经存在」查不到。
                    removed.push(format!("{} → {}：{}", e.r#type, e.to, e.note_text));
                }
                !hit
            });
            n += before - node.edges.len();
            if !note_ids.is_empty() {
                node.footnotes.retain(|f| !note_ids.contains(&f.id));
                Event::new("ai", "revoke_edges")
                    .targets(note_ids)
                    .before(removed.join("；"))
                    .actor(Actor::Ai)
                    .push(node);
            }
        }
        n
    }

    /// 撤销某一份材料的全部贡献（S108）。
    ///
    /// 材料正文改过之后重提，旧陈述的引文行号已经和新正文对不上了。只是「新的追加在
    /// 旧的后面」的话，节点上会同时留着两代内容，读的人无法分辨哪句基于哪一版正文。
    /// 所以重提前先把这份材料**上一版**贡献的东西撤掉——只撤能归属到它的：
    /// `built` 里记了 `via=extract, src=本文` 的脚注 id，以及由这些脚注支撑的陈述。
    ///
    /// 边撤不掉：`apply_edges` 建的边脚注没有记来源（那里没有 src 上下文），
    /// 而边本来按 (type, 目标) 去重，重提不会翻倍；代价是「被删掉的段落对应的边」
    /// 会留在节点上。这是已知残留，记在 progress S108。
    pub fn revoke_source(&mut self, src: &str) -> Vec<String> {
        let mut emptied: Vec<String> = Vec::new();
        let mut deleted: Vec<String> = Vec::new();
        for (key, node) in self.nodes.iter_mut() {
            // S129：历史只累加。老实现 `retain` 把该材料的 extract 事件整条删掉——
            // 「撤销」这个动作反而抹掉了上一版的构建史。现在保留原事件，只追加一条撤销事件；
            // 收集范围用「最后一次撤销之后的 extract 事件」界定，避免旧 targets 被反复撤，
            // 也避开了脚注 id 复用时无法区分新旧的问题。
            let since = node
                .built
                .iter()
                .rposition(|b| b.via == "revoke_source" && b.src.as_deref() == Some(src))
                .map(|i| i + 1)
                .unwrap_or(0);
            let ids: HashSet<String> = node
                .built
                .iter()
                .skip(since)
                .filter(|b| b.via == "extract" && b.src.as_deref() == Some(src))
                .flat_map(|b| b.targets.iter().cloned())
                .collect();
            if ids.is_empty() {
                continue;
            }
            let removed: Vec<String> = node
                .statements
                .iter()
                .filter(|s| ids.contains(&s.footnote_id))
                .map(|s| s.text.clone())
                .collect();
            node.statements.retain(|s| !ids.contains(&s.footnote_id));
            node.footnotes.retain(|f| !ids.contains(&f.id));
            let mut targets: Vec<String> = ids.into_iter().collect();
            targets.sort();
            Event::new("ai", "revoke_source")
                .src(src)
                .targets(targets)
                .before(removed.join("；"))
                .after(format!("撤掉 {} 条陈述", removed.len()))
                .actor(Actor::Ai)
                .push(node);
            if node.statements.is_empty() && node.edges.is_empty() {
                emptied.push(key.clone());
            }
            let _ = key;
        }
        // 撤空的**候选**节点直接删掉：既没陈述也没关系，留在图上就是个噪音点。
        // 但有两种坚决不删：① 已经被认可/动过的（那是人的东西）；
        // ② 还有别的节点拿边指着它（删了会留下悬空引用）。
        for k in emptied {
            let deletable = self
                .nodes
                .get(&k)
                .map(|n| n.status == crate::writeback::STATUS_CANDIDATE)
                .unwrap_or(false);
            if !deletable {
                continue;
            }
            let referenced = self
                .nodes
                .iter()
                .any(|(other, n)| other != &k && n.edges.iter().any(|e| normalize_name(&e.to) == k));
            if !referenced {
                let title = self.nodes.get(&k).map(|n| n.title.clone()).unwrap_or_default();
                self.nodes.remove(&k);
                deleted.push(title);
            }
        }
        deleted
    }

    /// 边分配：from 归一化命中哪个节点就挂哪个文件（含本次运行之前已存在的）。
    ///
    /// ## S51：多一层「去括号补充」的兜底
    ///
    /// 实测模型会这样写：节点 title 是「信息（外部符号与载体）」，edges 里的 from
    /// 却只写「信息」。`normalize_name` 只去空白和 **ASCII** 标点，中文括号原样保留，
    /// 于是两边对不上，整篇的边全被判成悬空丢掉 —— 用户看到的就是「一条关系都没有」。
    /// 所以精确没命中时，再按「去掉末尾括号补充」找一次；**但只有唯一候选才用**，
    /// 去掉括号后撞名的宁可记悬空，也不能把关系挂到错的节点上。
    /// S170：模型漏边时的确定性兜底。
    ///
    /// 真机现场（2026-12-04 23:59 那炉）：69 个节点只给了 28 条边，41 个孤立；
    /// 其中不少节点的陈述里明明写了「X 使用 Y」「X 属于 Y」。提示词已经加了边覆盖率
    /// 硬要求，但模型仍可能漏。这里只对**完全没有任何边**的节点做一次保守补边：
    /// 陈述里出现另一个节点的标题（归一化后逐字包含）→ 补一条 Mention。
    /// 只补一条、只补孤立节点，不猜方向、不改模型已给的边；真正独立的概念仍然孤立。
    pub fn complete_isolated_edges(&mut self, only_titles: &[String]) {
        use std::collections::HashSet;
        let only: HashSet<String> = only_titles.iter().map(|t| normalize_name(t)).collect();
        let mut connected: HashSet<String> = HashSet::new();
        for e in &self.raw_edges {
            connected.insert(normalize_name(&e.from));
            connected.insert(normalize_name(&e.to));
        }
        for n in self.nodes.values() {
            for e in &n.edges {
                connected.insert(normalize_name(&e.to));
            }
        }
        // 先做快照，避免边遍历 nodes 边改 raw_edges 的借用冲突。
        let snapshot: Vec<(String, String, Vec<String>)> = self
            .nodes
            .iter()
            .filter(|(k, _)| only.contains(*k))
            .map(|(k, n)| {
                (
                    k.clone(),
                    n.title.clone(),
                    n.statements.iter().map(|s| normalize_name(&s.text)).collect(),
                )
            })
            .collect();
        let by_key: std::collections::BTreeMap<String, (String, Vec<String>)> = snapshot
            .iter()
            .map(|(k, t, texts)| (k.clone(), (t.clone(), texts.clone())))
            .collect();
        let mut additions: Vec<RawEdge> = Vec::new();
        for (key, title, texts) in &snapshot {
            if connected.contains(key) {
                continue;
            }
            let own = normalize_name(title);
            let mut hit: Option<(String, String, String)> = None; // from, to, note
            // ① 本节点的陈述提到别人 → 本节点 → 别人
            if own.chars().count() >= 3 {
                for (ok, (ot, _)) in &by_key {
                    if ok == key {
                        continue;
                    }
                    let target = normalize_name(ot);
                    if target.chars().count() < 3 {
                        continue;
                    }
                    if texts.iter().any(|t| t.contains(&target)) {
                        hit = Some((
                            title.clone(),
                            ot.clone(),
                            format!("「{}」的陈述提到「{}」（自动补边）", title, ot),
                        ));
                        break;
                    }
                }
            }
            // ② 别人提到本节点 → 别人 → 本节点
            if hit.is_none() && own.chars().count() >= 3 {
                for (ok, (ot, otexts)) in &by_key {
                    if ok == key {
                        continue;
                    }
                    if otexts.iter().any(|t| t.contains(&own)) {
                        hit = Some((
                            ot.clone(),
                            title.clone(),
                            format!("「{}」的陈述提到「{}」（自动补边）", ot, title),
                        ));
                        break;
                    }
                }
            }
            if let Some((from, to, note)) = hit {
                additions.push(RawEdge {
                    from,
                    to,
                    etype: "Mention".into(),
                    note,
                    src: "auto".into(),
                });
                connected.insert(key.clone());
            }
        }
        self.raw_edges.extend(additions);
    }

    pub fn apply_edges(&mut self) {
        let edges = std::mem::take(&mut self.raw_edges);
        let model = self.edge_model.clone();
        for e in edges {
            // 自环边（A → A）：写进去图上就是「节点连到自己」，读起来像渲染 bug。
            // 记进 dangling（= 这条边没落地）而不是静默丢，界面能看见。
            if normalize_name(&e.from) == normalize_name(&e.to) {
                self.notes
                    .dangling_edges
                    .push(format!("{} →{}→ {}（自环，已丢弃）", e.from, e.etype, e.to));
                continue;
            }
            let Some(key) = self.resolve_owner(&e.from) else {
                self.notes.dangling_edges.push(format!("{} →{}→ {}（from 节点不存在）", e.from, e.etype, e.to));
                continue;
            };
            let Some(node) = self.nodes.get_mut(&key) else { continue };
            if node.edges.iter().any(|x| x.r#type == e.etype && normalize_name(&x.to) == normalize_name(&e.to)) {
                self.notes.dup_edges += 1;
                continue;
            }
            let mut n = 1;
            while node.footnotes.iter().any(|f| f.id == format!("e-{n}")) { n += 1; }
            let id = format!("e-{n}");
            let at = now_shanghai();
            let note_text = e.note.clone();
            node.footnotes.push(Footnote {
                id: id.clone(), kind: None, at: Some(at.clone()), by: None,
                text: note_text.clone(), citations: Vec::new(), history: Vec::new(),
            });
            node.edges.push(Edge {
                r#type: e.etype.clone(), to: e.to, status: "候选".into(),
                note_id: id.clone(), note_text: note_text.clone(),
            });
            // S129：AI 建的边以前只有一句人话说明，盘上没有来源、模型、也没有事件。
            // 现在和陈述一样进 built：actor=ai + 材料 + 模型 + 边 note_id + 说明原文。
            let mut ev = Event::new("ai", "extract_edge")
                .at(&at)
                .target(&id)
                .src(&e.src)
                .after(&note_text)
                .actor(Actor::Ai);
            if let Some(m) = &model {
                ev = ev.model(m.clone());
            }
            ev.push(node);
            self.notes.edges_applied += 1;
            if let Some(last) = node.edges.last() {
                self.notes
                    .applied_edges
                    .push((key.clone(), last.r#type.clone(), last.to.clone()));
            }
        }
    }

    /// 「这条边的 from 该挂到哪个节点」——先精确，再退一步按去括号补充找，且必须唯一。
    fn resolve_owner(&self, from: &str) -> Option<String> {
        let k = normalize_name(from);
        if self.nodes.contains_key(&k) {
            return Some(k);
        }
        let target = normalize_name(strip_paren_suffix(from));
        if target.is_empty() {
            return None;
        }
        let mut hits: Vec<String> = self
            .nodes
            .iter()
            .filter(|(_, n)| normalize_name(strip_paren_suffix(&n.title)) == target)
            .map(|(key, _)| key.clone())
            .collect();
        if hits.len() == 1 { hits.pop() } else { None }
    }
}

/* ────────────────────────── 流水线主体 ────────────────────────── */

pub struct ExtractReport {
    pub files: usize,
    pub skipped: usize,
    pub truncated: Vec<String>,
    /// 单篇失败（材料名, 原因）——解析/内容问题跳过该篇继续，不拖累整批
    pub failed: Vec<(String, String)>,
    pub known_dropped: Vec<(String, usize)>,
    pub nodes_written: usize,
    pub renamed: Vec<String>,      // 旧脏名文件 → 净化名（本次顺手清掉的）
    pub statements: usize,
    pub ai_inferred: usize,
    pub citation_errors: Vec<String>,
    pub notes: MergeNote,
}

/// `process_content` 的结果：切出几个节点 + 这些节点的标题（供按篇校验引文）。
pub struct Processed {
    pub nodes: usize,
    pub titles: Vec<String>,
    /// 解析阶段丢掉的条目（S52）：缺字段 / 非法值。要在界面上报出来。
    pub skipped: Vec<String>,
}

/// 单文件的处理单元，独立出来便于测试（不打真 API：传 dry 内容）。
pub fn process_content(
    store: &mut NodeStore,
    src_name: &str,
    llm_content: &str,
    model: &str,
    at: &str,
    allow_recontrib: bool,
) -> Result<Processed, String> {
    let (nodes, edges, skipped) = parse_extraction(llm_content, src_name)?;
    store.edge_model = Some(model.to_string());
    for s in &skipped { eprintln!("[skip] {s}"); }
    // ★ S165：冗余判定要在**建节点之前**知道「这条边是不是指向本节点」，
    //   所以本篇的边与节点标题先入册：
    //   - `raw_edges` 提前入册（原先在合并循环之后）：冗余判定要拿本篇新提的
    //     关系说明当对照材料——「关系里已经有了」正是要判的那件事。
    //     `apply_edges` 仍在落盘那一步统一执行，行为不变。
    //   - `raw_titles` 记本篇的节点标题（还没建节点，判定时要在候选集合里）。
    store.raw_titles = nodes.iter().map(|n| n.title.clone()).collect();
    store.raw_edges.extend(edges);
    let mut titles = Vec::new();
    let mut count = 0;
    for n in nodes {
        let title = n.title.clone();
        store.merge_node(n, model, src_name, at, allow_recontrib)?;
        count += 1;
        // 记下**本篇动过**的节点：事后做引文校验时只查这些。
        // 不记就会变成「全库 1704 条历史告警」——手机端一看这个数字，
        // 会以为这次提取丢了一千多条引文（实测报过一次，纯属误报）。
        if !titles.contains(&title) {
            titles.push(title);
        }
    }
    store.raw_titles.clear();
    // S170：只给**本篇动过的节点**补漏边，避免把库里其他历史孤立节点一起改掉。
    store.complete_isolated_edges(&titles);
    Ok(Processed { nodes: count, titles, skipped })
}

/// 逐篇提取进度（D12）：每完成一篇（含缓存命中）回调一次。
/// nodes/statements 是图内累计值（含存量与合并），secs 是本篇耗时。
#[derive(Clone, Debug)]
pub struct ExtractProgress {
    pub done: usize,
    pub total: usize,
    pub file: String,
    pub cached: bool,
    pub nodes: usize,
    pub statements: usize,
    pub secs: f64,
}

/// 把 store 里**全部**节点写回目录，返回 (写出的节点数, 被清掉的旧脏名列表)。
///
/// 为什么抽出来：手机端的提取是逐篇的（一次模型调用一篇），每篇结束后要能立刻落盘，
/// 否则界面刷新时看不到新节点。抽成公共函数，CLI 的整批写和手机端的逐篇写走同一段代码——
/// **文件名净化、撞名检测、脏名清理、内容没变不写**这四条规则就只存在一份。
pub fn flush_store(store: &mut NodeStore, nodes_dir: &Path) -> Result<(usize, Vec<String>), String> {
    // apply_edges 用 std::mem::take 取走 raw_edges，重复调用是幂等的（第二次为空）。
    // 放在这里而不是要求调用方记得：忘一次就是「边全丢了」，而且不报错。
    store.apply_edges();
    // 写出全部节点（含未动过的存量——写出即规范化，roundtrip 幂等保证无扰动）
    fs::create_dir_all(nodes_dir).map_err(|e| format!("建 {nodes_dir:?}: {e}"))?;
    // 文件名净化（B1）：LLM 给的 title 字符集不可控，含 `/` 直接拼路径必崩。
    // plan_filenames 顺带做撞名检测——净化后撞名宁可报错也不静默覆盖。
    let titles: Vec<String> = store.nodes.values().map(|n| n.title.clone()).collect();
    let names = plan_filenames(&titles).map_err(|e| e.0)?;

    let mut written = 0;
    let mut renamed = Vec::new();
    for (node, name) in store.nodes.values().zip(names.iter()) {
        let p = nodes_dir.join(format!("{name}.md"));
        // 存量文件可能是净化前的脏名（如 `:class 绑定对象.md`）。新名写成功后删掉旧名，
        // 重跑自愈、幂等；内容已由下面这次写入完整覆盖，不存在丢数据。
        let legacy = nodes_dir.join(format!("{}.md", node.title));
        let out = write_node(node).map_err(|e| e.0)?;
        // 内容没变就别写。一次提取真正动到的往往只有少数几个节点，全量重写会把
        // 「写一半崩掉」的风险面从几个文件放大到几百个（原子写能保证单个文件不坏，
        // 但少写永远比多写安全），也白白多几百次 fsync。
        // 注意：nodes_written 仍然统计全部节点文件——它报的是「图里有多少个节点」，
        // 不是「这次真写了几个」，改了口径会让 CLI 报告和既有测试对不上。
        let unchanged = fs::read_to_string(&p).map(|old| old == out).unwrap_or(false);
        if !unchanged {
            atomic_write(&p, &out).map_err(|e| format!("写 {p:?}: {e}"))?;
        }
        if legacy != p && legacy.exists() {
            fs::remove_file(&legacy).map_err(|e| format!("删旧名 {legacy:?}: {e}"))?;
            renamed.push(legacy.file_name().unwrap().to_string_lossy().to_string());
        }
        written += 1;
    }
    Ok((written, renamed))
}

/// 每个已存在概念的来源材料清单（built 里的 `src`），用于 known_concepts 渲染。
///
/// D13 同名消歧：模型看到「这个概念已经由哪几份材料贡献过」，才不会把同一件事再写一遍。
pub fn source_map(store: &NodeStore) -> std::collections::HashMap<String, String> {
    store
        .nodes
        .values()
        .filter_map(|n| {
            let v: Vec<String> = n.built.iter().filter_map(|b| b.src.clone()).collect();
            if v.is_empty() { None } else { Some((n.title.clone(), v.join("、"))) }
        })
        .collect()
}

/// 构造「喂给模型」的两段：带行号正文 + 已知概念/词表段。返回 (numbered, section, 被丢弃的既有概念数)。
///
/// 手机端自己发 HTTP（平台层的网络栈），**但提示词不许自己拼**——
/// 两处拼 prompt 就等于两套粒度判据，切出来的图谱必然分叉，而且是最难查的那种不一致。
pub fn prompt_parts(
    store: &NodeStore,
    text: &str,
    name: &str,
    nodes_dir: &Path,
    srcs: &std::collections::HashMap<String, String>,
) -> (String, String, usize) {
    let _ = name;
    let numbered = numbered_text(text);
    let titles = store.existing_titles();
    let (known, dropped) = select_known_concepts(text, &titles);
    let section = render_known_concepts(&known, srcs, dropped);
    // D21a 边类型词表：prompt 注入（提取只从词表选 type，新词走审批）
    let vocab_path = nodes_dir
        .parent()
        .map(|p| p.join("edge_types.json"))
        .unwrap_or_else(|| std::path::PathBuf::from("data/edge_types.json"));
    let vocab = crate::edge_types::load(&vocab_path);
    let section = format!("{section}{}", crate::edge_types::vocab_block(&vocab));
    (numbered, section, dropped)
}

/// 一次提取要喂给模型的东西（system + user 全文）。
pub struct PreparedPrompt {
    pub system: String,
    pub user: String,
    /// 已知概念被截断掉的数量（>0 说明库太大，模型看不到全部既有概念）
    pub known_dropped: usize,
}

/// 准备一篇材料的提示词。**自己读 raw_dir 与 nodes_dir**，不需要调用方先算任何东西。
pub fn prepare_prompt(raw_dir: &Path, nodes_dir: &Path, name: &str) -> Result<PreparedPrompt, String> {
    let text = fs::read_to_string(raw_dir.join(name)).map_err(|e| format!("读不了材料 {name}：{e}"))?;
    prepare_prompt_for_text(raw_dir, nodes_dir, name, &text)
}

/// 准备**一段正文**的提示词（S192 分段提取）。
///
/// 与 [`prepare_prompt`] 的唯一区别是正文由调用方给：长材料在真机上一次生成要 3~4 分钟，
/// 而这条链路在后台会被系统掐断（实测 11~100 秒），所以要把正文切段、每段单独发一次。
/// 切段的正文不在 raw_dir 里，**不能伪造一个假材料文件**——那会污染材料列表、
/// 让「已提取」判据认错对象。于是把正文当参数传进来，其余判据（known_concepts、
/// 行号、边类型词表）一律走同一条 `prompt_parts`，不许前端自己拼提示词。
///
/// `raw_dir` 仍要传：`cache_stale` / 指纹等后续步骤要按真材料名对账。
pub fn prepare_prompt_for_text(
    raw_dir: &Path,
    nodes_dir: &Path,
    name: &str,
    text: &str,
) -> Result<PreparedPrompt, String> {
    let _ = raw_dir;
    let mut store = NodeStore::new();
    store.load_dir(nodes_dir)?;
    let srcs = source_map(&store);
    let (numbered, section, dropped) = prompt_parts(&store, text, name, nodes_dir, &srcs);
    let user = format!("原材料文件：{name}\n（每行行号|原文）\n\n{numbered}{section}");
    Ok(PreparedPrompt { system: EXTRACTION_SYSTEM_PROMPT.to_string(), user, known_dropped: dropped })
}

/// 去掉标题末尾的括号补充说明：「信息（外部符号与载体）」→「信息」。
///
/// 只处理「括号包到结尾」这一种形状。`normalize_name` 保留中文标点是有意的
/// （标题里带括号是信息，不是噪声），所以只能在**边匹配**这一处松一点，
/// 不能去改归一化本身——那会影响节点查找、去重、文件名等所有下游。
fn strip_paren_suffix(s: &str) -> &str {
    let t = s.trim_end();
    for (open, close) in [('（', '）'), ('(', ')')] {
        if let Some(i) = t.find(open) {
            let (head, tail) = t.split_at(i);
            if tail.ends_with(close) && !head.trim().is_empty() {
                return head.trim_end();
            }
        }
    }
    t
}

/// 一篇提取的落盘统计（手机端逐篇用）。
pub struct ApplyStats {
    /// 本篇切出的节点数（含与既有节点合并的）
    pub nodes: usize,
    /// 其中**新建**的（不含合并）。nodes - new_nodes = 合并进已有的
    pub new_nodes: usize,
    pub statements: usize,
    pub inferred: usize,
    pub written: usize,
    pub renamed: Vec<String>,
    pub citation_errors: Vec<String>,
    /// 本篇真的挂上节点的边数（S51）。
    pub edges: usize,
    /// 被丢掉的悬空边（from 找不到节点）——界面要能看见，否则「0 条关系」永远查不清。
    pub dangling_edges: Vec<String>,
    /// 合并时去重掉的边。
    pub dup_edges: usize,
    /// 解析阶段被跳过的条目（S52）。
    ///
    /// 以前只 `eprintln!` 到 stderr，而 vivo 屏蔽第三方 logcat —— 等于没记。
    /// 现在传出去，界面能说「这次跳过了 N 个条目」。
    pub skipped: Vec<String>,
    /// **被关系说明覆盖而没有入库**的陈述（S165）。
    ///
    /// 不是「丢了」——信息在本节点自己的关系说明里，这里只是不重复存一遍。
    /// 但必须报出来（数量 + 原文），否则「模型明明写了却没进库」查不清。
    pub redundant: Vec<crate::redundancy::Covered>,
}

/// 把模型返回的一段内容落到库里（一篇材料）。
///
/// 与 [`run_extract`] 共用 `parse_extraction` / `process_content` / `flush_store`，
/// 区别只有「不自己发 HTTP、不做缓存」。**判据一条都不重写**：
/// 引文逐字校验、kind 必填、状态一律候选，全在 process_content 里面。
pub fn apply_extraction(
    raw_dir: &Path,
    nodes_dir: &Path,
    out_dir: Option<&Path>,
    name: &str,
    llm_content: &str,
    model: &str,
    force: bool,
) -> Result<ApplyStats, String> {
    let mut store = NodeStore::new();
    // 库目录还不存在（全新仓库、或刚被清理）不该让提取直接失败：
    // 这一步是「读已有的节点」，没有就是空的，不是错误（S107）。
    if !nodes_dir.exists() {
        std::fs::create_dir_all(nodes_dir).map_err(|e| format!("建 {nodes_dir:?}: {e}"))?;
    }
    store.load_dir(nodes_dir)?;
    let before = store.nodes.len();
    let at = now_shanghai();
    // 材料正文改过（同步/编辑）时，旧贡献已经和新正文对不上了。若还按「已贡献过
    // 就跳过」处理，用户点了重提也什么都进不去，界面却报「已提取」——那是谎报（S107）。
    // 但只放开追加也不行：旧陈述会和新陈述并存，同一节点上留着两代内容（S108）。
    // 所以内容变了就先把这份材料上一版的贡献撤掉，再允许重新贡献。
    let stale = crate::materials::cache_stale(raw_dir, out_dir, name);
    // 上一版这份材料挂上的边：先撤边、再撤陈述（撤边后节点才可能真的空掉）
    let old_edges = match out_dir {
        Some(o) => crate::materials::read_cache_edges(o, name),
        None => Vec::new(),
    };
    // **动手之前先看清模型这次给了什么**（S112）。
    //
    // 旧顺序是「先撤旧贡献 → 再解析」，于是模型答废的时候（回空数组、
    // title 写成 name 被整节点跳过、非 JSON）流程变成「旧的删了、新的没有」：
    // 用户点重提，内容比提之前更空，界面只报一句「这篇没切出任何节点」。
    // 撤销是一次**有代价**的写操作，必须先确认有东西来替换它。
    let peek = parse_extraction(llm_content, name)?;
    let usable = !peek.0.is_empty();
    let revoked = if stale && usable {
        if !old_edges.is_empty() {
            store.revoke_edges(&old_edges);
        }
        store.revoke_source(name)
    } else {
        Vec::new()
    };
    let force = force || (stale && usable);
    let processed = process_content(&mut store, name, llm_content, model, &at, force)?;
    let nodes = processed.nodes;
    let new_nodes = store.nodes.len().saturating_sub(before);
    let (written, renamed) = flush_store(&mut store, nodes_dir)?;
    // 撤空后删掉的节点，磁盘上的 .md 也要删——flush_store 只写不删，
    // 留下的文件会被下次 load 读回来，节点「删了又活」（S108）。
    for t in &revoked {
        // 同名节点可能在这次提取里又长回来了（改写后的正文仍然提到它）——那就不能删。
        if store.nodes.contains_key(&normalize_name(t)) {
            continue;
        }
        let p = nodes_dir.join(format!("{}.md", crate::node_file::title_to_filename(t)));
        let _ = std::fs::remove_file(p);
    }

    // 落提取缓存：**这就是「已提取」的物证**（不再另立标记文件）。
    // 写失败不算提取失败——节点已经写进库里了，缓存缺一份的代价是多花一次模型调用。
    //
    // 但「一个节点都没切出来」时**坚决不落**（S112）：缓存一落，材料就成了「已提取」，
    // 从此不进「提取未提取的」队列。用户刚看到「这篇没切出任何节点」，转头发现这篇
    // 材料标着已提取、再也提不了——同一屏上两个互相矛盾的事实。
    if let Some(out) = out_dir.filter(|_| nodes > 0) {
        // 正文指纹（S107）：材料内容改过 → 缓存作废，界面才会把它重新列进「未提取」。
        let src_hash = crate::materials::src_hash_of(raw_dir, name)
            .unwrap_or_else(|| "missing".to_string());
        // 这份材料「现在仍然挂着」的边：旧版留下的（这次没被撤掉）+ 这次新挂上的。
        // 不这样合并的话，第二次重提会把 attribution 丢掉，第三次就撤不动了。
        let mut edges_now: Vec<crate::materials::EdgeTriple> = Vec::new();
        for (f, t, to) in old_edges.iter().chain(store.notes.applied_edges.iter()) {
            if store.has_edge(f, t, to) && !edges_now.iter().any(|x| x == &(f.clone(), t.clone(), to.clone())) {
                edges_now.push((f.clone(), t.clone(), to.clone()));
            }
        }
        let meta = format!(
            "{{\"file\":\"{}\",\"model\":\"{}\",\"at\":\"{}\",\"src_hash\":\"{}\",\"edges\":{}}}",
            json_escape(name),
            json_escape(model),
            at,
            src_hash,
            crate::materials::edges_json(&edges_now)
        );
        let _ = crate::materials::write_cache(out, name, llm_content, &meta);
    }

    // 统计只针对**本篇动过**的节点：全库统计会把历史告警算进这一次，
    // 界面报「1704 条引文对不上」，而本篇其实只有 12 条陈述。
    let mut statements = 0;
    let mut inferred = 0;
    let mut citation_errors = Vec::new();
    for title in &processed.titles {
        let Some(node) = store.nodes.get(&normalize_name(title)) else { continue };
        statements += node.statements.len();
        inferred += node.footnotes.iter().filter(|f| f.kind == Some(SourceKind::AiInferred)).count();
        let v = validate_citations(node, raw_dir);
        if !v.ok { citation_errors.extend(v.errors); }
    }
    let notes = store.notes;
    Ok(ApplyStats {
        nodes, new_nodes, statements, inferred, written, renamed, citation_errors,
        edges: notes.edges_applied, dangling_edges: notes.dangling_edges, dup_edges: notes.dup_edges,
        skipped: processed.skipped,
        redundant: notes.redundant,
    })
}

pub fn run_extract(
    raw_dir: &Path,
    nodes_dir: &Path,
    out_dir: &Path,
    api_key: &str,
    model: &str,
    force: bool,
    on_progress: Option<&dyn Fn(ExtractProgress)>,
) -> Result<ExtractReport, String> {
    let mut store = NodeStore::new();
    store.load_dir(nodes_dir)?;

    let srcs = source_map(&store);

    let mut files: Vec<_> = fs::read_dir(raw_dir).map_err(|e| format!("读 {raw_dir:?}: {e}"))?
        .filter_map(|e| e.ok().map(|e| e.path()))
        .filter(|p| p.extension().map_or(false, |x| x == "md"))
        .collect();
    files.sort();

    fs::create_dir_all(out_dir).map_err(|e| format!("建 {out_dir:?}: {e}"))?;
    let mut skipped = 0;
    let mut truncated = Vec::new();
    let mut failed: Vec<(String, String)> = Vec::new(); // 单篇失败（不中止整批，但要记账）
    let mut known_dropped: Vec<(String, usize)> = Vec::new();
    let at = now_shanghai();

    let mut stmt_total = 0usize;
    for (idx, path) in files.iter().enumerate() {
        let t_file = std::time::Instant::now();
        let name = path.file_name().unwrap().to_string_lossy().to_string();
        // 缓存路径规则只有 `materials::cache_path` 一处：手机端列材料时靠它判「提取过没有」，
        // 这里自己拼一次就会出现「写的和查的不是同一个文件」。
        let cache = crate::materials::cache_path(out_dir, &name);
        let mut cached = cache.exists() && !force;
        let mut content = String::new();
        let progress = |store_len: usize, cached: bool, stmt: usize| {
            if let Some(cb) = on_progress {
                cb(ExtractProgress {
                    done: idx + 1,
                    total: files.len(),
                    file: name.clone(),
                    cached,
                    nodes: store_len,
                    statements: stmt,
                    secs: t_file.elapsed().as_secs_f64(),
                });
            }
        };
        if cached {
            // 缓存必须**读得出且 content 非空**才算数：中断写坏的、截断的空响应
            // 混在里面会让每次重跑都撞同一条死路（解析失败 → 整批中止 → 节点一个都写不进）
            match fs::read_to_string(&cache)
                .ok()
                .and_then(|raw| parse_json(&raw).ok())
                .and_then(|j| j.get("content").and_then(|c| c.as_str()).map(str::to_string))
            {
                Some(c) if !c.trim().is_empty() => {
                    skipped += 1;
                    content = c;
                }
                _ => {
                    let _ = fs::remove_file(&cache);
                    cached = false;
                    eprintln!("[extract] 缓存不可用（坏/空），删掉重跑：{name}");
                }
            }
        }
        if content.is_empty() {
            let text = fs::read_to_string(path).map_err(|e| format!("读 {path:?}: {e}"))?;
            let (numbered, section, dropped) = prompt_parts(&store, &text, &name, nodes_dir, &srcs);
            if dropped > 0 { known_dropped.push((name.clone(), dropped)); }
            eprintln!("[extract] 第 {} 份 {}：准备调模型（正文 {}B）", idx + 1, name, text.len());
            // D24 修复：单篇调用失败不再 `?` 中止整批——本篇记入 failed 继续下一篇，
            // 已成功的照常写盘（2026-10-22 实测：网络间歇断流让 4 次重试耗尽 = 整批 abort = 白跑）。
            let r = match call_model(api_key, model, &name, &numbered, &section) {
                Ok(r) => r,
                Err(e) => {
                    failed.push((name.clone(), e.clone()));
                    eprintln!("[extract] {name} 调用失败，本篇跳过（下次重跑续）：{e}");
                    progress(store.nodes.len(), false, stmt_total);
                    continue;
                }
            };
            eprintln!("[extract] 第 {} 份 {}：模型返回", idx + 1, name);
            if r.finish_reason == "length" {
                // 输出被 token 上限截断 = 内容不完整。**绝不落缓存**——落了就是定时炸弹：
                // 下次重跑读它 → 解析失败 → 整批中止。本篇本次不进图谱，但不拖累其它篇。
                let _ = fs::remove_file(&cache);
                truncated.push(name.clone());
                eprintln!("[extract] 输出被截断，跳过且不落缓存：{name}");
                progress(store.nodes.len(), false, stmt_total);
                continue;
            }
            let record = format!(
                "{{\"file\":\"{name}\",\"finish_reason\":\"{}\",\"schema_path\":\"{}\",\"usage\":{{\"completion_tokens\":{},\"reasoning_tokens\":{} }} }}",
                json_escape(&r.finish_reason), json_escape(&r.schema_path), r.completion_tokens, r.reasoning_tokens,
            );
            crate::materials::write_cache(out_dir, &name, &r.content, &record)
                .map_err(|e| format!("写 {cache:?}: {e}"))?;
            content = r.content;
        }
        // 单篇解析失败不拖累全批：记下来继续下一篇（否则一篇坏掉 = 整批白跑）
        let added = match process_content(&mut store, &name, &content, model, &at, force) {
            Ok(p) => p.nodes,
            Err(e) => {
                eprintln!("[extract] {name} 解析失败，本篇跳过：{e}");
                failed.push((name.clone(), e));
                progress(store.nodes.len(), cached, stmt_total);
                continue;
            }
        };
        stmt_total += added;
        progress(store.nodes.len(), cached, stmt_total);
    }

    let (written, renamed) = flush_store(&mut store, nodes_dir)?;

    // 全量引文校验
    let mut statements = 0;
    let mut ai_inferred = 0;
    let mut citation_errors = Vec::new();
    for node in store.nodes.values() {
        statements += node.statements.len();
        ai_inferred += node.footnotes.iter().filter(|f| f.kind == Some(SourceKind::AiInferred)).count();
        let v = validate_citations(node, raw_dir);
        if !v.ok { citation_errors.extend(v.errors); }
    }

    Ok(ExtractReport {
        files: files.len(), skipped, truncated, failed, known_dropped,
        nodes_written: written, renamed, statements, ai_inferred,
        citation_errors, notes: store.notes,
    })
}

/* ────────────────────────── export：节点目录 → graph.json ────────────────────────── */

/// JSON 字符串字面量（带引号）。
fn jstr(s: &str) -> String {
    format!("\"{}\"", json_escape(s))
}

/// D19：细颗粒调度摘要 json（陈述/边各一条）
fn srs_json(s: &Srs) -> String {
    let due = s.due.as_ref().map(|d| jstr(d)).unwrap_or_else(|| "null".into());
    let snooze = s.snooze.as_ref().map(|d| jstr(d)).unwrap_or_else(|| "null".into());
    format!("{{\"due\":{},\"snooze\":{},\"interval\":{},\"ease\":{},\"reps\":{}}}",
        due, snooze, s.interval, s.ease, s.reps)
}

/// 把节点目录导出成 UI 用的静态快照。
/// 质检清单在这里一并算好：ai_inferred 全量 + 引文警告（validate 的 warnings）。
pub fn run_export(nodes_dir: &Path, raw_dir: &Path, out_json: &Path) -> Result<ExportStats, String> {
    let mut nodes = Vec::new();
    let mut names: Vec<_> = fs::read_dir(nodes_dir).map_err(|e| format!("读 {nodes_dir:?}: {e}"))?
        .filter_map(|e| e.ok().map(|e| e.path()))
        .filter(|p| is_node_path(p))
        .collect();
    names.sort();
    let mut statements_total = 0;
    let mut ai_inferred_total = 0;
    let mut warnings: Vec<String> = Vec::new();
    let mut inferred: Vec<String> = Vec::new();
    let mut fused: Vec<String> = Vec::new();

    for p in &names {
        let md = fs::read_to_string(p).map_err(|e| format!("读 {p:?}: {e}"))?;
        let node = read_node(&md).map_err(|e| format!("{} 解析失败: {e}", p.display()))?;
        let v = validate_citations(&node, raw_dir);
        warnings.extend(v.warnings);
        if !v.ok { warnings.extend(v.errors.clone()); }

        // 陈述（D19：带该条的细颗粒调度摘要——无记录则 srs 为 null；
        //       D22：带复习问题——卡片正面，没有就 null，前端退化成「陈述 N」）
        let sts: Vec<String> = node.statements.iter()
            .map(|s| {
                let sr = node.srs_stmt.get(&s.footnote_id)
                    .map(|x| srs_json(x))
                    .unwrap_or_else(|| "null".into());
                let q = node.footnotes.iter()
                    .find(|f| f.id == s.footnote_id)
                    .and_then(question_of)
                    .map(|x| jstr(&x))
                    .unwrap_or_else(|| "null".into());
                format!("{{\"text\":{},\"question\":{},\"footnote_id\":{},\"srs\":{}}}",
                    jstr(&s.text), q, jstr(&s.footnote_id), sr)
            })
            .collect();
        statements_total += node.statements.len();

        // 脚注：字段清单在 snapshot::footnote_json，手机快照用的是同一份。
        // 以前这里手拼一遍（还带 kind/citation 两套格式），S129 给脚注历史加字段时
        // 得改两个地方——这正是「同一份数据形状只许一份实现」。
        let fns: Vec<String> = node.footnotes.iter()
            .map(crate::snapshot::footnote_json)
            .collect();
        for f in &node.footnotes {
            if f.kind == Some(SourceKind::AiInferred) {
                let st = node.statements.iter().find(|s| s.footnote_id == f.id)
                    .map(|s| s.text.clone()).unwrap_or_default();
                inferred.push(format!("{{\"node\":{},\"footnote_id\":{},\"statement\":{}}}",
                    jstr(&node.title), jstr(&f.id), jstr(&st)));
                ai_inferred_total += 1;
            }
        }
        // 融合待审（D20 融合历史，qql2 2026-10-20 拍板）：候选节点里的 fused 陈述 +
        // 候选边（说明被新材料融合过——built 有 via=merge 指到 note_id）。
        // 认可（approve）后节点/边转正，条目自动离开本区；kind/徽章常驻节点页。
        if node.status == STATUS_CANDIDATE {
            for f in &node.footnotes {
                if f.kind == Some(SourceKind::Fused) {
                    let st = node.statements.iter().find(|s| s.footnote_id == f.id)
                        .map(|s| s.text.clone()).unwrap_or_default();
                    let ev = node.built.iter()
                        .filter(|b| b.via == "merge" && b.targets.iter().any(|t| t == &f.id))
                        .map(|b| b.src.as_deref().unwrap_or("").to_string())
                        .collect::<Vec<_>>().join("；");
                    fused.push(format!("{{\"node\":{},\"footnote_id\":{},\"statement\":{},\"from\":{}}}",
                        jstr(&node.title), jstr(&f.id), jstr(&st), jstr(&ev)));
                }
            }
            for e in &node.edges {
                if e.status == STATUS_CANDIDATE
                    && node.built.iter().any(|b| b.via == "merge" && b.targets.iter().any(|t| t == &e.note_id))
                {
                    let ev = node.built.iter()
                        .filter(|b| b.via == "merge" && b.targets.iter().any(|t| t == &e.note_id))
                        .map(|b| b.src.as_deref().unwrap_or("").to_string())
                        .collect::<Vec<_>>().join("；");
                    fused.push(format!("{{\"node\":{},\"edge_id\":{},\"note\":{},\"from\":{}}}",
                        jstr(&node.title), jstr(&e.note_id), jstr(&e.note_text), jstr(&ev)));
                }
            }
        }

        // 边
        let es: Vec<String> = node.edges.iter()
            .map(|e| {
                let sr = node.srs_edge.get(&e.note_id)
                    .map(|x| srs_json(x))
                    .unwrap_or_else(|| "null".into());
                format!("{{\"type\":{},\"to\":{},\"status\":{},\"note_id\":{},\"note_text\":{},\"srs\":{}}}",
                    jstr(&e.r#type), jstr(&e.to), jstr(&e.status), jstr(&e.note_id), jstr(&e.note_text), sr)
            })
            .collect();

        // built 历史
        // 构建事件：字段清单在 snapshot::built_json，手机快照用的是同一份。
        let bs: Vec<String> = node.built.iter()
            .map(crate::snapshot::built_json)
            .collect();

        let srs_due = node.srs.due.as_ref().map(|d| jstr(d)).unwrap_or_else(|| "null".into());
        let srs_snooze = node.srs.snooze.as_ref().map(|d| jstr(d)).unwrap_or_else(|| "null".into());
        nodes.push(format!(
            "{{\"title\":{},\"status\":{},\"srs\":{{\"due\":{},\"snooze\":{},\"interval\":{},\"ease\":{},\"reps\":{}}},\"built\":[{}],\"statements\":[{}],\"footnotes\":[{}],\"edges\":[{}]}}",
            jstr(&node.title), jstr(&node.status), srs_due, srs_snooze,
            node.srs.interval, node.srs.ease, node.srs.reps,
            bs.join(","), sts.join(","), fns.join(","), es.join(",")
        ));
    }

    // D27 学习目标：goals.json 与 nodes 同级，有则原样嵌入 graph.json 顶层——
    // 前端（复习过滤/脑图滤镜）从快照直接读，服务端零额外请求
    let goals_json = nodes_dir
        .parent()
        .map(|p| p.join("goals.json"))
        .and_then(|p| fs::read_to_string(p).ok())
        .map(|s| {
            if parse_json(&s).is_ok() {
                s
            } else {
                r#"{"goals":[],"active":null}"#.into()
            }
        })
        .unwrap_or_else(|| r#"{"goals":[],"active":null}"#.into());

    let graph = format!(
        "{{\"generated_at\":{},\"counts\":{{\"nodes\":{},\"statements\":{},\"ai_inferred\":{}}},\
         \"review\":{{\"ai_inferred\":[{}],\"fused\":[{}],\"warnings\":[{}]}},\"goals\":{},\"nodes\":[{}]}}",
        jstr(&now_shanghai()), nodes.len(), statements_total, ai_inferred_total,
        inferred.join(","), fused.join(","), warnings.iter().map(|w| jstr(w)).collect::<Vec<_>>().join(","),
        goals_json,
        nodes.join(",")
    );
    if let Some(parent) = out_json.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("建 {parent:?}: {e}"))?;
    }
    atomic_write(out_json, &graph).map_err(|e| format!("写 {out_json:?}: {e}"))?;
    Ok(ExportStats { nodes: nodes.len(), statements: statements_total, ai_inferred: ai_inferred_total, warnings: warnings.len() })
}

pub struct ExportStats { pub nodes: usize, pub statements: usize, pub ai_inferred: usize, pub warnings: usize }
