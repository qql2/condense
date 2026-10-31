//! 真实语料往返（S12-3 对账的一半）。
//!
//! 共享 fixture 只有 5 个文件，证明得了「规则一致」，证明不了「537 个真实节点也一致」。
//! 手机端早在 S5 就有一条同样的测试（`realCorpusRoundtrip`，跑 S5 的三道防线第 2 条），
//! 内核这边一直没有——一份实现对同一批数据不做同一件事，是「双份内核」最典型的隐患。
//!
//! 判据：每个文件 `read → write` **逐字节**等于原文。两边都对着同一批文件成立，
//! 传递性就保证了两边输出一致（不需要跑两遍再 diff）。
//!
//! 语料目录按顺序找：`CONDENSE_CORPUS` → 仓库根的 `data/repos/*/nodes`。
//! 找不到就 skip（不能假装测过）。

use std::path::{Path, PathBuf};

fn repo_root() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .parent()
        .expect("core/ 的上一级就是仓库根")
        .to_path_buf()
}

/// 找语料目录：显式环境变量优先，否则在 `data/repos/*/nodes` 里挑节点最多的那个。
fn corpus_dir() -> Option<PathBuf> {
    if let Ok(p) = std::env::var("CONDENSE_CORPUS") {
        let d = PathBuf::from(p);
        if d.is_dir() {
            return Some(d);
        }
    }
    let repos = repo_root().join("data/repos");
    let mut best: Option<(usize, PathBuf)> = None;
    for e in std::fs::read_dir(&repos).ok()? {
        let nodes = e.ok()?.path().join("nodes");
        let n = std::fs::read_dir(&nodes).ok()?.filter_map(|x| x.ok()).count();
        if n == 0 {
            continue;
        }
        if best.as_ref().is_none_or(|(bn, _)| n > *bn) {
            best = Some((n, nodes));
        }
    }
    best.map(|(_, p)| p)
}

#[test]
fn 真实语料_逐个文件读再写逐字节一致() {
    let Some(dir) = corpus_dir() else {
        eprintln!("[skip] 没找到真实语料（设 CONDENSE_CORPUS 或放 data/repos/*/nodes）");
        return;
    };

    let mut checked = 0;
    let mut skipped = 0;
    let mut diffs = Vec::new();
    let mut trailing_ws: Vec<String> = Vec::new();

    let mut names: Vec<String> = std::fs::read_dir(&dir)
        .expect("读语料目录")
        .filter_map(|e| e.ok())
        .map(|e| e.file_name().to_string_lossy().to_string())
        .collect();
    names.sort();

    for name in names {
        // 跳过同步工具留下的元数据与冲突副本：它们不是节点（手机端同样跳过）
        if name.starts_with("._") || name.contains(".sync-conflict") || !name.ends_with(".md") {
            skipped += 1;
            continue;
        }
        let p = dir.join(&name);
        let md = match std::fs::read_to_string(&p) {
            Ok(s) => s,
            Err(_) => {
                skipped += 1;
                continue;
            }
        };
        let node = match condense::node_file::read_node(&md) {
            Ok(n) => n,
            Err(e) => {
                diffs.push(format!("{name}: 读失败 {}", e.0));
                continue;
            }
        };
        let out = match condense::node_file::write_node(&node) {
            Ok(s) => s,
            Err(e) => {
                diffs.push(format!("{name}: 写失败 {}", e.0));
                continue;
            }
        };
        if out == md {
            checked += 1;
            continue;
        }
        let a: Vec<&str> = md.lines().collect();
        let b: Vec<&str> = out.lines().collect();
        // 已知的一类差异：**只有行尾空白**。Rust 的脚注解析会 trim 行尾空格，Kotlin 那份保留，
        // 于是同一批语料两边会差一个空格（历史记录里那条「536/537 + 1 处行尾空格」就是它）。
        // 这不是回归，是两份实现的一个真实分歧——所以既不能当没看见，也不该让整条对账红掉：
        // 单独计数、打印出来、并卡上限（一旦变多，说明是新的规则漂移）。
        let only_trailing_ws = a.len() == b.len()
            && a.iter().zip(b.iter()).all(|(x, y)| x.trim_end() == y.trim_end());
        if only_trailing_ws {
            trailing_ws.push(name.clone());
            continue;
        }
        let at = a.iter().zip(b.iter()).position(|(x, y)| x != y);
        diffs.push(format!(
            "{name}: 首个差异在第 {:?} 行（原文 {} 行，写出 {} 行）",
            at.map(|i| i + 1),
            a.len(),
            b.len()
        ));
    }

    eprintln!(
        "[corpus] 目录 {}：逐字节一致 {checked}，仅行尾空白差异 {}，跳过 {skipped}，真差异 {}",
        dir.display(),
        trailing_ws.len(),
        diffs.len()
    );
    for n in &trailing_ws {
        eprintln!("  [行尾空白] {n}");
    }
    assert!(
        trailing_ws.len() <= 1,
        "行尾空白差异变多了（{} 个）——多半是新的规则漂移，不是那处历史遗留：\n{}",
        trailing_ws.len(),
        trailing_ws.join("\n")
    );
    assert!(
        checked >= 500,
        "语料太少（{checked}），这条对账不算过——检查语料目录对不对：{}",
        dir.display()
    );
    assert!(diffs.is_empty(), "有 {} 个文件往返不一致：\n{}", diffs.len(), diffs.join("\n"));
}

/// 同一批文件的**指纹**：手机端用同一套算法算一遍就能直接比对（不用搬文件）。
/// 算法：按文件名排序后，对每个文件取 `名字 + 长度 + 内容字节`，累加成 FNV-1a 64 位。
#[allow(dead_code)]
fn corpus_fingerprint(dir: &Path) -> Option<(usize, u64)> {
    let mut names: Vec<String> = std::fs::read_dir(dir)
        .ok()?
        .filter_map(|e| e.ok())
        .map(|e| e.file_name().to_string_lossy().to_string())
        .filter(|n| n.ends_with(".md") && !n.starts_with("._") && !n.contains(".sync-conflict"))
        .collect();
    names.sort();
    let mut h: u64 = 0xcbf2_9ce4_8422_2325;
    for n in &names {
        let bytes = std::fs::read(dir.join(n)).ok()?;
        for b in n.as_bytes().iter().chain(bytes.iter()) {
            h ^= *b as u64;
            h = h.wrapping_mul(0x1000_0000_01b3);
        }
    }
    Some((names.len(), h))
}
