//! A TrueType font from the glyphs of a SWF font, so that the page can use the game's lettering.

use crate::swf::Seg;

pub type Glyph = (u16, i32, Vec<Vec<Seg>>);

pub fn build(name: &str, glyphs: &[Glyph]) -> Vec<u8> {
    let r = |v: i32| (v as f64 / 20.0).round() as i16;
    let mut g: Vec<&Glyph> = glyphs.iter().filter(|g| g.0 != 0).collect();
    g.sort_by_key(|g| g.0);
    g.dedup_by_key(|g| g.0);
    let (mut glyf, mut loca, mut hmtx) = (Vec::new(), vec![0u32, 0], Vec::new());
    put(&mut hmtx, &[512, 0]);
    let (mut all, mut advmax, mut maxp, mut maxc) = ([i16::MAX, i16::MAX, i16::MIN, i16::MIN], 0i16, 0usize, 0usize);
    for (_, adv, runs) in &g {
        // points of every outline, y up; the closing point is left out
        let outlines: Vec<Vec<(i16, i16, bool)>> = runs.iter().map(|run| {
            let mut pts = vec![(r(run[0].start().0), r(-run[0].start().1), true)];
            for s in run {
                let q = s.points();
                for (i, p) in q[1..].iter().enumerate() { pts.push((r(p.0), r(-p.1), i + 2 == q.len())) }
            }
            if pts.len() > 1 && pts[0] == pts[pts.len() - 1] { pts.pop(); }
            pts
        }).filter(|p| p.len() > 2).collect();
        let mut b = [i16::MAX, i16::MAX, i16::MIN, i16::MIN];
        for p in outlines.iter().flatten() { b = [b[0].min(p.0), b[1].min(p.1), b[2].max(p.0), b[3].max(p.1)] }
        if !outlines.is_empty() {
            all = [all[0].min(b[0]), all[1].min(b[1]), all[2].max(b[2]), all[3].max(b[3])];
            put(&mut glyf, &[outlines.len() as i16, b[0], b[1], b[2], b[3]]);
            let mut end = -1i32;
            for o in &outlines { end += o.len() as i32; put(&mut glyf, &[end as i16]) }
            put(&mut glyf, &[0]);
            glyf.extend(outlines.iter().flatten().map(|p| p.2 as u8));
            for axis in 0..2 {
                let mut last = 0i16;
                for p in outlines.iter().flatten() {
                    let v = if axis == 0 { p.0 } else { p.1 };
                    put(&mut glyf, &[v.wrapping_sub(last)]);
                    last = v;
                }
            }
            while glyf.len() % 4 != 0 { glyf.push(0) }
            maxp = maxp.max(end as usize + 1);
            maxc = maxc.max(outlines.len());
        }
        loca.push(glyf.len() as u32);
        let a = r(*adv);
        advmax = advmax.max(a);
        put(&mut hmtx, &[a, if outlines.is_empty() { 0 } else { b[0] }]);
    }
    let n = g.len() as i16 + 1;
    let (asc, desc) = (all[3], all[1]);

    let mut head = Vec::new();
    put(&mut head, &[1, 0, 1, 0, 0, 0, 0x5F0F, 0x3CF5, 3, 1024, 0, 0, 0, 0, 0, 0, 0, 0, all[0], all[1], all[2], all[3], 0, 8, 2, 1, 0]);
    let mut hhea = Vec::new();
    put(&mut hhea, &[1, 0, asc, desc, 170, advmax, all[0], 0, all[2], 1, 0, 0, 0, 0, 0, 0, 0, n]);
    let mut maxp_t = Vec::new();
    put(&mut maxp_t, &[1, 0, n, maxp as i16, maxc as i16, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0]);
    let mut os2 = Vec::new();
    put(&mut os2, &[2, advmax / 2, 400, 5, 0, 512, 512, 0, 128, 512, 512, 0, 384, 50, 256, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x40,
        g[0].0 as i16, g[g.len() - 1].0 as i16, 1024, -393, 170, asc, -desc, 1, 0, 512, 700, 0, 32, 1]);
    let mut post = Vec::new();
    put(&mut post, &[3, 0, 0, 0, -100, 50, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]);

    // characters, one group per run of consecutive codes (format 12)
    let mut groups: Vec<[u32; 3]> = Vec::new();
    for (i, gl) in g.iter().enumerate() {
        let c = gl.0 as u32;
        match groups.last_mut() { Some(q) if q[1] + 1 == c => q[1] = c, _ => groups.push([c, c, i as u32 + 1]) }
    }
    let mut cmap = Vec::new();
    put(&mut cmap, &[0, 1, 3, 10, 0, 12, 12, 0]);
    for v in [16 + 12 * groups.len() as u32, 0, groups.len() as u32].iter().chain(groups.iter().flatten()) { cmap.extend(v.to_be_bytes()) }

    let mut names = Vec::new();
    let text: Vec<u8> = name.encode_utf16().flat_map(u16::to_be_bytes).collect();
    put(&mut names, &[0, 4, 6 + 12 * 4]);
    for id in [1, 2, 4, 6] { put(&mut names, &[3, 1, 0x409, id, text.len() as i16, 0]) }
    names.extend(&text);

    let tables: [(&[u8; 4], Vec<u8>); 10] = [
        (b"OS/2", os2), (b"cmap", cmap), (b"glyf", glyf), (b"head", head), (b"hhea", hhea), (b"hmtx", hmtx),
        (b"loca", loca.iter().flat_map(|v| v.to_be_bytes()).collect()), (b"maxp", maxp_t), (b"name", names), (b"post", post),
    ];
    let mut out = Vec::new();
    put(&mut out, &[1, 0, tables.len() as i16, 128, 3, 32]);
    let mut at = 12 + 16 * tables.len();
    for (tag, t) in &tables {
        out.extend(*tag);
        let sum = t.chunks(4).fold(0u32, |s, c| { let mut q = [0; 4]; q[..c.len()].copy_from_slice(c); s.wrapping_add(u32::from_be_bytes(q)) });
        for v in [sum, at as u32, t.len() as u32] { out.extend(v.to_be_bytes()) }
        at += (t.len() + 3) & !3;
    }
    for (_, t) in &tables { out.extend(t); while out.len() % 4 != 0 { out.push(0) } }
    out
}

fn put(v: &mut Vec<u8>, w: &[i16]) { for x in w { v.extend(x.to_be_bytes()) } }
