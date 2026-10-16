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
        Some("--help" | "-h") | None => {
            println!("condense —— 凝结\n\n  extract <raw_dir> --out <nodes_dir> [--out-json <dir>] [--force] [--model X] [--limit N]\n  export [--nodes data/nodes] [--raw data/raw] [--out web-ui/public/graph.json]\n  approve <title> [--nodes data/nodes]\n  speak <title> <text> [--nodes data/nodes] [--user 名字]\n  serve [--host 0.0.0.0] [--port 8080] [--repo <name>] [--repos-root data/repos]
        （给 --nodes/--raw 则退回旧式单仓库模式）
        [--cache scripts/out/p03] [--archive data/archive]
\n  环境变量：PACKY_API_KEY（对话调模型用，不落盘）· CONDENSE_USER（口述落款）");
        }
        Some(other) => {
            eprintln!("未知子命令: {other}（可用: extract, export, approve, speak, serve）");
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
