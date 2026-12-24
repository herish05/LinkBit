//! The command surface of the desktop UI: one JSON call in, one JSON value out.
//! Used by the Tauri shell and by the CLI's development bridge.

use crate::media::MediaServer;
use crate::node::{Node, Settings};
use crate::wire::{FsEntry, MediaItem, Msg};
use crate::{Error, Result};
use serde::de::DeserializeOwned;
use serde_json::{json, Value};
use std::path::PathBuf;
use std::sync::Arc;

fn arg<T: DeserializeOwned>(a: &Value, k: &str) -> Result<T> {
    T::deserialize(a.get(k).unwrap_or(&Value::Null)).map_err(|e| Error::Protocol(format!("argument '{k}': {e}")))
}

fn playable(m: &MediaServer, peer: &str, i: &MediaItem) -> Result<Value> {
    let mut v = serde_json::to_value(i)?;
    v["url"] = m.media_url(peer, i).into();
    v["thumb"] = m.thumb_url(peer, &i.id).into();
    v["peer"] = peer.into();
    Ok(v)
}

pub async fn call(n: &Arc<Node>, m: &MediaServer, cmd: &str, a: Value) -> Result<Value> {
    let s = |k: &str| arg::<String>(&a, k);
    let done = Ok(Value::Null);
    match cmd {
        "snapshot" => Ok(serde_json::to_value(n.snapshot()?)?),
        "transfers" => Ok(serde_json::to_value(n.transfers())?),
        "settings" => Ok(serde_json::to_value(n.settings())?),
        "update_settings" => { n.update_settings(arg::<Settings>(&a, "settings")?)?; done }

        "new_qr" => Ok(json!(n.new_qr())),
        "cancel_qr" => { n.cancel_qr(); done }
        "pair_uri" => Ok(serde_json::to_value(n.pair_with_qr(&s("uri")?).await?)?),
        "pair_nearby" => Ok(serde_json::to_value(n.pair_nearby(&s("id")?).await?)?),
        "answer_code" => { n.answer_code(arg(&a, "accept")?); done }
        "connect" => { n.connect(&s("id")?).await?; done }
        "disconnect" => { n.disconnect(&s("id")?).await; done }
        "unpair" => { n.unpair(&s("id")?).await?; done }
        "rename" => { n.rename(&s("id")?, &s("alias")?)?; done }
        "set_auto_accept" => { n.set_auto_accept(&s("id")?, arg(&a, "on")?)?; done }
        "measure" => { n.measure(&s("id")?).await?; done }

        "send_files" => {
            let paths: Vec<PathBuf> = arg(&a, "paths")?;
            let mut first = None;
            // One unreachable device must not stop the others.
            for p in arg::<Vec<String>>(&a, "peers")? {
                if let Err(e) = n.send_files(&p, paths.clone()).await { first.get_or_insert(e); }
            }
            first.map_or(done, Err)
        }
        "answer_transfer" => { n.answer_transfer(&s("id")?, arg(&a, "accept")?).await?; done }
        "pause_transfer" => { n.pause_transfer(&s("id")?).await?; done }
        "resume_transfer" => { n.resume_transfer(&s("id")?).await?; done }
        "cancel_transfer" => { n.cancel_transfer(&s("id")?).await?; done }
        "clear_history" => { n.clear_history()?; done }

        "list_files" => {
            let peer = s("peer")?;
            let rows = n.list_files(&peer, &s("path")?).await?;
            // Phones list pictures and videos as "i:<media id>", which also has a preview.
            let row = |f: &FsEntry| {
                let mut v = serde_json::to_value(f)?;
                if let Some(id) = f.path.strip_prefix("i:").filter(|id| !id.starts_with("audio:")) {
                    v["thumb"] = m.thumb_url(&peer, id).into();
                }
                Ok(v)
            };
            Ok(rows.iter().map(row).collect::<Result<Vec<_>>>()?.into())
        }
        "pull_files" => Ok(json!(n.pull_files(&s("peer")?, arg(&a, "paths")?).await?)),
        "list_media" => {
            let peer = s("peer")?;
            let (items, total) = n.list_media(&peer, &s("kind")?, &s("query")?, arg(&a, "offset")?, 60).await?;
            let items = items.iter().map(|i| playable(m, &peer, i)).collect::<Result<Vec<_>>>()?;
            Ok(json!({ "items": items, "total": total }))
        }
        "playable" => playable(m, &s("peer")?, &arg::<MediaItem>(&a, "item")?),
        "capture" => Ok(json!(n.capture(&s("peer")?, &s("kind")?).await?)),
        "hand_grab" => Ok(json!(n.grab(arg(&a, "path")?, &s("what")?).await)),
        "hand_take" => Ok(json!(n.take(&s("peer")?, arg(&a, "id")?).await?)),
        "allow_pointer" => { n.allow_pointer(&s("id")?, arg(&a, "on")?).await?; done }
        "send_clipboard" => { n.send_clipboard(&s("peer")?, s("text")?).await?; done }

        "open_link" => { n.open_link(&s("peer")?, s("url")?).await?; done }
        "phone_state" => Ok(json!({ "notes": n.notes(), "playing": n.playing() })),
        "note_act" => {
            let text = a.get("text").and_then(Value::as_str).unwrap_or("").to_owned();
            n.send(&s("peer")?, Msg::NotificationAct { id: s("id")?, action: arg(&a, "action")?, text }).await?;
            done
        }
        "media_control" => {
            let position_ms = a.get("position_ms").and_then(Value::as_u64).unwrap_or(0);
            n.send(&s("peer")?, Msg::MediaControl { action: s("action")?, position_ms }).await?;
            done
        }
        "ring" => { n.send(&s("peer")?, Msg::Ring { on: arg(&a, "on")? }).await?; done }

        "start_screen" => {
            let m = Msg::StartScreenStream {
                max_size: arg::<u32>(&a, "max_size")?.clamp(320, 3840), fps: arg::<u32>(&a, "fps")?.clamp(5, 120),
                bitrate: arg::<u32>(&a, "bitrate")?.clamp(500_000, 50_000_000), audio: arg(&a, "audio")?,
            };
            n.send(&s("peer")?, m).await?;
            done
        }
        "stop_screen" => { n.send(&s("peer")?, Msg::StopScreenStream).await?; done }
        "screen" => Ok(match n.screen_info() {
            Some((peer, meta)) => json!({ "peer": peer, "url": m.screen_url(), "meta": serde_json::from_str::<Value>(&meta)? }),
            None => Value::Null,
        }),
        "input" => {
            let f = |k: &str| a.get(k).and_then(Value::as_f64).unwrap_or(0.0).clamp(0.0, 1.0) as f32;
            let m = Msg::RemoteInput {
                action: s("action")?, x: f("x"), y: f("y"), x2: f("x2"), y2: f("y2"),
                ms: a.get("ms").and_then(Value::as_u64).unwrap_or(0).min(10_000) as u32,
                text: a.get("text").and_then(Value::as_str).unwrap_or("").into(),
            };
            n.send(&s("peer")?, m).await?;
            done
        }
        _ => Err(Error::NotFound(format!("unknown command '{cmd}'"))),
    }
}
