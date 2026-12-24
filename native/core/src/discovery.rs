//! Finds devices on the local network with mDNS. Results are hints about where
//! to dial and never grant trust: the TLS fingerprint decides.

use crate::wire::DeviceInfo;
use crate::{Error, Result};
use mdns_sd::{ServiceDaemon, ServiceEvent, ServiceInfo};
use serde::Serialize;
use std::net::{IpAddr, SocketAddr};

const SERVICE: &str = "_mdlink._tcp.local.";

#[derive(Debug, Clone, Serialize)]
pub struct Nearby {
    #[serde(flatten)]
    pub info: DeviceInfo,
    #[serde(skip)]
    pub addrs: Vec<SocketAddr>,
    #[serde(skip)]
    pub service: String,
}

pub enum Change {
    Up(Nearby),
    Down(String),
}

fn virtual_iface(name: &str) -> bool {
    ["docker", "br-", "veth", "virbr", "vmnet", "vboxnet", "tun", "tailscale"].iter().any(|p| name.starts_with(p))
}

/// Addresses another device could plausibly reach us on.
pub fn local_addrs() -> Vec<IpAddr> {
    if_addrs::get_if_addrs()
        .unwrap_or_default()
        .into_iter()
        .filter(|i| !i.is_loopback() && !virtual_iface(&i.name))
        .map(|i| i.ip())
        .filter(IpAddr::is_ipv4)
        .collect()
}

pub struct Discovery {
    daemon: ServiceDaemon,
    me: String,
}

impl Discovery {
    pub fn start(me: &DeviceInfo, port: u16, tx: tokio::sync::mpsc::UnboundedSender<Change>) -> Result<Self> {
        let e = |e: mdns_sd::Error| Error::Other(format!("network discovery is unavailable: {e}"));
        let daemon = ServiceDaemon::new().map_err(e)?;
        let d = Self { daemon, me: me.id.clone() };
        d.announce(me, port)?;
        let rx = d.daemon.browse(SERVICE).map_err(e)?;
        let own = me.id.clone();
        tokio::spawn(async move {
            while let Ok(ev) = rx.recv_async().await {
                let change = match ev {
                    ServiceEvent::ServiceResolved(s) => {
                        let get = |k: &str| {
                            s.get_property_val_str(k).unwrap_or("").chars().filter(|c| !c.is_control())
                                .take(64).collect::<String>()
                        };
                        let info = DeviceInfo { id: get("id"), name: get("name"), kind: get("kind"), os: get("os") };
                        if info.id == own || info.id.len() != 64 {
                            continue;
                        }
                        let addrs = s.get_addresses_v4().into_iter()
                            .map(|a| SocketAddr::new(IpAddr::V4(a), s.get_port())).collect();
                        Change::Up(Nearby { info, addrs, service: s.get_fullname().to_owned() })
                    }
                    ServiceEvent::ServiceRemoved(_, name) => Change::Down(name),
                    _ => continue,
                };
                if tx.send(change).is_err() {
                    break;
                }
            }
        });
        Ok(d)
    }

    pub fn announce(&self, me: &DeviceInfo, port: u16) -> Result<()> {
        let short = &self.me[..16];
        let props = [("id", me.id.as_str()), ("name", &me.name), ("kind", &me.kind), ("os", &me.os)];
        let addrs: Vec<IpAddr> = local_addrs();
        let info = ServiceInfo::new(SERVICE, short, &format!("mdlink-{short}.local."), &addrs[..], port, &props[..])
            .map_err(|e| Error::Other(e.to_string()))?
            .enable_addr_auto();
        self.daemon.register(info).map_err(|e| Error::Other(e.to_string()))
    }

    pub fn stop(&self) {
        let _ = self.daemon.shutdown();
    }
}
