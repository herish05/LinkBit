//! A running device: listener, sessions, trust, pairing and message routing.

use crate::channel::{Conn, Hello};
use crate::discovery::{local_addrs, Change, Discovery, Nearby};
use crate::identity::Identity;
use crate::pairing::{self, QrOffer, QrPayload};
use crate::select::{best, Candidate, Transport};
use crate::store::{Store, TrustedDevice};
use crate::transfer::{Transfer, TransferView};
use crate::wire::*;
use crate::{adb, share, Error, Result};
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet, VecDeque};
use std::net::SocketAddr;
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tokio::net::TcpListener;
use tokio::sync::{broadcast, mpsc, oneshot, watch, Semaphore};
use tokio::time::timeout;
use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};

const PING_EVERY: Duration = Duration::from_secs(5);
const DEAD_AFTER: Duration = Duration::from_secs(16);

pub struct NodeConfig {
    pub name: String,
    pub kind: String,
    pub os: String,
    pub data_dir: PathBuf,
    pub download_dir: PathBuf,
    /// 0 picks a free port. A busy port also falls back to a free one.
    pub port: u16,
    pub discovery: bool,
    pub usb: bool,
    pub identity: Identity,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct Settings {
    pub device_name: String,
    pub download_dir: PathBuf,
    /// Extra folders paired devices may browse, besides the download folder.
    pub shared_dirs: Vec<PathBuf>,
    pub chunk_kib: u32,
    pub accept_clipboard: bool,
    /// Links from paired devices open in the browser without asking.
    pub open_links: bool,
    /// Show the phone's notifications as notifications of this computer.
    pub show_notes: bool,
    /// Android packages that never alert here.
    pub muted_apps: Vec<String>,
    /// Text copied here goes to connected phones by itself.
    pub share_clipboard: bool,
    /// Closing the window keeps the connection.
    pub keep_running: bool,
    /// Ids of the phones that may move the mouse and type here.
    pub pointer_from: Vec<String>,
    /// The camera may look for a hand while another device holds something.
    pub hand: bool,
    /// The camera also looks at other times, so things can be grabbed here.
    pub hand_watch: bool,
    /// Waves and two fingers count too.
    pub hand_more: bool,
}

impl Default for Settings {
    fn default() -> Self {
        Self {
            device_name: String::new(), download_dir: PathBuf::new(), shared_dirs: vec![],
            chunk_kib: 1024, accept_clipboard: true, open_links: true,
            show_notes: true, muted_apps: vec![], share_clipboard: false, keep_running: true, pointer_from: vec![],
            hand: false, hand_watch: false, hand_more: false,
        }
    }
}

impl Settings {
    pub fn roots(&self) -> Vec<PathBuf> {
        std::iter::once(self.download_dir.clone()).chain(self.shared_dirs.clone()).collect()
    }
    pub fn chunk(&self) -> usize {
        (self.chunk_kib.clamp(64, 4096) as usize) << 10
    }
}

#[derive(Debug, Clone, Serialize)]
#[serde(tag = "event", rename_all = "snake_case")]
pub enum Event {
    /// Paired, connected or nearby devices changed; re-read `snapshot()`.
    Devices,
    Transfer { transfer: TransferView },
    PairingCode { device: DeviceInfo, code: String },
    Paired { device: DeviceInfo },
    PairingFailed { code: String, message: String },
    Clipboard { from: String, text: String },
    /// A picture was copied on the other device; checked to be a PNG or JPEG.
    Picture { from: String, #[serde(skip)] data: Arc<Vec<u8>> },
    /// A phone wants to control the mouse and keyboard, and nobody has allowed it yet.
    PointerAsk { from: String },
    /// Another device holds something that can be dropped here; `id` 0 means no longer.
    HandHold { from: String, id: u64, what: String },
    /// Another device took what is held here.
    HandTaken { by: String },
    /// An open hand is in front of that device: something may be held there soon.
    HandNear { from: String },
    OpenLink { from: String, url: String },
    /// The phone started or stopped making its "find me" sound.
    Ring { from: String, on: bool },
    Note { from: String, note: Note },
    NoteGone { from: String, id: String },
    NowPlaying { from: String, media: Option<NowPlaying> },
    PlayMedia { from: String, item: MediaItem },
    StopMedia { from: String },
    Screen { from: String, state: String, detail: String },
    Notice { code: String, message: String },
}

/// Notifications kept per phone.
const MAX_NOTES: usize = 200;

#[derive(Debug, Clone, Serialize)]
pub struct Link {
    pub transport: Transport,
    pub address: String,
    pub rtt_ms: Option<f64>,
    pub bps: Option<f64>,
}

#[derive(Debug, Clone, Default, Serialize)]
pub struct PeerStatus {
    pub battery: Option<u8>,
    pub charging: Option<bool>,
    pub free_bytes: Option<u64>,
    pub remote_input: bool,
}

#[derive(Debug, Clone, Serialize)]
pub struct DeviceView {
    #[serde(flatten)]
    pub device: TrustedDevice,
    pub links: Vec<Link>,
    pub status: Option<PeerStatus>,
}

#[derive(Debug, Clone, Serialize)]
pub struct Snapshot {
    pub me: DeviceInfo,
    pub addresses: Vec<String>,
    pub port: u16,
    pub devices: Vec<DeviceView>,
    /// Discovered but not paired.
    pub nearby: Vec<Nearby>,
    pub usb: adb::UsbStatus,
}

pub(crate) struct Session {
    pub peer: String,
    pub transport: Transport,
    pub dialled: bool,
    pub remote: SocketAddr,
    opened: Instant,
    tx: mpsc::Sender<Msg>,
    rtt: Mutex<Option<f64>>,
    close: watch::Sender<bool>,
}

#[derive(Default)]
struct LinkStat {
    bps: Option<f64>,
    drops: VecDeque<Instant>,
}

pub struct Screen {
    pub peer: String,
    pub meta: Mutex<String>,
    pub tx: broadcast::Sender<Arc<Vec<u8>>>,
    /// Counts the channels that carried this picture; only the newest one counts.
    turn: AtomicU64,
}

/// How long a mirror waits for the phone to come back over another link.
const SCREEN_GRACE: Duration = Duration::from_secs(12);

pub struct Node {
    pub(crate) id: Identity,
    me: Mutex<DeviceInfo>,
    pub(crate) store: Store,
    pub(crate) settings: Mutex<Settings>,
    pub port: u16,
    pub(crate) events: broadcast::Sender<Event>,
    sessions: Mutex<Vec<Arc<Session>>>,
    stats: Mutex<HashMap<(String, Transport), LinkStat>>,
    status: Mutex<HashMap<String, PeerStatus>>,
    nearby: Mutex<HashMap<String, Nearby>>,
    dialling: Mutex<HashSet<String>>,
    /// Devices the user disconnected; not redialled until asked.
    held: Mutex<HashSet<String>>,
    waiting: Mutex<HashMap<String, (String, oneshot::Sender<Conn>)>>,
    requests: Mutex<HashMap<u64, (String, oneshot::Sender<Msg>)>>,
    pub(crate) pulls: Mutex<HashMap<u64, String>>,
    /// What each phone shows and plays right now, for a window that opens later.
    notes: Mutex<HashMap<String, Vec<Note>>>,
    playing: Mutex<HashMap<String, NowPlaying>>,
    #[allow(clippy::type_complexity)]
    pointer: Mutex<Option<Box<dyn Fn(&str, &str, f32, f32, &str) + Send>>>,
    /// What was grabbed here, until another device takes it.
    in_hand: Mutex<Option<(u64, PathBuf, Instant)>>,
    next_req: AtomicU64,
    qr: Mutex<Option<QrOffer>>,
    sas: Mutex<Option<oneshot::Sender<bool>>>,
    pair_failures: Mutex<VecDeque<Instant>>,
    pub(crate) transfers: Mutex<HashMap<String, Arc<Transfer>>>,
    revoked: broadcast::Sender<String>,
    usb: Mutex<adb::UsbStatus>,
    discovery: Mutex<Option<Discovery>>,
    pub(crate) media_pool: Mutex<HashMap<String, Vec<Conn>>>,
    pub(crate) screen: Mutex<Option<Arc<Screen>>>,
    stop: watch::Sender<bool>,
}

/// Reads the certificate and key, creating them on first run. `secret` stores
/// the private key; the desktop passes the OS keyring, tests a file.
pub fn load_identity(
    cert_path: &std::path::Path,
    load: impl Fn() -> Result<Option<Vec<u8>>>,
    save: impl Fn(&[u8]) -> Result<()>,
) -> Result<Identity> {
    if let (Ok(cert), Some(key)) = (std::fs::read(cert_path), load()?) {
        return Identity::from_der(cert, key);
    }
    let id = Identity::generate()?;
    save(id.key_der())?;
    std::fs::write(cert_path, id.cert_der())?;
    Ok(id)
}

/// Owner-only key file: the fallback when no OS keyring exists.
pub fn file_identity(dir: &std::path::Path) -> Result<Identity> {
    std::fs::create_dir_all(dir)?;
    let p = dir.join("device.key");
    load_identity(
        &dir.join("device.crt"),
        || match std::fs::read(&p) {
            Ok(k) => Ok(Some(k)),
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(None),
            Err(e) => Err(e.into()),
        },
        |k| write_private(&p, k),
    )
}

fn write_private(p: &std::path::Path, k: &[u8]) -> Result<()> {
    use std::io::Write;
    let mut o = std::fs::OpenOptions::new();
    o.write(true).create(true).truncate(true);
    #[cfg(unix)]
    std::os::unix::fs::OpenOptionsExt::mode(&mut o, 0o600);
    Ok(o.open(p)?.write_all(k)?)
}

impl Node {
    pub async fn start(cfg: NodeConfig) -> Result<Arc<Node>> {
        std::fs::create_dir_all(&cfg.data_dir)?;
        // History and paired devices are nobody else's business on a shared computer.
        #[cfg(unix)]
        std::fs::set_permissions(&cfg.data_dir, std::os::unix::fs::PermissionsExt::from_mode(0o700))?;
        let store = Store::open(&cfg.data_dir.join("mdlink.db"))?;
        let mut settings: Settings = store.setting("settings")?
            .and_then(|s| serde_json::from_str(&s).ok()).unwrap_or_default();
        if settings.device_name.is_empty() {
            settings.device_name = cfg.name.clone();
        }
        if settings.download_dir.as_os_str().is_empty() {
            settings.download_dir = cfg.download_dir.clone();
        }
        std::fs::create_dir_all(&settings.download_dir)?;
        let listener = match TcpListener::bind(("0.0.0.0", cfg.port)).await {
            Ok(l) => l,
            Err(_) if cfg.port != 0 => TcpListener::bind(("0.0.0.0", 0)).await?,
            Err(e) => return Err(e.into()),
        };
        let port = listener.local_addr()?.port();
        let me = DeviceInfo { id: cfg.identity.id.clone(), name: settings.device_name.clone(), kind: cfg.kind, os: cfg.os };
        let transfers = crate::transfer::restore(&store)?;
        let node = Arc::new(Node {
            id: cfg.identity, me: Mutex::new(me.clone()), store, settings: Mutex::new(settings), port,
            events: broadcast::channel(1024).0,
            sessions: Default::default(), stats: Default::default(), status: Default::default(),
            nearby: Default::default(), dialling: Default::default(), held: Default::default(),
            waiting: Default::default(), requests: Default::default(), pulls: Default::default(),
            notes: Default::default(), playing: Default::default(), pointer: Default::default(), in_hand: Default::default(),
            next_req: AtomicU64::new(1), qr: Default::default(), sas: Default::default(),
            pair_failures: Default::default(), transfers: Mutex::new(transfers),
            revoked: broadcast::channel(16).0, usb: Default::default(), discovery: Default::default(),
            media_pool: Default::default(), screen: Default::default(), stop: watch::channel(false).0,
        });

        node.spawn_until_stop(node.clone().listen(listener));
        node.spawn_until_stop(node.clone().keep_connected());
        if cfg.usb {
            let n = node.clone();
            node.spawn_until_stop(async move {
                let m = n.clone();
                adb::watch(port, move |s| {
                    *m.usb.lock().unwrap() = s;
                    m.emit(Event::Devices);
                }).await
            });
        }
        if cfg.discovery {
            let (tx, mut rx) = mpsc::unbounded_channel();
            match Discovery::start(&me, port, tx) {
                Ok(d) => *node.discovery.lock().unwrap() = Some(d),
                Err(e) => node.notice(&e),
            }
            let n = node.clone();
            node.spawn_until_stop(async move {
                while let Some(c) = rx.recv().await {
                    {
                        let mut near = n.nearby.lock().unwrap();
                        match c {
                            Change::Up(d) => { near.insert(d.info.id.clone(), d); }
                            Change::Down(s) => near.retain(|_, d| d.service != s),
                        }
                    }
                    n.emit(Event::Devices);
                    n.dial_missing();
                }
            });
        }
        Ok(node)
    }

    fn spawn_until_stop(&self, f: impl std::future::Future<Output = ()> + Send + 'static) {
        let mut stop = self.stop.subscribe();
        tokio::spawn(async move {
            tokio::select! { _ = f => {}, _ = stop.wait_for(|s| *s) => {} }
        });
    }

    pub fn shutdown(&self) {
        let _ = self.stop.send(true);
        if let Some(d) = self.discovery.lock().unwrap().take() {
            d.stop();
        }
        for s in self.sessions.lock().unwrap().iter() {
            let _ = s.close.send(true);
        }
        self.media_pool.lock().unwrap().clear();
    }

    pub fn subscribe(&self) -> broadcast::Receiver<Event> {
        self.events.subscribe()
    }
    pub(crate) fn emit(&self, e: Event) {
        let _ = self.events.send(e);
    }
    pub(crate) fn notice(&self, e: &Error) {
        self.emit(Event::Notice { code: e.code().into(), message: e.to_string() });
    }
    pub fn info(&self) -> DeviceInfo {
        self.me.lock().unwrap().clone()
    }
    pub fn settings(&self) -> Settings {
        self.settings.lock().unwrap().clone()
    }

    pub fn update_settings(&self, mut s: Settings) -> Result<()> {
        s.device_name = s.device_name.trim().chars().take(64).collect();
        if s.device_name.is_empty() {
            return Err(Error::Other("the device name cannot be empty".into()));
        }
        std::fs::create_dir_all(&s.download_dir)?;
        self.store.set_setting("settings", &serde_json::to_string(&s)?)?;
        self.me.lock().unwrap().name = s.device_name.clone();
        *self.settings.lock().unwrap() = s;
        if let Some(d) = self.discovery.lock().unwrap().as_ref() {
            d.announce(&self.info(), self.port)?;
        }
        self.emit(Event::Devices);
        Ok(())
    }

    pub fn notes(&self) -> HashMap<String, Vec<Note>> { self.notes.lock().unwrap().clone() }
    pub fn playing(&self) -> HashMap<String, NowPlaying> { self.playing.lock().unwrap().clone() }

    pub fn snapshot(&self) -> Result<Snapshot> {
        let sessions = self.sessions.lock().unwrap().clone();
        let status = self.status.lock().unwrap().clone();
        let devices = self.store.devices()?.into_iter().map(|device| {
            let links = sessions.iter().filter(|s| s.peer == device.info.id).map(|s| Link {
                transport: s.transport,
                address: s.remote.ip().to_string(),
                rtt_ms: *s.rtt.lock().unwrap(),
                bps: self.measured(&s.peer, s.transport),
            }).collect();
            DeviceView { status: status.get(&device.info.id).cloned(), links, device }
        }).collect::<Vec<_>>();
        let nearby = self.nearby.lock().unwrap().values()
            .filter(|n| !devices.iter().any(|d| d.device.info.id == n.info.id)).cloned().collect();
        Ok(Snapshot {
            me: self.info(), port: self.port, devices, nearby,
            addresses: local_addrs().iter().map(|a| a.to_string()).collect(),
            usb: self.usb.lock().unwrap().clone(),
        })
    }

    // ---- incoming connections ----

    async fn listen(self: Arc<Self>, l: TcpListener) {
        // Bounds the work strangers can cause before authenticating.
        let slots = Arc::new(Semaphore::new(32));
        loop {
            let Ok((tcp, _)) = l.accept().await else {
                tokio::time::sleep(Duration::from_millis(100)).await;
                continue;
            };
            let Ok(permit) = slots.clone().try_acquire_owned() else { continue };
            let n = self.clone();
            self.spawn_until_stop(async move {
                match Conn::accept(&n.id, tcp).await {
                    Ok((c, h)) => n.incoming(c, h, permit).await,
                    Err(e) => tracing::debug!(%e, "rejected connection"),
                }
            });
        }
    }

    async fn incoming(self: Arc<Self>, mut c: Conn, h: Hello, permit: tokio::sync::OwnedSemaphorePermit) {
        if h.role == Role::Pair {
            if let Err(e) = self.pair_listener(&mut c, h.device).await {
                c.refuse(&e).await;
                self.emit(Event::PairingFailed { code: e.code().into(), message: e.to_string() });
            }
            return;
        }
        if !self.trusted(&c.peer_id) {
            return c.refuse(&Error::NotTrusted).await;
        }
        drop(permit);
        if c.welcome(&self.info(), h.role).await.is_err() {
            return;
        }
        if h.role == Role::Control {
            self.held.lock().unwrap().remove(&c.peer_id);
            return self.run_session(c, h.device, false).await;
        }
        let waiter = h.channel.and_then(|id| self.waiting.lock().unwrap().remove(&id));
        match waiter {
            Some((peer, tx)) if peer == c.peer_id => { let _ = tx.send(c); }
            Some(_) => c.refuse(&Error::Identity).await,
            None => self.serve_channel(c).await,
        }
    }

    pub(crate) fn trusted(&self, id: &str) -> bool {
        matches!(self.store.device(id), Ok(Some(_)))
    }

    /// The peer opened this channel; its first message says what for.
    async fn serve_channel(self: Arc<Self>, mut c: Conn) {
        let peer = c.peer_id.clone();
        let mut revoked = self.revoked.subscribe();
        let gone = async {
            while let Ok(p) = revoked.recv().await {
                if p == peer { break }
            }
        };
        let work = async {
            match timeout(Duration::from_secs(60), c.rd.msg()).await.map_err(|_| Error::Timeout)?? {
                Msg::TransferStart { id } => self.receive(&id, c).await,
                Msg::ProbeStart => serve_probe(c).await,
                Msg::ScreenStream { width, height, codec, audio } => self.screen_in(c, width, height, codec, audio).await,
                m => {
                    let e = Error::Protocol(format!("unsupported channel purpose {m:?}").chars().take(120).collect());
                    c.refuse(&e).await;
                    Err(e)
                }
            }
        };
        tokio::select! {
            r = work => if let Err(e) = r { tracing::debug!(%e, "channel ended") },
            _ = gone => self.drop_screen(&peer),
        }
    }

    // ---- sessions ----

    /// Runs one control session to completion.
    async fn run_session(self: Arc<Self>, c: Conn, device: DeviceInfo, dialled: bool) {
        let peer = c.peer_id.clone();
        let transport = if c.remote.ip().is_loopback() { Transport::Usb } else { Transport::Network };
        let (tx, mut rx) = mpsc::channel::<Msg>(256);
        let (close, mut closed) = watch::channel(false);
        let me = Arc::new(Session {
            peer: peer.clone(), transport, dialled, remote: c.remote, opened: Instant::now(),
            tx, rtt: Mutex::new(None), close,
        });
        if !self.admit(&me) {
            return;
        }
        let endpoint = (dialled && transport == Transport::Network).then(|| c.remote.to_string());
        let _ = self.store.seen(&device, endpoint.as_deref());
        self.emit(Event::Devices);
        self.resume_transfers(&peer);

        let Conn { mut rd, mut wr, .. } = c;
        let epoch = Instant::now();
        let write = async {
            let mut tick = tokio::time::interval(PING_EVERY);
            loop {
                let m = tokio::select! {
                    m = rx.recv() => match m { Some(m) => m, None => break },
                    _ = tick.tick() => Msg::Ping { t: epoch.elapsed().as_micros() as u64 },
                };
                if wr.msg(&m).await.is_err() { break }
            }
        };
        let read = async {
            loop {
                match timeout(DEAD_AFTER, rd.msg()).await {
                    Ok(Ok(Msg::Ping { t })) => { let _ = me.tx.try_send(Msg::Pong { t }); }
                    Ok(Ok(Msg::Pong { t })) => {
                        let ms = (epoch.elapsed().as_micros() as u64).saturating_sub(t) as f64 / 1000.0;
                        let mut r = me.rtt.lock().unwrap();
                        *r = Some(r.map_or(ms, |o| o * 0.7 + ms * 0.3));
                    }
                    Ok(Ok(Msg::Unpair)) => {
                        let _ = self.forget(&peer);
                        let _ = self.revoked.send(peer.clone());
                        break true;
                    }
                    Ok(Ok(Msg::Disconnect)) => {
                        self.held.lock().unwrap().insert(peer.clone());
                        break true;
                    }
                    Ok(Ok(m)) => self.clone().handle(&me, m),
                    Ok(Err(_)) | Err(_) => break false,
                }
            }
        };
        let (clean, farewell) = tokio::select! {
            _ = write => (false, false),
            c = read => (c, false),
            _ = closed.wait_for(|c| *c) => (true, true),
        };
        if farewell {
            // Let a final UNPAIR or DISCONNECT leave before closing.
            while let Ok(m) = rx.try_recv() {
                if timeout(Duration::from_secs(1), wr.msg(&m)).await.is_err() { break }
            }
        }
        wr.close().await;
        self.sessions.lock().unwrap().retain(|s| !Arc::ptr_eq(s, &me));
        if !clean {
            self.stats.lock().unwrap().entry((peer.clone(), transport)).or_default().drops.push_back(Instant::now());
        }
        if !self.connected(&peer) {
            self.status.lock().unwrap().remove(&peer);
            self.media_pool.lock().unwrap().remove(&peer);
            // A button held on the touchpad must not stay down.
            self.point(&peer, "stop", 0.0, 0.0, "");
        }
        self.emit(Event::Devices);
    }

    /// Registers a session. If both sides dialled at once, both must keep the
    /// same connection: the one opened by the smaller id.
    fn admit(&self, new: &Arc<Session>) -> bool {
        let initiator = |s: &Session| if s.dialled { self.id.id.clone() } else { s.peer.clone() };
        let mut all = self.sessions.lock().unwrap();
        if let Some(i) = all.iter().position(|s| s.peer == new.peer && s.transport == new.transport) {
            let old = &all[i];
            if old.opened.elapsed() < Duration::from_secs(3) && initiator(old) < initiator(new) {
                return false;
            }
            let _ = old.close.send(true);
            all.remove(i);
        }
        all.push(new.clone());
        true
    }

    pub fn connected(&self, peer: &str) -> bool {
        self.sessions.lock().unwrap().iter().any(|s| s.peer == peer)
    }

    fn measured(&self, peer: &str, t: Transport) -> Option<f64> {
        self.stats.lock().unwrap().get(&(peer.to_owned(), t)).and_then(|s| s.bps)
    }

    pub(crate) fn record_speed(&self, peer: &str, t: Transport, bps: f64) {
        let mut st = self.stats.lock().unwrap();
        let e = st.entry((peer.to_owned(), t)).or_default();
        e.bps = Some(e.bps.map_or(bps, |o| o * 0.5 + bps * 0.5));
    }

    pub(crate) fn session(&self, peer: &str) -> Result<Arc<Session>> {
        let all: Vec<_> = self.sessions.lock().unwrap().iter().filter(|s| s.peer == peer).cloned().collect();
        let mut stats = self.stats.lock().unwrap();
        let cands: Vec<Candidate> = all.iter().map(|s| {
            let st = stats.entry((s.peer.clone(), s.transport)).or_default();
            st.drops.retain(|t| t.elapsed() < Duration::from_secs(300));
            Candidate { transport: s.transport, bps: st.bps, rtt_ms: *s.rtt.lock().unwrap(), drops: st.drops.len() as u32 }
        }).collect();
        best(&cands).map(|i| all[i].clone()).ok_or(Error::Unreachable)
    }

    /// With several links and no measurements, probes each before a big transfer.
    pub(crate) async fn session_for(self: &Arc<Self>, peer: &str, bytes: u64) -> Result<Arc<Session>> {
        let all: Vec<_> = self.sessions.lock().unwrap().iter().filter(|s| s.peer == peer).cloned().collect();
        if all.len() > 1 && bytes > 64 << 20 {
            for s in all {
                if self.measured(peer, s.transport).is_none() {
                    if let Ok(Ok(bps)) = timeout(Duration::from_secs(5), self.probe(&s)).await {
                        self.record_speed(peer, s.transport, bps);
                    }
                }
            }
        }
        self.session(peer)
    }

    pub async fn send(&self, peer: &str, m: Msg) -> Result<()> {
        self.session(peer)?.tx.send(m).await.map_err(|_| Error::Unreachable)
    }

    async fn request(&self, peer: &str, make: impl FnOnce(u64) -> Msg) -> Result<Msg> {
        let req = self.next_req();
        let (tx, rx) = oneshot::channel();
        self.requests.lock().unwrap().insert(req, (peer.to_owned(), tx));
        let sent = self.send(peer, make(req)).await;
        let out = match sent {
            Ok(()) => timeout(Duration::from_secs(20), rx).await.map_err(|_| Error::Timeout)
                .and_then(|r| r.map_err(|_| Error::Unreachable)),
            Err(e) => Err(e),
        };
        self.requests.lock().unwrap().remove(&req);
        out
    }

    pub(crate) fn next_req(&self) -> u64 {
        self.next_req.fetch_add(1, Ordering::Relaxed)
    }

    fn reply(&self, peer: &str, req: u64, m: Msg) {
        let mut r = self.requests.lock().unwrap();
        // Only the device that was asked may answer.
        if r.get(&req).is_some_and(|(p, _)| p == peer) {
            let _ = r.remove(&req).unwrap().1.send(m);
        }
    }

    /// Opens a data channel over the same path as `s`. Whoever dialled the
    /// session dials again, because only that direction is known to work.
    pub(crate) async fn open_channel(&self, s: &Session) -> Result<Conn> {
        let id = pairing::random_hex::<16>();
        if s.dialled {
            return Ok(Conn::dial(&self.id, &self.info(), s.remote, Some(&s.peer), Role::Channel, Some(id)).await?.0);
        }
        let (tx, rx) = oneshot::channel();
        self.waiting.lock().unwrap().insert(id.clone(), (s.peer.clone(), tx));
        let asked = s.tx.send(Msg::OpenChannel { channel: id.clone() }).await;
        let r = timeout(Duration::from_secs(10), rx).await;
        self.waiting.lock().unwrap().remove(&id);
        asked.map_err(|_| Error::Unreachable)?;
        r.map_err(|_| Error::Timeout)?.map_err(|_| Error::Unreachable)
    }

    fn handle(self: Arc<Self>, s: &Arc<Session>, m: Msg) {
        let peer = s.peer.clone();
        match m {
            Msg::OpenChannel { channel } if s.dialled => {
                let (n, s) = (self.clone(), s.clone());
                self.spawn_until_stop(async move {
                    match Conn::dial(&n.id, &n.info(), s.remote, Some(&s.peer), Role::Channel, Some(channel)).await {
                        Ok((c, _)) => n.serve_channel(c).await,
                        Err(e) => tracing::warn!(%e, "cannot open requested channel"),
                    }
                });
            }
            Msg::DeviceStatus { battery, charging, free_bytes, remote_input } => {
                self.status.lock().unwrap().insert(peer, PeerStatus { battery, charging, free_bytes, remote_input });
                self.emit(Event::Devices);
            }
            Msg::TransferRequest { id, files, resume, pull } => self.transfer_request(&peer, id, files, resume, pull),
            Msg::TransferAccept { id, offsets } => self.transfer_accepted(&peer, &id, offsets),
            Msg::TransferReject { id, reason } => self.transfer_rejected(&peer, &id, reason),
            Msg::TransferPause { id } => self.transfer_remote_pause(&peer, &id),
            Msg::TransferResume { id } => self.transfer_remote_resume(&peer, &id),
            Msg::TransferCancel { id } => self.transfer_remote_cancel(&peer, &id),
            Msg::ClipboardUpdate { text } => {
                if self.settings.lock().unwrap().accept_clipboard {
                    self.emit(Event::Clipboard { from: peer, text });
                }
            }
            Msg::ClipboardImage { data, .. } => {
                if !self.settings.lock().unwrap().accept_clipboard { return }
                match picture(&data) {
                    Some(data) => self.emit(Event::Picture { from: peer, data: Arc::new(data) }),
                    None => tracing::debug!("ignored a clipboard picture that is not one"),
                }
            }
            Msg::Capture { req, .. } => {
                let _ = s.tx.try_send(Msg::FsEntries { req, entries: vec![], error: Some("this device has no camera to use".into()) });
            }
            Msg::HandHold { id, what } => self.emit(Event::HandHold { from: peer, id, what }),
            Msg::HandNear => self.emit(Event::HandNear { from: peer }),
            Msg::HandTake { req, id } => {
                let mine = {
                    let mut h = self.in_hand.lock().unwrap();
                    if h.as_ref().is_some_and(|h| h.0 == id && h.2.elapsed().as_secs() < HOLD_SECONDS) { h.take() } else { None }
                };
                let n = self.clone();
                self.spawn_until_stop(async move {
                    let r = match mine {
                        Some((_, path, _)) => {
                            n.tell_hand(0, "", Some(&peer)).await;
                            n.send_files_as(&peer, vec![path], Some(req)).await.map(|_| n.emit(Event::HandTaken { by: peer.clone() }))
                        }
                        None => Err(Error::NotFound("nothing is held there any more. Grab it again".into())),
                    };
                    if let Err(e) = r {
                        let _ = n.send(&peer, Msg::FsEntries { req, entries: vec![], error: Some(e.to_string()) }).await;
                    }
                });
            }
            Msg::Pointer { action, dx, dy, text } => {
                let allowed = self.settings.lock().unwrap().pointer_from.contains(&peer);
                if action != "start" {
                    if allowed && dx.is_finite() && dy.is_finite() && text.len() <= 4096 { self.point(&peer, &action, dx, dy, &text); }
                    return;
                }
                let state = if self.pointer.lock().unwrap().is_none() { "unsupported" } else if allowed { "allowed" } else { "asking" };
                let _ = s.tx.try_send(Msg::PointerState { state: state.into() });
                if state == "asking" { self.emit(Event::PointerAsk { from: peer }); }
            }
            Msg::OpenLink { url } => {
                if crate::names::web_link(&url) {
                    self.emit(Event::OpenLink { from: peer, url });
                }
            }
            Msg::Notification { note } => {
                {
                    let mut all = self.notes.lock().unwrap();
                    let list = all.entry(peer.clone()).or_default();
                    list.retain(|n| n.id != note.id);
                    list.push(note.clone());
                    if list.len() > MAX_NOTES { list.remove(0); }
                }
                self.emit(Event::Note { from: peer, note });
            }
            Msg::NotificationGone { id } => {
                if let Some(list) = self.notes.lock().unwrap().get_mut(&peer) {
                    list.retain(|n| !id.is_empty() && n.id != id);
                }
                self.emit(Event::NoteGone { from: peer, id });
            }
            Msg::NowPlaying { media } => {
                match &media {
                    Some(m) => self.playing.lock().unwrap().insert(peer.clone(), m.clone()),
                    None => self.playing.lock().unwrap().remove(&peer),
                };
                self.emit(Event::NowPlaying { from: peer, media });
            }
            Msg::Ring { on } => self.emit(Event::Ring { from: peer, on }),
            Msg::FsList { req, path } => {
                let (n, roots) = (self.clone(), self.settings().roots());
                self.spawn_until_stop(async move {
                    let r = tokio::task::spawn_blocking(move || share::list(&roots, &path)).await;
                    let m = match r.unwrap_or(Err(Error::Cancelled)) {
                        Ok(entries) => Msg::FsEntries { req, entries, error: None },
                        Err(e) => Msg::FsEntries { req, entries: vec![], error: Some(e.to_string()) },
                    };
                    let _ = n.send(&peer, m).await;
                });
            }
            Msg::FsPull { req, paths } => {
                let (n, roots) = (self.clone(), self.settings().roots());
                self.spawn_until_stop(async move {
                    let r = match paths.iter().map(|p| share::resolve(&roots, p)).collect::<Result<Vec<_>>>() {
                        Ok(abs) => n.send_files_as(&peer, abs, Some(req)).await.map(|_| ()),
                        Err(e) => Err(e),
                    };
                    if let Err(e) = r {
                        let _ = n.send(&peer, Msg::FsEntries { req, entries: vec![], error: Some(e.to_string()) }).await;
                    }
                });
            }
            Msg::FsEntries { req, .. } if self.pulls.lock().unwrap().contains_key(&req) => {
                self.pulls.lock().unwrap().remove(&req);
                if let Msg::FsEntries { error: Some(message), .. } = m {
                    self.emit(Event::Notice { code: "PULL_FAILED".into(), message });
                }
            }
            Msg::FsEntries { req, .. } | Msg::MediaItems { req, .. } => self.reply(&peer, req, m),
            Msg::MediaList { req, .. } => {
                let _ = s.tx.try_send(Msg::MediaItems { req, items: vec![], total: 0, error: Some("this device does not offer a media library".into()) });
            }
            Msg::StartMediaStream { item } => self.emit(Event::PlayMedia { from: peer, item }),
            Msg::StopMediaStream => self.emit(Event::StopMedia { from: peer }),
            Msg::ScreenState { state, detail } => {
                if matches!(state.as_str(), "stopped" | "error" | "denied") { self.drop_screen(&peer); }
                self.emit(Event::Screen { from: peer, state, detail })
            }
            Msg::StartScreenStream { .. } => {
                let _ = s.tx.try_send(Msg::ScreenState { state: "error".into(), detail: "This device cannot share its screen.".into() });
            }
            m => tracing::debug!(?m, "ignored message"),
        }
    }

    // ---- connecting ----

    async fn keep_connected(self: Arc<Self>) {
        let mut tick = tokio::time::interval(Duration::from_secs(6));
        loop {
            tick.tick().await;
            self.dial_missing();
        }
    }

    fn dial_missing(self: &Arc<Self>) {
        for d in self.store.devices().unwrap_or_default() {
            let id = d.info.id.clone();
            let have = self.sessions.lock().unwrap().iter().any(|s| s.peer == id && s.transport == Transport::Network);
            if have || self.held.lock().unwrap().contains(&id) || !self.dialling.lock().unwrap().insert(id.clone()) {
                continue;
            }
            let n = self.clone();
            self.spawn_until_stop(async move {
                let _ = n.dial_known(&d).await;
                n.dialling.lock().unwrap().remove(&id);
            });
        }
    }

    fn endpoints(&self, d: &TrustedDevice) -> Vec<SocketAddr> {
        let mut v = self.nearby.lock().unwrap().get(&d.info.id).map(|n| n.addrs.clone()).unwrap_or_default();
        if let Some(e) = d.endpoint.as_ref().and_then(|e| e.parse().ok()) {
            if !v.contains(&e) {
                v.push(e);
            }
        }
        v
    }

    async fn dial_known(self: &Arc<Self>, d: &TrustedDevice) -> Result<()> {
        let mut last = Error::Unreachable;
        for a in self.endpoints(d) {
            match self.connect_to(&d.info.id, a).await {
                Ok(()) => return Ok(()),
                Err(e) => last = e,
            }
        }
        Err(last)
    }

    /// Opens a control session to a paired device at a known address.
    pub async fn connect_to(self: &Arc<Self>, id: &str, addr: SocketAddr) -> Result<()> {
        let r = Conn::dial(&self.id, &self.info(), addr, Some(id), Role::Control, None).await;
        if let Err(Error::Remote { code, .. }) = &r {
            if code == "NOT_TRUSTED" {
                // The other side removed us; say so instead of retrying forever.
                self.forget(id)?;
                self.emit(Event::Devices);
                self.emit(Event::Notice { code: "REVOKED".into(), message: "A device removed this pairing. Pair again to reconnect.".into() });
            }
        }
        let (c, device) = r?;
        if !self.trusted(id) {
            return Err(Error::NotTrusted);
        }
        let n = self.clone();
        self.spawn_until_stop(async move { n.run_session(c, device, true).await });
        Ok(())
    }

    pub async fn connect(self: &Arc<Self>, id: &str) -> Result<()> {
        self.held.lock().unwrap().remove(id);
        let d = self.store.device(id)?.ok_or(Error::NotTrusted)?;
        self.dial_known(&d).await
    }

    pub async fn disconnect(&self, id: &str) {
        self.held.lock().unwrap().insert(id.to_owned());
        self.finish_sessions(id, Msg::Disconnect).await;
    }

    async fn finish_sessions(&self, id: &str, last: Msg) {
        let all: Vec<_> = self.sessions.lock().unwrap().iter().filter(|s| s.peer == id).cloned().collect();
        for s in all {
            let _ = s.tx.send(last.clone()).await;
            let _ = s.close.send(true);
        }
    }

    /// Forgets the device and everything it was allowed to do.
    fn forget(&self, id: &str) -> Result<()> {
        self.store.forget(id)?;
        if self.settings.lock().unwrap().pointer_from.iter().any(|p| p == id) { self.set_pointer(id, false)?; }
        Ok(())
    }

    /// Revokes trust and cuts every open connection to the device.
    pub async fn unpair(&self, id: &str) -> Result<()> {
        self.forget(id)?;
        self.finish_sessions(id, Msg::Unpair).await;
        let _ = self.revoked.send(id.to_owned());
        self.media_pool.lock().unwrap().remove(id);
        self.stop_transfers_with(id);
        self.emit(Event::Devices);
        Ok(())
    }

    pub fn rename(&self, id: &str, alias: &str) -> Result<()> {
        let a: String = alias.trim().chars().take(64).collect();
        self.store.set_alias(id, (!a.is_empty()).then_some(a.as_str()))?;
        self.emit(Event::Devices);
        Ok(())
    }

    pub fn set_auto_accept(&self, id: &str, on: bool) -> Result<()> {
        self.store.set_auto_accept(id, on)?;
        self.emit(Event::Devices);
        Ok(())
    }

    // ---- pairing ----

    /// Text for a QR code. Valid once, for two minutes; replaces any earlier one.
    pub fn new_qr(&self) -> String {
        let offer = QrOffer::new();
        let uri = QrPayload {
            id: self.id.id.clone(), secret: offer.secret.clone(), name: self.info().name, port: self.port,
            hosts: local_addrs().iter().map(|a| a.to_string()).collect(),
        }.to_uri();
        *self.qr.lock().unwrap() = Some(offer);
        uri
    }

    pub fn cancel_qr(&self) {
        *self.qr.lock().unwrap() = None;
    }

    fn paired(&self, d: &DeviceInfo) -> Result<()> {
        self.store.trust(d)?;
        self.held.lock().unwrap().remove(&d.id);
        self.emit(Event::Paired { device: d.clone() });
        self.emit(Event::Devices);
        Ok(())
    }

    fn pairing_failed(&self) {
        let mut f = self.pair_failures.lock().unwrap();
        f.push_back(Instant::now());
    }

    async fn pair_listener(&self, c: &mut Conn, device: DeviceInfo) -> Result<()> {
        {
            let mut f = self.pair_failures.lock().unwrap();
            f.retain(|t| t.elapsed() < Duration::from_secs(60));
            if f.len() >= 5 {
                return Err(Error::Pairing("too many failed attempts; wait a minute".into()));
            }
        }
        c.welcome(&self.info(), Role::Pair).await?;
        let first = timeout(Duration::from_secs(20), c.rd.msg()).await.map_err(|_| Error::Timeout)??;
        match first {
            Msg::PairQr { proof } => {
                let ok = {
                    let mut q = self.qr.lock().unwrap();
                    let secret = q.as_ref().filter(|o| o.valid()).map(|o| o.secret.clone());
                    // Taken on success, so a photographed code cannot be reused.
                    secret.filter(|s| pairing::eq(&proof, &pairing::qr_proof(s, "scanner", &device.id, &self.id.id)))
                        .inspect(|_| *q = None)
                };
                let Some(secret) = ok else {
                    self.pairing_failed();
                    return Err(Error::Pairing("the QR code is wrong or has expired".into()));
                };
                let proof = pairing::qr_proof(&secret, "shower", &device.id, &self.id.id);
                // Trust first: the scanner reconnects as soon as it reads the reply.
                self.paired(&device)?;
                c.wr.msg(&Msg::PairQrOk { proof }).await
            }
            Msg::PairCommit { commit } => {
                let mine = pairing::random_hex::<32>();
                c.wr.msg(&Msg::PairNonce { nonce: mine.clone() }).await?;
                let Msg::PairReveal { nonce } = timeout(Duration::from_secs(20), c.rd.msg()).await.map_err(|_| Error::Timeout)?? else {
                    return Err(Error::Protocol("expected PAIR_REVEAL".into()));
                };
                if !pairing::eq(&commit, &pairing::commit(&nonce)) {
                    self.pairing_failed();
                    return Err(Error::Pairing("the other device sent inconsistent data".into()));
                }
                let code = pairing::sas_code(&device.id, &self.id.id, &nonce, &mine);
                self.confirm_code(c, device, code).await
            }
            _ => Err(Error::Protocol("unexpected pairing message".into())),
        }
    }

    /// Shows the code and waits until both people have confirmed it.
    async fn confirm_code(&self, c: &mut Conn, device: DeviceInfo, code: String) -> Result<()> {
        let (tx, rx) = oneshot::channel();
        {
            let mut slot = self.sas.lock().unwrap();
            if slot.as_ref().is_some_and(|s| !s.is_closed()) {
                return Err(Error::Pairing("another pairing is already in progress".into()));
            }
            *slot = Some(tx);
        }
        self.emit(Event::PairingCode { device: device.clone(), code });
        let Conn { rd, wr, .. } = c;
        let local = async {
            let yes = rx.await.unwrap_or(false);
            wr.msg(&Msg::PairConfirm { accept: yes }).await?;
            if yes { Ok(()) } else { Err(Error::Pairing("the code was rejected on this device".into())) }
        };
        let remote = async {
            match rd.msg().await? {
                Msg::PairConfirm { accept: true } => Ok(()),
                Msg::PairConfirm { .. } => Err(Error::Pairing("the code was rejected on the other device".into())),
                _ => Err(Error::Protocol("unexpected pairing message".into())),
            }
        };
        let r = timeout(Duration::from_secs(90), async { tokio::try_join!(local, remote) }).await;
        *self.sas.lock().unwrap() = None;
        match r {
            Ok(Ok(_)) => self.paired(&device),
            Ok(Err(e)) => { self.pairing_failed(); Err(e) }
            Err(_) => { self.pairing_failed(); Err(Error::Timeout) }
        }
    }

    /// The user's answer to `Event::PairingCode`.
    pub fn answer_code(&self, accept: bool) {
        if let Some(tx) = self.sas.lock().unwrap().take() {
            let _ = tx.send(accept);
        }
    }

    /// Pairs from scanned QR text, then connects.
    pub async fn pair_with_qr(self: &Arc<Self>, uri: &str) -> Result<DeviceInfo> {
        let q = QrPayload::parse(uri)?;
        let mut last = Error::Unreachable;
        for h in &q.hosts {
            let addr = SocketAddr::new(h.parse().map_err(|_| Error::Unreachable)?, q.port);
            match self.pair_qr_at(&q, addr).await {
                Ok(d) => {
                    self.connect_to(&d.id, addr).await?;
                    return Ok(d);
                }
                Err(e @ (Error::Remote { .. } | Error::Pairing(_))) => return Err(e),
                Err(e) => last = e,
            }
        }
        Err(last)
    }

    async fn pair_qr_at(&self, q: &QrPayload, addr: SocketAddr) -> Result<DeviceInfo> {
        let (mut c, d) = Conn::dial(&self.id, &self.info(), addr, Some(&q.id), Role::Pair, None).await?;
        c.wr.msg(&Msg::PairQr { proof: pairing::qr_proof(&q.secret, "scanner", &self.id.id, &q.id) }).await?;
        match timeout(Duration::from_secs(20), c.rd.msg()).await.map_err(|_| Error::Timeout)?? {
            Msg::PairQrOk { proof } if pairing::eq(&proof, &pairing::qr_proof(&q.secret, "shower", &self.id.id, &q.id)) => {
                self.paired(&d)?;
                Ok(d)
            }
            _ => Err(Error::Pairing("the other device could not prove its identity".into())),
        }
    }

    /// Pairs with a discovered device by comparing six-digit codes.
    pub async fn pair_nearby(self: &Arc<Self>, id: &str) -> Result<DeviceInfo> {
        let near = self.nearby.lock().unwrap().get(id).cloned().ok_or(Error::Unreachable)?;
        let mut last = Error::Unreachable;
        for a in near.addrs {
            match self.pair_code_at(a).await {
                Err(e @ (Error::Unreachable | Error::Timeout)) => last = e,
                r => return r,
            }
        }
        Err(last)
    }

    pub async fn pair_code_at(self: &Arc<Self>, addr: SocketAddr) -> Result<DeviceInfo> {
        let (mut c, d) = Conn::dial(&self.id, &self.info(), addr, None, Role::Pair, None).await?;
        let mine = pairing::random_hex::<32>();
        c.wr.msg(&Msg::PairCommit { commit: pairing::commit(&mine) }).await?;
        let Msg::PairNonce { nonce } = timeout(Duration::from_secs(20), c.rd.msg()).await.map_err(|_| Error::Timeout)?? else {
            return Err(Error::Protocol("expected PAIR_NONCE".into()));
        };
        c.wr.msg(&Msg::PairReveal { nonce: mine.clone() }).await?;
        let code = pairing::sas_code(&self.id.id, &d.id, &mine, &nonce);
        self.confirm_code(&mut c, d.clone(), code).await?;
        // The listener may store its trust a moment after us.
        for wait in [50, 300, 1000] {
            tokio::time::sleep(Duration::from_millis(wait)).await;
            match self.dial_paired(&d.id, addr).await {
                Err(Error::Remote { code, .. }) if code == "NOT_TRUSTED" => continue,
                r => return r.map(|_| d),
            }
        }
        Err(Error::NotTrusted)
    }

    async fn dial_paired(self: &Arc<Self>, id: &str, addr: SocketAddr) -> Result<()> {
        let (c, device) = Conn::dial(&self.id, &self.info(), addr, Some(id), Role::Control, None).await?;
        let n = self.clone();
        self.spawn_until_stop(async move { n.run_session(c, device, true).await });
        Ok(())
    }

    // ---- small features ----

    pub async fn list_files(&self, peer: &str, path: &str) -> Result<Vec<FsEntry>> {
        match self.request(peer, |req| Msg::FsList { req, path: path.into() }).await? {
            Msg::FsEntries { entries, error: None, .. } => Ok(entries),
            Msg::FsEntries { error: Some(e), .. } => Err(Error::Remote { code: "REMOTE_FILES".into(), message: e }),
            _ => Err(Error::Protocol("unexpected reply".into())),
        }
    }

    /// Asks the peer to send these of its shared files; they arrive as a transfer.
    /// Asks for files. The transfer that follows carries the returned number in `pull`.
    pub async fn pull_files(&self, peer: &str, paths: Vec<String>) -> Result<u64> {
        let req = self.next_req();
        self.pulls.lock().unwrap().insert(req, peer.to_owned());
        if let Err(e) = self.send(peer, Msg::FsPull { req, paths }).await {
            self.pulls.lock().unwrap().remove(&req);
            return Err(e);
        }
        Ok(req)
    }

    pub async fn list_media(&self, peer: &str, kind: &str, query: &str, offset: u32, limit: u32) -> Result<(Vec<MediaItem>, u32)> {
        let m = self.request(peer, |req| Msg::MediaList { req, kind: kind.into(), query: query.into(), offset, limit }).await?;
        match m {
            Msg::MediaItems { items, total, error: None, .. } => Ok((items, total)),
            Msg::MediaItems { error: Some(e), .. } => Err(Error::Remote { code: "MEDIA_UNAVAILABLE".into(), message: e }),
            _ => Err(Error::Protocol("unexpected reply".into())),
        }
    }

    /// Asks a phone for a new "photo" or "scan". It arrives as a transfer with this number.
    pub async fn capture(&self, peer: &str, kind: &str) -> Result<u64> {
        let req = self.next_req();
        self.pulls.lock().unwrap().insert(req, peer.to_owned());
        if let Err(e) = self.send(peer, Msg::Capture { req, kind: kind.into() }).await {
            self.pulls.lock().unwrap().remove(&req);
            return Err(e);
        }
        Ok(req)
    }

    /// Holds a file in the hand and tells every connected device. Returns how many were told.
    pub async fn grab(&self, path: PathBuf, what: &str) -> usize {
        let id = self.next_req();
        *self.in_hand.lock().unwrap() = Some((id, path, Instant::now()));
        self.tell_hand(id, what, None).await
    }

    /// Tells every connected device that a grab is likely, so that its camera is on in time.
    pub async fn hand_near(&self) {
        let peers: HashSet<String> = self.sessions.lock().unwrap().iter().map(|s| s.peer.clone()).collect();
        for p in peers { let _ = self.send(&p, Msg::HandNear).await; }
    }

    async fn tell_hand(&self, id: u64, what: &str, except: Option<&str>) -> usize {
        let peers: HashSet<String> = self.sessions.lock().unwrap().iter().map(|s| s.peer.clone()).filter(|p| Some(p.as_str()) != except).collect();
        let mut n = 0;
        for p in peers { n += usize::from(self.send(&p, Msg::HandHold { id, what: what.into() }).await.is_ok()); }
        n
    }

    /// Asks for what `peer` holds. It arrives as a transfer with this number.
    pub async fn take(&self, peer: &str, id: u64) -> Result<u64> {
        let req = self.next_req();
        self.pulls.lock().unwrap().insert(req, peer.to_owned());
        if let Err(e) = self.send(peer, Msg::HandTake { req, id }).await {
            self.pulls.lock().unwrap().remove(&req);
            return Err(e);
        }
        Ok(req)
    }

    /// `data` is a PNG or JPEG file.
    pub async fn send_picture(&self, peer: &str, data: &[u8]) -> Result<()> {
        let mime = picture_type(data).ok_or_else(|| Error::Other("this is not a picture".into()))?;
        if data.len() > crate::wire::MAX_PICTURE {
            return Err(Error::Other("the picture is too large for the clipboard. Send it as a file".into()));
        }
        self.send(peer, Msg::ClipboardImage { mime: mime.into(), data: BASE64.encode(data) }).await
    }

    // ---- touchpad ----

    /// Installs what moves the mouse. It is called in order and must not block.
    pub fn on_pointer(&self, f: impl Fn(&str, &str, f32, f32, &str) + Send + 'static) {
        *self.pointer.lock().unwrap() = Some(Box::new(f));
    }

    fn point(&self, peer: &str, action: &str, dx: f32, dy: f32, text: &str) {
        if let Some(f) = self.pointer.lock().unwrap().as_ref() { f(peer, action, dx, dy, text); }
    }

    fn set_pointer(&self, id: &str, on: bool) -> Result<()> {
        let mut s = self.settings();
        s.pointer_from.retain(|p| p != id);
        if on { s.pointer_from.push(id.to_owned()); } else { self.point(id, "stop", 0.0, 0.0, ""); }
        self.store.set_setting("settings", &serde_json::to_string(&s)?)?;
        *self.settings.lock().unwrap() = s;
        Ok(())
    }

    /// The owner's answer to `PointerAsk`, or a later change of mind.
    pub async fn allow_pointer(&self, id: &str, on: bool) -> Result<()> {
        if !self.trusted(id) { return Err(Error::NotTrusted); }
        self.set_pointer(id, on)?;
        self.emit(Event::Devices);
        // An absent phone asks again when it comes back.
        let _ = self.send(id, Msg::PointerState { state: if on { "allowed" } else { "denied" }.into() }).await;
        Ok(())
    }

    pub async fn send_clipboard(&self, peer: &str, text: String) -> Result<()> {
        if text.len() > 1 << 20 {
            return Err(Error::Other("the clipboard text is too large (limit 1 MB)".into()));
        }
        self.send(peer, Msg::ClipboardUpdate { text }).await
    }

    pub async fn open_link(&self, peer: &str, url: String) -> Result<()> {
        if !crate::names::web_link(&url) {
            return Err(Error::Other("this is not a web address. It must start with http:// or https://".into()));
        }
        self.send(peer, Msg::OpenLink { url }).await
    }

    /// Upload throughput in bytes per second over one link.
    pub(crate) async fn probe(&self, s: &Session) -> Result<f64> {
        let mut c = self.open_channel(s).await?;
        c.wr.msg(&Msg::ProbeStart).await?;
        // Random bytes, so nothing on the path can compress them.
        let mut block = vec![0u8; 256 << 10];
        getrandom::fill(&mut block).map_err(|e| Error::Other(e.to_string()))?;
        let t = Instant::now();
        // At least five blocks: the first is not counted, and may be slow.
        let mut sent = 0;
        while sent < 5 || t.elapsed() < Duration::from_millis(400) {
            c.wr.data(&block).await?;
            sent += 1;
        }
        c.wr.msg(&Msg::ProbeEnd).await?;
        match c.rd.msg().await? {
            Msg::ProbeResult { bytes, micros } if micros > 0 && bytes > 0 => Ok(bytes as f64 * 1e6 / micros as f64),
            _ => Err(Error::Protocol("bad probe result".into())),
        }
    }

    /// Measures every current link to a device.
    pub async fn measure(&self, peer: &str) -> Result<()> {
        let all: Vec<_> = self.sessions.lock().unwrap().iter().filter(|s| s.peer == peer).cloned().collect();
        if all.is_empty() {
            return Err(Error::Unreachable);
        }
        for s in all {
            let bps = timeout(Duration::from_secs(8), self.probe(&s)).await.map_err(|_| Error::Timeout)??;
            self.record_speed(peer, s.transport, bps);
        }
        self.emit(Event::Devices);
        Ok(())
    }

    /// (peer id, JSON metadata) of the running mirror stream.
    pub fn screen_info(&self) -> Option<(String, String)> {
        self.screen.lock().unwrap().as_ref().map(|s| (s.peer.clone(), s.meta.lock().unwrap().clone()))
    }

    fn drop_screen(&self, peer: &str) {
        let mut cur = self.screen.lock().unwrap();
        if cur.as_ref().is_some_and(|s| s.peer == peer) { *cur = None; }
    }

    async fn screen_in(self: &Arc<Self>, mut c: Conn, width: u32, height: u32, codec: String, audio: bool) -> Result<()> {
        let transport = if c.remote.ip().is_loopback() { Transport::Usb } else { Transport::Network };
        let meta = serde_json::json!({"width": width, "height": height, "codec": codec, "audio": audio, "transport": transport}).to_string();
        // When the phone moves between cable and Wi-Fi it opens a new channel for the
        // same picture, so whoever is watching keeps watching.
        let (sc, turn) = {
            let mut cur = self.screen.lock().unwrap();
            let sc = match cur.as_ref().filter(|s| s.peer == c.peer_id) {
                Some(s) => s.clone(),
                // About half a second of video and sound. A viewer further behind should skip, not catch up.
                None => Arc::new(Screen { peer: c.peer_id.clone(), meta: Default::default(), tx: broadcast::channel(64).0, turn: AtomicU64::new(0) }),
            };
            *sc.meta.lock().unwrap() = meta.clone();
            let turn = sc.turn.fetch_add(1, Ordering::SeqCst) + 1;
            *cur = Some(sc.clone());
            (sc, turn)
        };
        let current = |cur: &Option<Arc<Screen>>| cur.as_ref().is_some_and(|s| Arc::ptr_eq(s, &sc)) && sc.turn.load(Ordering::SeqCst) == turn;
        self.emit(Event::Screen { from: c.peer_id.clone(), state: "live".into(), detail: meta });
        let r = loop {
            match c.rd.next().await {
                Ok(_) if sc.turn.load(Ordering::SeqCst) != turn => return Ok(()),
                Ok(Frame::Data(d)) => { let _ = sc.tx.send(Arc::new(d)); }
                Ok(Frame::Msg(_)) => {}
                Err(e) => break e,
            }
        };
        if !current(&self.screen.lock().unwrap()) { return Err(r); }
        self.emit(Event::Screen { from: c.peer_id.clone(), state: "reconnecting".into(), detail: String::new() });
        tokio::time::sleep(SCREEN_GRACE).await;
        let mut cur = self.screen.lock().unwrap();
        if current(&cur) {
            *cur = None;
            self.emit(Event::Screen { from: c.peer_id.clone(), state: "stopped".into(), detail: String::new() });
        }
        Err(r)
    }
}

fn picture_type(b: &[u8]) -> Option<&'static str> {
    if b.starts_with(b"\x89PNG\r\n\x1a\n") { Some("image/png") } else if b.starts_with(&[0xff, 0xd8, 0xff]) { Some("image/jpeg") } else { None }
}

fn picture(data: &str) -> Option<Vec<u8>> {
    BASE64.decode(data).ok().filter(|b| b.len() <= crate::wire::MAX_PICTURE && picture_type(b).is_some())
}

async fn serve_probe(mut c: Conn) -> Result<()> {
    let (mut bytes, mut start) = (0u64, None);
    loop {
        match c.rd.next().await? {
            Frame::Data(d) => {
                // The clock starts after the first block, excluding setup.
                if start.is_none() { start = Some(Instant::now()) } else { bytes += d.len() as u64 }
            }
            Frame::Msg(Msg::ProbeEnd) => break,
            _ => return Err(Error::Protocol("unexpected message in probe".into())),
        }
    }
    let micros = start.map_or(0, |s| s.elapsed().as_micros() as u64);
    c.wr.msg(&Msg::ProbeResult { bytes, micros }).await
}
