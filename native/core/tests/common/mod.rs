#![allow(dead_code)]
use mdlink_core::node::{file_identity, NodeConfig};
use mdlink_core::transfer::{State, TransferView};
use mdlink_core::{Event, Node};
use std::net::SocketAddr;
use std::path::Path;
use std::sync::Arc;
use std::time::Duration;

pub async fn node(dir: &Path, name: &str, port: u16) -> Arc<Node> {
    let base = dir.join(name);
    Node::start(NodeConfig {
        name: name.into(), kind: "desktop".into(), os: "Test".into(),
        data_dir: base.join("data"), download_dir: base.join("dl"),
        port, discovery: false, usb: false, identity: file_identity(&base.join("data")).unwrap(),
    }).await.unwrap()
}

pub fn addr(n: &Node) -> SocketAddr {
    ([127, 0, 0, 1], n.port).into()
}

/// The QR normally lists LAN addresses; tests stay on loopback.
pub fn qr(n: &Node) -> String {
    let u = n.new_qr();
    let (a, rest) = u.split_once("&h=").unwrap();
    let name = rest.split_once("&n=").unwrap().1;
    format!("{a}&h=127.0.0.1&n={name}")
}

pub async fn until(what: &str, mut f: impl FnMut() -> bool) {
    for _ in 0..1000 {
        if f() { return }
        tokio::time::sleep(Duration::from_millis(10)).await;
    }
    panic!("timed out waiting for: {what}");
}

pub async fn pair(a: &Arc<Node>, b: &Arc<Node>) {
    a.pair_with_qr(&qr(b)).await.unwrap();
    until("both sides connected", || a.connected(&b.info().id) && b.connected(&a.info().id)).await;
}

pub fn only(n: &Node) -> TransferView {
    let v = n.transfers();
    assert_eq!(v.len(), 1, "{v:?}");
    v[0].clone()
}

/// Bytes done so far, 0 while the request is still on its way.
pub fn progress(n: &Node) -> u64 {
    n.transfers().first().map_or(0, |t| t.done)
}

/// Fails when the transfer stands still for 40 s. Shorter is not safe: at the end the receiver
/// waits for the disk, and the tests together write over a gigabyte.
pub async fn until_state(n: &Node, id: &str, s: State) -> TransferView {
    let (mut last, mut idle) = (None, 0);
    loop {
        let t = n.transfers().into_iter().find(|t| t.id == id);
        if let Some(t) = t.as_ref().filter(|t| t.state == s) { return t.clone() }
        let now = t.as_ref().map(|t| (t.state, t.done));
        idle = if now == last { idle + 1 } else { 0 };
        last = now;
        assert!(idle < 4000, "stuck waiting for {s:?}: {t:?}");
        tokio::time::sleep(Duration::from_millis(10)).await;
    }
}

pub async fn event<T>(rx: &mut tokio::sync::broadcast::Receiver<Event>, mut f: impl FnMut(Event) -> Option<T>) -> T {
    tokio::time::timeout(Duration::from_secs(10), async {
        loop {
            if let Some(t) = f(rx.recv().await.unwrap()) { return t }
        }
    }).await.expect("event did not arrive")
}

pub fn random_file(p: &Path, size: usize) -> Vec<u8> {
    let mut b = vec![0u8; size];
    getrandom::fill(&mut b).unwrap();
    std::fs::create_dir_all(p.parent().unwrap()).unwrap();
    std::fs::write(p, &b).unwrap();
    b
}
