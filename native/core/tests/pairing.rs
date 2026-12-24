mod common;
use common::*;
use mdlink_core::channel::Conn;
use mdlink_core::identity::Identity;
use mdlink_core::wire::{DeviceInfo, Role};
use mdlink_core::{Error, Event};

#[tokio::test(flavor = "multi_thread")]
async fn qr_pairs_both_sides_and_is_single_use() {
    let d = tempfile::tempdir().unwrap();
    let (a, b, c) = (node(d.path(), "a", 0).await, node(d.path(), "b", 0).await, node(d.path(), "c", 0).await);
    let code = qr(&b);
    a.pair_with_qr(&code).await.unwrap();
    until("connected", || a.connected(&b.info().id) && b.connected(&a.info().id)).await;
    let e = c.pair_with_qr(&code).await.unwrap_err();
    assert_eq!(e.code(), "PAIRING_FAILED");
    assert!(b.snapshot().unwrap().devices.iter().all(|x| x.device.info.id != c.info().id));
}

#[tokio::test(flavor = "multi_thread")]
async fn wrong_secret_and_wrong_identity_fail() {
    let d = tempfile::tempdir().unwrap();
    let (a, b, m) = (node(d.path(), "a", 0).await, node(d.path(), "b", 0).await, node(d.path(), "m", 0).await);
    let good = qr(&b);
    let secret = good.split("&s=").nth(1).unwrap().split('&').next().unwrap().to_owned();
    assert!(a.pair_with_qr(&good.replace(&secret, &"0".repeat(32))).await.is_err());
    // An impostor answering at b's address has a different certificate.
    let hijacked = good.replace(&format!("&p={}", b.port), &format!("&p={}", m.port));
    assert!(matches!(a.pair_with_qr(&hijacked).await, Err(Error::Identity)));
    assert!(a.snapshot().unwrap().devices.is_empty() && b.snapshot().unwrap().devices.is_empty());
    // Guessing is rate limited, even for a then-correct code.
    for _ in 0..5 {
        let _ = a.pair_with_qr(&good.replace(&secret, &"1".repeat(32))).await;
    }
    assert!(a.pair_with_qr(&qr(&b)).await.unwrap_err().to_string().contains("too many"));
}

#[tokio::test(flavor = "multi_thread")]
async fn code_pairing_needs_both_people() {
    for accept in [true, false] {
        let d = tempfile::tempdir().unwrap();
        let (a, b) = (node(d.path(), "a", 0).await, node(d.path(), "b", 0).await);
        let (mut ea, mut eb) = (a.subscribe(), b.subscribe());
        let (a2, to) = (a.clone(), addr(&b));
        let job = tokio::spawn(async move { a2.pair_code_at(to).await });
        let code = |e| match e { Event::PairingCode { code, .. } => Some(code), _ => None };
        let (ca, cb) = (event(&mut ea, code).await, event(&mut eb, code).await);
        assert_eq!(ca, cb);
        assert_eq!(ca.len(), 6);
        a.answer_code(true);
        tokio::time::sleep(std::time::Duration::from_millis(100)).await;
        assert!(a.snapshot().unwrap().devices.is_empty(), "one confirmation must not be enough");
        b.answer_code(accept);
        assert_eq!(job.await.unwrap().is_ok(), accept);
        assert_eq!(a.snapshot().unwrap().devices.len(), accept as usize);
        assert_eq!(b.snapshot().unwrap().devices.len(), accept as usize);
    }
}

#[tokio::test(flavor = "multi_thread")]
async fn strangers_and_revoked_devices_are_refused() {
    let d = tempfile::tempdir().unwrap();
    let (a, b) = (node(d.path(), "a", 0).await, node(d.path(), "b", 0).await);
    let id = Identity::generate().unwrap();
    let mut info = DeviceInfo { id: id.id.clone(), name: "x".into(), kind: "phone".into(), os: "".into() };
    for role in [Role::Control, Role::Channel] {
        let e = Conn::dial(&id, &info, addr(&b), None, role, None).await.err().unwrap();
        assert_eq!(e.code(), "NOT_TRUSTED");
    }
    // Claiming a paired device's id without its key is refused.
    pair(&a, &b).await;
    info.id = a.info().id;
    let e = Conn::dial(&id, &info, addr(&b), None, Role::Control, None).await.err().unwrap();
    assert_eq!(e.code(), "AUTH_FAILED");

    b.unpair(&a.info().id).await.unwrap();
    until("a learns it was unpaired", || a.snapshot().unwrap().devices.is_empty() && !a.connected(&b.info().id)).await;
}

#[tokio::test(flavor = "multi_thread")]
async fn trust_survives_restart_and_reconnects() {
    let d = tempfile::tempdir().unwrap();
    let (a, b) = (node(d.path(), "a", 0).await, node(d.path(), "b", 0).await);
    pair(&a, &b).await;
    let (id, to) = (b.info().id, addr(&b));
    a.shutdown();
    until("b notices", || !b.connected(&a.info().id)).await;
    let a = node(d.path(), "a", 0).await;
    a.connect_to(&id, to).await.unwrap();
    until("reconnected", || a.connected(&id) && b.connected(&a.info().id)).await;
}
