/**
 * json_mini —— 极简 JSON 解析器（零依赖）
 *
 * 存在的理由和 yaml_mini 一样：不引外部库，换离线可构建 + 格式问题第一时间报错。
 * 目前只被测试与 examples 用到（读 P0-1 探针输出 scripts/out 下的 .json）。
 * 探针输出是 Python json.dump(ensure_ascii=False) 的产物：纯 UTF-8、无 \u 转义，
 * 但本实现照样处理 \u（含代理对），免得以后换 dump 配置就炸。
 */

use std::collections::BTreeMap;
use std::fmt;

#[derive(Debug, Clone, PartialEq)]
pub enum JsonValue {
    Null,
    Bool(bool),
    Num(f64),
    Str(String),
    Arr(Vec<JsonValue>),
    Obj(BTreeMap<String, JsonValue>),
}

impl JsonValue {
    pub fn get(&self, key: &str) -> Option<&JsonValue> {
        match self {
            JsonValue::Obj(m) => m.get(key),
            _ => None,
        }
    }
    pub fn as_str(&self) -> Option<&str> {
        match self {
            JsonValue::Str(s) => Some(s.as_str()),
            _ => None,
        }
    }

    pub fn as_bool(&self) -> Option<bool> {
        match self {
            JsonValue::Bool(b) => Some(*b),
            _ => None,
        }
    }
    pub fn as_arr(&self) -> Option<&[JsonValue]> {
        match self {
            JsonValue::Arr(v) => Some(v.as_slice()),
            _ => None,
        }
    }
    pub fn as_f64(&self) -> Option<f64> {
        match self {
            JsonValue::Num(n) => Some(*n),
            _ => None,
        }
    }
    pub fn as_i64(&self) -> Option<i64> {
        match self {
            JsonValue::Num(n) => Some(*n as i64),
            _ => None,
        }
    }
}

#[derive(Debug, Clone)]
pub struct JsonError(pub String);

impl fmt::Display for JsonError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{}", self.0)
    }
}
impl std::error::Error for JsonError {}

/// 嵌套层数上限。
///
/// parse_value → parse_obj/parse_arr → parse_value 是递归的。以前没有上限：
/// 输入 `[[[[...` 十万层就栈溢出——那是 SIGSEGV，不是 panic，`obslog` 的 panic
/// 钩子**记不下来**，`catch_unwind` 也抓不住，整个服务进程直接消失。
/// 而 parse_json 的入参有两路都不可信：前端请求体，和 LLM 的输出。
///
/// 64 层对真实数据绰绰有余（本项目最深的是 {nodes:[{statements:[{...}]}]}，4 层）；
/// 超了就当坏数据报错，由调用方决定重试还是降级。
const MAX_DEPTH: usize = 64;

struct Parser<'a> {
    b: &'a [u8],
    i: usize,
    depth: usize,
}

impl<'a> Parser<'a> {
    fn err<T>(&self, msg: String) -> Result<T, JsonError> {
        Result::Err(JsonError(format!("{} (字节偏移 {})", msg, self.i)))
    }

    /// 进入一层容器前调用：超深直接拒绝，避免递归把栈打穿。
    fn enter(&mut self) -> Result<(), JsonError> {
        if self.depth >= MAX_DEPTH {
            return self.err(format!("嵌套超过 {MAX_DEPTH} 层，拒绝解析"));
        }
        self.depth += 1;
        Ok(())
    }

    fn skip_ws(&mut self) {
        while self.i < self.b.len() && matches!(self.b[self.i], b' ' | b'\t' | b'\n' | b'\r') {
            self.i += 1;
        }
    }

    fn parse_value(&mut self) -> Result<JsonValue, JsonError> {
        self.skip_ws();
        let c = *self.b.get(self.i).ok_or_else(|| JsonError("意外结束".into()))?;
        match c {
            b'{' => self.parse_obj(),
            b'[' => self.parse_arr(),
            b'"' => Ok(JsonValue::Str(self.parse_string()?)),
            b't' => {
                self.expect("true")?;
                Ok(JsonValue::Bool(true))
            }
            b'f' => {
                self.expect("false")?;
                Ok(JsonValue::Bool(false))
            }
            b'n' => {
                self.expect("null")?;
                Ok(JsonValue::Null)
            }
            _ if c == b'-' || c.is_ascii_digit() => self.parse_number(),
            _ => self.err(format!("无法识别的字符: {}", c as char)),
        }
    }

    fn expect(&mut self, lit: &str) -> Result<(), JsonError> {
        if self.b[self.i..].starts_with(lit.as_bytes()) {
            self.i += lit.len();
            Ok(())
        } else {
            self.err(format!("期望 {}", lit))
        }
    }

    fn parse_string(&mut self) -> Result<String, JsonError> {
        // 调用前 self.i 指向开头的 "
        self.i += 1;
        let mut out = String::new();
        loop {
            let c = *self
                .b
                .get(self.i)
                .ok_or_else(|| JsonError("字符串未闭合".into()))?;
            match c {
                b'"' => {
                    self.i += 1;
                    return Ok(out);
                }
                b'\\' => {
                    self.i += 1;
                    let e = *self
                        .b
                        .get(self.i)
                        .ok_or_else(|| JsonError("转义未闭合".into()))?;
                    self.i += 1;
                    match e {
                        b'"' => out.push('"'),
                        b'\\' => out.push('\\'),
                        b'/' => out.push('/'),
                        b'b' => out.push('\u{8}'),
                        b'f' => out.push('\u{c}'),
                        b'n' => out.push('\n'),
                        b'r' => out.push('\r'),
                        b't' => out.push('\t'),
                        b'u' => out.push(self.parse_unicode_escape()?),
                        _ => return self.err(format!("未知转义: \\{}", e as char)),
                    }
                }
                _ => {
                    // 逐字节拷 UTF-8（输入保证是合法 UTF-8）
                    let start = self.i;
                    while self.i < self.b.len() && self.b[self.i] != b'"' && self.b[self.i] != b'\\'
                    {
                        self.i += 1;
                    }
                    out.push_str(
                        std::str::from_utf8(&self.b[start..self.i])
                            .map_err(|e| JsonError(format!("非法 UTF-8: {}", e)))?,
                    );
                }
            }
        }
    }

    fn parse_hex4(&mut self) -> Result<u32, JsonError> {
        if self.i + 4 > self.b.len() {
            return self.err("\\u 后不足 4 位".into());
        }
        let s = std::str::from_utf8(&self.b[self.i..self.i + 4])
            .map_err(|e| JsonError(format!("非法 UTF-8: {}", e)))?;
        // 先自己判一遍十六进制：`from_str_radix` 会接受 "+123" 这种，
        // 于是 `\u+123` 会被当合法转义放过——错的输入该报错，不该被静默接受。
        if !s.bytes().all(|c| c.is_ascii_hexdigit()) {
            return self.err(format!("\\u 不是四位十六进制: {}", s));
        }
        let v = u32::from_str_radix(s, 16).map_err(|_| JsonError(format!("\\u 不是十六进制: {}", s)))?;
        self.i += 4;
        Ok(v)
    }

    fn parse_unicode_escape(&mut self) -> Result<char, JsonError> {
        let hi = self.parse_hex4()?;
        // 代理对
        if (0xD800..0xDC00).contains(&hi) {
            if self.b[self.i..].starts_with(b"\\u") {
                self.i += 2;
                let lo = self.parse_hex4()?;
                if (0xDC00..0xE000).contains(&lo) {
                    let cp = 0x10000 + ((hi - 0xD800) << 10) + (lo - 0xDC00);
                    return char::from_u32(cp).ok_or_else(|| JsonError("非法码位".into()));
                }
                return Err(JsonError("高位代理后未跟低位代理".into()));
            }
            return Err(JsonError("孤立的高位代理".into()));
        }
        char::from_u32(hi).ok_or_else(|| JsonError("非法码位".into()))
    }

    fn parse_number(&mut self) -> Result<JsonValue, JsonError> {
        let start = self.i;
        if self.i < self.b.len() && self.b[self.i] == b'-' {
            self.i += 1;
        }
        let digits0 = self.i;
        while self.i < self.b.len() && self.b[self.i].is_ascii_digit() {
            self.i += 1;
        }
        if self.i == digits0 {
            return self.err("数字缺整数位".into());
        }
        if self.i < self.b.len() && self.b[self.i] == b'.' {
            self.i += 1;
            let d = self.i;
            while self.i < self.b.len() && self.b[self.i].is_ascii_digit() {
                self.i += 1;
            }
            if self.i == d {
                return self.err("小数点后缺数字".into());
            }
        }
        if self.i < self.b.len() && (self.b[self.i] == b'e' || self.b[self.i] == b'E') {
            self.i += 1;
            if self.i < self.b.len() && (self.b[self.i] == b'+' || self.b[self.i] == b'-') {
                self.i += 1;
            }
            let d = self.i;
            while self.i < self.b.len() && self.b[self.i].is_ascii_digit() {
                self.i += 1;
            }
            if self.i == d {
                return self.err("指数缺数字".into());
            }
        }
        let s = std::str::from_utf8(&self.b[start..self.i])
            .map_err(|e| JsonError(format!("非法 UTF-8: {}", e)))?;
        s.parse::<f64>()
            .map(JsonValue::Num)
            .map_err(|e| JsonError(format!("数字解析失败 {}: {}", s, e)))
    }

    fn parse_arr(&mut self) -> Result<JsonValue, JsonError> {
        self.enter()?;
        let r = self.parse_arr_inner();
        self.depth -= 1; // 成败都要退层：Err 也走这里，否则后续解析会在错误的层数上继续
        r
    }

    fn parse_arr_inner(&mut self) -> Result<JsonValue, JsonError> {
        self.i += 1; // [
        let mut out = Vec::new();
        self.skip_ws();
        if self.i < self.b.len() && self.b[self.i] == b']' {
            self.i += 1;
            return Ok(JsonValue::Arr(out));
        }
        loop {
            out.push(self.parse_value()?);
            self.skip_ws();
            let c = *self.b.get(self.i).ok_or_else(|| JsonError("数组未闭合".into()))?;
            match c {
                b',' => {
                    self.i += 1;
                    // 尾逗号容忍（S107）：模型经常输出 [1,] / {"a":1,}。
                    // 以前这里直接报「期望 ]」，整篇提取失败——用户看到的是
                    // 「点了提取没反应」，代价是一整次模型调用的钱。
                    self.skip_ws();
                    if self.b.get(self.i) == Some(&b']') {
                        self.i += 1;
                        return Ok(JsonValue::Arr(out));
                    }
                }
                b']' => {
                    self.i += 1;
                    return Ok(JsonValue::Arr(out));
                }
                _ => return self.err(format!("数组里期望 , 或 ]，得到 {}", c as char)),
            }
        }
    }

    fn parse_obj(&mut self) -> Result<JsonValue, JsonError> {
        self.enter()?;
        let r = self.parse_obj_inner();
        self.depth -= 1;
        r
    }

    fn parse_obj_inner(&mut self) -> Result<JsonValue, JsonError> {
        self.i += 1; // {
        let mut out = BTreeMap::new();
        self.skip_ws();
        if self.i < self.b.len() && self.b[self.i] == b'}' {
            self.i += 1;
            return Ok(JsonValue::Obj(out));
        }
        loop {
            self.skip_ws();
            if self.b.get(self.i) != Some(&b'"') {
                return self.err("对象的键必须是字符串".into());
            }
            let key = self.parse_string()?;
            self.skip_ws();
            if self.b.get(self.i) != Some(&b':') {
                return self.err("对象缺 :".into());
            }
            self.i += 1;
            let v = self.parse_value()?;
            out.insert(key, v);
            self.skip_ws();
            let c = *self.b.get(self.i).ok_or_else(|| JsonError("对象未闭合".into()))?;
            match c {
                // 尾逗号容忍（S107），同 parse_arr_inner 的理由
                b',' => {
                    self.i += 1;
                    self.skip_ws();
                    if self.b.get(self.i) == Some(&b'}') {
                        self.i += 1;
                        return Ok(JsonValue::Obj(out));
                    }
                }
                b'}' => {
                    self.i += 1;
                    return Ok(JsonValue::Obj(out));
                }
                _ => return self.err(format!("对象里期望 , 或 }}，得到 {}", c as char)),
            }
        }
    }
}

pub fn parse_json(s: &str) -> Result<JsonValue, JsonError> {
    let mut p = Parser { b: s.as_bytes(), i: 0, depth: 0 };
    let v = p.parse_value()?;
    p.skip_ws();
    if p.i != p.b.len() {
        return Err(JsonError(format!("尾部有多余内容（偏移 {}）", p.i)));
    }
    Ok(v)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn 深层嵌套被拒而不是栈溢出() {
        // 加深度上限前，这行会 SIGSEGV：栈溢出不是 panic，测试进程直接没，
        // 连失败原因都留不下。现在应当老老实实返回 Err。
        let deep = format!("{}1{}", "[".repeat(200_000), "]".repeat(200_000));
        let e = parse_json(&deep).unwrap_err();
        assert!(e.0.contains("嵌套超过"), "应当拒绝超深嵌套，实际: {}", e.0);
    }

    #[test]
    fn 上限内正常解析() {
        let s = format!("{}1{}", "[".repeat(40), "]".repeat(40));
        assert!(parse_json(&s).is_ok(), "40 层在 64 层上限内，应当能解析");
        let s = format!("{}1{}", "[".repeat(64), "]".repeat(64));
        assert!(parse_json(&s).is_ok(), "64 层正好在上限内，应当能解析");
        let s = format!("{}1{}", "[".repeat(65), "]".repeat(65));
        assert!(parse_json(&s).is_err(), "第 65 层要报错");
    }

    #[test]
    fn 深浅混合后能复用解析器的层数() {
        // enter/退出必须成对：解析完一个深的再解析浅的，不该残留层数
        let a = format!("{}1{}", "[".repeat(60), "]".repeat(60));
        assert!(parse_json(&a).is_ok());
        assert!(parse_json("[1,2,3]").is_ok());
    }

    #[test]
    fn 畸形输入一律报错不panic() {
        for bad in [
            "", "{", "[1,", "{\"a\"}", "{\"a\":}", "{a:1}", "tru",
            "\"未闭合", "\\",
        ] {
            assert!(parse_json(bad).is_err(), "{bad:?} 应当报错");
        }
        // 刻意**不**拒绝的三类（别当 bug 修）：
        //   [1,] / {"a":1,} —— 尾逗号。模型最爱犯的一处，以前整篇提取失败，
        //                用户只看到「点了没反应」，还白付一次模型调用（S107）；
        //   [01]      —— 前导零按 JSON 规范非法，但 LLM 输出里偶尔出现，
        //                严格拒绝会把能救回来的数据判成坏数据；
        //   字符串里的裸换行/控制字符 —— LLM 拼 JSON 时常不转义，放行比报错有用。
        // 这两条属于「相信 AI，原谅 AI 的错误」，与 core-design 结论 10 同门。
        assert!(parse_json("[01]").is_ok());
        assert!(parse_json("\"a\nb\"").is_ok());
        assert!(parse_json("[1,]").is_ok(), "尾逗号要救回来");
        assert!(parse_json("{\"a\":1,}").is_ok(), "对象尾逗号同样要救回来");
        assert!(parse_json("[1,,2]").is_err(), "逗号重复仍然算坏数据");
    }

    #[test]
    fn unicode转义与代理对() {
        let v = parse_json(r#"{"a":"中","b":"😀"}"#).unwrap();
        assert_eq!(v.get("a").unwrap().as_str(), Some("中"));
        assert_eq!(v.get("b").unwrap().as_str(), Some("😀")); // 代理对拼回一个码位
        // 孤立高位代理 / 非十六进制：都要报错，不能悄悄接受
        assert!(parse_json(r#""\ud83d""#).is_err());
        assert!(parse_json(r#""\u+123""#).is_err());
        assert!(parse_json(r#""\u12""#).is_err());
    }

    #[test]
    fn 尾部多余内容要报错() {
        assert!(parse_json("{} x").is_err());
        assert!(parse_json("{}").is_ok());
    }
}
