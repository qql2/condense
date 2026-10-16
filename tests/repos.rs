/**
 * P2-4 多仓库测试（临时目录，纯文件操作，不触网）
 *
 * 覆盖：
 *   1. default 仓库沿用旧布局（存量零迁移）
 *   2. 创建仓库：目录落位 + 注册表持久化 + 自动切换
 *   3. 重名/非法名拒绝；名字净化
 *   4. 复制原材料（同批材料对照用）
 *   5. 切换持久化：重启（重新 load）后 current 恢复
 *   6. 磁盘上有目录但没登记 → 自动补登记
 */

use condense::repos::{LegacyLayout, RepoRegistry, DEFAULT_REPO};
use std::fs;
use std::path::PathBuf;
use std::sync::Arc;

fn tmp(tag: &str) -> PathBuf {
    let d = std::env::temp_dir().join(format!(
        "condense-repos-{}-{}-{}",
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

fn layout(d: &PathBuf) -> LegacyLayout {
    LegacyLayout {
        nodes: d.join("data/nodes"),
        raw: d.join("data/raw"),
        cache: d.join("scripts/out/p03"),
        archive: d.join("data/archive"),
        snapshot: d.join("web-ui/public/graph.json"),
    }
}

#[test]
fn 默认仓库沿用旧布局_存量零迁移() {
    let d = tmp("default");
    let reg = RepoRegistry::load(d.join("repos"), layout(&d), None);
    let cur = reg.current();
    assert_eq!(cur.name, DEFAULT_REPO);
    assert_eq!(cur.nodes, d.join("data/nodes"), "default 直接用旧路径");
    assert_eq!(cur.snapshot, d.join("web-ui/public/graph.json"));
    let names: Vec<String> = reg.list().iter().map(|r| r.name.clone()).collect();
    assert_eq!(names, vec!["default".to_string()]);
    fs::remove_dir_all(&d).unwrap();
}

#[test]
fn 创建仓库_目录落位_持久化_自动切换() {
    let d = tmp("create");
    let reg = Arc::new(RepoRegistry::load(d.join("repos"), layout(&d), None));
    let repo = reg.create("react-test", None).unwrap();
    assert_eq!(repo.name, "react-test");
    assert!(repo.nodes.is_dir() && repo.raw.is_dir());
    assert_eq!(repo.nodes, d.join("repos/react-test/nodes"));
    assert_eq!(reg.current().name, "react-test", "创建即切换");
    // 注册表落盘
    let regtxt = fs::read_to_string(d.join("repos/repos.json")).unwrap();
    assert!(regtxt.contains("react-test") && regtxt.contains("\"current\":\"react-test\""));
    // 重新 load：current 恢复 + 名单在
    let reg2 = RepoRegistry::load(d.join("repos"), layout(&d), None);
    assert_eq!(reg2.current().name, "react-test");
    let names: Vec<String> = reg2.list().iter().map(|r| r.name.clone()).collect();
    assert!(names.contains(&"default".to_string()) && names.contains(&"react-test".to_string()));
    fs::remove_dir_all(&d).unwrap();
}

#[test]
fn 重名拒绝_目录已存在拒绝_名字净化() {
    let d = tmp("collide");
    let reg = RepoRegistry::load(d.join("repos"), layout(&d), None);
    reg.create("react-test", None).unwrap();
    assert!(reg.create("react-test", None).is_err(), "重名拒绝");
    // 净化：非法字符换全角 → 作为新仓库创建成功；再建净化后同名 → 拒绝
    let repo = reg.create("react/test", None).unwrap();
    assert_eq!(repo.name, "react／test", "非法字符净化为全角");
    let err = reg.create("react／test", None).unwrap_err();
    assert!(err.contains("已存在"), "净化后撞名要说清: {err}");
    // 目录手工存在（没登记）→ 也拒绝，提示手工处理
    fs::create_dir_all(d.join("repos/manual")).unwrap();
    let err2 = reg.create("manual", None).unwrap_err();
    assert!(err2.contains("已存在"), "{err2}");
    fs::remove_dir_all(&d).unwrap();
}

#[test]
fn 复制原材料_同批材料跑对照() {
    let d = tmp("copyraw");
    let reg = RepoRegistry::load(d.join("repos"), layout(&d), None);
    fs::create_dir_all(d.join("data/raw")).unwrap();
    fs::write(d.join("data/raw/材料甲.md"), "# 甲").unwrap();
    fs::write(d.join("data/raw/材料乙.md"), "# 乙").unwrap();
    let cur = reg.current();
    let repo = reg.create("replay", Some(&cur)).unwrap();
    assert!(repo.raw.join("材料甲.md").exists());
    assert!(repo.raw.join("材料乙.md").exists());
    // 图从零开始
    assert_eq!(fs::read_dir(&repo.nodes).unwrap().count(), 0);
    fs::remove_dir_all(&d).unwrap();
}

#[test]
fn 磁盘目录未登记_自动补登记() {
    let d = tmp("autoreg");
    fs::create_dir_all(d.join("repos/handmade")).unwrap();
    let reg = RepoRegistry::load(d.join("repos"), layout(&d), None);
    let names: Vec<String> = reg.list().iter().map(|r| r.name.clone()).collect();
    assert!(names.contains(&"handmade".to_string()), "自动补登记: {names:?}");
    reg.switch("handmade").unwrap();
    assert_eq!(reg.current().name, "handmade");
    fs::remove_dir_all(&d).unwrap();
}
