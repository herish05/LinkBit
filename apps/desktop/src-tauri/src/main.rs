// No console window on Windows.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod hand;
mod picture;
mod pointer;
mod shell;

use mdlink_core::media::MediaServer;
use mdlink_core::node::{file_identity, load_identity, NodeConfig};
use mdlink_core::wire::DEFAULT_PORT;
use mdlink_core::{api, Error, Node, Result};
use serde_json::Value;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use tauri::{Emitter, Manager, State};
use tauri_plugin_autostart::ManagerExt;
use tauri_plugin_clipboard_manager::ClipboardExt;
use tauri_plugin_dialog::DialogExt;
use tauri_plugin_opener::OpenerExt;

struct Engine {
    node: Arc<Node>,
    media: Arc<MediaServer>,
}

#[tauri::command]
async fn call(engine: State<'_, Engine>, cmd: String, args: Value) -> Result<Value> {
    api::call(&engine.node, &engine.media, &cmd, args).await
}

#[tauri::command]
async fn pick(app: tauri::AppHandle, kind: String) -> Result<Vec<PathBuf>> {
    let (tx, rx) = tokio::sync::oneshot::channel();
    let d = app.dialog().file();
    if kind == "folder" {
        d.pick_folder(move |p| { let _ = tx.send(p.into_iter().collect::<Vec<_>>()); });
    } else {
        d.pick_files(move |p| { let _ = tx.send(p.unwrap_or_default()); });
    }
    Ok(rx.await.unwrap_or_default().into_iter().filter_map(|p| p.into_path().ok()).collect())
}

fn existing(path: &Path) -> Result<&Path> {
    if path.exists() { Ok(path) } else { Err(Error::NotFound("the file was moved or deleted".into())) }
}

/// Programs received from another device are shown in their folder, never started.
fn runnable(p: &Path) -> bool {
    let ext = p.extension().map(|e| e.to_string_lossy().to_lowercase()).unwrap_or_default();
    ["exe", "msi", "bat", "cmd", "com", "scr", "ps1", "vbs", "js", "jse", "wsf", "hta", "lnk", "reg", "jar", "desktop", "appimage", "sh", "run", "deb"].contains(&ext.as_str())
}

#[tauri::command]
fn open_path(app: tauri::AppHandle, path: PathBuf) -> Result<()> {
    let p = existing(&path)?;
    let o = app.opener();
    if runnable(p) { o.reveal_item_in_dir(p) } else { o.open_path(p.to_string_lossy(), None::<&str>) }
        .map_err(|e| Error::Other(format!("cannot open the file: {e}")))
}

#[tauri::command]
fn reveal_path(app: tauri::AppHandle, path: PathBuf) -> Result<()> {
    app.opener().reveal_item_in_dir(existing(&path)?).map_err(|e| Error::Other(format!("cannot show the file: {e}")))
}

#[tauri::command]
fn open_link(app: tauri::AppHandle, url: String) -> Result<()> {
    if !mdlink_core::names::web_link(&url) {
        return Err(Error::Other("not a web address".into()));
    }
    app.opener().open_url(url, None::<&str>).map_err(|e| Error::Other(format!("cannot open the browser: {e}")))
}

#[tauri::command]
fn open_player(url: String) -> Result<()> {
    // Only our own loopback streams, so the page cannot pass options or other addresses.
    if !url.starts_with("http://127.0.0.1:") {
        return Err(Error::Other("not a media stream".into()));
    }
    let win = [r"C:\Program Files\VideoLAN\VLC\vlc.exe", r"C:\Program Files (x86)\VideoLAN\VLC\vlc.exe", r"C:\Program Files\mpv\mpv.exe"];
    let names: &[&str] = if cfg!(windows) { &win } else { &["mpv", "vlc"] };
    for n in names {
        if std::process::Command::new(n).arg(&url).spawn().is_ok() {
            return Ok(());
        }
    }
    Err(Error::NotFound("neither VLC nor mpv is installed. Install one of them to play this format".into()))
}

#[tauri::command]
fn save_screenshot(app: tauri::AppHandle, request: tauri::ipc::Request<'_>) -> Result<PathBuf> {
    let tauri::ipc::InvokeBody::Raw(png) = request.body() else {
        return Err(Error::Protocol("expected image bytes".into()));
    };
    let dir = app.path().picture_dir().or_else(|_| app.path().home_dir()).map_err(|e| Error::Other(e.to_string()))?;
    std::fs::create_dir_all(&dir)?;
    let tmp = dir.join(format!(".mdlink-{}.png", std::process::id()));
    std::fs::write(&tmp, png)?;
    mdlink_core::names::place(&tmp, &dir.join("Phone screenshot.png"))
}

#[tauri::command]
fn write_clipboard(app: tauri::AppHandle, last: State<'_, shell::LastClip>, text: String) -> Result<()> {
    last.text.lock().unwrap().clone_from(&text);
    app.clipboard().write_text(text).map_err(|e| Error::Other(format!("cannot write to the clipboard: {e}")))
}

#[tauri::command]
fn read_clipboard(app: tauri::AppHandle) -> String {
    app.clipboard().read_text().unwrap_or_default()
}

/// Sends the copied picture. False when the clipboard holds none.
#[tauri::command]
async fn send_picture(app: tauri::AppHandle, engine: State<'_, Engine>, peers: Vec<String>) -> Result<bool> {
    let job = tauri::async_runtime::spawn_blocking(move || picture::read(&app).and_then(|(p, _)| picture::pack(p)));
    let Some(data) = job.await.map_err(|e| Error::Other(e.to_string()))? else { return Ok(false) };
    for p in peers { engine.node.send_picture(&p, &data).await?; }
    Ok(true)
}

#[tauri::command]
fn autostart(app: tauri::AppHandle, on: Option<bool>) -> Result<bool> {
    let a = app.autolaunch();
    let bad = |e: tauri_plugin_autostart::Error| Error::Other(format!("cannot change what starts at login: {e}"));
    match on {
        Some(true) => a.enable().map_err(bad)?,
        // Turning off what is already off is reported as an error.
        Some(false) if a.is_enabled().unwrap_or(false) => a.disable().map_err(bad)?,
        _ => {}
    }
    Ok(a.is_enabled().unwrap_or(false))
}

#[tauri::command]
fn quit(app: tauri::AppHandle) {
    app.exit(0);
}

/// The private key lives in the OS keyring (Secret Service or Windows
/// Credential Manager). Without one, for example on a minimal desktop, it falls
/// back to a file only the user can read.
fn identity(dir: &Path) -> Result<mdlink_core::identity::Identity> {
    if dir.join("device.key").exists() {
        return file_identity(dir);
    }
    let bad = |e: keyring::Error| Error::Other(format!("keyring: {e}"));
    let entry = keyring::Entry::new("com.mdlink.desktop", "device-key").map_err(bad);
    let r = entry.and_then(|entry| {
        load_identity(
            &dir.join("device.crt"),
            || match entry.get_secret() {
                Ok(k) => Ok(Some(k)),
                Err(keyring::Error::NoEntry) => Ok(None),
                Err(e) => Err(bad(e)),
            },
            |k| entry.set_secret(k).map_err(bad),
        )
    });
    match r {
        Ok(id) => Ok(id),
        // A certificate without its key means the keyring is only locked. Making a
        // new identity here would silently break every pairing.
        Err(e) if dir.join("device.crt").exists() => Err(Error::Other(format!("the system keyring is locked or unavailable. Unlock it and start the app again ({e})"))),
        Err(_) => file_identity(dir),
    }
}

fn os_name() -> String {
    if cfg!(windows) {
        return "Windows".into();
    }
    std::fs::read_to_string("/etc/os-release").ok()
        .and_then(|s| s.lines().find_map(|l| l.strip_prefix("PRETTY_NAME=").map(|v| v.trim_matches('"').to_owned())))
        .unwrap_or_else(|| "Linux".into())
}

/// WebKitGTK cannot use the pictures GStreamer's hardware H.264 decoders produce:
/// WebCodecs reports a decode error and canvases stay blank. Software decoding
/// works everywhere. Must run before the first webview starts.
#[cfg(target_os = "linux")]
fn prefer_software_decoding() {
    if std::env::var_os("GST_PLUGIN_FEATURE_RANK").is_none() {
        let off = ["vah264dec", "vah264lpdec", "vaapih264dec", "vaapidecodebin", "qsvh264dec", "msdkh264dec", "vulkanh264dec", "nvh264dec", "nvh264sldec", "v4l2h264dec", "v4l2slh264dec"];
        std::env::set_var("GST_PLUGIN_FEATURE_RANK", off.map(|d| format!("{d}:NONE")).join(","));
    }
}

fn main() {
    #[cfg(target_os = "linux")]
    prefer_software_decoding();
    let result = tauri::Builder::default()
        // Two engines would fight over the port and the database.
        .plugin(tauri_plugin_single_instance::init(|app, _, _| {
            shell::show(app);
        }))
        .plugin(tauri_plugin_autostart::init(tauri_plugin_autostart::MacosLauncher::LaunchAgent, Some(vec!["--hidden"])))
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_opener::init())
        .plugin(tauri_plugin_clipboard_manager::init())
        .setup(|app| {
            let data_dir = app.path().app_data_dir()?;
            std::fs::create_dir_all(&data_dir)?;
            let download_dir = app.path().download_dir().or_else(|_| app.path().home_dir())?;
            let handle = app.handle().clone();
            // The keyring library blocks, which is not allowed inside the runtime.
            let identity = identity(&data_dir)?;
            let engine = tauri::async_runtime::block_on(async {
                let node = Node::start(NodeConfig {
                    name: whoami(), kind: "desktop".into(), os: os_name(), identity,
                    data_dir, download_dir, port: DEFAULT_PORT, discovery: true, usb: true,
                }).await?;
                let media = MediaServer::start(node.clone()).await?;
                Ok::<_, Error>(Engine { node, media })
            })?;
            let mut events = engine.node.subscribe();
            let (node, mut watcher) = (engine.node.clone(), shell::Watcher::default());
            app.manage(shell::LastClip::default());
            pointer::install(&node);
            shell::share_clipboard(app.handle().clone(), node.clone());
            tauri::async_runtime::spawn(async move {
                loop {
                    match events.recv().await {
                        Ok(e) => { watcher.event(&handle, &node, &e); let _ = handle.emit("link", e); }
                        Err(tokio::sync::broadcast::error::RecvError::Lagged(_)) => {}
                        Err(_) => break,
                    }
                }
            });
            hand::start(app.handle(), &engine.node);
            app.manage(engine);
            // A desktop without a tray still works: starting the app again brings the window back.
            let h = app.handle().clone();
            match std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| shell::tray(&h))) {
                Ok(Ok(())) => {}
                Ok(Err(e)) => eprintln!("no tray icon: {e}"),
                Err(_) => eprintln!("no tray icon: the tray library is missing"),
            }
            if !std::env::args().any(|a| a == "--hidden") { shell::show(&h); }
            Ok(())
        })
        .on_window_event(|w, e| {
            if let tauri::WindowEvent::CloseRequested { api, .. } = e {
                if w.app_handle().try_state::<Engine>().is_some_and(|x| x.node.settings().keep_running) {
                    api.prevent_close();
                    let _ = w.emit("open", "closing");
                    let _ = w.hide();
                    shell::explain_closing(w.app_handle());
                }
            }
        })
        .invoke_handler(tauri::generate_handler![
            call, pick, open_path, reveal_path, open_link, open_player, save_screenshot, write_clipboard, read_clipboard, send_picture, autostart, quit, hand::hand_state, hand::hand_practice
        ])
        .build(tauri::generate_context!());
    match result {
        Ok(app) => app.run(|app, e| {
            if let tauri::RunEvent::Exit = e {
                if let Some(engine) = app.try_state::<Engine>() {
                    engine.node.shutdown();
                }
            }
        }),
        Err(e) => {
            eprintln!("The app could not start: {e}");
            std::process::exit(1);
        }
    }
}

/// The computer's own name, which people recognise in a device list.
fn whoami() -> String {
    std::env::var("COMPUTERNAME").ok()
        .or_else(|| std::fs::read_to_string("/etc/hostname").ok())
        .map(|s| s.trim().to_owned())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "Computer".into())
}
