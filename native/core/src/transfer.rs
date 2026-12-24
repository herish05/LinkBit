//! File transfers. The control session negotiates; one channel per attempt
//! carries the bytes. The receiver always decides the resume offsets from what
//! is really on its disk, so a crash on either side loses at most one chunk.

use crate::channel::Conn;
use crate::names;
use crate::node::{Event, Node};
use crate::pairing::random_hex;
use crate::store::{now, Store};
use crate::wire::*;
use crate::{share, Error, Result};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tokio::sync::{mpsc, watch};

const PARTIAL: &str = ".mdlink-partial";
const MAX_RETRIES: u32 = 5;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum State {
    /// Sent; the other device has not answered yet.
    Waiting,
    /// Received; this device's user must answer.
    Incoming,
    Active,
    Paused,
    Interrupted,
    Done,
    Rejected,
    Cancelled,
    Failed,
}

impl State {
    pub fn finished(self) -> bool {
        matches!(self, State::Done | State::Rejected | State::Cancelled | State::Failed)
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
struct Mutable {
    state: State,
    error: Option<(String, String)>,
    /// Final location per finished file (receiver) or its source (sender).
    finished: Vec<Option<PathBuf>>,
    #[serde(default)]
    bps: f64,
    #[serde(skip)]
    retries: u32,
    /// Most bytes the receiver has confirmed. Only this counts as progress, not bytes sent.
    confirmed: Option<u64>,
    #[serde(skip)]
    stop: Option<watch::Sender<bool>>,
}

#[derive(Debug, Serialize, Deserialize)]
pub struct Transfer {
    pub id: String,
    pub peer: String,
    peer_name: String,
    pub outgoing: bool,
    files: Vec<FileMeta>,
    /// Sender only, parallel to `files`.
    sources: Vec<PathBuf>,
    /// Receiver only: fixed at accept time so settings changes cannot split a transfer.
    dir: Mutex<PathBuf>,
    created: i64,
    #[serde(default)]
    pull: Option<u64>,
    m: Mutex<Mutable>,
    #[serde(skip)]
    done: AtomicU64,
    /// Held while an attempt writes to disk, so a resume never overlaps it.
    #[serde(skip)]
    running: tokio::sync::Mutex<()>,
}

#[derive(Debug, Clone, Serialize)]
pub struct TransferView {
    pub id: String,
    pub peer: String,
    pub peer_name: String,
    pub outgoing: bool,
    pub state: State,
    pub name: String,
    pub files: usize,
    pub files_done: usize,
    pub total: u64,
    pub done: u64,
    /// Measured bytes per second; the average once finished.
    pub bps: f64,
    pub error_code: Option<String>,
    pub error: Option<String>,
    /// First finished file, to open or reveal.
    pub path: Option<PathBuf>,
    pub created: i64,
    /// The `pull_files` request this answers. Numbers start again when the app does.
    pub pull: Option<u64>,
}

impl Transfer {
    fn total(&self) -> u64 {
        self.files.iter().map(|f| f.size).sum()
    }
    pub fn state(&self) -> State {
        self.m.lock().unwrap().state
    }
    fn partial_dir(&self) -> PathBuf {
        self.dir.lock().unwrap().join(PARTIAL).join(&self.id)
    }

    pub fn view(&self) -> TransferView {
        let m = self.m.lock().unwrap();
        let first = self.files.first().map(|f| f.name.clone()).unwrap_or_default();
        TransferView {
            id: self.id.clone(), peer: self.peer.clone(), peer_name: self.peer_name.clone(), outgoing: self.outgoing,
            state: m.state,
            // A folder transfer is named after its top folder.
            name: first.split('/').next().unwrap_or_default().to_owned(),
            files: self.files.len(), files_done: m.finished.iter().flatten().count(),
            total: self.total(), done: self.done.load(Ordering::Relaxed), bps: m.bps,
            error_code: m.error.as_ref().map(|e| e.0.clone()), error: m.error.as_ref().map(|e| e.1.clone()),
            path: m.finished.iter().flatten().next().cloned(), created: self.created, pull: self.pull,
        }
    }

    /// What is already on disk: -1 for finished files, else the partial length.
    fn offsets(&self) -> Vec<i64> {
        let m = self.m.lock().unwrap();
        let dir = self.partial_dir();
        self.files.iter().enumerate().map(|(i, f)| {
            if m.finished[i].is_some() { return -1 }
            std::fs::metadata(dir.join(i.to_string())).map_or(0, |md| md.len().min(f.size)) as i64
        }).collect()
    }

    fn set_done(&self, offsets: &[i64]) {
        let n = self.files.iter().zip(offsets).map(|(f, &o)| if o < 0 { f.size } else { o as u64 }).sum();
        self.done.store(n, Ordering::Relaxed);
    }
}

pub(crate) fn restore(store: &Store) -> Result<HashMap<String, Arc<Transfer>>> {
    let mut out = HashMap::new();
    for data in store.transfers(500)? {
        let Ok(t) = serde_json::from_str::<Transfer>(&data) else { continue };
        {
            let mut m = t.m.lock().unwrap();
            match m.state {
                State::Active => m.state = State::Interrupted,
                // The question was never answered; the sender will ask again.
                State::Incoming => continue,
                _ => {}
            }
        }
        if t.state() == State::Done {
            t.done.store(t.total(), Ordering::Relaxed);
        } else if !t.outgoing {
            t.set_done(&t.offsets());
        }
        out.insert(t.id.clone(), Arc::new(t));
    }
    Ok(out)
}

impl Node {
    pub fn transfers(&self) -> Vec<TransferView> {
        let mut v: Vec<_> = self.transfers.lock().unwrap().values().map(|t| t.view()).collect();
        v.sort_by_key(|t| std::cmp::Reverse(t.created));
        v
    }

    fn get(&self, peer: Option<&str>, id: &str) -> Option<Arc<Transfer>> {
        self.transfers.lock().unwrap().get(id).filter(|t| peer.is_none_or(|p| p == t.peer)).cloned()
    }

    fn changed(&self, t: &Transfer) {
        if let Ok(s) = serde_json::to_string(t) {
            if let Err(e) = self.store.save_transfer(&t.id, t.created, &s) {
                self.notice(&e);
            }
        }
        self.emit(Event::Transfer { transfer: t.view() });
    }

    /// Moves to `state`, stopping any running attempt.
    fn set_state(&self, t: &Transfer, state: State, error: Option<&Error>) {
        {
            let mut m = t.m.lock().unwrap();
            if m.state == State::Done {
                return;
            }
            m.state = state;
            m.error = error.map(|e| (e.code().to_owned(), e.to_string()));
            if state != State::Active {
                if let Some(s) = m.stop.take() {
                    let _ = s.send(true);
                }
            }
        }
        if matches!(state, State::Cancelled | State::Failed) && !t.outgoing {
            let _ = std::fs::remove_dir_all(t.partial_dir());
            let _ = std::fs::remove_dir(t.dir.lock().unwrap().join(PARTIAL));
        }
        self.changed(t);
    }

    // ---- sending ----

    /// Files for a device that is away wait here and leave when it returns.
    pub async fn send_files(self: &Arc<Self>, peer: &str, paths: Vec<PathBuf>) -> Result<String> {
        self.send_files_as(peer, paths, None).await
    }

    pub(crate) async fn send_files_as(self: &Arc<Self>, peer: &str, paths: Vec<PathBuf>, pull: Option<u64>) -> Result<String> {
        let dev = self.store.device(peer)?.ok_or(Error::NotTrusted)?;
        if pull.is_some() && !self.connected(peer) {
            return Err(Error::Unreachable);
        }
        let found = tokio::task::spawn_blocking(move || share::walk(&paths)).await.map_err(|_| Error::Cancelled)??;
        let (mut files, mut sources) = (vec![], vec![]);
        for (abs, name, size) in found {
            files.push(FileMeta { name, size });
            sources.push(abs);
        }
        let t = Arc::new(Transfer {
            id: random_hex::<16>(), peer: peer.into(), peer_name: dev.alias.unwrap_or(dev.info.name), outgoing: true,
            sources, dir: Default::default(), created: now(), pull, done: AtomicU64::new(0), running: Default::default(),
            m: Mutex::new(Mutable { state: State::Waiting, error: None, finished: vec![None; files.len()], bps: 0.0, retries: 0, confirmed: None, stop: None }),
            files,
        });
        self.transfers.lock().unwrap().insert(t.id.clone(), t.clone());
        self.changed(&t);
        match self.offer(&t, false).await {
            Err(Error::Unreachable) if pull.is_none() => {} // `resume_transfers` offers it later.
            r => r?,
        }
        Ok(t.id.clone())
    }

    async fn offer(&self, t: &Transfer, resume: bool) -> Result<()> {
        self.send(&t.peer, Msg::TransferRequest { id: t.id.clone(), files: t.files.clone(), resume, pull: t.pull }).await
    }

    pub(crate) fn transfer_accepted(self: &Arc<Self>, peer: &str, id: &str, offsets: Vec<i64>) {
        let Some(t) = self.get(Some(peer), id).filter(|t| t.outgoing) else { return };
        if !matches!(t.state(), State::Waiting | State::Interrupted) {
            return;
        }
        let valid = offsets.len() == t.files.len()
            && offsets.iter().zip(&t.files).all(|(&o, f)| o >= -1 && o <= f.size as i64);
        if !valid {
            return self.set_state(&t, State::Failed, Some(&Error::Protocol("bad resume offsets".into())));
        }
        if offsets.iter().all(|&o| o < 0) {
            // It finished earlier, but the confirmation was lost.
            t.set_done(&offsets);
            return self.set_state(&t, State::Done, None);
        }
        let (stop, stopped) = watch::channel(false);
        {
            let mut m = t.m.lock().unwrap();
            m.state = State::Active;
            m.error = None;
            m.stop = Some(stop);
            for (i, &o) in offsets.iter().enumerate() {
                m.finished[i] = (o < 0).then(|| t.sources[i].clone());
            }
        }
        t.set_done(&offsets);
        {
            let (now, mut m) = (Some(t.done.load(Ordering::Relaxed)), t.m.lock().unwrap());
            if now > m.confirmed {
                m.confirmed = now;
                m.retries = 0;
            }
        }
        self.changed(&t);
        let n = self.clone();
        tokio::spawn(async move {
            let r = {
                let _meter = n.meter(&t);
                n.push(&t, &offsets, stopped.clone()).await
            };
            if *stopped.borrow() {
                return; // Paused or cancelled; the state is already set.
            }
            match r {
                Ok(()) => n.set_state(&t, State::Done, None),
                Err(e) => {
                    n.retry_or_fail(&t, e).await;
                }
            }
        });
    }

    /// Network trouble is retried; problems a retry cannot fix are not.
    async fn retry_or_fail(self: &Arc<Self>, t: &Arc<Transfer>, e: Error) {
        let retries = {
            let mut m = t.m.lock().unwrap();
            m.retries += 1;
            m.retries
        };
        let transient = matches!(e.code(), "CONNECTION_LOST" | "TIMEOUT" | "UNREACHABLE" | "CHECKSUM");
        if !transient || retries > MAX_RETRIES {
            let _ = self.send(&t.peer, Msg::TransferCancel { id: t.id.clone() }).await;
            return self.set_state(t, State::Failed, Some(&e));
        }
        self.set_state(t, State::Interrupted, Some(&e));
        tokio::time::sleep(Duration::from_millis(500 * retries as u64)).await;
        // Without a session, `resume_transfers` continues once the device returns.
        if t.state() == State::Interrupted && self.connected(&t.peer) {
            let _ = self.offer(t, true).await;
        }
    }

    async fn push(self: &Arc<Self>, t: &Arc<Transfer>, offsets: &[i64], mut stopped: watch::Receiver<bool>) -> Result<()> {
        let left = t.total() - t.done.load(Ordering::Relaxed);
        let s = self.session_for(&t.peer, left).await?;
        let c = self.open_channel(&s).await?;
        let Conn { mut rd, mut wr, .. } = c;
        wr.msg(&Msg::TransferStart { id: t.id.clone() }).await?;

        // Disk and hashing on a blocking thread; the bounded queue is the backpressure.
        let (tx, mut rx) = mpsc::channel::<Result<Frame>>(4);
        let jobs: Vec<_> = offsets.iter().enumerate().filter(|(_, &o)| o >= 0)
            .map(|(i, &o)| (i, t.sources[i].clone(), t.files[i].size, o as u64)).collect();
        let chunk = self.settings().chunk();
        tokio::task::spawn_blocking(move || {
            for (i, path, size, offset) in jobs {
                if let Err(e) = read_file(i as u32, &path, size, offset, chunk, &tx) {
                    let _ = tx.blocking_send(Err(e));
                    return;
                }
            }
        });

        let started = Instant::now();
        let write = async {
            while let Some(f) = rx.recv().await {
                match f? {
                    Frame::Data(d) => {
                        wr.data(&d).await?;
                        t.done.fetch_add(d.len() as u64, Ordering::Relaxed);
                    }
                    Frame::Msg(m) => wr.msg(&m).await?,
                }
            }
            wr.msg(&Msg::TransferComplete { id: t.id.clone() }).await?;
            // The reader's result decides from here on.
            std::future::pending::<Result<()>>().await
        };
        let read = async {
            let mut failed = None;
            loop {
                match rd.msg().await? {
                    Msg::FileResult { index, ok, error } => {
                        let i = index as usize;
                        if i >= t.files.len() {
                            return Err(Error::Protocol("bad file index".into()));
                        }
                        if ok {
                            t.m.lock().unwrap().finished[i] = Some(t.sources[i].clone());
                        } else {
                            failed = Some(Error::Remote { code: "CHECKSUM".into(), message: error });
                        }
                    }
                    Msg::TransferComplete { .. } => return failed.map_or(Ok(()), Err),
                    _ => return Err(Error::Protocol("unexpected message during transfer".into())),
                }
            }
        };
        let r = tokio::select! {
            // Prefer the peer's explanation over our broken pipe.
            biased;
            r = read => r,
            r = write => r,
            _ = stopped.wait_for(|s| *s) => return Err(Error::Cancelled),
        };
        let secs = started.elapsed().as_secs_f64();
        if r.is_ok() && left > 16 << 20 {
            self.record_speed(&t.peer, s.transport, left as f64 / secs);
        }
        if r.is_ok() && secs > 0.0 {
            t.m.lock().unwrap().bps = left as f64 / secs;
        }
        r
    }

    // ---- receiving ----

    pub(crate) fn transfer_request(self: &Arc<Self>, peer: &str, id: String, files: Vec<FileMeta>, _resume: bool, pull: Option<u64>) {
        let reject = |reason: &str| {
            let (n, peer, m) = (self.clone(), peer.to_owned(), Msg::TransferReject { id: id.clone(), reason: reason.into() });
            tokio::spawn(async move { let _ = n.send(&peer, m).await; });
        };
        if let Some(t) = self.transfers.lock().unwrap().get(&id).cloned() {
            if t.peer != peer || t.outgoing || t.files != files {
                return reject("CONFLICT");
            }
            match t.state() {
                State::Incoming => {}
                State::Cancelled | State::Rejected | State::Failed => reject("CANCELLED"),
                _ => { let n = self.clone(); tokio::spawn(async move { n.accept(&t).await }); }
            }
            return;
        }
        let valid = id.len() == 32 && id.bytes().all(|b| b.is_ascii_hexdigit())
            && !files.is_empty() && files.len() <= 50_000
            && files.iter().all(|f| names::sanitize(&f.name).is_ok())
            && files.iter().try_fold(0u64, |a, f| a.checked_add(f.size)).is_some_and(|s| s <= i64::MAX as u64);
        if !valid {
            return reject("INVALID");
        }
        let Ok(Some(dev)) = self.store.device(peer) else { return reject("NOT_TRUSTED") };
        let asked_for = pull.is_some_and(|p| {
            let mut pulls = self.pulls.lock().unwrap();
            pulls.get(&p).is_some_and(|x| x == peer) && pulls.remove(&p).is_some()
        });
        let t = Arc::new(Transfer {
            id: id.clone(), peer: peer.into(), peer_name: dev.alias.unwrap_or(dev.info.name), outgoing: false, sources: vec![],
            dir: Mutex::new(self.settings().download_dir), created: now(), pull, done: AtomicU64::new(0), running: Default::default(),
            m: Mutex::new(Mutable { state: State::Incoming, error: None, finished: vec![None; files.len()], bps: 0.0, retries: 0, confirmed: None, stop: None }),
            files,
        });
        self.transfers.lock().unwrap().insert(id.clone(), t.clone());
        if dev.auto_accept || asked_for {
            let n = self.clone();
            tokio::spawn(async move { n.accept(&t).await });
        } else {
            self.emit(Event::Transfer { transfer: t.view() });
        }
    }

    async fn accept(&self, t: &Arc<Transfer>) {
        if t.state() == State::Active {
            // The sender lost the connection before we noticed.
            self.set_state(t, State::Interrupted, None);
        }
        let _idle = t.running.lock().await;
        let offsets = t.offsets();
        t.set_done(&offsets);
        let needed = t.total() - t.done.load(Ordering::Relaxed);
        let dir = t.dir.lock().unwrap().clone();
        let r = std::fs::create_dir_all(&dir).and_then(|_| fs4::available_space(&dir)).map_err(Error::from)
            .and_then(|available| if available > needed { Ok(()) } else { Err(Error::Storage { needed, available }) });
        if let Err(e) = r {
            self.set_state(t, State::Failed, Some(&e));
            let _ = self.send(&t.peer, Msg::TransferReject { id: t.id.clone(), reason: e.code().into() }).await;
            return;
        }
        // Becomes Active when the data channel arrives.
        self.set_state(t, State::Waiting, None);
        let _ = self.send(&t.peer, Msg::TransferAccept { id: t.id.clone(), offsets }).await;
    }

    /// The user's answer to an incoming transfer.
    pub async fn answer_transfer(self: &Arc<Self>, id: &str, accept: bool) -> Result<()> {
        let t = self.get(None, id).filter(|t| t.state() == State::Incoming)
            .ok_or_else(|| Error::NotFound("this transfer is no longer waiting".into()))?;
        if accept {
            self.accept(&t).await;
            return Ok(());
        }
        self.set_state(&t, State::Rejected, None);
        self.send(&t.peer, Msg::TransferReject { id: t.id.clone(), reason: "DECLINED".into() }).await
    }

    pub(crate) fn transfer_rejected(&self, peer: &str, id: &str, reason: String) {
        let Some(t) = self.get(Some(peer), id).filter(|t| t.outgoing && !t.state().finished()) else { return };
        let e = match reason.as_str() {
            "DECLINED" => return self.set_state(&t, State::Rejected, None),
            "CANCELLED" => return self.set_state(&t, State::Cancelled, None),
            "INSUFFICIENT_STORAGE" => "the other device does not have enough free storage",
            _ => "the other device refused the transfer",
        };
        self.set_state(&t, State::Failed, Some(&Error::Remote { code: reason, message: e.into() }));
    }

    pub(crate) async fn receive(self: &Arc<Self>, id: &str, mut c: Conn) -> Result<()> {
        let t = self.get(Some(&c.peer_id), id).filter(|t| !t.outgoing && t.state() == State::Waiting);
        let Some(t) = t else {
            let e = Error::NotFound("this transfer was not accepted".into());
            c.refuse(&e).await;
            return Err(e);
        };
        let _running = t.running.lock().await;
        let (stop, mut stopped) = watch::channel(false);
        {
            let mut m = t.m.lock().unwrap();
            if m.state != State::Waiting {
                return Err(Error::Cancelled);
            }
            m.state = State::Active;
            m.stop = Some(stop);
        }
        self.changed(&t);
        let Conn { mut rd, mut wr, .. } = c;
        let (tx, rx) = mpsc::channel::<Frame>(4);
        let (out, mut results) = mpsc::channel::<Msg>(256);
        let (started, left) = (Instant::now(), t.total() - t.done.load(Ordering::Relaxed));
        let r = {
            let _meter = self.meter(&t);
            let mut early: Option<Result<()>> = None;
            let w = t.clone();
            let mut disk = tokio::task::spawn_blocking(move || write_files(&w, rx, out));
            let net = async {
                loop {
                    let f = rd.next().await?;
                    let last = matches!(f, Frame::Msg(Msg::TransferComplete { .. }));
                    if tx.send(f).await.is_err() || last {
                        // Writer finished or failed; its result decides.
                        return std::future::pending::<Result<()>>().await;
                    }
                }
            };
            let replies = async {
                while let Some(m) = results.recv().await {
                    if let Err(e) = wr.msg(&m).await { return e }
                }
                std::future::pending::<Error>().await
            };
            let r = tokio::select! {
                r = &mut disk => Some(r.map_err(|_| Error::Cancelled).and_then(|r| r)),
                r = net => { early = Some(r); None }
                e = replies => { early = Some(Err(e)); None }
                _ = stopped.wait_for(|s| *s) => { early = Some(Err(Error::Cancelled)); None }
            };
            match r {
                Some(r) => r,
                None => {
                    // Wait until the writer has let go of the partial file.
                    drop(tx);
                    results.close();
                    let _ = disk.await;
                    early.unwrap_or(Err(Error::Cancelled))
                }
            }
        };
        if t.state() == State::Cancelled {
            let _ = std::fs::remove_dir_all(t.partial_dir());
        }
        if *stopped.borrow() {
            return Err(Error::Cancelled);
        }
        match r {
            Ok(()) => {
                while let Ok(m) = results.try_recv() {
                    wr.msg(&m).await?;
                }
                let all = t.m.lock().unwrap().finished.iter().all(Option::is_some);
                if all {
                    t.m.lock().unwrap().bps = left as f64 / started.elapsed().as_secs_f64().max(1e-3);
                    let _ = std::fs::remove_dir_all(t.partial_dir());
                    let _ = std::fs::remove_dir(t.dir.lock().unwrap().join(PARTIAL));
                    self.set_state(&t, State::Done, None);
                } else {
                    let e = Error::Remote { code: "CHECKSUM".into(), message: "a file arrived damaged and will be sent again".into() };
                    self.set_state(&t, State::Interrupted, Some(&e));
                }
                wr.msg(&Msg::TransferComplete { id: t.id.clone() }).await?;
                wr.close().await;
                Ok(())
            }
            Err(e) => {
                let _ = wr.msg(&Msg::error(&e)).await;
                let state = if matches!(e, Error::Io(_)) && e.code() == "CONNECTION_LOST" { State::Interrupted } else { State::Failed };
                self.set_state(&t, state, Some(&e));
                Err(e)
            }
        }
    }

    // ---- control ----

    pub async fn pause_transfer(&self, id: &str) -> Result<()> {
        let t = self.get(None, id).filter(|t| matches!(t.state(), State::Active | State::Interrupted | State::Waiting))
            .ok_or_else(|| Error::NotFound("this transfer is not running".into()))?;
        self.set_state(&t, State::Paused, None);
        let _ = self.send(&t.peer, Msg::TransferPause { id: t.id.clone() }).await;
        Ok(())
    }

    pub async fn resume_transfer(&self, id: &str) -> Result<()> {
        let t = self.get(None, id).filter(|t| matches!(t.state(), State::Paused | State::Interrupted))
            .ok_or_else(|| Error::NotFound("this transfer cannot be resumed".into()))?;
        if !self.connected(&t.peer) {
            return Err(Error::Unreachable);
        }
        if t.outgoing {
            self.set_state(&t, State::Waiting, None);
            self.offer(&t, true).await
        } else {
            self.send(&t.peer, Msg::TransferResume { id: t.id.clone() }).await
        }
    }

    pub async fn cancel_transfer(&self, id: &str) -> Result<()> {
        let t = self.get(None, id).filter(|t| !t.state().finished())
            .ok_or_else(|| Error::NotFound("this transfer has already finished".into()))?;
        self.set_state(&t, State::Cancelled, None);
        let _ = self.send(&t.peer, Msg::TransferCancel { id: t.id.clone() }).await;
        Ok(())
    }

    /// Removes finished transfers from the history. Received files stay.
    pub fn clear_history(&self) -> Result<()> {
        let mut all = self.transfers.lock().unwrap();
        for id in all.values().filter(|t| t.state().finished()).map(|t| t.id.clone()).collect::<Vec<_>>() {
            all.remove(&id);
            self.store.delete_transfer(&id)?;
        }
        Ok(())
    }

    pub(crate) fn transfer_remote_pause(&self, peer: &str, id: &str) {
        if let Some(t) = self.get(Some(peer), id).filter(|t| !t.state().finished()) {
            self.set_state(&t, State::Paused, None);
        }
    }

    pub(crate) fn transfer_remote_resume(self: &Arc<Self>, peer: &str, id: &str) {
        if let Some(t) = self.get(Some(peer), id).filter(|t| t.outgoing && matches!(t.state(), State::Paused | State::Interrupted)) {
            self.set_state(&t, State::Waiting, None);
            let n = self.clone();
            tokio::spawn(async move { let _ = n.offer(&t, true).await; });
        }
    }

    pub(crate) fn transfer_remote_cancel(&self, peer: &str, id: &str) {
        if let Some(t) = self.get(Some(peer), id).filter(|t| !t.state().finished()) {
            self.set_state(&t, State::Cancelled, None);
        }
    }

    /// A device came back: continue what was cut off.
    pub(crate) fn resume_transfers(self: &Arc<Self>, peer: &str) {
        let pending: Vec<_> = self.transfers.lock().unwrap().values()
            .filter(|t| t.peer == peer && t.outgoing && matches!(t.state(), State::Interrupted | State::Waiting)).cloned().collect();
        for t in pending {
            t.m.lock().unwrap().retries = 0;
            let n = self.clone();
            tokio::spawn(async move { let _ = n.offer(&t, true).await; });
        }
    }

    pub(crate) fn stop_transfers_with(&self, peer: &str) {
        let all: Vec<_> = self.transfers.lock().unwrap().values()
            .filter(|t| t.peer == peer && !t.state().finished()).cloned().collect();
        for t in all {
            self.set_state(&t, State::Cancelled, None);
        }
    }

    /// Publishes measured progress four times a second while the guard lives.
    fn meter(self: &Arc<Self>, t: &Arc<Transfer>) -> impl Drop {
        struct Guard(tokio::task::JoinHandle<()>);
        impl Drop for Guard {
            fn drop(&mut self) {
                self.0.abort();
            }
        }
        let (n, t) = (self.clone(), t.clone());
        Guard(tokio::spawn(async move {
            let (mut last, mut at) = (t.done.load(Ordering::Relaxed), Instant::now());
            let mut avg: Option<f64> = None;
            loop {
                tokio::time::sleep(Duration::from_millis(250)).await;
                let done = t.done.load(Ordering::Relaxed);
                let inst = done.saturating_sub(last) as f64 / at.elapsed().as_secs_f64();
                (last, at) = (done, Instant::now());
                let v = avg.map_or(inst, |a| a * 0.7 + inst * 0.3);
                avg = Some(v);
                t.m.lock().unwrap().bps = v;
                n.emit(Event::Transfer { transfer: t.view() });
            }
        }))
    }
}

fn read_file(index: u32, path: &Path, size: u64, offset: u64, chunk: usize, tx: &mpsc::Sender<Result<Frame>>) -> Result<()> {
    let send = |f| tx.blocking_send(Ok(f)).map_err(|_| Error::Cancelled);
    let changed = || Error::NotFound(format!("{} changed or was removed while sending", path.display()));
    let mut f = std::fs::File::open(path).map_err(|e| if e.kind() == std::io::ErrorKind::NotFound { changed() } else { e.into() })?;
    if f.metadata()?.len() != size {
        return Err(changed());
    }
    let mut hash = Sha256::new();
    let mut buf = vec![0; chunk];
    // The checksum always covers the whole file, including the part sent earlier.
    let mut pos = 0;
    while pos < offset {
        let n = (offset - pos).min(chunk as u64) as usize;
        f.read_exact(&mut buf[..n]).map_err(|_| changed())?;
        hash.update(&buf[..n]);
        pos += n as u64;
    }
    send(Frame::Msg(Msg::FileBegin { index, offset }))?;
    while pos < size {
        let n = (size - pos).min(chunk as u64) as usize;
        let mut b = vec![0; n];
        f.read_exact(&mut b).map_err(|_| changed())?;
        hash.update(&b);
        send(Frame::Data(b))?;
        pos += n as u64;
    }
    send(Frame::Msg(Msg::FileEnd { index, sha256: hex::encode(hash.finalize()) }))
}

struct Open {
    index: usize,
    file: std::fs::File,
    hash: Sha256,
    len: u64,
}

fn write_files(t: &Transfer, mut rx: mpsc::Receiver<Frame>, out: mpsc::Sender<Msg>) -> Result<()> {
    let bad = |m: &str| Error::Protocol(m.into());
    let dir = t.partial_dir();
    std::fs::create_dir_all(&dir)?;
    let mut cur: Option<Open> = None;
    while let Some(f) = rx.blocking_recv() {
        match f {
            Frame::Msg(Msg::FileBegin { index, offset }) => {
                let i = index as usize;
                let meta = t.files.get(i).ok_or_else(|| bad("bad file index"))?;
                if cur.is_some() || t.m.lock().unwrap().finished[i].is_some() || offset > meta.size {
                    return Err(bad("unexpected FILE_BEGIN"));
                }
                let mut file = std::fs::OpenOptions::new().read(true).write(true).create(true).truncate(false).open(dir.join(i.to_string()))?;
                if file.metadata()?.len() < offset {
                    return Err(bad("resume offset is beyond the data received"));
                }
                file.set_len(offset)?;
                let mut hash = Sha256::new();
                std::io::copy(&mut file, &mut HashSink(&mut hash))?;
                file.seek(SeekFrom::Start(offset))?;
                cur = Some(Open { index: i, file, hash, len: offset });
            }
            Frame::Data(d) => {
                let o = cur.as_mut().ok_or_else(|| bad("data outside a file"))?;
                o.len += d.len() as u64;
                if o.len > t.files[o.index].size {
                    return Err(bad("more data than announced"));
                }
                o.file.write_all(&d)?;
                o.hash.update(&d);
                t.done.fetch_add(d.len() as u64, Ordering::Relaxed);
            }
            Frame::Msg(Msg::FileEnd { index, sha256 }) => {
                let o = cur.take().filter(|o| o.index == index as usize).ok_or_else(|| bad("unexpected FILE_END"))?;
                let part = dir.join(o.index.to_string());
                let good = o.len == t.files[o.index].size && hex::encode(o.hash.finalize()) == sha256;
                drop(o.file);
                if good {
                    let dst = t.dir.lock().unwrap().join(names::sanitize(&t.files[o.index].name)?);
                    let placed = names::place(&part, &dst)?;
                    t.m.lock().unwrap().finished[o.index] = Some(placed);
                } else {
                    std::fs::remove_file(&part)?;
                    t.done.fetch_sub(o.len, Ordering::Relaxed);
                }
                let error = if good { String::new() } else { "the file arrived damaged".into() };
                if out.blocking_send(Msg::FileResult { index, ok: good, error }).is_err() {
                    return Err(Error::Cancelled);
                }
            }
            Frame::Msg(Msg::TransferComplete { .. }) if cur.is_none() => return Ok(()),
            _ => return Err(bad("unexpected message during transfer")),
        }
    }
    Err(Error::Cancelled)
}

struct HashSink<'a>(&'a mut Sha256);
impl Write for HashSink<'_> {
    fn write(&mut self, b: &[u8]) -> std::io::Result<usize> {
        self.0.update(b);
        Ok(b.len())
    }
    fn flush(&mut self) -> std::io::Result<()> {
        Ok(())
    }
}
