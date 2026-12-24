//! What makes the app part of the desktop: tray icon, system notifications,
//! low battery warnings and clipboard sharing. All of it also works while the
//! window is closed.

use crate::picture;
use mdlink_core::node::{DeviceView, Event};
use mdlink_core::transfer::State;
use mdlink_core::wire::Note;
use mdlink_core::Node;
use std::collections::{HashMap, HashSet};
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tauri::menu::{Menu, MenuItem};
use tauri::tray::TrayIconBuilder;
use tauri::{AppHandle, Emitter, Manager};
use tauri_plugin_clipboard_manager::ClipboardExt;

/// What came from, or already went to, a phone. It is not sent again.
#[derive(Default)]
pub struct LastClip {
    pub text: Mutex<String>,
    pub picture: Mutex<u64>,
}

pub fn show(app: &AppHandle) {
    if let Some(w) = app.get_webview_window("main") {
        let _ = w.show();
        let _ = w.unminimize();
        let _ = w.set_focus();
    }
}

/// Opens the window on a page. The page listens for "open".
fn show_page(app: &AppHandle, page: &str) {
    show(app);
    let _ = app.emit("open", page);
}

fn in_front(app: &AppHandle) -> bool {
    app.get_webview_window("main").is_some_and(|w| w.is_visible().unwrap_or(false) && w.is_focused().unwrap_or(false))
}

pub fn tray(app: &AppHandle) -> tauri::Result<()> {
    let open = MenuItem::with_id(app, "open", "Open LinkBit", true, None::<&str>)?;
    let quit = MenuItem::with_id(app, "quit", "Quit", true, None::<&str>)?;
    let mut t = TrayIconBuilder::with_id("main").tooltip("LinkBit").menu(&Menu::with_items(app, &[&open, &quit])?)
        .on_menu_event(|app, e| match e.id().as_ref() {
            "open" => show(app),
            "quit" => app.exit(0),
            _ => {}
        })
        .on_tray_icon_event(|t, e| {
            if let tauri::tray::TrayIconEvent::DoubleClick { .. } = e { show(t.app_handle()) }
        });
    if let Some(i) = app.default_window_icon() { t = t.icon(i.clone()); }
    t.build(app)?;
    Ok(())
}

/// The first time the window is closed, say where the app went.
pub fn explain_closing(app: &AppHandle) {
    let Ok(dir) = app.path().app_data_dir() else { return };
    if std::fs::OpenOptions::new().write(true).create_new(true).open(dir.join("closing-explained")).is_ok() {
        notify(number("closing"), "LinkBit is still connected", "Find it in the tray, or open it again from the menu. You can change this in Settings.", None, &[], 10, |_| {});
    }
}

/// Bodies may be shown as markup.
fn plain(s: &str) -> String {
    let s: String = s.chars().take(300).collect();
    if cfg!(windows) { s } else { s.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;") }
}

/// Shows a system notification. `done` gets the pressed button; "default" is a click on the notification itself.
fn notify(id: u32, title: &str, body: &str, icon: Option<&str>, buttons: &[(String, String)], seconds: u32, done: impl FnOnce(&str) + Send + 'static) {
    let mut n = notify_rust::Notification::new();
    n.appname("LinkBit").summary(title).body(&plain(body)).timeout(Duration::from_secs(seconds.into()));
    #[cfg(target_os = "linux")]
    {
        n.id(id).icon(icon.unwrap_or("linkbit")).action("default", "Open");
        n.hint(notify_rust::Hint::DesktopEntry("LinkBit".into()));
        for (k, t) in buttons { n.action(k, t); }
    }
    #[cfg(not(target_os = "linux"))]
    let _ = (id, icon, buttons);
    // Waiting for the click blocks, so each notification has a thread until it closes.
    std::thread::spawn(move || {
        let shown = n.show();
        #[cfg(target_os = "linux")]
        if let Ok(h) = shown { h.wait_for_action(|a| if a != "__closed" { done(a) }); }
        #[cfg(not(target_os = "linux"))]
        { let _ = shown; drop(done); }
    });
}

/// Same key, same number, so an update replaces what is on screen.
fn number(key: &str) -> u32 {
    key.bytes().fold(0x811c_9dc5u32, |h, b| (h ^ u32::from(b)).wrapping_mul(0x0100_0193)).max(1)
}

#[derive(Default)]
pub struct Watcher {
    low: HashSet<String>,
    asked: HashSet<String>,
    calls: HashMap<String, String>,
}

impl Watcher {
    pub fn event(&mut self, app: &AppHandle, node: &Arc<Node>, e: &Event) {
        crate::hand::event(app, node, e);
        match e {
            Event::Note { from, note } => self.note(app, node, from, note),
            Event::NoteGone { id, .. } => {
                // A call that ended must not keep offering "Answer".
                if let Some(name) = self.calls.remove(id) {
                    notify(number(id), &name, "Call ended", None, &[], 2, |_| {});
                }
            }
            Event::Devices => self.battery(node),
            Event::Picture { data, .. } => {
                let (app, data) = (app.clone(), data.clone());
                std::thread::spawn(move || {
                    let last = app.state::<LastClip>();
                    // Held while writing, so the watcher below cannot send it back in between.
                    let mut last = last.picture.lock().unwrap();
                    if let Some(m) = picture::unpack(&data).and_then(|p| picture::write(&app, &p)) { *last = m; }
                });
            }
            Event::PointerAsk { from } if !in_front(app) => {
                let who = node.snapshot().ok().and_then(|s| s.devices.iter().find(|d| d.device.info.id == *from).map(|d| name(d).to_owned())).unwrap_or_default();
                let (a, n, id) = (app.clone(), node.clone(), from.clone());
                let buttons = [("allow".to_owned(), "Allow".to_owned()), ("deny".to_owned(), "Not now".to_owned())];
                notify(number(&format!("pointer{from}")), &format!("{who} wants to be your touchpad"), "It can then move the mouse and type here.", None, &buttons, 60, move |k| match k {
                    "allow" | "deny" => {
                        let on = k == "allow";
                        tauri::async_runtime::spawn(async move { let _ = n.allow_pointer(&id, on).await; });
                        let _ = a.emit("open", "pointer-answered");
                    }
                    _ => show(&a),
                });
            }
            Event::PairingCode { .. } | Event::PlayMedia { .. } => show(app),
            Event::Screen { state, .. } if state == "live" => show(app),
            Event::Transfer { transfer: t } if !t.outgoing && t.state == State::Incoming => {
                if self.asked.insert(t.id.clone()) && !in_front(app) {
                    let what = if t.files == 1 { t.name.clone() } else { format!("{} files", t.files) };
                    let (a, n, id) = (app.clone(), node.clone(), t.id.clone());
                    let buttons = [("accept".to_owned(), "Accept".to_owned()), ("decline".to_owned(), "Decline".to_owned())];
                    notify(number(&t.id), &format!("{} wants to send {what}", t.peer_name), "", None, &buttons, 60, move |k| match k {
                        "accept" | "decline" => {
                            let yes = k == "accept";
                            tauri::async_runtime::spawn(async move { let _ = n.answer_transfer(&id, yes).await; });
                        }
                        _ => show_page(&a, "transfers"),
                    });
                }
            }
            Event::Transfer { transfer: t } if !t.outgoing && t.state == State::Done => {
                if self.asked.remove(&t.id) && !in_front(app) {
                    let a = app.clone();
                    let what = if t.files == 1 { t.name.clone() } else { format!("{} files", t.files) };
                    notify(number(&t.id), &format!("Received {what}"), &format!("From {}", t.peer_name), None, &[], 8, move |_| show_page(&a, "transfers"));
                }
            }
            _ => {}
        }
    }

    fn note(&mut self, app: &AppHandle, node: &Arc<Node>, from: &str, n: &Note) {
        let s = node.settings();
        if n.silent || !s.show_notes || s.muted_apps.contains(&n.package) { return }
        if n.call { self.calls.insert(n.id.clone(), n.title.clone()); }
        // Buttons that need text open the window, where there is room to type.
        let buttons: Vec<_> = n.actions.iter().enumerate().take(3).map(|(i, a)| (format!("{}{i}", if a.reply { "r" } else { "a" }), a.title.clone())).collect();
        let (a, node, from, id) = (app.clone(), node.clone(), from.to_owned(), n.id.clone());
        let title = if n.title.is_empty() { n.app.clone() } else { n.title.clone() };
        let body = if n.title.is_empty() { n.text.clone() } else { format!("{}\n{}", n.text, n.app) };
        notify(number(&n.id), &title, &body, n.call.then_some("call-start"), &buttons, if n.call { 40 } else { 8 }, move |k| {
            match k.strip_prefix('a').and_then(|i| i.parse().ok()) {
                Some(action) => { tauri::async_runtime::spawn(async move {
                    let _ = node.send(&from, mdlink_core::wire::Msg::NotificationAct { id, action, text: String::new() }).await;
                }); }
                None => show_page(&a, "notes"),
            }
        });
    }

    /// One warning on the way down; the next only after the phone was charged.
    fn battery(&mut self, node: &Arc<Node>) {
        let Ok(snap) = node.snapshot() else { return };
        for d in snap.devices.iter().filter(|d| !d.links.is_empty()) {
            let Some((level, charging)) = d.status.as_ref().and_then(|s| Some((s.battery?, s.charging.unwrap_or(false)))) else { continue };
            let id = &d.device.info.id;
            if charging || level > 20 { self.low.remove(id); }
            else if level <= 15 && self.low.insert(id.clone()) {
                notify(number(id), &format!("{} has {level}% battery", name(d)), "Connect its charger soon.", Some("battery-caution"), &[], 12, |_| {});
            }
        }
    }
}

pub fn name(d: &DeviceView) -> &str { d.device.alias.as_deref().unwrap_or(&d.device.info.name) }

/// Sends newly copied text and pictures to connected phones while the setting is on. The
/// desktop has no portable signal for this, so it looks once a second.
pub fn share_clipboard(app: AppHandle, node: Arc<Node>) {
    std::thread::spawn(move || {
        let mut on = false;
        for turn in 0u32.. {
            std::thread::sleep(Duration::from_secs(1));
            let phones: Vec<String> = if !node.settings().share_clipboard { vec![] } else {
                node.snapshot().map(|s| s.devices.iter().filter(|d| d.device.info.kind == "phone" && !d.links.is_empty()).map(|d| d.device.info.id.clone()).collect()).unwrap_or_default()
            };
            if phones.is_empty() { on = false; continue }
            let text = app.clipboard().read_text().unwrap_or_default();
            let known = app.state::<LastClip>();
            if text.is_empty() {
                // Reading a picture is heavier than text, so it happens half as often.
                if turn % 2 == 1 && on { continue }
                let mut last = known.picture.lock().unwrap();
                let new = picture::read(&app).filter(|(_, m)| std::mem::replace(&mut *last, *m) != *m);
                drop(last);
                let was = std::mem::replace(&mut on, true);
                let Some(data) = new.filter(|_| was).and_then(|(p, _)| picture::pack(p)).map(Arc::new) else { continue };
                for p in phones {
                    let (n, data) = (node.clone(), data.clone());
                    tauri::async_runtime::spawn(async move { let _ = n.send_picture(&p, &data).await; });
                }
                continue;
            }
            let mut last = known.text.lock().unwrap();
            if *last == text { on = true; continue }
            *last = text.clone();
            drop(last);
            // What was copied before the phone connected stays here.
            if !std::mem::replace(&mut on, true) || text.len() > 100_000 { continue }
            for p in phones {
                let (n, t) = (node.clone(), text.clone());
                tauri::async_runtime::spawn(async move { let _ = n.send_clipboard(&p, t).await; });
            }
        }
    });
}
