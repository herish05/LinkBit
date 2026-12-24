//! Headless Mobile <-> Desktop. Reads one command per line on stdin and prints
//! one JSON object per line. Used for servers, scripting and the interop tests.

use mdlink_core::media::MediaServer;
use mdlink_core::node::{file_identity, NodeConfig};
use mdlink_core::wire::{MediaItem, Msg, DEFAULT_PORT};
use mdlink_core::{Error, Node, Result};
use serde_json::{json, Value};
use std::path::PathBuf;
use std::sync::Arc;
use tokio::io::{AsyncBufReadExt, BufReader};

const HELP: &str = "\
usage: mdlink [--dir DATA_DIR] [--downloads DIR] [--port N] [--name NAME] [--kind phone|desktop] [--no-usb] [--no-discovery] [--pointer]
              [--dev-bridge PORT]

commands (one per line on stdin):
  status                      this device, paired and nearby devices
  qr                          show a single-use pairing code
  pair URI                    pair using a scanned code
  pair-code IP:PORT | ID      pair by comparing six digits, then 'yes' or 'no'
  yes | no                    answer a pairing code
  auto DEVICE on|off          accept this device's files without asking
  send DEVICE PATH            send a file or folder
  accept ID | reject ID       answer an incoming transfer
  pause ID | resume ID | cancel ID | transfers
  ls DEVICE [PATH]            browse shared files
  pull DEVICE PATH            fetch a shared file
  media DEVICE [video|audio|image]   list media with playable URLs
  mirror DEVICE | mirror-stop DEVICE
  clip DEVICE TEXT            send clipboard text
  picture DEVICE FILE         put a PNG or JPEG on its clipboard
  grab PATH                   hold a file for any device to take
  take DEVICE ID              take what a device holds
  capture DEVICE photo|scan   take a picture with the phone's camera
  allow DEVICE on|off         let it use the mouse and keyboard (with --pointer)
  link DEVICE URL             open a web page on the device
  ring DEVICE on|off          make a phone ring
  reply DEVICE TEXT           answer the first notification that has buttons
  play DEVICE ACTION          play, pause, next or previous on the phone
  measure DEVICE              measure real link speed
  unpair DEVICE | quit
DEVICE is an id, a unique prefix of one, or '*' for the only paired device.";

fn out(v: Value) {
    println!("{v}");
}

fn find(n: &Node, q: &str) -> Result<String> {
    let all: Vec<String> = n.snapshot()?.devices.into_iter().map(|d| d.device.info.id)
        .filter(|id| q == "*" || (!q.is_empty() && id.starts_with(q))).collect();
    match all.as_slice() {
        [one] => Ok(one.clone()),
        [] => Err(Error::NotFound("no such paired device".into())),
        _ => Err(Error::Other("more than one device matches".into())),
    }
}

async fn run(n: &Arc<Node>, m: &Arc<MediaServer>, line: &str) -> Result<Value> {
    let (cmd, rest) = line.split_once(' ').unwrap_or((line, ""));
    let rest = rest.trim();
    let (a, b) = rest.split_once(' ').map(|(a, b)| (a, b.trim())).unwrap_or((rest, ""));
    Ok(match cmd {
        "status" => serde_json::to_value(n.snapshot()?)?,
        "qr" => json!({ "uri": n.new_qr() }),
        "pair" => serde_json::to_value(n.pair_with_qr(rest).await?)?,
        "pair-code" => match a.parse() {
            Ok(addr) => serde_json::to_value(n.pair_code_at(addr).await?)?,
            Err(_) => serde_json::to_value(n.pair_nearby(a).await?)?,
        },
        "yes" | "no" => { n.answer_code(cmd == "yes"); Value::Null }
        "auto" => { n.set_auto_accept(&find(n, a)?, b == "on")?; Value::Null }
        "send" => json!({ "id": n.send_files(&find(n, a)?, vec![PathBuf::from(b)]).await? }),
        "accept" | "reject" => { n.answer_transfer(a, cmd == "accept").await?; Value::Null }
        "pause" => { n.pause_transfer(a).await?; Value::Null }
        "resume" => { n.resume_transfer(a).await?; Value::Null }
        "cancel" => { n.cancel_transfer(a).await?; Value::Null }
        "transfers" => serde_json::to_value(n.transfers())?,
        "ls" => serde_json::to_value(n.list_files(&find(n, a)?, b).await?)?,
        "pull" => { n.pull_files(&find(n, a)?, vec![b.into()]).await?; Value::Null }
        "media" => {
            let peer = find(n, a)?;
            let (items, total) = n.list_media(&peer, if b.is_empty() { "video" } else { b }, "", 0, 100).await?;
            let row = |i: &MediaItem| json!({ "item": i, "url": m.media_url(&peer, i), "thumb": m.thumb_url(&peer, &i.id) });
            json!({ "total": total, "items": items.iter().map(row).collect::<Vec<_>>() })
        }
        "mirror" => {
            n.send(&find(n, a)?, Msg::StartScreenStream { max_size: 1280, fps: 60, bitrate: 8_000_000, audio: true }).await?;
            json!({ "url": m.screen_url() })
        }
        "mirror-stop" => { n.send(&find(n, a)?, Msg::StopScreenStream).await?; Value::Null }
        "clip" => { n.send_clipboard(&find(n, a)?, b.into()).await?; Value::Null }
        "picture" => { n.send_picture(&find(n, a)?, &std::fs::read(b)?).await?; Value::Null }
        "grab" => json!({ "told": n.grab(rest.into(), "picture").await }),
        "take" => json!({ "req": n.take(&find(n, a)?, b.parse().map_err(|_| mdlink_core::Error::NotFound("that is not a number".into()))?).await? }),
        "capture" => json!({ "req": n.capture(&find(n, a)?, b).await? }),
        "allow" => { n.allow_pointer(&find(n, a)?, b == "on").await?; Value::Null }
        "link" => { n.open_link(&find(n, a)?, b.into()).await?; Value::Null }
        // The first notification that has buttons: answer it with text.
        "reply" => {
            let peer = find(n, a)?;
            let id = n.notes().get(&peer).and_then(|l| l.iter().find(|x| !x.actions.is_empty()).map(|x| x.id.clone())).unwrap_or_default();
            n.send(&peer, Msg::NotificationAct { id, action: 0, text: b.into() }).await?;
            Value::Null
        }
        "play" => { n.send(&find(n, a)?, Msg::MediaControl { action: b.into(), position_ms: 0 }).await?; Value::Null }
        // Any protocol message, for tests: raw DEVICE {"type":"RING","on":true}
        "raw" => { n.send(&find(n, a)?, serde_json::from_str(b)?).await?; Value::Null }
        "ring" => { n.send(&find(n, a)?, Msg::Ring { on: b == "on" }).await?; Value::Null }
        "measure" => { n.measure(&find(n, a)?).await?; serde_json::to_value(n.snapshot()?.devices)? }
        "unpair" => { n.unpair(&find(n, a)?).await?; Value::Null }
        _ => return Err(Error::Other(format!("unknown command '{cmd}'; see --help"))),
    })
}

fn main() {
    let mut args = std::env::args().skip(1);
    let home = PathBuf::from(std::env::var_os("HOME").or_else(|| std::env::var_os("USERPROFILE")).unwrap_or_default());
    let mut dir = home.join(".local/share/mdlink-cli");
    let (mut downloads, mut port, mut usb, mut discovery) = (home.join("Downloads"), DEFAULT_PORT, true, true);
    let (mut bridge, mut pointer) = (None, false);
    let (mut name, mut kind) = ("mdlink".to_owned(), "desktop".to_owned());
    while let Some(a) = args.next() {
        let mut val = || args.next().unwrap_or_else(|| { eprintln!("{HELP}"); std::process::exit(2) });
        match a.as_str() {
            "--dir" => dir = val().into(),
            "--downloads" => downloads = val().into(),
            "--port" => port = val().parse().unwrap_or(DEFAULT_PORT),
            "--name" => name = val(),
            "--kind" => kind = val(),
            "--dev-bridge" => bridge = val().parse().ok(),
            // Prints mouse actions instead of doing them.
            "--pointer" => pointer = true,
            "--no-usb" => usb = false,
            "--no-discovery" => discovery = false,
            _ => { println!("{HELP}"); return }
        }
    }
    let rt = tokio::runtime::Runtime::new().expect("async runtime");
    let r: Result<()> = rt.block_on(async {
        let identity = file_identity(&dir)?;
        let n = Node::start(NodeConfig {
            name, kind, os: std::env::consts::OS.into(), data_dir: dir,
            download_dir: downloads, port, discovery, usb, identity,
        }).await?;
        if pointer {
            n.on_pointer(|_, action, dx, dy, text| out(json!({ "event": "pointer", "action": action, "dx": dx, "dy": dy, "text": text })));
        }
        let m = match bridge {
            Some(p) => MediaServer::start_with_bridge(n.clone(), p).await?,
            None => MediaServer::start(n.clone()).await?,
        };
        if bridge.is_some() {
            out(json!({ "bridge": m.base() }));
        }
        let mut ev = n.subscribe();
        tokio::spawn(async move {
            while let Ok(e) = ev.recv().await {
                out(serde_json::to_value(e).unwrap_or_default());
            }
        });
        out(json!({ "ready": true, "id": n.info().id, "port": n.port }));
        let mut lines = BufReader::new(tokio::io::stdin()).lines();
        while let Some(l) = lines.next_line().await? {
            let l = l.trim().to_owned();
            if l == "quit" { break }
            if l.is_empty() { continue }
            // Commands may wait for a person, so they must not block each other.
            let (n, m) = (n.clone(), m.clone());
            // Raw messages only go out, and keep the order in which they were given.
            let in_order = l.starts_with("raw ");
            let task = tokio::spawn(async move {
                match run(&n, &m, &l).await {
                    Ok(v) => out(json!({ "command": l, "ok": v })),
                    Err(e) => out(json!({ "command": l, "error": e })),
                }
            });
            if in_order { let _ = task.await; }
        }
        n.shutdown();
        tokio::time::sleep(std::time::Duration::from_millis(200)).await;
        Ok(())
    });
    rt.shutdown_background();
    if let Err(e) = r {
        eprintln!("{e}");
        std::process::exit(1);
    }
}
