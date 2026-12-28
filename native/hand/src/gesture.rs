//! From hands to gestures. The Kotlin twin is apps/android/core/.../Hand.kt, and
//! both must pass packages/protocol/gestures.json.

use crate::eye::{Hand, Point};
use std::collections::VecDeque;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Pose { Open, Fist, Two, Other }

/// A hand in one picture. Lengths are fractions of the picture's width.
#[derive(Debug, Clone, Copy)]
pub struct Seen { pub pose: Pose, pub x: f32, pub y: f32, pub size: f32 }

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Act {
    /// An open hand closed: pick up what is on the screen.
    Grab,
    /// A closed hand opened while another device holds something.
    Drop,
    /// Two fingers were held up.
    Two,
    /// The hand swept to the person's own left or right.
    Left,
    Right,
}

fn far(a: Point, b: Point) -> f32 { (a[0] - b[0]).hypot(a[1] - b[1]) }

/// Reads the pose from how far each finger reaches. A finger is stretched when its tip is clearly
/// further from the wrist than its middle joint, and folded when it is nearer. One finger of an
/// open or closed hand may be misread, because one is often hidden behind another.
pub fn pose(reach: &[f32; 4]) -> Pose {
    let (long, short) = (reach.map(|v| v > 1.1), reach.map(|v| v < 0.95));
    let n = |f: [bool; 4]| f.iter().filter(|v| **v).count();
    match (n(long), n(short)) {
        (3 | 4, _) => Pose::Open,
        (0, 3 | 4) => Pose::Fist,
        // Half hidden fingers read as neither; together they still tell a closed hand.
        (0, 2) if reach.iter().sum::<f32>() < 3.7 => Pose::Fist,
        (2, 2) if long[0] && long[1] => Pose::Two,
        _ => Pose::Other,
    }
}

/// From 0, open, to 1, closed. For showing the movement, not for deciding.
pub fn curl(reach: &[f32; 4]) -> f32 { ((1.25 - reach.iter().sum::<f32>() / 4.) / 0.5).clamp(0., 1.) }

pub fn seen(h: &Hand, width: usize) -> Seen {
    let (at, w) = (&h.at, width as f32);
    Seen { pose: pose(&h.reach), x: (at[0][0] + at[5][0] + at[17][0]) / 3. / w, y: (at[0][1] + at[5][1] + at[17][1]) / 3. / w, size: far(at[0], at[9]) / w }
}

/// A hand nearer than this no longer fits in the picture.
pub const CLOSE: f32 = 0.42;
/// Smaller hands belong to people further away.
const NEAR: f32 = 0.06;
/// A hand may be lost for this long, for example while it moves quickly or closes.
const LOST: u64 = 800;
/// How long an open hand must rest before it can grab.
const REST: u64 = 120;
/// Time to close, or to open, the hand.
const TURN: u64 = 1000;
/// An open hand held still for this long drops as well: on the way over it is rarely seen closed.
const OFFER: u64 = 350;
/// A pose that comes back after this long was never left: the pictures between were misread.
const BLINK: u64 = 170;

#[derive(Default)]
pub struct Machine {
    pose: Option<Pose>,
    since: u64,
    count: u32,
    /// The pose before this one: since when, how many pictures, and when it was last seen.
    past: Option<(Pose, u64, u32, u64)>,
    first: u64,
    last: Option<u64>,
    /// When the hand last rested open, and last was closed.
    open: Option<u64>,
    fist: Option<u64>,
    quiet: u64,
    told: bool,
    path: VecDeque<(u64, f32, f32)>,
}

impl Machine {
    /// `t` in milliseconds. `holding`: another device has something to drop here. `more`: waves and two fingers count.
    pub fn step(&mut self, t: u64, s: Option<Seen>, holding: bool, more: bool) -> Option<Act> {
        let Some(s) = s.filter(|s| s.size >= NEAR) else {
            if self.last.is_some_and(|l| t.saturating_sub(l) > LOST) { *self = Machine { quiet: self.quiet, ..Default::default() } }
            return None;
        };
        let last = self.last.replace(t);
        if last.is_none() { self.first = t }
        if self.pose != Some(s.pose) {
            let old = self.pose.zip(last).map(|(p, l)| (p, self.since, self.count, l));
            (self.since, self.count) = match self.past {
                Some((p, since, count, l)) if p == s.pose && t - l <= BLINK => (since, count),
                _ => { self.told = false; (t, 0) }
            };
            (self.pose, self.past) = (Some(s.pose), old);
        }
        self.count += 1;
        if matches!(s.pose, Pose::Fist | Pose::Two) { self.path.clear() }
        else { self.path.push_back((t, s.x, s.y)) }
        while self.path.front().is_some_and(|p| t - p.0 > 600) { self.path.pop_front(); }
        // One picture can be misread; two in a row rarely are.
        if self.count < 2 || t < self.quiet { return None }
        let within = |a: Option<u64>| a.is_some_and(|a| t - a <= TURN);
        let act = match s.pose {
            Pose::Open => {
                let still = self.path.iter().filter(|p| t - p.0 <= 250).all(|p| (p.1 - s.x).hypot(p.2 - s.y) < 0.6 * s.size);
                if t - self.since >= REST && still { self.open = Some(t) }
                if holding && (within(self.fist) || still && t - self.since >= OFFER) { Some(Act::Drop) } else if more { self.wave(&s) } else { None }
            }
            Pose::Fist => {
                if t - self.since >= 100 { self.fist = Some(t) }
                (!holding && within(self.open)).then_some(Act::Grab)
            }
            Pose::Two if more && !self.told && t - self.since >= 700 => { self.told = true; Some(Act::Two) }
            _ => None,
        };
        if let Some(a) = act {
            (self.open, self.fist, self.past) = (None, None, None);
            self.path.clear();
            self.quiet = t + if matches!(a, Act::Two) { 300 } else { 1000 };
        }
        act
    }

    /// Whether closing the hand now would grab.
    pub fn ready(&self, t: u64) -> bool { t >= self.quiet && self.open.is_some_and(|o| t - o <= TURN) }

    fn wave(&self, s: &Seen) -> Option<Act> {
        // A hand that only comes into the picture is not a wave.
        let (_, x, y) = *self.path.iter().find(|p| p.0 - self.first >= 250)?;
        let (dx, dy) = (s.x - x, s.y - y);
        // The picture is not mirrored, so the person's left is its right.
        (dx.abs() > (1.5 * s.size).max(0.22) && dy.abs() < dx.abs() / 2.).then_some(if dx > 0. { Act::Left } else { Act::Right })
    }
}
