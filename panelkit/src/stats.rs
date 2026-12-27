//! What changes a cat's statistics outside battle (what the game adds to those of the save): class, passives, disorders,
//! items and body parts. Battle triggers do not count.
//!
//! Output: id -> [str, dex, con, int, spd, cha, lck] or, with extras, {"v": […], "td": n, "min": n, "aux": […]}:
//! td = added to all for every disorder, min = none goes below it, aux = multiplied by the item's counter.
//! Upgraded passives are `id@2`.

use crate::text::{int, Gon};
use serde_json::{json, Map, Value};
use std::collections::HashMap;

const ORDER: [&str; 7] = ["str", "dex", "con", "int", "spd", "cha", "lck"];
type Row = [i64; 7];

pub fn row(g: Option<&Gon>) -> Row {
    let mut v = [0; 7];
    for (k, x) in g.map_or(&[][..], Gon::pairs) {
        let idx = ORDER.iter().position(|o| o == k).or_else(|| (k == "speed").then_some(4));
        if let (Some(i), Some(s)) = (idx, x.str()) { v[i] += int(s) }
    }
    v
}

#[derive(Clone, Copy)]
struct Effect { v: Row, td: i64, min: i64 }

fn effect(g: &Gon, item: bool) -> Effect {
    let mut e = Effect { v: row(if item { Some(g) } else { g.get("stats") }), td: 0, min: 0 };
    for (k, v) in g.get("passives").map_or(&[][..], Gon::pairs) {
        match (k.as_str(), v.str()) {
            ("AllStatsUpPerDisorder", Some(s)) => e.td += int(s),
            ("StatMinimum", Some(s)) => e.min = e.min.max(int(s)),
            _ => {}
        }
    }
    e
}

fn add(a: Row, b: Row) -> Row { core::array::from_fn(|i| a[i] + b[i]) }

fn keep(out: &mut Map<String, Value>, k: String, e: Effect) {
    if e.v == [0; 7] && e.td == 0 && e.min == 0 { return }
    if e.td == 0 && e.min == 0 { out.insert(k, json!(e.v)); return }
    let mut m = Map::new();
    m.insert("v".into(), json!(e.v));
    if e.td != 0 { m.insert("td".into(), json!(e.td)); }
    if e.min != 0 { m.insert("min".into(), json!(e.min)); }
    out.insert(k, Value::Object(m));
}

/// Each argument: the files of that folder, parsed. `mutations` with the name of each file.
pub fn stat_mods(classes: &[Gon], passives: &[Gon], items: &[Gon], mutations: &[(String, Gon)]) -> (Map<String, Value>, Vec<String>) {
    let (mut out, mut disorders) = (Map::new(), Vec::new());
    for (k, v) in classes.iter().flat_map(Gon::pairs).filter(|p| p.1.is_obj()) {
        keep(&mut out, k.clone(), Effect { v: row(v.get("stat_mods")), td: 0, min: 0 });
    }
    let mut known: HashMap<String, Effect> = HashMap::new();
    for (k, v) in passives.iter().flat_map(Gon::pairs).filter(|p| p.1.is_obj()) {
        if v.get("class").and_then(Gon::str) == Some("Disorder") { disorders.push(k.clone()) }
        let top = effect(v, false);
        for (level, suffix) in [("1", ""), ("2", "@2")] {
            let e = match v.get(level).filter(|g| g.is_obj()) {
                Some(g) => { let e = effect(g, false); Effect { v: add(e.v, top.v), td: e.td + top.td, min: e.min.max(top.min) } }
                None if level == "2" => continue,
                None => top,
            };
            known.insert(format!("{k}{suffix}"), e);
            keep(&mut out, format!("{k}{suffix}"), e);
        }
    }
    for (k, v) in items.iter().flat_map(Gon::pairs).filter(|p| p.1.is_obj()) {
        if out.contains_key(k) { continue }
        let mut e = effect(v, true);
        for (pk, pv) in v.get("passives").map_or(&[][..], Gon::pairs) {
            let (Some(base), Some(n)) = (known.get(pk), pv.str()) else { continue };
            let p = if int(n) >= 2 { known.get(&format!("{pk}@2")).unwrap_or(base) } else { base };
            e = Effect { v: add(e.v, p.v), td: e.td + p.td, min: e.min.max(p.min) };
        }
        keep(&mut out, k.clone(), e);
        let by = ORDER.map(|s| (v.get(s).and_then(Gon::str) == Some("aux")) as i64);
        if by != [0; 7] {
            let mut m = match out.get(k) { Some(Value::Object(m)) => m.clone(), x => Map::from_iter([("v".to_string(), x.cloned().unwrap_or_else(|| json!(vec![0; 7])))]) };
            m.insert("aux".into(), json!(by));
            out.insert(k.clone(), Value::Object(m));
        }
    }
    for (kind, g) in mutations {
        for (k, v) in g.pairs().iter().flat_map(|s| s.1.pairs()).filter(|p| p.1.is_obj()) {
            let digits = k.trim_start_matches('-');
            if !digits.is_empty() && digits.bytes().all(|b| b.is_ascii_digit()) {
                keep(&mut out, format!("{kind}:{k}"), Effect { v: row(Some(v)), td: 0, min: 0 });
            }
        }
    }
    disorders.sort();
    disorders.dedup();
    (out, disorders)
}
