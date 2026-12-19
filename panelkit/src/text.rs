//! The game's text files: GON (`key value`, `key { … }`, `key [ … ]`) and the translations in combined.csv.

use serde_json::{Map, Value};
use std::collections::HashMap;

#[derive(Clone, Debug, PartialEq)]
pub enum Gon {
    S(String),
    L(Vec<Gon>),
    /// keys may repeat
    O(Vec<(String, Gon)>),
}

impl Gon {
    pub fn parse(text: &str) -> Gon {
        let toks = tokens(text);
        let mut p = 0;
        Gon::O(object(&toks, &mut p, ""))
    }

    /// First value of a key.
    pub fn get(&self, k: &str) -> Option<&Gon> { self.pairs().iter().find(|p| p.0 == k).map(|p| &p.1) }
    pub fn pairs(&self) -> &[(String, Gon)] { if let Gon::O(o) = self { o } else { &[] } }
    pub fn list(&self) -> &[Gon] { if let Gon::L(l) = self { l } else { &[] } }
    pub fn str(&self) -> Option<&str> { if let Gon::S(s) = self { Some(s) } else { None } }
    pub fn is_obj(&self) -> bool { matches!(self, Gon::O(_)) }

    /// As the game reads most files: of a repeated key, the last one counts.
    pub fn unique(self) -> Gon {
        match self {
            Gon::O(o) => {
                let mut out: Vec<(String, Gon)> = Vec::with_capacity(o.len());
                let mut at: HashMap<String, usize> = HashMap::new();
                for (k, v) in o {
                    let v = v.unique();
                    if let Some(&i) = at.get(&k) { out[i].1 = v } else { at.insert(k.clone(), out.len()); out.push((k, v)) }
                }
                Gon::O(out)
            }
            Gon::L(l) => Gon::L(l.into_iter().map(Gon::unique).collect()),
            s => s,
        }
    }

    /// `over` on top of this one, block by block.
    pub fn merged(&self, over: &Gon) -> Gon {
        let mut out = self.pairs().to_vec();
        for (k, v) in over.pairs() {
            match out.iter_mut().find(|p| p.0 == *k) {
                Some(p) => p.1 = if p.1.is_obj() && v.is_obj() { p.1.merged(v) } else { v.clone() },
                None => out.push((k.clone(), v.clone())),
            }
        }
        Gon::O(out)
    }

    pub fn json(&self) -> Value {
        match self {
            Gon::S(s) => Value::String(s.clone()),
            Gon::L(l) => Value::Array(l.iter().map(Gon::json).collect()),
            Gon::O(o) => Value::Object(o.iter().map(|(k, v)| (k.clone(), v.json())).collect::<Map<_, _>>()),
        }
    }
}

fn tokens(t: &str) -> Vec<&str> {
    let b = t.as_bytes();
    let (mut out, mut i) = (Vec::new(), 0);
    while i < b.len() {
        match b[i] {
            c if c.is_ascii_whitespace() => i += 1,
            b'/' if b.get(i + 1) == Some(&b'/') => while i < b.len() && b[i] != b'\n' { i += 1 },
            b'/' if b.get(i + 1) == Some(&b'*') => i = t[i + 2..].find("*/").map_or(b.len(), |n| i + n + 4),
            b'{' | b'}' | b'[' | b']' => { out.push(&t[i..i + 1]); i += 1 }
            b'"' => {
                let s = i;
                i += 1;
                while i < b.len() && b[i] != b'"' { i += if b[i] == b'\\' { 2 } else { 1 } }
                i = (i + 1).min(b.len());
                out.push(&t[s..i]);
            }
            _ => {
                let s = i;
                while i < b.len() && !b[i].is_ascii_whitespace() && !b"{}[]\"".contains(&b[i])
                    && !(b[i] == b'/' && matches!(b.get(i + 1), Some(b'/' | b'*'))) { i += 1 }
                out.push(&t[s..i]);
            }
        }
    }
    out
}

fn word(t: &str) -> String {
    t.strip_prefix('"').map_or(t, |u| u.strip_suffix('"').unwrap_or(u)).to_string()
}

fn value(t: &[&str], p: &mut usize) -> Gon {
    let k = t[*p];
    *p += 1;
    match k {
        "{" => { let o = object(t, p, "}"); *p += 1; Gon::O(o) }
        "[" => {
            let mut a = Vec::new();
            while *p < t.len() && t[*p] != "]" { a.push(value(t, p)) }
            *p += 1;
            Gon::L(a)
        }
        _ => Gon::S(word(k)),
    }
}

fn object(t: &[&str], p: &mut usize, end: &str) -> Vec<(String, Gon)> {
    let mut o = Vec::new();
    while *p < t.len() && t[*p] != end {
        let k = word(t[*p]);
        *p += 1;
        if *p >= t.len() { break }
        o.push((k, value(t, p)));
    }
    o
}

/// key -> text in column `col`, or in English where that one is empty
pub fn translations(csv: &str, col: &str, into: &mut HashMap<String, String>) {
    let rows = rows(csv);
    let Some(head) = rows.first() else { return };
    let at = |n: &str| head.iter().position(|h| h.trim_start_matches('\u{feff}') == n);
    let (Some(k), c, en) = (at("KEY"), at(col), at("en")) else { return };
    for r in &rows[1..] {
        let get = |i: Option<usize>| i.and_then(|i| r.get(i)).filter(|s| !s.is_empty());
        if let Some(key) = get(Some(k)) {
            let s = get(c).or_else(|| get(en)).map_or("", |s| s);
            into.insert(key.clone(), s.replace("&nbsp;", " ").trim().to_string());
        }
    }
}

fn rows(t: &str) -> Vec<Vec<String>> {
    let (mut out, mut row, mut f, mut q) = (Vec::new(), Vec::new(), String::new(), false);
    let mut it = t.chars().peekable();
    while let Some(c) = it.next() {
        match c {
            '"' if q => if it.peek() == Some(&'"') { it.next(); f.push('"') } else { q = false },
            _ if q => f.push(c),
            '"' if f.is_empty() => q = true,
            ',' => row.push(std::mem::take(&mut f)),
            '\r' | '\n' => {
                if c == '\r' && it.peek() == Some(&'\n') { it.next(); }
                if !(row.is_empty() && f.is_empty()) { row.push(std::mem::take(&mut f)); out.push(std::mem::take(&mut row)) }
            }
            _ => f.push(c),
        }
    }
    if !(row.is_empty() && f.is_empty()) { row.push(f); out.push(row) }
    out
}

/// Without `[tags]`; with `any` false only those that look like `[b]`, `[/b]` or `[c:red]`.
pub fn untag(t: &str, any: bool) -> String {
    let (mut out, mut rest) = (String::new(), t);
    while let Some(i) = rest.find('[') {
        out.push_str(&rest[..i]);
        let Some(e) = rest[i..].find(']') else { rest = &rest[i..]; break };
        let body = &rest[i + 1..i + e];
        let name = body.strip_prefix('/').unwrap_or(body);
        let name = name.split(':').next().unwrap_or("");
        if any || (!name.is_empty() && name.bytes().all(|b| b.is_ascii_lowercase())) {
            rest = &rest[i + e + 1..];
        } else {
            out.push('[');
            rest = &rest[i + 1..];
        }
    }
    out.push_str(rest);
    out
}

pub fn int(s: &str) -> i64 { s.parse::<f64>().map_or(0, |v| v as i64) }
