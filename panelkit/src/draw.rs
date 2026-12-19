//! Paints a frame of a drawing, as the Flash player would, and the few picture operations the panel needs.

use crate::swf::{mul, Cx, Gradient, Kind, Matrix, Paint as SwfPaint, Part, Seg, Swf, ONE};
use tiny_skia::*;

pub struct Image {
    pub w: u32,
    pub h: u32,
    /// straight RGBA
    pub px: Vec<u8>,
}

fn path(runs: &[Vec<Seg>]) -> Option<Path> {
    let mut b = PathBuilder::new();
    let f = |p: (i32, i32)| (p.0 as f32 / 20.0, p.1 as f32 / 20.0);
    for run in runs {
        let s = f(run[0].start());
        b.move_to(s.0, s.1);
        for q in run {
            let e = f(q.end());
            if q.curve { let c = f(q.p[1]); b.quad_to(c.0, c.1, e.0, e.1) } else { b.line_to(e.0, e.1) }
        }
        if run[0].start() == run[run.len() - 1].end() { b.close() }
    }
    b.finish()
}

fn transform(m: &Matrix) -> Transform {
    Transform::from_row(m[0] as f32, m[1] as f32, m[2] as f32, m[3] as f32, m[4] as f32, m[5] as f32)
}

fn gradient(g: &Gradient, cx: &Cx) -> Option<Shader<'static>> {
    let stops = g.stops.iter().map(|(p, c)| {
        let c = cx.color(*c);
        GradientStop::new(*p as f32 / 255.0, Color::from_rgba8(c[0], c[1], c[2], c[3]))
    }).collect();
    let mode = [SpreadMode::Pad, SpreadMode::Reflect, SpreadMode::Repeat, SpreadMode::Pad][g.spread as usize & 3];
    const R: f32 = 16384.0 / 20.0;
    let m = transform(&g.m);
    if g.radial {
        RadialGradient::new(Point::from_xy(g.focal * R, 0.0), Point::from_xy(0.0, 0.0), R, stops, mode, m)
    } else {
        LinearGradient::new(Point::from_xy(-R, 0.0), Point::from_xy(R, 0.0), stops, mode, m)
    }
}

struct Ctx<'a> { swf: &'a Swf, w: u32, h: u32 }

impl Ctx<'_> {
    fn paint(&self, p: &SwfPaint, cx: &Cx, bmp: &mut Option<(Pixmap, Transform)>) -> Option<Paint<'static>> {
        let mut out = Paint { anti_alias: true, ..Default::default() };
        match p {
            SwfPaint::Solid(c) => { let c = cx.color(*c); out.set_color_rgba8(c[0], c[1], c[2], c[3]) }
            SwfPaint::Gradient(g) => out.shader = gradient(g, cx)?,
            SwfPaint::Bitmap { id, m, .. } => {
                let (w, h, px) = self.swf.bitmap(*id).ok()?;
                // the matrix of a bitmap fill counts in twips per pixel
                let m = [m[0] / 20.0, m[1] / 20.0, m[2] / 20.0, m[3] / 20.0, m[4], m[5]];
                *bmp = Some((premultiplied(w, h, &px, cx)?, transform(&m)));
            }
        }
        Some(out)
    }

    fn character(&self, to: &mut Pixmap, id: u16, frame: usize, m: &Matrix, cx: &Cx, mask: Option<&Mask>, depth: u32) {
        match self.swf.kind(id) {
            Some(Kind::Shape) => {
                let t = transform(m);
                for part in self.swf.shape(id).iter() {
                    let mut bmp = None;
                    match part {
                        Part::Fill(p, runs) => {
                            let (Some(mut paint), Some(path)) = (self.paint(p, cx, &mut bmp), path(runs)) else { continue };
                            if let Some((b, bt)) = &bmp {
                                paint.shader = Pattern::new(b.as_ref(), SpreadMode::Repeat, FilterQuality::Bilinear, 1.0, *bt);
                                to.fill_path(&path, &paint, FillRule::EvenOdd, t, mask);
                            } else {
                                to.fill_path(&path, &paint, FillRule::EvenOdd, t, mask);
                            }
                        }
                        Part::Line(l, runs) => {
                            let (Some(paint), Some(path)) = (self.paint(&l.paint, cx, &mut bmp), path(runs)) else { continue };
                            let k = (m[0] * m[3] - m[1] * m[2]).abs().sqrt();
                            let stroke = Stroke {
                                width: l.width.max(1.0 / k.max(1e-6)) as f32,
                                miter_limit: l.miter,
                                line_cap: [LineCap::Round, LineCap::Butt, LineCap::Square, LineCap::Round][l.cap as usize & 3],
                                line_join: [LineJoin::Round, LineJoin::Bevel, LineJoin::Miter, LineJoin::Round][l.join as usize & 3],
                                dash: None,
                            };
                            to.stroke_path(&path, &paint, &stroke, t, mask);
                        }
                    }
                }
            }
            Some(Kind::Sprite) if depth < 12 => {
                let frames = self.swf.frames(id);
                if frames.is_empty() { return }
                let frame = (frame - 1) % frames.len() + 1;
                let mut clips: Vec<(u16, Mask)> = Vec::new();
                for (at, v) in &frames[frame - 1] {
                    while clips.last().is_some_and(|c| *at > c.0) { clips.pop(); }
                    let Some(child) = v.id else { continue };
                    let n = mul(m, &v.m.unwrap_or(ONE));
                    let own = frame + 1 - v.since.min(frame);
                    let mask = clips.last().map(|c| &c.1).or(mask);
                    if let Some(until) = v.clip {
                        let Some(mut p) = Pixmap::new(self.w, self.h) else { continue };
                        self.character(&mut p, child, own, &n, &Cx::NONE, mask, depth + 1);
                        clips.push((until, Mask::from_pixmap(p.as_ref(), MaskType::Alpha)));
                        continue;
                    }
                    let cx = v.cx.map_or(*cx, |c| c.then(cx));
                    if v.blend > 1 {
                        let Some(mut p) = Pixmap::new(self.w, self.h) else { continue };
                        self.character(&mut p, child, own, &n, &cx, None, depth + 1);
                        let blend_mode = match v.blend {
                            3 => BlendMode::Multiply, 4 => BlendMode::Screen, 5 => BlendMode::Lighten, 6 => BlendMode::Darken,
                            7 => BlendMode::Difference, 8 => BlendMode::Plus, 13 => BlendMode::Overlay, 14 => BlendMode::HardLight,
                            _ => BlendMode::SourceOver,
                        };
                        to.draw_pixmap(0, 0, p.as_ref(), &PixmapPaint { blend_mode, ..Default::default() }, Transform::identity(), mask);
                    } else {
                        self.character(to, child, own, &n, &cx, mask, depth + 1);
                    }
                }
            }
            _ => {}
        }
    }
}

fn premultiplied(w: u32, h: u32, px: &[u8], cx: &Cx) -> Option<Pixmap> {
    let mut p = Pixmap::new(w, h)?;
    for (d, s) in p.pixels_mut().iter_mut().zip(px.chunks_exact(4)) {
        let c = cx.color([s[0], s[1], s[2], s[3]]);
        *d = ColorU8::from_rgba(c[0], c[1], c[2], c[3]).premultiply();
    }
    Some(p)
}

/// One frame (1…) of a shape or sprite, on a canvas with room for all its frames.
pub fn render(swf: &Swf, id: u16, frame: usize, zoom: f64) -> Option<Image> {
    let b = swf.bounds(id, 0)?;
    let (w, h) = (((b[2] - b[0]) * zoom) as u32 + 1, ((b[3] - b[1]) * zoom) as u32 + 1);
    let mut p = Pixmap::new(w, h)?;
    let m = [zoom, 0.0, 0.0, zoom, -b[0] * zoom, -b[1] * zoom];
    Ctx { swf, w: p.width(), h: p.height() }.character(&mut p, id, frame, &m, &Cx::NONE, None, 0);
    Some(Image { w: p.width(), h: p.height(), px: p.pixels().iter().flat_map(|c| { let c = c.demultiply(); [c.red(), c.green(), c.blue(), c.alpha()] }).collect() })
}

impl Image {
    /// x0, y0, x1, y1 of what is not transparent
    pub fn bbox(&self) -> Option<[u32; 4]> {
        let mut o: Option<[u32; 4]> = None;
        for (i, p) in self.px.chunks_exact(4).enumerate() {
            if p[3] == 0 { continue }
            let (x, y) = (i as u32 % self.w, i as u32 / self.w);
            let b = o.get_or_insert([x, y, x + 1, y + 1]);
            *b = [b[0].min(x), b[1].min(y), b[2].max(x + 1), b[3].max(y + 1)];
        }
        o
    }

    pub fn crop(&self, b: [u32; 4]) -> Image {
        let [x0, y0, x1, y1] = [b[0].min(self.w), b[1].min(self.h), b[2].min(self.w), b[3].min(self.h)];
        let px = (y0..y1).flat_map(|y| self.px[((y * self.w + x0) * 4) as usize..((y * self.w + x1) * 4) as usize].iter().copied()).collect();
        Image { w: x1 - x0, h: y1 - y0, px }
    }

    /// Shrunk to fit in `max` x `max` (Lanczos), never enlarged.
    pub fn thumbnail(self, max: u32) -> Image {
        if self.w <= max && self.h <= max { return self }
        let k = (max as f64 / self.w as f64).min(max as f64 / self.h as f64);
        let (w, h) = (((self.w as f64 * k).round() as u32).max(1), ((self.h as f64 * k).round() as u32).max(1));
        let mut f: Vec<[f32; 4]> = self.px.chunks_exact(4).map(|p| {
            let a = p[3] as f32 / 255.0;
            [p[0] as f32 * a, p[1] as f32 * a, p[2] as f32 * a, p[3] as f32]
        }).collect();
        f = shrink(&f, self.w as usize, self.h as usize, w as usize);             // columns, and comes out transposed
        f = shrink(&f, self.h as usize, w as usize, h as usize);
        let px = f.iter().flat_map(|p| {
            let a = p[3].clamp(0.0, 255.0);
            let c = |v: f32| if a < 0.5 { 0 } else { (v * 255.0 / a).round().clamp(0.0, 255.0) as u8 };
            [c(p[0]), c(p[1]), c(p[2]), a.round() as u8]
        }).collect();
        Image { w, h, px }
    }

    pub fn png(&self) -> Vec<u8> {
        let mut out = Vec::new();
        let mut e = png::Encoder::new(&mut out, self.w, self.h);
        e.set_color(png::ColorType::Rgba);
        e.set_depth(png::BitDepth::Eight);
        e.set_compression(png::Compression::Default);
        e.set_adaptive_filter(png::AdaptiveFilterType::Adaptive);
        let ok = e.write_header().and_then(|mut w| w.write_image_data(&self.px));
        debug_assert!(ok.is_ok());
        out
    }
}

/// Resample the rows of a w x h picture to `to` columns; the result is transposed (h columns, `to` rows).
fn shrink(src: &[[f32; 4]], w: usize, h: usize, to: usize) -> Vec<[f32; 4]> {
    let k = w as f64 / to as f64;
    let s = k.max(1.0);
    let sinc = |x: f64| if x == 0.0 { 1.0 } else { let x = x * std::f64::consts::PI; x.sin() / x };
    let mut out = vec![[0f32; 4]; to * h];
    for x in 0..to {
        let c = (x as f64 + 0.5) * k;
        let (a, b) = (((c - 3.0 * s + 0.5).max(0.0)) as usize, ((c + 3.0 * s + 0.5) as usize).min(w));
        let ws: Vec<f64> = (a..b).map(|i| { let t = (i as f64 + 0.5 - c) / s; if t.abs() < 3.0 { sinc(t) * sinc(t / 3.0) } else { 0.0 } }).collect();
        let sum: f64 = ws.iter().sum();
        for y in 0..h {
            let o = &mut out[x * h + y];
            for (i, v) in ws.iter().enumerate() {
                let p = &src[y * w + a + i];
                for j in 0..4 { o[j] += p[j] * (v / sum) as f32 }
            }
        }
    }
    out
}
