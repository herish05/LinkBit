//! USB transport through the Android Debug Bridge. We speak to the local adb
//! server and ask it to reverse-forward a loopback port on the phone to our
//! listener. The phone then dials 127.0.0.1 and gets the same pinned TLS
//! protocol as over Wi-Fi: adb is only a cable and is never trusted.

use crate::wire::USB_LOOPBACK_PORT;
use crate::{Error, Result};
use serde::Serialize;
use std::path::PathBuf;
use std::time::Duration;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct UsbDevice {
    pub serial: String,
    /// "ready" | "unauthorized" | "offline" | "error"
    pub state: String,
    pub detail: String,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize)]
pub struct UsbStatus {
    /// False when no adb server is running and no adb program was found.
    pub adb_available: bool,
    pub devices: Vec<UsbDevice>,
}

pub fn find_adb() -> Option<PathBuf> {
    let exe = if cfg!(windows) { "adb.exe" } else { "adb" };
    let mut dirs: Vec<PathBuf> =
        std::env::var_os("PATH").map(|p| std::env::split_paths(&p).collect()).unwrap_or_default();
    for v in ["ANDROID_HOME", "ANDROID_SDK_ROOT"] {
        dirs.extend(std::env::var_os(v).map(|h| PathBuf::from(h).join("platform-tools")));
    }
    if let Some(h) = std::env::var_os(if cfg!(windows) { "LOCALAPPDATA" } else { "HOME" }).map(PathBuf::from) {
        dirs.push(h.join("Android/Sdk/platform-tools"));
    }
    dirs.into_iter().map(|d| d.join(exe)).find(|p| p.is_file())
}

async fn request(s: &mut TcpStream, cmd: &str) -> Result<()> {
    s.write_all(format!("{:04x}{cmd}", cmd.len()).as_bytes()).await?;
    status(s).await
}

async fn status(s: &mut TcpStream) -> Result<()> {
    let mut st = [0u8; 4];
    s.read_exact(&mut st).await?;
    if &st == b"OKAY" {
        return Ok(());
    }
    Err(Error::Other(block(s).await.unwrap_or_else(|_| "adb refused the request".into())))
}

async fn block(s: &mut TcpStream) -> Result<String> {
    let mut len = [0u8; 4];
    s.read_exact(&mut len).await?;
    let n = std::str::from_utf8(&len).ok().and_then(|h| usize::from_str_radix(h, 16).ok())
        .ok_or_else(|| Error::Protocol("bad adb reply".into()))?;
    let mut b = vec![0; n];
    s.read_exact(&mut b).await?;
    Ok(String::from_utf8_lossy(&b).into_owned())
}

async fn connect() -> Result<TcpStream> {
    Ok(tokio::time::timeout(Duration::from_secs(2), TcpStream::connect(("127.0.0.1", 5037)))
        .await
        .map_err(|_| Error::Timeout)??)
}

async fn reverse(serial: &str, port: u16) -> Result<()> {
    let mut s = connect().await?;
    request(&mut s, &format!("host:transport:{serial}")).await?;
    request(&mut s, &format!("reverse:forward:tcp:{USB_LOOPBACK_PORT};tcp:{port}")).await?;
    status(&mut s).await
}

/// (serial, state) pairs; adb-over-Wi-Fi entries are not USB, so they are skipped.
fn parse_devices(list: &str) -> Vec<(String, String)> {
    list.lines()
        .filter_map(|l| l.split_once('\t'))
        .filter(|(s, _)| !s.contains(':') && !s.contains("_adb-tls") && !s.starts_with("emulator-"))
        .map(|(s, st)| (s.to_owned(), st.trim().to_owned()))
        .collect()
}

/// Runs until the task is dropped, reporting every change.
pub async fn watch(port: u16, on_change: impl Fn(UsbStatus) + Send + Sync) {
    let mut last = None;
    loop {
        let mut report = |s: UsbStatus| {
            if last.as_ref() != Some(&s) {
                on_change(s.clone());
                last = Some(s);
            }
        };
        if connect().await.is_err() {
            let Some(adb) = find_adb() else {
                report(UsbStatus::default());
                tokio::time::sleep(Duration::from_secs(10)).await;
                continue;
            };
            let _ = tokio::process::Command::new(adb).arg("start-server").output().await;
        }
        let r: Result<()> = async {
            let mut s = connect().await?;
            request(&mut s, "host:track-devices").await?;
            loop {
                let mut devices = vec![];
                for (serial, st) in parse_devices(&block(&mut s).await?) {
                    let (state, detail) = match st.as_str() {
                        "device" => match reverse(&serial, port).await {
                            Ok(()) => ("ready", String::new()),
                            Err(e) => ("error", e.to_string()),
                        },
                        "unauthorized" => ("unauthorized", String::new()),
                        other => ("offline", other.to_owned()),
                    };
                    devices.push(UsbDevice { serial, state: state.into(), detail });
                }
                report(UsbStatus { adb_available: true, devices });
            }
        }
        .await;
        tracing::debug!(?r, "adb tracking ended");
        report(UsbStatus { adb_available: find_adb().is_some(), devices: vec![] });
        tokio::time::sleep(Duration::from_secs(3)).await;
    }
}

#[cfg(test)]
mod tests {
    #[test]
    fn only_usb_devices() {
        let l = "R5CT\tdevice\n192.168.1.5:5555\tdevice\nadb-X._adb-tls-connect._tcp\tdevice\nZZ\tunauthorized\n";
        let d = super::parse_devices(l);
        assert_eq!(d, [("R5CT".into(), "device".into()), ("ZZ".into(), "unauthorized".into())]);
    }
}
