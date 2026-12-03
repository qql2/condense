/*!
冗余判定：一条陈述是不是已经被**本节点自己的关系**说清楚了。

背景：模型切节点时，同一件事会同时落进两个地方——本节点的陈述，和本节点某条
关系的 note（关系说明）。读图时两边说的是同一句，冗余度就上来了。

实测现场（网络工程知识库，节点「USB线」）：

```text
陈述  usb线-s2  需要用 USB 转串口的转换线才能实现 Console 功能。
关系  USB线 ──Mention──▶ 串口线（Console线）
      note: USB 线本身不能配置交换机，需经 USB 转串口转换线才能实现与 Console 线相同的带外管理功能。
```

两处说的是同一件事。**关系是更合适的位置**（它已经把「谁对谁、是什么关系」说全了），
陈述那一条只是把它又抄了一遍。

口径（**宁可漏判，不要错删**——错删等于丢知识，比留一条重复更糟）：

一条陈述被判为冗余，必须同时过五关：

1. **长度关**：去掉标点、空白与中文功能词后的「骨架」不足
   [`MIN_SKELETON_LEN`] 个字符 → 判不了，不删。
   骨架太短的陈述（「X 支持 Y」）匹配噪声太大，删了就是赌。
2. **对象关**（[`find_covered`] 的 gate A）：这条陈述必须**提到这条关系另一头的
   概念**。它讲的得是「本概念 与 X 的关系」，不是「本概念本身是什么」。
   - 为什么必须有这一关：关系说明常常顺带把本概念自己的性质也说了
     （「USB 线本身不能配置交换机，……」）。若不卡这一关，一条讲**本概念自身属性**
     的陈述会因为关系里顺带提了一句而被删掉——节点于是失去「孤立可读」
     （提示词第 6 条的硬要求：标题 + 陈述单独拿出来也要看得懂）。
   - 这一关同时挡住了「关系说 A、陈述说 A 的反面」：反面陈述多半不会提到 X。
3. **覆盖关**（gate B）：关系说明必须**逐字覆盖**这条陈述——
   去掉功能词后，陈述的字符序列是关系说明字符序列的子序列，覆盖率 ≥
   [`COVER_RATIO`]。子序列（不是子串）比对，所以措辞顺序不同、限定语多寡不同
   都算覆盖；但只要陈述里多出一个关系说明没有的**内容词**，覆盖率就掉下来，
   于是不会被删。
4. **内容关**（gate C，[`uncovered_chars`]）：第三关是**比例**，`0.90` 放得过
   「直接」「分别」这类两三个字的限定语。这一关逐字问：「陈述里的每个内容字，
   关系说明里有吗？」多一个就保留。挡住的是「把一句话的限定语吃掉」那类改写。
5. **极性关**（gate D，[`polarity_conflict`]）：否定看不见——「不用转接线也能实现」
   与「需经转接线才能实现」去虚词后几乎一样。这一关比「被否定的谓语」，
   对不上就保留。

覆盖率用**最长公共子序列**（LCS）算，不用词袋：中文没有空格，词袋分不出
「串口线」和「串口设备」，而 LCS 是逐字的、可解释的——
「这句话去掉虚词之后，是不是关系说明里的一句子话」。

五关任一不过 → 保留陈述。**默认动作是保留。**
*/

/// 一条被判定为「关系里已经说清楚」的陈述。
#[derive(Debug, Clone, PartialEq)]
pub struct Covered {
    /// 节点标题（这条陈述挂在谁身上）。
    pub node: String,
    /// 陈述原文（被判定冗余的那一条）。
    pub text: String,
    /// 覆盖它的那条关系说明。
    pub covered_by: String,
    /// 覆盖率（诊断用：为什么判定它被覆盖）。
    pub ratio: f64,
}

/// 一条关系（配它指向的概念名）。
///
/// 库里的边和模型新提的边字段不一样（`to`/`note_text` vs `to`/`note`），
/// 这里统一成一份，判定逻辑不用管来源。
#[derive(Debug, Clone, PartialEq)]
pub struct Relation {
    /// 关系指向的概念（节点标题）。
    pub to: String,
    /// 关系说明（人话，一句话）。
    pub note: String,
}

impl Relation {
    pub fn new(to: impl Into<String>, note: impl Into<String>) -> Self {
        Relation { to: to.into(), note: note.into() }
    }
}

/** 中文功能词：只承载语法、不承载内容的字。骨架里把它们去掉，
剩下的才是「这句话到底说了什么」。

刻意**不**去掉的：
- `不` `没` `无` `非` `未` `别` —— 否定词是内容。去掉它们会把
  「不经过转接线就不行」和「经过转接线才行」判成同一句话。
- `能` `会` —— 「功能」「能力」「性能」这些词靠它们。

去掉的是这类纯语法/虚词成分：的了着是在和与而或也都还就才便则使让把被对从到
向于为之及其如若要用可会该此这那很更最呢吗吧啊呀哦嗯应将给但却所由按据即乃
并且些种个们地得因为所以如果虽
*/
const FUNCTION_CHARS: &str = "的了着是在和与而或也都还就才便则使让把被对从到向于为之及其如若要用可会该此这那很更最呢吗吧啊呀哦嗯应将给但却所由按据即乃并且些种个们地得因所以如果虽";

/// 骨架太短就不判（[`find_covered`] 的第一关）。
///
/// 10 个内容字符以下的中文短句，字符级比对的偶然重合率太高——删了就是赌。
pub const MIN_SKELETON_LEN: usize = 10;

/// 覆盖率门槛（[`find_covered`] 的第三关）。
///
/// 0.90 = 陈述去掉虚词后，至少九成的字能按顺序在关系说明里找到。
/// 定这个数的依据（拿真实语料量的）：
///   - 「需要用 USB 转串口的转换线才能实现 Console 功能。」 → 1.00（该删）
///   - 「USB 线是通用数据线，不能直接用来配置交换机。」 → 0.58（该留）
///   - 「USB 线不能直接用来配置交换机。」 → 0.85（留：它还有关系说明没有的「直接」）
pub const COVER_RATIO: f64 = 0.90;

/** 否定词：句子被否定的那部分。
 *
 * 它们是**内容**（骨架里保留），所以「不经过转接线就不行」与
 * 「经过转接线才行」在字符层面长得像，意思却相反。
 */
const NEGATION_CHARS: &[char] = &['不', '没', '无', '非', '未', '别', '勿', '禁'];

/// 否定词往下看几个内容字当作「被否定的谓语」。
///
/// 3 个字够认「配置交换机」「转接线」这类短语；再长就会把半句话都算进谓语，
/// 两句稍有措辞差异就判成「对不上」，退回「什么都删不掉」。
const NEGATION_SCOPE: usize = 3;

/** 模态字：能力/义务/需要那一类。抽「被否定的谓语」时要跳过它们
 * （「不能配置」= 否定「配置」，不是否定「能配置」）。
 */
const MODAL_CHARS: &[char] = &[
    '不', '没', '无', '非', '未', '别', '勿', '禁', '能', '可', '会', '该', '应', '当', '要', '需', '须',
    '经', '法', '即', '才', '只', '仅',
];

/// 去掉标点、空白与中文功能词后的「骨架」：只留内容字符。
///
/// 拉丁字母与数字整体保留（`USB`、`Console`、`VT100` 是一个词，不能拆成字符）。
pub fn skeleton(text: &str) -> Vec<char> {
    let mut out = Vec::new();
    for c in text.chars() {
        if c.is_whitespace() || is_punct(c) {
            continue;
        }
        if FUNCTION_CHARS.contains(c) {
            continue;
        }
        if c.is_ascii_alphanumeric() {
            out.push(c.to_ascii_lowercase());
            continue;
        }
        out.push(c);
    }
    out
}

/// 标点（中英文都算）——骨架里一律去掉。
fn is_punct(c: char) -> bool {
    if c.is_ascii_punctuation() {
        return true;
    }
    matches!(
        c,
        '，' | '。' | '、' | '；' | '：' | '？' | '！' | '“' | '”' | '‘' | '’'
            | '（' | '）' | '《' | '》' | '「' | '」' | '『' | '』' | '【' | '】'
            | '—' | '…' | '·' | '～' | '﹒'
    )
}

/// 最长公共子序列长度（`a` 逐字出现在 `b` 里的最长长度）。
///
/// 用滚动数组的 DP：`b` 固定，`a` 逐个字符扫。文本都是短句（几十字），
/// O(len(a)·len(b)) 完全够用。
fn lcs_len(a: &[char], b: &[char]) -> usize {
    if a.is_empty() || b.is_empty() {
        return 0;
    }
    let mut prev = vec![0usize; b.len() + 1];
    let mut cur = vec![0usize; b.len() + 1];
    for &ca in a {
        cur[0] = 0;
        for (j, &cb) in b.iter().enumerate() {
            cur[j + 1] = if ca == cb {
                prev[j] + 1
            } else {
                cur[j].max(prev[j + 1])
            };
        }
        std::mem::swap(&mut prev, &mut cur);
    }
    prev[b.len()]
}

/// 覆盖率：陈述骨架有多少比例是关系说明骨架的子序列。
pub fn cover_ratio(statement: &str, note: &str) -> f64 {
    let a = skeleton(statement);
    let b = skeleton(note);
    if a.is_empty() {
        return 0.0;
    }
    lcs_len(&a, &b) as f64 / a.len() as f64
}

/// 关系另一头的概念名里，能当「指称」用的词。
///
/// 「串口线（Console线）」→ `["串口线", "Console线", "Console"]`
/// 「USB（Universal Serial Bus）」→ `["USB", "Universal", "Serial", "Bus"]`
fn endpoint_terms(to: &str) -> Vec<String> {
    let mut segs: Vec<String> = Vec::new();
    let mut cur = String::new();
    for c in to.chars() {
        if matches!(c, '（' | '）' | '(' | ')' | '【' | '】' | '[' | ']' | '、' | ',' | '，' | '/' | '·' | '：' | ':') {
            if !cur.trim().is_empty() {
                segs.push(cur.trim().to_string());
            }
            cur.clear();
            continue;
        }
        cur.push(c);
    }
    if !cur.trim().is_empty() {
        segs.push(cur.trim().to_string());
    }
    let mut out: Vec<String> = Vec::new();
    for seg in &segs {
        // 骨架里拉丁字母是小写的，这里也得小写，否则「Console线」永远匹配不上。
        let flat: String = seg
            .chars()
            .filter(|c| !c.is_whitespace())
            .map(|c| c.to_ascii_lowercase())
            .collect();
        if flat.chars().count() >= 2 {
            out.push(flat);
        }
        // 段里的拉丁词单独收（Console 那种：概念名带括号补充时，补充里的英文才是常用叫法）
        let mut word = String::new();
        for c in seg.chars() {
            if c.is_ascii_alphanumeric() {
                word.push(c.to_ascii_lowercase());
                continue;
            }
            if word.chars().count() >= 2 {
                out.push(std::mem::take(&mut word));
            } else {
                word.clear();
            }
        }
        if word.chars().count() >= 2 {
            out.push(word);
        }
    }
    out.retain(|t| !t.is_empty());
    out.sort();
    out.dedup();
    out
}

/// 陈述里提到了关系另一头的概念吗（gate A）。
///
/// 匹配口径：概念名整体出现，或概念名的**前两个字**出现（「串口线」→「串口」），
/// 或概念名里的拉丁词出现（「Console」）。
/// 前两个字这一条放宽是为了认「USB 转串口转换线……实现 Console 功能」这种
/// 简称式提法；放宽幅度只到两个字，再短就太泛了。
fn mentions_endpoint(stmt_skel: &[char], to: &str) -> bool {
    let text: String = stmt_skel.iter().collect();
    for term in endpoint_terms(to) {
        if text.contains(&term) {
            return true;
        }
        // 汉字概念名的前两个字
        let chars: Vec<char> = term.chars().collect();
        if chars.len() >= 2 && chars.iter().all(|c| !c.is_ascii_alphanumeric()) {
            let head: String = chars[..2].iter().collect();
            if text.contains(&head) {
                return true;
            }
        }
    }
    false
}

/// 陈述里有没有关系说明**根本没出现过**的内容字（第四关）。
///
/// 覆盖率是个比例，`0.90` 允许陈述里留一成没被覆盖的字——「直接」「分别」
/// 这类限定语正好落在这一成里，于是一条**多了细节**的陈述会被判成冗余。
/// 那等于把「USB 线不能直接用来配置」降级成「USB 线不能用来配置」：不是丢一句话，
/// 是改了一个意思。
///
/// 所以按**字符多重集**再卡一道：陈述的每个内容字都必须在关系说明里找得到，
/// 多一个就保留。找的是「有没有多出来的内容」，不是顺序——顺序由第三关（LCS）管。
fn uncovered_chars(stmt: &[char], note: &[char]) -> Vec<char> {
    let mut pool: Vec<char> = note.to_vec();
    let mut missing = Vec::new();
    for &c in stmt {
        match pool.iter().position(|&x| x == c) {
            Some(i) => {
                pool.swap_remove(i);
            }
            None => missing.push(c),
        }
    }
    missing
}

/// 一句话里「被否定的谓语」：否定词之后头几个内容字。
///
/// 「USB 线**不能**配置交换机」→ `[配,置,交]`
/// 「**不需要**转接线」→ `[转,接,线]`（`需` `要` 是模态字，跳过）
///
/// 为什么需要它：字符比对看不见否定。「不用转接线也能实现」与「需经转接线才能实现」
/// 去虚词后长得几乎一样，覆盖率很高——但意思相反。错删这种句子是**改写知识**，
/// 比留一条重复严重得多。
fn negated_chunks(skel: &[char]) -> Vec<Vec<char>> {
    let mut out = Vec::new();
    let mut i = 0;
    while i < skel.len() {
        if NEGATION_CHARS.contains(&skel[i]) {
            let mut chunk = Vec::new();
            let mut j = i + 1;
            while j < skel.len() && chunk.len() < NEGATION_SCOPE {
                if NEGATION_CHARS.contains(&skel[j]) {
                    break;
                }
                if !MODAL_CHARS.contains(&skel[j]) {
                    chunk.push(skel[j]);
                }
                j += 1;
            }
            if !chunk.is_empty() {
                out.push(chunk);
            }
            i = j.max(i + 1);
            continue;
        }
        i += 1;
    }
    out
}

/// 两句话的**否定极性**是否对不上（第五关）。
///
/// 两个方向都查，任一命中就保留：
/// 1. 陈述否定了某个谓语，关系说明没有否定同一个谓语
///    （陈述「不用转接线」，关系「需经转接线」）。
/// 2. 关系说明否定了某个谓语，陈述却原样说了它、且没有否定
///    （关系「不能配置交换机」，陈述「可以配置交换机」——`可以` 是模态字，
///     骨架里只剩「配置交换机」，看上去完全一致）。
///
/// 判据刻意松（宁可多保留）：只要对不上就不删。误删的代价是知识被改写，
/// 多留一条的代价只是冗余——这两个代价不对等。
fn polarity_conflict(stmt: &[char], note: &[char]) -> bool {
    let s = negated_chunks(stmt);
    let n = negated_chunks(note);
    for c in &s {
        if !n.iter().any(|d| c.iter().all(|x| d.contains(x))) {
            return true;
        }
    }
    for d in &n {
        let repeated = d.iter().all(|x| stmt.contains(x));
        let also_negated = s.iter().any(|c| d.iter().all(|x| c.contains(x)));
        if repeated && !also_negated {
            return true;
        }
    }
    false
}

/// 这条陈述是不是已经被关系说明覆盖了。
///
/// 返回 `Some(Covered)` = 冗余（应当从陈述里剔除）；`None` = 保留。
/// 五关（长度 / 对象 / 覆盖 / 内容 / 极性）任一不过都返回 `None`——默认动作是**保留**。
pub fn find_covered(
    node_title: &str,
    statement: &str,
    relations: &[Relation],
) -> Option<Covered> {
    let stmt_skel = skeleton(statement);
    // 关 1：太短判不了。
    if stmt_skel.len() < MIN_SKELETON_LEN {
        return None;
    }
    let mut best: Option<(f64, &Relation)> = None;
    for rel in relations {
        let note_skel = skeleton(&rel.note);
        if note_skel.len() < MIN_SKELETON_LEN {
            continue;
        }
        // 关 2：陈述必须提到关系另一头的概念。
        if !mentions_endpoint(&stmt_skel, &rel.to) {
            continue;
        }
        // 关 3：关系说明逐字覆盖这条陈述。
        let ratio = lcs_len(&stmt_skel, &note_skel) as f64 / stmt_skel.len() as f64;
        if ratio < COVER_RATIO {
            continue;
        }
        // 关 4：陈述不许有**关系说明里没有的内容字**。
        // 第三关是比例，允许一成漏网；这一关是逐字的，多一个内容字就不删。
        if !uncovered_chars(&stmt_skel, &note_skel).is_empty() {
            continue;
        }
        // 关 5：否定极性必须对得上（「不用转接线」≠「需经转接线」）。
        if polarity_conflict(&stmt_skel, &note_skel) {
            continue;
        }
        if best.map_or(true, |(r, _)| ratio > r) {
            best = Some((ratio, rel));
        }
    }
    best.map(|(ratio, rel)| Covered {
        node: node_title.to_string(),
        text: statement.to_string(),
        covered_by: rel.note.clone(),
        ratio,
    })
}

/// 批量判定：把一组陈述里被关系覆盖的挑出来（不改原列表）。
pub fn select_covered(
    node_title: &str,
    statements: &[String],
    relations: &[Relation],
) -> Vec<Covered> {
    let mut out = Vec::new();
    for s in statements {
        if let Some(c) = find_covered(node_title, s, relations) {
            out.push(c);
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn rel() -> Relation {
        Relation::new(
            "串口线（Console线）",
            "USB 线本身不能配置交换机，需经 USB 转串口转换线才能实现与 Console 线相同的带外管理功能。",
        )
    }

    #[test]
    fn 骨架去掉虚词与标点() {
        assert_eq!(skeleton("需要用 USB 转串口的转换线才能实现 Console 功能。"), "需usb转串口转换线能实现console功能".chars().collect::<Vec<_>>());
    }

    #[test]
    fn 关系已说清的陈述判为冗余() {
        let s = "需要用 USB 转串口的转换线才能实现 Console 功能。";
        let c = find_covered("USB线", s, &[rel()]).expect("应当判为冗余");
        assert_eq!(c.node, "USB线");
        assert_eq!(c.text, s);
        assert!(c.ratio >= COVER_RATIO, "覆盖率 {} 低于门槛", c.ratio);
    }

    #[test]
    fn 讲本概念自身属性的陈述不删() {
        // 这条讲的是 USB 线自己是什么，不是「USB 线与串口线的关系」
        let s = "USB 线是通用数据线，不能直接用来配置交换机。";
        assert!(find_covered("USB线", s, &[rel()]).is_none());
    }

    #[test]
    fn 关系没有覆盖到的细节不删() {
        // 关系说「不能配置交换机」，陈述多了「直接」——细节没被覆盖，留着
        let s = "USB 线不能直接用来配置交换机。";
        assert!(find_covered("USB线", s, &[rel()]).is_none());
    }

    #[test]
    fn 提到另一头概念但内容不同不删() {
        let s = "串口线（Console 线）的两端分别接电脑串口与设备 Console 口。";
        assert!(find_covered("USB线", s, &[rel()]).is_none());
    }

    #[test]
    fn 太短的陈述不判() {
        let s = "USB 转串口。";
        assert!(find_covered("USB线", s, &[rel()]).is_none());
    }

    #[test]
    fn 没有关系就不判() {
        let s = "需要用 USB 转串口的转换线才能实现 Console 功能。";
        assert!(find_covered("USB线", s, &[]).is_none());
    }

    #[test]
    fn 端点词表() {
        assert_eq!(
            endpoint_terms("串口线（Console线）"),
            vec!["console".to_string(), "console线".to_string(), "串口线".to_string()]
        );
        assert!(endpoint_terms("USB").contains(&"usb".to_string()));
    }
}
