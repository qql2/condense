/**
 * 共享 fixture 往返（双份实现的三道防线之一）。
 *
 * `tests/fixtures/node_*.md` 由 `cargo run --example gen_fixtures` 生成，
 * **Rust 和 Android Kotlin 各跑一遍同样的断言**：
 *
 *     原文 bytes == write_node(read_node(原文 bytes))
 *
 * 为什么要两边都跑：Rust 这条测试红了 = Rust 的写回坏了；
 * Kotlin 那条红了 = Kotlin 的写回坏了。只跑一边，另一边坏了没人知道——
 * 而「手机上看到的知识库和电脑上不一样」正是这个项目最不能接受的事。
 *
 * fixture 里刻意覆盖了真实语料还没有的形状（历史树、别名、细颗粒调度、多行边说明），
 * 因为真实语料的坑在「没见过的形状」里，不在「见过 500 次的形状」里。
 */
use condense::node_file::{read_node, write_node};
use std::path::PathBuf;

fn fixtures() -> Vec<PathBuf> {
    let dir = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("tests/fixtures");
    let mut v: Vec<PathBuf> = std::fs::read_dir(&dir)
        .unwrap_or_else(|e| panic!("读不到 fixture 目录 {}: {e}", dir.display()))
        .filter_map(|e| e.ok())
        .map(|e| e.path())
        .filter(|p| p.extension().is_some_and(|x| x == "md"))
        .collect();
    v.sort();
    assert!(!v.is_empty(), "{} 里没有 md", dir.display());
    v
}

#[test]
fn 共享fixture_读再写必须逐字节还原() {
    let files = fixtures();
    let mut failed: Vec<String> = Vec::new();
    for p in &files {
        let name = p.file_name().unwrap().to_string_lossy().to_string();
        let md = std::fs::read_to_string(p).unwrap();
        let node = match read_node(&md) {
            Ok(n) => n,
            Err(e) => {
                failed.push(format!("{name}: 读失败 {e}"));
                continue;
            }
        };
        match write_node(&node) {
            Ok(out) if out == md => {}
            Ok(out) => failed.push(format!(
                "{name}: 写回与原文字节不一致（原 {} 字节，写回 {} 字节）\n{}",
                md.len(),
                out.len(),
                first_diff(&md, &out)
            )),
            Err(e) => failed.push(format!("{name}: 写失败 {e}")),
        }
    }
    assert!(
        failed.is_empty(),
        "共 {} 个 fixture，{} 个往返失败：\n{}",
        files.len(),
        failed.len(),
        failed.join("\n\n")
    );
    println!("[fixture] {} 个文件往返逐字节一致", files.len());
}

/// 找出第一处差异的行号，报错时能直接定位（只印原文和写回的那一行）
fn first_diff(a: &str, b: &str) -> String {
    let al: Vec<&str> = a.split('\n').collect();
    let bl: Vec<&str> = b.split('\n').collect();
    for i in 0..al.len().max(bl.len()) {
        let x = al.get(i).copied().unwrap_or("<无>");
        let y = bl.get(i).copied().unwrap_or("<无>");
        if x != y {
            return format!("  第 {} 行\n  原文: {:?}\n  写回: {:?}", i + 1, x, y);
        }
    }
    "  （长度不同但没有行差异，检查结尾换行）".to_string()
}
