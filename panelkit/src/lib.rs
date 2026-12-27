// MewDroid Duo, Copyright (C) 2026 espi0207 <https://github.com/espi0207/mewdroid-duo>
// SPDX-License-Identifier: GPL-3.0-or-later
//! Makes what the second-screen panel draws and says, on the player's device and from their own copy of the game
//! (resources.gpak): pictures, vector art, lettering and texts. Nothing of this comes with the app or the repository.

mod art;
mod draw;
mod events;
mod gpak;
mod stats;
mod swf;
mod tables;
mod words;
mod text;
mod ttf;

use draw::{render, Image};
use std::collections::{BTreeMap, HashMap, HashSet};
use std::fmt::Write;
use std::path::Path;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::Mutex;
use swf::{Kind, Part, Swf};

// These drawings in ui.swf have no symbol names. Identify the layout from the archive
// itself so the command line tool and the Android generator use the same IDs.
const PAPER: [&str; 12] = ["hoja", "ficha", "celo", "celo2", "nota", "cinta", "tira", "hoja-ancha", "caja", "noche", "mancha", "pata"];

fn ui_drawings(ui: &Swf) -> ([u16; PAPER.len()], u16) {
    match (ui.id("TitleScreen"), ui.id("StatusIcon")) {
        (Ok(2659), Ok(3553)) => ([1, 138, 177, 893, 219, 1193, 3002, 3668, 3673, 3764, 3907, 866], 2609), // Butch Jobs
        _ => ([1, 112, 151, 867, 193, 1167, 2973, 3629, 3634, 3725, 3868, 840], 2580),
    }
}

type Job<'a> = Box<dyn Fn() -> Result<(), String> + Send + Sync + 'a>;

/// Write the whole package in `out` (an empty folder). `progress(done, total)` returns false to stop.
pub fn make(gpak: &Path, mods: Option<&Path>, out: &Path, threads: usize, progress: &(dyn Fn(usize, usize) -> bool + Sync)) -> Result<usize, String> {
    let g = gpak::Gpak::open(gpak).map_err(|e| format!("resources.gpak: {e}"))?;
    let swfs: Mutex<HashMap<&str, Swf>> = Default::default();
    let names = ["ui", "map", "catparts", "portraits", "ability_icons", "2d_catanis", "fonts", "international_fonts"];
    run(&names.map(|n| -> Job { let (g, swfs) = (&g, &swfs); Box::new(move || {
        let s = Swf::new(g.read(&format!("swfs/{n}.swf"))?).map_err(|e| format!("{n}: {e}"))?;
        swfs.lock().unwrap().insert(n, s);
        Ok(())
    }) }), threads, &|_, _| progress(0, 1))?;
    let swfs = swfs.into_inner().unwrap();
    let [ui, map, cat, por, abi, ani, fonts, intl] = names.map(|n| &swfs[n]);

    for d in ["img/ab", "img/pas", "img/obj", "img/ret", "img/est", "img/clase", "img/casa", "img/papel", "arte"] {
        std::fs::create_dir_all(out.join(d)).map_err(|e| format!("{}: {e}", out.display()))?;
    }
    let save = |name: &str, data: &[u8]| std::fs::write(out.join(name), data).map_err(|e| format!("{name}: {e}"));
    let save = &save;

    // an item's icon is its own drawing under layers that all of them share: the drawing is what few frames have
    let mut want = tables::Wanted::default();
    let mut item_art: HashMap<(String, usize), u16> = HashMap::new();
    for (kind, symbol) in [("weapon", "WeaponIcon"), ("trinket", "TrinketIcon"), ("neck", "NeckItemIcon"), ("face", "FaceItemIcon"), ("head", "HeadItemIcon")] {
        let frames = cat.frames(cat.id(symbol)?);
        let ids: Vec<Vec<u16>> = frames.iter().map(|f| f.iter().filter_map(|x| x.1.id).filter(|i| cat.kind(*i) != Some(Kind::Text)).collect()).collect();
        let mut times: HashMap<u16, usize> = HashMap::new();
        for i in ids.iter().flatten() { *times.entry(*i).or_default() += 1 }
        for (f, l) in ids.iter().enumerate() {
            if let Some(i) = l.iter().find(|i| times[i] <= 20) { item_art.insert((kind.into(), f + 1), *i); want.has_item(kind, f + 1) }
        }
    }
    let icon = abi.id("AbilityIcon")?;
    let by_label = |id: u16| { let mut m = HashMap::new(); for (f, n) in abi.labels(id) { m.entry(n).or_insert(f); } m };
    let passive = abi.id("PassiveIcon")?;
    let (mut icons, mut passive_icons) = (by_label(icon), by_label(passive));
    // the drawings that active mods append to those two, numbered after the game's: MOD, 2*MOD… + frame
    let extra = &mod_swfs(mods);
    for (n, w) in extra.iter().enumerate() {
        for (symbol, to) in [("_Append_AbilityIcon", &mut icons), ("_Append_PassiveIcon", &mut passive_icons)] {
            let Ok(id) = w.id(symbol) else { continue };
            for (f, l) in w.labels(id) { to.entry(l).or_insert((n + 1) * MOD + f); }
        }
    }
    let from = |f: usize, id: u16, symbol: &str| -> Result<(&Swf, u16, usize), String> {
        if f < MOD { Ok((abi, id, f)) } else {
            let w = &extra[f / MOD - 1];
            let id = w.id(symbol)?;
            match w.bounds(id, 0) { Some(b) if b[2] - b[0] < 1000.0 && b[3] - b[1] < 1000.0 => Ok((w, id, f % MOD)), _ => Err("too big".into()) }
        }
    };
    let from = &from;
    let portraits: HashMap<String, u16> = por.names.iter().filter(|(n, i)| n.ends_with("Portrait") && por.kind(**i) == Some(Kind::Sprite)).map(|(n, i)| (n.clone(), *i)).collect();
    let known: HashSet<String> = portraits.keys().cloned().collect();

    let data = tables::Data::read(&g, icons, passive_icons, mods)?;
    for (lang, col) in tables::LANGUAGES { save(&format!("datos-{lang}.js"), data.js(lang, col, &known, &mut want).as_bytes())?; }
    want.forget_marks();

    let picture = |swf: &Swf, id: u16, f: usize, zoom: f64| render(swf, id, f, zoom).ok_or_else(|| format!("drawing {id} is empty"));
    let picture = &picture;
    let mut jobs: Vec<Job> = Vec::new();
    jobs.push(Box::new(move || save("arte/ui.js", art::ui_js(ui)?.as_bytes())));
    let g = &g;
    jobs.push(Box::new(move || save("arte/ani.js", art::ani_js(cat, ani, &palette(&g.read("textures/palette.png")?)?)?.as_bytes())));
    for (part, symbol) in art::PARTS {
        jobs.push(Box::new(move || art::cat_part(cat, part, symbol)?.iter().try_for_each(|(n, t)| save(&format!("arte/{n}"), t.as_bytes()))));
    }
    let (paper, title) = ui_drawings(ui);
    for (id, name) in paper.into_iter().zip(PAPER) {
        jobs.push(Box::new(move || {
            let Ok((w, h, px)) = ui.bitmap(id) else {
                return Ok(());
            };
            let mut im = Image { w, h, px };
            if name == "caja" { im = middle_box(&im) }
            save(&format!("img/papel/{name}.webp"), &im.png())        // the page asks for .webp; browsers go by the content
        }));
    }
    jobs.push(Box::new(move || save("img/logo.svg", logo(ui, title)?.as_bytes())));
    jobs.push(Box::new(move || save("TikaFont.ttf", &ttf::build("TikaFont", &fonts.font(1)?))));
    // Russian: the game draws TikaFont's Cyrillic from TikaFontIntl (font_remap.gon); the page asks for it only for those letters
    jobs.push(Box::new(move || save("TikaFontCyr.ttf", &ttf::build("TikaFontCyr", &intl.font(intl.font_named("TikaFontIntl")?)?))));
    for (dst, id, zoom) in class_and_stat_icons(ui)? { jobs.push(Box::new(move || save(&dst, &picture(ui, id, 1, zoom)?.png()))) }
    for n in ["evolution", "health", "poop", "heart", "stimulation", "comfort", "appeal", "female", "neutral", "male"] {
        let id = ui.id(&format!("FontIcon_{n}"))?;
        jobs.push(Box::new(move || save(&format!("img/casa/{n}.png"), &picture(ui, id, 1, 4.0)?.thumbnail(96).png())));
    }
    for (symbol, name) in [("CoinZoomer", "moneda"), ("FoodZoomer", "comida")] {       // last frame = full size
        let id = map.id(symbol)?;
        jobs.push(Box::new(move || {
            let im = picture(map, id, map.frames(id).len(), 2.0)?;
            save(&format!("img/casa/{name}.png"), &im.crop(im.bbox().ok_or("empty icon")?).thumbnail(72).png())
        }));
    }
    for (c, dir) in data.mod_classes() {
        jobs.push(Box::new(move || match std::fs::read(dir.join(format!("{c}.png"))) {
            Ok(b) => save(&format!("img/clase/{c}.png"), &b),
            Err(_) => { // without a picture of its own, its collar
                let found = extra.iter().find_map(|w| { let id = w.id("_Append_ClassCollar").ok()?; Some((w, id, w.labels(id).into_iter().find(|l| l.1 == c)?.0)) });
                let Some((w, id, f)) = found else { return Ok(()) };
                match drawn(MOD, || picture(w, id, f, 3.0))?.and_then(|im| im.bbox().map(|b| im.crop(b))) {
                    Some(im) => save(&format!("img/clase/{c}.png"), &im.png()),
                    None => Ok(()),
                }
            }
        }));
    }
    for f in &want.abilities {
        let f = *f;
        jobs.push(Box::new(move || {      // without the black frame the game draws around it: the panel draws its own
            let Some(im) = drawn(f, || {
                let (w, id, n) = from(f, icon, "_Append_AbilityIcon")?;
                let im = picture(w, id, n, 4.0)?;
                if f < MOD { return Ok(im) }
                // the same piece of the card, measured on the game's: a mod's canvas is not as big
                let (g, m) = (abi.bounds(icon, 0).unwrap_or_default(), w.bounds(id, 0).unwrap_or_default());
                let at = |i: usize, k: f64| ((g[i] + (g[i + 2] - g[i]) * k - m[i]) * 4.0).max(0.0).round() as u32;
                Ok(im.crop([at(0, 0.0735), at(1, 0.173), at(0, 0.9195), at(1, 0.936)]))
            })? else { return Ok(()) };
            if f >= MOD { return save(&format!("img/ab/{f}.png"), &im.png()) }
            let (w, h) = (im.w as f64, im.h as f64);
            let r = |v: f64| v.round_ties_even() as u32;
            save(&format!("img/ab/{f}.png"), &im.crop([r(w * 0.0735), r(h * 0.173), r(w * 0.9195), r(h * 0.936)]).png())
        }));
    }
    for f in &want.passives {
        let f = *f;
        jobs.push(Box::new(move || {
            let Some(im) = drawn(f, || { let (w, id, n) = from(f, passive, "_Append_PassiveIcon")?; picture(w, id, n, 2.0) })? else { return Ok(()) };
            save(&format!("img/pas/{f}.png"), &im.crop(im.bbox().ok_or("empty icon")?).png())
        }));
    }
    let mut by_drawing: BTreeMap<u16, Vec<&String>> = BTreeMap::new();
    for (k, v) in &want.items { by_drawing.entry(item_art[v]).or_default().push(k) }
    for (id, items) in by_drawing {
        jobs.push(Box::new(move || { let p = picture(cat, id, 1, 2.0)?.png(); items.iter().try_for_each(|k| save(&format!("img/obj/{k}.png"), &p)) }));
    }
    for n in &want.portraits {
        let id = portraits[n];
        jobs.push(Box::new(move || save(&format!("img/ret/{n}.png"), &picture(por, id, 1, 2.0)?.png())));
    }
    let status = ui.frames(ui.id("StatusIcon")?);
    let mut by_drawing: BTreeMap<u16, Vec<usize>> = BTreeMap::new();
    for (f, l) in status.iter().enumerate() {
        if let Some(i) = l.iter().filter_map(|x| x.1.id).find(|i| ui.kind(*i) != Some(Kind::Text)) { by_drawing.entry(i).or_default().push(f + 1) }
    }
    for (id, frames) in by_drawing {
        jobs.push(Box::new(move || {
            let Some(im) = render(ui, id, 1, 2.0).filter(|im| im.bbox().is_some()) else { return Ok(()) };
            let p = im.png();
            frames.iter().try_for_each(|f| save(&format!("img/est/{f}.png"), &p))
        }));
    }
    run(&jobs, threads, progress)?;
    Ok(jobs.len())
}

/// Frames from here on are a mod's.
const MOD: usize = 100_000;

/// A drawing of the game has to be there; a mod's may be missing or broken, and then there is no picture.
fn drawn(f: usize, make: impl Fn() -> Result<Image, String>) -> Result<Option<Image>, String> {
    if f < MOD { return make().map(Some) }
    Ok(std::panic::catch_unwind(std::panic::AssertUnwindSafe(make)).ok().and_then(Result::ok))
}

/// Every SWF of active mods (skipping disabled `_` and hidden `.` folders) that can be read, up to 32 MB each.
fn mod_swfs(dir: Option<&Path>) -> Vec<Swf> {
    let inside = |d: &Path| -> Vec<std::path::PathBuf> {
        let mut f: Vec<_> = std::fs::read_dir(d).into_iter().flatten().flatten().map(|e| e.path()).collect();
        f.sort();
        f
    };
    dir.map(inside).unwrap_or_default().iter()
        .filter(|m| m.is_dir() && m.file_name().is_some_and(|n| { let s = n.to_string_lossy(); !s.starts_with('_') && !s.starts_with('.') }))
        .flat_map(|m| inside(&m.join("swfs")))
        .filter(|p| p.extension().is_some_and(|e| e == "swf") && p.metadata().is_ok_and(|m| m.len() < 32 << 20))
        .filter_map(|p| std::fs::read(p).ok())
        .filter_map(|b| std::panic::catch_unwind(|| Swf::new(b).ok().inspect(|w| for s in ["_Append_AbilityIcon", "_Append_PassiveIcon", "_Append_ClassCollar"] { if let Ok(id) = w.id(s) { w.labels(id); } })).ok().flatten())
        .collect()
}

/// Do every job with `threads` threads; the first error stops the rest.
fn run(jobs: &[Job], threads: usize, progress: &(dyn Fn(usize, usize) -> bool + Sync)) -> Result<(), String> {
    let (next, done, stop) = (AtomicUsize::new(0), AtomicUsize::new(0), AtomicBool::new(false));
    let error: Mutex<Option<String>> = Mutex::new(None);
    let fail = |e: String| { error.lock().unwrap().get_or_insert(e); stop.store(true, Ordering::Relaxed) };
    std::thread::scope(|s| for _ in 0..threads.clamp(1, jobs.len().max(1)) {
        s.spawn(|| while !stop.load(Ordering::Relaxed) {
            let Some(j) = jobs.get(next.fetch_add(1, Ordering::Relaxed)) else { break };
            if let Err(e) = j() { fail(e) }
            if !progress(done.fetch_add(1, Ordering::Relaxed) + 1, jobs.len()) { fail("stopped".into()) }
        });
    });
    error.into_inner().unwrap().map_or(Ok(()), Err)
}

fn class_and_stat_icons(ui: &Swf) -> Result<Vec<(String, u16, f64)>, String> {
    let mut v = vec![("img/vida.png".into(), ui.id("HealthIcon")?, 2.0), ("img/mana.png".into(), ui.id("ManaIcon")?, 2.0),
        ("img/jubilado.png".into(), ui.id("FontIcon_retired")?, 4.0)];
    for (c, _) in tables::CLASSES { v.push((format!("img/clase/{c}.png"), ui.id(&format!("FontIcon_{}", if c == "Medic" { "Cleric" } else { c }))?, 2.0)) }
    for k in ["str", "dex", "con", "int", "spd", "cha", "lck"] { v.push((format!("img/st-{k}.png"), ui.id(&format!("FontIcon_{k}"))?, 3.0)) }
    Ok(v)
}

/// The row of boxes of the inventory: only the one in the middle, open.
fn middle_box(im: &Image) -> Image {
    let full: Vec<bool> = (0..im.w).map(|x| (0..im.h).step_by(3).any(|y| im.px[((y * im.w + x) * 4 + 3) as usize] != 0)).chain([false]).collect();
    let (mut runs, mut from) = (Vec::new(), None);
    for (x, v) in full.iter().enumerate() {
        match (v, from) { (true, None) => from = Some(x as u32), (false, Some(a)) => { runs.push((a, x as u32)); from = None } _ => {} }
    }
    let Some(&(a, b)) = runs.get(runs.len() / 2) else { return im.crop([0, 0, im.w, im.h]) };
    let c = im.crop([a, 0, b, im.h]);
    c.crop(c.bbox().unwrap_or([0, 0, c.w, c.h]))
}

/// With no save loaded: the title's logo in white, dug in the earth.
fn logo(ui: &Swf, title: u16) -> Result<String, String> {
    let shape = ui.frames(title).first().and_then(|f| f.iter().find_map(|x| x.1.id)).ok_or("logo not found: this game version is not supported")?;
    let parts = ui.shape(shape);
    let runs = parts.iter().find_map(|p| if let Part::Fill(_, r) = p { Some(r) } else { None }).ok_or("the logo is empty")?;
    let mut d = String::new();
    for run in runs {
        let p = |q: (i32, i32)| format!("{} {}", q.0 as f64 / 20.0, q.1 as f64 / 20.0);
        let _ = write!(d, "M{}", p(run[0].start()));
        for s in run { let _ = if s.curve { write!(d, "Q{} {}", p(s.p[1]), p(s.p[2])) } else { write!(d, "L{}", p(s.p[1])) }; }
        d.push('Z');
    }
    let layer = |a: &str| format!("<path d=\"{d}\" fill-rule=\"evenodd\" {a}/>");
    let edge = |c: &str, w: u32| layer(&format!("fill=\"{c}\" stroke=\"{c}\" stroke-width=\"{w}\" stroke-linejoin=\"round\" stroke-linecap=\"round\""));
    Ok(format!("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"-375 -95 750 195\">{}{}{}<g transform=\"translate(0 5)\">{}</g>{}</svg>",
        edge("#120c0d", 47), edge("#5d4a41", 37), edge("#120c0d", 28), layer("fill=\"#8d7f77\""), layer("fill=\"#f4eee4\"")))
}

fn palette(file: &[u8]) -> Result<Vec<Vec<[u8; 3]>>, String> {
    let e = |e: png::DecodingError| format!("palette.png: {e}");
    let mut d = png::Decoder::new(file);
    d.set_transformations(png::Transformations::normalize_to_color8());
    let mut r = d.read_info().map_err(e)?;
    let mut b = vec![0; r.output_buffer_size()];
    let i = r.next_frame(&mut b).map_err(e)?;
    let n = i.color_type.samples();
    let px = |p: &[u8]| if n < 3 { [p[0]; 3] } else { [p[0], p[1], p[2]] };
    Ok(b.chunks_exact(i.line_size).take(i.height as usize).map(|l| l.chunks_exact(n).take(i.width as usize).map(px).collect()).collect())
}
