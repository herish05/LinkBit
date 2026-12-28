//! Grab on one device, drop on another, by hand. The webcam is on only while
//! another device holds something, unless the user also wants to grab here.
//! Its pictures are read in memory and thrown away.

use crate::shell::name;
use mdlink_core::node::Event;
use mdlink_core::transfer::State as Going;
use mdlink_core::wire::HOLD_SECONDS;
use mdlink_core::Node;
use mdlink_hand::eye::{Eye, Picture};
use mdlink_hand::gesture::{curl, seen, Act, Machine, Pose, CLOSE};
use serde::Serialize;
use std::sync::{Arc, Condvar, Mutex};
use std::time::{Duration, Instant};
use tauri::{AppHandle, Emitter, Manager, State};

/// What the page shows. It holds points of the hand, never a picture.
#[derive(Clone, Default, Serialize)]
pub struct View {
    /// "off", "ready", "looking", "grabbed", "taken", "dropping", "landed", "wave", "two" or "error"
    phase: &'static str,
    detail: String,
    /// The device that holds something, while it does.
    holder: String,
    what: String,
    pose: &'static str,
    /// From 0, open, to 1, closed.
    curl: f32,
    /// The hand is too close to fit in the picture.
    near: bool,
    /// What was grabbed or has landed, small, as an address of its own data.
    thumb: String,
    /// How long the message stays, in milliseconds.
    stays: u64,
    /// Fractions of the picture, mirrored like a mirror.
    points: Vec<[f32; 2]>,
}

struct Hold { from: String, name: String, id: u64, what: String, until: Instant }

#[derive(Default)]
struct Inner {
    hold: Option<Hold>,
    practice: Option<Instant>,
    /// A hand is in front of another device, so the webcam gets ready until then.
    near: Option<Instant>,
    /// The request that brings what was dropped here.
    landing: Option<u64>,
    view: View,
    /// When the last message goes away.
    ends: Option<Instant>,
    /// Counts shown messages, so an old timer does not close a newer one.
    turn: u64,
}

#[derive(Default)]
pub struct Hands { inner: Mutex<Inner>, wake: Condvar }

/// How long the webcam stays ready after a hand was seen elsewhere, and how often that is told.
const NEAR: Duration = Duration::from_secs(6);
const TELL: Duration = Duration::from_secs(3);
/// A phone beside this computer sees the same hand. It goes first, because it was reached for.
const PHONE_FIRST: Duration = Duration::from_millis(400);

#[derive(Clone, Copy, PartialEq)]
enum Need { Nothing, Practice, Drop, Watch, Warm }

impl Hands {
    fn need(&self, node: &Node) -> Need {
        let s = node.settings();
        let mut i = self.inner.lock().unwrap();
        if i.hold.as_ref().is_some_and(|h| h.until < Instant::now()) { i.hold = None }
        if i.practice.is_some_and(|p| p < Instant::now()) { i.practice = None }
        if i.practice.is_some() { return Need::Practice }
        if !s.hand { return Need::Nothing }
        if i.hold.is_some() { return Need::Drop }
        let near = i.near.is_some_and(|n| n > Instant::now());
        drop(i);
        // With nobody to give it to, there is no reason to look.
        if s.hand_watch && node.snapshot().is_ok_and(|s| s.devices.iter().any(|d| !d.links.is_empty())) { Need::Watch } else if near { Need::Warm } else { Need::Nothing }
    }
}

#[tauri::command]
pub fn hand_state(hands: State<'_, Arc<Hands>>) -> View { hands.inner.lock().unwrap().view.clone() }

/// Shows how the hand is read, without doing anything. Ends by itself unless repeated.
#[tauri::command]
pub fn hand_practice(hands: State<'_, Arc<Hands>>, on: bool) {
    hands.inner.lock().unwrap().practice = on.then(|| Instant::now() + Duration::from_secs(40));
    hands.wake.notify_all();
}

fn show(app: &AppHandle, f: impl FnOnce(&mut View)) {
    let hands = app.state::<Arc<Hands>>();
    let mut i = hands.inner.lock().unwrap();
    f(&mut i.view);
    let v = i.view.clone();
    drop(i);
    let _ = app.emit("hand", v);
}

/// Shows a message over the other windows, and takes it away after `keep`.
fn say(app: &AppHandle, phase: &'static str, detail: impl Into<String>, keep: Duration) {
    show(app, |v| {
        // The hint before a grab has nothing to show yet.
        if matches!(phase, "ready" | "looking" | "error") { v.thumb.clear() }
        v.phase = phase; v.detail = detail.into(); v.stays = keep.as_millis() as u64;
    });
    overlay(app, true);
    // It was made unseen, or was out of the way of a screen picture.
    if let Some(w) = app.get_webview_window("hand") {
        let _ = w.show();
        // Only after it was shown: the window library ends the app when it is asked this for a new unseen window.
        let _ = w.set_ignore_cursor_events(true);
    }
    let hands = app.state::<Arc<Hands>>().inner().clone();
    let turn = { let mut i = hands.inner.lock().unwrap(); i.turn += 1; i.ends = Some(Instant::now() + keep); i.turn };
    let app = app.clone();
    std::thread::spawn(move || {
        std::thread::sleep(keep);
        if hands.inner.lock().unwrap().turn != turn { return }
        show(&app, |v| { v.phase = "off"; v.detail.clear(); });
        // Time for the page to fade.
        std::thread::sleep(Duration::from_millis(500));
        let i = hands.inner.lock().unwrap();
        // It may be needed again in a moment. Then it goes together with the camera.
        let (mine, soon) = (i.turn == turn, i.near.is_some_and(|n| n > Instant::now()));
        drop(i);
        if mine { if let Some(w) = app.get_webview_window("hand") { let _ = if soon { w.hide() } else { w.destroy() }; } }
    });
}

/// Nothing is expected any more, so the unseen window goes too.
fn tidy(app: &AppHandle, hands: &Hands) {
    let i = hands.inner.lock().unwrap();
    // A message that still shows, or fades, takes the window with it.
    let busy = i.view.phase != "off" || i.ends.is_some_and(|e| e + Duration::from_millis(700) > Instant::now());
    drop(i);
    if !busy { if let Some(w) = app.get_webview_window("hand") { let _ = w.destroy(); } }
}

/// While an open hand is ready to grab, this tells so. Called for every picture, so it only
/// does something when the message has to appear or to stay.
fn hint(app: &AppHandle, hands: &Hands) {
    let now = Instant::now();
    let i = hands.inner.lock().unwrap();
    let more = match i.view.phase { "off" => true, "ready" => i.ends.is_none_or(|e| e < now + Duration::from_millis(500)), _ => false };
    drop(i);
    if more { say(app, "ready", "", Duration::from_millis(1100)); }
}

/// A small copy for the message.
fn small(p: &std::path::Path) -> String {
    use base64::Engine;
    let go = || {
        let p = crate::picture::unpack(&std::fs::read(p).ok()?)?;
        let mut out = std::io::Cursor::new(vec![]);
        image::DynamicImage::from(p).thumbnail(360, 360).to_rgb8().write_to(&mut out, image::ImageFormat::Jpeg).ok()?;
        Some(format!("data:image/jpeg;base64,{}", base64::engine::general_purpose::STANDARD.encode(out.into_inner())))
    };
    go().unwrap_or_default()
}

/// A small see-through window that never takes clicks or the keyboard. Making it takes about
/// half a second, so it is made unseen as soon as a grab is likely.
fn overlay(app: &AppHandle, seen: bool) {
    static MAKING: Mutex<()> = Mutex::new(());
    let _one = MAKING.lock().unwrap_or_else(|e| e.into_inner());
    if app.get_webview_window("hand").is_some() { return }
    let (w, h) = (460.0, 320.0);
    let mut b = tauri::WebviewWindowBuilder::new(app, "hand", tauri::WebviewUrl::App("index.html?view=hand".into()))
        .title("LinkBit hand").inner_size(w, h).decorations(false).transparent(true).shadow(false).always_on_top(true)
        .skip_taskbar(true).focused(false).visible(seen).resizable(false).visible_on_all_workspaces(true);
    if let Ok(Some(m)) = app.primary_monitor() {
        let (s, p, k) = (m.size(), m.position(), m.scale_factor());
        b = b.position(f64::from(p.x) / k + (f64::from(s.width) / k - w) / 2., f64::from(p.y) / k + f64::from(s.height) / k - h - 56.);
    }
    if let Err(e) = b.build() { eprintln!("no hand message: {e}") }
}

/// Follows what other devices hold and what lands here.
pub fn event(app: &AppHandle, node: &Arc<Node>, e: &Event) {
    let Some(hands) = app.try_state::<Arc<Hands>>() else { return };
    match e {
        Event::HandHold { from, id: 0, .. } => {
            let mut i = hands.inner.lock().unwrap();
            if i.hold.as_ref().is_none_or(|h| h.from != *from) { return }
            i.hold = None;
            drop(i);
            show(app, |v| v.holder.clear());
            say(app, "off", "", Duration::ZERO);
        }
        Event::HandHold { from, id, what } if node.settings().hand => {
            let who = node.snapshot().ok().and_then(|s| s.devices.iter().find(|d| d.device.info.id == *from).map(|d| name(d).to_owned())).unwrap_or_default();
            let keep = Duration::from_secs(HOLD_SECONDS);
            hands.inner.lock().unwrap().hold = Some(Hold { from: from.clone(), name: who.clone(), id: *id, what: what.clone(), until: Instant::now() + keep });
            hands.wake.notify_all();
            show(app, |v| { v.holder = who; v.what = what.clone(); });
            say(app, "looking", "", keep);
        }
        Event::HandNear { .. } if node.settings().hand => {
            hands.inner.lock().unwrap().near = Some(Instant::now() + NEAR);
            hands.wake.notify_all();
            let app = app.clone();
            std::thread::spawn(move || overlay(&app, false));
        }
        Event::HandTaken { by } if node.settings().hand => {
            let who = node.snapshot().ok().and_then(|s| s.devices.iter().find(|d| d.device.info.id == *by).map(|d| name(d).to_owned())).unwrap_or_default();
            say(app, "taken", who, Duration::from_millis(2200));
        }
        Event::Transfer { transfer: t } if !t.outgoing && t.pull.is_some() && matches!(t.state, Going::Done | Going::Failed | Going::Cancelled) => {
            {
                let mut i = hands.inner.lock().unwrap();
                if i.landing != t.pull { return }
                i.landing = None;
            }
            match &t.path {
                Some(p) if t.state == Going::Done => {
                    let thumb = small(p.as_ref());
                    show(app, |v| v.thumb = thumb);
                    say(app, "landed", t.name.clone(), Duration::from_millis(2200));
                    // The picture is seen to arrive before its window covers the message.
                    let (app, p) = (app.clone(), p.clone());
                    std::thread::spawn(move || { std::thread::sleep(Duration::from_millis(250)); let _ = crate::open_path(app, p); });
                }
                _ => say(app, "error", "It did not arrive. Grab it again.", Duration::from_secs(4)),
            }
        }
        Event::Notice { code, message } if code == "PULL_FAILED" && hands.inner.lock().unwrap().landing.take().is_some() => say(app, "error", message.clone(), Duration::from_secs(4)),
        _ => {}
    }
}

pub fn start(app: &AppHandle, node: &Arc<Node>) {
    let hands = Arc::new(Hands::default());
    hands.inner.lock().unwrap().view.phase = "off";
    app.manage(hands.clone());
    let (app, node) = (app.clone(), node.clone());
    std::thread::spawn(move || {
        let (mut eye, mut told) = (None, String::new());
        loop {
            let need = hands.need(&node);
            if need == Need::Nothing {
                tidy(&app, &hands);
                // Loading takes a moment, so it is done before the first thing is held.
                if !node.settings().hand { eye = None } else if eye.is_none() { eye = Eye::new().ok() }
                let on = node.settings().hand;
                let i = hands.inner.lock().unwrap();
                // Something may have come while the reader was loading.
                if i.practice.is_none() && !(on && (i.hold.is_some() || i.near.is_some_and(|n| n > Instant::now()))) { drop(hands.wake.wait_timeout(i, Duration::from_secs(1))) }
                continue;
            }
            match look(&app, &node, &hands, &mut eye) {
                Ok(()) => told.clear(),
                Err(e) => {
                    // Another program may have the camera, or the screen is locked. It is tried again a little
                    // later. While only watching that can take hours, so it is said once.
                    if need == Need::Practice { show(&app, |v| { v.phase = "error"; v.detail.clone_from(&e); }) }
                    else if need != Need::Warm && told != e { say(&app, "error", e.clone(), Duration::from_secs(4)) }
                    if need != Need::Warm { told = e }
                    // Something new, like a grab, is tried at once.
                    let i = hands.inner.lock().unwrap();
                    drop(hands.wake.wait_timeout(i, Duration::from_secs(match need { Need::Watch => 10, Need::Drop | Need::Warm => 1, _ => 4 })));
                }
            }
            show(&app, |v| { v.points.clear(); v.pose = ""; });
        }
    });
}

fn look(app: &AppHandle, node: &Arc<Node>, hands: &Hands, eye: &mut Option<Eye>) -> Result<(), String> {
    let mut cam = Camera::open()?;
    if eye.is_none() { *eye = Some(Eye::new().map_err(|e| format!("The hand reader could not start: {e}"))?) }
    let eye = eye.as_mut().ok_or("The hand reader could not start.")?;
    // After an error, say again what can be done.
    let left = hands.inner.lock().unwrap().hold.as_ref().map(|h| h.until.saturating_duration_since(Instant::now()));
    if hands.inner.lock().unwrap().view.phase == "error" {
        match (hands.need(node), left) { (Need::Drop, Some(t)) => say(app, "looking", "", t), _ => show(app, |v| v.phase = "off") }
    }
    let (start, mut m) = (Instant::now(), Machine::default());
    let (mut next, mut full, mut before, mut tried, mut tell) = (start, start, vec![], false, start);
    loop {
        let need = hands.need(node);
        // What was practised is over, or it would look as if something were still held.
        if tried && need != Need::Practice { show(app, |v| v.phase = "off") }
        tried = need == Need::Practice;
        if need == Need::Nothing { return Ok(()) }
        // Every picture is taken from the camera, so the next one is never an old one.
        let Some((w, h, rgb)) = cam.next(Instant::now() >= next)? else { continue };
        let now = Instant::now();
        // In a still room there is nothing to find. This keeps the computer cool.
        let small: Vec<i32> = (0..24 * 18).map(|k| i32::from(rgb[((k / 24 * h / 18 * w) + (k % 24) * w / 24) * 3 + 1])).collect();
        let still = before.len() == small.len() && small.iter().zip(&before).map(|(a, b): (&i32, &i32)| (a - b).abs()).sum::<i32>() < 3 * small.len() as i32;
        let hand = if still && !eye.following() && now < full { None } else {
            // Compared with the last one that was read, or a slow hand would never seem to move.
            before = small;
            full = now + Duration::from_millis(if need == Need::Drop { 300 } else { 1000 });
            eye.look(&Picture { w, h, rgb: &rgb }).map_err(|e| format!("The hand could not be read: {e}"))?
        };
        let s = hand.as_ref().map(|h| seen(h, w));
        // With a hand, nearly every picture of the camera is read: a quick close has only a few.
        next = if hand.is_some() || matches!(need, Need::Drop | Need::Warm) { Instant::now() + Duration::from_millis(8) } else { now + Duration::from_millis(130) };
        show(app, |v| {
            v.points = hand.as_ref().map(|h2| h2.at.iter().map(|p| [1. - p[0] / w as f32, p[1] / h as f32]).collect()).unwrap_or_default();
            v.curl = hand.as_ref().map_or(0., |h| curl(&h.reach));
            v.near = s.is_some_and(|s| s.size > CLOSE);
            v.pose = match s.map(|s| s.pose) { Some(Pose::Open) => "open", Some(Pose::Fist) => "fist", Some(Pose::Two) => "two", Some(Pose::Other) => "other", None => "" };
        });
        // Nothing is held yet; the hand is only followed.
        if need == Need::Warm { continue }
        let practice = need == Need::Practice;
        // In practice a grab can be dropped again, so the whole movement can be tried.
        let holding = need == Need::Drop || practice && hands.inner.lock().unwrap().view.phase == "grabbed";
        let more = practice || node.settings().hand_more && need == Need::Watch;
        let t = start.elapsed().as_millis() as u64;
        let act = m.step(t, s, holding, more);
        if act.is_none() && need == Need::Watch && s.is_some() && m.ready(t) {
            hint(app, hands);
            if now >= tell { tell = now + TELL; let node = node.clone(); tauri::async_runtime::spawn(async move { node.hand_near().await }); }
        }
        let Some(act) = act else { continue };
        if practice {
            show(app, |v| v.phase = match act { Act::Grab => "grabbed", Act::Drop => "landed", Act::Two => "two", Act::Left | Act::Right => "wave" });
            continue;
        }
        match act {
            Act::Grab => grab(app, node, hands),
            Act::Drop => take(app, node, hands),
            // As with a finger on glass: a hand that goes left brings the next page.
            Act::Left | Act::Right => if crate::pointer::press(if act == Act::Left { enigo::Key::RightArrow } else { enigo::Key::LeftArrow }) {
                say(app, "wave", if act == Act::Left { "Next" } else { "Back" }, Duration::from_millis(900));
            },
            Act::Two => if crate::pointer::press(enigo::Key::MediaPlayPause) { say(app, "two", "Pause or play", Duration::from_millis(1200)); },
        }
    }
}

fn grab(app: &AppHandle, node: &Arc<Node>, hands: &Hands) {
    let seen = Instant::now();
    // Our own message must not be on the picture.
    if let Some(w) = app.get_webview_window("hand") { let _ = w.hide(); std::thread::sleep(Duration::from_millis(80)); }
    let r = screen().and_then(|p| save(app, p));
    match r {
        Ok(path) => {
            hands.inner.lock().unwrap().hold = None;
            let thumb = small(&path);
            show(app, |v| v.thumb = thumb);
            say(app, "grabbed", "Open your hand at your phone.", Duration::from_secs(HOLD_SECONDS));
            let (app, node) = (app.clone(), node.clone());
            tauri::async_runtime::spawn(async move {
                // Saving the picture took a part of this time already.
                let _ = tauri::async_runtime::spawn_blocking(move || std::thread::sleep(PHONE_FIRST.saturating_sub(seen.elapsed()))).await;
                if app.state::<Arc<Hands>>().inner.lock().unwrap().hold.is_some() { return }
                if node.grab(path, "picture").await == 0 { say(&app, "error", "No device is connected.", Duration::from_secs(4)); }
            });
        }
        Err(e) => say(app, "error", e, Duration::from_secs(5)),
    }
}

fn take(app: &AppHandle, node: &Arc<Node>, hands: &Hands) {
    let Some(h) = hands.inner.lock().unwrap().hold.take() else { return };
    say(app, "dropping", h.name.clone(), Duration::from_secs(20));
    show(app, |v| { v.holder.clear(); v.what.clone_from(&h.what); });
    // Locked until the number is known, because a small picture can arrive at once.
    let mut i = hands.inner.lock().unwrap();
    let r = tauri::async_runtime::block_on(node.take(&h.from, h.id));
    i.landing = r.as_ref().ok().copied();
    drop(i);
    if let Err(e) = r { say(app, "error", e.to_string(), Duration::from_secs(4)); }
}

fn save(app: &AppHandle, p: image::RgbaImage) -> Result<std::path::PathBuf, String> {
    let bad = |e: &dyn std::fmt::Display| format!("The picture could not be saved: {e}");
    let root = app.path().app_data_dir().map_err(|e| bad(&e))?.join("hand");
    // Only the last hour is kept; what was dropped has its own copy.
    for d in std::fs::read_dir(&root).into_iter().flatten().flatten() {
        if d.metadata().and_then(|m| m.modified()).is_ok_and(|t| t.elapsed().is_ok_and(|a| a.as_secs() > 3600)) { let _ = std::fs::remove_dir_all(d.path()); }
    }
    let data = crate::picture::pack(p).ok_or_else(|| bad(&"it is empty"))?;
    let dir = root.join(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap_or_default().as_millis().to_string());
    std::fs::create_dir_all(&dir).map_err(|e| bad(&e))?;
    let f = dir.join(if data.starts_with(b"\x89PNG") { "Computer screen.png" } else { "Computer screen.jpg" });
    std::fs::write(&f, data).map_err(|e| bad(&e))?;
    Ok(f)
}

/// The window in use, or the whole screen when there is none.
#[cfg(target_os = "linux")]
fn screen() -> Result<image::RgbaImage, String> {
    use x11rb::connection::Connection;
    use x11rb::protocol::xproto::{AtomEnum, ConnectionExt, ImageFormat};
    if std::env::var("XDG_SESSION_TYPE").is_ok_and(|t| t == "wayland") { return Err("Grabbing the screen does not work on Wayland yet.".into()) }
    let go = || -> Result<image::RgbaImage, Box<dyn std::error::Error>> {
        let (c, n) = x11rb::connect(None)?;
        let s = &c.setup().roots[n];
        let (sw, sh) = (i32::from(s.width_in_pixels), i32::from(s.height_in_pixels));
        let window = || -> Result<(i32, i32, i32, i32), Box<dyn std::error::Error>> {
            let atom = c.intern_atom(true, b"_NET_ACTIVE_WINDOW")?.reply()?.atom;
            let p = c.get_property(false, s.root, atom, AtomEnum::WINDOW, 0, 1)?.reply()?;
            let w = p.value32().and_then(|mut v| v.next()).filter(|w| *w != 0).ok_or("no window")?;
            let g = c.get_geometry(w)?.reply()?;
            let o = c.translate_coordinates(w, s.root, 0, 0)?.reply()?;
            Ok((o.dst_x.into(), o.dst_y.into(), g.width.into(), g.height.into()))
        };
        let (x, y, w, h) = window().unwrap_or((0, 0, sw, sh));
        let (x0, y0, x1, y1) = (x.max(0), y.max(0), (x + w).min(sw), (y + h).min(sh));
        let (x, y, w, h) = if x1 - x0 < 40 || y1 - y0 < 40 { (0, 0, sw, sh) } else { (x0, y0, x1 - x0, y1 - y0) };
        let i = c.get_image(ImageFormat::Z_PIXMAP, s.root, x as i16, y as i16, w as u16, h as u16, !0)?.reply()?;
        if i.data.len() != (w * h * 4) as usize { return Err("this screen has unusual colours".into()) }
        let mut d = i.data;
        for p in d.as_chunks_mut::<4>().0 { p.swap(0, 2); p[3] = 255; }
        image::RgbaImage::from_raw(w as u32, h as u32, d).ok_or_else(|| "empty".into())
    };
    go().map_err(|e| format!("The screen could not be read: {e}"))
}

#[cfg(not(target_os = "linux"))]
fn screen() -> Result<image::RgbaImage, String> { Err("Grabbing the screen works only on Linux so far.".into()) }

/// For tests on a computer without a hand in front of it: shows the pictures named in
/// LINKBIT_PICTURES, as "open 800,fist 600" in milliseconds, and then an empty room.
#[cfg(feature = "fake-camera")]
struct Camera { start: Instant, show: Vec<(Vec<u8>, u64)> }

#[cfg(feature = "fake-camera")]
impl Camera {
    fn open() -> Result<Camera, String> {
        let list = std::env::var("LINKBIT_PICTURES").map_err(|_| "No camera was found.")?;
        let show = list.split(',').map(|p| {
            let (name, ms) = p.split_once(' ').unwrap();
            let i = image::open(format!("{}/../../../native/hand/pictures/{name}.jpg", env!("CARGO_MANIFEST_DIR"))).unwrap().resize(640, 480, image::imageops::Triangle).into_rgb8();
            let mut room = image::RgbImage::from_pixel(640, 480, image::Rgb([90; 3]));
            image::imageops::overlay(&mut room, &i, (640 - i64::from(i.width())) / 2, (480 - i64::from(i.height())) / 2);
            (room.into_raw(), ms.parse().unwrap())
        }).collect();
        Ok(Camera { start: Instant::now(), show })
    }
    fn next(&mut self, wanted: bool) -> Result<Option<(usize, usize, Vec<u8>)>, String> {
        std::thread::sleep(Duration::from_millis(33));
        let mut t = self.start.elapsed().as_millis() as u64;
        for (p, ms) in &self.show { if t < *ms { return Ok(wanted.then(|| (640, 480, p.clone()))) } t -= ms; }
        Ok(wanted.then(|| (640, 480, vec![90; 640 * 480 * 3])))
    }
}

#[cfg(all(target_os = "linux", not(feature = "fake-camera")))]
struct Camera { cam: rscam::Camera, jpeg: bool }

#[cfg(all(target_os = "linux", not(feature = "fake-camera")))]
impl Camera {
    fn open() -> Result<Camera, String> {
        let mut why = "No camera was found.".to_owned();
        for n in 0..10 {
            let path = format!("/dev/video{n}");
            if !std::path::Path::new(&path).exists() { continue }
            for jpeg in [false, true] {
                let r = rscam::new(&path).and_then(|mut cam| {
                    cam.start(&rscam::Config { interval: (1, 30), resolution: (640, 480), format: if jpeg { b"MJPG" } else { b"YUYV" }, ..Default::default() })
                        .map_err(|e| match e { rscam::Error::Io(e) => e, e => std::io::Error::other(e.to_string()) })?;
                    Ok(cam)
                });
                match r {
                    Ok(cam) => return Ok(Camera { cam, jpeg }),
                    Err(e) if e.kind() == std::io::ErrorKind::PermissionDenied => why = "This computer does not let LinkBit use the camera right now.".into(),
                    Err(e) if e.raw_os_error() == Some(16) => why = "Another program is using the camera.".into(),
                    Err(_) => {}
                }
            }
        }
        Err(why)
    }

    /// Waits for the next picture. It is unpacked only when it is `wanted`.
    fn next(&mut self, wanted: bool) -> Result<Option<(usize, usize, Vec<u8>)>, String> {
        let f = self.cam.capture().map_err(|_| "The camera stopped.")?;
        if !wanted { return Ok(None) }
        let (w, h) = (f.resolution.0 as usize, f.resolution.1 as usize);
        if self.jpeg {
            // A damaged picture now and then is normal; the next one will do.
            return Ok(image::load_from_memory_with_format(&f, image::ImageFormat::Jpeg).ok().map(|i| (w, h, i.into_rgb8().into_raw())).filter(|i| i.2.len() == w * h * 3));
        }
        if f.len() < w * h * 2 { return Ok(None) }
        let mut out = Vec::with_capacity(w * h * 3);
        for q in f[..w * h * 2].as_chunks::<4>().0 {
            let (u, v) = (f32::from(q[1]) - 128., f32::from(q[3]) - 128.);
            for y in [q[0], q[2]] {
                let y = f32::from(y);
                out.extend([y + 1.402 * v, y - 0.344 * u - 0.714 * v, y + 1.772 * u].map(|c| c.clamp(0., 255.) as u8));
            }
        }
        Ok(Some((w, h, out)))
    }
}

#[cfg(not(any(target_os = "linux", feature = "fake-camera")))]
struct Camera;

#[cfg(not(any(target_os = "linux", feature = "fake-camera")))]
impl Camera {
    fn open() -> Result<Camera, String> { Err("Hand gestures work only on Linux so far.".into()) }
    fn next(&mut self, _: bool) -> Result<Option<(usize, usize, Vec<u8>)>, String> { Err(String::new()) }
}

#[cfg(all(test, target_os = "linux", not(feature = "fake-camera")))]
mod tests {
    use super::*;

    /// Turns the webcam on for two seconds. Run: cargo test -p linkbit webcam -- --ignored --nocapture
    #[test]
    #[ignore]
    fn webcam() {
        let t = Instant::now();
        let mut c = Camera::open().unwrap();
        let open = t.elapsed();
        while c.next(true).unwrap().is_none() {}
        println!("open {open:?}, first picture after {:?}", t.elapsed());
        let (start, mut n, mut light) = (Instant::now(), 0, 0u64);
        while start.elapsed() < Duration::from_secs(2) {
            if let Some((w, h, p)) = c.next(true).unwrap() { assert_eq!(p.len(), w * h * 3); n += 1; light = p.iter().map(|v| u64::from(*v)).sum::<u64>() / p.len() as u64; }
        }
        println!("{n} pictures in 2 s, {} kind, brightness {light}", if c.jpeg { "JPEG" } else { "YUYV" });
        assert!(n > 10);
    }

    #[test]
    #[ignore]
    fn reads_the_window_in_front() {
        let p = screen().unwrap();
        println!("{}x{}", p.width(), p.height());
        assert!(p.width() >= 40 && p.pixels().all(|p| p.0[3] == 255));
    }
}
