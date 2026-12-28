//! Touchpad permission, camera requests, clipboard pictures and sending later.
mod common;
use common::*;
use mdlink_core::transfer::State;
use mdlink_core::wire::Msg;
use mdlink_core::Event;
use std::sync::{Arc, Mutex};

const PNG: &[u8] = b"\x89PNG\r\n\x1a\nrest";

fn point(action: &str) -> Msg { Msg::Pointer { action: action.into(), dx: 1.0, dy: 2.0, text: String::new() } }

#[tokio::test(flavor = "multi_thread")]
async fn touchpad_needs_permission_and_lets_go() {
    let d = tempfile::tempdir().unwrap();
    let (phone, pc) = (node(d.path(), "a", 0).await, node(d.path(), "b", 0).await);
    pair(&phone, &pc).await;
    let (me, to) = (phone.info().id, pc.info().id);
    let seen = Arc::new(Mutex::new(Vec::<String>::new()));
    let s = seen.clone();
    pc.on_pointer(move |_, a, _, _, _| s.lock().unwrap().push(a.into()));
    let mut asks = pc.subscribe();

    phone.send(&to, point("move")).await.unwrap();
    phone.send(&to, point("start")).await.unwrap();
    event(&mut asks, |e| matches!(e, Event::PointerAsk { from } if from == me).then_some(())).await;
    assert!(seen.lock().unwrap().is_empty(), "nothing may move before it is allowed");

    pc.allow_pointer(&me, true).await.unwrap();
    phone.send(&to, point("down")).await.unwrap();
    until("allowed", || *seen.lock().unwrap() == ["down"]).await;
    // The phone vanishes with the button held.
    phone.shutdown();
    until("let go", || *seen.lock().unwrap() == ["down", "stop"]).await;

    // Unpairing takes the permission with it.
    assert_eq!(pc.settings().pointer_from, std::slice::from_ref(&me));
    pc.unpair(&me).await.unwrap();
    assert!(pc.settings().pointer_from.is_empty());
}

/// A lost or swapped step would show as a jumping mouse or mixed up letters.
#[tokio::test(flavor = "multi_thread")]
async fn touchpad_steps_stay_complete_and_in_order() {
    let d = tempfile::tempdir().unwrap();
    let (phone, pc) = (node(d.path(), "a", 0).await, node(d.path(), "b", 0).await);
    pair(&phone, &pc).await;
    let seen = Arc::new(Mutex::new(Vec::<String>::new()));
    let s = seen.clone();
    pc.on_pointer(move |_, _, _, _, t| s.lock().unwrap().push(t.into()));
    pc.allow_pointer(&phone.info().id, true).await.unwrap();
    let to = pc.info().id;
    for i in 0..3000 {
        phone.send(&to, Msg::Pointer { action: "text".into(), dx: 0.0, dy: 0.0, text: i.to_string() }).await.unwrap();
    }
    until("all arrive", || seen.lock().unwrap().len() == 3000).await;
    assert!(seen.lock().unwrap().iter().enumerate().all(|(i, t)| *t == i.to_string()));
}

#[tokio::test(flavor = "multi_thread")]
async fn pictures_are_checked() {
    let d = tempfile::tempdir().unwrap();
    let (a, b) = (node(d.path(), "a", 0).await, node(d.path(), "b", 0).await);
    pair(&a, &b).await;
    let to = b.info().id;
    let mut ev = b.subscribe();
    assert!(a.send_picture(&to, b"<svg>").await.is_err());
    assert!(a.send_picture(&to, &[PNG, &vec![0; 5 << 20]].concat()).await.is_err());
    for data in ["not base64", "PHN2Zz4="] {
        a.send(&to, Msg::ClipboardImage { mime: "image/png".into(), data: data.into() }).await.unwrap();
    }
    a.send_picture(&to, PNG).await.unwrap();
    // The first one to arrive is the real one.
    let got = event(&mut ev, |e| match e { Event::Picture { data, .. } => Some(data), _ => None }).await;
    assert_eq!(*got, PNG);
}

#[tokio::test(flavor = "multi_thread")]
async fn a_computer_refuses_camera_requests() {
    let d = tempfile::tempdir().unwrap();
    let (a, b) = (node(d.path(), "a", 0).await, node(d.path(), "b", 0).await);
    pair(&a, &b).await;
    let mut ev = a.subscribe();
    a.capture(&b.info().id, "photo").await.unwrap();
    event(&mut ev, |e| matches!(e, Event::Notice { code, .. } if code == "PULL_FAILED").then_some(())).await;
}

/// Sent while the other device is off, through a restart of the sender, delivered when it returns.
#[tokio::test(flavor = "multi_thread")]
async fn files_for_an_absent_device_go_later() {
    let d = tempfile::tempdir().unwrap();
    let (a, b) = (node(d.path(), "a", 0).await, node(d.path(), "b", 0).await);
    pair(&a, &b).await;
    let bid = b.info().id;
    b.set_auto_accept(&a.info().id, true).unwrap();
    b.shutdown();
    until("a notices", || !a.connected(&bid)).await;
    let f = d.path().join("later.txt");
    std::fs::write(&f, "see you").unwrap();
    let id = a.send_files(&bid, vec![f]).await.unwrap();
    assert_eq!(only(&a).state, State::Waiting);
    a.shutdown();
    drop((a, b));
    tokio::time::sleep(std::time::Duration::from_millis(200)).await;
    let (a, b) = (node(d.path(), "a", 0).await, node(d.path(), "b", 0).await);
    a.connect_to(&bid, addr(&b)).await.unwrap();
    let v = until_state(&b, &id, State::Done).await;
    assert_eq!(std::fs::read_to_string(v.path.unwrap()).unwrap(), "see you");
    until_state(&a, &id, State::Done).await;
}

#[tokio::test(flavor = "multi_thread")]
async fn a_grabbed_file_is_dropped_once() {
    let d = tempfile::tempdir().unwrap();
    let (a, b) = (node(d.path(), "a", 0).await, node(d.path(), "b", 0).await);
    pair(&a, &b).await;
    let (from, to) = (a.info().id, b.info().id);
    let file = d.path().join("Screen.png");
    std::fs::write(&file, PNG).unwrap();
    let (mut seen, mut own) = (b.subscribe(), a.subscribe());
    a.hand_near().await;
    event(&mut seen, |e| matches!(e, Event::HandNear { from: f } if f == from).then_some(())).await;
    assert_eq!(a.grab(file, "picture").await, 1);
    let id = event(&mut seen, |e| match e { Event::HandHold { from: f, id, what } if f == from && what == "picture" => Some(id), _ => None }).await;

    // A wrong number gets nothing, and does not use up what is held.
    b.take(&from, id + 1).await.unwrap();
    event(&mut seen, |e| matches!(e, Event::Notice { code, .. } if code == "PULL_FAILED").then_some(())).await;
    let req = b.take(&from, id).await.unwrap();
    // It arrives without a question, because it was asked for.
    let path = event(&mut seen, |e| match e { Event::Transfer { transfer: t } if t.pull == Some(req) && t.state == State::Done => t.path, _ => None }).await;
    assert_eq!(std::fs::read(path).unwrap(), PNG);
    event(&mut own, |e| matches!(e, Event::HandTaken { by } if by == to).then_some(())).await;

    b.take(&from, id).await.unwrap();
    event(&mut seen, |e| matches!(e, Event::Notice { code, .. } if code == "PULL_FAILED").then_some(())).await;
}
