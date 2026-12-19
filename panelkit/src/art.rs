//! Vector art for the panel: the player's cats, their 2D animations and the game's interface pieces.
//!
//! The game draws cats and menus in greys and tints them with a row of textures/palette.png, so this keeps the greys as
//! palette columns and lets the page do the same. Files, under arte/:
//!
//!   ui.js             PIEZA: interface pieces (SVG paths whose greys are classes g0…g15)
//!   ani.js            PALETA (palette rows), CABEZA (where ears, eyes and mouth go on every head) and ANI (the 2D
//!                     cat animations: for every frame, which part goes where)
//!   <part>-<n>.js     the cat parts, PER_FILE per file; the page only loads the ones its cats are made of

use crate::swf::{apply, mul, Frame, Kind, Matrix, Part, Rgba, Seg, Swf, ONE};
use serde_json::{json, Map, Value};
use std::collections::{BTreeMap, HashMap};
use std::fmt::Write;

pub const PER_FILE: usize = 12;
/// part, symbol
pub const PARTS: [(&str, &str); 19] = [
    ("cuerpo", "CatBody"), ("cabeza", "CatHead"), ("cola", "CatTail"), ("pata", "CatLeg"), ("oreja", "CatEar"), ("ojo", "CatEye"),
    ("ojod", "CatEye_Right"), ("cerrado", "CatEyeClosed"), ("cerradod", "CatEyeClosed_Right"), ("ceja", "CatEyebrow"), ("boca", "CatMouth"),
    ("sonrisa", "CatMouthSmile"), ("abierta", "CatMouthOpen"), ("gorro", "HeadItemF"), ("gorrob", "HeadItemB"), ("gafas", "FaceItemF"),
    ("gafasb", "FaceItemB"), ("collar", "NeckItemF"), ("collarb", "NeckItemB"),
];
const ANIMATIONS: &str = "neutral standingIdle sittingIdle layingIdle sleepingIdle oldIdle proudIdle angryIdle scaredIdle \
    scaredSittingIdle scaredLayingIdle standingToSitting sittingToStanding standingToLaying layingToStanding \
    sittingToLaying layingToSitting walk run walkTimid walkProud walkOld swat hit cleanSelf stretch scratching \
    hairballCough licking eating playfulRoll buttWiggle showButt hissing in_box_center in_box_side jumpFull die dead";
/// instances the game hides unless the cat is hurt, has its claws out or is old (those two come out on their own)
const HIDDEN: &[&str] = &["scars", "aux", "greyhair", "wrinkles"];

type Runs = Vec<Vec<Vec<(f64, f64)>>>;

/// A frame, flattened.
enum Op {
    Fill(Rgba, Runs),
    Line(f64, Rgba, Runs),
    Clip(Runs),
    EndClip,
    /// where the fur texture goes
    Fur(Matrix),
}

fn moved(m: &Matrix, runs: &[Vec<Seg>]) -> Runs {
    runs.iter().map(|r| r.iter().map(|s| s.points().iter().map(|p| apply(m, (p.0 as f64 / 20.0, p.1 as f64 / 20.0))).collect()).collect()).collect()
}

fn ops(w: &Swf, id: u16, f: usize, m: &Matrix, hidden: &[&str], fur: bool, depth: u32, out: &mut Vec<Op>) {
    if w.kind(id) == Some(Kind::Shape) {
        let k = (m[0] * m[3] - m[1] * m[2]).abs().sqrt();
        let k = if k == 0.0 { 1.0 } else { k };
        for p in w.shape(id).iter() {
            match p {
                Part::Fill(c, r) => if let Some(c) = c.flat() { out.push(Op::Fill(c, moved(m, r))) },
                Part::Line(l, r) => out.push(Op::Line((l.width * k).max(0.5), l.paint.flat().unwrap_or([0, 0, 0, 255]), moved(m, r))),
            }
        }
        return;
    }
    let fr = w.frames(id);
    if fr.is_empty() || depth > 8 { return }
    let mut clips: Vec<u16> = Vec::new();
    for (at, v) in &fr[f.min(fr.len()) - 1] {
        while clips.last().is_some_and(|c| at > c) { clips.pop(); out.push(Op::EndClip) }
        let name = v.name.as_deref().unwrap_or("");
        let Some(child) = v.id.filter(|_| !hidden.contains(&name)) else { continue };
        let n = mul(m, &v.m.unwrap_or(ONE));
        if fur && name == "tex" { out.push(Op::Fur(n)); continue }
        if let Some(until) = v.clip {
            let mut o = Vec::new();
            ops(w, child, 1, &n, hidden, fur, depth + 1, &mut o);
            out.push(Op::Clip(o.into_iter().flat_map(|o| if let Op::Fill(_, r) = o { r } else { vec![] }).collect()));
            clips.push(until);
        } else {
            ops(w, child, 1, &n, hidden, fur, depth + 1, out);
        }
    }
    out.extend(clips.iter().map(|_| Op::EndClip));
}

fn flat(w: &Swf, id: u16, f: usize, hidden: &[&str], fur: bool) -> Vec<Op> {
    let mut o = Vec::new();
    ops(w, id, f, &ONE, hidden, fur, 0, &mut o);
    o
}

/// Relative SVG path in tenths of a pixel: short, and Path2D reads it as it is.
fn path(runs: &Runs, close: bool) -> String {
    let r = |v: f64| (v * 10.0).round_ties_even() as i64;
    let mut o = String::new();
    for run in runs {
        let (mut x, mut y) = (r(run[0][0].0), r(run[0][0].1));
        let _ = write!(o, "M{x} {y}");
        let mut last = ' ';
        for s in run {
            let n: Vec<i64> = s[1..].iter().flat_map(|q| [r(q.0) - x, r(q.1) - y]).collect();
            x += n[n.len() - 2];
            y += n[n.len() - 1];
            if n.iter().all(|v| *v == 0) { continue }
            let c = if s.len() == 2 { 'l' } else { 'q' };
            if c != last { o.push(c) } else if n[0] >= 0 { o.push(' ') }
            for (i, v) in n.iter().enumerate() { let _ = write!(o, "{}{v}", if i > 0 && *v >= 0 { " " } else { "" }); }
            last = c;
        }
        if close && run[0][0] == *run[run.len() - 1].last().unwrap() { o.push('z') }
    }
    o
}

/// Palette column of a grey.
fn grey(c: Rgba) -> Option<u8> {
    (c[0] == c[1] && c[1] == c[2]).then(|| (c[0] as f64 / 17.0).round_ties_even() as u8)
}

fn color(c: Rgba) -> Value {
    if let (Some(g), 255) = (grey(c), c[3]) { return json!(g) }
    let mut s = format!("#{:02x}{:02x}{:02x}", c[0], c[1], c[2]);
    if c[3] != 255 { let _ = write!(s, "{:02x}", c[3]); }
    json!(s)
}

fn int(v: f64) -> Value { json!(v.round_ties_even() as i64) }
fn thousandths(v: f64) -> Value { json!(format!("{v:.3}").parse::<f64>().unwrap()) }

fn compact(ops: Vec<Op>, bounds: bool) -> Value {
    let mut out = Vec::new();
    let mut b: Option<[f64; 4]> = None;
    for o in &ops {
        let (g, runs) = match o { Op::Fill(_, r) | Op::Clip(r) => (0.0, r), Op::Line(w, _, r) => (w * 5.0, r), _ => continue };
        for (x, y) in runs.iter().flatten().flatten() {
            let (x, y) = (x * 10.0, y * 10.0);
            let q = b.get_or_insert([x, y, x, y]);
            *q = [q[0].min(x - g), q[1].min(y - g), q[2].max(x + g), q[3].max(y + g)];
        }
    }
    // first of all, what it takes up: x, y, width, height
    if let (true, Some(b)) = (bounds, b) {
        let (x, y) = (b[0].floor(), b[1].floor());
        out.push(json!([x as i64, y as i64, (b[2].ceil() - x) as i64, (b[3].ceil() - y) as i64]));
    }
    for o in &ops {
        match o {
            Op::Fill(c, r) => { let t = path(r, true); if t.len() > 8 { out.push(json!([color(*c), t])) } }
            Op::Line(w, c, r) => out.push(json!([color(*c), path(r, false), int(w * 10.0)])),
            Op::Clip(r) => out.push(json!(["c", path(r, true)])),
            Op::EndClip => out.push(json!(["z"])),
            Op::Fur(m) => out.push(json!(["t", thousandths(m[0]), thousandths(m[1]), thousandths(m[2]), thousandths(m[3]), int(m[4] * 10.0), int(m[5] * 10.0)])),
        }
    }
    Value::Array(out)
}

/// Drawings 1… of a cat part, as files (name, content). Equal drawings are kept once per file.
fn part_files(part: &str, frames: impl Iterator<Item = (usize, Value)>) -> Vec<(String, String)> {
    let mut files: BTreeMap<usize, (Map<String, Value>, Vec<String>, HashMap<String, usize>)> = BTreeMap::new();
    for (n, v) in frames {
        let t = v.to_string();
        if t == "[]" { continue }
        let (index, list, seen) = files.entry((n - 1) / PER_FILE).or_default();
        let at = *seen.entry(t.clone()).or_insert_with(|| { list.push(t); list.len() - 1 });
        index.insert(n.to_string(), json!(at));
    }
    files.into_iter().map(|(k, (index, list, _))| {
        (format!("{part}-{k}.js"), format!("TROZO(\"{part}\",{},[{}])\n", Value::Object(index), list.join(",")))
    }).collect()
}

pub fn cat_part(w: &Swf, part: &str, symbol: &str) -> Result<Vec<(String, String)>, String> {
    let Some(&id) = w.names.get(symbol) else { return Ok(vec![]) };
    let fr = w.frames(id);
    let mut out = part_files(part, (1..=fr.len()).map(|i| (i, compact(flat(w, id, i, HIDDEN, true), true))));
    let named = |fr: &Frame, n: &str| fr.iter().find(|(_, v)| v.name.as_deref() == Some(n)).and_then(|(_, v)| v.id);
    let Some(tex) = fr.first().and_then(|f| named(f, "tex")) else { return Ok(out) };
    let fur = w.frames(tex);
    out.extend(part_files(&format!("pelo-{part}"), (1..=fur.len()).map(|i| (i, compact(flat(w, tex, i, HIDDEN, false), false)))));
    if part == "cabeza" {      // old cats: grey hair and wrinkles, ten of each, drawn over the head's fur
        for (name, layer) in [("canas", "greyhair"), ("arrugas", "wrinkles")] {
            let id = fur.iter().find_map(|f| named(f, layer)).ok_or_else(|| format!("{layer} not found: this game version is not supported"))?;
            out.extend(part_files(name, (1..=10).map(|i| (i, compact(flat(w, id, i, HIDDEN, false), false)))));
        }
    }
    Ok(out)
}

/// Where things go on every head: ear x2, eye x2, mouth, hat, neck, glasses, as x, y (tenths of a pixel).
fn places(w: &Swf) -> Result<Value, String> {
    let frames = w.frames(w.id("CatHeadPlacements")?);
    Ok(Value::Array(frames.iter().map(|f| {
        let mut row = Vec::new();
        for s in ["lear", "rear", "leye", "reye", "mouth", "ahead", "aneck", "aface"] {
            let m = f.iter().find(|(_, v)| v.name.as_deref() == Some(s)).and_then(|(_, v)| v.m);
            let paired = ["lear", "rear", "leye", "reye"].contains(&s);
            match m.filter(|m| !paired || (m[0] < 0.0) == s.starts_with('r')) {
                Some(m) => row.extend([int(m[4] * 10.0), int(m[5] * 10.0)]),
                None => row.extend([Value::Null, Value::Null]),
            }
        }
        Value::Array(row)
    }).collect()))
}

fn animations(a: &Swf) -> Result<Map<String, Value>, String> {
    let cat = a.id("FlatCat")?;
    let frames = a.frames(cat);
    let labels: HashMap<String, usize> = a.labels(cat).into_iter().map(|(f, n)| (n, f)).collect();
    let mut res = Map::new();
    for name in ANIMATIONS.split_whitespace() {
        let Some(pl) = labels.get(name).and_then(|f| frames.get(f - 1)) else { continue };
        let inner = (pl.len() == 1).then(|| pl[0].1.id).flatten().map(|id| a.frames(id)).filter(|f| f.len() > 1);
        let base = if inner.is_some() { pl[0].1.m.unwrap_or(ONE) } else { ONE };
        let one = [pl.clone()];
        let fr: &[Frame] = inner.as_ref().map_or(&one, |f| f);
        let rows = fr.iter().step_by(2).map(|f| {        // 30 -> 15 drawings per second
            let mut row = Vec::new();
            for (_, v) in f {
                let n = v.name.as_deref().unwrap_or("");
                let k = match ["tail", "body", "leg1", "leg2", "arm1", "arm2"].iter().position(|p| *p == n) {
                    Some(k) => k,
                    // 6 side, 7 side with eyes shut, 8 facing you, 9 facing you with eyes shut
                    None if n.starts_with("head") => 6 + n.contains("closed") as usize + 2 * n.contains("center") as usize,
                    None => continue,
                };
                let m = mul(&base, &v.m.unwrap_or(ONE));
                row.push(json!(k));
                row.extend(m[..4].iter().map(|x| int(x * 100.0)));
                row.extend(m[4..].iter().map(|x| int(x * 10.0)));
            }
            Value::Array(row)
        }).collect();
        res.insert(name.into(), Value::Array(rows));
    }
    Ok(res)
}

/// `palette`: rows of 16 colours, as RGB
pub fn ani_js(parts: &Swf, anis: &Swf, palette: &[Vec<[u8; 3]>]) -> Result<String, String> {
    let pal: Vec<String> = palette.iter().map(|r| r.iter().take(16).map(|c| format!("{:02x}{:02x}{:02x}", c[0], c[1], c[2])).collect()).collect();
    Ok(format!("const PALETA={};\nconst CABEZA={};\nconst ANI={};\nconst TROZO_N={PER_FILE};\n", json!(pal), places(parts)?, Value::Object(animations(anis)?)))
}

pub fn ui_js(u: &Swf) -> Result<String, String> {
    let mut p = Map::new();
    let mut piece = |name: String, id: u16, f: usize, hidden: &[&str]| {
        let (mut s, mut b): (String, Option<[f64; 4]>) = (String::new(), None);
        for o in flat(u, id, f, hidden, false) {
            let (c, runs, w) = match &o { Op::Fill(c, r) => (*c, r, None), Op::Line(w, c, r) => (*c, r, Some(*w)), _ => continue };
            for &(x, y) in runs.iter().flatten().flatten() {
                let q = b.get_or_insert([x, y, x, y]);
                *q = [q[0].min(x), q[1].min(y), q[2].max(x), q[3].max(y)];
            }
            let alpha = if c[3] < 255 { format!(" opacity=\"{:.2}\"", c[3] as f64 / 255.0) } else { String::new() };
            let hex = format!("{:02x}{:02x}{:02x}", c[0], c[1], c[2]);
            let t = path(runs, w.is_none());
            let _ = match (w, grey(c)) {
                (None, Some(g)) => write!(s, "<path class=g{g}{alpha} d=\"{t}\"/>"),
                (None, None) => write!(s, "<path fill=#{hex}{alpha} d=\"{t}\"/>"),
                (Some(w), Some(g)) => write!(s, "<path class=s{g}{alpha} stroke-width={} d=\"{t}\"/>", (w * 10.0).round_ties_even()),
                (Some(w), None) => write!(s, "<path fill=none stroke=#{hex}{alpha} stroke-width={} d=\"{t}\"/>", (w * 10.0).round_ties_even()),
            };
        }
        if let Some(b) = b { p.insert(name, json!([int(b[0] * 10.0), int(b[1] * 10.0), int((b[2] - b[0]) * 10.0), int((b[3] - b[1]) * 10.0), s])); }
    };
    let first = |id: u16| u.frames(id).first().and_then(|f| f.first()).and_then(|x| x.1.id).ok_or_else(|| format!("sprite {id} is empty"));
    let menu = u.id("CombatMenu")?;
    let (spell, end, walk, bg) = (u.child(menu, "bSpell0", 1)?, u.child(menu, "bEnd", 1)?, u.child(menu, "bMove", 1)?, u.child(menu, "bg", 1)?);
    let frame = u.child(spell, "shell", 1)?;
    for (f, n) in u.labels(u.child(frame, "type", 1)?) { piece(format!("tipo-{n}"), u.child(frame, "type", 1)?, f, HIDDEN) }
    for (f, n) in u.labels(u.child(frame, "element0", 1)?) { piece(format!("elem-{}", n.to_lowercase()), u.child(frame, "element0", 1)?, f, HIDDEN) }
    for (f, n) in u.labels(bg) { piece(format!("fondo-{n}"), bg, f, HIDDEN) }
    let arrow = first(end)?;
    piece("fin".into(), arrow, 1, &["manaregen", "hpregen"]);
    piece("placa".into(), first(u.child(arrow, "manaregen", 1)?)?, 1, HIDDEN);
    piece("mover".into(), u.child(walk, "shell", 1)?, 1, &["damage_icon", "damage", "element0", "element1", "element2", "mana"]);
    let bx = u.child(u.id("StatusMenu")?, "portrait_box", 1)?;
    let icon = u.child(bx, "class_icon", 1)?;
    for (f, n) in u.labels(icon) { piece(format!("collar-{n}"), icon, f, HIDDEN) }
    piece("gatera".into(), u.child(bx, "bg", 1)?, 1, HIDDEN);
    piece("escudo".into(), u.child(bx, "shieldicn", 1)?, 1, HIDDEN);
    piece("escudo-sagrado".into(), u.child(bx, "holyshieldicn", 1)?, 1, HIDDEN);
    piece("vida".into(), u.id("HealthIcon")?, 1, HIDDEN);
    piece("mana".into(), u.id("ManaIcon")?, 1, HIDDEN);
    let spiral = u.frames(frame).get(1).and_then(|f| f.iter().find(|(_, v)| v.name.is_none() && v.id.is_some_and(|i| u.kind(i) == Some(Kind::Sprite))).and_then(|x| x.1.id));
    piece("espiral".into(), spiral.ok_or("spiral not found: this game version is not supported")?, 1, HIDDEN);
    for (n, s) in [("aliado", "TurnOrderPortraitAlly"), ("enemigo", "TurnOrderPortraitEnemy"), ("jefe", "TurnOrderPortraitBoss")] {
        for f in 1..=3 { piece(format!("turno-{n}-{f}"), u.id(s)?, f, &["portrait", "indicator"]) }
    }
    piece("indicador".into(), u.child(u.id("TurnOrderPortraitAlly")?, "indicator", 1)?, 1, HIDDEN);
    piece("ronda".into(), u.id("TurnOrderRoundEnd")?, 1, HIDDEN);
    for n in ["Fighter", "circle", "square", "triangle", "star2", "sword", "shield2", "heart", "elite", "champion"] {
        piece(format!("icono-{n}"), u.id(&format!("FontIcon_{n}"))?, 1, HIDDEN);
    }
    piece("estandarte".into(), u.id("CombatMessage_Begin")?, 40, HIDDEN);
    piece("raton".into(), u.id("MewCursor")?, 1, HIDDEN);
    piece("diana".into(), u.id("TargetCursor")?, 1, HIDDEN);
    Ok(format!("const PIEZA={};\n", Value::Object(p)))
}
