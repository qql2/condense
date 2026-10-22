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

struct Parser<'a> {
    b: &'a [u8],
    i: usize,
}

impl<'a> Parser<'a> {
    fn err<T>(&self, msg: String) -> Result<T, JsonError> {
        Result::Err(JsonError(format!("{} (字节偏移 {})", msg, self.i)))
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
                b',' => self.i += 1,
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
    let mut p = Parser { b: s.as_bytes(), i: 0 };
    let v = p.parse_value()?;
    p.skip_ws();
    if p.i != p.b.len() {
        return Err(JsonError(format!("尾部有多余内容（偏移 {}）", p.i)));
    }
    Ok(v)
}
