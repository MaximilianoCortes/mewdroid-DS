//! panelkit <resources.gpak or the folder it is in> <output folder> [mods folder]
//! The same the app does on the device, for working on the panel from a computer. Never publish the output.

use std::path::Path;

fn main() {
    let a: Vec<String> = std::env::args().collect();
    if a.len() < 3 { eprintln!("usage: panelkit <resources.gpak> <output folder> [mods folder]"); std::process::exit(2) }
    let mut g = Path::new(&a[1]).to_path_buf();
    if g.is_dir() { g.push("resources.gpak") }
    let t = std::time::Instant::now();
    let threads = std::env::var("JOBS").ok().and_then(|v| v.parse().ok()).unwrap_or_else(|| std::thread::available_parallelism().map_or(4, |n| n.get()));
    match panelkit::make(&g, a.get(3).map(Path::new), Path::new(&a[2]), threads, &|_, _| true) {
        Ok(n) => println!("{n} jobs in {:.1} s with {threads} threads", t.elapsed().as_secs_f32()),
        Err(e) => { eprintln!("{e}"); std::process::exit(1) }
    }
}
