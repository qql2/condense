//! 架构守卫（S12-2）。
//!
//! 分层不是写在文档里就算数的——**能被 CI 抓住的才叫约束**。
//! 这里把 `docs/kernel-architecture.md` 的规则变成会红的测试：
//!
//! 1. `core/` 是平台无关的：不读环境变量、不起网络监听、不出现前端名词；
//! 2. `desktop/` 是封装层：环境变量只允许出现在这里；
//! 3. 依赖方向单向：`desktop` 依赖 `condense`（内核），反过来一次都不许有。
//!
//! 为什么用「读源码文本」这种土办法：这些规则本来就是关于**代码形状**的，
//! 用编译器管不了（`std::env::var` 编译得过），用 clippy 也没现成 lint。
//! 一个几行的 grep 测试，比一条写在文档里没人执行的规矩强得多。

use std::fs;
use std::path::{Path, PathBuf};

fn repo_root() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .parent()
        .expect("core/ 的上一级就是仓库根")
        .to_path_buf()
}

/// 递归收集某个目录下的 .rs（跳过 target/ 与测试自己的目录）。
fn rust_sources(dir: &Path, out: &mut Vec<PathBuf>) {
    let Ok(entries) = fs::read_dir(dir) else { return };
    for e in entries.flatten() {
        let p = e.path();
        if p.is_dir() {
            if p.file_name().is_some_and(|n| n == "target") {
                continue;
            }
            rust_sources(&p, out);
        } else if p.extension().is_some_and(|x| x == "rs") {
            out.push(p);
        }
    }
}

fn hits(dir: &Path, needle: &str) -> Vec<String> {
    let mut files = Vec::new();
    rust_sources(dir, &mut files);
    let mut out = Vec::new();
    for f in files {
        let Ok(text) = fs::read_to_string(&f) else { continue };
        for (i, line) in text.lines().enumerate() {
            // 跳过注释行：注释里提「环境变量」是在解释规矩，不是违反规矩
            let t = line.trim_start();
            if t.starts_with("//") || t.starts_with("*") {
                continue;
            }
            if line.contains(needle) {
                out.push(format!(
                    "{}:{}: {}",
                    f.strip_prefix(repo_root()).unwrap_or(&f).display(),
                    i + 1,
                    line.trim()
                ));
            }
        }
    }
    out
}

#[test]
fn 内核不读环境变量() {
    let h = hits(&repo_root().join("core/src"), "env::var");
    assert!(
        h.is_empty(),
        "core 里出现了环境变量读取——平台差异必须由封装层注入：\n{}",
        h.join("\n")
    );
}

#[test]
fn 内核不碰网络监听() {
    let h = hits(&repo_root().join("core/src"), "TcpListener");
    assert!(h.is_empty(), "core 里起了网络监听（HTTP 属于桌面端封装）：\n{}", h.join("\n"));
}

#[test]
fn 内核不认识任何前端() {
    let mut bad = Vec::new();
    for needle in ["jni::", "axum", "#[cfg(target_os = \"android\")]", "kotlin"] {
        bad.extend(hits(&repo_root().join("core/src"), needle));
    }
    assert!(bad.is_empty(), "core 里出现了前端/平台概念：\n{}", bad.join("\n"));
}

#[test]
fn 环境变量只出现在封装层() {
    // 桌面端**必须**有（它就是读环境的那一层）；这条测试是防止有人把它挪进内核
    let desktop = hits(&repo_root().join("desktop/src"), "env::var");
    assert!(!desktop.is_empty(), "桌面封装层应该负责读环境变量，却一处都没有");
}

#[test]
fn 内核不依赖桌面端() {
    let cargo = fs::read_to_string(repo_root().join("core/Cargo.toml")).expect("读 core/Cargo.toml");
    assert!(
        !cargo.contains("condense-desktop"),
        "core 依赖了桌面封装——依赖方向反了"
    );
}
