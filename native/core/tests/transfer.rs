mod common;
use common::*;
use mdlink_core::transfer::State;
use mdlink_core::wire::{FileMeta, Msg};
use std::time::Duration;

#[tokio::test(flavor = "multi_thread")]
async fn folder_transfer_both_directions() {
    let d = tempfile::tempdir().unwrap();
    let (a, b) = (node(d.path(), "a", 0).await, node(d.path(), "b", 0).await);
    pair(&a, &b).await;
    // Whoever dialled, both directions must work.
    for (from, to) in [(&a, &b), (&b, &a)] {
        let src = d.path().join(format!("src-{}", from.info().name)).join("Trip");
        let big = random_file(&src.join("big.bin"), 5_300_001);
        random_file(&src.join("día/empty.txt"), 0);
        random_file(&src.join("día/one.txt"), 1);
        let id = from.send_files(&to.info().id, vec![src]).await.unwrap();
        until_state(to, &id, State::Incoming).await;
        assert!(!to.settings().download_dir.join("Trip").exists(), "nothing may be written before consent");
        to.answer_transfer(&id, true).await.unwrap();
        let r = until_state(to, &id, State::Done).await;
        let s = until_state(from, &id, State::Done).await;
        assert_eq!((r.files_done, r.done, s.done), (3, r.total, s.total));
        let dl = to.settings().download_dir;
        assert!(std::fs::read(dl.join("Trip/big.bin")).unwrap() == big);
        assert_eq!(std::fs::metadata(dl.join("Trip/día/empty.txt")).unwrap().len(), 0);
        assert!(!dl.join(".mdlink-partial").exists());
    }
}

#[tokio::test(flavor = "multi_thread")]
async fn decline_auto_accept_and_duplicates() {
    let d = tempfile::tempdir().unwrap();
    let (a, b) = (node(d.path(), "a", 0).await, node(d.path(), "b", 0).await);
    pair(&a, &b).await;
    let f = d.path().join("note.txt");
    random_file(&f, 10);
    let id = a.send_files(&b.info().id, vec![f.clone()]).await.unwrap();
    until_state(&b, &id, State::Incoming).await;
    b.answer_transfer(&id, false).await.unwrap();
    until_state(&a, &id, State::Rejected).await;
    b.set_auto_accept(&a.info().id, true).unwrap();
    for name in ["note.txt", "note (1).txt"] {
        let id = a.send_files(&b.info().id, vec![f.clone()]).await.unwrap();
        let v = until_state(&b, &id, State::Done).await;
        assert_eq!(v.path.unwrap(), b.settings().download_dir.join(name));
    }
}

#[tokio::test(flavor = "multi_thread")]
async fn pause_resume_cancel() {
    let d = tempfile::tempdir().unwrap();
    let (a, b) = (node(d.path(), "a", 0).await, node(d.path(), "b", 0).await);
    pair(&a, &b).await;
    b.set_auto_accept(&a.info().id, true).unwrap();
    let f = d.path().join("big.bin");
    let data = random_file(&f, 150 << 20);
    let id = a.send_files(&b.info().id, vec![f.clone()]).await.unwrap();
    // Each side pauses once and the other resumes.
    for (p, r) in [(&a, &b), (&b, &a)] {
        until("some progress", || progress(p) > 0 && only(p).state == State::Active).await;
        p.pause_transfer(&id).await.unwrap();
        until_state(r, &id, State::Paused).await;
        // Chunks already in memory still reach the disk, which takes longer on a busy computer.
        let mut held = only(&b).done;
        for _ in 0..20 {
            tokio::time::sleep(Duration::from_millis(250)).await;
            if std::mem::replace(&mut held, only(&b).done) == held { break }
        }
        tokio::time::sleep(Duration::from_millis(250)).await;
        assert_eq!(only(&b).done, held, "bytes moved while paused");
        assert!(held < data.len() as u64);
        r.resume_transfer(&id).await.unwrap();
    }
    until_state(&a, &id, State::Done).await;
    let v = until_state(&b, &id, State::Done).await;
    assert!(std::fs::read(v.path.unwrap()).unwrap() == data);

    let id = a.send_files(&b.info().id, vec![f]).await.unwrap();
    until_state(&b, &id, State::Active).await;
    b.cancel_transfer(&id).await.unwrap();
    until_state(&a, &id, State::Cancelled).await;
    until("partial data removed", || !b.settings().download_dir.join(".mdlink-partial").join(&id).exists()).await;
}

/// The receiver is killed mid-transfer and restarted; the rest must arrive
/// without starting over.
#[tokio::test(flavor = "multi_thread")]
async fn survives_receiver_restart() {
    let d = tempfile::tempdir().unwrap();
    let (a, b) = (node(d.path(), "a", 0).await, node(d.path(), "b", 0).await);
    pair(&a, &b).await;
    let (bid, to) = (b.info().id, addr(&b));
    b.set_auto_accept(&a.info().id, true).unwrap();
    let f = d.path().join("big.bin");
    let data = random_file(&f, 150 << 20);
    let id = a.send_files(&bid, vec![f]).await.unwrap();
    until("progress", || progress(&b) > 8 << 20).await;
    b.shutdown();
    until("a notices", || !a.connected(&bid)).await;
    until_state(&a, &id, State::Interrupted).await;
    drop(b);
    tokio::time::sleep(Duration::from_millis(200)).await;
    let b = node(d.path(), "b", to.port()).await;
    let kept = only(&b).done;
    assert!(kept >= 8 << 20, "partial data was lost: {kept}");
    a.connect_to(&bid, addr(&b)).await.unwrap();
    let v = until_state(&b, &id, State::Done).await;
    assert!(std::fs::read(v.path.unwrap()).unwrap() == data);
    until_state(&a, &id, State::Done).await;
}

/// Damage on disk between attempts is caught by the checksum and repaired.
#[tokio::test(flavor = "multi_thread")]
async fn corrupted_partial_is_detected_and_resent() {
    let d = tempfile::tempdir().unwrap();
    let (a, b) = (node(d.path(), "a", 0).await, node(d.path(), "b", 0).await);
    pair(&a, &b).await;
    b.set_auto_accept(&a.info().id, true).unwrap();
    let f = d.path().join("big.bin");
    let data = random_file(&f, 60 << 20);
    let id = a.send_files(&b.info().id, vec![f]).await.unwrap();
    until("progress", || progress(&b) > 4 << 20).await;
    a.pause_transfer(&id).await.unwrap();
    until_state(&b, &id, State::Paused).await;
    tokio::time::sleep(Duration::from_millis(200)).await;
    let part = b.settings().download_dir.join(".mdlink-partial").join(&id).join("0");
    use std::io::{Seek, Write};
    let mut h = std::fs::OpenOptions::new().write(true).open(&part).unwrap();
    h.seek(std::io::SeekFrom::Start(1000)).unwrap();
    h.write_all(b"damage").unwrap();
    drop(h);
    a.resume_transfer(&id).await.unwrap();
    let v = until_state(&b, &id, State::Done).await;
    assert!(std::fs::read(v.path.unwrap()).unwrap() == data);
}

#[tokio::test(flavor = "multi_thread")]
async fn hostile_names_never_reach_the_user() {
    let d = tempfile::tempdir().unwrap();
    let (a, b) = (node(d.path(), "a", 0).await, node(d.path(), "b", 0).await);
    pair(&a, &b).await;
    b.set_auto_accept(&a.info().id, true).unwrap();
    for name in ["../../.bashrc", "/etc/cron.d/x", "a/../../b"] {
        let m = Msg::TransferRequest { id: "ab".repeat(16), files: vec![FileMeta { name: name.into(), size: 1 }], resume: false, pull: None };
        a.send(&b.info().id, m).await.unwrap();
    }
    tokio::time::sleep(Duration::from_millis(300)).await;
    assert!(b.transfers().is_empty());
}

#[tokio::test(flavor = "multi_thread")]
async fn browse_and_pull() {
    let d = tempfile::tempdir().unwrap();
    let (a, b) = (node(d.path(), "a", 0).await, node(d.path(), "b", 0).await);
    pair(&a, &b).await;
    let data = random_file(&b.settings().download_dir.join("docs/x.pdf"), 1000);
    let id = b.info().id;
    let root = a.list_files(&id, "").await.unwrap();
    let docs = a.list_files(&id, &root[0].path).await.unwrap();
    let files = a.list_files(&id, &docs[0].path).await.unwrap();
    assert_eq!((files[0].name.as_str(), files[0].size), ("x.pdf", 1000));
    assert!(a.list_files(&id, "0/../..").await.is_err());
    // We asked for it, so it arrives without a second prompt.
    let req = a.pull_files(&id, vec![files[0].path.clone()]).await.unwrap();
    until("pulled", || a.transfers().iter().any(|t| t.state == State::Done && t.pull == Some(req))).await;
    assert_eq!(std::fs::read(a.settings().download_dir.join("x.pdf")).unwrap(), data);
}

/// Prints real loopback throughput. An upper bound for this machine's CPU and
/// disk, not a Wi-Fi or USB figure. Run: cargo test --release -- --ignored --nocapture
#[tokio::test(flavor = "multi_thread")]
#[ignore = "benchmark"]
async fn loopback_throughput() {
    let d = tempfile::tempdir().unwrap();
    let (a, b) = (node(d.path(), "a", 0).await, node(d.path(), "b", 0).await);
    pair(&a, &b).await;
    b.set_auto_accept(&a.info().id, true).unwrap();
    let f = d.path().join("big.bin");
    random_file(&f, 512 << 20);
    let id = a.send_files(&b.info().id, vec![f]).await.unwrap();
    let v = until_state(&a, &id, State::Done).await;
    println!("loopback: {:.0} MB/s for {} MB", v.bps / 1e6, v.total >> 20);
}
