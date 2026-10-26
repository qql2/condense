/**
 * obslog —— 可观测日志（手写，零依赖）
 *
 * 为什么要有这套东西（2026-10-25）：用户在手机上撞见 `NetworkError when attempting
 * to fetch resource.`，回头查现场——服务端只在**启动时**打印过一行，请求级日志、
 * 错误日志、前端错误一律没有，等于零信息；只能靠猜「是不是我重启服务了」。
 * 本模块补的就是「事后能还原」这件事，代价是每次请求一次 open+append（单人自用，
 * 每天几 MB，可接受；换来的是零依赖、零状态）。
 *
 * 四类记录：
 *   [http  ] 每个 /api 请求：方法、路径、状态码、耗时（静态资源只在非 2xx 时记）
 *   [llm   ] 每次模型调用：环节、模型、耗时、tokens（含 reasoning）、finish_reason
 *   [panic ] 线程 panic（连接线程 panic 以前只进 stderr，进程还活着，最坑）
 *   [client] 前端上报：未捕获异常 / fetch 失败 + 当时的视图、节点、会话
 *
 * 落盘：logs/serve-YYYY-MM-DD.log（按天一个文件，追加写，不进 git）。
 * 只按天滚动、不做大小轮转——单人自用，够用；要清理就删旧文件。
 *
 * 读取：GET /api/logs?tail=200 返回当天文件尾部，前端「诊断」用它。
 */
use std::fs::OpenOptions;
use std::io::Write;
use std::path::PathBuf;
use std::time::{SystemTime, UNIX_EPOCH};

/// 日志目录：工作目录下的 logs/（serve 从项目根启动；换目录启动就会换目录落盘）
pub fn log_dir() -> PathBuf {
    std::env::current_dir()
        .unwrap_or_else(|_| PathBuf::from("."))
        .join("logs")
}

fn today() -> String {
    let now = SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default();
    let (y, mo, d, _, _, _, _) = civil(now.as_secs() as i64 + 8 * 3600);
    format!("{y:04}-{mo:02}-{d:02}")
}

fn now_file() -> PathBuf {
    log_dir().join(format!("serve-{}.log", today()))
}

/// 上海时间「YYYY-MM-DD HH:MM:SS.mmm」——日志必须带秒和毫秒，
/// 排查「两个请求同时打进来谁先超时」全靠它（now_shanghai 只到分钟，不够用）
fn ts() -> String {
    let now = SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default();
    let secs = now.as_secs() as i64 + 8 * 3600;
    let (y, mo, d, h, mi, s, _) = civil(secs);
    format!("{y:04}-{mo:02}-{d:02} {h:02}:{mi:02}:{s:02}.{:03}", now.subsec_millis())
}

/// Howard Hinnant civil_from_days——不引 chrono 的代价就是这个函数（extract 里已有一份）
fn civil(secs: i64) -> (i64, i64, i64, i64, i64, i64, i64) {
    let days = secs.div_euclid(86400);
    let rem = secs.rem_euclid(86400);
    let z = days + 719468;
    let era = z.div_euclid(146097);
    let doe = z.rem_euclid(146097);
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
    let mut y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let mo = if mp < 10 { mp + 3 } else { mp - 9 };
    if mo <= 2 {
        y += 1;
    }
    (y, mo, d, rem / 3600, (rem % 3600) / 60, rem % 60, 0)
}

/// 写一行。**任何失败都静默**——日志不能反过来影响主流程。
/// ERROR 级同时打 stdout（前台能看到），其它只落盘（避免刷屏）。
pub fn line(tag: &str, msg: &str) {
    // 一条记录必须压成一行（2026-10-25）：前端上报的 JS 堆栈、panic 消息都带换行，
    // 原样落盘会把「按行读日志」的解析切碎——诊断面板的标签筛选、grep 全都对不上号。
    // 换行折成 ⏎ 保留可读性，其余控制字符直接丢掉。
    let mut clean = String::with_capacity(msg.len());
    for ch in msg.chars() {
        match ch {
            '\n' => clean.push_str(" ⏎ "),
            '\r' | '\t' => clean.push(' '),
            c if (c as u32) < 0x20 => {}
            c => clean.push(c),
        }
    }
    let text = format!("{} [{:<6}] {}\n", ts(), tag, clean);
    let dir = log_dir();
    let _ = std::fs::create_dir_all(&dir);
    if let Ok(mut f) = OpenOptions::new().create(true).append(true).open(dir.join(format!("serve-{}.log", today()))) {
        let _ = f.write_all(text.as_bytes());
    }
    if tag == "panic" {
        print!("{text}");
    }
}

/// HTTP 请求一行。静态资源（非 /api/）只在非 2xx 时记，否则 js/css/图 会把日志刷满。
pub fn http(method: &str, path: &str, status: u16, ms: u128) {
    http_extra(method, path, status, ms, "");
}

/// 同上，但可以带一句现场说明（写操作记「动了谁」）。
/// 例：`POST /api/approve → 200 368ms · title="ControlGlasses" approved edges=3`
pub fn http_extra(method: &str, path: &str, status: u16, ms: u128, extra: &str) {
    // 诊断面板每刷一次就 GET /api/logs、每上报一次就 POST /api/log/client，
    // 这两个接口自己写日志会把「用户真正关心的记录」挤出去（2026-10-25 实测：
    // 打开面板后满屏都是 /api/log/client → 200）。只留它们失败时的行。
    if status < 400 && (path.starts_with("/api/logs") || path.starts_with("/api/log/client")) {
        return;
    }
    if !path.starts_with("/api/") && status < 400 {
        return;
    }
    let tail = if extra.is_empty() {
        String::new()
    } else {
        format!(" · {extra}")
    };
    line("http", &format!("{method} {path} → {status} {ms}ms{tail}"));
}

/// 模型调用一行。tokens 三个数分别对应 prompt / completion / reasoning——
/// reasoning 单独列出来是因为它也算进 max_tokens（2026-10-25 被截断的根因，
/// 不单独看根本发现不了「输出不长却超配额」）。
pub fn llm(phase: &str, model: &str, ms: u128, tokens: (i64, i64, i64), finish: &str, err: Option<&str>) {
    match err {
        Some(e) => line("llm", &format!("{phase} {model} FAILED {ms}ms: {e}")),
        None => line(
            "llm",
            &format!(
                "{phase} {model} {ms}ms finish={finish} prompt={} completion={} (reasoning={})",
                tokens.0, tokens.1, tokens.2
            ),
        ),
    }
}

/// 前端上报一行。视图/节点/会话都带上——「现场还原」靠这几个字段。
pub fn client(kind: &str, detail: &str, view: &str, node: &str, ua: &str, ver: &str) {
    let ua_short: String = ua.chars().take(80).collect();
    // ver 放在最前面：判断「是不是旧包」比判断机型更快，一列对齐方便扫
    let ver = if ver.is_empty() { "?" } else { ver };
    line(
        "client",
        &format!("{kind} | ver={ver} | view={view} node={node} | {detail} | ua={ua_short}"),
    );
}

/// 读今天日志的尾部 n 行（/api/logs 用）。文件不存在就返回空串。
pub fn tail(n: usize) -> String {
    let Ok(raw) = std::fs::read_to_string(now_file()) else {
        return String::new();
    };
    let lines: Vec<&str> = raw.lines().collect();
    let start = lines.len().saturating_sub(n);
    lines[start..].join("\n")
}

/// 装 panic 钩子：连接线程 panic 时进程不会死，但以前**什么都没留下**。
pub fn install_panic_hook() {
    let prev = std::panic::take_hook();
    std::panic::set_hook(Box::new(move |info| {
        // 线程名 + 位置 + 消息，一行写完（多行会把日志解析切碎）
        let msg = info
            .payload()
            .downcast_ref::<&str>()
            .map(|s| s.to_string())
            .or_else(|| info.payload().downcast_ref::<String>().cloned())
            .unwrap_or_else(|| "（无 payload）".into());
        let at = info
            .location()
            .map(|l| format!("{}:{}", l.file(), l.line()))
            .unwrap_or_else(|| "未知位置".into());
        line("panic", &format!("thread={:?} at={at} msg={}", std::thread::current().name(), msg));
        prev(info);
    }));
}
