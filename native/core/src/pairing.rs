//! Pairing cryptography. Two ways to pair:
//!
//! * **QR**: the QR carries the shower's fingerprint and a single-use 128-bit
//!   secret. The scanner pins the fingerprint; both sides prove knowledge of the
//!   secret with an HMAC bound to both certificates.
//! * **Code**: commit/reveal nonces, then both screens show six digits derived
//!   from nonces and certificates. A man in the middle must commit before seeing
//!   the peer's nonce, so its chance of matching codes is one in a million per try.

use crate::{Error, Result};
use hmac::{Hmac, KeyInit, Mac};
use sha2::{Digest, Sha256};
use std::time::{Duration, Instant};
use subtle::ConstantTimeEq;

pub const QR_LIFETIME: Duration = Duration::from_secs(120);

pub fn random_hex<const N: usize>() -> String {
    let mut b = [0u8; N];
    getrandom::fill(&mut b).expect("operating system random source");
    hex::encode(b)
}

/// `side` is "scanner" or "shower"; distinct labels stop proofs being reflected.
pub fn qr_proof(secret: &str, side: &str, scanner_id: &str, shower_id: &str) -> String {
    let mut m = Hmac::<Sha256>::new_from_slice(secret.as_bytes()).expect("any key length");
    m.update(format!("mdlink-qr-v1|{side}|{scanner_id}|{shower_id}").as_bytes());
    hex::encode(m.finalize().into_bytes())
}

pub fn eq(a: &str, b: &str) -> bool {
    a.as_bytes().ct_eq(b.as_bytes()).into()
}

pub fn commit(nonce: &str) -> String {
    hex::encode(Sha256::digest(format!("mdlink-commit-v1|{nonce}")))
}

pub fn sas_code(dialler_id: &str, listener_id: &str, dialler_nonce: &str, listener_nonce: &str) -> String {
    let d = Sha256::digest(format!(
        "mdlink-sas-v1|{dialler_id}|{listener_id}|{dialler_nonce}|{listener_nonce}"
    ));
    let n = u64::from_be_bytes(d[..8].try_into().unwrap()) % 1_000_000;
    format!("{n:06}")
}

pub struct QrOffer {
    pub secret: String,
    pub created: Instant,
}

impl QrOffer {
    pub fn new() -> Self {
        Self { secret: random_hex::<16>(), created: Instant::now() }
    }
    pub fn valid(&self) -> bool {
        self.created.elapsed() < QR_LIFETIME
    }
}

impl Default for QrOffer {
    fn default() -> Self {
        Self::new()
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct QrPayload {
    pub id: String,
    pub secret: String,
    pub name: String,
    pub port: u16,
    pub hosts: Vec<String>,
}

impl QrPayload {
    pub fn to_uri(&self) -> String {
        format!(
            "mdlink://pair?v=1&id={}&s={}&p={}&h={}&n={}",
            self.id, self.secret, self.port, self.hosts.join(","), pct_encode(&self.name)
        )
    }

    pub fn parse(uri: &str) -> Result<Self> {
        let bad = |m: &str| Error::Pairing(format!("not a valid pairing code ({m})"));
        let q = uri.trim().strip_prefix("mdlink://pair?").ok_or_else(|| bad("wrong format"))?;
        let get = |k: &str| {
            q.split('&').find_map(|kv| kv.split_once('=').filter(|(a, _)| *a == k).map(|(_, v)| v))
        };
        if get("v") != Some("1") {
            return Err(Error::Version);
        }
        let hex_of = |k: &str, len: usize| {
            get(k)
                .filter(|v| v.len() == len && v.bytes().all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f')))
                .map(str::to_owned)
                .ok_or_else(|| bad(k))
        };
        let hosts: Vec<String> = get("h").unwrap_or("").split(',').filter(|h| !h.is_empty())
            .take(16).map(str::to_owned).collect();
        if hosts.iter().any(|h| h.parse::<std::net::IpAddr>().is_err()) {
            return Err(bad("address"));
        }
        Ok(Self {
            id: hex_of("id", 64)?,
            secret: hex_of("s", 32)?,
            port: get("p").and_then(|p| p.parse().ok()).ok_or_else(|| bad("port"))?,
            name: pct_decode(get("n").unwrap_or("")).chars().take(64).collect(),
            hosts,
        })
    }
}

fn pct_encode(s: &str) -> String {
    s.bytes()
        .map(|b| match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => (b as char).to_string(),
            _ => format!("%{b:02X}"),
        })
        .collect()
}

fn pct_decode(s: &str) -> String {
    let b = s.as_bytes();
    let (mut out, mut i) = (Vec::new(), 0);
    while i < b.len() {
        let hex = (b[i] == b'%').then(|| b.get(i + 1..i + 3)).flatten()
            .and_then(|h| std::str::from_utf8(h).ok())
            .and_then(|h| u8::from_str_radix(h, 16).ok());
        match hex {
            Some(v) => { out.push(v); i += 3 }
            None => { out.push(b[i]); i += 1 }
        }
    }
    String::from_utf8_lossy(&out).into_owned()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn uri_round_trip_and_rejects() {
        let p = QrPayload {
            id: "ab".repeat(32), secret: "0f".repeat(16), name: "Work & Läptop 100%".into(),
            port: 47800, hosts: vec!["192.168.1.4".into(), "10.0.0.2".into()],
        };
        assert_eq!(QrPayload::parse(&p.to_uri()).unwrap(), p);
        for bad in ["", "https://x", "mdlink://pair?v=1&id=zz&s=1&p=1", &p.to_uri().replace("192.168.1.4", "evil.example")] {
            assert!(QrPayload::parse(bad).is_err(), "{bad}");
        }
    }

    #[test]
    fn proofs_are_bound_to_side_and_identities() {
        let a = qr_proof("s", "scanner", "A", "B");
        assert_ne!(a, qr_proof("s", "shower", "A", "B"));
        assert_ne!(a, qr_proof("s", "scanner", "M", "B"));
        assert_ne!(a, qr_proof("t", "scanner", "A", "B"));
    }

    #[test]
    fn shared_vectors() {
        let v: serde_json::Value =
            serde_json::from_str(include_str!("../../../packages/protocol/vectors.json")).unwrap();
        let c = &v["crypto"];
        let s = |k: &str| c[k].as_str().unwrap().to_owned();
        assert_eq!(qr_proof(&s("secret"), "scanner", &s("a"), &s("b")), s("qr_scanner"));
        assert_eq!(qr_proof(&s("secret"), "shower", &s("a"), &s("b")), s("qr_shower"));
        assert_eq!(commit(&s("nonce_a")), s("commit_a"));
        assert_eq!(sas_code(&s("a"), &s("b"), &s("nonce_a"), &s("nonce_b")), s("sas"));
    }
}
