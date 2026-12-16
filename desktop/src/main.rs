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

// HTTP 服务是桌面端的封装，与 CLI 同 crate（内核不认识前端）
mod server;

use std::path::{Path, PathBuf};
use std::process::exit;

fn arg_value(args: &[String], name: &str) -> Option<String> {
    args.iter().position(|a| a == name).and_then(|i| args.get(i + 1).cloned())
}

fn main() {
    // S129：CLI 的动作由人发起。AI 内部写入（提取、自动融合）各自用 actor_scope(Ai)
    // 临时覆盖，RAII 在离开时恢复这一层。
    let _actor = condense::writeback::actor_scope(condense::node_file::Actor::User);
    // 环境变量只在**封装层**读：内核拿到的是已经决定好的端点（见 docs/kernel-architecture.md）
    condense::extract::set_api_base(std::env::var("CONDENSE_API_BASE").ok());

    let args: Vec<String> = std::env::args().collect();
    match args.get(1).map(|s| s.as_str()) {
        Some("extract") => cmd_extract(&args[2..]),
        Some("export") => cmd_export(&args[2..]),
        Some("approve") => cmd_approve(&args[2..]),
        Some("speak") => cmd_speak(&args[2..]),
        Some("serve") => cmd_serve(&args[2..]),
        Some("merge") => cmd_merge(&args[2..]),
        // 维护用：把 data/ 从老布局摆成平行布局（repos/default）。不启动服务，只搬目录。
        Some("migrate-layout") => cmd_migrate_layout(),
        Some("--help" | "-h") | None => {
            println!("condense —— 凝结\n\n  extract <raw_dir> --out <nodes_dir> [--out-json <dir>] [--force] [--model X] [--limit N]\n  export [--nodes data/nodes] [--raw data/raw] [--out web-ui/public/graph.json]\n  approve <title> [--nodes data/nodes]\n  speak <title> <text> [--nodes data/nodes] [--user 名字]\n  serve [--host 0.0.0.0] [--port 8080] [--repo <name>] [--repos-root data/repos]\n  merge [--nodes data/nodes] [--dry] [--theirs|--mine]
  migrate-layout
        （把 data/ 摆成平行布局：data/repos/default；幂等，失败自动退回）\n        （同步冲突副本：能自动合的直接合，剩下的列出来）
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

/// 把默认数据目录摆成平行布局（S25）。规则在内核，这里只负责跑和报告。
/// 默认的节点目录：平行布局（data/repos/default/nodes）优先，其次老位置 data/nodes。
///
/// 为什么要这个函数：S25 之后 `data/nodes` 已经不存在了，而 export/approve/speak/merge
/// 的默认值还写着它——迁移完跑一次 `condense export` 就会说「找不到目录」。
fn default_nodes() -> PathBuf {
    let def = condense::repo_layout::default_repo_dir(Path::new("data")).join("nodes");
    if def.is_dir() {
        def
    } else {
        PathBuf::from("data/nodes")
    }
}

fn default_raw() -> PathBuf {
    let def = condense::repo_layout::default_repo_dir(Path::new("data")).join("raw");
    if def.is_dir() {
        def
    } else {
        PathBuf::from("data/raw")
    }
}

fn cmd_migrate_layout() {
    match condense::repo_layout::migrate_legacy(Path::new("data"), &["archive"]) {
        Ok(r) if r.moved.is_empty() && !r.cleaned => {
            println!("[migrate-layout] 已经是平行布局，无需迁移");
        }
        Ok(r) => {
            if !r.moved.is_empty() {
                println!("[migrate-layout] 已搬进 data/repos/default：{}", r.moved.join("、"));
            }
            if r.cleaned {
                println!("[migrate-layout] 清理了上一次迁移留下的旧副本");
            }
        }
        Err(e) => {
            eprintln!("[migrate-layout] 失败（数据留在原处）：{e}");
            exit(1);
        }
    }
    for repo in condense::repo_layout::list(Path::new("data")) {
        let n = std::fs::read_dir(condense::repo_layout::nodes_dir(&repo.root))
            .map(|rd| rd.filter_map(|e| e.ok()).filter(|e| condense::node_file::is_node_path(&e.path())).count())
            .unwrap_or(0);
        println!("  {}  {} 个节点  {}", if repo.is_default { "默认" } else { "    " }, n, repo.root.display());
    }
}

fn cmd_export(args: &[String]) {
    let arg = |name: &str, default: &str| -> PathBuf {
        arg_value(args, name).map(PathBuf::from).unwrap_or_else(|| PathBuf::from(default))
    };
    let nodes = arg_value(args, "--nodes").map(PathBuf::from).unwrap_or_else(default_nodes);
    let raw = arg_value(args, "--raw").map(PathBuf::from).unwrap_or_else(default_raw);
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
    // 目录布局（S25）：规则在内核（condense::repo_layout），这里只是把 data/ 摆正。
    // 老的 `data/nodes` 会搬进 `data/repos/default/nodes`——和手机端同一个形状。
    // 只在默认数据目录下搬；用 --nodes/--raw 指定路径的是回归/脚本场景，不碰。
    if !args.iter().any(|a| a == "--nodes" || a == "--raw") {
        match condense::repo_layout::migrate_legacy(Path::new("data"), &["archive"]) {
            Ok(r) if !r.moved.is_empty() => {
                eprintln!("[repos] 已把老布局整理进 data/repos/default：{}", r.moved.join("、"))
            }
            Ok(_) => {}
            Err(e) => eprintln!("[repos] 布局迁移失败（继续用老布局）：{e}"),
        }
    }
    let def_dir = condense::repo_layout::default_repo_dir(Path::new("data"));
    // 迁移没成功时老目录还在，就继续用它：宁可跑在旧位置，也不能让人打开一个空库
    let pick = |in_default: PathBuf, old: &str| {
        if in_default.exists() { in_default } else { PathBuf::from(old) }
    };
    let legacy = condense::repos::LegacyLayout {
        nodes: pick(def_dir.join("nodes"), "data/nodes"),
        raw: pick(def_dir.join("raw"), "data/raw"),
        cache: arg("--cache", "scripts/out/p03"),
        archive: pick(def_dir.join("archive"), "data/archive"),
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
    let cfg = crate::server::ServeConfig {
        dist,
        repos,
        api_key,
        user,
    };
    let host = arg_value(args, "--host").unwrap_or_else(|| "0.0.0.0".to_string());
    let port: u16 = arg_value(args, "--port").and_then(|v| v.parse().ok()).unwrap_or(8080);
    if let Err(e) = crate::server::serve(&host, port, cfg) {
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
        .unwrap_or_else(default_nodes);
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
        .unwrap_or_else(default_nodes);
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
        .unwrap_or_else(default_nodes);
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
 * 分析与写回都走 `sync_merge`（和 `/api/sync/conflict*` 同一套）——CLI 和 Web 各写一份
 * 一定会有一条先改另一条忘，然后「命令行说能合、网页说不能合」，那种不一致比功能缺失更难查。
 *
 * 基线放 `nodes/` 的**同级** `.sync/`（不在 nodes 里面，否则会被同步工具传出去）；
 * 手机端放在 App 私有目录，两边各记各的「上次一致」。
 */
fn cmd_merge(args: &[String]) {
    use condense::sync_merge::{analyze_all, apply, list_conflicts};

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

    let parent = nodes.parent().unwrap_or(&nodes);
    let base_dir = parent.join(".sync");
    let backup_dir = parent.join("backup");

    let names = list_conflicts(&nodes);
    if names.is_empty() {
        println!("没有冲突副本（{}）", nodes.display());
        return;
    }
    println!("发现 {} 份冲突副本（{}）\n", names.len(), nodes.display());

    let (ok, bad) = analyze_all(&nodes, &base_dir, &names);
    let mut merged_ok = 0usize;
    let mut pending = 0usize;
    let mut failed = 0usize;

    for (name, err) in &bad {
        failed += 1;
        println!("✗ {name}\n   {err}（副本先留着，别删）\n");
    }

    for p in &ok {
        if !p.clean() && !force {
            pending += 1;
            println!("✗ {}", p.node_name);
            if p.mine_missing {
                println!("   （主文件不存在，这是对方新增的）");
            }
            println!("   {} 处需要你定：", p.conflicts.len());
            for c in &p.conflicts {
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
            println!("   未改动。用 --theirs / --mine 统一取一边，或去手机/网页上的收件箱逐条选。\n");
            continue;
        }

        if dry {
            merged_ok += 1;
            println!("✓ {}", p.node_name);
            println!("   能自动合并（--dry，没写盘）");
            for n in &p.notes {
                println!("   · {n}");
            }
            println!();
            continue;
        }

        // 能自动合时 decisions 为空（没有要裁决的）；强制模式给每处冲突都指定方向
        let decisions: std::collections::BTreeMap<String, bool> = p
            .conflicts
            .iter()
            .map(|c| (c.id(), prefer_theirs))
            .collect();

        match apply(&nodes, &base_dir, &backup_dir, &p.conflict_name, &decisions) {
            Ok(a) => {
                merged_ok += 1;
                println!("✓ {}", a.node_name);
                println!("   已写回{}", if p.mine_missing { "（主文件是新建的）" } else { "" });
                for n in &p.notes {
                    println!("   · {n}");
                }
                if a.conflicts > 0 {
                    println!(
                        "   ⚠ 按 --{} 强制写入了 {} 处冲突（另一方的内容只留在归档副本里）",
                        if prefer_theirs { "theirs" } else { "mine" },
                        a.conflicts
                    );
                }
                match a.archived {
                    Some(path) => println!("   副本归档 → {}", path.display()),
                    None => println!("   副本归档失败（副本还留在 nodes/ 里）"),
                }
                if !a.absorbed.is_empty() {
                    println!("   同一节点另有 {} 份副本已被这次合并覆盖，一并归档", a.absorbed.len());
                }
                println!();
            }
            Err(e) => {
                failed += 1;
                println!("✗ {}\n   {e}\n", p.node_name);
            }
        }
    }

    println!("合计：{merged_ok} 份已合并 · {pending} 份待处理 · {failed} 份读不了/失败");
    if merged_ok > 0 && !dry {
        println!("提示：快照还是旧的，跑一次 `condense export` 或重启 serve。");
    }
}
