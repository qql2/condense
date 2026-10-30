/**
 * fsutil —— 落盘的唯一入口（原子写）
 *
 * 为什么要有这个文件：本项目写的是**用户的知识库**——节点 md、目标、词表、提案、
 * 仓库注册表。以前全项目 30 多处一律 `fs::write`，而 `fs::write` 的语义是
 * 「`O_TRUNC` 打开 + 写」：先把旧文件截成 0 字节，再往里灌新内容。
 * 写一半断电 / 进程被杀 / 磁盘满，留在盘上的是**半截文件**，旧内容已经不可恢复。
 * 对笔记工具来说这是最不可接受的失败模式——丢的不是缓存，是人写过的东西。
 *
 * 原子写的做法（同分区 rename 是原子的，macOS APFS / ext4 / NTFS 都成立）：
 *   1. 在**同一目录**写临时文件 `.<名字>.tmp.<pid>.<seq>`；
 *   2. `sync_all()` 让数据真的落到盘上（不落盘就 rename，断电后可能是空文件）；
 *   3. `fs::rename` 覆盖目标——要么看到旧的，要么看到新的，没有中间态；
 *   4. 顺手 sync 父目录，让 rename 这个动作本身也持久化。
 *
 * 临时文件为什么带 `.` 前缀：节点的指纹扫描只看 `*.md`，临时名是
 * `.A.md.tmp.123.1`（扩展名是 `1`），不会被当成节点读进去。
 *
 * 只解决**进程内/单机**的崩溃安全；不解决多进程同时写同一个文件（那要文件锁，
 * 见 writeback 的写锁——单人自用工具，跨进程的场景暂不存在）。
 */

use std::fs;
use std::io::Write;
use std::path::Path;
use std::sync::atomic::{AtomicU64, Ordering};

/// 同进程内区分临时文件：pid 相同（同一进程的不同线程）时靠它错开，
/// 否则两个请求同时改一个节点会写到同一个临时名上。
static TMP_SEQ: AtomicU64 = AtomicU64::new(0);

/// 原子写：要么整份新内容，要么原封不动的旧内容。
///
/// 失败时保证临时文件已被清理（不会在 nodes/ 里留垃圾）。
pub fn atomic_write(path: impl AsRef<Path>, content: impl AsRef<[u8]>) -> Result<(), std::io::Error> {
    let path = path.as_ref();
    let dir = path.parent().filter(|d| !d.as_os_str().is_empty()).unwrap_or(Path::new("."));
    let name = path
        .file_name()
        .map(|n| n.to_string_lossy().into_owned())
        .unwrap_or_else(|| "out".to_string());
    let seq = TMP_SEQ.fetch_add(1, Ordering::Relaxed);
    let tmp = dir.join(format!(".{name}.tmp.{}.{seq}", std::process::id()));

    // 每一步失败都要把临时文件收走：留在 nodes/ 里的半截文件会被当成节点。
    let r = write_tmp_and_rename(&tmp, path, content.as_ref());
    if r.is_err() {
        let _ = fs::remove_file(&tmp);
    }
    r
}

fn write_tmp_and_rename(tmp: &Path, path: &Path, content: &[u8]) -> Result<(), std::io::Error> {
    let mut f = fs::File::create(tmp)?;
    f.write_all(content)?;
    // 不 sync 就 rename：掉电后新文件可能是「长度对、内容全零」的空洞文件
    f.sync_all()?;
    drop(f);
    fs::rename(tmp, path)?;
    // rename 之后目录项本身也要落盘，否则掉电后可能看到「名字是新的、内容是旧的」
    if let Ok(d) = fs::File::open(path.parent().unwrap_or(Path::new("."))) {
        let _ = d.sync_all();
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn 原子写_内容是完整的() {
        let d = std::env::temp_dir().join(format!("condense-fsutil-{}", std::process::id()));
        let _ = fs::remove_dir_all(&d);
        fs::create_dir_all(&d).unwrap();
        let p = d.join("A.md");
        atomic_write(&p, "第一版").unwrap();
        assert_eq!(fs::read_to_string(&p).unwrap(), "第一版");
        atomic_write(&p, "第二版长一点").unwrap();
        assert_eq!(fs::read_to_string(&p).unwrap(), "第二版长一点");
        // 不留临时文件
        let left: Vec<_> = fs::read_dir(&d).unwrap().filter_map(|e| e.ok()).collect();
        assert_eq!(left.len(), 1, "目录里只该有 A.md：{left:?}");
        fs::remove_dir_all(&d).unwrap();
    }

    #[test]
    fn 原子写_覆盖后旧内容不存在中间态() {
        let d = std::env::temp_dir().join(format!("condense-fsutil-b-{}", std::process::id()));
        let _ = fs::remove_dir_all(&d);
        fs::create_dir_all(&d).unwrap();
        let p = d.join("n.md");
        atomic_write(&p, "x".repeat(100_000)).unwrap();
        atomic_write(&p, "短").unwrap();
        assert_eq!(fs::read_to_string(&p).unwrap(), "短", "覆盖后不能残留旧内容");
        fs::remove_dir_all(&d).unwrap();
    }

    #[test]
    fn 写不存在的目录要报错且不留垃圾() {
        let d = std::env::temp_dir().join(format!("condense-fsutil-c-{}", std::process::id()));
        let _ = fs::remove_dir_all(&d);
        assert!(atomic_write(&d.join("x.md"), "内容").is_err());
    }
}
