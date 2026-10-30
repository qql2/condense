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
}
