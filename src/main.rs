/**
 * condense CLI —— P0-3 图谱构建流水线入口
 *
 * 用法：
 *   PACKY_API_KEY=sk-xxx cargo run --release -- extract data/raw/ --out data/nodes/
 *     [--out-json scripts/out/p03] [--force] [--model deepseek-flash] [--limit N]
 *
 * 断点语义：--out-json 下已有 <文件名>.json 的材料直接复用缓存响应，不重新花钱。
 * key 只从环境变量读，永不落盘。
 */

use std::path::PathBuf;
use std::process::exit;

fn arg_value(args: &[String], name: &str) -> Option<String> {
    args.iter().position(|a| a == name).and_then(|i| args.get(i + 1).cloned())
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    match args.get(1).map(|s| s.as_str()) {
        Some("extract") => cmd_extract(&args[2..]),
        Some("export") => cmd_export(&args[2..]),
        Some("approve") => cmd_approve(&args[2..]),
        Some("speak") => cmd_speak(&args[2..]),
        Some("serve") => cmd_serve(&args[2..]),
        Some("merge") => cmd_merge(&args[2..]),
        Some("--help" | "-h") | None => {
            println!("condense —— 凝结\n\n  extract <raw_dir> --out <nodes_dir> [--out-json <dir>] [--force] [--model X] [--limit N]\n  export [--nodes data/nodes] [--raw data/raw] [--out web-ui/public/graph.json]\n  approve <title> [--nodes data/nodes]\n  speak <title> <text> [--nodes data/nodes] [--user 名字]\n  serve [--host 0.0.0.0] [--port 8080] [--repo <name>] [--repos-root data/repos]\n  merge [--nodes data/nodes] [--dry] [--theirs|--mine]\n        （同步冲突副本：能自动合的直接合，剩下的列出来）
        （给 --nodes/--raw 则退回旧式单仓库模式）
        [--cache scripts/out/p03] [--archive data/archive]
\n  环境变量：PACKY_API_KEY（对话调模型用，不落盘）· CONDENSE_USER（口述落款）");
        }
        Some(other) => {
            eprintln!("未知子命令: {other}（可用: extract, export, approve, speak, serve, merge）");
            exit(2);
        }
    }
}

fn cmd_export(args: &[String]) {
    let arg = |name: &str, default: &str| -> PathBuf {
        arg_value(args, name).map(PathBuf::from).unwrap_or_else(|| PathBuf::from(default))
    };
    let nodes = arg("--nodes", "data/nodes");
    let raw = arg("--raw", "data/raw");
    let out = arg("--out", "web-ui/public/graph.json");
    match condense::extract::run_export(&nodes, &raw, &out) {
        Ok(s) => println!(
            "[export] 节点 {} · 陈述 {} · ai_inferred {} · 警告 {} → {}",
            s.nodes, s.statements, s.ai_inferred, s.warnings, out.display()
        ),
        Err(e) => {
            eprintln!("[export] 失败: {e}");
            exit(1);
        }
    }
}

/// 起服务：静态托管 dist + /api/approve + 对话三接口。默认监听 0.0.0.0（局域网/域名可访问）。
/// PACKY_API_KEY 从环境变量读（对话用；没有也能起，只是对话接口不可用）。
/// CONDENSE_USER 决定口述落款是谁；没配就取 git config user.name，再没有就 "me"。
fn cmd_serve(args: &[String]) {
    let arg = |name: &str, default: &str| -> std::path::PathBuf {
        arg_value(args, name).map(std::path::PathBuf::from)
            .unwrap_or_else(|| std::path::PathBuf::from(default))
    };
    let dist = arg("--dist", "web-ui/dist");
    let api_key = std::env::var("PACKY_API_KEY").ok().filter(|k| !k.is_empty());
    let user = std::env::var("CONDENSE_USER")
        .ok()
        .filter(|u| !u.is_empty())
        .or_else(|| {
            std::process::Command::new("git")
                .args(["config", "user.name"])
                .output()
                .ok()
                .filter(|o| o.status.success())
                .map(|o| String::from_utf8_lossy(&o.stdout).trim().to_string())
                .filter(|u| !u.is_empty())
        })
        .unwrap_or_else(|| "me".to_string());
    let legacy = condense::repos::LegacyLayout {
        nodes: PathBuf::from("data/nodes"),
        raw: PathBuf::from("data/raw"),
        cache: arg("--cache", "scripts/out/p03"),
        archive: arg("--archive", "data/archive"),
        snapshot: arg("--snapshot", "web-ui/public/graph.json"),
    };
    let repos = if args.iter().any(|a| a == "--nodes" || a == "--raw") {
        // 旧式旗标：不落盘的匿名单仓库（回归与脚本零影响）
        condense::repos::RepoRegistry::single_anonymous(condense::repos::LegacyLayout {
            nodes: arg("--nodes", "data/nodes"),
            raw: arg("--raw", "data/raw"),
            cache: legacy.cache.clone(),
            archive: legacy.archive.clone(),
            snapshot: legacy.snapshot.clone(),
        })
    } else {
        condense::repos::RepoRegistry::load(
            arg("--repos-root", "data/repos"),
            legacy,
            arg_value(args, "--repo"),
        )
    };
    let cfg = condense::server::ServeConfig {
        dist,
        repos,
        api_key,
        user,
    };
    let host = arg_value(args, "--host").unwrap_or_else(|| "0.0.0.0".to_string());
    let port: u16 = arg_value(args, "--port").and_then(|v| v.parse().ok()).unwrap_or(8080);
    if let Err(e) = condense::server::serve(&host, port, cfg) {
        eprintln!("[serve] 失败: {e}");
        exit(1);
    }
}

/// 认可：候选 → 正式，节点 + 它连出去的边一起（core-design §3.3）。
/// 重复认可是无操作，不是报错。
fn cmd_approve(args: &[String]) {
    let title = match args.first() {
        Some(t) => t.clone(),
        None => {
            eprintln!("用法: condense approve <title> [--nodes data/nodes]");
            exit(2);
        }
    };
    let nodes = arg_value(args, "--nodes").map(std::path::PathBuf::from)
        .unwrap_or_else(|| std::path::PathBuf::from("data/nodes"));
    match condense::writeback::approve_node(&nodes, &title) {
        Ok(condense::writeback::ApproveOutcome::Approved { edges }) => {
            println!("✅ 已认可「{title}」→ 正式（连带认可 {edges} 条边）");
        }
        Ok(condense::writeback::ApproveOutcome::AlreadyFormal) => {
            println!("「{title}」已经是正式，无操作");
        }
        Ok(condense::writeback::ApproveOutcome::AlreadyYours) => {
            println!("「{title}」已经是「你的」（终态），不需要认可");
        }
        Err(e) => {
            eprintln!("[approve] 失败: {e}");
            exit(1);
        }
    }
}

/// 口述：把一段（用户确认过的）话追加为 user 陈述，节点转「你的」（core-design §3.3）。
/// CLI 主要给不开服务的时候用；UI 走 /api/speak，同一个 writeback::speak。
fn cmd_speak(args: &[String]) {
    let positional: Vec<&String> = args.iter().filter(|a| !a.starts_with("--")).collect();
    if positional.len() < 2 {
        eprintln!("用法: condense speak <title> <text> [--nodes data/nodes] [--user 名字]");
        exit(2);
    }
    let title = positional[0].clone();
    let text = positional[1].clone();
    let nodes = arg_value(args, "--nodes").map(std::path::PathBuf::from)
        .unwrap_or_else(|| std::path::PathBuf::from("data/nodes"));
    let user = arg_value(args, "--user").unwrap_or_else(|| "me".to_string());
    match condense::writeback::speak(&nodes, &title, &text, &user) {
        Ok(out) => println!(
            "✅ 已口述「{title}」→ 你的（陈述 {} 条，新脚注 {}）",
            out.statements, out.footnote_id
        ),
        Err(e) => {
            eprintln!("[speak] 失败: {}", e.0);
            exit(1);
        }
    }
}

fn cmd_extract(args: &[String]) {
    let raw_dir = args.first().map(PathBuf::from).unwrap_or_else(|| {
        eprintln!("用法: condense extract <raw_dir> --out <nodes_dir>");
        exit(2);
    });
    let nodes_dir = arg_value(args, "--out").map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from("data/nodes"));
    let out_json = arg_value(args, "--out-json").map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from("scripts/out/p03"));
    let model = arg_value(args, "--model").unwrap_or(condense::extract::DEFAULT_MODEL.to_string());
    let limit: Option<usize> = arg_value(args, "--limit").and_then(|v| v.parse().ok());
    let force = args.iter().any(|a| a == "--force");

    let api_key = std::env::var("PACKY_API_KEY").unwrap_or_else(|_| {
        eprintln!("缺 PACKY_API_KEY 环境变量（key 不落盘，运行时注入）");
        exit(2);
    });

    let mut raw_dir = raw_dir;
    if let Some(n) = limit {
        // 临时目录装前 n 份材料（软链可能更省，但拷贝在 Windows 也成立）
        let tmp = std::env::temp_dir().join(format!("condense-limit-{n}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&tmp);
        std::fs::create_dir_all(&tmp).expect("建临时目录");
        let mut files: Vec<_> = std::fs::read_dir(&raw_dir).expect("读 raw 目录")
            .filter_map(|e| e.ok().map(|e| e.path()))
            .filter(|p| p.extension().map_or(false, |x| x == "md"))
            .collect();
        files.sort();
        for f in files.into_iter().take(n) {
            let dst = tmp.join(f.file_name().unwrap());
            std::fs::copy(&f, &dst).expect("拷贝材料");
        }
        raw_dir = tmp;
        println!("[limit] 取前 {n} 份材料: {}", raw_dir.display());
    }

    eprintln!("[extract] model={model} raw={} out={} cache={}", raw_dir.display(), nodes_dir.display(), out_json.display());
    let t0 = std::time::Instant::now();
    let on_progress = |p: condense::extract::ExtractProgress| {
        eprintln!(
            "[{}/{}] {}（{}，本篇 {:.0}s，累计 {} 节点 {} 句）",
            p.done, p.total, p.file, if p.cached { "缓存" } else { "新调用" }, p.secs, p.nodes, p.statements
        );
    };
    match condense::extract::run_extract(&raw_dir, &nodes_dir, &out_json, &api_key, &model, force, Some(&on_progress)) {
        Ok(r) => {
            println!("\n===== P0-3 提取报告 =====");
            println!("材料: {} 份（缓存复用 {}，真调用 {}）", r.files, r.skipped, r.files - r.skipped);
            println!("节点: {} 个文件，共 {} 句陈述", r.nodes_written, r.statements);
            println!("⚠️ ai_inferred（无原文依据，待审）: {}", r.ai_inferred);
            if !r.truncated.is_empty() {
                println!("❗截断（finish=length）: {}", r.truncated.join(", "));
            }
            if !r.notes.skipped_contrib.is_empty() {
                println!("材料级幂等（已在图中，跳过重复贡献）: {} 条", r.notes.skipped_contrib.len());
            }
            if !r.renamed.is_empty() {
                println!("文件名净化（清掉旧脏名）: {} 个 → {}", r.renamed.len(), r.renamed.join(" | "));
            }
            if !r.notes.merged_titles.is_empty() {
                println!("同名合并: {}（各自脚注独立，built 已追加）", r.notes.merged_titles.join(", "));
            }
            if r.notes.dup_edges > 0 {
                println!("重复边去重: {} 条", r.notes.dup_edges);
            }
            if !r.notes.dangling_edges.is_empty() {
                println!("悬空边 {} 条（from 节点不存在，未入库）:", r.notes.dangling_edges.len());
                for d in &r.notes.dangling_edges { println!("  - {d}"); }
            }
            if r.citation_errors.is_empty() {
                println!("引文校验: 全部逐字命中 ✅");
            } else {
                println!("引文校验: ❌ {} 条不过:", r.citation_errors.len());
                for e in &r.citation_errors { println!("  - {e}"); }
            }
            println!("耗时: {:.1}s", t0.elapsed().as_secs_f64());
        }
        Err(e) => {
            eprintln!("[extract] 失败: {e}");
            exit(1);
        }
    }
}

/* ────────────────── merge：同步冲突副本的处理 ────────────────── */

/**
 * 扫 `nodes/` 下的冲突副本，能自动合的直接合，剩下的列出来。
 *
 * 与手机端的收件箱同口径（同一套三方合并规则）。区别是这里没有逐条裁决：
 * CLI 的定位是「批量自动合 + 报告」，真要逐条选去手机（或以后的 Web 端）。
 *
 * 基线放 `nodes/` 的**同级** `.sync/`（不在 nodes 里面，否则会被同步工具传出去）；
 * 手机端放在 App 私有目录，两边各记各的「上次一致」。
 */
fn cmd_merge(args: &[String]) {
    let nodes = arg_value(args, "--nodes").map(PathBuf::from).unwrap_or_else(|| PathBuf::from("data/nodes"));
    let dry = args.iter().any(|a| a == "--dry");
    let prefer_theirs = args.iter().any(|a| a == "--theirs");
    let prefer_mine = args.iter().any(|a| a == "--mine");
    if prefer_theirs && prefer_mine {
        eprintln!("--theirs 与 --mine 不能一起用");
        exit(2);
    }
    // --theirs / --mine 的语义是「有冲突也照样写，统一取那一边」。
    // 不给就是安全模式：有冲突只报告、不动文件。
    let force = prefer_theirs || prefer_mine;
    if !nodes.is_dir() {
        eprintln!("节点目录不存在：{}", nodes.display());
        exit(1);
    }

    let base_dir = nodes.parent().unwrap_or(&nodes).join(".sync");
    let backup_dir = nodes.parent().unwrap_or(&nodes).join("backup");

    let names: Vec<String> = std::fs::read_dir(&nodes)
        .map(|rd| {
            rd.filter_map(|e| e.ok())
                .map(|e| e.file_name().to_string_lossy().to_string())
                .filter(|n| condense::node_file::is_conflict_copy(n))
                .collect()
        })
        .unwrap_or_default();

    if names.is_empty() {
        println!("没有冲突副本（{}）", nodes.display());
        return;
    }
    println!("发现 {} 份冲突副本（{}）\n", names.len(), nodes.display());

    let mut merged_ok = 0usize;
    let mut pending = 0usize;
    let mut broken = 0usize;

    for name in &names {
        let node_name = condense::merge::base_name_of(name);
        let theirs_md = match std::fs::read_to_string(nodes.join(name)) {
            Ok(s) => s,
            Err(e) => {
                broken += 1;
                println!("✗ {node_name}\n   读不了副本：{e}\n");
                continue;
            }
        };
        let theirs = match condense::node_file::read_node(&theirs_md) {
            Ok(n) => n,
            Err(e) => {
                broken += 1;
                println!("✗ {node_name}\n   副本本身不是合法节点：{e}\n");
                continue;
            }
        };
        let mine_path = nodes.join(&node_name);
        let (mine, mine_missing) = if mine_path.is_file() {
            match std::fs::read_to_string(&mine_path).ok().and_then(|s| condense::node_file::read_node(&s).ok()) {
                Some(n) => (n, false),
                None => {
                    broken += 1;
                    println!("✗ {node_name}\n   主文件读不了（副本先留着，别删）\n");
                    continue;
                }
            }
        } else {
            (theirs.clone(), true)
        };

        // 没基线就退化成两路（拿主文件当基线）——宁可多留不丢
        let base = std::fs::read_to_string(base_dir.join(&node_name))
            .ok()
            .and_then(|s| condense::node_file::read_node(&s).ok())
            .unwrap_or_else(|| mine.clone());

        let r = condense::merge::merge(&base, &mine, &theirs, prefer_theirs);

        if !r.clean() && !force {
            pending += 1;
            println!("✗ {node_name}");
            if mine_missing {
                println!("   （主文件不存在，这是对方新增的）");
            }
            println!("   {} 处需要你定：", r.conflicts.len());
            for c in &r.conflicts {
                match c {
                    condense::merge::Conflict::Scalar { field, base, mine, theirs } => {
                        println!("   · {field}");
                        println!("     基线：  {base}");
                        println!("     我这版：{mine}");
                        println!("     对方：  {theirs}");
                    }
                    condense::merge::Conflict::Item { field, key, mine, theirs } => {
                        println!("   · {field}「{key}」");
                        println!("     我这版：{}", mine.clone().unwrap_or_else(|| "（删掉了）".into()));
                        println!("     对方：  {}", theirs.clone().unwrap_or_else(|| "（删掉了）".into()));
                    }
                }
            }
            println!("   未改动。用 --theirs / --mine 统一取一边，或去手机收件箱逐条选。\n");
            continue;
        }

        if dry {
            merged_ok += 1;
            println!("✓ {node_name}");
            println!("   能自动合并（--dry，没写盘）");
            for n in &r.notes {
                println!("   · {n}");
            }
            println!();
            continue;
        }

        // 先序列化，再写——写坏了在落盘前抛，不留半截文件
        let out = match condense::node_file::write_node(&r.merged) {
            Ok(s) => s,
            Err(e) => {
                broken += 1;
                println!("✗ {node_name}\n   序列化失败（没动文件）：{e}\n");
                continue;
            }
        };
        if let Err(e) = condense::fsutil::atomic_write(&mine_path, &out) {
            broken += 1;
            println!("✗ {node_name}\n   写回失败（副本还在）：{e}\n");
            continue;
        }
        // 归档副本：合并是有损的，被丢掉的那一版只存在于副本里
        let archived = archive_conflict(&nodes, &backup_dir, name);
        // 基线跟上新内容，否则下次冲突拿过期基线去合
        let _ = condense::fsutil::atomic_write(base_dir.join(&node_name), &out);

        merged_ok += 1;
        println!("✓ {node_name}");
        println!("   已写回{}", if mine_missing { "（主文件是新建的）" } else { "" });
        if !r.clean() {
            println!(
                "   ⚠ 按 --{} 强制写入了 {} 处冲突（另一方的内容只留在归档副本里）",
                if prefer_theirs { "theirs" } else { "mine" },
                r.conflicts.len()
            );
        }
        for n in &r.notes {
            println!("   · {n}");
        }
        match archived {
            Some(p) => println!("   副本归档 → {}", p.display()),
            None => println!("   副本归档失败（副本还留在 nodes/ 里）"),
        }
        println!();
    }

    println!(
        "合计：{} 份已合并 · {} 份待处理 · {} 份读不了",
        merged_ok, pending, broken
    );
    if merged_ok > 0 && !dry {
        println!("提示：快照还是旧的，跑一次 `condense export` 或重启 serve。");
    }
}

/** 把冲突副本移进 `backup/`，不删——被丢掉的那一版只在这里。 */
fn archive_conflict(nodes: &std::path::Path, backup: &std::path::Path, name: &str) -> Option<PathBuf> {
    let src = nodes.join(name);
    if !src.is_file() {
        return None;
    }
    if !backup.is_dir() && std::fs::create_dir_all(backup).is_err() {
        return None;
    }
    let stamp = chrono_like_stamp();
    let mut dst = backup.join(format!("{name}.{stamp}.conflict"));
    let mut n = 2;
    while dst.exists() {
        dst = backup.join(format!("{name}.{stamp}-{n}.conflict"));
        n += 1;
    }
    if std::fs::rename(&src, &dst).is_ok() {
        return Some(dst);
    }
    // 跨分区时 rename 会失败，退回复制 + 删
    if std::fs::copy(&src, &dst).is_ok() && std::fs::remove_file(&src).is_ok() {
        return Some(dst);
    }
    None
}

/** `YYYYmmdd-HHMMSS`（本地时间，粗到秒——归档件不参与排序，够用） */
fn chrono_like_stamp() -> String {
    // 零依赖：用 SystemTime 反推本地时间要写一堆，直接复用 export 里的日期函数
    let now = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    let days = (now / 86_400) as i64;
    let secs = now % 86_400;
    let (y, m, d) = civil_from_days(days);
    format!("{y:04}{m:02}{d:02}-{:02}{:02}{:02}", secs / 3600, (secs % 3600) / 60, secs % 60)
}

/** 天数（1970-01-01 起）→ 公历年月日。Hinnant 算法。 */
fn civil_from_days(z: i64) -> (i64, u32, u32) {
    let z = z + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = (z - era * 146_097) as u64;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let y = yoe as i64 + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = (doy - (153 * mp + 2) / 5 + 1) as u32;
    let m = if mp < 10 { mp + 3 } else { mp - 9 } as u32;
    (if m <= 2 { y + 1 } else { y }, m, d)
}
