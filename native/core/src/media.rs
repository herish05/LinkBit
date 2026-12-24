//! Loopback HTTP server that players and the webview read from. A Range request
//! becomes a MEDIA_READ on an authenticated channel to the phone, so only the
//! bytes actually played cross the link. URLs contain a per-run secret, since
//! other local programs can also reach 127.0.0.1.

use crate::channel::Conn;
use crate::node::Node;
use crate::pairing::{self, random_hex};
use crate::wire::*;
use crate::{Error, Result};
use std::sync::Arc;
use std::time::Duration;
use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWrite, AsyncWriteExt, BufReader};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::broadcast::error::RecvError;
use tokio::time::timeout;

pub struct MediaServer {
    pub port: u16,
    secret: String,
    /// Lets a browser drive the whole app. Development only, off by default.
    bridge: bool,
}

impl MediaServer {
    pub async fn start(node: Arc<Node>) -> Result<Arc<Self>> {
        Self::launch(node, 0, false).await
    }

    /// `mdlink --dev-bridge PORT`: also answers UI calls, still guarded by the secret.
    pub async fn start_with_bridge(node: Arc<Node>, port: u16) -> Result<Arc<Self>> {
        Self::launch(node, port, true).await
    }

    async fn launch(node: Arc<Node>, port: u16, bridge: bool) -> Result<Arc<Self>> {
        let l = TcpListener::bind(("127.0.0.1", port)).await?;
        let port = l.local_addr()?.port();
        let me = Arc::new(Self { port, secret: random_hex::<16>(), bridge });
        let srv = me.clone();
        tokio::spawn(async move {
            while let Ok((tcp, _)) = l.accept().await {
                let (n, srv) = (node.clone(), srv.clone());
                tokio::spawn(async move {
                    if let Err(e) = serve(n, &srv, tcp).await {
                        tracing::debug!(%e, "media request ended");
                    }
                });
            }
        });
        Ok(me)
    }

    pub fn base(&self) -> String {
        format!("http://127.0.0.1:{}/{}", self.port, self.secret)
    }
    pub fn media_url(&self, peer: &str, item: &MediaItem) -> String {
        format!("{}/media/{peer}/{}/{}/{}", self.base(), hex::encode(&item.id), item.size, hex::encode(&item.mime))
    }
    pub fn thumb_url(&self, peer: &str, item: &str) -> String {
        format!("{}/thumb/{peer}/{}", self.base(), hex::encode(item))
    }
    pub fn screen_url(&self) -> String {
        format!("{}/screen", self.base())
    }
}

/// Inclusive byte range; None when it cannot be satisfied.
fn parse_range(h: &str, size: u64) -> Option<(u64, u64)> {
    let (a, b) = h.trim().strip_prefix("bytes=")?.split_once('-')?;
    let last = size.checked_sub(1)?;
    let (s, e) = match (a.trim(), b.trim()) {
        ("", n) => (size.saturating_sub(n.parse().ok().filter(|n| *n > 0)?), last),
        (s, "") => (s.parse().ok()?, last),
        (s, e) => (s.parse().ok()?, e.parse::<u64>().ok()?.min(last)),
    };
    (s <= e).then_some((s, e))
}

fn unhex(s: &str) -> Result<String> {
    hex::decode(s).ok().and_then(|b| String::from_utf8(b).ok()).ok_or_else(|| Error::NotFound("bad address".into()))
}

async fn serve(n: Arc<Node>, srv: &MediaServer, tcp: TcpStream) -> Result<()> {
    tcp.set_nodelay(true)?;
    let (r, mut w) = tcp.into_split();
    let mut r = BufReader::new(r).take(16 << 10);
    let (mut first, mut range, mut body_len) = (String::new(), None, 0u64);
    timeout(Duration::from_secs(10), async {
        r.read_line(&mut first).await?;
        loop {
            let mut l = String::new();
            if r.read_line(&mut l).await? == 0 || l.trim().is_empty() {
                return Ok::<_, Error>(());
            }
            if let Some((k, v)) = l.split_once(':') {
                if k.eq_ignore_ascii_case("range") {
                    range = Some(v.trim().to_owned());
                } else if k.eq_ignore_ascii_case("content-length") {
                    body_len = v.trim().parse().unwrap_or(0);
                }
            }
        }
    }).await.map_err(|_| Error::Timeout)??;

    let mut req = first.split_whitespace();
    let (method, path) = (req.next().unwrap_or(""), req.next().unwrap_or(""));
    let parts: Vec<&str> = path.trim_start_matches('/').split('/').collect();
    if !pairing::eq(parts[0], &srv.secret) {
        return simple(&mut w, "404 Not Found").await;
    }
    if srv.bridge && method == "POST" && parts.len() == 3 && parts[1] == "call" {
        let mut body = vec![0; body_len.min(4 << 20) as usize];
        r.set_limit(body.len() as u64);
        r.read_exact(&mut body).await?;
        let out = match serde_json::from_slice(&body) {
            Ok(a) => crate::api::call(&n, srv, parts[2], a).await,
            Err(e) => Err(e.into()),
        };
        let (status, v) = match out {
            Ok(v) => ("200 OK", v.to_string()),
            Err(e) => ("422 Unprocessable Content", serde_json::to_string(&e)?),
        };
        let head = format!("HTTP/1.1 {status}\r\nContent-Type: application/json\r\nContent-Length: {}\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n", v.len());
        w.write_all(head.as_bytes()).await?;
        return Ok(w.write_all(v.as_bytes()).await?);
    }
    if !matches!(method, "GET" | "HEAD") {
        return simple(&mut w, "404 Not Found").await;
    }
    match parts[1..] {
        ["media", peer, item, size, mime] => {
            let (item, mime) = (unhex(item)?, unhex(mime)?);
            let size: u64 = size.parse().map_err(|_| Error::NotFound("bad size".into()))?;
            if !mime.bytes().all(|b| b.is_ascii_alphanumeric() || b"/-+.".contains(&b)) {
                return simple(&mut w, "400 Bad Request").await;
            }
            let (status, s, e) = match &range {
                None => ("200 OK", 0, size.saturating_sub(1)),
                Some(h) => match parse_range(h, size) {
                    Some((s, e)) => ("206 Partial Content", s, e),
                    None => return simple(&mut w, "416 Range Not Satisfiable").await,
                },
            };
            let len = if size == 0 { 0 } else { e - s + 1 };
            let cr = if range.is_some() { format!("Content-Range: bytes {s}-{e}/{size}\r\n") } else { String::new() };
            let head = format!("HTTP/1.1 {status}\r\nContent-Type: {mime}\r\nContent-Length: {len}\r\nAccept-Ranges: bytes\r\n{cr}Access-Control-Allow-Origin: *\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n");
            if method == "HEAD" || len == 0 {
                return Ok(w.write_all(head.as_bytes()).await?);
            }
            // Open before answering, so an unreachable phone is a 502, not a truncated video.
            let mut c = match take_channel(&n, peer, &Msg::MediaRead { item: item.clone(), offset: s, length: len }).await {
                Ok(c) => c,
                Err(e) => { simple(&mut w, "502 Bad Gateway").await?; return Err(e) }
            };
            w.write_all(head.as_bytes()).await?;
            pump(&mut c, &mut w).await?;
            give_back(&n, peer, c);
            Ok(())
        }
        ["thumb", peer, item] => {
            let item = unhex(item)?;
            let mut body = Vec::new();
            let r = async {
                let mut c = take_channel(&n, peer, &Msg::ThumbRead { item }).await?;
                pump(&mut c, &mut body).await?;
                give_back(&n, peer, c);
                Ok::<_, Error>(())
            }.await;
            if r.is_err() || body.is_empty() {
                return simple(&mut w, "404 Not Found").await;
            }
            let head = format!("HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: {}\r\nCache-Control: private, max-age=86400\r\nConnection: close\r\n\r\n", body.len());
            w.write_all(head.as_bytes()).await?;
            Ok(w.write_all(&body).await?)
        }
        ["screen"] => screen(&n, &mut w).await,
        ["events"] if srv.bridge => {
            let mut rx = n.subscribe();
            w.write_all(b"HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nAccess-Control-Allow-Origin: *\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n").await?;
            loop {
                match rx.recv().await {
                    Ok(e) => w.write_all(format!("data: {}\n\n", serde_json::to_string(&e)?).as_bytes()).await?,
                    Err(RecvError::Lagged(_)) => {}
                    Err(RecvError::Closed) => return Ok(()),
                }
            }
        }
        _ => simple(&mut w, "404 Not Found").await,
    }
}

async fn simple(w: &mut (impl AsyncWrite + Unpin), status: &str) -> Result<()> {
    Ok(w.write_all(format!("HTTP/1.1 {status}\r\nContent-Length: 0\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n").as_bytes()).await?)
}

/// Sends `m` on an idle pooled channel, or on a new one if that has gone stale.
async fn take_channel(n: &Arc<Node>, peer: &str, m: &Msg) -> Result<Conn> {
    if !n.trusted(peer) {
        return Err(Error::NotTrusted);
    }
    loop {
        let pooled = n.media_pool.lock().unwrap().get_mut(peer).and_then(Vec::pop);
        let Some(mut c) = pooled else { break };
        if c.wr.msg(m).await.is_ok() {
            return Ok(c);
        }
    }
    let s = n.session(peer)?;
    let mut c = n.open_channel(&s).await?;
    c.wr.msg(m).await?;
    Ok(c)
}

fn give_back(n: &Node, peer: &str, c: Conn) {
    if n.connected(peer) {
        let mut p = n.media_pool.lock().unwrap();
        let v = p.entry(peer.to_owned()).or_default();
        if v.len() < 4 {
            v.push(c);
        }
    }
}

/// Copies data frames until MEDIA_END. If the player seeks it hangs up, the
/// write fails, and dropping the channel stops the phone.
async fn pump(c: &mut Conn, w: &mut (impl AsyncWrite + Unpin)) -> Result<()> {
    loop {
        match timeout(Duration::from_secs(30), c.rd.next()).await.map_err(|_| Error::Timeout)?? {
            Frame::Data(d) => w.write_all(&d).await?,
            Frame::Msg(Msg::MediaEnd) => return Ok(()),
            Frame::Msg(Msg::Error { code, message }) => return Err(Error::Remote { code, message }),
            Frame::Msg(_) => return Err(Error::Protocol("unexpected message in media stream".into())),
        }
    }
}

/// Endless body of `u32 length, packet`. The first packet is the JSON metadata.
async fn screen(n: &Arc<Node>, w: &mut (impl AsyncWrite + Unpin)) -> Result<()> {
    let Some(sc) = n.screen.lock().unwrap().clone() else {
        return simple(w, "404 Not Found").await;
    };
    let mut rx = sc.tx.subscribe();
    let (peer, meta) = (sc.peer.clone(), sc.meta.lock().unwrap().clone());
    drop(sc); // Holding it would keep the stream open after the phone stops.
    w.write_all(b"HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nAccess-Control-Allow-Origin: *\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n").await?;
    packet(w, meta.as_bytes()).await?;
    // A decoder can only start at a keyframe.
    let _ = n.send(&peer, key_request()).await;
    let mut skip = false;
    loop {
        match rx.recv().await {
            // Pictures that build on a lost one would only show garbage.
            Ok(p) if p.len() > 1 && p[0] == 0 && skip && p[1] & 1 == 0 => {}
            Ok(p) => {
                skip &= p.first() != Some(&0);
                packet(w, &p).await?
            }
            Err(RecvError::Lagged(_)) => {
                skip = true;
                let _ = n.send(&peer, key_request()).await;
            }
            Err(RecvError::Closed) => return Ok(()),
        }
    }
}

fn key_request() -> Msg {
    Msg::RemoteInput { action: "keyframe".into(), x: 0.0, y: 0.0, x2: 0.0, y2: 0.0, ms: 0, text: String::new() }
}

async fn packet(w: &mut (impl AsyncWrite + Unpin), p: &[u8]) -> Result<()> {
    w.write_all(&(p.len() as u32).to_be_bytes()).await?;
    Ok(w.write_all(p).await?)
}

#[cfg(test)]
mod tests {
    use super::parse_range as r;

    #[test]
    fn ranges() {
        assert_eq!(r("bytes=0-", 100), Some((0, 99)));
        assert_eq!(r("bytes=10-19", 100), Some((10, 19)));
        assert_eq!(r("bytes=90-500", 100), Some((90, 99)));
        assert_eq!(r("bytes=-5", 100), Some((95, 99)));
        for bad in ["bytes=100-", "bytes=5-2", "bytes=-0", "items=0-1", "bytes=a-b", "bytes=0-1,4-5"] {
            assert_eq!(r(bad, 100), None, "{bad}");
        }
        assert_eq!(r("bytes=0-", 0), None);
    }
}
