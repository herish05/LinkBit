//! Two small networks: one finds a palm in the whole picture, the other places
//! 21 points on the hand inside a turned square. While a hand is followed only
//! the second one runs. The Kotlin twin is apps/android/app/.../hand/Eye.kt.

use std::io::Cursor;
use tract_onnx::prelude::*;

/// Packed RGB, 8 bits each.
pub struct Picture<'a> {
    pub w: usize,
    pub h: usize,
    pub rgb: &'a [u8],
}

pub type Point = [f32; 2];

#[derive(Debug, Clone, PartialEq)]
pub struct Hand {
    /// Wrist, then thumb to little finger, four points each from the base to the tip. In pixels.
    pub at: [Point; 21],
    /// How far each finger's tip is from the wrist compared with its middle joint, from the index
    /// finger on. Measured in space, so a hand that leans towards the camera reads the same.
    pub reach: [f32; 4],
    pub score: f32,
}

/// A square of the picture, turned so that the hand points up.
#[derive(Debug, Clone, Copy)]
struct Area {
    c: Point,
    up: Point,
    size: f32,
}

type Net = Arc<TypedRunnableModel>;

pub struct Eye {
    palm: Net,
    hand: Net,
    follow: Option<Area>,
    /// Pictures in a row without a hand where one was.
    missed: u8,
}

/// How many pictures a lost hand is looked for in its last place.
const MISSES: u8 = 8;
const PALM: usize = 192;
const HAND: usize = 224;

fn net(bytes: &[u8], side: usize) -> TractResult<Net> {
    tract_onnx::onnx().model_for_read(&mut Cursor::new(bytes))?
        .with_input_fact(0, f32::fact([1, side, side, 3]).into())?
        .into_optimized()?.into_runnable()
}

fn unit(a: Point, b: Point) -> Point {
    let (x, y) = (b[0] - a[0], b[1] - a[1]);
    let l = x.hypot(y).max(1e-3);
    [x / l, y / l]
}

fn sigmoid(x: f32) -> f32 { 1. / (1. + (-x).exp()) }

/// Centres of the squares the palm network looks at, as fractions of its input.
fn anchor(i: usize) -> Point {
    let (side, i) = if i < 24 * 24 * 2 { (24, i / 2) } else { (12, (i - 24 * 24 * 2) / 6) };
    [((i % side) as f32 + 0.5) / side as f32, ((i / side) as f32 + 0.5) / side as f32]
}

impl Area {
    /// The point at `x`, `y`, both from -0.5 to 0.5.
    fn at(&self, x: f32, y: f32) -> Point {
        let (u, s) = (self.up, self.size);
        [self.c[0] + s * (-u[1] * x - u[0] * y), self.c[1] + s * (u[0] * x - u[1] * y)]
    }

    fn cut(&self, p: &Picture, side: usize) -> TractResult<Tensor> {
        let mut out = vec![0f32; side * side * 3];
        for y in 0..side {
            for x in 0..side {
                let [fx, fy] = self.at((x as f32 + 0.5) / side as f32 - 0.5, (y as f32 + 0.5) / side as f32 - 0.5);
                let (fx, fy) = (fx - 0.5, fy - 0.5);
                if fx < 0. || fy < 0. || fx >= (p.w - 1) as f32 || fy >= (p.h - 1) as f32 { continue }
                let (ix, iy) = (fx as usize, fy as usize);
                let (dx, dy) = (fx - ix as f32, fy - iy as f32);
                let (i, o) = ((iy * p.w + ix) * 3, (y * side + x) * 3);
                for k in 0..3 {
                    let v = |i: usize| f32::from(p.rgb[i + k]);
                    let top = v(i) * (1. - dx) + v(i + 3) * dx;
                    let low = v(i + p.w * 3) * (1. - dx) + v(i + p.w * 3 + 3) * dx;
                    out[o + k] = (top * (1. - dy) + low * dy) / 255.;
                }
            }
        }
        Tensor::from_shape(&[1, side, side, 3], &out)
    }

    /// Where the hand will be in the next picture.
    fn around(at: &[Point; 21]) -> Area {
        let up = unit(at[0], at[9]);
        let (mut lo, mut hi) = ([f32::MAX; 2], [f32::MIN; 2]);
        for p in at {
            let q = [-up[1] * p[0] + up[0] * p[1], -up[0] * p[0] - up[1] * p[1]];
            for k in 0..2 { lo[k] = lo[k].min(q[k]); hi[k] = hi[k].max(q[k]); }
        }
        let m = [(lo[0] + hi[0]) / 2., (lo[1] + hi[1]) / 2.];
        Area {
            c: [-up[1] * m[0] - up[0] * m[1], up[0] * m[0] - up[1] * m[1]],
            up,
            // Room for a closed hand that opens before the next picture.
            size: ((hi[0] - lo[0]).max(hi[1] - lo[1]) * 1.6).max(1.9 * (at[0][0] - at[9][0]).hypot(at[0][1] - at[9][1])),
        }
    }
}

impl Eye {
    pub fn new() -> TractResult<Eye> {
        Ok(Eye { palm: net(include_bytes!("../models/palm.onnx"), PALM)?, hand: net(include_bytes!("../models/hand.onnx"), HAND)?, follow: None, missed: 0 })
    }

    /// Whether the last picture had a hand, so the next one is quick to read.
    pub fn following(&self) -> bool { self.follow.is_some() }

    /// The clearest hand, or none.
    pub fn look(&mut self, p: &Picture) -> TractResult<Option<Hand>> {
        if p.w < 2 || p.h < 2 || p.rgb.len() < p.w * p.h * 3 { return Ok(None) }
        if let Some(a) = self.follow.take() {
            if let Some(h) = self.points(p, a)? { self.missed = 0; return Ok(Some(h)) }
            // A hand that closes fast is blurred, and the first network knows open palms best. So the
            // same place is looked at a few more times.
            self.missed += 1;
            if self.missed <= MISSES { self.follow = Some(a) } else { self.missed = 0 }
        }
        match self.find(p)? {
            Some(a) => { let h = self.points(p, a)?; if h.is_some() { self.missed = 0 } Ok(h) }
            None => Ok(None),
        }
    }

    fn find(&self, p: &Picture) -> TractResult<Option<Area>> {
        let all = Area { c: [p.w as f32 / 2., p.h as f32 / 2.], up: [0., -1.], size: p.w.max(p.h) as f32 };
        let r = self.palm.run(tvec!(all.cut(p, PALM)?.into()))?;
        let (r0, r1) = (r[0].to_plain_array_view::<f32>()?, r[1].to_plain_array_view::<f32>()?);
        // The order of the outputs is not promised; the boxes have 18 numbers each.
        let (boxes, scores) = if r0.shape()[2] == 18 { (r0, r1) } else { (r1, r0) };
        let Some((i, s)) = scores.iter().copied().enumerate().max_by(|a, b| a.1.total_cmp(&b.1)) else { return Ok(None) };
        if sigmoid(s) < 0.5 { return Ok(None) }
        let a = anchor(i);
        let v = |k: usize| boxes[[0, i, k]] / PALM as f32;
        let at = |k: usize| all.at(v(k) + a[0] - 0.5, v(k + 1) + a[1] - 0.5);
        // Points 0 and 2 are the wrist and the base of the middle finger.
        let up = unit(at(4), at(8));
        let (c, h) = (at(0), v(3) * all.size);
        Ok(Some(Area { c: [c[0] + up[0] * h * 0.5, c[1] + up[1] * h * 0.5], up, size: 2.6 * h.max(v(2) * all.size) }))
    }

    fn points(&mut self, p: &Picture, a: Area) -> TractResult<Option<Hand>> {
        if a.size < 24. { return Ok(None) }
        let r = self.hand.run(tvec!(a.cut(p, HAND)?.into()))?;
        let (at, score) = (r[0].to_plain_array_view::<f32>()?, r[1].to_plain_array_view::<f32>()?);
        let score = *score.iter().next().unwrap_or(&0.);
        if score < 0.6 { return Ok(None) }
        // In order: the points, whether it is a hand, left or right, and the points in metres.
        let space = r[3].to_plain_array_view::<f32>()?;
        let m = space.as_slice().unwrap_or_default();
        let far = |i: usize| (0..3).map(|k| m.get(i * 3 + k).zip(m.get(k)).map_or(0., |(a, b)| (a - b).powi(2))).sum::<f32>().sqrt();
        let mut h = Hand { at: [[0.; 2]; 21], reach: [8, 12, 16, 20].map(|t| far(t) / far(t - 2).max(1e-4)), score };
        for (q, v) in h.at.iter_mut().zip(at.as_slice().unwrap_or_default().chunks(3)) {
            *q = a.at(v[0] / HAND as f32 - 0.5, v[1] / HAND as f32 - 0.5);
        }
        self.follow = Some(Area::around(&h.at));
        Ok(Some(h))
    }
}
