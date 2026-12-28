//! Frames and messages. See docs/COMMUNICATION_PROTOCOL.md; the Kotlin twin is
//! apps/android/core/.../Wire.kt and both are checked against
//! packages/protocol/vectors.json.

use crate::{Error, Result};
use serde::{Deserialize, Serialize};
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt};

pub const VERSION: u32 = 1;
pub const MIN_VERSION: u32 = 1;
pub const DEFAULT_PORT: u16 = 47800;
/// Port the phone dials on its own loopback; `adb reverse` maps it to the desktop.
pub const USB_LOOPBACK_PORT: u16 = 47810;

const KIND_JSON: u8 = 1;
const KIND_DATA: u8 = 2;
pub const MAX_JSON: usize = 8 << 20;
/// Bytes of a clipboard picture. Its base64 form still fits in one message.
pub const MAX_PICTURE: usize = 5 << 20;
/// How long something grabbed by hand can be dropped on another device.
pub const HOLD_SECONDS: u64 = 30;
/// Limit until the peer has proven it is a paired device.
pub const MAX_JSON_UNTRUSTED: usize = 16 << 10;
pub const MAX_DATA: usize = 4 << 20;

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct DeviceInfo {
    /// Lowercase hex SHA-256 of the device certificate.
    pub id: String,
    pub name: String,
    /// "phone" | "desktop"
    pub kind: String,
    pub os: String,
}

/// A notification shown on the phone.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Note {
    /// Opaque; valid only for the phone that sent it.
    pub id: String,
    pub app: String,
    /// Android package, so one app can be muted.
    pub package: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub text: String,
    /// Unix milliseconds.
    pub time: i64,
    /// Small PNG, base64.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub icon: Option<String>,
    #[serde(default)]
    pub actions: Vec<NoteAction>,
    /// An incoming or running call.
    #[serde(default)]
    pub call: bool,
    /// Already seen, or changed without news: list it, do not alert.
    #[serde(default)]
    pub silent: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct NoteAction {
    pub title: String,
    /// Takes typed text.
    #[serde(default)]
    pub reply: bool,
}

/// What a media app on the phone is playing.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct NowPlaying {
    pub app: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub artist: String,
    pub playing: bool,
    #[serde(default)]
    pub position_ms: u64,
    /// 0 when unknown, as for live streams.
    #[serde(default)]
    pub duration_ms: u64,
    /// Small JPEG, base64.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub art: Option<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Role {
    Control,
    Pair,
    Channel,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct FileMeta {
    /// Relative path using '/', e.g. "Trip/day1/a.jpg".
    pub name: String,
    pub size: u64,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct FsEntry {
    pub name: String,
    /// Opaque to the requester; only valid when handed back to the same device.
    pub path: String,
    pub dir: bool,
    #[serde(default)]
    pub size: u64,
    /// Unix milliseconds, 0 when unknown.
    #[serde(default)]
    pub modified: i64,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct MediaItem {
    pub id: String,
    pub name: String,
    pub mime: String,
    pub size: u64,
    #[serde(default)]
    pub duration_ms: u64,
    #[serde(default)]
    pub width: u32,
    #[serde(default)]
    pub height: u32,
    #[serde(default)]
    pub modified: i64,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "SCREAMING_SNAKE_CASE")]
pub enum Msg {
    // Every connection starts with HELLO from the dialler, HELLO_OK from the listener.
    Hello {
        v: u32,
        min_v: u32,
        role: Role,
        device: DeviceInfo,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        channel: Option<String>,
    },
    HelloOk { v: u32, device: DeviceInfo },
    Error { code: String, message: String },

    // Role "pair"
    PairQr { proof: String },
    PairQrOk { proof: String },
    PairCommit { commit: String },
    PairNonce { nonce: String },
    PairReveal { nonce: String },
    PairConfirm { accept: bool },

    // Role "control"
    Ping { t: u64 },
    Pong { t: u64 },
    DeviceStatus {
        #[serde(default)]
        battery: Option<u8>,
        #[serde(default)]
        charging: Option<bool>,
        #[serde(default)]
        free_bytes: Option<u64>,
        #[serde(default)]
        remote_input: bool,
    },
    Unpair,
    Disconnect,
    /// Ask the side that dialled this session to dial a channel.
    OpenChannel { channel: String },
    TransferRequest {
        id: String,
        files: Vec<FileMeta>,
        #[serde(default)]
        resume: bool,
        /// Set when this answers our FS_PULL, so it needs no second prompt.
        #[serde(default, skip_serializing_if = "Option::is_none")]
        pull: Option<u64>,
    },
    /// One entry per file: bytes already held, or -1 when the file is complete.
    TransferAccept { id: String, offsets: Vec<i64> },
    TransferReject { id: String, reason: String },
    TransferPause { id: String },
    TransferResume { id: String },
    TransferCancel { id: String },
    ClipboardUpdate { text: String },
    /// A copied picture: base64 of a PNG or JPEG of at most `MAX_PICTURE` bytes.
    ClipboardImage { mime: String, data: String },
    /// To a phone: take a "photo" or a "scan". Answered like FS_PULL, by a transfer or an error.
    Capture { req: u64, kind: String },
    /// Something is held in the hand here for `HOLD_SECONDS`; `id` 0 means no longer. `what` is "picture" or "file".
    HandHold { id: u64, #[serde(default)] what: String },
    /// An open hand is in front of this device, so something may be held soon: get the camera ready.
    HandNear,
    /// Asks for what is held. Answered like FS_PULL.
    HandTake { req: u64, id: u64 },
    /// The phone as this computer's touchpad and keyboard. "start" asks for permission; then
    /// "move" and "scroll" (dx, dy in pixels), "down", "up", "click", "right", "text", "key", "stop".
    Pointer {
        action: String,
        #[serde(default)] dx: f32,
        #[serde(default)] dy: f32,
        #[serde(default)] text: String,
    },
    /// "allowed" | "asking" | "denied" | "unsupported"
    PointerState { state: String },
    /// Open a web page on the other device. See `names::web_link` for what is allowed.
    OpenLink { url: String },
    /// To a phone: make a loud sound so its owner can find it, or stop. Back: whether it is ringing.
    Ring { on: bool },
    /// New or changed notification on the phone.
    Notification { note: Note },
    /// It is gone from the phone. An empty id clears the whole list, before the phone sends it afresh.
    NotificationGone { id: String },
    /// Press button `action` of a notification, with `text` for a reply; -1 dismisses it.
    NotificationAct { id: String, action: i32, #[serde(default)] text: String },
    NowPlaying { #[serde(default)] media: Option<NowPlaying> },
    /// "play" | "pause" | "next" | "previous" | "seek"
    MediaControl { action: String, #[serde(default)] position_ms: u64 },
    FsList { req: u64, path: String },
    FsEntries {
        req: u64,
        entries: Vec<FsEntry>,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        error: Option<String>,
    },
    FsPull { req: u64, paths: Vec<String> },
    MediaList { req: u64, kind: String, query: String, offset: u32, limit: u32 },
    MediaItems {
        req: u64,
        items: Vec<MediaItem>,
        total: u32,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        error: Option<String>,
    },
    /// Phone asks the desktop to start playing one of the phone's items.
    StartMediaStream { item: MediaItem },
    StopMediaStream,
    StartScreenStream { max_size: u32, fps: u32, bitrate: u32, audio: bool },
    StopScreenStream,
    /// "requesting" | "live" | "stopped" | "denied" | "error"
    ScreenState { state: String, #[serde(default)] detail: String },
    /// Coordinates are fractions (0..=1) of the mirrored frame.
    RemoteInput {
        action: String,
        #[serde(default)] x: f32,
        #[serde(default)] y: f32,
        #[serde(default)] x2: f32,
        #[serde(default)] y2: f32,
        #[serde(default)] ms: u32,
        #[serde(default)] text: String,
    },

    // Role "channel": first message states the purpose.
    TransferStart { id: String },
    FileBegin { index: u32, offset: u64 },
    FileEnd { index: u32, sha256: String },
    FileResult { index: u32, ok: bool, #[serde(default)] error: String },
    TransferComplete { id: String },
    MediaRead { item: String, offset: u64, length: u64 },
    MediaEnd,
    ThumbRead { item: String },
    ScreenStream { width: u32, height: u32, codec: String, audio: bool },
    ProbeStart,
    ProbeEnd,
    ProbeResult { bytes: u64, micros: u64 },

    /// Anything a newer peer sends that we do not know; ignored.
    #[serde(other)]
    Unknown,
}

impl Msg {
    pub fn error(e: &Error) -> Msg {
        Msg::Error { code: e.code().into(), message: e.to_string() }
    }
}

#[derive(Debug, PartialEq)]
pub enum Frame {
    Msg(Msg),
    Data(Vec<u8>),
}

pub struct FrameReader<R> {
    r: R,
    pub max_json: usize,
}

impl<R: AsyncRead + Unpin> FrameReader<R> {
    pub fn new(r: R) -> Self {
        Self { r, max_json: MAX_JSON_UNTRUSTED }
    }

    pub async fn next(&mut self) -> Result<Frame> {
        let mut head = [0u8; 5];
        self.r.read_exact(&mut head).await?;
        let len = u32::from_be_bytes(head[1..].try_into().unwrap()) as usize;
        let max = match head[0] {
            KIND_JSON => self.max_json,
            KIND_DATA => MAX_DATA,
            k => return Err(Error::Protocol(format!("unknown frame kind {k}"))),
        };
        // Checked before allocating, so a hostile length cannot exhaust memory.
        if len > max {
            return Err(Error::Protocol(format!("frame of {len} bytes exceeds {max}")));
        }
        let mut buf = vec![0; len];
        self.r.read_exact(&mut buf).await?;
        if head[0] == KIND_DATA {
            return Ok(Frame::Data(buf));
        }
        Ok(Frame::Msg(serde_json::from_slice(&buf)?))
    }

    /// Next message; a peer ERROR becomes `Err`.
    pub async fn msg(&mut self) -> Result<Msg> {
        match self.next().await? {
            Frame::Msg(Msg::Error { code, message }) => Err(Error::Remote { code, message }),
            Frame::Msg(m) => Ok(m),
            Frame::Data(_) => Err(Error::Protocol("unexpected data frame".into())),
        }
    }
}

pub struct FrameWriter<W> {
    w: W,
}

impl<W: AsyncWrite + Unpin> FrameWriter<W> {
    pub fn new(w: W) -> Self {
        Self { w }
    }

    async fn frame(&mut self, kind: u8, body: &[u8]) -> Result<()> {
        let mut head = [kind, 0, 0, 0, 0];
        head[1..].copy_from_slice(&(body.len() as u32).to_be_bytes());
        self.w.write_all(&head).await?;
        self.w.write_all(body).await?;
        Ok(())
    }

    pub async fn msg(&mut self, m: &Msg) -> Result<()> {
        self.frame(KIND_JSON, &serde_json::to_vec(m)?).await?;
        self.flush().await
    }

    /// Not flushed; call `flush` or send a message afterwards.
    pub async fn data(&mut self, d: &[u8]) -> Result<()> {
        debug_assert!(d.len() <= MAX_DATA);
        self.frame(KIND_DATA, d).await
    }

    pub async fn flush(&mut self) -> Result<()> {
        Ok(self.w.flush().await?)
    }

    pub async fn close(&mut self) {
        let _ = self.w.shutdown().await;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn round_trip_and_unknown() {
        let (a, b) = tokio::io::duplex(1 << 16);
        let mut w = FrameWriter::new(a);
        let mut r = FrameReader::new(b);
        let m = Msg::TransferAccept { id: "x".into(), offsets: vec![0, -1, 77] };
        w.msg(&m).await.unwrap();
        w.data(&[1, 2, 3]).await.unwrap();
        w.frame(KIND_JSON, br#"{"type":"FROM_THE_FUTURE","z":1}"#).await.unwrap();
        w.flush().await.unwrap();
        assert_eq!(r.next().await.unwrap(), Frame::Msg(m));
        assert_eq!(r.next().await.unwrap(), Frame::Data(vec![1, 2, 3]));
        assert_eq!(r.next().await.unwrap(), Frame::Msg(Msg::Unknown));
    }

    #[tokio::test]
    async fn rejects_oversized_and_unknown_frames() {
        for bad in [[1u8, 0xff, 0xff, 0xff, 0xff], [2, 0x7f, 0, 0, 0], [9, 0, 0, 0, 1]] {
            let mut r = FrameReader::new(&bad[..]);
            assert!(matches!(r.next().await, Err(Error::Protocol(_))), "{bad:?}");
        }
    }

    /// The same file is checked by the Kotlin tests.
    #[test]
    fn shared_vectors() {
        let v: serde_json::Value =
            serde_json::from_str(include_str!("../../../packages/protocol/vectors.json")).unwrap();
        for m in v["messages"].as_array().unwrap() {
            let parsed: Msg = serde_json::from_value(m.clone()).unwrap();
            assert_ne!(parsed, Msg::Unknown, "{m}");
            assert_eq!(&serde_json::to_value(&parsed).unwrap(), m);
        }
    }
}
