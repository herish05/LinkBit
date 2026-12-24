//! One TLS connection: dialling, accepting and the HELLO exchange.

use crate::identity::{fingerprint, Identity};
use crate::wire::*;
use crate::{Error, Result};
use rustls::pki_types::ServerName;
use std::net::SocketAddr;
use std::time::Duration;
use tokio::io::{ReadHalf, WriteHalf};
use tokio::net::TcpStream;
use tokio::time::timeout;
use tokio_rustls::{TlsAcceptor, TlsConnector, TlsStream};

pub const HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(10);

pub struct Conn {
    pub rd: FrameReader<ReadHalf<TlsStream<TcpStream>>>,
    pub wr: FrameWriter<WriteHalf<TlsStream<TcpStream>>>,
    /// Fingerprint proven during the TLS handshake.
    pub peer_id: String,
    pub local: SocketAddr,
    pub remote: SocketAddr,
}

pub struct Hello {
    pub role: Role,
    pub device: DeviceInfo,
    pub channel: Option<String>,
}

impl Conn {
    fn new(s: TlsStream<TcpStream>) -> Result<Self> {
        let (tcp, state) = s.get_ref();
        let (local, remote) = (tcp.local_addr()?, tcp.peer_addr()?);
        let peer_id = state
            .peer_certificates()
            .and_then(|c| c.first())
            .map(|c| fingerprint(c))
            .ok_or(Error::Identity)?;
        let (r, w) = tokio::io::split(s);
        Ok(Self { rd: FrameReader::new(r), wr: FrameWriter::new(w), peer_id, local, remote })
    }

    /// `expect` pins the listener's identity. Nothing is sent before it matches.
    pub async fn dial(
        me: &Identity, info: &DeviceInfo, addr: SocketAddr, expect: Option<&str>, role: Role, channel: Option<String>,
    ) -> Result<(Conn, DeviceInfo)> {
        timeout(HANDSHAKE_TIMEOUT, async {
            let tcp = timeout(Duration::from_secs(4), TcpStream::connect(addr))
                .await
                .map_err(|_| Error::Unreachable)?
                .map_err(|_| Error::Unreachable)?;
            tcp.set_nodelay(true)?;
            let name = ServerName::try_from("mdlink").expect("static name");
            let tls = TlsConnector::from(me.client.clone()).connect(name, tcp).await?;
            let mut c = Conn::new(tls.into())?;
            if expect.is_some_and(|e| e != c.peer_id) {
                return Err(Error::Identity);
            }
            c.wr.msg(&Msg::Hello { v: VERSION, min_v: MIN_VERSION, role, device: info.clone(), channel }).await?;
            let Msg::HelloOk { v, device } = c.rd.msg().await? else {
                return Err(Error::Protocol("expected HELLO_OK".into()));
            };
            if !(MIN_VERSION..=VERSION).contains(&v) {
                return Err(Error::Version);
            }
            if device.id != c.peer_id {
                return Err(Error::Identity);
            }
            if role != Role::Pair {
                c.rd.max_json = MAX_JSON;
            }
            Ok((c, clean(device)))
        })
        .await
        .map_err(|_| Error::Timeout)?
    }

    /// TLS and HELLO only; the caller decides on trust, then calls `welcome` or `refuse`.
    pub async fn accept(me: &Identity, tcp: TcpStream) -> Result<(Conn, Hello)> {
        timeout(HANDSHAKE_TIMEOUT, async {
            tcp.set_nodelay(true)?;
            let tls = TlsAcceptor::from(me.server.clone()).accept(tcp).await?;
            let mut c = Conn::new(tls.into())?;
            let Msg::Hello { v, min_v, role, device, channel } = c.rd.msg().await? else {
                return Err(Error::Protocol("expected HELLO".into()));
            };
            if min_v > VERSION || v < MIN_VERSION {
                c.refuse(&Error::Version).await;
                return Err(Error::Version);
            }
            if device.id != c.peer_id {
                c.refuse(&Error::Identity).await;
                return Err(Error::Identity);
            }
            Ok((c, Hello { role, device: clean(device), channel }))
        })
        .await
        .map_err(|_| Error::Timeout)?
    }

    pub async fn welcome(&mut self, info: &DeviceInfo, role: Role) -> Result<()> {
        if role != Role::Pair {
            self.rd.max_json = MAX_JSON;
        }
        self.wr.msg(&Msg::HelloOk { v: VERSION, device: info.clone() }).await
    }

    pub async fn refuse(&mut self, e: &Error) {
        let _ = self.wr.msg(&Msg::error(e)).await;
        self.wr.close().await;
    }
}

/// Peer-supplied labels end up on screen; keep them short and printable.
fn clean(mut d: DeviceInfo) -> DeviceInfo {
    let f = |s: &str, n: usize| s.chars().filter(|c| !c.is_control()).take(n).collect::<String>();
    d.name = f(&d.name, 64);
    d.os = f(&d.os, 64);
    d.kind = if d.kind == "phone" { "phone" } else { "desktop" }.into();
    if d.name.trim().is_empty() {
        d.name = "Unnamed device".into();
    }
    d
}
