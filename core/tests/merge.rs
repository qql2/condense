/**
 * 三方合并（S7-E，PC 端）。
 *
 * 与 Android 端 `ThreeWayMergeTest` 同一套判据——**两边合出来的东西必须一致**，
 * 否则手机上合完传回电脑，电脑又觉得是改动，再产一轮冲突副本。
 *
 * 这组测试盯的是「不该问人的别问人，该问人的别偷合」。
 */
use condense::merge::{base_name_of, merge, Conflict};
use condense::node_file::{read_node, write_node, CondenseNode};

/* ────────────────── 夹具 ────────────────── */

struct Spec<'a> {
    status: &'a str,
    line1: &'a str,
    line2: &'a str,
    keep_s2: bool,
    srs_s1: Option<&'a str>,
    edge_status: &'a str,
    edge_note: &'a str,
    history: Option<&'a str>,
}

impl Default for Spec<'_> {
    fn default() -> Self {
        Self {
            status: "候选",
            line1: "第一句。",
            line2: "第二句。",
            keep_s2: true,
            srs_s1: None,
            edge_status: "候选",
            edge_note: "边说明",
            history: None,
        }
    }
}

fn node(spec: Spec) -> CondenseNode {
    let mut l: Vec<String> = vec![
        "---".into(),
        "title: 测试节点".into(),
        format!("status: {}", spec.status),
        "srs: {due: null, interval: 0, ease: 2.5, reps: 0}".into(),
    ];
    if let Some(r) = spec.srs_s1 {
        l.push(format!("srs_stmt.s1: {{due: 2026-11-01, interval: 1, ease: 2.5, {r}}}"));
    }
    l.push("edges:".into());
    l.push(format!(
        "- {{type: Base, to: 另一个节点, status: {}, note: \"[^e1]\"}}",
        spec.edge_status
    ));
    l.push("built:".into());
    l.push("---".into());
    l.push(String::new());
    l.push("# 测试节点".into());
    l.push(String::new());
    l.push(format!("{}[^s1]", spec.line1));
    if spec.keep_s2 {
        l.push(format!("{}[^s2]", spec.line2));
    }
    l.push(String::new());
    l.push("<!-- ── 脚注区：正文不显示，点角标才展开 ── -->".into());
    l.push(String::new());
    l.push("[^s1]: user · 2026-10-20T10:00 · me".into());
    if let Some(h) = spec.history {
        l.push(format!("     历史[{h}]: 旧内容"));
    }
    if spec.keep_s2 {
        l.push("[^s2]: ai_written · 2026-10-20T10:00 · ai".into());
    }
    l.push(format!("[^e1]: {}", spec.edge_note));
    read_node(&(l.join("\n") + "\n")).expect("夹具必须是合法节点")
}

fn st<'a>(n: &'a CondenseNode, id: &str) -> &'a str {
    &n.statements.iter().find(|s| s.footnote_id == id).expect("缺陈述").text
}

/* ────────────────── 一边动 / 两边动不同字段 ────────────────── */

#[test]
fn 只有一边改就直接采用() {
    let base = node(Spec::default());
    let mine = node(Spec { status: "正式", ..Default::default() });
    let theirs = node(Spec::default());

    let r = merge(&base, &mine, &theirs, false);
    assert!(r.clean());
    assert_eq!(r.merged.status, "正式");
}

#[test]
fn 我认可节点_对方改了另一条陈述_不冲突() {
    // 设计里最重要的一条：两条改动落在**不同字段**上，本来就不矛盾。
    let base = node(Spec::default());
    let mine = node(Spec { status: "正式", ..Default::default() });
    let theirs = node(Spec { line2: "第二句改过了。", ..Default::default() });

    let r = merge(&base, &mine, &theirs, false);
    assert!(r.clean(), "不同字段的改动不该算冲突：{:?}", r.conflicts);
    assert_eq!(r.merged.status, "正式");
    assert_eq!(st(&r.merged, "s2"), "第二句改过了。");
}

/* ────────────────── 真冲突 ────────────────── */

#[test]
fn 两边改同一条陈述的不同内容_必须报冲突() {
    let base = node(Spec::default());
    let mine = node(Spec { line1: "我改成 A。", ..Default::default() });
    let theirs = node(Spec { line1: "他改成 B。", ..Default::default() });

    let r = merge(&base, &mine, &theirs, false);
    assert!(!r.clean(), "同一条陈述两个版本，不能替人决定");
    assert_eq!(r.conflicts.len(), 1);
    match &r.conflicts[0] {
        Conflict::Item { field, key, mine, theirs } => {
            assert_eq!(field, "陈述");
            assert_eq!(key, "s1");
            // 给人看的是正文，不是 `Statement(text=…)` 这种调试信息
            assert_eq!(mine.as_deref(), Some("我改成 A。"));
            assert_eq!(theirs.as_deref(), Some("他改成 B。"));
        }
        other => panic!("应该是条目级冲突，实际 {other:?}"),
    }
}

#[test]
fn 一边删一边改_报冲突() {
    let base = node(Spec::default());
    let mine = node(Spec { keep_s2: false, ..Default::default() });
    let theirs = node(Spec { line2: "对方把第二条改了。", ..Default::default() });

    let r = merge(&base, &mine, &theirs, false);
    assert!(!r.clean());
    match &r.conflicts[0] {
        Conflict::Item { key, mine, .. } => {
            assert_eq!(key, "s2");
            assert_eq!(mine.as_deref(), None, "我方删了，要显示成「删掉了」而不是空");
        }
        other => panic!("应该是条目级冲突，实际 {other:?}"),
    }
}

#[test]
fn 两边删同一条不算冲突() {
    let base = node(Spec::default());
    let mine = node(Spec { keep_s2: false, ..Default::default() });
    let theirs = node(Spec { keep_s2: false, ..Default::default() });

    let r = merge(&base, &mine, &theirs, false);
    assert!(r.clean());
    assert_eq!(r.merged.statements.len(), 1);
}

/* ────────────────── 认可程度有序 ────────────────── */

#[test]
fn 一边正式一边你的_取你的且留一句说明() {
    let base = node(Spec::default());
    let mine = node(Spec { status: "正式", ..Default::default() });
    let theirs = node(Spec { status: "你的", ..Default::default() });

    let r = merge(&base, &mine, &theirs, false);
    assert!(r.clean(), "认可程度有序，取高的就是正确答案");
    assert_eq!(r.merged.status, "你的");
    assert!(!r.notes.is_empty(), "取了更高的状态要说一声");
}

/* ────────────────── 复习排期 ────────────────── */

#[test]
fn 同一张卡两边都评过_取进度更靠前的() {
    let base = node(Spec { srs_s1: Some("reps: 1"), ..Default::default() });
    let mine = node(Spec { srs_s1: Some("reps: 3"), ..Default::default() });
    let theirs = node(Spec { srs_s1: Some("reps: 2"), ..Default::default() });

    let r = merge(&base, &mine, &theirs, false);
    assert!(r.clean(), "复习是单调推进的动作，取复习得更多的那次");
    assert_eq!(r.merged.srs_stmt.get("s1").unwrap().reps, 3.0);
}

/* ────────────────── 边：按字段合 ────────────────── */

#[test]
fn 同一条边两边都改_按字段合而不是冲突() {
    let base = node(Spec::default());
    let mine = node(Spec { edge_note: "我写的说明", ..Default::default() });
    let theirs = node(Spec { edge_status: "正式", ..Default::default() });

    let r = merge(&base, &mine, &theirs, false);
    assert!(r.clean(), "说明和状态是两个字段，不该冲突：{:?}", r.conflicts);
    let e = r.merged.edges.first().unwrap();
    assert_eq!(e.note_text, "我写的说明");
    assert_eq!(e.status, "正式");
}

/* ────────────────── 历史只能累加 ────────────────── */

#[test]
fn 两边各留一次历史_合起来都在() {
    let base = node(Spec::default());
    let mine = node(Spec { history: Some("user · 2026-10-28T10:00"), ..Default::default() });
    let theirs = node(Spec { history: Some("ai_written · 2026-10-28T11:00"), ..Default::default() });

    let r = merge(&base, &mine, &theirs, false);
    let f = r.merged.footnotes.iter().find(|f| f.id == "s1").unwrap();
    assert_eq!(f.history.len(), 2, "历史只能累加，丢一条就是丢一段来路");
}

/* ────────────────── 落盘往返 ────────────────── */

#[test]
fn 合并结果能写出且读回来一致() {
    let base = node(Spec::default());
    let mine = node(Spec { status: "正式", srs_s1: Some("reps: 2"), ..Default::default() });
    let theirs = node(Spec { line2: "对方改的第二句。", edge_status: "正式", ..Default::default() });

    let r = merge(&base, &mine, &theirs, false);
    assert!(r.clean());

    let md = write_node(&r.merged).expect("合并结果必须能序列化");
    let back = read_node(&md).expect("写出来的必须能读回来");

    assert_eq!(back.title, r.merged.title);
    assert_eq!(back.status, r.merged.status);
    assert_eq!(back.statements.len(), r.merged.statements.len());
    assert_eq!(back.edges.len(), r.merged.edges.len());
    assert_eq!(back.srs_stmt.get("s1").unwrap().reps, 2.0);
}

#[test]
fn 脚注跟着陈述走_没有孤儿() {
    let base = node(Spec::default());
    let mine = node(Spec { line1: "我改的陈述。", ..Default::default() });
    let theirs = node(Spec { line2: "对方改的第二句。", ..Default::default() });

    let r = merge(&base, &mine, &theirs, false);
    assert!(r.clean());

    // 每条脚注都必须被某条陈述或某条边引用——孤儿脚注会让 reader 拒读整个文件
    let referenced: Vec<&str> = r
        .merged
        .statements
        .iter()
        .map(|s| s.footnote_id.as_str())
        .chain(r.merged.edges.iter().map(|e| e.note_id.as_str()))
        .collect();
    for f in &r.merged.footnotes {
        assert!(
            referenced.contains(&f.id.as_str()),
            "孤儿脚注会让 reader 拒读整个文件: {}",
            f.id
        );
    }
    // 反过来：每条陈述都要有脚注
    for s in &r.merged.statements {
        assert!(
            r.merged.footnotes.iter().any(|f| f.id == s.footnote_id),
            "有陈述没有脚注，写出来的文件读不回来: {}",
            s.footnote_id
        );
    }
}

/* ────────────────── 副本名反推 ────────────────── */

#[test]
fn 三种同步工具的副本名都能反推出主文件() {
    assert_eq!(
        base_name_of("XREAL.md.sync-conflict-20261029-201500-ABCDEFG.md"),
        "XREAL.md"
    );
    assert_eq!(base_name_of("XREAL (conflicted copy 2026-10-29).md"), "XREAL.md");
    assert_eq!(base_name_of("XREAL (冲突副本).md"), "XREAL.md");
}

/* ────────────────── --theirs 全局偏置 ────────────────── */

#[test]
fn 强制取对方那一版时写入的是对方内容() {
    let base = node(Spec::default());
    let mine = node(Spec { line1: "我改成 A。", ..Default::default() });
    let theirs = node(Spec { line1: "他改成 B。", ..Default::default() });

    let r = merge(&base, &mine, &theirs, true);
    // 冲突照样报出来（事后要能说清「强制写入了哪几处」）
    assert!(!r.clean());
    assert_eq!(st(&r.merged, "s1"), "他改成 B。");
}

/* ────────────────── sync_merge：分析与写回 ────────────────── */

use condense::sync_merge;
use std::collections::BTreeMap;
use std::path::PathBuf;

fn tmpdir(tag: &str) -> PathBuf {
    let p = std::env::temp_dir().join(format!("condense-merge-test-{tag}-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&p);
    std::fs::create_dir_all(p.join("nodes")).unwrap();
    std::fs::create_dir_all(p.join(".sync")).unwrap();
    p
}

const CONFLICT: &str = "测试节点.md.sync-conflict-20261029-201500-ABCDEFG.md";

fn write_fixture(root: &PathBuf, mine: CondenseNode, theirs: CondenseNode, base: CondenseNode) {
    use condense::node_file::write_node;
    std::fs::write(root.join("nodes/测试节点.md"), write_node(&mine).unwrap()).unwrap();
    std::fs::write(root.join("nodes").join(CONFLICT), write_node(&theirs).unwrap()).unwrap();
    std::fs::write(root.join(".sync/测试节点.md"), write_node(&base).unwrap()).unwrap();
}

#[test]
fn 分析能看出能不能自动合() {
    let root = tmpdir("analyze");
    write_fixture(
        &root,
        node(Spec { status: "正式", ..Default::default() }),
        node(Spec { line2: "对方改的第二句。", ..Default::default() }),
        node(Spec::default()),
    );
    let p = sync_merge::analyze(&root.join("nodes"), &root.join(".sync"), CONFLICT).unwrap();
    assert!(p.clean(), "不同字段的改动不该算冲突");
    assert!(p.has_base);
    assert_eq!(p.node_name, "测试节点.md");
    let _ = std::fs::remove_dir_all(&root);
}

#[test]
fn 没裁决完就不许写() {
    let root = tmpdir("reject");
    write_fixture(
        &root,
        node(Spec { line1: "我改成 A。", ..Default::default() }),
        node(Spec { line1: "他改成 B。", ..Default::default() }),
        node(Spec::default()),
    );
    let p = sync_merge::analyze(&root.join("nodes"), &root.join(".sync"), CONFLICT).unwrap();
    assert!(!p.clean());

    let e = sync_merge::apply(
        &root.join("nodes"), &root.join(".sync"), &root.join("backup"), CONFLICT,
        &BTreeMap::new(),
    )
    .unwrap_err();
    assert!(e.contains("没选"), "错误要说清差几处：{e}");

    // 主文件原封不动
    let md = std::fs::read_to_string(root.join("nodes/测试节点.md")).unwrap();
    assert!(md.contains("我改成 A。"));
    let _ = std::fs::remove_dir_all(&root);
}

#[test]
fn 裁决后写回并归档副本() {
    let root = tmpdir("apply");
    write_fixture(
        &root,
        node(Spec { line1: "我改成 A。", ..Default::default() }),
        node(Spec { line1: "他改成 B。", ..Default::default() }),
        node(Spec::default()),
    );
    let p = sync_merge::analyze(&root.join("nodes"), &root.join(".sync"), CONFLICT).unwrap();
    let mut d = BTreeMap::new();
    for c in &p.conflicts {
        d.insert(c.id(), true); // 全部用对方那版
    }
    let a = sync_merge::apply(&root.join("nodes"), &root.join(".sync"), &root.join("backup"), CONFLICT, &d).unwrap();

    assert_eq!(st(&a.written, "s1"), "他改成 B。");
    // 副本从 nodes/ 消失，进 backup/
    assert!(!root.join("nodes").join(CONFLICT).exists(), "副本要离开 nodes/，否则一直报冲突");
    let archived = a.archived.expect("必须归档");
    assert!(archived.is_file(), "归档的那份要还在（合错了能找回）");
    // 基线跟上新内容
    let base_md = std::fs::read_to_string(root.join(".sync/测试节点.md")).unwrap();
    assert!(base_md.contains("他改成 B。"));
    let _ = std::fs::remove_dir_all(&root);
}

#[test]
fn 同一节点被覆盖的旧副本随合并一并归档() {
    // 同步器两轮冲突会给同一节点留两份副本：新副本 = 旧副本 + 后来补的别名。
    // 合了新副本之后，旧副本的内容已经全在主文件里 → 不该再让用户对同一节点点一次。
    let root = tmpdir("absorb");
    let old = "测试节点.md.sync-conflict-20261214-135102-OLDDEV1.md";
    let new = "测试节点.md.sync-conflict-20261214-135156-NEWDEV2.md";
    std::fs::write(root.join("nodes/测试节点.md"), write_node(&node(Spec::default())).unwrap()).unwrap();
    std::fs::write(root.join(".sync/测试节点.md"), write_node(&node(Spec::default())).unwrap()).unwrap();
    let same = node(Spec { line2: "对方改的第二句。", ..Default::default() });
    std::fs::write(root.join("nodes").join(old), write_node(&same).unwrap()).unwrap();
    let mut with_alias = same.clone();
    with_alias.aliases.push("别名".into());
    std::fs::write(root.join("nodes").join(new), write_node(&with_alias).unwrap()).unwrap();

    let p = sync_merge::analyze(&root.join("nodes"), &root.join(".sync"), new).unwrap();
    assert!(p.clean(), "只改了对方那一版没动过的地方，不该报冲突");
    let a = sync_merge::apply(&root.join("nodes"), &root.join(".sync"), &root.join("backup"), new, &BTreeMap::new()).unwrap();

    assert_eq!(a.absorbed, vec![old.to_string()], "被新副本覆盖的旧副本要一起归档");
    assert!(!root.join("nodes").join(old).exists(), "旧副本不能继续留在 nodes/ 里当冲突");
    assert!(!root.join("nodes").join(new).exists());
    let backups: Vec<_> = std::fs::read_dir(root.join("backup")).unwrap().filter_map(|e| e.ok()).collect();
    assert_eq!(backups.len(), 2, "两份副本都进 backup/，合错了还能找回");
    assert!(root.join("nodes/测试节点.md").is_file());
    let _ = std::fs::remove_dir_all(&root);
}

#[test]
fn 内容有出入的旧副本不会被吞掉() {
    // 旧副本里有新副本没有的改法（这里改了第一条陈述）→ 不能被当成「已覆盖」归档，
    // 否则那一版的内容就只剩 backup 里的一份，用户不会再被提示处理它。
    let root = tmpdir("no-absorb");
    let old = "测试节点.md.sync-conflict-20261214-135102-OLDDEV1.md";
    let new = "测试节点.md.sync-conflict-20261214-135156-NEWDEV2.md";
    std::fs::write(root.join("nodes/测试节点.md"), write_node(&node(Spec::default())).unwrap()).unwrap();
    std::fs::write(root.join(".sync/测试节点.md"), write_node(&node(Spec::default())).unwrap()).unwrap();
    std::fs::write(
        root.join("nodes").join(old),
        write_node(&node(Spec { line1: "旧副本独有的第一句。", line2: "对方改的第二句。", ..Default::default() })).unwrap(),
    ).unwrap();
    std::fs::write(
        root.join("nodes").join(new),
        write_node(&node(Spec { line2: "对方改的第二句。", ..Default::default() })).unwrap(),
    ).unwrap();

    let a = sync_merge::apply(&root.join("nodes"), &root.join(".sync"), &root.join("backup"), new, &BTreeMap::new()).unwrap();
    assert!(a.absorbed.is_empty(), "有未合入内容的副本必须留在收件箱里");
    assert!(root.join("nodes").join(old).is_file(), "旧副本还得在，等用户处理");
    let _ = std::fs::remove_dir_all(&root);
}

#[test]
fn 坏副本不拖垮其他副本() {
    let root = tmpdir("broken");
    write_fixture(
        &root,
        node(Spec::default()),
        node(Spec { line2: "对方的。", ..Default::default() }),
        node(Spec::default()),
    );
    std::fs::write(
        root.join("nodes/测试节点.md.sync-conflict-20261029-201501-BADBAD1.md"),
        "这不是一个节点文件",
    )
    .unwrap();

    let names = sync_merge::list_conflicts(&root.join("nodes"));
    assert_eq!(names.len(), 2);
    let (ok, bad) = sync_merge::analyze_all(&root.join("nodes"), &root.join(".sync"), &names);
    assert_eq!(ok.len(), 1);
    assert_eq!(bad.len(), 1);
    assert!(bad[0].1.contains("不是合法节点") || bad[0].1.contains("副本"));
    let _ = std::fs::remove_dir_all(&root);
}
