//! The phone as touchpad and keyboard. The engine has already checked that the
//! owner allowed the phone; this only turns its messages into input.

use enigo::{Axis, Button, Coordinate, Direction, Enigo, InputResult, Key, Keyboard, Mouse, Settings};
use mdlink_core::Node;
use std::sync::mpsc;

/// Finger travel, in pixels, for one step of a mouse wheel.
const STEP: f32 = 36.0;

/// Wayland lets no program move the mouse without asking every time, so there
/// nothing is installed and the phone says that it does not work.
fn possible() -> bool {
    cfg!(windows) || (std::env::var_os("DISPLAY").is_some() && std::env::var("XDG_SESSION_TYPE").map_or(true, |t| t != "wayland"))
}

#[derive(Debug, PartialEq)]
struct Do { action: String, dx: f32, dy: f32, text: String }

pub fn install(node: &Node) {
    if !possible() { return }
    let (tx, rx) = mpsc::channel::<Do>();
    // Input can wait for the display, so it has its own thread.
    std::thread::spawn(move || {
        let mut hand = None;
        while let Ok(d) = rx.recv() {
            if hand.is_none() {
                match Enigo::new(&Settings::default()) {
                    Ok(e) => hand = Some(Hand { e, held: false, rest: (0.0, 0.0), wheel: (0.0, 0.0) }),
                    Err(e) => { eprintln!("no control of the mouse: {e}"); continue }
                }
            }
            // A broken display connection is opened afresh for the next action.
            if hand.as_mut().is_some_and(|h| h.run(&d).is_err()) { hand = None }
        }
    });
    node.on_pointer(move |_, action, dx, dy, text| {
        let _ = tx.send(Do { action: action.into(), dx, dy, text: text.into() });
    });
}

/// Presses one key, for hand gestures. False where programs may not type.
pub fn press(key: Key) -> bool {
    possible() && Enigo::new(&Settings::default()).is_ok_and(|mut e| e.key(key, Direction::Click).is_ok())
}

struct Hand {
    e: Enigo,
    held: bool,
    /// Parts of a pixel or a wheel step, kept so slow movement is not lost.
    rest: (f32, f32),
    wheel: (f32, f32),
}

/// Takes the whole steps out of `v`.
fn whole(v: &mut f32, unit: f32) -> i32 {
    let n = (*v / unit).trunc();
    *v -= n * unit;
    n as i32
}

impl Hand {
    fn run(&mut self, d: &Do) -> InputResult<()> {
        // No finger moves further than this at once.
        let (dx, dy) = (d.dx.clamp(-4000.0, 4000.0), d.dy.clamp(-4000.0, 4000.0));
        match d.action.as_str() {
            "move" => {
                self.rest.0 += dx;
                self.rest.1 += dy;
                let (x, y) = (whole(&mut self.rest.0, 1.0), whole(&mut self.rest.1, 1.0));
                if (x, y) != (0, 0) { self.e.move_mouse(x, y, Coordinate::Rel)?; }
            }
            "scroll" => {
                self.wheel.0 += dx;
                self.wheel.1 += dy;
                let (x, y) = (whole(&mut self.wheel.0, STEP), whole(&mut self.wheel.1, STEP));
                if y != 0 { self.e.scroll(y, Axis::Vertical)?; }
                if x != 0 { self.e.scroll(x, Axis::Horizontal)?; }
            }
            "down" => { self.held = true; self.e.button(Button::Left, Direction::Press)?; }
            "up" | "stop" => if std::mem::take(&mut self.held) { self.e.button(Button::Left, Direction::Release)?; },
            "click" => self.e.button(Button::Left, Direction::Click)?,
            "right" => self.e.button(Button::Right, Direction::Click)?,
            "text" => self.e.text(&d.text)?,
            "key" => if let Some((mods, key)) = keys(&d.text) {
                let mut r = Ok(());
                let mut down = vec![];
                for m in mods { down.push(m); r = r.and(self.e.key(m, Direction::Press)); }
                r = r.and_then(|_| self.e.key(key, Direction::Click));
                // Released whatever happened, or the keyboard would stay in Ctrl.
                for m in down.into_iter().rev() { r = r.and(self.e.key(m, Direction::Release)); }
                r?;
            },
            _ => {}
        }
        Ok(())
    }
}

/// "ctrl+shift+t" as modifiers and a key.
fn keys(s: &str) -> Option<(Vec<Key>, Key)> {
    let mut parts: Vec<&str> = s.split('+').collect();
    let last = parts.pop()?;
    let mods = parts.into_iter().map(|p| Some(match p {
        "ctrl" => Key::Control, "shift" => Key::Shift, "alt" => Key::Alt, "meta" => Key::Meta, _ => return None,
    })).collect::<Option<Vec<_>>>()?;
    let mut one = last.chars();
    Some((mods, match last {
        "enter" => Key::Return, "backspace" => Key::Backspace, "delete" => Key::Delete, "tab" => Key::Tab, "escape" => Key::Escape, "space" => Key::Space,
        "left" => Key::LeftArrow, "right" => Key::RightArrow, "up" => Key::UpArrow, "down" => Key::DownArrow,
        "pageup" => Key::PageUp, "pagedown" => Key::PageDown, "home" => Key::Home, "end" => Key::End, "f5" => Key::F5, "f11" => Key::F11,
        "louder" => Key::VolumeUp, "quieter" => Key::VolumeDown, "mute" => Key::VolumeMute,
        _ => match (one.next(), one.next()) { (Some(c), None) => Key::Unicode(c), _ => return None },
    }))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_keys() {
        assert_eq!(keys("ctrl+shift+t"), Some((vec![Key::Control, Key::Shift], Key::Unicode('t'))));
        assert_eq!(keys("pagedown"), Some((vec![], Key::PageDown)));
        for bad in ["", "ctrl+", "hyper+x", "nonsense"] { assert_eq!(keys(bad), None, "{bad}"); }
    }

    #[test]
    fn slow_movement_adds_up() {
        let mut v = 0.0;
        let moved: i32 = (0..10).map(|_| { v += 0.4; whole(&mut v, 1.0) }).sum();
        assert!((3..=4).contains(&moved));
        v = -1.5;
        assert_eq!(whole(&mut v, 1.0), -1);
        assert_eq!(v, -0.5);
    }
}
