//! 一次性探针：用内核自己的 HTTP 栈（ureq + rustls + webpki-roots）连一次网关。
//!
//! 存在的理由：换域名（S232）时，Kotlin 那条用 `HttpURLConnection`、系统证书库，
//! 跟内核这条**不是同一套 TLS**。手机上真跑一次出题会往知识库写题，代价太高；
//! 这个探针只做到「TLS 握手 + 拿到 HTTP 状态」为止，能证明域名、证书链、
//! 路径、SNI 都对，而不消耗一次生成。
//!
//! rustls 的根证书是**编进二进制**的（webpki-roots），所以这里跑通等价于
//! Android 上跑通——同一份根、同一套协议栈。
//!
//!     cargo run -p condense-core --offline --example gateway_probe

fn main() {
    let url = condense::extract::BASE_URL;
    println!("目标：{url}");
    let body = r#"{"model":"deepseek-flash","messages":[{"role":"user","content":"hi"}],"max_tokens":1}"#;

    // 故意不带 key：401 说明「连上了，只是没有身份」，正是我们要的证据。
    // 连不上会是 Err(Transport)。
    match ureq::post(url).set("Content-Type", "application/json").send_string(body) {
        Ok(r) => println!("意外成功 HTTP {} —— 说明这个网关不校验 key", r.status()),
        Err(ureq::Error::Status(code, r)) => {
            let text = r.into_string().unwrap_or_default();
            println!("HTTP {code}（TLS 与路由都通）响应体：{}", text.trim());
        }
        Err(e) => panic!("连接失败：{e}"),
    }
}
