//! Picks the connection to use when a device is reachable several ways.

use serde::Serialize;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum Transport {
    Usb,
    /// Any IP network: Wi-Fi, Ethernet or a hotspot.
    Network,
}

#[derive(Debug, Clone, Copy)]
pub struct Candidate {
    pub transport: Transport,
    /// Bytes per second from a probe or a real transfer; None until measured.
    pub bps: Option<f64>,
    pub rtt_ms: Option<f64>,
    /// Drops seen recently on this transport.
    pub drops: u32,
}

/// Higher is better. Throughput dominates, each recent drop costs a quarter, and
/// latency only separates otherwise similar links.
fn score(c: &Candidate) -> f64 {
    // Unmeasured links get modest priors. USB's is higher, but any measurement
    // overrides it: a USB 2 cable loses to good Wi-Fi.
    let bps = c.bps.unwrap_or(match c.transport {
        Transport::Usb => 30e6,
        Transport::Network => 20e6,
    });
    let rtt = c.rtt_ms.unwrap_or(10.0).max(0.0);
    bps * 0.75f64.powi(c.drops.min(8) as i32) / (1.0 + rtt / 200.0)
}

pub fn best(cands: &[Candidate]) -> Option<usize> {
    (0..cands.len()).max_by(|&a, &b| score(&cands[a]).total_cmp(&score(&cands[b])))
}

#[cfg(test)]
mod tests {
    use super::*;
    fn c(transport: Transport, bps: Option<f64>, rtt: f64, drops: u32) -> Candidate {
        Candidate { transport, bps, rtt_ms: Some(rtt), drops }
    }

    #[test]
    fn choices() {
        use Transport::*;
        assert_eq!(best(&[]), None);
        // Unmeasured: prefer USB.
        assert_eq!(best(&[c(Network, None, 5.0, 0), c(Usb, None, 5.0, 0)]), Some(1));
        // Measurement beats assumption.
        assert_eq!(best(&[c(Network, Some(90e6), 5.0, 0), c(Usb, Some(35e6), 1.0, 0)]), Some(0));
        // A flaky fast link loses to a steady one of similar speed.
        assert_eq!(best(&[c(Network, Some(50e6), 5.0, 3), c(Usb, Some(40e6), 1.0, 0)]), Some(1));
        // Latency breaks ties.
        assert_eq!(best(&[c(Network, Some(40e6), 150.0, 0), c(Usb, Some(40e6), 1.0, 0)]), Some(1));
    }
}
