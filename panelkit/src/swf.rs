//! SWF: as much as it takes to read the game's drawings (names, frames, shapes, bitmaps and glyphs).

use std::collections::{BTreeMap, HashMap};
use std::sync::{Arc, Mutex};

/// a, b, c, d, tx, ty: x' = a x + c y + tx, y' = b x + d y + ty (pixels)
pub type Matrix = [f64; 6];
pub const ONE: Matrix = [1.0, 0.0, 0.0, 1.0, 0.0, 0.0];
pub type Rgba = [u8; 4];

/// `n` first, then `m`
pub fn mul(m: &Matrix, n: &Matrix) -> Matrix {
    [
        m[0] * n[0] + m[2] * n[1],
        m[1] * n[0] + m[3] * n[1],
        m[0] * n[2] + m[2] * n[3],
        m[1] * n[2] + m[3] * n[3],
        m[0] * n[4] + m[2] * n[5] + m[4],
        m[1] * n[4] + m[3] * n[5] + m[5],
    ]
}

pub fn apply(m: &Matrix, p: (f64, f64)) -> (f64, f64) {
    (m[0] * p.0 + m[2] * p.1 + m[4], m[1] * p.0 + m[3] * p.1 + m[5])
}

/// Line (2 points) or quadratic curve (start, control, end), in twips.
#[derive(Clone, Copy, PartialEq)]
pub struct Seg {
    pub p: [(i32, i32); 3],
    pub curve: bool,
}

impl Seg {
    pub fn start(&self) -> (i32, i32) { self.p[0] }
    pub fn end(&self) -> (i32, i32) { self.p[if self.curve { 2 } else { 1 }] }
    pub fn points(&self) -> &[(i32, i32)] { &self.p[..if self.curve { 3 } else { 2 }] }
    fn reversed(&self) -> Seg {
        if self.curve { Seg { p: [self.p[2], self.p[1], self.p[0]], curve: true } } else { Seg { p: [self.p[1], self.p[0], (0, 0)], curve: false } }
    }
}

#[derive(Clone)]
pub struct Gradient {
    pub m: Matrix,
    pub radial: bool,
    pub focal: f32,
    pub spread: u8,
    pub stops: Vec<(u8, Rgba)>,
}

#[derive(Clone)]
pub enum Paint {
    Solid(Rgba),
    Gradient(Gradient),
    Bitmap { id: u16, m: Matrix, repeat: bool, smooth: bool },
}

impl Paint {
    /// One colour that stands for it: the middle one of a gradient; none for a bitmap.
    pub fn flat(&self) -> Option<Rgba> {
        match self {
            Paint::Solid(c) => Some(*c),
            Paint::Gradient(g) => Some(g.stops[g.stops.len() / 2].1),
            Paint::Bitmap { .. } => None,
        }
    }
}

#[derive(Clone)]
pub struct Line {
    pub width: f64,
    pub paint: Paint,
    /// 0 round, 1 none, 2 square
    pub cap: u8,
    /// 0 round, 1 bevel, 2 miter
    pub join: u8,
    pub miter: f32,
}

pub enum Part {
    Fill(Paint, Vec<Vec<Seg>>),
    Line(Line, Vec<Vec<Seg>>),
}

/// Multiply and add (of 256) for r, g, b, a.
#[derive(Clone, Copy, PartialEq)]
pub struct Cx {
    pub mul: [i32; 4],
    pub add: [i32; 4],
}

impl Cx {
    pub const NONE: Cx = Cx { mul: [256; 4], add: [0; 4] };
    pub fn color(&self, c: Rgba) -> Rgba {
        core::array::from_fn(|i| (c[i] as i32 * self.mul[i] / 256 + self.add[i]).clamp(0, 255) as u8)
    }
    pub fn then(&self, outer: &Cx) -> Cx {
        Cx {
            mul: core::array::from_fn(|i| self.mul[i] * outer.mul[i] / 256),
            add: core::array::from_fn(|i| self.add[i] * outer.mul[i] / 256 + outer.add[i]),
        }
    }
}

#[derive(Clone, Default)]
pub struct Placed {
    pub id: Option<u16>,
    pub m: Option<Matrix>,
    pub cx: Option<Cx>,
    pub name: Option<String>,
    pub clip: Option<u16>,
    pub blend: u8,
    /// frame where this character was placed (1…), to know how far its own animation is
    pub since: usize,
}

pub type Frame = Vec<(u16, Placed)>;

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Kind { Shape, Sprite, Text, Bitmap, Font }

pub struct Swf {
    d: Vec<u8>,
    pub kind: HashMap<u16, (Kind, u16, usize, usize)>,
    pub names: BTreeMap<String, u16>,
    /// names in file order
    pub order: Vec<(String, u16)>,
    frames: Mutex<HashMap<u16, Arc<Vec<Frame>>>>,
    shapes: Mutex<HashMap<u16, Arc<Vec<Part>>>>,
}

struct Bits<'a> { d: &'a [u8], p: usize }

impl Bits<'_> {
    fn u(&mut self, n: u32) -> u32 {
        let mut v = 0u32;
        for _ in 0..n {
            let b = self.d.get(self.p >> 3).copied().unwrap_or(0);
            v = v << 1 | (b >> (7 - (self.p & 7)) & 1) as u32;
            self.p += 1;
        }
        v
    }
    fn s(&mut self, n: u32) -> i32 {
        if n == 0 { return 0 }
        let v = self.u(n);
        if n < 32 && v >> (n - 1) != 0 { v as i32 - (1i64 << n) as i32 } else { v as i32 }
    }
    fn byte(&self) -> usize { (self.p + 7) >> 3 }
}

struct Cursor<'a> { d: &'a [u8], p: usize }

impl<'a> Cursor<'a> {
    fn u8(&mut self) -> u8 { let v = self.d.get(self.p).copied().unwrap_or(0); self.p += 1; v }
    fn u16(&mut self) -> u16 { self.u8() as u16 | (self.u8() as u16) << 8 }
    fn u32(&mut self) -> u32 { self.u16() as u32 | (self.u16() as u32) << 16 }
    fn str(&mut self) -> String {
        let e = self.d[self.p..].iter().position(|&b| b == 0).map_or(self.d.len(), |n| self.p + n);
        let s = String::from_utf8_lossy(&self.d[self.p..e]).into_owned();
        self.p = e + 1;
        s
    }
    fn bits(&self) -> Bits<'a> { Bits { d: self.d, p: self.p * 8 } }
    fn rgba(&mut self, alpha: bool) -> Rgba { [self.u8(), self.u8(), self.u8(), if alpha { self.u8() } else { 255 }] }
    /// x0, x1, y0, y1
    fn rect(&mut self) -> [i32; 4] {
        let mut b = self.bits();
        let n = b.u(5);
        let r = core::array::from_fn(|_| b.s(n));
        self.p = b.byte();
        r
    }
    fn matrix(&mut self) -> Matrix {
        let mut b = self.bits();
        let mut m = ONE;
        if b.u(1) == 1 { let n = b.u(5); m[0] = b.s(n) as f64 / 65536.0; m[3] = b.s(n) as f64 / 65536.0; }
        if b.u(1) == 1 { let n = b.u(5); m[1] = b.s(n) as f64 / 65536.0; m[2] = b.s(n) as f64 / 65536.0; }
        let n = b.u(5);
        m[4] = b.s(n) as f64 / 20.0;
        m[5] = b.s(n) as f64 / 20.0;
        self.p = b.byte();
        m
    }
    fn cxform(&mut self) -> Cx {
        let mut b = self.bits();
        let (add, mul, n) = (b.u(1) == 1, b.u(1) == 1, b.u(4));
        let mut c = Cx::NONE;
        if mul { for v in &mut c.mul { *v = b.s(n) } }
        if add { for v in &mut c.add { *v = b.s(n) } }
        self.p = b.byte();
        c
    }
    fn gradient(&mut self, alpha: bool, kind: u8) -> Paint {
        let m = self.matrix();
        let h = self.u8();
        let stops = (0..(h & 15).max(1)).map(|_| (self.u8(), self.rgba(alpha))).collect();
        let focal = if kind == 19 { self.u16() as i16 as f32 / 256.0 } else { 0.0 };
        Paint::Gradient(Gradient { m, radial: kind != 16, focal, spread: h >> 6, stops })
    }
    fn fill(&mut self, alpha: bool) -> Paint {
        match self.u8() {
            0 => Paint::Solid(self.rgba(alpha)),
            t @ (16 | 18 | 19) => self.gradient(alpha, t),
            t => { let id = self.u16(); Paint::Bitmap { id, m: self.matrix(), repeat: t & 1 == 0, smooth: t < 0x42 } }
        }
    }
    fn fills(&mut self, code: u16) -> Vec<Paint> {
        let mut n = self.u8() as u16;
        if n == 255 && code >= 22 { n = self.u16() }
        (0..n).map(|_| self.fill(code >= 32)).collect()
    }
    fn lines(&mut self, code: u16) -> Vec<Line> {
        let mut n = self.u8() as u16;
        if n == 255 { n = self.u16() }
        (0..n).map(|_| {
            let width = self.u16() as f64 / 20.0;
            if code != 83 { return Line { width, paint: Paint::Solid(self.rgba(code >= 32)), cap: 0, join: 0, miter: 3.0 } }
            let f = self.u8();
            let _ = self.u8();
            let (cap, join) = (f >> 6, f >> 4 & 3);
            let miter = if join == 2 { self.u16() as f32 / 256.0 } else { 3.0 };
            let paint = if f & 8 != 0 { self.fill(true) } else { Paint::Solid(self.rgba(true)) };
            Line { width, paint, cap, join, miter }
        }).collect()
    }
}

impl Swf {
    pub fn new(raw: Vec<u8>) -> Result<Swf, String> {
        let d = match raw.get(..3) {
            Some(b"FWS") => raw,
            Some(b"CWS") => {
                let mut v = raw[..8].to_vec();
                v.extend(miniz_oxide::inflate::decompress_to_vec_zlib(&raw[8..]).map_err(|e| format!("swf: {e:?}"))?);
                v
            }
            _ => return Err("not a SWF".into()),
        };
        let mut s = Swf { kind: HashMap::new(), names: BTreeMap::new(), order: Vec::new(), frames: Default::default(), shapes: Default::default(), d };
        let start = 8 + (5 + (s.d[8] >> 3) as usize * 4 + 7) / 8 + 4;
        for (code, p, len) in s.tags(start, s.d.len()) {
            let k = match code {
                2 | 22 | 32 | 83 => Kind::Shape,
                39 => Kind::Sprite,
                37 | 11 | 33 => Kind::Text,
                6 | 21 | 35 | 36 | 20 | 90 => Kind::Bitmap,
                75 => Kind::Font,
                56 | 76 => {
                    let mut c = Cursor { d: &s.d, p };
                    for _ in 0..c.u16() {
                        let id = c.u16();
                        let n = c.str();
                        s.order.push((n.clone(), id));
                        s.names.insert(n, id);
                    }
                    continue;
                }
                _ => continue,
            };
            let id = Cursor { d: &s.d, p }.u16();
            s.kind.insert(id, (k, code, p, len));
        }
        Ok(s)
    }

    fn tags(&self, mut pos: usize, end: usize) -> Vec<(u16, usize, usize)> {
        let mut out = Vec::new();
        while pos + 2 <= end {
            let mut c = Cursor { d: &self.d, p: pos };
            let h = c.u16();
            let len = if h & 0x3f == 0x3f { c.u32() as usize } else { (h & 0x3f) as usize };
            if c.p + len > self.d.len() { break }
            out.push((h >> 6, c.p, len));
            pos = c.p + len;
            if h >> 6 == 0 { break }
        }
        out
    }

    pub fn id(&self, name: &str) -> Result<u16, String> {
        self.names.get(name).copied().ok_or_else(|| format!("symbol {name} not found: this game version is not supported"))
    }

    pub fn kind(&self, id: u16) -> Option<Kind> { self.kind.get(&id).map(|k| k.0) }

    /// (frame, label) of a sprite
    pub fn labels(&self, id: u16) -> Vec<(usize, String)> {
        let Some(&(Kind::Sprite, _, p, len)) = self.kind.get(&id) else { return vec![] };
        let (mut out, mut frame) = (Vec::new(), 1);
        for (code, q, _) in self.tags(p + 4, p + len) {
            match code { 43 => out.push((frame, Cursor { d: &self.d, p: q }.str())), 1 => frame += 1, _ => {} }
        }
        out
    }

    /// What every frame of a sprite shows, by depth.
    pub fn frames(&self, id: u16) -> Arc<Vec<Frame>> {
        if let Some(f) = self.frames.lock().unwrap().get(&id) { return f.clone() }
        let mut out = Vec::new();
        if let Some(&(Kind::Sprite, _, p, len)) = self.kind.get(&id) {
            let mut dl: BTreeMap<u16, Placed> = BTreeMap::new();
            for (code, q, _) in self.tags(p + 4, p + len) {
                let mut c = Cursor { d: &self.d, p: q };
                match code {
                    26 | 70 => {
                        let fl = c.u8();
                        let f2 = if code == 70 { c.u8() } else { 0 };
                        let depth = c.u16();
                        if f2 & 8 != 0 || (f2 & 16 != 0 && fl & 2 != 0) { c.str(); }
                        let mut o = if fl & 1 != 0 { dl.get(&depth).cloned().unwrap_or_default() } else { Placed::default() };
                        if fl & 2 != 0 { o.id = Some(c.u16()); o.since = out.len() + 1; }
                        if fl & 4 != 0 { o.m = Some(c.matrix()) }
                        if fl & 8 != 0 { o.cx = Some(c.cxform()) }
                        if fl & 16 != 0 { c.u16(); }
                        if fl & 32 != 0 { o.name = Some(c.str()) }
                        if fl & 64 != 0 { o.clip = Some(c.u16()) }
                        // after a filter list the blend mode cannot be found without reading the filters: none is used here
                        if f2 & 2 != 0 && f2 & 1 == 0 { o.blend = c.u8() }
                        dl.insert(depth, o);
                    }
                    28 => { dl.remove(&c.u16()); }
                    5 => { c.u16(); dl.remove(&c.u16()); }
                    1 => out.push(dl.iter().map(|(k, v)| (*k, v.clone())).collect()),
                    _ => {}
                }
            }
        }
        let out = Arc::new(out);
        self.frames.lock().unwrap().insert(id, out.clone());
        out
    }

    /// The child called `name` in frame `f` (1…).
    pub fn child(&self, id: u16, name: &str, f: usize) -> Result<u16, String> {
        self.frames(id).get(f - 1).and_then(|fr| fr.iter().find(|(_, v)| v.name.as_deref() == Some(name)).and_then(|(_, v)| v.id))
            .ok_or_else(|| format!("sprite {id}: {name} not found: this game version is not supported"))
    }

    /// Room a drawing takes over all its frames, in pixels: x0, y0, x1, y1.
    pub fn bounds(&self, id: u16, depth: u32) -> Option<[f64; 4]> {
        match self.kind.get(&id)? {
            (Kind::Shape, _, p, _) => {
                let r = Cursor { d: &self.d, p: p + 2 }.rect();
                Some([r[0] as f64 / 20.0, r[2] as f64 / 20.0, r[1] as f64 / 20.0, r[3] as f64 / 20.0])
            }
            (Kind::Sprite, ..) if depth < 12 => {
                let mut out: Option<[f64; 4]> = None;
                let mut seen: Vec<(u16, Matrix)> = Vec::new();
                for (_, v) in self.frames(id).iter().flatten() {
                    let Some(c) = v.id else { continue };
                    let m = v.m.unwrap_or(ONE);
                    if seen.contains(&(c, m)) { continue }
                    seen.push((c, m));
                    let Some(b) = self.bounds(c, depth + 1) else { continue };
                    for q in [(b[0], b[1]), (b[2], b[1]), (b[0], b[3]), (b[2], b[3])] {
                        let (x, y) = apply(&m, q);
                        let o = out.get_or_insert([x, y, x, y]);
                        *o = [o[0].min(x), o[1].min(y), o[2].max(x), o[3].max(y)];
                    }
                }
                out
            }
            _ => None,
        }
    }

    pub fn shape(&self, id: u16) -> Arc<Vec<Part>> {
        if let Some(f) = self.shapes.lock().unwrap().get(&id) { return f.clone() }
        let out = Arc::new(match self.kind.get(&id) { Some(&(Kind::Shape, code, p, _)) => self.read_shape(code, p), _ => vec![] });
        self.shapes.lock().unwrap().insert(id, out.clone());
        out
    }

    fn read_shape(&self, code: u16, p: usize) -> Vec<Part> {
        let mut c = Cursor { d: &self.d, p: p + 2 };
        c.rect();
        if code == 83 { c.rect(); c.u8(); }
        let fills = c.fills(code);
        let lines = c.lines(code);
        self.records(c, code, fills, lines)
    }

    fn records(&self, c: Cursor, code: u16, mut fills: Vec<Paint>, mut lines: Vec<Line>) -> Vec<Part> {
        let mut b = c.bits();
        let (mut nf, mut nl) = (b.u(4), b.u(4));
        let (mut x, mut y, mut f0, mut f1, mut l) = (0, 0, 0usize, 0usize, 0usize);
        let mut out = Vec::new();
        let (mut ed, mut led): (BTreeMap<usize, Vec<Seg>>, BTreeMap<usize, Vec<Seg>>) = Default::default();
        loop {
            if b.u(1) == 0 {
                let fl = b.u(5);
                if fl == 0 || b.p >> 3 >= self.d.len() { break }
                if fl & 1 != 0 { let n = b.u(5); x = b.s(n); y = b.s(n) }
                if fl & 2 != 0 { f0 = b.u(nf) as usize }
                if fl & 4 != 0 { f1 = b.u(nf) as usize }
                if fl & 8 != 0 { l = b.u(nl) as usize }
                if fl & 16 != 0 {
                    flush(&mut ed, &mut led, &fills, &lines, &mut out);
                    let mut c = Cursor { d: &self.d, p: b.byte() };
                    fills = c.fills(code);
                    lines = c.lines(code);
                    b = c.bits();
                    nf = b.u(4);
                    nl = b.u(4);
                }
                continue;
            }
            let s = if b.u(1) == 1 {
                let n = b.u(4) + 2;
                let (dx, dy) = if b.u(1) == 1 { (b.s(n), b.s(n)) } else if b.u(1) == 1 { (0, b.s(n)) } else { (b.s(n), 0) };
                Seg { p: [(x, y), (x + dx, y + dy), (0, 0)], curve: false }
            } else {
                let n = b.u(4) + 2;
                let c = (x + b.s(n), y + b.s(n));
                Seg { p: [(x, y), c, (c.0 + b.s(n), c.1 + b.s(n))], curve: true }
            };
            (x, y) = s.end();
            if f1 != 0 { ed.entry(f1).or_default().push(s) }
            if f0 != 0 { ed.entry(f0).or_default().push(s.reversed()) }
            if l != 0 { led.entry(l).or_default().push(s) }
        }
        flush(&mut ed, &mut led, &fills, &lines, &mut out);
        out
    }

    /// The DefineFont3 whose own name starts with `name`.
    pub fn font_named(&self, name: &str) -> Result<u16, String> {
        self.kind.iter().filter(|(_, k)| matches!(k, (Kind::Font, ..))).find(|(_, &(_, _, p, _))| {
            let n = self.d[p + 4] as usize;
            self.d.get(p + 5..p + 5 + n).is_some_and(|s| s.starts_with(name.as_bytes()))
        }).map(|(id, _)| *id).ok_or_else(|| format!("font {name} not found"))
    }

    /// Glyphs of a DefineFont3: (character, advance, outline), in 1/20 of its 1024 units.
    pub fn font(&self, id: u16) -> Result<Vec<(u16, i32, Vec<Vec<Seg>>)>, String> {
        let Some(&(Kind::Font, _, p, _)) = self.kind.get(&id) else { return Err(format!("font {id} not found")) };
        let mut c = Cursor { d: &self.d, p: p + 2 };
        let fl = c.u8();
        c.u8();
        let n = c.u8() as usize;
        c.p += n;
        let n = c.u16() as usize;
        let table = c.p;
        let off: Vec<usize> = (0..=n).map(|_| if fl & 8 != 0 { c.u32() as usize } else { c.u16() as usize }).collect();
        c.p = table + off[n];
        let codes: Vec<u16> = (0..n).map(|_| c.u16()).collect();
        let mut adv = vec![1024 * 20; n];
        if fl & 0x80 != 0 {
            c.p += 6;
            for a in &mut adv { *a = c.u16() as i16 as i32 }
        }
        Ok((0..n).map(|i| {
            let parts = self.records(Cursor { d: &self.d, p: table + off[i] }, 2, vec![Paint::Solid([0, 0, 0, 255])], vec![]);
            let runs = parts.into_iter().flat_map(|p| match p { Part::Fill(_, r) => r, _ => vec![] }).collect();
            (codes[i], adv[i], runs)
        }).collect())
    }

    /// DefineBitsLossless / Lossless2 as straight RGBA.
    pub fn bitmap(&self, id: u16) -> Result<(u32, u32, Vec<u8>), String> {
        let Some(&(Kind::Bitmap, code @ (20 | 36), p, len)) = self.kind.get(&id) else { return Err(format!("bitmap {id}: format not supported")) };
        let mut c = Cursor { d: &self.d, p: p + 2 };
        let (fmt, w, h) = (c.u8(), c.u16() as usize, c.u16() as usize);
        let colors = if fmt == 3 { c.u8() as usize + 1 } else { 0 };
        let z = miniz_oxide::inflate::decompress_to_vec_zlib(&self.d[c.p..p + len]).map_err(|e| format!("bitmap {id}: {e:?}"))?;
        let alpha = code == 36;
        let mut out = Vec::with_capacity(w * h * 4);
        let straight = |r: u8, g: u8, b: u8, a: u8| -> [u8; 4] {
            let f = |v: u8| if a == 0 { 0 } else { (v as u32 * 255 / a as u32).min(255) as u8 };
            [f(r), f(g), f(b), a]
        };
        let bad = || format!("bitmap {id}: cut short");
        match fmt {
            5 => for q in z.get(..w * h * 4).ok_or_else(bad)?.chunks_exact(4) {
                out.extend(straight(q[1], q[2], q[3], if alpha { q[0] } else { 255 }))
            },
            3 => {
                let e = if alpha { 4 } else { 3 };
                let row = (w + 3) & !3;
                let (pal, px) = z.split_at_checked(colors * e).ok_or_else(bad)?;
                for y in 0..h {
                    for &i in px.get(y * row..y * row + w).ok_or_else(bad)? {
                        let q = pal.get(i as usize * e..(i as usize + 1) * e).unwrap_or(&[0; 4][..e]);
                        out.extend(straight(q[0], q[1], q[2], if alpha { q[3] } else { 255 }));
                    }
                }
            }
            _ => return Err(format!("bitmap {id}: format {fmt} not supported")),
        }
        Ok((w as u32, h as u32, out))
    }
}

fn flush(ed: &mut BTreeMap<usize, Vec<Seg>>, led: &mut BTreeMap<usize, Vec<Seg>>, fills: &[Paint], lines: &[Line], out: &mut Vec<Part>) {
    for (i, segs) in std::mem::take(ed) {
        // join the edges end to start into closed outlines
        let mut from: HashMap<(i32, i32), Vec<usize>> = HashMap::new();
        for (k, s) in segs.iter().enumerate() { from.entry(s.start()).or_default().push(k) }
        let mut free = vec![true; segs.len()];
        let mut runs = Vec::new();
        for k in 0..segs.len() {
            if !free[k] { continue }
            free[k] = false;
            let mut run = vec![segs[k]];
            while run[run.len() - 1].end() != run[0].start() {
                let Some(j) = from.get(&run[run.len() - 1].end()).and_then(|v| v.iter().copied().find(|&j| free[j])) else { break };
                free[j] = false;
                run.push(segs[j]);
            }
            runs.push(run);
        }
        if let Some(p) = fills.get(i - 1) { out.push(Part::Fill(p.clone(), runs)) }
    }
    for (i, segs) in std::mem::take(led) {
        let mut runs: Vec<Vec<Seg>> = Vec::new();
        for s in segs {
            match runs.last_mut() { Some(r) if r[r.len() - 1].end() == s.start() => r.push(s), _ => runs.push(vec![s]) }
        }
        if let Some(l) = lines.get(i - 1) { out.push(Part::Line(l.clone(), runs)) }
    }
}
