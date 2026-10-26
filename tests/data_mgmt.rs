/**
 * P2-3 数据自助管理测试（纯文件操作，临时目录，不触网不烧 token）
 *
 * 覆盖：
 *   1. 归档：nodes+cache 搬进归档目录，原位重建空目录，raw 默认保留
 *   2. 归档连原材料：include_raw 时 raw 也搬走并重建
 *   3. 归档中止：nodes 目录不存在 → 报错且不动任何东西
 *   4. 导入：净化落盘 + 补 .md；同名跳过不覆盖；空内容/超限/纯空白跳过
 *   5. 盘点：extracted 判定（缓存同名 .json）、计数、.txt 不算原材料、归档列表
 */

use condense::data_mgmt::*;
use std::fs;
use std::path::PathBuf;

fn tmp(tag: &str) -> PathBuf {
    let d = std::env::temp_dir().join(format!(
        "condense-dm-{}-{}-{}",
        tag,
        std::process::id(),
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_millis()
    ));
    let _ = fs::remove_dir_all(&d);
    fs::create_dir_all(&d).unwrap();
    d
}

fn put(dir: &PathBuf, name: &str, content: &str) {
    fs::create_dir_all(dir).unwrap();
    fs::write(dir.join(name), content).unwrap();
}

#[test]
fn 归档搬走节点与缓存并重建空目录_raw默认保留() {
    let d = tmp("arch1");
    let (nodes, cache, raw, arch) = (d.join("nodes"), d.join("cache"), d.join("raw"), d.join("archive"));
    put(&nodes, "甲.md", "# 甲");
    put(&nodes, "乙.md", "# 乙");
    put(&cache, "甲.md.json", "{}");
    put(&raw, "甲.md", "原材料");
    // D20 提案也是工作数据（qql2 2026-10-20 bug：清空后质检台还挂旧提案）
    let proposals = d.join("proposals.json");
    put(&d, "proposals.json", r#"{"generated_at":"t","proposals":[]}"#);

    let out = archive_data(&nodes, &cache, &raw, false, &arch, &proposals).unwrap();
    let out = PathBuf::from(&out);
    assert!(out.join("nodes/甲.md").exists());
    assert!(out.join("nodes/乙.md").exists());
    assert!(out.join("cache/甲.md.json").exists());
    assert!(!out.join("raw").exists(), "include_raw=false 时不搬 raw");
    assert!(out.join("proposals.json").exists(), "提案跟着归档走");
    assert!(!proposals.exists(), "原位提案已清——质检台不再挂旧数据");
    // 原位重建为空目录（export 与后续提取要求目录存在）
    assert!(nodes.is_dir() && fs::read_dir(&nodes).unwrap().next().is_none());
    assert!(cache.is_dir() && fs::read_dir(&cache).unwrap().next().is_none());
    // raw 原样保留
    assert!(raw.join("甲.md").exists());
    fs::remove_dir_all(&d).unwrap();
}

#[test]
fn 归档连原材料() {
    let d = tmp("arch2");
    let (nodes, cache, raw, arch) = (d.join("nodes"), d.join("cache"), d.join("raw"), d.join("archive"));
    put(&nodes, "甲.md", "# 甲");
    put(&raw, "甲.md", "原材料");
    put(&raw, "乙.md", "原材料2");

    archive_data(&nodes, &cache, &raw, true, &arch, &arch.join("nope-proposals.json")).unwrap();
    let stamp_dir = fs::read_dir(&arch).unwrap().next().unwrap().unwrap().path();
    assert!(stamp_dir.join("raw/甲.md").exists());
    assert!(stamp_dir.join("raw/乙.md").exists());
    assert!(raw.is_dir() && fs::read_dir(&raw).unwrap().next().is_none());
    fs::remove_dir_all(&d).unwrap();
}

#[test]
fn 归档_同一分钟两次清空自动加序号不打架() {
    let d = tmp("arch4");
    let (nodes, cache, raw, arch) = (d.join("nodes"), d.join("cache"), d.join("raw"), d.join("archive"));
    put(&nodes, "甲.md", "# 甲");
    put(&raw, "甲.md", "原材料");

    archive_data(&nodes, &cache, &raw, false, &arch, &arch.join("nope-proposals.json")).unwrap();
    // 第一次清空后 nodes/raw 是空目录，再清空也不该与上一个归档撞名
    let out2 = archive_data(&nodes, &cache, &raw, true, &arch, &arch.join("nope-proposals.json")).unwrap();
    let mut names: Vec<String> = fs::read_dir(&arch)
        .unwrap()
        .filter_map(|e| e.ok())
        .map(|e| e.file_name().to_string_lossy().to_string())
        .collect();
    names.sort();
    assert_eq!(names.len(), 2, "应有两个归档目录: {names:?}");
    assert!(names[1].ends_with("-2"), "第二个加 -2 后缀: {names:?}");
    assert!(PathBuf::from(&out2).join("raw").exists(), "第二次连原材料归档");
    fs::remove_dir_all(&d).unwrap();
}

#[test]
fn 归档中止_nodes不存在时报错且不动其他目录() {
    let d = tmp("arch3");
    let (nodes, cache, raw, arch) = (d.join("nodes"), d.join("cache"), d.join("raw"), d.join("archive"));
    put(&raw, "甲.md", "原材料");
    let err = archive_data(&nodes, &cache, &raw, false, &arch, &arch.join("nope-proposals.json")).unwrap_err();
    assert!(err.contains("无需清空"), "报错要说清原因: {err}");
    assert!(!arch.exists(), "不该建出归档目录");
    assert!(raw.join("甲.md").exists(), "原材料分毫未动");
    fs::remove_dir_all(&d).unwrap();
}

#[test]
fn 导入净化落盘与同名跳过() {
    let d = tmp("imp1");
    let raw = d.join("raw");
    let (imp, skip) = import_files(&raw, &[("官方/组件:基础".into(), "内容A".into())]).unwrap();
    assert!(skip.is_empty(), "首导不应有跳过: {skip:?}");
    assert_eq!(imp.len(), 1);
    assert!(imp[0].ends_with(".md"), "统一 .md 后缀: {}", imp[0]);
    assert!(!imp[0].contains('/'), "文件名要净化: {}", imp[0]);
    let p = raw.join(&imp[0]);
    assert_eq!(fs::read_to_string(&p).unwrap(), "内容A");

    // 同名（净化后同名）跳过，旧文件不被覆盖；另一份正常进
    let (imp2, skip2) = import_files(
        &raw,
        &[
            ("官方/组件:基础".into(), "别的版本".into()),
            ("新概念".into(), "内容B".into()),
        ],
    )
    .unwrap();
    assert_eq!(imp2, vec!["新概念.md".to_string()]);
    assert_eq!(skip2.len(), 1);
    assert!(skip2[0].1.contains("同名"), "跳过原因要能看懂: {}", skip2[0].1);
    assert_eq!(fs::read_to_string(&p).unwrap(), "内容A", "同名绝不静默覆盖");
    fs::remove_dir_all(&d).unwrap();
}

#[test]
fn 导入拒空内容与超限与纯空白() {
    let d = tmp("imp2");
    let raw = d.join("raw");
    let big = "x".repeat(2 * 1024 * 1024 + 1);
    let (imp, skip) = import_files(
        &raw,
        &[
            ("空.md".into(), "".into()),
            ("大.md".into(), big),
            ("只有空白".into(), "  \n\t ".into()),
        ],
    )
    .unwrap();
    assert!(imp.is_empty());
    assert_eq!(skip.len(), 3);
    assert!(skip.iter().any(|(n, r)| n == "大.md" && r.contains("上限")));
    fs::remove_dir_all(&d).unwrap();
}

#[test]
fn 盘点_extracted判定与计数与归档列表() {
    let d = tmp("sum1");
    let (nodes, cache, raw, arch) = (d.join("nodes"), d.join("cache"), d.join("raw"), d.join("archive"));
    put(&nodes, "甲.md", "# 甲");
    put(&nodes, "乙.md", "# 乙");
    put(&cache, "甲.md.json", "{\"meta\":{},\"content\":\"{\\\"nodes\\\":[]}\"}");
    // 丙：缓存文件在，但 content 是空的——模型输出被 token 上限截断时就是这种。
    // 只看「文件在不在」会把它报成已提取，而图谱里一个节点都没有（真实踩过的坑）。
    put(&cache, "丙.md.json", "{\"meta\":{\"finish_reason\":\"length\"},\"content\":\"\"}");
    put(&raw, "甲.md", "原材料");
    put(&raw, "乙.md", "原材料2");
    put(&raw, "丙.md", "原材料3");
    put(&raw, "忽略.txt", "不是md");

    let s = summarize(&nodes, &cache, &raw, &arch).unwrap();
    assert_eq!(s.nodes_count, 2);
    assert_eq!(s.cache_count, 2);
    assert_eq!(s.raw.len(), 3, ".txt 不算原材料");
    let jia = s.raw.iter().find(|r| r.name == "甲.md").unwrap();
    assert!(jia.extracted, "缓存有可用的 content → extracted");
    let yi = s.raw.iter().find(|r| r.name == "乙.md").unwrap();
    assert!(!yi.extracted, "没缓存 → 未提取");
    let bing = s.raw.iter().find(|r| r.name == "丙.md").unwrap();
    assert!(!bing.extracted, "缓存是空的 → 不算已提取（截断的空响应不算数）");
    assert!(s.archives.is_empty());

    archive_data(&nodes, &cache, &raw, false, &arch, &arch.join("nope-proposals.json")).unwrap();
    let s2 = summarize(&nodes, &cache, &raw, &arch).unwrap();
    assert_eq!(s2.archives.len(), 1);
    assert_eq!(s2.nodes_count, 0, "归档后节点清零");
    fs::remove_dir_all(&d).unwrap();
}

#[test]
fn 移除未提取原材料_进归档可找回() {
    let d = tmp("rm1");
    let (nodes, cache, raw, arch) = (d.join("nodes"), d.join("cache"), d.join("raw"), d.join("archive"));
    put(&raw, "没用上.md", "还没提取的材料");
    put(&cache, "别的.md.json", "{}");

    let to = remove_raw(&raw, &nodes, &arch, "没用上.md").unwrap();
    let to = PathBuf::from(&to);
    assert!(to.is_file(), "归档里是文件本体: {}", to.display());
    assert!(!raw.join("没用上.md").exists(), "raw 里已移走");
    assert!(to.file_name().unwrap() == "没用上.md", "文件名原样保留");
    fs::remove_dir_all(&d).unwrap();
}

#[test]
fn 移除已贡献过的拒绝_via_src是语义真值() {
    use condense::extract::run_extract;
    let d = tmp("rm2");
    let (raw, nodes, cache, arch) = (d.join("raw"), d.join("nodes"), d.join("cache"), d.join("archive"));
    fs::create_dir_all(&raw).unwrap();
    fs::create_dir_all(&nodes).unwrap();
    fs::create_dir_all(&cache).unwrap();
    fs::write(raw.join("甲.md"), "甲的内容一句话").unwrap();
    // 真提取一次（预填缓存不触网），甲.md 由此在图谱里留下 via_src 记录
    let body = format!(
        r#"{{"nodes":[{{"title":"甲","statements":[{{"content":"甲是测试概念。","kind":"ai_written","citations":[{{"file":"甲.md","line":1,"quote":"甲的内容一句话"}}]}}]}}],"edges":[]}}"#
    );
    let esc = |s: &str| s.replace('\\', "\\\\").replace('"', "\\\"");
    fs::write(cache.join("甲.md.json"), format!(r#"{{"meta":{{}},"content":"{}"}}"#, esc(&body))).unwrap();
    run_extract(&raw, &nodes, &cache, "k", "test-model", false, None).unwrap();
    // 即使缓存被单独清掉，via_src 账本也拦得住
    std::fs::remove_file(cache.join("甲.md.json")).unwrap();
    let err = remove_raw(&raw, &nodes, &arch, "甲.md").unwrap_err();
    assert!(err.contains("已贡献过"), "拒绝理由要说清引文链: {err}");
    assert!(raw.join("甲.md").exists(), "文件分毫未动");
    fs::remove_dir_all(&d).unwrap();
}

#[test]
fn 移除拒绝路径穿越与不存在的名字() {
    let d = tmp("rm3");
    let (raw, nodes, _cache, arch) = (d.join("raw"), d.join("nodes"), d.join("cache"), d.join("archive"));
    fs::create_dir_all(&nodes).unwrap();
    put(&raw, "甲.md", "x");
    assert!(remove_raw(&raw, &nodes, &arch, "../x.md").is_err(), "路径穿越拒绝");
    assert!(remove_raw(&raw, &nodes, &arch, "不存在.md").is_err(), "不存在的名字拒绝");
    assert!(raw.join("甲.md").exists());
    fs::remove_dir_all(&d).unwrap();
}

#[test]
fn 移除归档目录撞名加序号() {
    let d = tmp("rm4");
    let (raw, nodes, _cache, arch) = (d.join("raw"), d.join("nodes"), d.join("cache"), d.join("archive"));
    fs::create_dir_all(&nodes).unwrap();
    put(&raw, "甲.md", "一");
    put(&raw, "乙.md", "二");
    let to1 = remove_raw(&raw, &nodes, &arch, "甲.md").unwrap();
    let to2 = remove_raw(&raw, &nodes, &arch, "乙.md").unwrap();
    assert_ne!(to1, to2, "同一分钟两次移除不撞目录");
    assert!(PathBuf::from(&to1).is_file() && PathBuf::from(&to1).file_name().unwrap() == "甲.md");
    assert!(PathBuf::from(&to2).is_file() && PathBuf::from(&to2).file_name().unwrap() == "乙.md");
    fs::remove_dir_all(&d).unwrap();
}
